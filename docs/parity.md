# Python and Rust boundary

The hub runs behind Python, which stays the only door. Python keeps phone setup, sign-in codes,
authenticator accounts and the forwarded inbox. While the hub is on, notifications and
decisions are the hub's. [One command](hub.md) switches it. The status below is about the hub itself.

On the local ARM64 release, all six applicable existing HTTP and socket tests passed
with the original assertions. The fixture selects the executable, private home and
link format. All 22 Python tests passed with picture dependencies. The 15 independent hub
contracts are in tests/test_hub.py. See [compatibility](compatibility.md) for client proof.

| Command, file or route | Status | Evidence or boundary |
|---|---|---|
| serve --listen, status, version, --version, /health | Pass | Process startup per test, status and version contract, loopback health |
| add, devices, remove, config.json | Pass | Local add prints /y/TOKEN/ once. Checked hash storage, removal and external read-only pairing revocation |
| run/in.sock and run/read.sock | Pass | Separate hub home. Tested 0700 directory, 0600 sockets, denied TCP agent operations and denied answers on read socket |
| /y/TOKEN/, app.webmanifest, /y/sw.js, icons and /look/* | Pass locally | Direct and linked Chromium navigation, styled decisions in both themes, offline fallback and all 26 shared assets. Native install unverified |
| /p/TOKEN/push, push/key.pem, push/HASH.json | Partial | Allowlist, permissions, key interoperability and removal tested. Rust signature verified separately. No live push or provider 404/410 |
| ask, --choices, --from, --json, --wait, tell, /ask, /tell, /p/TOKEN/{now,answer} | Pass | First explicit decision, wrong tap, foreign site, duplicate, lost caller, timeout, restart, typography controls, privacy and exits 0/1/2/3/4. Five open and twenty recent limits are source-only |
| mcp | Partial | Rust publish and subscribe round trip. Decision tools use the same socket handlers. No external MCP host test |
| setup --url --port --listen, systemd/launchd, Tailscale, original runtime directory | Python | `pingthrough hub on` runs the hub as its own service and forwards its paths. tests/test_one_command.py. systemd run for real, launchd unverified |
| /setup, /accounts, /jsQR.js, /ios/*, /a/KEY, /p/TOKEN and remaining paired paths | Python | Existing phone setup and incoming routes stay there |
| keep, hold, code, inbox, /code, /inbox | Python | Original private filter, one-use delivery and memory-only forwarding stay there |
| accounts add/remove/list, auth, /auth, accounts.json | Python | Account import, storage and authenticator operations stay there |
