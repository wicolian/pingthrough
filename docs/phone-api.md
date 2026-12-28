# Paired phone API

Use HTTPS under the paired /p/{TOKEN}/ prefix. Never log this URL. Revoked links return 403.
Send application/json for writes. On success writes return {"ok":true}. Treat all message fields as
untrusted plain text, including HTML or Markdown. Only /now may present an approval. Never interpret
a message, action or receipt as a question or send its contents to /answer.

| Request | Body or response |
|---|---|
| GET feed?since=all | {"messages":[...]} oldest first. Also accepts latest, seconds since epoch, duration like 10m, or last message ID (exclusive) |
| GET stream?since=ID | NDJSON. One event per line. Omit since for live only. Ignore open and keepalive. Reconnect using the last ID, refresh feed on a gap |
| POST read | {"id":"message-id"} marks this message read on this pairing |
| POST ack | {"id":"message-id"} acknowledges an active emergency. Conflict 409 when closed |
| POST act | {"id":"message-id","action":"button-id"} records a tap, never runs an HTTP request |
| GET topics | {"topics":[{"topic":"build","mute":false,"quiet":null}]} |
| POST topics | {"topic":"build","mute":false,"quiet":["22:00","07:00"]} replaces preferences. UTC, start inclusive, end exclusive, null disables quiet hours |
| GET glances | {"glances":{...}} current local widget fields |

A message has id, event ("message", "clear" or "delete"), time (Unix seconds), topic,
message text and priority (1–5). Optional title, tags, actions, click, icon, attachment,
sequence_id, expires, read, receipt and sound. Replace by topic and sequence_id. Remove on
delete, dismiss on clear. A button has id, label and action (view, copy, broadcast or http).
Require an explicit tap. Never forward credentials to another origin. Block private networks,
redirects and non-HTTPS schemes. Do not automatically fetch remote content. For uploaded files
use GET file/{id} under this pairing. Mute affects alerts only. High and emergency bypass quiet hours.
Push contains no payload. Refresh both feed and /now after wakeup.

## Emergency receipts

On both the phone feed and live stream, an emergency message includes a receipt object.

```json
{"receipt":{"id":"receipt-id","acknowledged":false,"expired":false,"by":""}}
```

Use the **message ID** for POST ack. Acknowledgement sets acknowledged to true and
by to the acknowledging device name. Until then, by is empty. Cancellation by ID or
tag sets expired to true only for pending alarms. It leaves acknowledged receipts unchanged.

The hub saves the decision and clears the alert before attempting a stream update.
If the stream is full, the decision still stands. When an update arrives, replace the
existing row by message ID. The original time stays the same. Close the alarm when
either flag is true. Updates do not trigger a push. Only targeted phones can see them.

While an alarm is open, refresh GET feed?since=TIME with Unix seconds at or before
the original message time. The lower time bound is inclusive and returns the current
receipt, including natural expiry. A message ID cursor is exclusive and may skip changes
to the same ID. The Pushover application API still returns a receipt ID string when
sending and numeric flags on receipt lookup.

## Question updates

When a yes/no question or choice opens or closes, a paired phone stream receives
one line, `{"event":"questions"}`. A tap, a timeout or a disconnected caller can
close a question. Fetch GET now immediately to see the current state. Never save
the line as a message or use it as a cursor. It carries no text or identifier.

These hints are best effort. They use a separate bounded channel, never enter the
feed or a topic subscription, and cannot block the decision. Refresh GET now on
connection and reconnection too. Ignore unknown event types.

## Existing decisions

GET now keeps the original questions and recent arrays. Only questions can be answered.
The optional notification object is a separate preview for the installed Web Push worker.
It has id, topic, message and silent. Treat it as an ordinary notification and never as
an approval. Use the feed for history. See [the approval contract](protocol.md#questions).
