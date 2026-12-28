# Protocol

A phone sends one HTTPS request for each message. Anything that can send HTTP can be a sender.

## Address

`pingthrough add NAME` makes one secret link for each device:

    https://HOST[:PORT]/p/TOKEN

`TOKEN` is 43 characters of base64url (256 random bits). The server keeps only its SHA-256 hash.

## Send a message

    POST https://HOST/p/TOKEN
    Content-Type: application/json

    {"app": "Messages", "sender": "GitHub", "text": "771203 is your GitHub code"}

All fields are strings. `text` is required. `app` is the app name, `sender` is the notification title or the phone number.
Two more are optional: `app_id` (used when `app` is empty, as iOS leaves it for some apps) and `subtitle` (for example a group name).
A body that is not JSON is read as plain `text`. The largest body is 64 KB.

Answer, always JSON:

| Status | Body | Meaning |
|---|---|---|
| 200 | `{"result": "kept"}` | an agent can read it now |
| 200 | `{"result": "duplicate"}` | the same code came a moment ago |
| 200 | `{"result": "held-back"}` | it is about money or identity, so it was dropped |
| 200 | `{"result": "no-code"}` | no sign-in code in it, and this server keeps codes only |
| 200 | `{"result": "empty"}` | `text` was empty |
| 403 | `{"error": "unknown device"}` | wrong or removed link |
| 413 | `{"error": "too big"}` | body over 64 KB |

## Check a link

    GET https://HOST/p/TOKEN   ->   200 {"ok": true, "device": "NAME", "keep": "codes"}

`keep` is `codes` or `all`. A sender should send only messages with a code when it is `codes`.

## Pair the Android app

The setup page opens this link:

    pingthrough://pair?url=<percent-encoded https://HOST/p/TOKEN>

The app must show HOST and ask the person before it saves the link.
