# Hub interoperability evidence

The original measurement and client table below use the stripped ARM64 Linux musl release from 85ccb6b. All processes used fresh private
directories, synthetic pairings, loopback and spare TCP ports. No push providers, production
services or real credentials were used. These are local results. See [scope](features.md)
and [operator guide](hub.md).

## Current limits and verification

The [input and storage audit](hub-limits.md) covers authentication order, parsing,
per-token quotas, schema migration and the latest local verification. It supersedes
the upload and storage limits in the earlier results below.

## Combined-tree verification

The follow-up used the static ARM64 Linux release at a115c0f, including main 574a5c6.
The binary was 9,222,616 bytes after embedding the new shared images, font, styles and
script. Performance figures below remain the earlier measurement. The original ntfy,
curl, WebSocket, Chump and emergency retry checks passed again. All 22 Python tests
passed with picture dependencies. The Rust process passed six shared approval and push
tests and 15 hub contracts. The worker test, Rust signature test, formatting, strict
Clippy, actionlint and Cargo audit passed.

| Area | Before on c1a14f0 | After |
|---|---|---|
| Templates | Accepted oversized intermediate values, long pipelines and an oversized suffix | All four bounded cases returned 400. No resource exhaustion run |
| Actions and cache | Accepted unknown nested fields. Damaged stored JSON interrupted replay and scheduled delivery | Protocol fields only. Damaged rows dropped, other history and scheduled events delivered, including after an upgrade |
| Browser | Direct Chromium visit returned 403 | Direct and linked visits returned 200. Yes exited 0 and No exited 2. Foreign paired API calls stayed blocked |
| Storage | 32 repeated Matrix targets stored 32 copies. Overlong names and memos were accepted | One copy. Names and memos rejected. The 101st group failed. At 100 MB a new message was refused and freeing space restored writes |
| Request limits | Oversized metadata accepted, idle body still open at 11 seconds, large WebSocket frame accepted | 413 for oversized metadata, 408 on body timeout, 429 for fifth concurrent reader, oversized frame closed. Multipart and base64 uploads passed |
| Concurrent CLI changes | In 15 rounds, nine revoked tokens reappeared and three new ones were lost | Zero of either in 15 rounds |
| Worker | A previously displayed open question masked a notification | Simulated push showed the separate notification with no answer controls |
| MCP | A missing question displayed as null | Tool error and no question |
| Dependencies | Two RustSec advisories | rusqlite 0.44 and p256 0.14 resolved both. Audit found no advisories in the resolved dependencies |

One run also exposed a race between HTTP cancellation and a phone answer after a caller
exited. The hub now checks the waiting Unix peer before accepting a decision. All 15
immediate post-disconnect checks returned 409.

Chromium rendered the approval page at 390 × 844 and 1920 × 1080 in both themes.
All 26 /look/ files matched the repository bytes and media types and were public for
one hour. The page remained no-store. The activated worker cached seven shared resources
and rendered the offline state with its font and artwork. Real provider delivery and
native installation remain unverified.

## Original client checks

| Client or check | Actual exercise | Result |
|---|---|---|
| [Official ntfy CLI 2.39.0](https://github.com/binwiederhier/ntfy/releases/tag/v2.39.0) | Downloaded linux_arm64 archive to an empty folder. Bearer publish with title and high priority, subscribe --poll to the same URL, checked text and priority | Pass |
| [ntfy curl examples](https://docs.ntfy.sh/publish/) | Local authenticated POST with Title, Tags and Priority urgent, PUT with Message, GET trigger with message parameter. JSON publication with markdown via HTTP client | Pass |
| [ntfy subscriptions](https://docs.ntfy.sh/subscribe/api/) | JSON filters and latest, curl SSE and raw polls. Python websockets 17.4 received open and a subsequent publication | Pass |
| Delivery | Replaced and cancelled a scheduled message, restarted before a three-second delivery, observed the live event. Cache disabled message absent from replay | Pass |
| Templates and gateways | Inline upper, UnifiedPush binary encoding, local Matrix target with foreign rejection, view, HTTP, broadcast and copy metadata | Pass for tested shapes. No Matrix homeserver or Android distributor |
| [Chump 1.6.0](https://pypi.org/project/chump/1.6.0/) | Set chump.ENDPOINT to the temporary /1/ URL. Application.get_user and send_message with title. Read body from paired feed and checked limits remaining | Pass |
| Pushover API | Created a group, added member, sent to group, observed retry after 30 seconds, cancelled by ID and separately by tag, checked receipts. Verified acknowledgement and target isolation | Pass |
| Pushover fields | Two partial Glances updates, validation, sounds, base64 file bytes, one-second TTL, internal callback rejection | Pass |
| Agent and phone | Six original approval and push tests, nine new contracts, one Rust signature test. Verified live rate setting change and denied revoked pairing | Pass |
| Tooling | Rust fmt, clippy all targets with warnings denied, cargo test, actionlint, worker syntax, static file inspection | Pass locally |
| First failures | OpenSSL could not use the initial key serialization. An empty JSON GET failed receipt lookup. Switched generation to PKCS#8 and allow empty GET bodies | Both reproduced and passed on rerun |
| Live delivery and deployment | Apple/Google delivery, real callback success, native clients, production TLS routing and other target binaries | Unverified |

## Measurement

One shared ARM64 Linux host, two Tokio workers, low scheduling priority, stripped static
binary **8,540,616 bytes**. Process resident memory from Linux VmRSS after socket startup
was **4,584 KiB**. After 1,000 simultaneous authenticated JSON streams had read their open
events it was **25,316 KiB**. The admin metric also reported 1,000 and each stream received
a message. The test raised the local rate limit to 3,000 per minute.

Each batch used 50 sequential authenticated POSTs of a nine-byte message to one topic
over a reused loopback connection with SQLite caching. Time covers the full HTTP response,
excluding subscriber processing. The second batch used the same topic as the 1,000 streams.

| Active streams | Median | p95 |
|---|---:|---:|
| 0 | 11.58 ms | 15.02 ms |
| 1,000 | 16.14 ms | 21.28 ms |

These observations describe one busy machine. No throughput or latency guarantee is implied.

## Compatibility limits

- Use a local token instead of a vendor account. Basic accepts the user name and an access token.
  Topics support exact and wildcard fallback ACLs. Per-user password login, account management,
  per-IP limits and vendor quotas are outside the hub. Pushover limits use 10,000 messages per
  app per fixed 30-day window. Groups belong to a single app.
- Scheduling accepts integer Unix seconds and s, m, h or d intervals up to 30 days. The topic
  cache lasts 12 hours. Replay considers the newest 10,000 rows or 10 MB across the cache.
  It lacks per-topic truncation headers. Uploads are capped at 15 MiB each and 100 MB total.
- Named templates are config.templates entries with message, title and priority fields.
  Inline and named substitutions support dotted JSON fields and upper, lower, trim and quote
  pipelines. No full Go template interpreter, built-in provider presets or timezone parser.
- UnifiedPush and Matrix require an authenticated publisher. The gateway accepts pushkeys
  under the configured HTTPS origin. Delivery-specific rendering, emoji expansion, application
  broadcasts, sounds, arbitrary HTTP actions and widgets belong to clients. URLs are intentionally
  restricted. No provider payment, mail, calling or mobile relay service is included.
