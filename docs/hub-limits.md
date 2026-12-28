# Hub admission and storage audit

This describes the Rust process and supersedes earlier limit descriptions for it.
A KiB is 1,024 bytes. Storage budgets below use decimal MB. Public health checks
and embedded pages consume no request body. Keep TLS, connection limits and slow
header timeouts at the proxy too. The body limits here apply to application reads,
not HTTP transport buffers, socket counts or a whole-process RSS guarantee.

## Input inventory

The public router checks origin, URI length (8 KiB) and header name/value bytes
(64 KiB). Only static GET and HEAD requests under /y/ and /look/ bypass the origin
check. Neither path selects a file from disk. No handler takes Axum's automatic
Bytes or JSON extractor on an unauthenticated request.

| Source in server/src | Admission order and limit |
|---|---|
| ntfy.rs auth, handle | Read Bearer, Basic or the auth parameter and check the token hash before decoding general parameters or reading a body. Check each topic permission before a raw upload or subscription. For root JSON and Matrix, identify the topic inside the authenticated 64 KiB envelope and check write access per target. Matrix permits 32 targets and deduplicates topics. |
| upload.rs topic_body, ntfy.rs publish | Raw uploads take a shared and publisher-specific permit when crossing 64 KiB, up to 15 MiB. The Bytes argument is already bounded. JSON, Matrix, templates, links and UnifiedPush stay within 64 KiB. The 10-second idle timeout and 120-second wall limit apply to streamed input. |
| limits.rs json_tree, ntfy.rs actions and render | Every request decoded into a generic JSON tree passes the 64 KiB gate. Action JSON uses from_str on at most 8 KiB. Templates permit eight filters per field expression and check the 4,096-byte output and intermediate limits. |
| upload.rs credential, probe and read | Pushover first checks a query token if supplied. Otherwise it buffers up to 64 KiB for up to ten seconds and looks only for the top-level token. JSON uses a streaming map visitor and IgnoredAny, form data uses a field iterator and multipart uses a prefix-only extractor. The app token (128 bytes maximum) must be complete within the prefix. Invalid credentials never acquire an upload permit. Small authenticated requests need none. The full parse checks for conflicting tokens and rechecks revocation. |
| upload.rs JsonFields, form_fields, multipart | Only authenticated message POSTs may exceed 64 KiB. JSON uses a second from_slice deserializer with borrowed RawValue spans, never a generic tree. Only scalar metadata and one inline base64 string are decoded. from_str decodes individual strings. Metadata excludes the raw encoded span so escaped slashes count toward the file. Form data discounts the percent-encoded payload. Multipart discounts file bytes only, including framing in metadata. A file is at most 5 MiB decoded. The largest wire envelope is 3 times the padded base64 length plus 64 KiB. Further reads have ten seconds idle and 120 seconds total. |
| phone.rs handle | Check pairing digest and rate before any reads. Writes need same-origin JSON, at most 64 KiB via topic_body, then json_tree. Recheck pairing before changing state. Live streams recheck pairing and visibility. |
| cli.rs agent, run, mcp, call_text | Only the 0600 Unix agent socket accepts local publish. Its sole to_bytes call caps the body at 64 KiB. CLI JSON arguments and bounded MCP lines use the same tree limit. Drop null tool arguments before checking required strings. Local response chunks are limited to 10,100,000 bytes. A borrowed RawValue passes subscription JSON through as text. Decision results and errors use the smaller tree gate. |
| approvals.rs choices | Unix socket only. Decode a typed string list with from_str on at most 8 KiB. Two to four labels of at most 60 characters each. Five open questions and 20 recent results, text up to 500 characters and sender up to 40. These limits imply at most four UTF-8 bytes per character. No SQLite writes. |
| limits.rs local_json, main.rs config and devices, cli.rs admin | Operator-selected local files only. Read at most 2 MiB plus a sentinel byte before from_slice. Reject oversized writes. Admin edits hold the exclusive config lock. No network caller selects a config path. |
| push.rs send and signature test | A verified pairing selects one subscription file by digest. Check size at 8 KiB before decoding one string with from_slice. Registered endpoints must match the provider allowlist and link limits. The signature and claims from_slice calls in the unit test use locally generated VAPID data. Signature to_bytes is fixed-width output. |
| store.rs get, message, read_messages | SQL selects state and message JSON of at most 64 KiB each. Decode with json_tree. Ignore oversized legacy records without parsing them. Drop malformed replay or scheduled records. File downloads check the caller's topic or paired visibility before reading the blob. |
| stream.rs subscribe and limits.rs held | Only authenticated subscriptions use the broadcast receiver. Client WebSocket messages and frames are limited to 64 KiB. Replay responses and downloads retain capacity through their response body. The Bytes conversion here is outbound. |

## Stored and repeated fields

- Topics and sequences allow 64 ASCII bytes. A stream can name 32 topics in 2,048
  bytes. Message filters allow 4,096 bytes, titles 1,024 bytes, tags 512 bytes
  and other filters 64 bytes. Both protocols limit tags to 512 bytes and 32 parts.
- An ntfy message and its entire serialized record must each fit in 64 KiB.
  Text bodies over 4,096 bytes normally become files. Titles allow 1,024 bytes,
  links and icons 2,048, filenames 200 and template names 128. Three actions
  share 8 KiB. Method and action names allow 16 bytes, labels and intents 256,
  URLs 2,048 and text or body 4,096. Headers and extras each allow 16 string
  pairs with 128-byte names and 1,024-byte values.
