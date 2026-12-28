<picture><source media="(prefers-color-scheme: dark)" srcset="docs/images/hero-dark.png"><img alt="A text message with a sign-in code on a locked phone, and an agent on a server that reads it with one command" src="docs/images/hero-light.png"></picture>

# pingthrough

Your agent runs on a server. It signs in to a site, and the site texts a code to **your phone**. You are asleep, or in a café, and the code dies in two minutes.

pingthrough sends those codes from your own phone to your own server, so your agent can read them. App notifications too, if you want. iPhone and Android. There is no account and no company in the middle.

- **One command for agents:** `pingthrough code github`. It is also an [MCP](https://modelcontextprotocol.io) server and a skill.
- **Works with the phone locked.** In our tests, real codes went from a locked iPhone to the server in 3 to 5 seconds.
- **Authenticator codes too.** Copy the accounts you choose from Google Authenticator, once. Then `pingthrough auth figma` makes the code on the server, with no phone and no 30-second race.
- **Asks you, too.** `pingthrough ask "Pay 500 rupees to Airtel?"` shows the question on your phone and waits for your Yes or No.
- **Holds back money and identity.** Bank, card, tax and ID messages are dropped on arrival, and such authenticator accounts are not copied. You type those codes yourself.
- **Remembers almost nothing.** A texted code lives in memory for five minutes and works once. No message or question is written to disk or to a log.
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

There is also [an iPhone app](ios/App/) that you build yourself, with a free Apple ID. It shows your agents' questions full size, copies authenticator accounts from screenshots, and gives Shortcuts the action **Send to my server**. iOS lets no app read your texts, so the automation stays.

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

### Questions for you

Some steps need your own yes: a payment, a tax return, a signature. Your agent asks, your phone shows the question, also when it is locked, and the command returns what you tapped.

```sh
pingthrough ask "Pay 500 rupees to Airtel for the January bill?" && ./pay-the-bill
pingthrough ask "Which flight?" --choices "6E 204, 07:10" "AI 540, 09:30"
pingthrough tell "The return is filed"           # a notice, nothing to answer
```

| Printed | Exit code | |
|---|---|---|
| `yes` | 0 | you tapped Yes on this very question, in time |
| | 1 | an error, or the server stopped: nobody said yes |
| `no` | 2 | No, or "None of these" |
| `no answer` | 3 | the time was up (5 minutes, or `--wait SECONDS` up to an hour) |
| the choice | 4 | with `--choices`. This is never 0, and a choice cannot start with yes or no |

`--from NAME` says who asks. `--json` prints `{"answer": "yes"}`, or `{"answer": "choice", "choice": "AI 540, 09:30"}`.

To turn it on, open your phone link again (`pingthrough add` prints it once, so make a new one if it is gone) and choose **Also let agents ask you things**. On an iPhone you add that page to the Home Screen first, because iOS sends notifications only to web apps that are there. It needs iOS 16.4 and no app from a store. On Android it works in Chrome.

Apple or Google carry the notification, but it is empty: your phone gets the text from your own server. If it cannot, it shows "An agent needs you". The text can show on your lock screen, like any notification. The server needs the `openssl` command for this.

### Authenticator codes

```sh
pingthrough accounts add             # shows a QR code that works for 15 minutes: point your phone at it
pingthrough accounts add ~/shots     # or read screenshots right here: files, a folder, or drag them into the terminal
pingthrough accounts                 # list what was copied
pingthrough auth amazon 1234         # the code for that account, now
pingthrough accounts remove figma    # forget one
```

In Google Authenticator: menu, **Transfer accounts**, **Export accounts**, pick only what your agents need, and take a screenshot of the QR code. Then choose the screenshot on the page. The phone reads the QR code itself and the picture is not uploaded. Choose **Keep all exported accounts**, and delete the screenshot after.

Are the screenshots on your computer? Drop them on the same page, or read them in the terminal. That needs a picture reader, which you add once. The server still runs without it.

```sh
uv tool install --force "pingthrough[pictures] @ git+https://github.com/wicolian/pingthrough"
pingthrough accounts add export-1.png export-2.png
```

It says how many accounts are in, what was held back, and whether a part of a big export is missing. Then it offers to delete the pictures, and does that only if you type `yes`. Another tool can pipe the text of the codes to `pingthrough accounts add -`. Never put that text in the command itself: other programs can see it, and it stays in your shell history. Agents have no tool for any of this.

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
- **Phones put messages in and answer questions.** Reading and asking use a separate local socket that only your user can open. A leaked phone link lets someone send you a fake code, see your agents' questions, answer them, and add an authenticator account. It does not let them read a code or list your accounts. Run `pingthrough remove` if a link leaks.
- **A question stops a careful agent, not a malicious one.** An agent that follows its rules cannot take silence, a timeout or an error for a yes. But a bad program that runs as your user can skip the question, or add its own phone link and answer itself.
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

## The hub: topics, receipts and live streams

Want your scripts and servers to reach your phone too? The hub is a second program for that. It uses the same address, the same phones and the same command.

```sh
pingthrough hub on
pingthrough publish build "Job complete"         # a notification on your phones
pingthrough subscribe build --since all --wait 0 # read a topic, as JSON
pingthrough hub off                              # back to pingthrough alone, nothing lost
```

You [build it once](docs/hub.md#add-the-program) for now, because there is no release yet. Other machines publish to `https://YOUR.HOST/build` with [a token](docs/hub.md#access-and-publishing), the way ntfy clients do.
See also the [phone API](docs/phone-api.md), the [tested clients](docs/compatibility.md) and [which program does what](docs/parity.md).

## Work on it

`python3 tests/test_pingthrough.py` starts a real server and talks to it the way a phone and an agent do. `uv run --no-project --with zxing-cpp --with pillow python tests/test_pingthrough.py` also runs the tests that read pictures. With a built hub, `PINGTHROUGH_HUB_BIN=/path/to/it python3 tests/test_one_command.py` tests the two together. MIT licence. The QR reader is [jsQR](https://github.com/cozmo/jsQR) (Apache-2.0). The typeface is Onest (SIL Open Font License). The app icons belong to their owners: [more](pingthrough_files/look/LICENSES.txt).
