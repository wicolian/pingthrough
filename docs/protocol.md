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

## Questions

The page `https://HOST/y/TOKEN/` does this. An app can do the same with these three requests.

    GET https://HOST/p/TOKEN/now

    {"device": "iphone", "key": "<VAPID public key, or empty>",
     "questions": [{"id": "wdIL...", "text": "Pay 500 rupees?", "from": "Claude", "choices": [], "wait": 300, "seconds_ago": 4.1, "seconds_left": 295.9}],
     "recent": [{"id": "r1Ww...", "text": "Which flight?", "from": "Claude", "answer": "choice", "choice": "AI 540, 09:30", "by": "iphone", "seconds_ago": 60.2}]}

`questions` are open, oldest first. `recent` holds the last 20 that ended, and notices, which have `answer: null`. All of it is in memory only.
`answer` is `yes`, `no`, `choice` or `no answer`. The text is plain text, up to 500 characters.

    POST https://HOST/p/TOKEN/answer
    Content-Type: application/json

    {"id": "wdIL...", "answer": "yes"}

A question without `choices` takes `yes` or `no`. One with `choices` takes `{"answer": "choice", "choice": "<the exact text>"}`, or `no` for none of these.
The first answer wins.

| Status | Meaning |
|---|---|
| 200 | this was the answer, and the agent is still there to get it |
| 409 | answered already, out of time, the agent has gone, or not an answer to this question |
| 403 | wrong or removed link, not JSON, or sent by another site |

    POST https://HOST/p/TOKEN/push
    Content-Type: application/json

    {"endpoint": "https://web.push.apple.com/..."}

Turns on notifications for this phone. One address for each link, the newest wins. Only the push services of Apple, Google, Mozilla and Microsoft are accepted (400 for any other).
The push that arrives has no content: ask `/now` for the question. A push service that answers 404 or 410 ends the subscription.

A sender must show the question in full before it offers Yes, and tie the tap to the `id` that is on the screen.

## Pair the Android app

The setup page opens this link:

    pingthrough://pair?url=<percent-encoded https://HOST/p/TOKEN>

The app must show HOST and ask the person before it saves the link.
