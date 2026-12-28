use super::*;
use p256::elliptic_curve::Generate;

#[test]
fn alarms_close_even_when_the_stream_cannot_refresh() -> Result<()> {
    let h = Arc::new(Server {
        db: Mutex::new(Connection::open_in_memory()?),
        questions: Mutex::default(),
        events: broadcast::channel(8).0,
        alerts: Mutex::default(),
        rates: Mutex::default(),
        key: p256::SecretKey::generate(),
    });
    let app = "test-app";
    let fields = Map::from([
        ("message".into(), "Job stopped".into()),
        ("priority".into(), "2".into()),
        ("retry".into(), "30".into()),
        ("expire".into(), "300".into()),
    ]);
    for _ in 0..2 {
        message(&h, app, json!({"test-phone":"recipient"}), &fields, None)?;
    }

    let db = h.db.lock().unwrap();
    let alarms = store::replay(&db, false)?;
    let cancel = format!("receipts/{}/cancel", s(&alarms[1], "receipt"));
    let preview = limits::ALERTS.take(app, 1024).unwrap();
    h.alerts
        .lock()
        .unwrap()
        .insert("test-phone".into(), (alarms[0].clone(), preview));

    // Hold the app's entire event allowance without filling a network buffer.
    let mut subscriber = h.events.subscribe();
    let _full = limits::EVENTS.take(app, 4_000_000).unwrap();
    let accepted = ack(&h, &db, &alarms[0], "test-phone", "tablet");
    let cancelled = receipts(&h, &db, &cancel, true, app);
    assert_eq!((accepted.ok(), cancelled.is_ok()), (Some(true), true));
    drop(db);

    assert!(h.alerts.lock().unwrap().is_empty());
    assert!(matches!(
        subscriber.try_recv(),
        Err(broadcast::error::TryRecvError::Empty)
    ));
    let feed: Vec<_> = alarms
        .into_iter()
        .map(|v| phone::item(&h, "test-phone", v))
        .collect();
    assert_eq!(feed[0]["receipt"]["acknowledged"], true);
    assert_eq!(feed[0]["receipt"]["by"], "tablet");
    assert_eq!(feed[1]["receipt"]["expired"], true);
    Ok(())
}
