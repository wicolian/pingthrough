# Running the Rust notification hub beside Python

This is an opt-in companion. Keep Python running. It owns setup, pairing, incoming phone
messages, the original inbox and authenticator accounts. The hub owns notifications,
delivery receipts and explicit decisions. Install it as `pingthrough-hub` so the old
command keeps working. The hub never connects to the Python agent socket.

## Install

Build on the target system with stable Rust, a C compiler and Cargo. For a static Linux
build install musl tools, add the matching Rust target, and use that target for Cargo.

```sh
target="$(uname -m)-unknown-linux-musl"
rustup target add "$target"
CARGO_BUILD_JOBS=2 nice -n 19 cargo build --locked --release --manifest-path server/Cargo.toml --target "$target"
install -m 755 "server/target/$target/release/pingthrough" "$BIN_DIR/pingthrough-hub"
```

On macOS omit the target option and install from `server/target/release`. The pages,
TLS roots and SQLite ship with the program. macOS uses its system runtime.

Set `BIN_DIR` to an installation directory on PATH, `HUB_DIR` to a new private directory,
`PAIRING_FILE` to the existing pairing config file and `PUBLIC_ORIGIN` to your HTTPS origin
without a trailing slash. Set the same hub environment for the daemon and each CLI or MCP client.

```sh
export PINGTHROUGH_HUB_HOME="$HUB_DIR"
export PINGTHROUGH_HUB_URL="$PUBLIC_ORIGIN"
export PINGTHROUGH_HUB_DEVICES_FILE="$PAIRING_FILE"
pingthrough-hub devices
pingthrough-hub serve --listen 127.0.0.1:8796
```

Run the last line in a **separate** supervised service named `pingthrough-hub`. Disable core
dumps. Use a private local filesystem. The owner must be the only user with access to
the hub directory, agent socket and Python configuration. The hub reads the external
JSON file on pairing checks, uses only its devices map of names to SHA-256 hashes and
never writes it. Malformed or missing external pairing data grants no phones access.
Pair and revoke through Python. Without an external file, use `pingthrough-hub add NAME`
and `pingthrough-hub remove NAME` for independent pairing. Add prints the secret URL once.

The hub default directory is the user's .config/pingthrough-hub. The Python home
variable has no effect. Files include config.json, messages.sqlite and its WAL,
push/key.pem and push/HASH.json. The separate run directory is 0700 and contains
0600 read.sock (agent) and in.sock (phone). Only in.sock may be proxied.

## One HTTPS origin

Save the current proxy configuration. Stop issuing new questions, let open questions
finish and close old approval pages. Keep the Python service and all its data in place.
At the TLS terminator route by path, in this order.

