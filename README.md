<picture><source media="(prefers-color-scheme: dark)" srcset="docs/images/hero-dark.png"><img alt="A text message with a sign-in code on a locked phone, and an agent on a server that reads it with one command" src="docs/images/hero-light.png"></picture>

# pingthrough

Your agent runs on a server. It signs in to a site, and the site texts a code to **your phone**. You are asleep, or in a café, and the code dies in two minutes.

pingthrough sends those codes from your own phone to your own server, so your agent can read them. App notifications too, if you want. iPhone and Android. There is no account and no company in the middle.

- **One command for agents:** `pingthrough code github`. It is also an [MCP](https://modelcontextprotocol.io) server and a skill.
- **Works with the phone locked.** In our tests, real codes went from a locked iPhone to the server in 3 to 5 seconds.
- **Authenticator codes too.** Copy the accounts you choose from Google Authenticator, once. Then `pingthrough auth figma` makes the code on the server, with no phone and no 30-second race.
- **Holds back money and identity.** Bank, card, tax and ID messages are dropped on arrival, and such authenticator accounts are not copied. You type those codes yourself.
- **Remembers almost nothing.** A texted code lives in memory for five minutes and works once. No message is written to disk or to a log.
- **Small enough to read.** The server is one Python file with no dependencies.

## Install

### 1. On your server (Linux or macOS)

```sh
uv tool install git+https://github.com/wicolian/pingthrough
pingthrough setup
pingthrough add iphone
```

`setup` starts a background service. With [Tailscale](https://tailscale.com) on the server and the phone, it also makes a private https address that only your own devices can open. Without Tailscale, point your own https proxy at `127.0.0.1:8795` and run `pingthrough setup --url https://YOUR.HOST`.

`add` prints a secret link. Open it on the phone.

### 2. On your phone

The link opens a page with the steps for that phone. A bar at the bottom tells you when the first message arrives.

| | iPhone | Android |
|---|---|---|
| Runs as | a shortcut in Apple's Shortcuts app | [a small open source app](android/) |
| Text messages | yes (the steps shown are for iOS 27) | yes, see [the Android notes](android/README.md) |
| App notifications | iOS 27 and later, from the apps you pick | yes, from the apps you pick |

You make the iPhone shortcut by hand for now, in about two minutes: one trigger and one step. The page shows each tap. [Why there is no one-tap file yet](#the-iphone-shortcut-file).

### 3. For your agents

```sh
claude mcp add pingthrough -- pingthrough mcp      # Claude Code
codex mcp add pingthrough -- pingthrough mcp       # Codex
npx skills add wicolian/pingthrough                # or as a skill, for any agent with a shell
```

Agent on another machine? `ssh YOUR_SERVER pingthrough code github`.

## Use

```sh
pingthrough code github 120          # wait up to 120 s for a code that names GitHub, print it, forget it
pingthrough keep all                 # keep every notification for an hour, not only codes
pingthrough inbox whatsapp mum       # recent notifications with both words, as JSON
pingthrough hold "dr smith" payroll  # never take messages with these words
pingthrough devices                  # list phones
pingthrough remove iphone            # cut one off at once
```

### Authenticator codes

```sh
pingthrough accounts add             # prints a link that works for 15 minutes: open it on the phone
pingthrough accounts                 # list what was copied
pingthrough auth amazon 1234         # the code for that account, now
pingthrough accounts remove figma    # forget one
```

In Google Authenticator: menu, **Transfer accounts**, **Export accounts**, pick only what your agents need, and take a screenshot of the QR code. Then choose the screenshot on the page. The phone reads the QR code itself and the picture is not uploaded. Choose **Keep all exported accounts**, and delete the screenshot after.

This also ends most "tap yes on your phone" prompts at Google: choose **Try another way** there and use the authenticator code.

### Good to know

The site name matters. If two codes arrive together, an agent that asks for `github` never gets the other one.

Anything that can send HTTP can be a sender: [the protocol](docs/protocol.md) is one POST.

```sh
curl "$YOUR_LINK" --json '{"sender": "GitHub", "text": "771203 is your code"}'
```

## Before you trust it

A code is a key to an account, so know what this does.

- **Your agent gets real power.** Anything that runs as your user on the server can read a code while it waits. Do not run this on a machine you share.
- **Authenticator keys are stored on the server.** Making the codes there needs the keys there, in a file that only your user can read. Your second lock is then only as safe as that server. Copy only accounts you accept that for, and keep your main email out.
- **Phones can only put messages in.** Reading uses a separate local socket that only your user can open. A leaked phone link lets someone send you a fake code. It does not let them read one.
- **The money filter is a word list.** It covers many banks and payment apps, and holds back when it is not sure. It cannot know them all. Add your bank with `pingthrough hold`.
- **On iPhone the filter runs on your server.** Shortcuts sends every text there, and the server drops what it must not keep. The Android app filters on the phone first.
- **Notifications are written by strangers.** With `keep all`, a message can try to give your agent orders. The tools mark this text as untrusted, but treat it as a real risk.
- **Some sites forbid automated sign-in.** Use this for your own accounts, and check their terms.

Only install this on a phone that is yours.

## What does not work

- Passkeys, and sites that accept only a tap on your phone. There is no code to send or make.
- Notifications with hidden previews, and apps you locked with Face ID. iOS does not hand over their text.
- A phone with no internet, or with Tailscale switched off.

## The iPhone shortcut file

iOS opens a shortcut file only if Apple's tool signed it on a Mac that is signed in to iCloud. We have not published signed files yet. [`ios/make_shortcuts.py`](ios/make_shortcuts.py) builds both shortcuts from readable source, so with a Mac you can make your own:

```sh
python3 ios/make_shortcuts.py unsigned
shortcuts sign --mode anyone --input "unsigned/Pingthrough codes.shortcut" --output "Pingthrough codes.shortcut"
```

## Work on it

`python3 tests/test_pingthrough.py` starts a real server and talks to it the way a phone and an agent do. MIT licence. The QR reader is [jsQR](https://github.com/cozmo/jsQR) (Apache-2.0).
