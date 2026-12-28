# Python baseline checklist

| Command, file or route | Required behavior | Proof pending |
|---|---|---|
| setup --url --port --listen, serve, status, version, --version | HTTPS proxy or Tailscale, Linux or macOS service | pending |
| add, devices, remove, config.json | one-time setup link, SHA-256 only, immediate revoke | pending |
| PINGTHROUGH_HOME, XDG_RUNTIME_DIR, run/in.sock, run/read.sock | 0700 directory, 0600 sockets, no agent API over TCP | pending |
| /health on each door, GET /p/TOKEN | status and device | pending |
| /setup, /accounts, /jsQR.js, /ios/{codes,alerts}.shortcut | pages and conditional downloads | pending |
| /y/TOKEN/, app.webmanifest, /y/sw.js, icons | embedded, CSP, no referrer | pending |
| /p/TOKEN/push, push/key.pem, push/HASH.json | allowed services, VAPID, 404/410 retirement | pending |
| ask, --choices, --from, --json, --wait, tell, /ask, /tell, /p/TOKEN/{now,answer} | same origin, first explicit answer, disconnect, 5 open, 20 recent, no disk, exits 0/1/2/3/4 | pending |
| mcp | initialize, ping, tools/list, tools/call over stdio | pending |
| keep, hold, POST /p/TOKEN, code, inbox, /code, /inbox | memory only, private filter, one use, 5 min/1 hour | Python only |
| accounts add/remove/list, auth, /a/KEY, /accounts, /auth, accounts.json | 15 minute link, private file, TOTP | Python only |
