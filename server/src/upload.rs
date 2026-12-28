// Pushover authenticates inside the body. Only a bounded prefix is available
// until we know the app. No reader permit is needed for a small message.
use super::*;
use crate::limits::{BAD, ENCODED, FILE, LARGE, META};
use axum::extract::{FromRequest, Multipart};
use futures_util::StreamExt;
use serde::de::{Deserializer, Error, IgnoredAny, MapAccess, Visitor};
use serde_json::value::RawValue;

const TIMEOUT: StatusCode = StatusCode::REQUEST_TIMEOUT;
const BUSY: StatusCode = StatusCode::TOO_MANY_REQUESTS;
type Input<T> = Result<T, StatusCode>;
type Fields = (Map, Option<Vec<u8>>);

pub struct Upload {
    pub owner: String,
    pub fields: Map,
    pub file: Option<Vec<u8>>,
    // Keep the lease until the caller has stored or discarded the payload.
    pub lease: Option<limits::Lease>,
}

fn credential(raw: &[u8]) -> Option<String> {
    url::form_urlencoded::parse(raw)
        .find(|(key, _)| key == "token")
        .map(|(_, v)| v.into_owned())
}

// Stop at the first top-level token. IgnoredAny scans unrelated JSON without
// materializing it. The prefix can end in the middle of the next field.
struct Probe<'a>(&'a mut Option<String>);
impl<'de> Visitor<'de> for Probe<'_> {
    type Value = ();
    fn expecting(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        f.write_str("app credentials")
    }
    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<(), A::Error> {
        while let Some(key) = map.next_key::<String>()? {
            if key == "token" {
                *self.0 = Some(map.next_value::<String>()?);
                break;
            }
            map.next_value::<IgnoredAny>()?;
        }
        Ok(())
    }
}

async fn probe(kind: &str, head: &[u8]) -> Option<String> {
    if kind.starts_with("application/json") {
        let mut token = None;
        // A complete, valid object is still required by JsonFields after auth.
        let _ = serde_json::Deserializer::from_slice(head).deserialize_map(Probe(&mut token));
        token
    } else if kind.starts_with("multipart/form-data") {
        let r = Request::builder()
            .header("content-type", kind)
            .body(Body::from(head.to_vec()))
            .ok()?;
        let mut form = Multipart::from_request(r, &()).await.ok()?;
        while let Some(f) = form.next_field().await.ok()? {
            if f.name() == Some("token") {
                return f.text().await.ok();
            }
        }
        None
    } else {
        credential(head)
    }
}

fn authenticate(h: &Hub, token: &str) -> Input<String> {
    if token.is_empty() || token.len() > 128 {
        return Err(BAD);
    }
    let app = digest(token);
    if config()["apps"][&app] != true {
        return Err(BAD);
    }
    if !h.permitted(&app) {
        return Err(BUSY);
    }
    Ok(app)
}

pub async fn read(h: &Hub, req: Request, allow_file: bool) -> Input<Upload> {
    let (parts, body) = req.into_parts();
    let query_string = parts.uri.query().unwrap_or_default();
    let kind = header(&parts.headers, "content-type").to_owned();
    let supplied = credential(query_string.as_bytes())
        .map(|t| authenticate(h, &t))
        .transpose()?;
    let mut stream = body.into_data_stream();
    let mut bytes = Vec::new();
    let mut pending = Bytes::new();
    let mut done = parts.method == "GET";
    tokio::time::timeout(Duration::from_secs(10), async {
        while !done && bytes.len() < META {
            let Some(chunk) = stream.next().await else {
                done = true;
                break;
            };
            pending = chunk.map_err(|_| BAD)?;
            let take = pending.len().min(META - bytes.len());
            bytes.extend_from_slice(&pending.split_to(take));
        }
        Ok::<_, StatusCode>(())
    })
    .await
    .map_err(|_| TIMEOUT)??;
    let owner = if let Some(owner) = supplied {
        owner
    } else {
        let token = probe(&kind, &bytes)
            .await
            .ok_or(if done { BAD } else { LARGE })?;
        authenticate(h, &token)?
    };
    let mut lease = None;
    if !done {
        tokio::time::timeout(Duration::from_secs(120), async {
            loop {
                if !pending.is_empty() {
                    if !allow_file || bytes.len() + pending.len() > ENCODED {
                        return Err(LARGE);
                    }
                    if lease.is_none() {
                        lease = Some(limits::UPLOADS.take(&owner, 1).ok_or(BUSY)?)
                    }
                    bytes.extend_from_slice(&pending);
                }
                let next = tokio::time::timeout(Duration::from_secs(10), stream.next())
                    .await
                    .map_err(|_| TIMEOUT)?;
                let Some(chunk) = next else { break };
                pending = chunk.map_err(|_| BAD)?;
            }
            Ok::<_, StatusCode>(())
        })
        .await
        .map_err(|_| TIMEOUT)??;
    }
    let mut fields = query(query_string);
    let (body_fields, file) = if kind.starts_with("multipart/form-data") && parts.method == "POST" {
        let size = bytes.len();
        multipart(
            Request::from_parts(parts, Body::from(bytes)),
            size,
            allow_file,
        )
        .await?
    } else if kind.starts_with("application/json") && !bytes.is_empty() {
        let mut de = serde_json::Deserializer::from_slice(&bytes);
        let result = de
            .deserialize_map(JsonFields(bytes.len()))
            .map_err(|_| if bytes.len() > META { LARGE } else { BAD })?;
        de.end().map_err(|_| BAD)?;
        result
    } else {
        form_fields(&bytes)?
    };
    fields.extend(body_fields);
    if fields.remove("token").is_some_and(|t| digest(&t) != owner)
        || (!allow_file && file.is_some())
        || config()["apps"][&owner] != true
    {
        return Err(BAD);
    }
    Ok(Upload {
        owner,
        fields,
        file,
        lease,
    })
}

