use anyhow::{Result, bail, ensure};
use axum::{
    Json, Router,
    body::{Body, Bytes},
    extract::{Request, State},
    http::{HeaderMap, StatusCode},
    response::{IntoResponse, Response},
    routing::{any, get},
};
use base64::{
    Engine,
    engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD},
};
use rusqlite::{Connection, params};
use serde_json::{Value as V, json};
use sha2::{Digest, Sha256};
use std::{
    collections::HashMap,
    env, fs,
    os::unix::fs::{OpenOptionsExt, PermissionsExt},
    path::{Path, PathBuf},
    sync::{Arc, Mutex},
    time::{Duration, SystemTime},
};
use tokio::{
    net::{TcpListener, UnixListener},
    sync::broadcast,
};
mod approvals;
mod cli;
mod limits;
mod ntfy;
mod phone;
mod push;
mod pushover;
mod store;
mod stream;
mod upload;

type Map = HashMap<String, String>;
type Hub = Arc<Server>;
struct Server {
    db: Mutex<Connection>,
    questions: Mutex<approvals::Questions>,
    events: broadcast::Sender<Arc<store::Delivery>>,
    alerts: Mutex<HashMap<String, store::Delivery>>,
    rates: Mutex<HashMap<String, (i64, u64)>>,
    key: p256::SecretKey,
}
fn home() -> PathBuf {
    env::var_os("PINGTHROUGH_HUB_HOME")
        .map(PathBuf::from)
        .unwrap_or_else(|| {
            PathBuf::from(env::var_os("HOME").expect("HOME")).join(".config/pingthrough-hub")
        })
}
// Recheck file identity for every authorization, including live stream events.
// A single publication to many subscribers should only parse the ACL once.
fn config() -> Arc<V> {
    use std::os::unix::fs::MetadataExt;
    type Snapshot = ((u64, u64, i64, i64), Arc<V>);
    static CACHE: Mutex<Option<Snapshot>> = Mutex::new(None);
    let path = home().join("config.json");
    let Ok(m) = fs::metadata(&path) else {
        return Arc::new(V::Null);
    };
    let stamp = (m.dev(), m.ino(), m.ctime(), m.ctime_nsec());
    let mut cache = CACHE.lock().unwrap();
    if let Some((old, v)) = cache.as_ref()
        && *old == stamp
    {
        return v.clone();
    }
    let value = limits::local_json(&path, limits::CONFIG)
        .ok()
        .filter(V::is_object)
        .unwrap_or(V::Null);
    let value = Arc::new(value);
    *cache = Some((stamp, value.clone()));
    value
}
fn setting(name: &str) -> String {
    env::var(format!("PINGTHROUGH_HUB_{}", name.to_uppercase())).unwrap_or_else(|_| {
        match &config()[name] {
            V::String(s) => s.clone(),
            V::Number(n) => n.to_string(),
            _ => String::new(),
        }
    })
}
fn devices() -> V {
    let path = setting("devices_file");
    if path.is_empty() {
        return config()["devices"].clone();
    }
    limits::local_json(Path::new(&path), limits::CONFIG)
        .ok()
        .map(|mut v| v["devices"].take())
        .unwrap_or(V::Null)
}
fn device(hash: &str) -> Option<String> {
    devices()
        .as_object()?
        .iter()
        .find(|(name, d)| name.len() <= 128 && d.as_str() == Some(hash))
        .map(|(name, _)| name.clone())
}
fn id(len: usize) -> String {
    use rand::distr::SampleString;
    rand::distr::Alphanumeric.sample_string(&mut rand::rng(), len)
}
fn digest(t: &str) -> String {
    format!("{:x}", Sha256::digest(t.as_bytes()))
}
fn now() -> i64 {
    SystemTime::now()
        .duration_since(SystemTime::UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs() as i64
}
fn s<'a>(v: &'a V, key: &str) -> &'a str {
    v[key].as_str().unwrap_or("")
}
fn valid(t: &str) -> bool {
    (1..=64).contains(&t.len())
        && t.bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
}
fn save(path: &Path, data: &[u8]) -> Result<()> {
    use std::io::Write;
    let tmp = path.with_extension(id(16));
    let mut file = fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .mode(0o600)
        .open(&tmp)?;
    file.write_all(data)?;
    file.sync_all()?;
    fs::rename(tmp, path)?;
    Ok(())
}
fn err(code: u16, msg: &str) -> Response {
    (
        StatusCode::from_u16(code).unwrap(),
        Json(json!({"error":msg,"code":code})),
    )
        .into_response()
}
fn json(v: V) -> Response {
    Json(v).into_response()
}
fn query(raw: &str) -> Map {
    url::form_urlencoded::parse(raw.as_bytes())
        .into_owned()
        .collect()
}
fn header<'a>(h: &'a HeaderMap, k: &str) -> &'a str {
    h.get(k)
        .and_then(|v| std::str::from_utf8(v.as_bytes()).ok())
        .unwrap_or("")
}
fn same_site(h: &HeaderMap) -> bool {
    (!h.contains_key("sec-fetch-site") || header(h, "sec-fetch-site") == "same-origin")
        && (!h.contains_key("origin")
            || (!setting("url").is_empty() && header(h, "origin") == setting("url")))
}
fn allows(hash: &str, topic: &str, op: &str) -> bool {
    if hash == "local" {
        return true;
    }
    let c = config();
    let Some(owner) = c["tokens"][hash].as_str() else {
        return false;
    };
    let user = &c["users"][owner];
    if user["role"] == "admin" {
        return true;
    }
    let acl = &user["topics"];
    let rule = if acl.get(topic).is_some() {
        s(acl, topic)
    } else {
        s(acl, "*")
    };
    rule == "rw" || rule == op
}
fn phone_can(hash: &str, topic: &str) -> bool {
    let c = config();
    if c.is_null() && home().join("config.json").exists() {
        return false;
    }
    let acl = &c["phone_topics"][hash];
    acl.is_null() || acl.as_array().is_some_and(|a| a.iter().any(|i| i == topic))
}
impl Server {
    fn permitted(&self, who: &str) -> bool {
        let mut rates = self.rates.lock().unwrap();
        let minute = now() / 60;
        rates.retain(|_, (m, _)| *m == minute);
        let entry = rates.entry(who.to_owned()).or_insert((minute, 0));
        entry.1 += 1;
        entry.1 <= setting("rate").parse().unwrap_or(600)
    }
}
async fn guard(req: Request, next: axum::middleware::Next) -> Response {
    // Typed URLs and links from another app are ordinary entry points.
    // Only static assets may bypass origin checks, never the paired API.
    let asset = matches!(req.method().as_str(), "GET" | "HEAD")
        && (req.uri().path().starts_with("/y/") || req.uri().path().starts_with("/look/"));
    let mut r = if req.uri().to_string().len() > 8192
        || req
            .headers()
            .iter()
            .map(|(k, v)| k.as_str().len() + v.len())
            .sum::<usize>()
            > limits::META
    {
        err(431, "request headers too large")
    } else if asset || same_site(req.headers()) {
        next.run(req).await
    } else {
        err(403, "foreign origin")
    };
    r.headers_mut()
        .entry("cache-control")
        .or_insert("no-store".parse().unwrap());
    for (k, v) in [
        ("referrer-policy", "no-referrer"),
        ("x-content-type-options", "nosniff"),
        ("x-frame-options", "DENY"),
        (
            "content-security-policy",
            "default-src 'none'; style-src 'self' 'unsafe-inline'; font-src 'self'; script-src 'self' 'unsafe-inline'; connect-src 'self'; img-src 'self'; manifest-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
        ),
    ] {
        r.headers_mut().insert(k, v.parse().unwrap());
    }
    r
}
async fn serve(listen: String) -> Result<()> {
    let run = home().join("run");
    let push = home().join("push");
    for p in [&run, &push] {
        fs::create_dir_all(p)?;
        fs::set_permissions(p, fs::Permissions::from_mode(0o700))?
    }
    let lock = fs::File::create(run.join("hub.lock"))?;
    lock.try_lock()?;
    let bind = |name: &str| -> Result<_> {
        let p = run.join(name);
        if p.exists() {
            fs::remove_file(&p)?
        }
        let socket = UnixListener::bind(&p)?;
        fs::set_permissions(p, fs::Permissions::from_mode(0o600))?;
        Ok(socket)
    };
    let hub = Arc::new(Server {
        db: Mutex::new(store::open()?),
        questions: Mutex::default(),
        events: broadcast::channel(512).0,
        alerts: Mutex::default(),
        rates: Mutex::default(),
        key: push::key()?,
    });
    let tcp = TcpListener::bind(&listen).await?;
    let agent = Router::new().fallback(cli::agent).with_state(hub.clone());
    let public = Router::new()
        .route(
            "/health",
            get(async || json(json!({"ok":true,"app":"pingthrough"}))),
        )
        .route("/v1/health", get(async || json(json!({"healthy":true}))))
        .route("/p/{token}/{*rest}", any(phone::handle))
        .route("/y/{*rest}", get(phone::web))
        .route("/look/", get(phone::look))
        .route("/look/{*rest}", get(phone::look))
        .route(
            "/1/{*rest}",
            any(pushover::handle).layer(axum::extract::DefaultBodyLimit::max(
                limits::FILE + limits::META,
            )),
        )
        .fallback(ntfy::handle)
        .layer(axum::middleware::from_fn(guard))
        .with_state(hub.clone());
    let read = bind("read.sock")?;
    let input = bind("in.sock")?;
    tokio::spawn(store::schedule(hub));
    tokio::try_join!(
        axum::serve(
            read,
            agent.into_make_service_with_connect_info::<approvals::AgentPeer>()
        ),
        axum::serve(input, public.clone()),
        axum::serve(tcp, public)
    )?;
    Ok(())
}
#[tokio::main(worker_threads = 2)]
async fn main() -> std::process::ExitCode {
    let result = async {
        fs::create_dir_all(home())?;
        fs::set_permissions(home(), fs::Permissions::from_mode(0o700))?;
        cli::run(env::args().skip(1).collect()).await
    }
    .await;
    match result {
        Ok(code) => code.into(),
        Err(e) => {
            eprintln!("{e}");
            1.into()
        }
    }
}
