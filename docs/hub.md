# The hub: topics, receipts and live streams

pingthrough works without this. The hub is a second program that adds private topics that scripts and
servers publish to, delivery receipts, live streams for apps, and the ntfy and Pushover addresses that
existing tools know. You keep one address, one command and the phones you have.

## Turn it on

```sh
pingthrough hub on
```

That is all, once the program is on the machine. `pingthrough setup` does it too when it finds the program.
There is nothing to tap on a phone, no second address and nothing to change in your proxy. Then:

```sh
pingthrough publish build "Job complete"     # a notification on your phones
pingthrough ask "Continue the build?"         # the same command as before, with the same exit codes
pingthrough status                            # says if the hub runs
pingthrough hub off                           # back to pingthrough alone
```

`hub off` keeps the hub's messages, topics and tokens for the next `hub on`. Your phones, accounts and codes
never move, and notifications stay on. A question that is open when the hub stops ends with an error, never with a yes.

## Add the program

There is no release to download yet, so build it once with stable Rust and a C compiler (Linux or macOS):

```sh
git clone https://github.com/wicolian/pingthrough && cd pingthrough
cargo build --locked --release --manifest-path server/Cargo.toml
install -m 755 server/target/release/pingthrough ~/.local/bin/pingthrough-hub
pingthrough hub on
```

It must be on your PATH as `pingthrough-hub`. Somewhere else? Name it once: `PINGTHROUGH_HUB_BIN=/path/to/it pingthrough hub on`.
After you replace the program with a newer one, run `pingthrough hub on` again.

## How the two fit together

- **One door.** Phones and tools talk only to pingthrough. It passes the hub's paths to the hub's phone socket as they come, also
  streams, WebSockets and uploads, and writes none of it to disk or to a log. The hub's agent socket is never passed on.
- **One pairing.** The hub reads the phones from pingthrough's own config file and never writes it. `pingthrough remove iphone`
  closes that phone's streams within about a second, and its link gets 403 at once.
- **One set of notifications.** Both use the same push key and the same subscriptions.
- **One place for a question.** While the hub is on, `ask`, `tell` and the MCP tools go to the hub, else to pingthrough. Never to both.
- **The hub stopped?** Its service starts it again. Until then its paths answer 503, and codes, accounts and new phones still work.

The hub is a service of your own user, `pingthrough-hub`. Its files are in `~/.config/pingthrough/hub`: `config.json`, `messages.sqlite` and
`run/` with two sockets, all private to your user. `push` there is a link to pingthrough's own folder. Sign-in codes, accounts and the inbox never go to the hub.

A topic cannot have one of the names that pingthrough answers itself: a, accounts, answer, ask, auth, code, health, inbox, ios, look, p, setup, tell and y.

## Access and publishing

All topics require authentication over the network. Use a different token per client.
The default rate is 600 requests per minute per token or phone. To change it, set `rate` in the
hub's config.json. `hub on` writes url and devices_file there itself.

```sh
pingthrough user builder user
pingthrough access builder build rw
pingthrough token builder
pingthrough app
pingthrough recipient iphone
```

Store the last three outputs separately. The first is an ntfy Bearer token, also accepted
as the password for Basic with its owner name. The others are a local Pushover application
token and user key. The recipient command accepts multiple paired names. Do not send these
values to a third-party service. Revoke by the key from the tokens, apps or recipients
map with `pingthrough revoke KEY`. Tokens and apps use digest keys. A user role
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
pingthrough ask "Continue the build?" --from Builder --wait 60
pingthrough ask "Choose a region" --choices East West --json
pingthrough tell "Build complete"
pingthrough publish build "Job complete"
pingthrough publish '{"topic":"build","message":"Job complete","actions":[{"action":"copy","value":"job-7","label":"Copy ID"}]}'
pingthrough subscribe build --since latest --wait 0
pingthrough wait MESSAGE_ID --wait 30
pingthrough receipt RECEIPT_ID
pingthrough mcp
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

## Advanced: your own proxy in front of both

You do not need this. pingthrough uses one thread for each open stream, so for many hundreds of streams at once a proxy can go
to the hub directly. Turn the hub on as above, then route by path. The hub's upstream is `~/.config/pingthrough/hub/run/in.sock`, and pingthrough's is
the address or socket you use now. Never give the proxy a `read.sock`.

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
location ~ ^/(p/|a/|y/|ios/|look/|setup$|accounts$|jsQR[.]js$|health$) { proxy_pass http://python_phone; }
location / { proxy_pass http://hub_phone; }
```

Turn off URL, header and body collection in every proxy and monitoring log, because a phone link is a secret. On this route a removed
phone's stream ends at the next message or within 15 seconds. Before `pingthrough hub off`, send everything to pingthrough again.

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
