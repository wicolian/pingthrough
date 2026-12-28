use super::*;

pub fn priority(p: &str) -> Option<i64> {
    Some(match p {
        "1" | "min" => 1,
        "2" | "low" => 2,
        "" | "3" | "default" => 3,
        "4" | "high" => 4,
        "5" | "urgent" | "max" => 5,
        _ => return None,
    })
}
fn canonical(k: &str) -> &str {
    match k.strip_prefix("x-").unwrap_or(k) {
        "m" => "message",
        "t" => "title",
        "prio" | "p" => "priority",
        "tag" | "ta" => "tags",
        "at" | "in" => "delay",
        "action" => "actions",
        "a" => "attach",
        "md" => "markdown",
        "file" | "f" => "filename",
        "up" => "unifiedpush",
        "po" => "poll",
        "si" => "since",
        "sched" => "scheduled",
        "sid" | "sequence-id" => "sequence_id",
        "tpl" => "template",
        key => key,
    }
}
fn params(req: &Request) -> Map {
    let mut out = Map::new();
    for (key, v) in req.headers() {
        if let Ok(raw) = std::str::from_utf8(v.as_bytes()) {
            out.insert(canonical(key.as_str()).into(), raw.into());
        }
    }
    for (k, v) in query(req.uri().query().unwrap_or_default()) {
        out.insert(canonical(&k.to_lowercase()).into(), v);
    }
    out
}
fn auth(req: &Request) -> Option<String> {
    let mut raw = header(req.headers(), "authorization").to_owned();
    if raw.is_empty() {
        let (_, auth) = url::form_urlencoded::parse(req.uri().query()?.as_bytes())
            .find(|(k, _)| k == "auth")?;
        let a = auth.trim_end_matches('=');
        raw = String::from_utf8(
            URL_SAFE_NO_PAD
                .decode(a)
                .or_else(|_| STANDARD.decode(auth.as_bytes()))
                .ok()?,
        )
        .ok()?;
    }
    let c = config();
    let (user, token) = if let Some(b) = raw.strip_prefix("Basic ") {
        let pair = String::from_utf8(STANDARD.decode(b).ok()?).ok()?;
        let (name, token) = pair.split_once(':')?;
        (name.to_string(), token.to_string())
    } else {
        (String::new(), raw.strip_prefix("Bearer ")?.into())
    };
    let hash = digest(&token);
    let owner = c["tokens"][&hash].as_str()?;
    (user.is_empty() || user == owner).then_some(hash)
}
pub fn tags(raw: &str) -> Result<V> {
    ensure!(
        raw.len() <= 512 && raw.split(',').count() <= 32,
        "too many tags"
    );
    Ok(json!(
        raw.split(',')
            .map(str::trim)
            .filter(|t| !t.is_empty())
            .collect::<Vec<_>>()
    ))
}
fn actions(raw: &str) -> Result<V> {
    ensure!(raw.len() <= 8192, "actions too large");
    let mut list: Vec<V> = if raw.trim_start().starts_with('[') {
        serde_json::from_str(raw)?
    } else {
        raw.split(';')
            .map(|row| -> Result<V> {
                let mut fields = row.split(',').map(str::trim);
                let kind = fields.next().unwrap_or("");
                let mut a = json!({"action":kind,"label":fields.next()});
                if kind != "broadcast" {
                    a[if kind == "copy" { "value" } else { "url" }] = json!(fields.next())
                }
                for field in fields {
                    let (k, v) = field
                        .split_once('=')
                        .ok_or_else(|| anyhow::anyhow!("bad field"))?;
                    if let Some((group, name)) = k.split_once('.') {
                        ensure!(matches!(group, "headers" | "extras"), "bad field");
                        a[group][name] = json!(v)
                    } else if k == "clear" {
                        a[k] = json!(stream::yes(v))
                    } else if matches!(k, "method" | "body" | "intent") {
                        a[k] = json!(v)
                    }
                }
                Ok(a)
            })
            .collect::<Result<_>>()?
    };
    ensure!(list.len() <= 3, "too many actions");
    for a in &mut list {
        // Do not persist arbitrary JSON subtrees. The stored envelope itself
        // adds nesting, so even parseable input may otherwise break replay.
        let fields = a
            .as_object_mut()
            .ok_or_else(|| anyhow::anyhow!("action object required"))?;
        fields.retain(|k, _| {
            matches!(
                k.as_str(),
                "action"
                    | "label"
                    | "url"
                    | "method"
                    | "body"
                    | "intent"
                    | "value"
                    | "headers"
                    | "extras"
                    | "clear"
            )
        });
        for (name, value) in fields {
            let valid = match name.as_str() {
                "headers" | "extras" => value.as_object().is_some_and(|map| {
                    map.len() <= 16
                        && map.iter().all(|(k, v)| {
                            k.len() <= 128 && v.as_str().is_some_and(|text| text.len() <= 1024)
                        })
                }),
                "clear" => value.is_boolean(),
                _ => value.as_str().is_some_and(|v| {
                    v.len()
                        <= match name.as_str() {
                            "label" | "intent" => 256,
                            "action" | "method" => 16,
                            "url" => 2048,
                            _ => 4096,
                        }
                }),
            };
            ensure!(valid, "invalid action field");
        }
        ensure!(!s(a, "label").is_empty(), "missing label");
        match s(a, "action") {
            "view" | "http" => ensure!(push::safe_link(s(a, "url")), "invalid link"),
            "copy" => ensure!(a["value"].is_string(), "missing copy text"),
            "broadcast" => {}
            _ => bail!("unknown action"),
        }
        a["id"] = json!(id(12));
    }
    Ok(json!(list))
}
fn render(pattern: &str, data: &V) -> Result<String> {
    const LIMIT: usize = 4096;
    const MAX_FILTERS: usize = 8;
    let mut out = String::new();
    let mut tail = pattern;
    while let Some((prefix, rest)) = tail.split_once("{{") {
        ensure!(prefix.len() <= LIMIT - out.len(), "too big");
        out += prefix;
        let (expr, after) = rest
            .split_once("}}")
            .ok_or_else(|| anyhow::anyhow!("template"))?;
        let mut parts = expr.split('|').map(str::trim);
        let mut field = data;
        for k in parts
            .next()
            .unwrap_or("")
            .strip_prefix('.')
            .ok_or_else(|| anyhow::anyhow!("field"))?
            .split('.')
        {
            field = &field[k]
        }
        if let Some(text) = field.as_str() {
            ensure!(text.len() <= LIMIT, "too big");
        }
        let mut value = if field.is_null() {
            String::new()
        } else {
            field
                .as_str()
                .map(str::to_owned)
                .unwrap_or_else(|| field.to_string())
        };
        ensure!(value.len() <= LIMIT, "too big");
        for (i, f) in parts.enumerate() {
            ensure!(i < MAX_FILTERS, "too many template filters");
            value = match f {
                "upper" => value.to_uppercase(),
                "lower" => value.to_lowercase(),
                "trim" => value.trim().into(),
                "quote" => json!(value).to_string(),
                _ => bail!("unknown function"),
            };
            ensure!(value.len() <= LIMIT, "too big");
        }
        ensure!(value.len() <= LIMIT - out.len(), "too big");
        out += &value;
        tail = after;
    }
    ensure!(tail.len() <= LIMIT - out.len(), "too big");
    Ok(out + tail)
}
pub fn filename(name: &str) -> bool {
    !name.is_empty()
        && name.len() <= 200
        && !name.starts_with('.')
        && !name.contains("..")
        && name
            .chars()
            .all(|c| c.is_alphanumeric() || " ._-".contains(c))
}
pub fn upload(v: &mut V, name: &str, len: usize) -> Result<()> {
    ensure!(filename(name) && len <= 15 * 1024 * 1024, "invalid upload");
    ensure!(setting("url").len() <= 2000, "base URL too long");
    v["attachment"] = json!({"name":name,"size":len,"url":format!("{}/file/{}",setting("url"),s(v,"id")),"expires":v["expires"],"type":"application/octet-stream"});
    Ok(())
}
pub fn publish(h: &Hub, who: &str, topic: &str, mut q: Map, body: Bytes, event: &str) -> Result<V> {
    ensure!(
        valid(topic) && topic != "pushover" && allows(who, topic, "w"),
        "unavailable topic"
    );
    let get = |k: &str| q.get(k).map_or("", String::as_str);
    ensure!(
        get("template").len() <= 128 && get("message").len() <= limits::META,
        "field too long"
    );
    if !get("template").is_empty() {
        let data = limits::json_tree(&body)?;
        let template = config()["templates"][get("template")].clone();
        ensure!(
            stream::yes(get("template")) || template.is_object(),
            "template missing"
        );
        for k in ["message", "title", "priority"] {
            if let Some(pattern) = template[k]
                .as_str()
                .or_else(|| q.get(k).map(String::as_str))
            {
                q.insert(k.into(), render(pattern, &data)?);
            }
        }
    }
    let get = |k: &str| q.get(k).map_or("", String::as_str);
    let t = now();
    let due = match get("delay") {
        "" => t,
        raw => stream::seconds(raw)
            .and_then(|n| n.checked_add(t))
            .or_else(|| raw.parse().ok())
            .unwrap_or(0),
    };
    ensure!((t..=t + 2592000).contains(&due), "bad delay");
    let mut v = json!({"id":id(12),"topic":topic,"time":due,"expires":due+43200,"event":event,"priority":priority(get("priority")).ok_or_else(||anyhow::anyhow!("priority"))?});
    ensure!(
        get("title").len() <= 1024 && get("tags").len() <= 512,
        "too large"
    );
    for k in ["title", "click", "icon", "sequence_id"] {
        let x = get(k);
        if x.is_empty() {
            continue;
        }
        if matches!(k, "click" | "icon") {
            ensure!(push::safe_link(x), "invalid link")
        }
        if k == "sequence_id" {
            ensure!(valid(x), "invalid sequence")
        }
        v[k] = json!(x);
    }
    if event != "message" {
        ensure!(!get("sequence_id").is_empty(), "sequence required")
    }
    if !get("tags").is_empty() {
        v["tags"] = tags(get("tags"))?
    }
    if !get("actions").is_empty() {
        v["actions"] = actions(get("actions"))?
    }
    if stream::yes(get("markdown")) || get("content-type").starts_with("text/markdown") {
        v["content_type"] = json!("text/markdown")
    }
    let mut file = None;
    let mut text = get("message").to_owned();
    let name = get("filename");
    let link = get("attach");
    if !link.is_empty() {
        ensure!(push::safe_link(link), "invalid attachment");
        let name = if name.is_empty() { "attachment" } else { name };
        ensure!(filename(name), "invalid name");
        v["attachment"] = json!({"name":name,"url":link});
    } else if stream::yes(get("unifiedpush")) {
        if let Ok(raw) = std::str::from_utf8(&body) {
            text = raw.into()
        } else {
            v["encoding"] = json!("base64");
            text = STANDARD.encode(&body)
        }
    } else if !name.is_empty() || body.len() > 4096 || std::str::from_utf8(&body).is_err() {
        upload(
            &mut v,
            if name.is_empty() {
                "attachment.bin"
            } else {
                name
            },
            body.len(),
        )?;
        file = Some(body.to_vec());
    }
    if text.is_empty() && file.is_none() {
        text = String::from_utf8_lossy(&body).to_string()
    }
    if text.is_empty() {
        text = if v["attachment"].is_object() {
            "Attachment"
        } else {
            "triggered"
        }
        .into()
    }
    ensure!(text.len() <= 65536, "too big");
    v["message"] = json!(text);
    store::publish(
        h,
        who,
        v,
        file,
        !matches!(get("cache"), "0" | "no" | "false"),
    )
}
fn matrix(h: &Hub, who: &str, data: &V) -> Result<V> {
    let mut rejected = vec![];
    let base = setting("url") + "/";
    let targets = data["notification"]["devices"]
        .as_array()
        .ok_or_else(|| anyhow::anyhow!("devices"))?;
    ensure!(
        base.starts_with("https://") && targets.len() <= 32,
        "invalid gateway targets"
    );
    let mut seen = std::collections::HashSet::new();
    for d in targets {
        let key = s(d, "pushkey");
        let topic = key
            .strip_prefix(&base)
            .unwrap_or("")
            .split('?')
            .next()
            .unwrap_or("");
        let q = Map::from([("unifiedpush".into(), "1".into())]);
        let mut msg = data.clone();
        let mut target = d.clone();
        if !target.is_object() || !valid(topic) {
            rejected.push(key);
            continue;
        }
        if !seen.insert(topic) {
            continue;
        }
        target["pushkey"] = json!(format!("{base}{topic}"));
        msg["notification"]["devices"] = json!([target]);
        if publish(h, who, topic, q, msg.to_string().into(), "message").is_err() {
            rejected.push(key)
        }
    }
    Ok(json!({"rejected":rejected}))
}
pub fn fields(data: &V) -> Map {
    data.as_object()
        .into_iter()
        .flatten()
        .map(|(k, v)| {
            let value = if k == "tags" && v.is_array() {
                v.as_array()
                    .unwrap()
                    .iter()
                    .filter_map(V::as_str)
                    .collect::<Vec<_>>()
                    .join(",")
            } else {
                v.as_str()
                    .map(str::to_owned)
                    .unwrap_or_else(|| v.to_string())
            };
            (canonical(k).to_owned(), value)
        })
        .collect()
}
pub async fn handle(State(h): State<Hub>, req: Request) -> Response {
    let path = req.uri().path().trim_start_matches('/').to_owned();
    if matches!(
        path.as_str(),
        "ask" | "tell" | "code" | "inbox" | "auth" | "accounts" | "answer" | "p" | "p/"
    ) || path.starts_with("p/")
    {
        return err(404, "not found");
    }
    let Some(who) = auth(&req) else {
        return err(401, "token required");
    };
    if !h.permitted(&who) {
        return err(429, "slow down");
    }
    let parts = path.split('/').collect::<Vec<_>>();
    let mut q = params(&req);
    let method = req.method().clone();
    if method == "GET" {
        match parts.as_slice() {
            ["metrics"] if config()["users"][s(&config()["tokens"], &who)]["role"] == "admin" => {
                return format!("pingthrough_subscribers {}\n", h.events.receiver_count())
                    .into_response();
            }
            ["file", id] => return store::download(&h, &who, false, id),
            [topics, kind @ ("json" | "sse" | "raw" | "ws")] => {
                return stream::subscribe(h, who, topics.to_string(), kind.to_string(), q, req)
                    .await;
            }
            [_, "publish" | "send" | "trigger"] | [_, _, "clear" | "read" | "delete"] => {}
            _ => return err(404, "not found"),
        }
    } else if !matches!(method.as_str(), "PUT" | "POST" | "DELETE") {
        return err(405, "wrong method");
    }
    if method == "DELETE" && parts.len() != 2 {
        return err(400, "sequence required");
    }
    let envelope = path.is_empty() || path == "_matrix/push/v1/notify";
    if !envelope && !allows(&who, parts[0], "w") {
        return err(403, "denied");
    }
    let limit = if envelope
        || ["template", "attach", "unifiedpush"]
            .iter()
            .any(|key| q.contains_key(*key))
    {
        limits::META
    } else {
        15 * 1024 * 1024
    };
    let (mut body, _lease) = match upload::topic_body(req.into_body(), &who, limit).await {
        Ok(input) => input,
        Err(status) => return err(status.as_u16(), "request limit"),
    };
    let mut topic = parts[0].to_string();
    let mut event = "message";
    if path.is_empty() || path == "_matrix/push/v1/notify" {
        let Ok(data) = limits::json_tree(&body) else {
            return err(400, "invalid JSON");
        };
        if !path.is_empty() {
            return matrix(&h, &who, &data)
                .map(json)
                .unwrap_or_else(|_| err(400, "invalid Matrix notification"));
        }
        topic = s(&data, "topic").into();
        q.extend(fields(&data));
        body = Bytes::new();
    } else if parts.len() > 1 && (method != "GET" || parts.len() == 3) {
        q.insert("sequence_id".into(), parts[1].into());
        event = match (method.as_str(), parts.get(2).copied()) {
            ("DELETE", _) | (_, Some("delete")) => "message_delete",
            (_, Some("clear" | "read")) => "message_clear",
            (_, None) => "message",
            _ => return err(404, "not found"),
        };
    }
    if !allows(&who, &topic, "w") {
        return err(403, "denied");
    }
    publish(&h, &who, &topic, q, body, event)
        .map(json)
        .unwrap_or_else(|e| {
            if e.is::<limits::Capacity>() {
                err(429, "capacity reached")
            } else {
                err(400, "invalid publication")
            }
        })
}
