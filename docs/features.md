# Hub scope before the Rust build

"Have" describes the Python baseline. "Will build" is a target. See compatibility.md for actual results.
This is an independent implementation of public protocols. No vendor affiliation.

| [ntfy publishing](https://docs.ntfy.sh/publish/) | State |
|---|---|
| Topic PUT, POST, GET webhook, root JSON, header and query aliases | Will build |
| Title, UTF-8, priority, tags including emoji shortcodes, markdown | Will build as client metadata |
| Click, icon, linked and uploaded files, expiry | Will build with restricted URLs and authenticated downloads |
| View, HTTP, Android broadcast and copy buttons | Will build as client actions. The hub records taps separately from approvals |
| Delay, replace scheduled, cancel, sequence update, clear, delete | Will build |
| Named, predefined and inline templates, [functions](https://docs.ntfy.sh/publish/template-functions/) | Will build a bounded subset. Full Go evaluation, Sprig and vendor presets are outside the initial implementation |
| Cache control, Firebase suppression, UnifiedPush binary, Matrix gateway | Will build without Firebase delivery |
| Public topics, cross-site posting | Excluded by closed access requirement |
| SMTP in/out, phone calls | Optional. Deferred, need an operator mail or telephone service |
| [Subscriptions](https://docs.ntfy.sh/subscribe/api/) JSON lines, SSE, raw, WS, open and keepalive | Will build |
| Poll, since ID/time/interval/all/latest, scheduled, exact filters, several topics, replay caps | Will build |
| [Configuration](https://docs.ntfy.sh/config/) SQLite cache, attachments, user/admin, topic ACL, token, admin CLI, private socket | Will build |
| Proxy TLS, IPv6, config and environment, limits, health, Prometheus | Will build with operator HTTPS termination |
| Browser push for paired phones, including Home Screen app | Have empty VAPID wakeups. Will build for hub |
| Instant native Apple push, Firebase relay | Cannot self-host Apple's or Google's delivery infrastructure. Native Apple delivery needs developer enrollment |
| PostgreSQL, S3, clustering, draining, ban feed, profiling, per-IP bandwidth accounting, account portal, topic reservations, legal pages | Possible, deferred for single-owner SQLite deployment |
| Paid tiers, terms, payments | Hosted service features, excluded |
| [Pushover messages](https://pushover.net/api), JSON, form, multipart, token/user, multiple recipients, devices, time | Will build |
| Priorities -2 through 2, sounds, quiet hours, TTL, HTML, monospace, URL/title, attachment/base64 | Will build as delivery rules and client metadata |
| Validation, sounds catalog, quota headers and limits endpoint | Will build with local quotas |
| [Emergency receipts](https://pushover.net/api/receipts), retry, expiry, ack, cancel by ID or tag, callback | Will build |
| [Delivery groups](https://pushover.net/api/groups), membership, status, name | Will build for local recipients |
| [Glances](https://pushover.net/api/glances) partial widget updates | Will build local state |
| Subscription links, Teams, licensing, Open Client registration/sync, vendor encryption and custom sound hosting | Cannot issue vendor credentials, licenses or control vendor clients. Independent equivalents deferred |