- Pushover allows 64 metadata fields with 64-byte names. The message limit is
  4,096 bytes and 1,024 characters, title 1,000 and 250, URL 512, URL title
  400 and 100, sound 32, callback 2,048 and filename 200. User and device
  lists each allow 2,048 bytes and 50 entries. Target expansion stops at 50
  distinct pairings. There are up to 100 groups per app, 50 members per group,
  400 bytes and 100 characters per name, 800 bytes and 200 characters per memo,
  64 bytes per member device. Glance text fields allow 400 bytes and 100
  characters. Other metadata fields allow 256 bytes. The state row limit also
  applies to the combined group list.
- Phone state uses server-issued IDs, 64-byte topic names, booleans and validated
  five-character UTC times. Paired device names are at most 128 bytes. Links
  and subscription addresses are never returned in the feed.

## Write inventory and shared budgets

| Resource | Per principal | Total |
|---|---:|---:|
| Serialized cached messages, including scheduled | 10 MB | 100 MB |
| Uploaded files | 20 MB | 100 MB |
| Pending messages plus their files, charged in both applicable budgets above | 10 MB | 50 MB |
| State keys plus values | 10 MB | 100 MB |
| Large uploads in progress | 2 | 4 |
| File downloads | 2 | 8 |
| Subscription slots | 1,024 | 2,048 |
| Concurrent replay or feed reads, each up to 10 MB or 10,000 rows | 2 | 8 |
| Live event buffer, charged by publisher with 31,250 bytes minimum per event | 4 MB | 16 MB and 512 channel slots |
| Eligible push previews | 2 MB | 8 MB |
| Outbound push and callback jobs | 8 | 32 |

The principal is the SHA-256 digest of a publishing token, Pushover application or
paired link, or the local socket identity. Separate tokens for one user have separate
budgets. Internal ownership fields are stripped before delivery. Pre-upgrade rows
are counted globally under legacy because the original publisher cannot always be
reconstructed. Quotas measure logical payload bytes. Indexes, WAL, transport and
allocator overhead are additional.

- **store.rs publish** inserts a message and optional blob after authorization,
  validation and capacity checks. A replacement, the new insert and any emergency
  receipt share one transaction. A rejected replacement rolls back. Delivery
  releases scheduled bytes. Deletion and expiry release stored bytes.
- **store.rs put** writes state keys up to 160 bytes and values up to 64 KiB after
  checking ownership charges and crediting a replaced row. App credentials cover
  groups, Glances, quota counters and receipts, including later acknowledgement,
  retry, cancellation and callback updates. Pairing credentials cover topic
  preferences, read markers and action taps. The scheduler handles at most 128
  scheduled rows or 2 MB per tick before adding eligible retries.
- **usage.sql** backfills two sets of counters once, from existing messages and state.
  Its two INSERT triggers upsert one fixed-size counter row per owner. Delete and
  delivery triggers release charges in the same transaction. The server serializes
  access with its database mutex. No client may supply the stored owner.
- **limits.rs** releases leases on cancellation or drop. Subscribers share one
  reference-counted event. A saturated publisher receives a capacity error for
  new direct messages. Pending messages wait for capacity. Push wakeups are
  best-effort and can be skipped under load. Refresh the feed after reconnecting.

Back up the stopped hub database before upgrading. Schema migration adds ownership
columns and accounting triggers. Restore the pre-upgrade backup before using an
older binary. Oversized legacy records remain on disk and count toward usage until
expiry or removal. Review any oversized settings separately before modifying them.

## Local verification against 1794e68

The original binary for the regression comparisons was built from 1794e68.
The corrected server was the static Linux ARM64 release from 18b4c92
(9,419,864 bytes). Test processes ran in user systemd scopes with a 2 GiB
memory ceiling, swap disabled, temporary configuration, synthetic inputs and
spare loopback ports. No production services or push providers were used.

| Contract | Before | Corrected build |
|---|---|---|
| Pushover credential boundary | A file with a late token was accepted. Missing credentials returned 400 after ordinary parsing. | Both oversized missing-token and late-token requests returned 413. The same attachment with an early token succeeded. A small request with a trailing token still worked. |
| Template input | An oversized, flat JSON template body returned 200. | 413, while a raw file larger than the same threshold succeeded. |
| Small requests | Of ten synchronized legitimate publishers, four succeeded and six received 429. | Ten succeeded. A separate run with 200 ms between headers and content also delivered all ten. |
| Repeated tags | A 513-byte emergency tag was accepted. | 512 bytes accepted, 513 rejected. Excess part count also rejected. |
| Shared storage | A second delayed 5.1 MB file under one publisher was accepted. | 429. Another publisher succeeded and cancellation freed the first publisher's space. Separate SQLite fixtures verified isolation at 10 MB of pending text and 10 MB of cached messages. File charges survived restart. |
| Valid transfers | A 4 MiB file with escaped slashes returned 413. A 4 MiB multipart transfer at 3 Mbit/s returned 408 at ten seconds. | Both returned 200. Both downloads matched the submitted bytes. The throttled transfer completed in 11.24 seconds. |
| MCP | Null message and notice text were accepted. | Both calls returned errors. A null sender used the ordinary agent label. No bogus notification was created. |

The original high-memory and connection-starvation attacks were not run.
The checks above establish the listed boundary behavior. They do not measure
peak RSS under hostile traffic or establish a denial-of-service guarantee.

Verified the schema upgrade, retention of pre-upgrade messages and the VAPID public key,
delivery, replacement, cancellation, and equality between usage counters and actual
stored byte totals. The official ntfy CLI 2.39.0, WebSocket client, Chump 1.6.0,
30-second emergency retry and cancellation by tag passed locally. The 21 hub tests,
six shared Rust process tests, 22 Python tests with optional dependencies, worker
test and Rust signature test passed. Formatting, strict Clippy and Cargo audit passed.
