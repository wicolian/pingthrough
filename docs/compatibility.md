# Hub interoperability evidence

Tested the stripped ARM64 Linux musl release from 85ccb6b. All processes used fresh private
directories, synthetic pairings, loopback and spare TCP ports. No push providers, production
services or real credentials were used. These are local results. See [scope](features.md)
and [operator guide](hub.md).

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
