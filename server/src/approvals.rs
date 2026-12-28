use super::*;
use std::{
    collections::{HashSet, VecDeque},
    sync::LazyLock,
    time::Instant,
};
use tokio::sync::oneshot;
use unicode_normalization::UnicodeNormalization;

// The HTTP future can still be alive when the peer has already hung up.
// Check the nonblocking socket at decision time, without consuming any data.
#[derive(Clone)]
pub struct AgentPeer(Option<Arc<socket2::Socket>>);

impl axum::extract::connect_info::Connected<axum::serve::IncomingStream<'_, UnixListener>>
    for AgentPeer
{
    fn connect_info(stream: axum::serve::IncomingStream<'_, UnixListener>) -> Self {
        Self(
            socket2::SockRef::from(stream.io())
                .try_clone()
                .ok()
                .map(Arc::new),
        )
    }
}
impl AgentPeer {
    fn waiting(&self) -> bool {
        self.0.as_ref().is_some_and(|socket| {
            matches!(socket.peek(&mut [std::mem::MaybeUninit::uninit()]),
                     Err(e) if e.kind() == std::io::ErrorKind::WouldBlock)
        })
    }
}

struct Pending {
    peer: AgentPeer,
    item: V,
    started: Instant,
    end: Instant,
    reply: oneshot::Sender<V>,
}
pub struct Questions {
    open: Vec<Pending>,
    recent: VecDeque<(Instant, V)>,
    // Phone-only invalidations never occupy message capacity or carry data.
    changes: broadcast::Sender<()>,
}
impl Default for Questions {
    fn default() -> Self {
        Self {
            open: Vec::new(),
            recent: VecDeque::new(),
            changes: broadcast::channel(16).0,
        }
    }
}
fn plain(text: &str) -> String {
    static HIDDEN: LazyLock<regex::Regex> = LazyLock::new(|| {
        regex::Regex::new(r"[\p{Cc}\p{Cf}\p{Co}\x{034f}\x{115f}\x{1160}\x{17b4}\x{17b5}\x{2800}\x{3164}\x{ffa0}\x{fe00}-\x{fe0f}\x{e0000}-\x{e0fff}]").unwrap()
    });
    let line: String = text
        .nfc()
        .map(|c| if c.is_whitespace() { ' ' } else { c })
        .collect();
    HIDDEN
        .replace_all(&line, "")
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
}
fn choices(raw: &str) -> Result<Vec<String>> {
    static RESERVED: LazyLock<regex::Regex> =
        LazyLock::new(|| regex::Regex::new(r"(?i)^\W*(yes|no)\b").unwrap());
    ensure!(raw.len() <= 8192, "choices too long");
    let values: Vec<String> = serde_json::from_str(if raw.is_empty() { "[]" } else { raw })?;
    let mut seen = HashSet::new();
    ensure!(
        values.is_empty() || (2..=4).contains(&values.len()),
        "need 2 to 4 choices"
    );
    values
        .iter()
        .map(|c| {
            let c = plain(c);
            ensure!(
                (1..=60).contains(&c.chars().count())
                    && !RESERVED.is_match(&c)
                    && seen.insert(c.to_lowercase()),
                "invalid choice"
            );
            Ok(c)
        })
        .collect()
}
impl Questions {
    pub fn subscribe(&self) -> broadcast::Receiver<()> {
        self.changes.subscribe()
    }

