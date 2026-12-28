use super::*;

// Only published notifications and their delivery state enter this database.
pub fn open() -> Result<Connection> {
    let db = Connection::open(home().join("messages.sqlite"))?;
    fs::set_permissions(
        home().join("messages.sqlite"),
        fs::Permissions::from_mode(0o600),
    )?;
    if ready(&db) {
        db.pragma_update(None, "journal_mode", "WAL")?;
    }
    Ok(db)
}
fn ready(db: &Connection) -> bool {
    db.table_exists(None, "messages").unwrap_or(false)
}
pub fn init(db: &Connection) -> Result<()> {
    if ready(db) {
        return Ok(());
    }
    db.pragma_update(None, "journal_mode", "WAL")?;
    db.execute_batch(
        "CREATE TABLE IF NOT EXISTS messages(
 id TEXT PRIMARY KEY,topic TEXT,seq TEXT,due INTEGER,expires INTEGER,
 sent INTEGER,body TEXT,upload BLOB);
 CREATE INDEX IF NOT EXISTS pending ON messages(sent,due);
 CREATE INDEX IF NOT EXISTS expiry ON messages(expires);
 CREATE TABLE IF NOT EXISTS state(key TEXT PRIMARY KEY,value TEXT,expires INTEGER);",
    )?;
    Ok(())
}
pub fn get(db: &Connection, key: &str) -> V {
    db.query_row(
        "SELECT value FROM state WHERE key=? AND expires>?",
        params![key, now()],
        |r| r.get::<_, String>(0),
    )
    .ok()
    .and_then(|s| serde_json::from_str(&s).ok())
    .unwrap_or(V::Null)
}
pub fn put(db: &Connection, key: &str, v: &V, end: i64) -> Result<()> {
    db.execute(
        "INSERT OR REPLACE INTO state VALUES (?,?,?)",
        params![key, v.to_string(), end],
    )?;
    Ok(())
}
pub fn message(db: &Connection, id: &str) -> Result<V> {
    let raw: String = db.query_row(
        "SELECT body FROM messages WHERE id=? AND expires>? AND sent=1",
        params![id, now()],
        |r| r.get(0),
    )?;
    Ok(serde_json::from_str(&raw)?)
}
pub fn replay(db: &Connection, scheduled: bool) -> Result<Vec<V>> {
    if !ready(db) {
        return Ok(vec![]);
    }
    let mut stmt=db.prepare("SELECT body FROM messages WHERE expires>? AND (sent=1 OR ?) ORDER BY due DESC,rowid DESC LIMIT 10000")?;
    let mut out = vec![];
    let mut size = 0;
    for row in stmt.query_map(params![now(), scheduled], |r| r.get::<_, String>(0))? {
        let raw = row?;
        size += raw.len();
        if size > 10_000_000 {
            break;
        }
        out.push(serde_json::from_str(&raw)?);
    }
    out.reverse();
    Ok(out)
}
pub fn public(mut v: V) -> V {
    if let Some(o) = v.as_object_mut() {
        o.retain(|k, _| !k.starts_with('_'))
    }
    v
}
pub fn publish(h: &Hub, v: V, file: Option<Vec<u8>>, cache: bool) -> Result<V> {
    let topic = s(&v, "topic");
    let seq = s(&v, "sequence_id");
    let due = v["time"].as_i64().unwrap_or_default();
    let sent = due <= now();
    ensure!(
        cache || (sent && file.is_none() && seq.is_empty()),
        "cache required"
    );
    if cache {
        let mut db = h.db.lock().unwrap();
        init(&db)?;
        let tx = db.transaction()?;
        if !seq.is_empty() && v["event"] != "message_clear" {
            tx.execute(
                "DELETE FROM messages WHERE topic=?1 AND (seq=?2 OR id=?2)",
                params![topic, seq],
            )?;
        }
        if let Some(bytes) = &file {
            let usage: i64 = tx.query_row(
                "SELECT coalesce(sum(length(upload)),0) FROM messages",
                [],
                |r| r.get(0),
            )?;
            ensure!(
                usage + bytes.len() as i64 <= 100_000_000,
                "attachment storage full"
            );
        }
        tx.execute(
            "INSERT INTO messages VALUES(?,?,?,?,?,?,?,?)",
            params![
                s(&v, "id"),
                topic,
                seq,
                due,
                v["expires"].as_i64(),
                sent,
                v.to_string(),
                file
            ],
        )?;
        if !v["receipt"].is_null() {
            pushover::register(&tx, &v)?
        }
        tx.commit()?;
    }
    if sent {
        deliver(h, &v)
    }
    Ok(public(v))
}
pub fn deliver(h: &Hub, v: &V) {
    let _ = h.events.send(v.clone());
    if !s(v, "sequence_id").is_empty() {
        h.alerts.lock().unwrap().retain(|_, m| {
            m["topic"] != v["topic"]
                || (m["id"] != v["sequence_id"] && m["sequence_id"] != v["sequence_id"])
        });
    }
    if v["event"] == "message" {
        push::wake(h.clone(), Some(v), 3600)
    }
}
fn tick(h: &Hub) -> Result<Vec<V>> {
    let mut db = h.db.lock().unwrap();
    if !ready(&db) {
        return Ok(vec![]);
    }
    let t = now();
    let tx = db.transaction()?;
    tx.execute("DELETE FROM messages WHERE expires<=?", [t])?;
    tx.execute("DELETE FROM state WHERE expires<=?", [t])?;
    let mut due = vec![];
    {
        let mut stmt =
            tx.prepare("SELECT body FROM messages WHERE sent=0 AND due<=? ORDER BY due,rowid")?;
        for row in stmt.query_map([t], |r| r.get::<_, String>(0))? {
            due.push(serde_json::from_str(&row?)?)
        }
    }
    tx.execute("UPDATE messages SET sent=1 WHERE sent=0 AND due<=?", [t])?;
    pushover::tick(h, &tx, &mut due)?;
    tx.commit()?;
    Ok(due)
}
pub async fn schedule(h: Hub) {
    loop {
        tokio::time::sleep(Duration::from_secs(1)).await;
        if let Ok(events) = tick(&h) {
            for v in events {
                deliver(&h, &v)
            }
        }
    }
}
pub fn download(h: &Hub, who: &str, phone: bool, id: &str) -> Response {
    let db = h.db.lock().unwrap();
    let Ok(v) = message(&db, id) else {
        return err(404, "not found");
    };
    if !(if phone {
        crate::phone::visible(who, &v)
    } else {
        allows(who, s(&v, "topic"), "r") && v["_devices"].is_null()
    }) {
        return err(403, "denied");
    }
    let Ok(bytes) = db.query_row("SELECT upload FROM messages WHERE id=?", [id], |r| {
        r.get::<_, Vec<u8>>(0)
    }) else {
        return err(404, "not found");
    };
    (
        [
            ("content-type", "application/octet-stream"),
            ("content-disposition", "attachment"),
            ("content-security-policy", "sandbox"),
        ],
        bytes,
    )
        .into_response()
}
