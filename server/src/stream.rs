use super::*;
use axum::extract::{
    FromRequestParts,
    ws::{Message, WebSocketUpgrade},
};
use futures_util::{StreamExt, pin_mut};

// Charge at least one of 128 publisher slots, even for tiny messages.
// Each broadcast receiver shares the same Arc and therefore the same lease.
pub fn reserve(v: &V, bytes: usize) -> Result<limits::Lease> {
    limits::EVENTS
        .take(s(v, "_owner"), bytes.max(31_250))
        .ok_or_else(|| limits::Capacity.into())
}
pub fn seconds(raw: &str) -> Option<i64> {
    let (n, unit) = raw.split_at_checked(raw.find(|c: char| !c.is_ascii_digit())?)?;
    n.parse::<i64>().ok()?.checked_mul(match unit {
        "s" | "sec" => 1,
        "m" | "min" => 60,
        "h" => 3600,
        "d" => 86400,
        _ => return None,
    })
}
pub fn yes(raw: &str) -> bool {
    matches!(raw, "1" | "yes" | "true" | "on")
}
pub fn matches(v: &V, q: &Map) -> bool {
    for k in ["id", "message", "title"] {
        if q.get(k).is_some_and(|x| v[k] != *x) {
            return false;
        }
    }
    if let Some(p) = q.get("priority")
        && !p
            .split(',')
            .any(|x| ntfy::priority(x) == v["priority"].as_i64())
    {
        return false;
    }
    if let Some(t) = q.get("tags")
        && !t
            .split(',')
            .all(|x| v["tags"].as_array().is_some_and(|a| a.contains(&json!(x))))
    {
        return false;
    }
    true
}
pub fn history(h: &Hub, q: &Map, accept: impl Fn(&V) -> bool) -> Result<Vec<V>> {
    let mut all = store::replay(
        &h.db.lock().unwrap(),
        q.get("scheduled").is_some_and(|v| yes(v)),
    )?;
    let since = q.get("since").map_or("all", String::as_str);
    if !matches!(since, "all" | "latest") {
        if let Some(i) = all.iter().position(|v| v["id"] == since) {
            all.drain(..=i);
        } else if let Some(t) = seconds(since)
            .map(|s| now() - s)
            .or_else(|| since.parse().ok())
        {
            all.retain(|v| v["time"].as_i64() >= Some(t))
        }
    }
    all.retain(|v| accept(v) && matches(v, q));
    if since == "latest" {
        all = all.into_iter().rev().take(1).collect()
    }
    Ok(all)
}
fn format_event(v: V, kind: &str) -> String {
    match kind {
        "sse" if v["event"] == "message" => format!("data: {v}\n\n"),
        "sse" => format!("event: {}\ndata: {v}\n\n", s(&v, "event")),
        "raw" => format!("{}\n", s(&v, "message").replace(['\n', '\r'], " ")),
        "ws" => v.to_string(),
        _ => format!("{v}\n"),
    }
}
pub async fn subscribe(
    h: Hub,
    who: String,
    topics: String,
    kind: String,
    q: Map,
    req: Request,
) -> Response {
    let phone = kind == "stream";
    let mut q = q;
    if phone {
        q.remove("scheduled");
    }
    if topics.len() > 2048
        || topics.split(',').count() > 32
        || (!phone && !topics.split(',').all(valid))
    {
        return err(400, "invalid topic list");
    }
    q.retain(|k, _| {
        matches!(
            k.as_str(),
            "id" | "message" | "title" | "priority" | "tags" | "poll" | "since" | "scheduled"
        )
    });
    if q.iter().any(|(k, v)| {
        v.len()
            > match k.as_str() {
                "message" => 4096,
                "title" => 1024,
                "tags" => 512,
                _ => 64,
            }
    }) || q.get("tags").is_some_and(|v| v.split(',').count() > 32)
    {
        return err(400, "filter too long");
    }
    let poll = q.get("poll").is_some_and(|v| yes(v));
    let valid = move |who: &str, topics: &str| {
        if phone {
            device(who).is_some()
        } else {
            topics.split(',').all(|t| allows(who, t, "r"))
        }
    };
    if !valid(&who, &topics) {
        return err(403, "denied");
    }
    let Some(stream_slot) = limits::STREAMS.take(&who, 1) else {
        return err(429, "stream limit");
    };
    let history_slot = if poll || q.contains_key("since") {
        let Some(slot) = limits::HISTORY.take(&who, 1) else {
            return err(429, "history limit");
        };
        Some(slot)
    } else {
        None
    };
    let mut rx = h.events.subscribe();
    let mut changes = phone.then(|| h.questions.lock().unwrap().subscribe());
    let body = async_stream::stream! {
        let _stream_slot=stream_slot;
        let accept = |v: &V| if phone {
            phone::visible(&who, v)
        } else {
            v["_devices"].is_null() && topics.split(',').any(|t| t == v["topic"])
        };
        let output = |v: V| if phone { phone::item(&h, &who, v) } else { store::public(v) };
        let control = |event: &str| json!({"id": id(12), "event": event, "time": now(), "topic": topics});
        if !poll { yield format_event(control("open"), &kind) }
        let mut overlapping = 0;
        let mut replayed = std::collections::HashSet::new();
        if let Some(_history_slot)=history_slot {
            let Ok(rows) = history(&h, &q, accept) else { return };
            overlapping = rx.len();
            for v in rows {
                if !valid(&who, &topics) { return }
                if overlapping>0 {replayed.insert(s(&v, "id").to_owned());}
                yield format_event(output(v), &kind)
            }
        }
        if poll { return }
        loop {
            let next = tokio::time::timeout(Duration::from_secs(15), rx.recv());
            let result = if let Some(changes) = changes.as_mut() {
                tokio::select! {
                    _ = changes.recv() => None,
                    event = next => Some(event),
                }
            } else {
                Some(next.await)
            };
            if !valid(&who, &topics) { break }
            let Some(result) = result else {
                // A lagged phone needs the same refresh as a current one.
                yield json!({"event":"questions"}).to_string() + "\n";
                continue;
            };
            match result {
                Err(_) => yield format_event(control("keepalive"), &kind),
                Ok(Err(_)) => break,
                Ok(Ok(event)) => {
                    let v=&event.0;
                    // Only records queued before the snapshot can be duplicates.
                    // A later emergency retry deliberately has the same message ID.
                    let duplicate = overlapping > 0 && replayed.contains(s(v,"id"));
                    if overlapping>0 {
                        overlapping-=1;
                        if overlapping==0 {replayed=std::collections::HashSet::new();}
                    }
                    if !duplicate && accept(v) && matches(v, &q) {
                        let line = format_event(output(v.clone()), &kind);
                        drop(event);
                        yield line
                    }
                }
            }
        }
    };
    let format = req.uri().path().rsplit('/').next().unwrap_or("");
    if format == "ws" {
        let (mut parts, _) = req.into_parts();
        let Ok(ws) = WebSocketUpgrade::from_request_parts(&mut parts, &()).await else {
            return err(400, "websocket upgrade required");
        };
        // These streams send events. Clients need only send control frames.
        return ws.max_frame_size(65536).max_message_size(65536).on_upgrade(move |mut socket| async move {
            pin_mut!(body);
            loop {
                tokio::select! {
                    msg = body.next() => {
                        let Some(line) = msg else { break };
                        if socket.send(Message::Text(line.into())).await.is_err() { break }
                    },
                    msg = socket.recv() => if matches!(msg, None | Some(Err(_) | Ok(Message::Close(_)))) {
                        break
                    }
                }
            }
        });
    }
    let mime = match format {
        "sse" => "text/event-stream",
        "raw" => "text/plain",
        _ => "application/x-ndjson",
    };
    (
        [("content-type", mime), ("x-accel-buffering", "no")],
        Body::from_stream(body.map(Ok::<_, std::convert::Infallible>)),
    )
        .into_response()
}
