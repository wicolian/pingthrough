use super::*;
use p256::pkcs8::EncodePrivateKey;
use p256::{
    SecretKey,
    ecdsa::{Signature, SigningKey, signature::Signer},
    elliptic_curve::{Generate, sec1::ToSec1Point},
};
use std::net::{IpAddr, SocketAddr};
use url::Url;

pub fn key() -> Result<SecretKey> {
    let p = home().join("push/key.pem");
    if !p.exists() {
        let key = SecretKey::generate();
        save(&p, key.to_pkcs8_pem(Default::default())?.as_bytes())?;
    }
    let pem = fs::read_to_string(p)?;
    SecretKey::from_pem(&pem).map_err(|_| anyhow::anyhow!("invalid push key"))
}
pub fn public(k: &SecretKey) -> String {
    URL_SAFE_NO_PAD.encode(k.public_key().to_sec1_point(false))
}
fn pass(k: &SecretKey, origin: &str) -> String {
    let enc = |v: V| URL_SAFE_NO_PAD.encode(v.to_string());
    let data = format!(
        "{}.{}",
        enc(json!({"typ":"JWT","alg":"ES256"})),
        enc(
            json!({"aud":origin,"exp":(now()/21600+2)*21600,"sub":"https://github.com/wicolian/pingthrough"})
        )
    );
    let sig: Signature = SigningKey::from(k).sign(data.as_bytes());
    format!(
        "vapid t={data}.{}, k={}",
        URL_SAFE_NO_PAD.encode(sig.to_bytes()),
        public(k)
    )
}
pub fn endpoint(address: &str) -> bool {
    static SERVICE: std::sync::LazyLock<regex::Regex> = std::sync::LazyLock::new(|| {
        regex::Regex::new(r"^https://(?:[a-z0-9-]+\.)*(?:push\.apple\.com|fcm\.googleapis\.com|jmt17\.google\.com|push\.services\.mozilla\.com|notify\.windows\.com)/[!-~]{1,1900}$").unwrap()
    });
    SERVICE.is_match(address) && safe_link(address)
}
pub fn safe_link(address: &str) -> bool {
    let Ok(u) = Url::parse(address) else {
        return false;
    };
    address.starts_with("https://")
        && address.len() <= 2048
        && u.username().is_empty()
        && u.password().is_none()
        && u.port().is_none()
        && u.domain().is_some_and(|host| {
            host.contains('.')
                && !host.ends_with('.')
                && ![
                    ".internal",
                    ".localhost",
                    ".local",
                    ".lan",
                    ".home",
                    ".arpa",
                ]
                .iter()
                .any(|x| host.ends_with(x))
        })
}
fn external(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v) => {
            let [a, b, c, _] = v.octets();
            !v.is_private()
                && !v.is_link_local()
                && !v.is_loopback()
                && !v.is_documentation()
                && a != 0
                && a < 224
                && !matches!(
                    (a, b, c),
                    (100, 64..=127, _) | (198, 18..=19, _) | (192, 0, _) | (192, 88, 99)
                )
        }
        IpAddr::V6(v) => {
            let a = v.segments();
            (0x2000..=0x3fff).contains(&a[0]) && !matches!(a[0], 0x2001 | 0x2002 | 0x3fff)
        }
    }
}
// Only server-initiated requests. Never resolve a checked hostname again or follow redirects.
async fn client(url: &Url) -> Result<reqwest::Client> {
    let host = url
        .domain()
        .ok_or_else(|| anyhow::anyhow!("domain required"))?;
    let ip: SocketAddr =
        tokio::time::timeout(Duration::from_secs(4), tokio::net::lookup_host((host, 443)))
            .await??
            .find(|a| external(a.ip()))
            .ok_or_else(|| anyhow::anyhow!("no public address"))?;
    Ok(reqwest::Client::builder()
        .no_proxy()
        .redirect(reqwest::redirect::Policy::none())
        .resolve(host, ip)
        .timeout(Duration::from_secs(10))
        .build()?)
}
pub async fn callback(address: &str, data: V) -> Result<()> {
    ensure!(
        safe_link(address)
            && config()["callback_hosts"]
                .as_array()
                .is_some_and(|a| a.contains(&json!(
                    Url::parse(address)
                        .ok()
                        .and_then(|u| u.domain().map(str::to_owned))
                ))),
        "unapproved callback"
    );
    let url = Url::parse(address)?;
    ensure!(
        client(&url)
            .await?
            .post(url)
            .form(&data)
            .send()
            .await?
            .status()
            .is_success(),
        "callback failed"
    );
    Ok(())
}
pub fn subscription(hash: &str) -> PathBuf {
    home().join("push").join(format!("{hash}.json"))
}
async fn send(h: Hub, hash: String, ttl: i64) -> Result<()> {
    let p = subscription(&hash);
    ensure!(fs::metadata(&p)?.len() <= 8192, "invalid subscription size");
    let bytes = fs::read(&p)?;
    let addr: String = serde_json::from_slice(&bytes)?;
    ensure!(endpoint(&addr), "invalid service");
    let url = Url::parse(&addr)?;
    let auth = pass(&h.key, &url.origin().ascii_serialization());
    let client = client(&url).await?;
    if device(&hash).is_none() {
        return Ok(());
    }
    let r = client
        .post(url)
        .header("TTL", ttl)
        .header("Urgency", "high")
        .header("Authorization", auth)
        .body("")
        .send()
        .await?;
    if matches!(r.status().as_u16(), 404 | 410) && fs::read(&p)? == bytes {
        fs::remove_file(p)?
    }
    Ok(())
}
pub fn wake(h: Hub, msg: Option<&V>, ttl: i64) {
    if let Some(d) = devices().as_object() {
        for hash in d.values().filter_map(V::as_str) {
            if hash.len() != 64
                || !hash.bytes().all(|b| b.is_ascii_hexdigit())
                || !subscription(hash).exists()
            {
                continue;
            }
            if let Some(v) = msg
                && !phone::alert(&h, hash, v)
            {
                continue;
            }
            // A wakeup carries no content. Keep the last eligible notification separate
            // from questions, even for a retry or a cache-disabled publication.
            let mut alerts = h.alerts.lock().unwrap();
            alerts.retain(|_, (m, _)| m["expires"].as_i64() > Some(now()));
            alerts.remove(hash);
            let owner = msg.map_or("local", |v| s(v, "_owner"));
            if let Some(v) = msg {
                let Some(lease) = limits::ALERTS.take(owner, v.to_string().len()) else {
                    continue;
                };
                alerts.insert(hash.to_owned(), (v.clone(), lease));
            }
            let Some(outbound) = limits::OUTBOUND.take(owner, 1) else {
                continue;
            };
            drop(alerts);
            let h = h.clone();
            let hash = hash.to_owned();
            tokio::spawn(async move {
                let _outbound = outbound;
                let _ = send(h, hash, ttl).await;
            });
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use p256::ecdsa::{VerifyingKey, signature::Verifier};

    #[test]
    fn browser_key_verifies_vapid_audience_and_signature() {
        let key = SecretKey::generate();
        let auth = pass(&key, "https://push.example.org");
        let (jwt, published) = auth
            .strip_prefix("vapid t=")
            .unwrap()
            .split_once(", k=")
            .unwrap();
        let (data, raw) = jwt.rsplit_once('.').unwrap();
        let sig = Signature::from_slice(&URL_SAFE_NO_PAD.decode(raw).unwrap()).unwrap();
        let verify =
            VerifyingKey::from_sec1_bytes(&URL_SAFE_NO_PAD.decode(published).unwrap()).unwrap();
        verify.verify(data.as_bytes(), &sig).unwrap();
        let payload = URL_SAFE_NO_PAD
            .decode(data.split_once('.').unwrap().1)
            .unwrap();
        let claims: V = serde_json::from_slice(&payload).unwrap();
        assert_eq!(claims["aud"], "https://push.example.org");
        assert!((now()..=now() + 43200).contains(&claims["exp"].as_i64().unwrap()));
    }
}