    fn record(&mut self, mut item: V, result: V, who: &str) {
        item = json!({"text":item["text"],"from":item["from"],"id":item["id"],"answer":result["answer"],"choice":result["choice"],"by":who});
        self.recent.push_front((Instant::now(), item));
        self.recent.truncate(20);
    }
    fn close(&mut self, id: &str, result: V, who: &str) -> bool {
        let Some(i) = self.open.iter().position(|p| p.item["id"] == id) else {
            return false;
        };
        let p = self.open.remove(i);
        let accepted =
            Instant::now() < p.end && p.peer.waiting() && p.reply.send(result.clone()).is_ok();
        if accepted {
            self.record(p.item, result, who)
        } else {
            self.record(p.item, json!({"answer":"no answer"}), "")
        }
        let _ = self.changes.send(());
        accepted
    }
    pub fn answer(&mut self, d: &V, who: &str) -> bool {
        let id = s(d, "id");
        let Some(p) = self.open.iter().find(|p| p.item["id"] == id) else {
            return false;
        };
        let options = p.item["choices"].as_array().unwrap();
        let result = match s(d, "answer") {
            "yes" if options.is_empty() => json!({"answer":"yes"}),
            "no" => json!({"answer":"no"}),
            "choice" if options.contains(&d["choice"]) => {
                json!({"answer":"choice","choice":d["choice"]})
            }
            _ => return false,
        };
        self.close(id, result, who)
    }
    pub fn seen(&self, who: &str, key: String) -> V {
        let now = Instant::now();
        let open: Vec<_> = self
            .open
            .iter()
            .filter(|p| p.end > now && !p.reply.is_closed())
            .map(|p| {
                let mut v = p.item.clone();
                v["seconds_ago"] = json!(p.started.elapsed().as_secs_f64());
                v["seconds_left"] = json!((p.end - now).as_secs_f64());
                v
            })
            .collect();
        let recent: Vec<_> = self
            .recent
            .iter()
            .map(|(t, v)| {
                let mut v = v.clone();
                v["seconds_ago"] = json!(t.elapsed().as_secs_f64());
                v
            })
            .collect();
        json!({"device":who,"key":key,"questions":open,"recent":recent})
    }
}
// Dropping the HTTP future on a socket disconnect also withdraws its question.
struct Withdraw(Hub, String);
impl Drop for Withdraw {
    fn drop(&mut self) {
        self.0
            .questions
            .lock()
            .unwrap()
            .close(&self.1, json!({"answer":"no answer"}), "");
    }
}
pub async fn ask(h: Hub, q: Map, tell: bool, peer: AgentPeer) -> Response {
    let text = plain(q.get("text").map_or("", String::as_str));
    let who: String = plain(q.get("from").map_or("", String::as_str))
        .chars()
        .take(40)
        .collect();
    let wait = q
        .get("wait")
        .map_or(Ok(300.), |v| v.parse::<f64>())
        .unwrap_or(0.);
    let Ok(options) = choices(q.get("choices").map_or("", String::as_str)) else {
        return err(400, "invalid choices");
    };
    if !(1..=500).contains(&text.chars().count())
        || (!tell && !(wait > 0. && wait <= 3600.))
        || (tell && !options.is_empty())
    {
        return err(400, "invalid text, choices or wait");
    }
    let id = id(20);
    let item = json!({"id":id,"text":text,"from":if who.is_empty(){"An agent"}else{who.trim()},"choices":options,"wait":wait});
    if tell {
        h.questions.lock().unwrap().record(item, V::Null, "");
        push::wake(h, None, 43200);
        return json(json!({"ok":true}));
    }
    if !peer.waiting() {
        return err(409, "caller unavailable");
    }
    let (reply, rx) = oneshot::channel();
    let started = Instant::now();
    let duration = Duration::from_secs_f64(wait);
    {
        let mut qs = h.questions.lock().unwrap();
        if qs.open.len() >= 5 {
            return err(429, "five questions already open");
        }
        qs.open.push(Pending {
            peer,
            item,
            started,
            end: started + duration,
            reply,
        });
        let _ = qs.changes.send(());
    }
    let _withdraw = Withdraw(h.clone(), id);
    push::wake(h, None, wait as i64 + 1);
    match tokio::time::timeout(duration, rx).await {
        Ok(Ok(v)) => json(v),
        _ => json(json!({"answer":"no answer"})),
    }
}