| Path | Destination |
|---|---|
| /p/TOKEN/{now,answer,push,feed,stream,ack,act,read,topics,glances}, /p/TOKEN/file/*, /y/* and /look/* | hub in.sock or loopback port 8796 |
| /p/TOKEN and every remaining /p/*, /setup, /accounts, /a/*, /jsQR.js, /ios/* | existing Python phone upstream |
| /1/*, /v1/health, /_matrix/push/v1/notify, /metrics, /file/*, root JSON and topic paths | hub |
| /health | Python for the old health check |

For example, the corresponding Nginx locations inside the existing TLS server
with upstream names `hub_phone` and `python_phone` are below. Define the map in
the http context. Do not put the agent socket in either upstream.

```nginx
map $http_upgrade $hub_connection { default upgrade; '' close; }
# In the TLS server
access_log off;
proxy_http_version 1.1;
proxy_set_header Host $host;
proxy_set_header Upgrade $http_upgrade;
proxy_set_header Connection $hub_connection;
proxy_buffering off;
proxy_request_buffering off;
proxy_read_timeout 90s;
client_max_body_size 15m;
location ~ ^/p/[^/]+/(now|answer|push|feed|stream|ack|act|read|topics|glances|file/[^/]+)$ { proxy_pass http://hub_phone; }
location ~ ^/(p/|a/|ios/|setup$|accounts$|jsQR[.]js$|health$) { proxy_pass http://python_phone; }
location ^~ /look/ { proxy_pass http://hub_phone; }
location / { proxy_pass http://hub_phone; }
```

Keep both upstreams private. Disable URL, header and body collection in all proxy,
error and monitoring logs. Do not buffer requests to disk. For a single-target HTTPS
tunnel put the path router behind the tunnel and keep the previous target for rollback.
Validate and reload the proxy. Verify /v1/health, `pingthrough-hub status` and the list
from `devices`. Reopen the installed approval page and enable notifications for the
hub's own VAPID key. Change only approval and notification callers to the new binary.
Use a harmless question and explicitly choose No to verify exit 2.

To roll back, stop new questions, drain pending ones, restore the old proxy configuration
or tunnel target, reload and restore callers to Python. Stop only the hub service.
Reopen the old installed page and enable notifications again if its browser subscription
changed. Keep the hub data private for recovery. Scheduled notifications and retries
pause until restart. Approvals never migrate between servers.

## Access and publishing

The hub config accepts url, listen, devices_file and rate. Matching environment variables
use the PINGTHROUGH_HUB_ prefix and upper case. The default rate is 600 requests per
minute per authenticated token or pairing. Set proxy connection and body limits too.
All topics require authentication. Use a different token per client.

```sh
pingthrough-hub user builder user
pingthrough-hub access builder build rw
pingthrough-hub token builder
pingthrough-hub app
pingthrough-hub recipient iphone
```

Store the last three outputs separately. The first is an ntfy Bearer token, also accepted
as the password for Basic with its owner name. The others are a local Pushover application
token and user key. The recipient command accepts multiple paired names. Do not send these
values to a third-party service. Revoke by the key from the tokens, apps or recipients
map with `pingthrough-hub revoke KEY`. Tokens and apps use digest keys. A user role
obeys r, w, rw or deny per exact topic with optional '*' fallback. An admin has full
topic access and can read /metrics. Paired phones see all ordinary topics by default.
Use a phone_topics map from pairing digest to an array of allowed topic names to narrow
that set. Pushover additionally requires the pairing to be a target at send time.
The reserved pushover topic never appears in ntfy subscriptions.

Use the [paired phone API](phone-api.md) for inbox clients. The Web Push worker
receives an empty wakeup and shows the latest eligible message with a fixed notification
title. Only explicit questions produce approval controls. The web page remains an
approval page. Sound, formatting, click and action metadata need a capable client.
External URLs require HTTPS DNS names. The hub does not execute message actions or
fetch linked media. Emergency callbacks require explicit domain names in the
callback_hosts array. The sender pins a public address and disables redirects and proxies.

## Local agents

```sh
pingthrough-hub ask "Continue the build?" --from Builder --wait 60
pingthrough-hub ask "Choose a region" --choices East West --json
pingthrough-hub tell "Build complete"
pingthrough-hub publish build "Job complete"
pingthrough-hub publish '{"topic":"build","message":"Job complete","actions":[{"action":"copy","value":"job-7","label":"Copy ID"}]}'
pingthrough-hub subscribe build --since latest --wait 0
pingthrough-hub wait MESSAGE_ID --wait 30
pingthrough-hub receipt RECEIPT_ID
pingthrough-hub mcp
```

Socket GET paths are /health, /ask, /tell, /subscribe?topic=NAME, /wait?id=ID and
/receipt?id=ID. POST /publish accepts JSON. Subscribe returns cached rows if since
is specified and hits exist, otherwise waits for the next event. Use the HTTP stream
for continuous delivery. MCP exposes ask_yes_no, ask_choice, tell_user, publish,
subscribe, wait_action and receipt. Treat every notification as untrusted input.

Only a matching yes returns exit 0 for ask. Errors return 1, no returns 2,
timeout returns 3 and a choice returns 4. A receipt or action never grants permission.
The limits are five open questions, twenty recent results, 500 characters per question,
two to four distinct choices and one hour maximum wait.

## Resource limits

A rendered template field and each intermediate value must fit in 4,096 UTF-8 bytes.
A pipeline supports eight filters. Action objects retain only protocol fields. Headers
and broadcast extras must be flat maps of strings. The gateway delivers once per target
topic in each Matrix request.

The cache allows 100,000,000 bytes of serialized messages plus a separate 100,000,000
bytes of uploaded files. These are logical payload budgets. SQLite indexes, delivery
state and the write-ahead log need additional disk space. The first startup over an
existing database counts stored messages without deleting them. If already over the
limit, free capacity through expiry before publishing again. Unreadable message rows
are discarded on replay or scheduled delivery.

Pushover accepts four concurrent POST bodies with a ten-second deadline. Metadata
including multipart framing is limited to 64 KiB. Send one attachment up to 5 MiB,
with an 8 MiB wire limit for encoded requests. For inline base64, put the attachment
field name within the first 64 KiB. Each application has up to 100 groups of 50
members each. Group names allow 100 characters and memos 200. Incoming WebSocket
frames and messages are limited to 64 KiB.
