#!/usr/bin/env python3
"""End-to-end test on a running emulator: real text messages, real notifications, real taps.

A small server on this computer plays the person's server (see docs/protocol.md). The emulator reaches it at 10.0.2.2.
Every check that something did NOT arrive is followed by a message that must arrive, so silence is never the proof.
"""
import argparse, base64, http.server, json, os, queue, random, re, shlex, subprocess, sys, threading, time, urllib.parse
import xml.etree.ElementTree as ET

PKG = "io.github.wicolian.pingthrough"
ADB = os.path.join(os.environ["ANDROID_HOME"], "platform-tools", "adb")
READER = f"{PKG}/{PKG}.NotificationReader"
SDK = 0
SHOTS = ""
problems = []


# ---- the phone

def adb(*args, check=True, timeout=90):
    done = subprocess.run([ADB, *args], capture_output=True, text=True, timeout=timeout)
    if check and done.returncode:
        raise RuntimeError(f"adb {' '.join(args)}: {done.stdout} {done.stderr}")
    return (done.stdout + done.stderr).strip()

def sh(command, **more): return adb("shell", command, **more)

def shot(name):
    with open(f"{SHOTS}/{name}.png", "wb") as f:
        f.write(subprocess.run([ADB, "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout)

def nodes():
    for _ in range(5):
        sh("uiautomator dump /sdcard/ui.xml", check=False)
        try: return list(ET.fromstring(sh("cat /sdcard/ui.xml")).iter("node"))
        except (ET.ParseError, RuntimeError): time.sleep(1)
    return []

def texts(): return [t for n in nodes() for t in (n.get("text"), n.get("content-desc")) if t]

def center(node):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
    return (x1 + x2) // 2, (y1 + y2) // 2

def find(pattern):
    """The first thing on the screen whose text or description matches the whole pattern."""
    for n in nodes():
        if any(re.fullmatch(pattern, n.get(k) or "", re.I | re.S) for k in ("text", "content-desc")): return n

def tap(pattern, seconds=10, scroll=False):
    end = time.time() + seconds
    height = int(re.findall(r"x(\d+)", sh("wm size"))[-1])
    while time.time() < end:
        node = find(pattern)
        # What is half under the navigation bar is there, but a tap on it goes to the bar.
        if node is not None and not (scroll and center(node)[1] > height * 0.93 and time.time() < end - 3):
            sh("input tap %d %d" % center(node)); time.sleep(1.2)
            return True
        if scroll: sh("input swipe 500 1500 500 800 300")
        time.sleep(0.7)
    return False

# The flags close a settings page that was opened from the app and is still on top of it.
def open_app():
    sh(f"am start -W -f 0x14000000 -n {PKG}/.MainActivity"); time.sleep(1.5)
    for _ in range(3): sh("input swipe 500 700 500 2100 150")  # to the top
    time.sleep(0.7)

def back_to_app():
    """The way back a person takes."""
    for _ in range(6):
        if any(n.get("package") == PKG for n in nodes()): return True
        sh("input keyevent BACK"); time.sleep(1.2)
    return False

def open_shade():
    """Opens the list of notifications and goes down in it until the one of the app shows."""
    sh("cmd statusbar expand-notifications"); time.sleep(2)
    height = int(re.findall(r"x(\d+)", sh("wm size"))[-1])
    for _ in range(6):
        node = find("Sending to 10.0.2.2.*")
        if node is not None and center(node)[1] < height * 0.75: return node  # lower down it can be half covered
        sh("input swipe 500 1500 500 900 300"); time.sleep(1.2)

def open_link(url):
    sh("am start -W -f 0x14000000 -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d "
       + shlex.quote(f"pingthrough://pair?url={urllib.parse.quote(url, safe='')}")); time.sleep(1.5)

def sms(text, sender="15550100"):
    """A real incoming text message, through the modem of the emulator."""
    answer = adb("emu", "sms", "send", sender, text.replace("\n", "\\n"))
    if "OK" not in answer: raise RuntimeError(f"sms: {answer}")

def phone_has(part): return part in sh("content query --uri content://sms --projection body", check=False)

def notify(text, title="Example"):
    tag = f"t{random.randrange(10**9)}"
    sh(f"cmd notification post -S bigtext -t {shlex.quote(title)} {tag} {shlex.quote(text)}")


# ---- the server

class Server(http.server.ThreadingHTTPServer):
    daemon_threads = True
    def __init__(self, keep="codes"):
        super().__init__(("0.0.0.0", 0), Handler)
        self.token = "".join(random.choices("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_", k=43))
        self.url = f"http://10.0.2.2:{self.server_port}/p/{self.token}"
        self.host = f"10.0.2.2:{self.server_port}"
        self.keep, self.away, self.checks, self.got = keep, False, 0, []
        self.uris, self.accounts = [], {}  # authenticator links that came, and name -> secret
        self.hub, self.taps = None, []  # see Hub, and what the phone sent to it: (path, body)
        threading.Thread(target=self.serve_forever, daemon=True).start()

    def count(self, part): return sum(part in m["text"] for _, m in self.got)

    def wait(self, part, seconds=20):
        """Seconds until a message with this text came, or None."""
        start = time.time()
        while time.time() - start < seconds:
            if self.count(part): return round(time.time() - start, 1)
            time.sleep(0.1)

class Hub:
    """What a server with messages for the phone knows, see docs/phone-api.md. Without one it answers 404, like an old server."""
    def __init__(self): self.messages, self.questions, self.recent, self.streams, self.topics = [], [], [], [], {}
    def publish(self, topic, message, **more):
        m = {"id": f"m{random.randrange(10**9)}", "event": "message", "time": int(time.time()), "topic": topic, "message": message, "priority": 3, "read": False, **more}
        self.messages = sorted(self.messages + [m], key=lambda m: m["time"]); self.topics.setdefault(topic, {"mute": False, "quiet": None}); self.send(m); return m
    def send(self, m):
        for stream in self.streams: stream.put(m)
    def ask(self, text, who="Claude", choices=(), wait=240):
        q = {"id": f"q{random.randrange(10**9)}", "text": text, "from": who, "choices": list(choices), "wait": wait, "end": time.time() + wait}
        self.questions.append(q); return q
    def tell(self, text, who, ago=0): self.recent.insert(0, {"id": f"n{random.randrange(10**9)}", "text": text, "from": who, "answer": None, "choice": None, "by": "", "at": time.time() - ago})
    def get(self, what):
        now = time.time()
        if what == "now": return {"device": "test", "questions": [{**q, "seconds_left": q["end"] - now} for q in self.questions if q["end"] > now],
                                  "recent": [{**r, "seconds_ago": now - r["at"]} for r in self.recent]}
        if what == "feed": return {"messages": self.messages}
        if what == "topics": return {"topics": [{"topic": k, **v} for k, v in self.topics.items()]}
        if what == "glances": return {"glances": {}}
    def post(self, what, d):
        if what == "answer":
            q = next((q for q in self.questions if q["id"] == d["id"]), None)
            if not q: return 409
            self.questions.remove(q); self.recent.insert(0, {**q, "answer": d["answer"], "choice": d.get("choice"), "by": "test", "at": time.time()})
        if what == "topics": self.topics[d["topic"]] = {"mute": d["mute"], "quiet": d["quiet"]}
        for m in self.messages:
            if m["id"] == d.get("id"):
                if what == "read": m["read"] = True
                if what == "ack":
                    if m["receipt"]["acknowledged"]: return 409
                    self.take(m, "test")
        return 200
    def take(self, m, by):
        """A phone took the alarm: every phone hears of it."""
        m["receipt"] = {**m["receipt"], "acknowledged": True, "by": by}; self.send(dict(m))

def fields(data):
    """The (number, value) pairs of a protobuf message."""
    at = 0
    def number():
        nonlocal at; n = shift = 0
        while True:
            b = data[at]; at += 1; n |= (b & 127) << shift; shift += 7
            if b < 128: return n
    while at < len(data):
        key = number(); size = number()
        if key & 7 == 2: yield key >> 3, data[at:at + size]; at += size
        else: yield key >> 3, size

def accounts_in(uri):
    """(name, secret) of each account in the link of an authenticator QR code."""
    u = urllib.parse.urlsplit(uri); q = dict(urllib.parse.parse_qsl(u.query))
    if u.scheme == "otpauth": return [(urllib.parse.unquote(u.path.lstrip("/")).replace(":", ": "), q["secret"].encode())]
    export = [dict(fields(v)) for k, v in fields(base64.b64decode(q["data"])) if k == 1]
    return [(f"{a[3].decode()}: {a[2].decode()}", a[1]) for a in export]

class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def answer(self, status, body):
        data = json.dumps(body).encode()
        self.send_response(status); self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data))); self.end_headers(); self.wfile.write(data)
    def do_GET(self):
        self.server.checks += 1
        start = f"/p/{self.server.token}/"
        if self.path.startswith(start):
            what, hub = self.path[len(start):].split("?")[0], self.server.hub
            if hub and what == "stream": return self.stream(hub)
            found = hub and hub.get(what)
            return self.answer(200, found) if found is not None else self.answer(404, {"error": "not found"})
        ok = self.path == f"/p/{self.server.token}"
        self.answer(200 if ok else 403, {"ok": True, "device": "test", "keep": self.server.keep} if ok else {"error": "unknown device"})
    def stream(self, hub):
        lines = queue.Queue(); hub.streams.append(lines)
        self.send_response(200); self.send_header("Content-Type", "application/x-ndjson"); self.end_headers()
        event = {"event": "open", "id": "o"}
        try:
            while True:
                self.wfile.write(json.dumps(event).encode() + b"\n"); self.wfile.flush()
                try: event = lines.get(timeout=5)
                except queue.Empty: event = {"event": "keepalive", "id": "k"}
        except OSError: hub.streams.remove(lines)
    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if self.path == f"/p/{self.server.token}/accounts":
            result = {}
            self.server.uris += body["uris"]
            for name, secret in (a for uri in body["uris"] for a in accounts_in(uri)):
                result[name] = "already here" if name in self.server.accounts else "added"
                self.server.accounts[name] = secret
            return self.answer(200, {"accounts": result})
        start = f"/p/{self.server.token}/"
        if self.server.hub and self.path.startswith(start):
            self.server.taps.append((self.path[len(start):], body))
            status = self.server.hub.post(self.path[len(start):], body)
            return self.answer(status, {"ok": status == 200})
        if self.path != f"/p/{self.server.token}": return self.answer(403, {"error": "unknown device"})
        if self.server.away: return self.answer(503, {"error": "away"})
        self.server.got.append((time.time(), body))
        self.answer(200, {"result": "kept"})