fn decode(raw: &str) -> Input<Vec<u8>> {
    if raw.len() > FILE.div_ceil(3) * 4 {
        return Err(LARGE);
    }
    let data = STANDARD.decode(raw).map_err(|_| BAD)?;
    if data.len() > FILE {
        return Err(LARGE);
    }
    Ok(data)
}

// Borrow raw JSON spans so the metadata calculation subtracts encoded bytes,
// including escapes. Never deserialize a large request into a Value tree.
struct JsonFields(usize);
impl<'de> Visitor<'de> for JsonFields {
    type Value = Fields;
    fn expecting(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        f.write_str("flat message fields")
    }
    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<Fields, A::Error> {
        let mut fields = Map::new();
        let mut file = None;
        let mut metadata = 0;
        let mut encoded = 0;
        while let Some(key) = map.next_key::<String>()? {
            if key.len() > 64 || fields.len() >= 64 || fields.contains_key(&key) {
                return Err(A::Error::custom("invalid field"));
            }
            let raw = map.next_value::<&RawValue>()?.get();
            if key == "attachment_base64" {
                if file.is_some() {
                    return Err(A::Error::custom("duplicate attachment"));
                }
                encoded = raw.len();
                let payload = serde_json::from_str::<String>(raw).map_err(A::Error::custom)?;
                file = Some(decode(&payload).map_err(|_| A::Error::custom("invalid attachment"))?);
            } else {
                metadata += key.len() + raw.len();
                if metadata > META {
                    return Err(A::Error::custom("too large"));
                }
                let val = match raw.as_bytes().first() {
                    Some(b'"') => serde_json::from_str::<String>(raw).map_err(A::Error::custom)?,
                    Some(b'[' | b'{') => return Err(A::Error::custom("expected scalar")),
                    _ if raw == "null" => continue,
                    _ => raw.to_owned(),
                };
                fields.insert(key, val);
            }
        }
        if self.0 - encoded > META {
            return Err(A::Error::custom("metadata too large"));
        }
        Ok((fields, file))
    }
}

fn form_fields(bytes: &[u8]) -> Input<Fields> {
    let mut fields = Map::new();
    let mut file = None;
    let mut encoded = 0;
    let mut metadata = 0;
    for pair in bytes.split(|b| *b == b'&') {
        if let Some(raw) = pair.strip_prefix(b"attachment_base64=") {
            if file.is_some() {
                return Err(BAD);
            }
            encoded = raw.len();
            let (_, payload) = url::form_urlencoded::parse(pair).next().ok_or(BAD)?;
            file = Some(decode(&payload)?);
        } else {
            metadata += pair.len() + 1;
            if metadata > META + 1 || fields.len() >= 64 {
                return Err(LARGE);
            }
            let Some((k, v)) = url::form_urlencoded::parse(pair).next() else {
                continue;
            };
            if k.len() > 64
                || k == "attachment_base64"
                || fields.insert(k.into_owned(), v.into_owned()).is_some()
            {
                return Err(BAD);
            }
        }
    }
    if bytes.len() - encoded > META {
        return Err(LARGE);
    }
    Ok((fields, file))
}

async fn multipart(req: Request, size: usize, allow_file: bool) -> Input<Fields> {
    let mut fields = Map::new();
    let mut file = None;
    let mut form = Multipart::from_request(req, &()).await.map_err(|_| BAD)?;
    let mut remaining = META;
    while let Some(mut f) = form.next_field().await.map_err(|_| BAD)? {
        let name = f.name().ok_or(BAD)?.to_string();
        if name.len() > 64 || fields.len() >= 64 || fields.contains_key(&name) {
            return Err(BAD);
        }
        let upload = allow_file && name == "attachment";
        let limit = if upload { FILE } else { remaining };
        let mut bytes = Vec::new();
        while let Some(chunk) = f.chunk().await.map_err(|_| BAD)? {
            if bytes.len() + chunk.len() > limit {
                return Err(LARGE);
            }
            bytes.extend_from_slice(&chunk);
        }
        if upload {
            if file.is_some() {
                return Err(BAD);
            }
            fields.insert(
                "filename".into(),
                f.file_name().unwrap_or("image.jpg").into(),
            );
            file = Some(bytes);
        } else {
            remaining -= bytes.len();
            fields.insert(name, String::from_utf8(bytes).map_err(|_| BAD)?);
        }
    }
    if size > META + file.as_ref().map_or(0, Vec::len) {
        return Err(LARGE);
    }
    Ok((fields, file))
}

// Topic and write permission are verified by the caller. Only raw uploads
// are eligible for a larger budget. Never trust Content-Length for this.
pub async fn topic_body(
    body: Body,
    owner: &str,
    limit: usize,
) -> Input<(Bytes, Option<limits::Lease>)> {
    let mut stream = body.into_data_stream();
    let mut bytes = Vec::new();
    let mut lease = None;
    tokio::time::timeout(Duration::from_secs(120), async {
        while let Some(chunk) = tokio::time::timeout(Duration::from_secs(10), stream.next())
            .await
            .map_err(|_| TIMEOUT)?
        {
            let chunk = chunk.map_err(|_| BAD)?;
            let n = bytes.len() + chunk.len();
            if n > limit {
                return Err(LARGE);
            }
            if n > META && lease.is_none() {
                lease = Some(limits::UPLOADS.take(owner, 1).ok_or(BUSY)?)
            }
            bytes.extend_from_slice(&chunk);
        }
        Ok((Bytes::from(bytes), lease))
    })
    .await
    .map_err(|_| TIMEOUT)?
}
