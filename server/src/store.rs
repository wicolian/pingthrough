use super::*;

// Only published notifications and their delivery state enter this database.
pub fn open() -> Result<Connection> {
    let db = Connection::open(home().join("messages.sqlite"))?;
    fs::set_permissions(
        home().join("messages.sqlite"),
        fs::Permissions::from_mode(0o600),
    )?;
    if ready(&db) {
        init(&db)?;
    }
    Ok(db)
}
fn ready(db: &Connection) -> bool {
    db.table_exists(None, "messages").unwrap_or(false)
}
pub fn init(db: &Connection) -> Result<()> {
    if db.table_exists(None, "usage")? {
        return Ok(());
    }
    db.pragma_update(None, "journal_mode", "WAL")?;
    let tx = db.unchecked_transaction()?;
    tx.execute_batch(
        "CREATE TABLE IF NOT EXISTS messages(
        id TEXT PRIMARY KEY,topic TEXT,seq TEXT,due INTEGER,expires INTEGER,
        sent INTEGER,body TEXT,upload BLOB);
        CREATE INDEX IF NOT EXISTS pending ON messages(sent,due);
        CREATE INDEX IF NOT EXISTS expiry ON messages(expires);
        CREATE TABLE IF NOT EXISTS state(key TEXT PRIMARY KEY,value TEXT,expires INTEGER);",
    )?;
    tx.execute_batch(include_str!("usage.sql"))?;
    tx.commit()?;
    Ok(())
}

