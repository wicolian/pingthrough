// Independent per-principal and process limits. Leases follow buffered data
// through cancellation, slow clients and disconnected streams.
use super::*;
use std::sync::LazyLock;

pub const META: usize = 64 * 1024;
pub const FILE: usize = 5 * 1024 * 1024;
pub const ENCODED: usize = FILE.div_ceil(3) * 4 * 3 + META;
pub const LARGE: StatusCode = StatusCode::PAYLOAD_TOO_LARGE;
pub const BAD: StatusCode = StatusCode::BAD_REQUEST;

#[derive(Default)]
struct Usage {
    total: usize,
    by_owner: HashMap<String, usize>,
}
pub struct Pool {
    total: usize,
    each: usize,
    usage: Mutex<Usage>,
}
pub struct Lease(&'static Pool, String, usize);
impl Pool {
    fn new(total: usize, each: usize) -> Self {
        Self {
            total,
            each,
            usage: Mutex::default(),
        }
    }
    pub fn take(&'static self, owner: &str, cost: usize) -> Option<Lease> {
        let mut u = self.usage.lock().unwrap();
        if u.total + cost > self.total
            || u.by_owner.get(owner).copied().unwrap_or(0) + cost > self.each
        {
            return None;
        }
        u.total += cost;
        *u.by_owner.entry(owner.into()).or_default() += cost;
        Some(Lease(self, owner.into(), cost))
    }
}
impl Drop for Lease {
    fn drop(&mut self) {
        let mut u = self.0.usage.lock().unwrap();
        u.total -= self.2;
        if let Some(n) = u.by_owner.get_mut(&self.1) {
            *n -= self.2;
            if *n == 0 {
                u.by_owner.remove(&self.1);
            }
        }
    }
}
pub static UPLOADS: LazyLock<Pool> = LazyLock::new(|| Pool::new(4, 2));
pub static DOWNLOADS: LazyLock<Pool> = LazyLock::new(|| Pool::new(8, 2));
pub static STREAMS: LazyLock<Pool> = LazyLock::new(|| Pool::new(2048, 1024));
pub static HISTORY: LazyLock<Pool> = LazyLock::new(|| Pool::new(8, 2));
pub static EVENTS: LazyLock<Pool> = LazyLock::new(|| Pool::new(16_000_000, 4_000_000));
pub static ALERTS: LazyLock<Pool> = LazyLock::new(|| Pool::new(8_000_000, 2_000_000));
pub static OUTBOUND: LazyLock<Pool> = LazyLock::new(|| Pool::new(32, 8));

pub fn held(bytes: Vec<u8>, lease: Lease, mime: &'static str) -> Response {
    let length = bytes.len();
    let body = async_stream::stream! {
        let _lease=lease;
        yield Ok::<_,std::convert::Infallible>(Bytes::from(bytes));
    };
    (
        [
            ("content-type", mime.to_owned()),
            ("content-length", length.to_string()),
        ],
        Body::from_stream(body),
    )
        .into_response()
}

#[derive(Debug)]
pub struct Capacity;
impl std::fmt::Display for Capacity {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("capacity reached")
    }
}
impl std::error::Error for Capacity {}

pub fn json_tree(raw: &[u8]) -> Result<V> {
    ensure!(raw.len() <= META, "metadata too large");
    Ok(serde_json::from_slice(raw)?)
}

// Configuration is operator-owned, never an HTTP upload. Bound local reads
// independently to leave room for a fleet of token hashes and topic ACLs.
pub const CONFIG: usize = 2 * 1024 * 1024;
pub fn local_json(path: &Path, limit: usize) -> Result<V> {
    use std::io::Read;
    let mut data = Vec::new();
    fs::File::open(path)?
        .take(limit as u64 + 1)
        .read_to_end(&mut data)?;
    ensure!(data.len() <= limit, "local JSON exceeds limit");
    Ok(serde_json::from_slice(&data)?)
}
