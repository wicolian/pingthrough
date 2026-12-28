use super::*;

pub async fn look(req: Request) -> Response {
    static ASSETS: &[(&str, &str, &[u8])] = include!(concat!(env!("OUT_DIR"), "/look.rs"));
    let Some(&(_, mime, bytes)) = ASSETS.iter().find(|(path, _, _)| *path == req.uri().path())
    else {
        return err(404, "not found");
    };
    (
        [
            ("content-type", mime),
            ("cache-control", "public, max-age=3600"),
        ],
        bytes,
    )
        .into_response()
}

pub async fn web(req: Request) -> Response {
    let rest = &req.uri().path()[3..];
    let (status, mime, data): (StatusCode, _, &[u8]) = match rest {
        "sw.js" => (
            StatusCode::OK,
            "text/javascript",
            include_bytes!("../../pingthrough_files/sw.js"),
        ),
        "icon-180.png" => (
            StatusCode::OK,
            "image/png",
            include_bytes!("../../pingthrough_files/icon-180.png"),
        ),
        "icon-512.png" => (
            StatusCode::OK,
            "image/png",
            include_bytes!("../../pingthrough_files/icon-512.png"),
        ),
        _ => {
            let Some((token, file)) = rest.split_once('/') else {
                return err(404, "not found");
            };
            let paired = device(&digest(token)).is_some();
            match file {
                "" => (
                    if paired {
                        StatusCode::OK
                    } else {
                        StatusCode::FORBIDDEN
                    },
                    "text/html; charset=utf-8",
                    include_bytes!("../../pingthrough_files/yesno.html"),
                ),
                "app.webmanifest" if paired => (
                    StatusCode::OK,
                    "application/manifest+json",
                    include_bytes!("../../pingthrough_files/app.webmanifest"),
                ),
                _ => return err(404, "not found"),
            }
        }
    };
    (status, [("content-type", mime)], data).into_response()
}
pub fn visible(hash: &str, v: &V) -> bool {
    phone_can(hash, s(v, "topic")) && (v["_devices"].is_null() || v["_devices"].get(hash).is_some())
}
pub fn item(h: &Hub, hash: &str, v: V) -> V {
    let mut v = store::public(v);
    let db = h.db.lock().unwrap();
    v["read"] = json!(store::get(&db, &format!("read:{hash}:{}", s(&v, "id"))) == true);
    if let Some(id) = v["receipt"].as_str() {
        let receipt = pushover::receipt(&db, id);
        // A missing receipt must never reopen an expired alarm.
        v["receipt"] = json!({
            "id": id,
            "acknowledged": receipt["acknowledged"] == 1,
            "expired": receipt["expired"] != 0,
            "by": s(&receipt, "acknowledged_by_device"),
        });
    }
    match s(&v, "event") {
        "message_clear" => v["event"] = json!("clear"),
        "message_delete" => v["event"] = json!("delete"),
        _ => {}
    }
    v
}
fn clock(value: &str) -> Option<i64> {
    let (a, b) = value.split_once(':')?;
    let h = a.parse::<i64>().ok()?;
    let m = b.parse::<i64>().ok()?;
    ((0..24).contains(&h) && (0..60).contains(&m) && a.len() == 2 && b.len() == 2)
        .then_some(h * 60 + m)
}
fn pref(db: &Connection, hash: &str, topic: &str) -> V {
    let v = store::get(db, &format!("pref:{hash}:{topic}"));
    json!({"topic":topic,"mute":v["mute"]==true,"quiet":v["quiet"]})
}
pub fn alert(h: &Hub, hash: &str, v: &V) -> bool {
    if !visible(hash, v) || v["priority"] == 1 {
        return false;
    }
    let p = pref(&h.db.lock().unwrap(), hash, s(v, "topic"));
    if p["mute"] == true {
        return false;
    }
    if v["priority"].as_i64() >= Some(4) {
        return true;
    }
    let q = &p["quiet"];
    if let (Some(a), Some(b)) = (q[0].as_str().and_then(clock), q[1].as_str().and_then(clock)) {
        let t = (now() / 60) % 1440;
        return if a < b {
            t < a || t >= b
        } else {
            t >= b && t < a
        };
    }
    true
}
fn topics(h: &Hub, hash: &str) -> Result<V> {
    let db = h.db.lock().unwrap();
    store::init(&db)?;
    let mut names = std::collections::BTreeSet::new();
    for v in store::replay(&db, false)? {
        if visible(hash, &v) {
            names.insert(s(&v, "topic").to_string());
        }
    }
    let prefix = format!("pref:{hash}:");
    let mut stmt = db.prepare("SELECT key FROM state WHERE key LIKE ?")?;
    for key in stmt.query_map([format!("{prefix}%")], |r| r.get::<_, String>(0))? {
        let k = key?;
        let t = &k[prefix.len()..];
        if phone_can(hash, t) {
            names.insert(t.into());
        }
    }
    Ok(json!({"topics":names.iter().map(|t|pref(&db,hash,t)).collect::<Vec<_>>()}))
}
fn update(h: &Hub, hash: &str, who: &str, op: &str, d: &V) -> Result<Response> {
    let db = h.db.lock().unwrap();
    store::init(&db)?;
    if op == "topics" {
        let t = s(d, "topic");
        let q = &d["quiet"];
        ensure!(
            valid(t)
                && phone_can(hash, t)
                && d["mute"].is_boolean()
                && (q.is_null()
                    || q.as_array()
                        .is_some_and(|a| a.len() == 2
                            && a.iter().all(|x| x.as_str().and_then(clock).is_some()))),
            "bad preference"
        );
        store::put(
            &db,
            hash,
            &format!("pref:{hash}:{t}"),
            &json!({"mute":d["mute"],"quiet":q}),
            i64::MAX,
        )?;
    } else {
        let id = s(d, "id");
        ensure!(valid(id) && who.len() <= 128, "invalid ID");
        let v = store::message(&db, id)?;
        ensure!(visible(hash, &v), "denied");
        let until = v["expires"].as_i64().unwrap_or(now());
        match op {
            "read" => store::put(&db, hash, &format!("read:{hash}:{id}"), &json!(true), until)?,
            "act" => {
                ensure!(
                    v["actions"]
                        .as_array()
                        .is_some_and(|a| a.iter().any(|x| x["id"] == d["action"])),
                    "unknown action"
                );
                store::put(
                    &db,
                    hash,
                    &format!("act:{id}"),
                    &json!({"id":id,"action":d["action"],"device":who,"time":now()}),
                    until,
                )?;
            }
            "ack" => {
                if !pushover::ack(h, &db, &v, hash, who)? {
                    return Ok(err(409, "receipt closed"));
                }
            }
            _ => return Ok(err(404, "not found")),
        }
    }
    Ok(json(json!({"ok":true})))
}
pub async fn handle(State(h): State<Hub>, req: Request) -> Response {
    let Some((token, op)) = req.uri().path()[3..].split_once('/') else {
        return err(403, "unknown device");
    };
    let hash = digest(token);
    let Some(who) = device(&hash) else {
        return err(403, "unknown device");
    };
    if !h.permitted(&hash) {
        return err(429, "slow down");
    }
    let q = query(req.uri().query().unwrap_or_default());
    if req.method() == "GET" || req.method() == "HEAD" {
        if matches!(op, "feed" | "topics") {
            let Some(permit) = limits::HISTORY.take(&hash, 1) else {
                return err(429, "history limit");
            };
            let result = if op == "topics" {
                topics(&h, &hash)
            } else {
                stream::history(&h,&q,|v|visible(&hash,v)&&v["time"].as_i64()<=Some(now()))
                    .map(|rows|json!({"messages":rows.into_iter().map(|v|item(&h,&hash,v)).collect::<Vec<_>>()}))
            };
            return match result {
                Ok(data) => limits::held(data.to_string().into_bytes(), permit, "application/json"),
                Err(_) => err(500, "history unavailable"),
            };
        }
        return match op {
            "now" => {
                let mut page = h.questions.lock().unwrap().seen(&who, push::public(&h.key));
                let latest = h.alerts.lock().unwrap().get(&hash).map(|m| m.0.clone());
                if let Some(v) = latest
                    && v["expires"].as_i64() > Some(now())
                    && alert(&h, &hash, &v)
                {
                    page["notification"] = json!({"id":v["id"],"topic":v["topic"],"message":v["message"],"silent":v["priority"]==2||v["sound"]=="none"});
                }
                json(page)
            }
            "stream" => stream::subscribe(h, hash, String::new(), "stream".into(), q, req).await,
            "glances" => {
                let g = store::get(&h.db.lock().unwrap(), &format!("glance:{hash}"));
                json(json!({"glances":if g.is_null(){json!({})}else{g}}))
            }
            _ if op.starts_with("file/") => store::download(&h, &hash, true, &op[5..]),
            _ => err(404, "not found"),
        };
    }
    if req.method() != "POST"
        || header(req.headers(), "content-type").split(';').next() != Some("application/json")
    {
        return err(403, "JSON required");
    }
    let op = op.to_owned();
    let (body, _) = match upload::topic_body(req.into_body(), &hash, limits::META).await {
        Ok(input) => input,
        Err(status) => return err(status.as_u16(), "request limit"),
    };
    let Ok(d) = limits::json_tree(&body) else {
        return err(400, "invalid JSON");
    };
    if device(&hash).as_ref() != Some(&who) {
        return err(403, "removed");
    }
    match op.as_str() {
        "answer" => {
            if h.questions.lock().unwrap().answer(&d, &who) {
                json(json!({"ok":true}))
            } else {
                err(409, "answer refused")
            }
        }
        "push" => {
            if !push::endpoint(s(&d, "endpoint")) {
                return err(400, "unknown service");
            }
            if save(
                &push::subscription(&hash),
                d["endpoint"].to_string().as_bytes(),
            )
            .is_err()
            {
                return err(500, "cannot save");
            }
            json(json!({"ok":true}))
        }
        _ => update(&h, &hash, &who, &op, &d).unwrap_or_else(|e| {
            if e.is::<limits::Capacity>() {
                err(429, "capacity reached")
            } else {
                err(400, "invalid operation")
            }
        }),
    }
}