// At most one server owns the DB. Admission and writes share its mutex.
// Each ledger row summarizes one principal, so checking never reads blobs.
fn fits(db: &Connection, owner: &str, added: [i64; 4]) -> Result<()> {
    let mut stmt=db.prepare("SELECT coalesce(sum(messages),0), coalesce(sum(files),0),
        coalesce(sum(scheduled),0), coalesce(sum(metadata),0) FROM usage WHERE ?1 IS NULL OR owner=?1")?;
    for (who, limits) in [
        (
            Some(owner),
            [10_000_000, 20_000_000, 10_000_000, 10_000_000],
        ),
        (None, [100_000_000, 100_000_000, 50_000_000, 100_000_000]),
    ] {
        let used: [i64; 4] = stmt.query_row([who], |row| {
            Ok([row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?])
        })?;
        for i in 0..4 {
            if added[i] > 0 && used[i] + added[i] > limits[i] {
                return Err(limits::Capacity.into());
            }
        }
    }
    Ok(())
}

pub fn get(db: &Connection, key: &str) -> V {
    db.query_row(
        "SELECT value FROM state WHERE key=? AND expires>? AND octet_length(value)<=65536",
        params![key, now()],
        |r| r.get::<_, String>(0),
    )
    .ok()
    .and_then(|s| limits::json_tree(s.as_bytes()).ok())
    .unwrap_or(V::Null)
}
pub fn put(db: &Connection, owner: &str, key: &str, v: &V, end: i64) -> Result<()> {
    let text = v.to_string();
    ensure!(
        key.len() <= 160 && text.len() <= limits::META,
        "state too large"
    );
    let credit: i64 = db.query_row(
        "SELECT coalesce(sum(octet_length(key)+octet_length(value)),0) FROM state
        WHERE key=? AND owner=?",
        params![key, owner],
        |r| r.get(0),
    )?;
    fits(
        db,
        owner,
        [0, 0, 0, (key.len() + text.len()) as i64 - credit],
    )?;
    // Explicit delete fires accounting triggers even with recursive triggers off.
    let tx = if db.is_autocommit() {
        Some(db.unchecked_transaction()?)
    } else {
        None
    };
    db.execute("DELETE FROM state WHERE key=?", [key])?;
    db.execute(
        "INSERT INTO state(key,value,expires,owner) VALUES(?,?,?,?)",
        params![key, text, end, owner],
    )?;
    if let Some(t) = tx {
        t.commit()?
    }
    Ok(())
}
pub fn message(db: &Connection, id: &str) -> Result<V> {
    let raw: String = db.query_row(
        "SELECT body FROM messages WHERE id=? AND expires>? AND sent=1 AND octet_length(body)<=65536",
        params![id, now()],
        |r| r.get(0),
    )?;
    limits::json_tree(raw.as_bytes())
}
// Invalid cached data must not roll back the next scheduled delivery or
// prevent unrelated topics from replaying. Propagate SQL errors separately.
fn read_messages(
    db: &Connection,
    sql: &str,
    args: impl rusqlite::Params,
    max_bytes: usize,
) -> Result<Vec<V>> {
    let mut messages = Vec::new();
    let mut invalid = Vec::new();
    let mut size = 0;
    {
        let mut statement = db.prepare(sql)?;
        let mut rows = statement.query(args)?;
        while let Some(row) = rows.next()? {
            let value = row.get_ref(1)?;
            let raw = value.as_bytes().unwrap_or_default();
            let Ok(message) = limits::json_tree(raw) else {
                invalid.push(row.get::<_, i64>(0)?);
                continue;
            };
            if !message.is_object() || !message["id"].is_string() || !message["topic"].is_string() {
                invalid.push(row.get::<_, i64>(0)?);
                continue;
            }
            size += raw.len();
            if size > max_bytes {
                break;
            }
            messages.push(message);
        }
    }
    for rowid in invalid {
        db.execute("DELETE FROM messages WHERE rowid=?", [rowid])?;
    }
    Ok(messages)
}
pub fn replay(db: &Connection, scheduled: bool) -> Result<Vec<V>> {
    if !ready(db) {
        return Ok(vec![]);
    }
    let mut out = read_messages(
        db,
        "SELECT rowid,body FROM messages WHERE expires>? AND octet_length(body)<=65536 AND (sent=1 OR ?)
         ORDER BY due DESC,rowid DESC LIMIT 10000",
        params![now(), scheduled],
        10_000_000,
    )?;
    out.reverse();
    Ok(out)
}
pub fn public(mut v: V) -> V {
    if let Some(o) = v.as_object_mut() {
        o.retain(|k, _| !k.starts_with('_'))
    }
    v
}
pub fn publish(h: &Hub, owner: &str, mut v: V, file: Option<Vec<u8>>, cache: bool) -> Result<V> {
    v["_owner"] = json!(owner);
    let topic = s(&v, "topic");
    let seq = s(&v, "sequence_id");
    let due = v["time"].as_i64().unwrap_or_default();
    let sent = due <= now();
    ensure!(
        cache || (sent && file.is_none() && seq.is_empty()),
        "cache required"
    );
    let body = v.to_string();
    ensure!(body.len() <= limits::META, "serialized message too large");
    let permit = if sent {
        Some(stream::reserve(&v, body.len())?)
    } else {
        None
    };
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
        let files = file.as_ref().map_or(0, |bytes| bytes.len() as i64);
        let bytes = body.len() as i64;
        fits(
            &tx,
            owner,
            [bytes, files, if sent { 0 } else { bytes + files }, 0],
        )?;
        tx.execute(
            "INSERT INTO messages(id,topic,seq,due,expires,sent,body,upload,owner) VALUES(?,?,?,?,?,?,?,?,?)",
            params![
                s(&v, "id"),
                topic,
                seq,
                due,
                v["expires"].as_i64(),
                sent,
                body,
                file,owner
            ],
        )?;
        if !v["receipt"].is_null() {
            pushover::register(&tx, &v)?
        }
        tx.commit()?;
    }
    let result = public(v.clone());
    if let Some(lease) = permit {
        deliver(h, (v, lease))
    }
    Ok(result)
}
pub type Delivery = (V, limits::Lease);
fn deliver(h: &Hub, msg: Delivery) {
    let msg = Arc::new(msg);
    let _ = h.events.send(msg.clone());
    let v = &msg.0;
    if !s(v, "sequence_id").is_empty() {
        h.alerts.lock().unwrap().retain(|_, (m, _)| {
            m["topic"] != v["topic"]
                || (m["id"] != v["sequence_id"] && m["sequence_id"] != v["sequence_id"])
        });
    }
    if v["event"] == "message" {
        push::wake(h.clone(), Some(v), 3600)
    }
}
fn tick(h: &Hub) -> Result<Vec<Delivery>> {
    let mut db = h.db.lock().unwrap();
    if !ready(&db) {
        return Ok(vec![]);
    }
    let t = now();
    let tx = db.transaction()?;
    tx.execute("DELETE FROM messages WHERE expires<=?", [t])?;
    tx.execute("DELETE FROM state WHERE expires<=?", [t])?;
    let pending = read_messages(
        &tx,
        "SELECT rowid,body FROM messages WHERE sent=0 AND due<=? AND octet_length(body)<=65536 ORDER BY due,rowid LIMIT 128",
        [t],
        2_000_000,
    )?;
    let mut due = vec![];
    for msg in pending {
        if let Ok(lease) = stream::reserve(&msg, msg.to_string().len()) {
            tx.execute("UPDATE messages SET sent=1 WHERE id=?", [s(&msg, "id")])?;
            due.push((msg, lease));
        }
    }
    pushover::tick(h, &tx, &mut due)?;
    tx.commit()?;
    Ok(due)
}
pub async fn schedule(h: Hub) {
    loop {
        tokio::time::sleep(Duration::from_secs(1)).await;
        if let Ok(events) = tick(&h) {
            for v in events {
                deliver(&h, v)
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
    let Some(lease) = limits::DOWNLOADS.take(who, 1) else {
        return err(429, "download limit");
    };
    let Ok(bytes) = db.query_row("SELECT upload FROM messages WHERE id=?", [id], |r| {
        r.get::<_, Vec<u8>>(0)
    }) else {
        return err(404, "not found");
    };
    let mut response = limits::held(bytes, lease, "application/octet-stream");
    response
        .headers_mut()
        .insert("content-disposition", "attachment".parse().unwrap());
    response
}
