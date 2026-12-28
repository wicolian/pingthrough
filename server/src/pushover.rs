use super::*;
use axum::extract::{FromRequest, Multipart};

fn sounds() -> V {
    let mut out = json!({});
    for name in "pushover bike bugle cashregister classical cosmic falling gamelan incoming intermission magic mechanical pianobar siren spacealarm tugboat alien climb persistent echo updown vibrate none".split_whitespace(){
 out[name]=json!(format!("{}{}",&name[..1].to_uppercase(),&name[1..]));
 }
    out
}
const METADATA: usize = 64 * 1024;
const FILE: usize = 5 * 1024 * 1024;
const ENCODED: usize = 8 * 1024 * 1024;
const LARGE: StatusCode = StatusCode::PAYLOAD_TOO_LARGE;
const BAD: StatusCode = StatusCode::BAD_REQUEST;

// The token may be inside the last form field. Bound work before authentication.
async fn read(req: Request, allow_file: bool) -> Result<(Map, Option<Vec<u8>>), StatusCode> {
    use futures_util::StreamExt;
    let mut q = query(req.uri().query().unwrap_or_default());
    let kind = header(req.headers(), "content-type").to_owned();
    if kind.starts_with("multipart/form-data") {
        // Count framing and part headers too, including chunked requests.
        use std::sync::atomic::{AtomicUsize, Ordering};
        let total = Arc::new(AtomicUsize::new(0));
        let count = total.clone();
        let req = req.map(|body| {
            Body::from_stream(body.into_data_stream().inspect(move |chunk| {
                if let Ok(data) = chunk {
                    count.fetch_add(data.len(), Ordering::Relaxed);
                }
            }))
        });
        let mut file = None;
        let mut remaining = METADATA;
        let mut form = Multipart::from_request(req, &()).await.map_err(|_| BAD)?;
        while let Some(mut f) = form.next_field().await.map_err(|_| BAD)? {
            let name = f.name().ok_or(BAD)?.to_string();
            remaining = remaining.checked_sub(name.len() + 1).ok_or(LARGE)?;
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
                q.insert(
                    "filename".into(),
                    f.file_name().unwrap_or("image.jpg").into(),
                );
                file = Some(bytes);
            } else {
                remaining -= bytes.len();
                q.insert(name, String::from_utf8(bytes).map_err(|_| BAD)?);
            }
        }
        if total.load(Ordering::Relaxed) > METADATA + file.as_ref().map_or(0, Vec::len) {
            return Err(LARGE);
        }
        return Ok((q, file));
    }

    // JSON and form clients can include an inline base64 attachment. Its field
    // must start within the metadata budget before we accept a larger body.
    let json = kind.starts_with("application/json");
    let mut stream = req.into_body().into_data_stream();
    let mut bytes = Vec::new();
    let mut limit = METADATA;
    while let Some(chunk) = stream.next().await {
        let chunk = chunk.map_err(|_| BAD)?;
        if bytes.len() + chunk.len() > ENCODED {
            return Err(LARGE);
        }
        bytes.extend_from_slice(&chunk);
        if bytes.len() > limit {
            if !allow_file {
                return Err(LARGE);
            }
            let prefix = &bytes[..METADATA];
            let attachment = if json {
                static KEY: std::sync::LazyLock<regex::bytes::Regex> =
                    std::sync::LazyLock::new(|| {
                        regex::bytes::Regex::new(r#""attachment_base64"\s*:\s*""#).unwrap()
                    });
                KEY.is_match(prefix)
            } else {
                prefix
                    .split(|b| *b == b'&')
                    .any(|f| f.starts_with(b"attachment_base64="))
            };
            if !attachment {
                return Err(LARGE);
            }
            limit = ENCODED;
        }
    }
    let mut fields = if json && !bytes.is_empty() {
        ntfy::fields(&serde_json::from_slice(&bytes).map_err(|_| BAD)?)
    } else {
        query(std::str::from_utf8(&bytes).map_err(|_| BAD)?)
    };
    let raw = fields.remove("attachment_base64");
    let file_size = if json {
        raw.as_ref().map_or(0, String::len)
    } else {
        bytes
            .split(|b| *b == b'&')
            .filter_map(|f| f.strip_prefix(b"attachment_base64="))
            .next_back()
            .map_or(0, |value| value.len())
    };
    if bytes.len().saturating_sub(file_size) > METADATA {
        return Err(LARGE);
    }
    let file = match raw {
        Some(payload) if allow_file => {
            let blob = STANDARD.decode(payload).map_err(|_| BAD)?;
            if blob.len() > FILE {
                return Err(LARGE);
            }
            Some(blob)
        }
        Some(_) => return Err(BAD),
        None => None,
    };
    q.extend(fields);
    Ok((q, file))
}
fn groups(db: &Connection, app: &str, route: &str, post: bool, q: &Map) -> Result<V> {
    let key = format!("groups:{app}");
    let mut all = store::get(db, &key);
    if all.is_null() {
        all = json!({})
    }
    let parts = route.split('/').collect::<Vec<_>>();
    let mut result = json!({});
    let val = |k: &str| q.get(k).map_or("", String::as_str);
    let valid_name = || !val("name").trim().is_empty() && val("name").chars().count() <= 100;
    match parts.as_slice() {
        ["groups"] if post => {
            let group = id(30);
            ensure!(valid_name(), "name");
            ensure!(
                all.as_object().is_some_and(|groups| groups.len() < 100),
                "group limit"
            );
            all[&group] = json!({"name":val("name"),"users":[]});
            result["group"] = json!(group);
        }
        ["groups"] => {
            result["groups"] = json!(
                all.as_object()
                    .unwrap()
                    .iter()
                    .map(|(k, v)| json!({"group":k,"name":v["name"]}))
                    .collect::<Vec<_>>()
            )
        }
        ["groups", g] if !all[*g].is_null() && !post => result = all[*g].clone(),
        ["groups", g, op] if !all[*g].is_null() && post => {
            let group = &mut all[*g];
            let members = group["users"].as_array_mut().unwrap();
            let target = |m: &V| {
                m["user"] == val("user")
                    && (val("device").is_empty() || m["device"] == val("device"))
            };
            match *op {
                "rename" => {
                    ensure!(valid_name(), "name");
                    group["name"] = json!(val("name"));
                }
                "add_user" => {
                    ensure!(
                        members.len() < 50
                            && val("memo").chars().count() <= 200
                            && val("device").len() <= 64,
                        "member limit"
                    );
                    ensure!(!config()["recipients"][val("user")].is_null(), "user");
                    members.push(json!({"user":val("user"),"device":q.get("device"),"memo":val("memo"),"disabled":false}));
                }
                "remove_user" => members.retain(|m| !target(m)),
                "enable_user" | "disable_user" => {
                    for m in members.iter_mut().filter(|m| target(m)) {
                        m["disabled"] = json!(*op == "disable_user")
                    }
                }
                _ => bail!("unknown operation"),
            }
        }
        _ => bail!("unknown group"),
    }
    if post {
        store::put(db, &key, &all, i64::MAX)?
    }
    Ok(result)
}
fn recipients(db: &Connection, app: &str, user: &str, device: &str) -> Result<V> {
    let groups = store::get(db, &format!("groups:{app}"));
    let c = config();
    let phones = devices();
    let mut targets = json!({});
    let mut add = |user: &str, filter: &str| -> Result<()> {
        let names = c["recipients"][user]
            .as_array()
            .ok_or_else(|| anyhow::anyhow!("user"))?;
        for name in names.iter().filter_map(V::as_str) {
            if (filter.is_empty() || filter.split(',').any(|x| x == name))
                && (device.is_empty() || device.split(',').any(|x| x == name))
                && let Some(hash) = phones[name].as_str()
            {
                targets[hash] = json!(user);
            }
        }
        Ok(())
    };
    for key in user.split(',') {
        if let Some(members) = groups[key]["users"].as_array() {
            for m in members.iter().filter(|m| m["disabled"] == false) {
                add(s(m, "user"), s(m, "device"))?
            }
        } else {
            add(key, "")?
        }
    }
    ensure!(
        targets.as_object().is_some_and(|m| !m.is_empty()),
        "no devices"
    );
    Ok(targets)
}
fn glances(db: &Connection, targets: &V, q: &Map) -> Result<V> {
    let mut updates = json!({});
    for k in ["title", "text", "subtext", "count", "percent"] {
        if let Some(x) = q.get(k) {
            ensure!(x.chars().count() <= 100, "length");
            updates[k] = if !x.is_empty() && matches!(k, "count" | "percent") {
                let n = x.parse::<i64>()?;
                ensure!(k != "percent" || (0..=100).contains(&n), "percent");
                json!(n)
            } else {
                json!(x)
            }
        }
    }
    ensure!(updates.is_object() && updates != json!({}), "no updates");
    for hash in targets.as_object().unwrap().keys() {
        let key = format!("glance:{hash}");
        let mut g = store::get(db, &key);
        for (k, v) in updates.as_object().unwrap() {
            g[k] = v.clone()
        }
        store::put(db, &key, &g, i64::MAX)?;
    }
    Ok(json!({}))
}
pub fn register(db: &Connection, v: &V) -> Result<()> {
    let receipt = s(v, "receipt");
    let end = v["_end"].as_i64().unwrap();
    let state = json!({"receipt":receipt,"acknowledged":0,"acknowledged_at":0,"acknowledged_by":"","acknowledged_by_device":"","last_delivered_at":now(),"expired":0,"expires_at":end,"called_back":0,"called_back_at":0,
 "_message":v["id"],"_app":v["_app"],"_tags":v["tags"],"_retry":v["_retry"],"_count":0,"_callback":v["_callback"]});
    store::put(db, &format!("receipt:{receipt}"), &state, end + 604800)
}
pub fn receipt(db: &Connection, id: &str) -> V {
    let mut r = store::get(db, &format!("receipt:{id}"));
    if r.is_object() && r["expires_at"].as_i64() <= Some(now()) {
        r["expired"] = json!(1)
    }
    r
}
pub fn ack(db: &Connection, v: &V, hash: &str, who: &str) -> Result<bool> {
    let id = s(v, "receipt");
    let mut r = receipt(db, id);
    if r["expired"] != 0 || r["acknowledged"] != 0 {
        return Ok(false);
    }
    r["acknowledged"] = json!(1);
    r["acknowledged_at"] = json!(now());
    r["acknowledged_by"] = v["_devices"][hash].clone();
    r["acknowledged_by_device"] = json!(who);
    store::put(db, &format!("receipt:{id}"), &r, now() + 604800)?;
    Ok(true)
}
fn all_receipts(db: &Connection) -> Result<Vec<String>> {
    let mut stmt = db.prepare("SELECT substr(key,9) FROM state WHERE key LIKE 'receipt:%'")?;
    Ok(stmt
        .query_map([], |r| r.get(0))?
        .collect::<rusqlite::Result<_>>()?)
}
pub fn tick(h: &Hub, db: &Connection, due: &mut Vec<V>) -> Result<()> {
    for id in all_receipts(db)? {
        let mut r = receipt(db, &id);
        let key = format!("receipt:{id}");
        if r["acknowledged"] == 1 {
            let url = s(&r, "_callback").to_string();
            if url.is_empty()
                || r["called_back"] == 1
                || r["_next"].as_i64() > Some(now())
                || r["acknowledged_at"].as_i64() < Some(now() - 3600)
            {
                continue;
            }
            r["_next"] = json!(now() + 60);
            store::put(db, &key, &r, now() + 604800)?;
            let h = h.clone();
            tokio::spawn(async move {
                if push::callback(&url, store::public(r.clone())).await.is_ok() {
                    r["called_back"] = json!(1);
                    r["called_back_at"] = json!(now());
                    let _ = store::put(&h.db.lock().unwrap(), &key, &r, now() + 604800);
                }
            });
        } else if r["expired"] == 0
            && r["_count"].as_i64() < Some(50)
            && r["last_delivered_at"].as_i64().unwrap() + r["_retry"].as_i64().unwrap() <= now()
        {
            if let Ok(msg) = store::message(db, s(&r, "_message")) {
                due.push(msg)
            }
            r["_count"] = json!(r["_count"].as_i64().unwrap() + 1);
            r["last_delivered_at"] = json!(now());
            store::put(db, &key, &r, now() + 604800)?;
        }
    }
    Ok(())
}
fn receipts(db: &Connection, route: &str, post: bool, app: &str) -> Result<V> {
    let parts: Vec<_> = route.split('/').collect();
    let ids = match parts.as_slice() {
        ["receipts", id] if !post => vec![id.to_string()],
        ["receipts", id, "cancel"] if post => vec![id.to_string()],
        ["receipts", "cancel_by_tag", tag] if post => all_receipts(db)?
            .into_iter()
            .filter(|id| {
                let r = receipt(db, id);
                r["_app"] == app
                    && r["_tags"]
                        .as_array()
                        .is_some_and(|a| a.contains(&json!(tag)))
            })
            .collect(),
        _ => bail!("route"),
    };
    for id in ids {
        let mut r = receipt(db, &id);
        ensure!(r["_app"] == app, "receipt");
        if !post {
            return Ok(store::public(r));
        }
        r["expired"] = json!(1);
        store::put(db, &format!("receipt:{id}"), &r, now() + 604800)?;
    }
    Ok(json!({}))
}
fn message(h: &Hub, app: &str, targets: V, q: &Map, file: Option<Vec<u8>>) -> Result<V> {
    let val = |k: &str| q.get(k).map_or("", String::as_str);
    let number = |k: &str, default: i64| q.get(k).map_or(Ok(default), |v| v.parse::<i64>());
    let p = number("priority", 0)?;
    let ttl = if p == 2 {
        604800
    } else {
        number("ttl", 604800)?
    };
    ensure!(
        (-2..=2).contains(&p) && (1..=31536000).contains(&ttl),
        "priority or ttl"
    );
    ensure!(
        (1..=1024).contains(&val("message").chars().count())
            && val("title").chars().count() <= 250
            && val("url").len() <= 512
            && val("url_title").chars().count() <= 100,
        "length"
    );
    ensure!(val("url").is_empty() || push::safe_link(val("url")), "url");
    ensure!(
        val("sound").is_empty() || sounds().get(val("sound")).is_some(),
        "sound"
    );
    let mut v = json!({"event":"message","id":id(12),"topic":"pushover","priority":p+3,"time":now(),"timestamp":number("timestamp",now())?,"expires":now()+ttl,"message":val("message"),"title":val("title"),"click":val("url"),"url_title":val("url_title"),"sound":val("sound"),"html":stream::yes(val("html")),"monospace":stream::yes(val("monospace")),"_devices":targets,"_app":app});
    if let Some(bytes) = &file {
        ensure!(bytes.len() <= FILE, "file");
        ntfy::upload(
            &mut v,
            q.get("filename").map_or("image.jpg", String::as_str),
            bytes.len(),
        )?;
    }
    let mut result = json!({});
    if p == 2 {
        let retry = number("retry", 0)?;
        let expire = number("expire", 0)?;
        ensure!(
            (30..=10800).contains(&retry) && (1..=10800).contains(&expire),
            "retry or expire"
        );
        let callback = val("callback");
        if !callback.is_empty() {
            ensure!(
                push::safe_link(callback)
                    && config()["callback_hosts"]
                        .as_array()
                        .is_some_and(|a| a.contains(&json!(
                            url::Url::parse(callback)
                                .ok()
                                .and_then(|u| u.domain().map(String::from))
                        ))),
                "callback"
            );
        }
        v["tags"] = json!(val("tags").split(',').collect::<Vec<_>>());
        v["_callback"] = json!(callback);
        v["_retry"] = json!(retry);
        v["_end"] = json!(now() + expire);
        v["receipt"] = json!(id(30));
        result["receipt"] = v["receipt"].clone();
    }
    store::publish(h, v, file, true)?;
    Ok(result)
}
fn dispatch(
    h: &Hub,
    app: &str,
    route: &str,
    post: bool,
    q: &Map,
    file: Option<Vec<u8>>,
) -> Result<V> {
    let db = h.db.lock().unwrap();
    store::init(&db)?;
    match route {
        "sounds" => return Ok(json!({"sounds":sounds()})),
        "apps/limits" => return Ok(json!({})),
        _ if route == "groups" || route.starts_with("groups/") => {
            return groups(&db, app, route, post, q);
        }
        _ if route.starts_with("receipts/") => return receipts(&db, route, post, app),
        _ => {}
    }
    ensure!(post, "method");
    let targets = recipients(
        &db,
        app,
        q.get("user").map_or("", String::as_str),
        q.get("device").map_or("", String::as_str),
    )?;
    match route {
        "users/validate" => Ok(
            json!({"devices":targets.as_object().unwrap().keys().filter_map(|hash|device(hash)).collect::<Vec<_>>(),"licenses":[]}),
        ),
        "glances" => glances(&db, &targets, q),
        "messages" => {
            drop(db);
            message(h, app, targets, q, file)
        }
        _ => bail!("route"),
    }
}
fn failure() -> Response {
    (StatusCode::BAD_REQUEST,Json(json!({"status":0,"request":id(32),"errors":["invalid token, recipient or parameters"]}))).into_response()
}
pub async fn handle(State(h): State<Hub>, req: Request) -> Response {
    let Some(route) = req.uri().path()[3..]
        .strip_suffix(".json")
        .map(String::from)
    else {
        return failure();
    };
    let post = req.method() == "POST";
    if !post && req.method() != "GET" {
        return failure();
    }
    static READERS: tokio::sync::Semaphore = tokio::sync::Semaphore::const_new(4);
    let (q, file) = if post {
        let Ok(_permit) = READERS.try_acquire() else {
            return err(429, "too many uploads");
        };
        match tokio::time::timeout(Duration::from_secs(10), read(req, route == "messages")).await {
            Err(_) => return err(408, "upload timeout"),
            Ok(Err(LARGE)) => return err(413, "too big"),
            Ok(Err(_)) => return failure(),
            Ok(Ok(input)) => input,
        }
    } else {
        (query(req.uri().query().unwrap_or_default()), None)
    };
    let app = digest(q.get("token").map_or("", String::as_str));
    if config()["apps"][&app] != true {
        return failure();
    }
    if !h.permitted(&app) {
        return err(429, "rate exceeded");
    }
    let reset = (now() / 2592000 + 1) * 2592000;
    let key = format!("quota:{app}");
    let charge = route == "messages" && post;
    let left = {
        let db = h.db.lock().unwrap();
        if store::init(&db).is_err() {
            return failure();
        }
        let used = store::get(&db, &key).as_i64().unwrap_or(0);
        if charge && (used >= 10000 || store::put(&db, &key, &json!(used + 1), reset).is_err()) {
            return err(429, "quota exceeded");
        }
        10000 - used - i64::from(charge)
    };
    let Ok(mut v) = dispatch(&h, &app, &route, post, &q, file) else {
        if charge {
            let db = h.db.lock().unwrap();
            let n = store::get(&db, &key).as_i64().unwrap_or(1);
            let _ = store::put(&db, &key, &json!(n - 1), reset);
        }
        return failure();
    };
    if route == "apps/limits" {
        v = json!({"limit":10000,"remaining":left,"reset":reset})
    }
    v["request"] = json!(id(32));
    v["status"] = json!(1);
    (
        [
            ("x-limit-app-limit", "10000".to_owned()),
            ("x-limit-app-remaining", left.to_string()),
            ("x-limit-app-reset", reset.to_string()),
        ],
        Json(v),
    )
        .into_response()
}