# ---- helpers for the checks

def check(what, good, detail=""):
    print(f"{'ok  ' if good else 'FAIL'} {what}{f'  ({detail})' if detail not in ('', None) else ''}", flush=True)
    if not good: problems.append(what)
    return good

def note(what): print(f"     {what}", flush=True)

used = set()
def code():
    while True:
        c = str(random.randrange(210000, 999999))
        if c not in used: used.add(c); return c

def arrives(what, server, send, seconds=20):
    c = code(); send(c)
    took = server.wait(c, seconds)
    return check(what, took is not None, f"{took} s" if took is not None else "never came"), c

def stays_away(what, server, send, marker=None):
    """The message must not come, although a later one does."""
    c = code(); send(c)
    time.sleep(6)
    check("  the phone itself has it", phone_has(c) or c in sh("dumpsys notification --noredact"))
    later = code(); sms(f"{later} is your Example code")
    came = server.wait(later, 25)
    check(what, came is not None and server.count(marker or c) == 0, "" if came is not None else "the later message did not come either")
    return c

def reader_connected():
    for _ in range(30):
        if PKG in sh("dumpsys notification | sed -n '/Live notification listeners/,/Snoozed/p'", check=False): return True
        time.sleep(1)
    return False


# ---- the steps

def pairing(server):
    open_app(); shot("01-start")
    open_link(server.url); shot("02-pair")
    seen = " ".join(texts())
    check("the pair screen shows the host", server.host in seen)
    check("the pair screen does not show the secret", server.token not in seen)
    tap("Cancel"); open_app()
    check("a link alone does not pair, and does not even call the server", server.checks == 0 and find("Open camera") is not None)
    open_link("https://10.0.2.2/p/short"); check("a broken link is refused", find("This link does not work") is not None)
    tap("Close")
    open_link(server.url); tap("Connect"); time.sleep(3); open_app()
    check("Connect pairs", server.checks > 0 and find(re.escape(f"Connected to {server.host}")) is not None)
    check("the setup starts at its first step", find("Step 1 of 5") is not None)
    shot("03-setup")
    sh("cmd uimode night yes"); sh("settings put system font_scale 1.5"); time.sleep(2); open_app(); shot("03-setup-dark-large-text")
    sh("settings put system font_scale 1.0"); sh("cmd uimode night no"); time.sleep(2); open_app()
    c = code(); sms(f"{c} is your Example code"); time.sleep(5)
    check("nothing is sent before the person allows anything", not server.got)

def allow_restricted_settings(need):
    """What the app says to do: App info, three dots, Allow restricted settings, and back."""
    if not check("after the refusal the app says what to do", find("App info") is not None): open_app()
    shot(f"05-refused-{need.split()[1]}")
    tap("App info", 5, scroll=True); time.sleep(1)
    check("its button opens App info", find("Force stop") is not None)
    if not tap("More options", 5): return False
    shot("05-app-info-menu"); note(f"App info menu: {[t for t in texts() if len(t) < 60]}")
    found = tap("Allow restricted settings", 4)
    time.sleep(1); shot("06-after-allow-restricted"); note(f"after it: {[t for t in texts() if len(t) < 60][:12]}")
    check("Back leads to the app", back_to_app()); shot("06-back")
    return found

def is_blocked(shown): return any(re.search("denied access|restricted setting", t, re.I) for t in shown)

def sms_allowed(): return re.search(r"RECEIVE_SMS: granted=true", sh(f"dumpsys package {PKG}")) is not None
def reader_allowed(): return READER in sh("settings get secure enabled_notification_listeners") or f"{PKG}/.NotificationReader" in sh("settings get secure enabled_notification_listeners")

def permissions(server):
    open_app()
    tap("Allow the notification", scroll=True); shot("04-ask-notifications"); tap("Allow", 5); time.sleep(1)

    open_app(); tap("Allow texts", scroll=True); time.sleep(1); shot("04-ask-sms")
    asked = texts(); note(f"SMS question: {asked}"); blocked = is_blocked(asked)
    note(f"SMS blocked as a restricted setting: {blocked}")
    if not blocked: tap("Allow", 5)
    else: tap("OK|Close|Got it", 3); time.sleep(1)

    if not sms_allowed():
        note(f"restricted settings allowed by taps: {allow_restricted_settings('Read new text messages')}")
        tap("Allow texts", scroll=True); shot("07-ask-sms-again"); tap("Allow", 5)
    check("SMS permission given by taps", sms_allowed())

    open_app(); tap("Open settings", scroll=True); time.sleep(1); shot("08-notification-access")
    note(f"notification access page: {[t for t in texts() if len(t) < 200]}")
    tap("Allow notification access", 5); time.sleep(1); shot("09-notification-access-question")
    asked = texts(); note(f"question: {asked}")
    if is_blocked(asked):
        note("notification access blocked as a restricted setting"); tap("OK|Close|Got it", 3); back_to_app()
        note(f"restricted settings allowed by taps: {allow_restricted_settings('Read notifications')}")
        tap("Open settings", scroll=True); tap("Allow notification access", 5); shot("10-notification-access-again")
    tap("Allow", 5); time.sleep(1)
    check("notification access given by taps", reader_allowed())

    # Whatever the taps did not reach, so that the next checks still say something.
    if not sms_allowed(): sh(f"pm grant {PKG} android.permission.RECEIVE_SMS", check=False)
    sh(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS", check=False)
    if not reader_allowed(): sh(f"cmd notification allow_listener {READER}")
    open_app(); check("the reader is connected", reader_connected()); shot("10-setup-battery")
    check("the battery step can be skipped", tap("Skip", scroll=True)); shot("10-setup-test")
    tap("Send a test", scroll=True); time.sleep(2); shot("10-setup-works")
    check("the setup ends with a code that arrived", find("It got through.") is not None and server.count("test code") == 1)
    tap("Done", scroll=True); shot("11-on")
    check("then the app says On", find("Codes are going to .*") is not None)
    node = open_shade(); shot("12-shade")
    check("the permanent notification is there", node is not None)
    sh("cmd statusbar collapse")

def messages(server):
    ok, c = arrives("a code by SMS arrives", server, lambda c: sms(f"{c} is your GitHub code"))
    time.sleep(12)
    check("it arrives once, not twice", server.count(c) == 1, f"{server.count(c)} times")
    note(f"the messages app also showed it: {c in sh('dumpsys notification --noredact')}; its sender: {[m for _, m in server.got if c in m['text']]}")
    stays_away("a bank SMS stays on the phone", server, lambda c: sms(f"{c} is the OTP for your card ending 1234 at Example Bank"))
    stays_away("a bank notification stays on the phone", server, lambda c: notify(f"Your code is {c}", "Example Bank"))
    stays_away("an ordinary SMS stays on the phone", server, lambda c: sms(f"Your parcel {c} arrives today"))
    stays_away("an ordinary notification stays on the phone", server, lambda c: notify(f"Order {c} is ready"))

def assistant():
    """The system part that recognises codes. "Enhanced notifications" switches it."""
    return re.findall(r"\S+/\S+", sh("dumpsys notification | grep -A1 'Allowed notification assistants'"))

def set_enhanced(on):
    """Taps the switch a person would tap, and makes sure that Android took it."""
    if bool(assistant()) != on:
        sh("am start -W -f 0x14000000 -a android.settings.NOTIFICATION_ASSISTANT_SETTINGS"); time.sleep(2)
        tap("Enhanced notifications", 20, scroll=True); time.sleep(1)
        if on: tap("OK", 5)
        time.sleep(3)
    shot(f"14-enhanced-{'on' if on else 'off'}")
    check(f"Enhanced notifications is {'on' if on else 'off'}", bool(assistant()) == on)

def other_apps(server):
    """Codes in notifications of other apps. Android 15 hides them all. Later versions hide only those of the SMS app."""
    send = lambda c: notify(f"Your login code is {c}. Do not share it.")
    if SDK != 35:
        arrives("a code in another app's notification arrives", server, send); return
    stays_away("Android 15 hides a code in another app's notification", server, send)
    open_app(); check("the app says that Android hid it", tap("Show me how", 15, scroll=True)); shot("13-hidden")
    set_enhanced(False)
    arrives("with Enhanced notifications off, that code arrives", server, send)
    set_enhanced(True)
    stays_away("with Enhanced notifications on, it is hidden again", server, send)

def sms_app(server):
    """The notification of the SMS app, alone: what is left when Android keeps the text message itself from the app."""
    if SDK < 35: return
    sh(f"pm revoke {PKG} android.permission.RECEIVE_SMS"); time.sleep(2); open_app(); reader_connected(); time.sleep(3)
    send = lambda c: sms(f"{c} is your GitHub code")
    c = code(); send(c); time.sleep(16)
    check("Android hides a code in the notification of the SMS app", phone_has(c) and not server.count(c))
    open_app(); check("the app says that Android hid it", tap("Show me how", 15, scroll=True)); shot("15-hidden-sms")
    set_enhanced(False)
    arrives("with Enhanced notifications off, that code arrives", server, send)
    set_enhanced(True)
    sh(f"appops set {PKG} RECEIVE_SENSITIVE_NOTIFICATIONS allow")
    open_app(); time.sleep(4); reader_connected(); time.sleep(2)
    arrives("after the adb command, that code arrives", server, send)
    if SDK == 35: arrives("after the adb command, codes of other apps arrive too", server, lambda c: notify(f"Your login code is {c}"))
    sh(f"pm grant {PKG} android.permission.RECEIVE_SMS"); open_app()

def web_otp(server):
    text = lambda c: f"{c} is your Example code.\n\n@example.com #{c}"
    if SDK < 37:
        arrives("a WebOTP text message arrives", server, lambda c: sms(text(c))); return
    # Notifications may show codes at this point (adb command above), so look at the SMS path alone first.
    sh(f"cmd notification disallow_listener {READER}"); time.sleep(2)
    stays_away("Android 17 keeps a WebOTP text message from the SMS path", server, lambda c: sms(text(c)))
    sh(f"cmd notification allow_listener {READER}"); open_app(); reader_connected(); time.sleep(3)
    arrives("it arrives through the notification, after the adb command", server, lambda c: sms(text(c)))
    note(f"READ_OTP_SMS: {sh(f'appops set --uid {PKG} READ_OTP_SMS allow', check=False) or 'set'}")
    sh(f"cmd notification disallow_listener {READER}"); time.sleep(2)
    c = code(); sms(text(c)); note(f"with READ_OTP_SMS allowed the SMS path gives it after: {server.wait(c, 20)} s")
    sh(f"appops set --uid {PKG} READ_OTP_SMS default", check=False)
    sh(f"cmd notification allow_listener {READER}"); open_app(); reader_connected(); time.sleep(3)

def asleep(server):
    sh("input keyevent HOME"); sh("input keyevent SLEEP"); sh("dumpsys battery unplug"); time.sleep(2)
    note(sh("dumpsys deviceidle force-idle", check=False))
    state = lambda: (sh("dumpsys deviceidle get deep"), re.search(r"mWakefulness=(\w+)", sh("dumpsys power"))[1])
    note(f"before: {state()}")
    arrives("a code by SMS arrives with the screen off, in Doze", server, lambda c: sms(f"{c} is your GitHub code"), 15)
    sh("dumpsys deviceidle force-idle", check=False); note(f"after: {state()}")
    arrives("a code in a notification arrives with the screen off, in Doze", server, lambda c: notify(f"Your login code is {c}"), 15)
    note(f"after: {state()}")
    sh("dumpsys deviceidle unforce"); sh("dumpsys battery reset"); sh("input keyevent WAKEUP"); sh("wm dismiss-keyguard"); time.sleep(1)

def server_away(server):
    server.away = True
    c = code(); sms(f"{c} is your GitHub code"); time.sleep(12); server.away = False
    check("a code is sent again when the server was away for a moment", server.wait(c, 30) is not None)

def pause(server):
    node = open_shade()
    if node is not None:
        x, y = center(node); sh(f"input swipe {x} {y} {x + 700} {y} 200"); time.sleep(3)
        check("the notification comes back when it is swiped away", open_shade() is not None)
    if find("Pause") is None:  # the buttons are folded away
        node = open_shade()
        arrows = [n for n in nodes() if re.fullmatch("Expand", n.get("content-desc") or "")]
        if node is not None and arrows:
            y = center(node)[1]
            sh("input tap %d %d" % center(min(arrows, key=lambda n: abs(center(n)[1] - y)))); time.sleep(1.5)
        shot("16-shade")
    check("the notification has a Pause button", tap("Pause", 5)); shot("16-paused-shade"); sh("cmd statusbar collapse")
    c = code(); sms(f"{c} is your GitHub code"); time.sleep(8)
    open_app(); shot("17-paused")
    check("the app says Paused", find("Paused. Nothing leaves this phone.") is not None)
    tap("Turn on"); time.sleep(1)
    ok, later = arrives("after Resume codes arrive again", server, lambda c: sms(f"{c} is your GitHub code"))
    check("a code that came during the pause was never sent", server.count(c) == 0)

def other_link(server):
    other = Server()
    open_link(other.url); shot("18-replace")
    seen = " ".join(texts())
    check("a second link names both servers and asks", other.host in seen and server.host in seen and find("Replace") is not None)
    tap("Cancel")
    arrives("after Cancel the first server still gets the codes", server, lambda c: sms(f"{c} is your GitHub code"))
    check("the second server got nothing", other.checks == 0 and not other.got)

def test_button(server):
    open_app(); before = len(server.got); tap("Send a test", scroll=False); time.sleep(3)
    check("Send a test reaches the server", len(server.got) == before + 1 and "test code" in server.got[-1][1]["text"])
    shot("19-test")

def whole_notifications(server):
    open_app(); tap("Settings"); shot("20-settings")
    check("with a server that keeps codes only, whole apps cannot be picked", not tap("Choose apps", 8, scroll=True) and find("Whole notifications") is not None)
    server.keep = "all"; sh("input keyevent HOME"); open_app(); time.sleep(2); tap("Settings")
    tap("Choose apps", 8, scroll=True); time.sleep(3); shot("20-apps")
    check("the app picker opens for a server that keeps all", find("Done") is not None)
    tap("Done")

EXPORTS = [os.path.join(os.path.dirname(os.path.abspath(__file__)), "exports", f"export-{i}.png") for i in (1, 2, 3)]

def on_phone():
    """The export pictures in the phone's own collection: name -> id."""
    rows = sh("content query --uri content://media/external/images/media --projection _id:_display_name", check=False)
    return {name: int(i) for i, name in re.findall(r"_id=(\d+), _display_name=(export-\d\.png)", rows)}

def put_exports():
    for path in EXPORTS: adb("push", path, f"/sdcard/Pictures/{os.path.basename(path)}")
    for _ in range(10):
        sh("content call --uri content://media --method scan_volume --arg external_primary", check=False); time.sleep(2)
        if len(on_phone()) == 3: return on_phone()
    raise RuntimeError("the phone did not find the pictures")

def share(i):
    """What the share button of a photo app does. The address is also the data, because the shell gives its permission only for that."""
    uri = f"content://media/external/images/media/{i}"
    sh(f"am start -W -f 0x10000001 -a android.intent.action.SEND --eu android.intent.extra.STREAM {uri} -d {uri} -t image/png -n {PKG}/.ImportActivity"); time.sleep(4)

def authenticator(server):
    """An export in three pictures: one is shared from a photo app, two are chosen in the app."""
    ids = put_exports()
    open_app(); tap("Pause"); share(ids["export-1.png"]); shot("30-import-paused")
    check("while paused, a shared export is not sent", find("Paused. Nothing leaves this phone.") is not None and not server.uris)
    tap("Turn on"); time.sleep(3); shot("31-import-part")
    check("after Turn on it is sent, and the app says what is missing", len(server.accounts) == 10 and find("1 of 3 read.") is not None, len(server.accounts))
    tap("Choose screenshots"); time.sleep(3); shot("32-import-picker")
    seen = nodes(); note(f"picker: {[t for t in texts() if len(t) < 60][:14]}")
    thumbs = [n for n in seen if re.match("(Photo|Screenshot|Image) taken on", n.get("content-desc") or "", re.I)]
    for n in thumbs[:3]: sh("input tap %d %d" % center(n)); time.sleep(0.7)
    chosen = len(thumbs) >= 3 and tap("Add.*|Done", 5)
    time.sleep(4)
    note(f"chosen in the picker: {chosen}")
    if not check("the pictures can be chosen in the app", len(server.accounts) == 30, len(server.accounts)):
        for i in ids.values(): share(i)
    shot("33-import-done")
    check("all accounts of the three codes arrive", len(server.accounts) == 30 and find("accounts are in.") is not None, len(server.accounts))
    check("the bank account in the export never left the phone", not any("Bank" in name for uri in server.uris for name, _ in accounts_in(uri)))
    check("the app names it, and what happened", tap("Example Bank: sam@example.com", 20, scroll=True)); shot("34-import-list")
    for _ in range(4): sh("input swipe 500 700 500 2100 150")
    offered = tap("Delete 3 screenshots", 5); time.sleep(2); shot("35-import-delete"); note(f"question: {[t for t in texts() if len(t) < 90][:8]}")
    tap("Allow|Delete|Move to trash", 5); time.sleep(3); shot("36-import-deleted")
    check("the app offers to delete the pictures, and then they are gone", offered and not on_phone(), on_phone())
    sh("am start -W -a android.intent.action.VIEW -d " + shlex.quote(f"otpauth://totp/Example%20Shop:sam?secret={LINK_SECRET}&issuer=Example%20Shop")
       + f" -n {PKG}/.ImportActivity"); time.sleep(3); shot("37-import-link")
    check("a link asks first, and sends nothing before the tap", shows("Add Example Shop: sam\\?") and "Example Shop: sam" not in server.accounts)
    tap("Add to .*", 5); time.sleep(3)
    check("an otpauth link opens in the app and is sent", "Example Shop: sam" in server.accounts)
    sh("am start -W -f 0x10008000 -a android.intent.action.VIEW -d " + shlex.quote(server.uris[0]) + f" -n {PKG}/.ImportActivity"); time.sleep(3); shot("38-import-link-many")
    tap("Cancel", 5)

def example_messages(hub, newest=120):
    """What an ordinary day looks like."""
    now = int(time.time())
    hub.publish("front-door", "Someone rang", time=now - 5 * 3600)
    hub.publish("nightly-backup", "Done, 41 GB", time=now - 3 * 3600)
    hub.publish("claude", "Tests pass. The fix is live.", time=now - newest)
    hub.publish("shop", "All pages answer again.", time=now - 26 * 3600)
    hub.topics["shop"]["quiet"] = None
    hub.topics["claude"]["quiet"] = hub.topics["front-door"]["quiet"] = ["22:00", "07:00"]
    hub.topics["nightly-backup"]["mute"] = True

def shows(pattern, seconds=30):
    end = time.time() + seconds
    while time.time() < end:
        if find(pattern) is not None: return True
        time.sleep(1)
    return False

RECEIPT = {"id": "r1", "acknowledged": False, "expired": False, "by": ""}

def shade_has(text): return text in sh("dumpsys notification --noredact")

def agents(server):
    """Messages, a question and an alarm from the server, and who may ring."""
    server.hub = None; open_app(); check("with an old server the home screen is as before", find("Codes are going to .*") is not None)
    hub = server.hub = Hub(); example_messages(hub, 5)
    # The phone asks an old server again only now and then, and when the person opens the app.
    sh("input keyevent HOME"); time.sleep(1); open_app()
    check("the home screen shows what agents say", shows("All quiet. Codes go to .*") and shows("Tests pass. The fix is live.")); shot("60-hub-home")
    check("what was there before does not ring", not shade_has("Tests pass. The fix is live."))
    sh("input keyevent HOME")
    hub.publish("claude", "The build is ready.", actions=[{"id": "b1", "action": "http", "label": "Ship it", "url": "https://example.com/ship"}]); time.sleep(6)
    check("a new message rings", shade_has("The build is ready."))
    hub.publish("nightly-backup", "Backup is slow today."); time.sleep(6)
    check("a silent sender does not", not shade_has("Backup is slow today."))
    open_app(); tap("The build is ready.|Claude. The build is ready.*", 10); time.sleep(1); shot("61-hub-message")
    tap("Ship it", 10); time.sleep(2)
    check("a button in a message is only told to the server", any(p == "act" and d["action"] == "b1" for p, d in server.taps) and not any(p == "answer" for p, _ in server.taps))

    sh("input keyevent HOME"); q = hub.ask("Pay 500 rupees to Airtel?"); time.sleep(8)
    check("a question shows up as a notification", shade_has("Pay 500 rupees to Airtel?"))
    open_app(); check("the app asks it", shows("Pay 500 rupees to Airtel\\?") and find("Claude asks") is not None); shot("62-hub-question")
    check("nothing is answered before the tap", not any(p == "answer" for p, _ in server.taps))
    tap("Yes", 5); time.sleep(3)
    check("Yes goes to the server for this question", ("answer", {"id": q["id"], "answer": "yes"}) in server.taps); shot("63-hub-answered")
    q = hub.ask("Which flight?", choices=("AI 540, 09:30", "6E 2134, 11:05")); check("a question can have choices", shows("Which flight\\?")); shot("64-hub-choices")
    tap("6E 2134, 11:05", 5); time.sleep(3)
    check("the choice goes to the server", ("answer", {"id": q["id"], "answer": "choice", "choice": "6E 2134, 11:05"}) in server.taps)

    sh("input keyevent HOME"); sh("input keyevent SLEEP"); time.sleep(2)
    m = hub.publish("shop", "Nobody can buy right now.", title="Your shop is down.", priority=5, receipt=dict(RECEIPT)); time.sleep(8); shot("65-hub-alarm-locked")
    check("an alarm turns the screen on", re.search(r"mWakefulness=(\w+)", sh("dumpsys power"))[1] == "Awake")
    sh("input keyevent WAKEUP"); sh("wm dismiss-keyguard"); open_app()
    check("the app shows the alarm", shows("Your shop is down.")); shot("66-hub-alarm")
    tap("I have it", 5); time.sleep(3)
    check("I have it goes to the server, and the alarm is over", ("ack", {"id": m["id"]}) in server.taps and find("All quiet. Codes go to .*") is not None)

    m = hub.publish("shop", "Nobody can pay right now.", title="Your payments are down.", priority=5, receipt=dict(RECEIPT))
    check("the next alarm shows up", shows("Your payments are down.") and shade_has("Nobody can pay right now.")); hub.take(m, "Priya")
    check("when somebody else takes it, the app says who", shows("Priya has it.")); shot("66-hub-taken")
    check("and its notification is gone", m["id"] not in sh("cmd notification list")); tap("Done", 5)

    sh("settings put global auto_time_zone 0"); sh("cmd alarm set-timezone Asia/Kolkata", check=False); time.sleep(2)
    hub.topics["claude"]["quiet"] = hub.topics["front-door"]["quiet"] = ["16:30", "01:30"]  # ten in the evening to seven, over there
    open_app(); tap("Settings", 5); tap("Choose", 8, scroll=True); time.sleep(2); shot("67-hub-ring")
    check("the list shows who may ring", find("Who may ring this phone.") is not None and find("Nightly backup") is not None)
    tap("Always: Shop", 5, scroll=True); time.sleep(1); shot("68-hub-ring-menu"); tap("Daytime", 5); time.sleep(3)
    zone = sh("getprop persist.sys.timezone"); note(f"time zone: {zone}")
    wanted = {"Asia/Kolkata": ["16:30", "01:30"]}.get(zone, ["22:00", "07:00"])
    check("Daytime is sent as night in UTC", hub.topics["shop"] == {"mute": False, "quiet": wanted}, hub.topics["shop"])
    open_app(); tap("Pause", 5); time.sleep(2); hub.ask("Still there?"); check("a question also comes while paused", shows("Still there\\?"))
    tap("No", 5); time.sleep(2); check("then the app is still paused", shows("Paused. Nothing leaves this phone.")); tap("Turn on", 5)

LINK_SECRET = "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP"

def restart(server):
    adb("reboot"); time.sleep(20); adb("wait-for-device", timeout=300)
    for _ in range(120):
        if sh("getprop sys.boot_completed", check=False) == "1": break
        time.sleep(2)
    time.sleep(25); sh("wm dismiss-keyguard", check=False)
    arrives("after a restart, without opening the app, SMS codes arrive", server, lambda c: sms(f"{c} is your GitHub code"), 40)
    reader_connected()
    arrives("after a restart codes from other apps arrive", server, lambda c: notify(f"Your login code is {c}"), 30)
    check("after a restart the permanent notification is back", open_shade() is not None); sh("cmd statusbar collapse")

def nothing_is_saved(server):
    files = sh(f"run-as {PKG} sh -c 'find . -type f | xargs cat' 2>/dev/null | strings", check=False)
    log = sh(f"logcat -d --uid $(pm list packages -U {PKG} | sed 's/.*uid://')", check=False)
    check("the app's files were read", server.token in files)
    # The codes are random, and the files hold the times of the messages in milliseconds. This shows which of the two was found.
    found = [files[max(0, files.index(c) - 20):files.index(c) + 26] for c in used if c in files]
    check("no code is in the app's files", not any(c in files for c in used), found or "")
    secrets = [x for uri in server.uris for _, s in accounts_in(uri) for x in (base64.b32encode(s).decode(), base64.b64encode(s).decode()[:24])]
    secrets += [LINK_SECRET] + [uri[40:80] for uri in server.uris]
    check("no authenticator secret is in the app's files or log", server.uris != [] and not any(x in files or x in log for x in secrets))
    check("no code or secret is in the app's log", not any(c in log for c in used | {server.token}), f"{len(log)} characters")

def day(): sh("cmd uimode night no"); time.sleep(2)
def night(): sh("cmd uimode night yes"); time.sleep(2)
def text_size(scale): sh(f"settings put system font_scale {scale}"); time.sleep(2)
def screen_size(size=None, density=None):
    sh(f"wm size {size or 'reset'}"); sh(f"wm density {density or 'reset'}"); time.sleep(4)
    sh("wm dismiss-keyguard", check=False)

def end_of_page(): sh("input swipe 500 1000 500 300 200", check=False); time.sleep(1)

def looks():
    """Pictures only: the paired app by day, at night, with the largest text, and on a small phone."""
    def tour(name, all_screens=True):
        open_app(); shot(f"{name}-home"); end_of_page(); shot(f"{name}-home-end")
        open_app(); tap("Settings", 5, scroll=True); shot(f"{name}-settings"); end_of_page(); end_of_page(); shot(f"{name}-settings-end")
        open_app(); tap("Send a test", 5, scroll=True); time.sleep(2); shot(f"{name}-arrived")
        open_app(); tap("Pause", 5, scroll=True); time.sleep(1); shot(f"{name}-paused"); tap("Turn on", 5, scroll=True)
        sh(f"am start -W -f 0x10008000 -n {PKG}/.ImportActivity"); time.sleep(1); shot(f"{name}-import")
        sh("am start -W -f 0x10008000 -a android.intent.action.VIEW -d " + shlex.quote(f"otpauth://totp/Example%20Shop:sam?secret={LINK_SECRET}&issuer=Example%20Shop") + f" -n {PKG}/.ImportActivity"); time.sleep(1); shot(f"{name}-import-ask"); tap("Cancel", 5, scroll=True)
        open_link("https://codes.example.com/p/" + "A" * 43); shot(f"{name}-replace"); tap("Cancel", 5, scroll=True)
    text_size("1.0"); day(); tour("40-day")
    night(); tour("41-night")
    day(); text_size("2.0"); tour("42-text200"); text_size("1.0")
    screen_size("720x1280", 320); tour("43-small"); screen_size()
    day()

def hub_looks(server):
    """Pictures only: what agents say and ask, by day, at night, with the largest text, and on a small phone."""
    hub = server.hub = Hub(); example_messages(hub); sh("input keyevent HOME"); time.sleep(1)
    def tour(name):
        open_app(); time.sleep(3); shot(f"{name}-home")
        sh(f"am start -W -n {PKG}/.MainActivity"); q = hub.ask("Pay \u20b9500 to Airtel?"); shows("Pay .500 to Airtel.", 20); time.sleep(1); shot(f"{name}-question"); hub.questions.remove(q)
        q = hub.ask("Which flight to Chennai?", choices=("AI 540, 09:30", "6E 2134, 11:05", "Wait for a cheaper one")); shows("Which flight.*", 20); time.sleep(1); shot(f"{name}-choices"); hub.questions.remove(q); time.sleep(7)
        open_app(); tap("Claude. Tests pass.*", 5, scroll=True); time.sleep(1); shot(f"{name}-message")
        open_app(); tap("Settings", 5, scroll=True); tap("Choose", 12, scroll=True); time.sleep(2); shot(f"{name}-ring")
        sh("settings put global heads_up_notifications_enabled 0"); open_app()  # its notification would lie over the picture
        m = hub.publish("shop", "Nobody can buy right now.", title="Your shop is down.", priority=5, receipt=dict(RECEIPT)); shows("Your shop is down.", 20); time.sleep(1); shot(f"{name}-alarm")
        hub.take(m, "Priya"); shows("Priya has it.", 20); time.sleep(1); shot(f"{name}-taken"); tap("Done", 5, scroll=True)
        hub.messages.remove(m); hub.send({**m, "id": m["id"] + "x", "event": "delete", "sequence_id": m["id"]}); time.sleep(1)
        sh("settings put global heads_up_notifications_enabled 1")
    tour("70-day")
    night(); tour("71-night"); day()
    text_size("2.0"); tour("72-text200"); text_size("1.0")
    screen_size("720x1280", 320); tour("73-small"); screen_size()

def first_look(server):
    """Every screen before and during the setup, without going through Android's questions."""
    for name, change, back in (("day", day, None), ("night", night, day), ("text200", lambda: text_size("2.0"), lambda: text_size("1.0")),
                               ("small", lambda: screen_size("720x1280", 320), screen_size)):
        change()
        sh(f"pm clear {PKG}"); time.sleep(1)
        open_app(); shot(f"50-{name}-connect")
        tap("Paste a link instead", 5, scroll=True); shot(f"51-{name}-paste"); tap("Use the camera", 5, scroll=True)
        open_app(); sh(f"pm grant {PKG} android.permission.CAMERA", check=False); tap("Open camera", 5, scroll=True); time.sleep(4); shot(f"52-{name}-camera")
        open_link(server.url); shot(f"53-{name}-pair"); tap("Connect", 5, scroll=True); time.sleep(3); open_app(); shot(f"54-{name}-notification")
        sh(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS"); open_app(); shot(f"55-{name}-texts")
        sh(f"pm grant {PKG} android.permission.RECEIVE_SMS"); open_app(); shot(f"56-{name}-apps")
        sh(f"cmd notification allow_listener {READER}"); open_app(); shot(f"57-{name}-battery")
        tap("Skip", 5, scroll=True); shot(f"58-{name}-test")
        tap("Send a test", 5, scroll=True); time.sleep(3); shot(f"59-{name}-arrived"); tap("Done", 5, scroll=True)
        if back: back()

def history(server):
    """A few real messages, so that the list at home is a real one."""
    open_app()
    notify(f"Your code is {code()}", "Example Bank"); time.sleep(2)
    for text in ("is your GitHub code", "is your Figma sign-in code"): sms(f"{code()} {text}"); time.sleep(4)

def film(server):
    """Two short recordings with Android's animations on."""
    for name in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"): sh(f"settings put global {name} 1")
    def record(name, steps):
        for old in ("day", "night"):
            sh(f"cmd uimode night {'yes' if old == 'night' else 'no'}"); time.sleep(2); steps[0]()
            camera = subprocess.Popen([ADB, "shell", "screenrecord --size 720x1600 --bit-rate 12000000 --time-limit 12 /sdcard/film.mp4"])
            time.sleep(1.5); steps[1](); camera.wait(timeout=40)
            adb("pull", "/sdcard/film.mp4", f"{SHOTS}/film-{name}-{old}.mp4"); shot(f"film-{name}-{old}-end")
    record("test", (open_app, lambda: tap("Send a test")))
    sh("settings put global heads_up_notifications_enabled 0")  # the text message itself would lie over the capsule
    record("code", (open_app, lambda: sms(f"{code()} is your GitHub code")))
    for name in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"): sh(f"settings put global {name} 0")
    day()

def unpair(server):
    open_app(); tap("Settings"); tap("Unpair", 12, scroll=True); shot("27-unpair"); tap("Unpair", 5); time.sleep(2)
    c = code(); sms(f"{c} is your GitHub code"); time.sleep(8)
    check("after Unpair nothing is sent", server.count(c) == 0)
    files = sh(f"run-as {PKG} sh -c 'find . -type f | xargs cat' 2>/dev/null | strings", check=False)
    check("after Unpair the phone has forgotten the link", server.token not in files)

def release_build(path, server):
    adb("uninstall", PKG); adb("install", path); before = server.checks
    open_link(server.url)
    check("the release app refuses a link without https", find("This link does not work") is not None and server.checks == before)
    open_link("https://codes.example.com/p/" + "A" * 43); shot("28-release-pair")
    check("the release app asks about an https link", find("Connect") is not None)

def main():
    global SDK, SHOTS
    p = argparse.ArgumentParser()
    p.add_argument("--test-apk", required=True); p.add_argument("--release-apk", required=True); p.add_argument("--shots", required=True)
    p.add_argument("--screens", action="store_true", help="only take pictures and films of every screen")
    a = p.parse_args()
    SHOTS = a.shots; os.makedirs(SHOTS, exist_ok=True)
    SDK = int(sh("getprop ro.build.version.sdk")); print(f"Android {sh('getprop ro.build.version.release')}, API {SDK}")
    for name in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"): sh(f"settings put global {name} 0")
    sh("settings put system screen_off_timeout 1800000"); sh("wm dismiss-keyguard")
    # 4 means "a file the person downloaded": then Android restricts the app as it does on a real phone.
    adb("push", a.test_apk, "/data/local/tmp/test.apk")
    if SDK >= 35: print(sh("pm install --package-source 4 /data/local/tmp/test.apk"))
    else:  # Android 14 has no such option. This is the mark its installer sets.
        sh("pm install /data/local/tmp/test.apk"); sh(f"appops set {PKG} ACCESS_RESTRICTED_SETTINGS deny")
    server = Server()
    steps = [
        ("Pair", lambda: pairing(server)), ("Allow", lambda: permissions(server)), ("Messages", lambda: messages(server)),
        ("Codes from other apps", lambda: other_apps(server)),
        ("The SMS app's notification", lambda: sms_app(server)), ("WebOTP", lambda: web_otp(server)),
        ("Screen off", lambda: asleep(server)), ("Server away", lambda: server_away(server)), ("Pause", lambda: pause(server)),
        ("Authenticator import", lambda: authenticator(server)), ("A second link", lambda: other_link(server)), ("Test button", lambda: test_button(server)),
        ("Agents", lambda: agents(server)),
        ("Whole notifications", lambda: whole_notifications(server)), ("Restart", lambda: restart(server)),
        ("What is saved", lambda: nothing_is_saved(server)), ("Looks", looks), ("Unpair", lambda: unpair(server)),
        ("Release build", lambda: release_build(a.release_apk, server)),
    ]
    if a.screens:
        steps = [("Before and in the setup", lambda: first_look(server)), ("Authenticator import", lambda: authenticator(server)),
                 ("Messages", lambda: history(server)), ("Looks", looks), ("Agents", lambda: hub_looks(server)), ("Film", lambda: film(server))]
    for name, step in steps:
        print(f"\n{name}", flush=True)
        try: step()
        except Exception as e:
            print(sh("logcat -d -b crash | tail -40", check=False))
            check(f"{name} ran to its end", False, repr(e)[:600]); shot(f"error-{name.replace(' ', '-')}")
    print(f"\n{len(problems)} failed: {problems}" if problems else "\nAll checks passed.")
    sys.exit(1 if problems else 0)

if __name__ == "__main__": main()
