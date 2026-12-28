"""Runs the real server as a separate process and talks to it the way a phone and an agent do.

    python3 tests/test_pingthrough.py
    uv run --no-project --with zxing-cpp --with pillow python tests/test_pingthrough.py      # with the tests that read pictures
"""
import base64, hashlib, json, os, pty, re, socket, subprocess, sys, tempfile, threading, time, unittest, urllib.error, urllib.parse, urllib.request
from pathlib import Path

SCRIPT = Path(__file__).resolve().parent.parent / "pingthrough.py"
sys.path.insert(0, str(SCRIPT.parent))
import pingthrough as pt
try: import zxingcpp; from PIL import Image
except ImportError: zxingcpp = None
reads_pictures = unittest.skipUnless(zxingcpp, "needs zxing-cpp and pillow")

HUB = os.environ.get("PINGTHROUGH_HUB_BIN")
COMMAND = [HUB] if HUB else [sys.executable, SCRIPT]

CODES = {  # message: the code a person would read in it
    "G-482913 is your Google verification code.": "482913",
    "123456 is your OTP for login to Swiggy. Do not share.": "123456",
    "Your GitHub authentication code: 771203": "771203",
    "Your X confirmation code is 5kq8zz2": "5kq8zz2",
    "Your Discord verification code is: 339 201": "339201",
    "<#> 8841 is your Uber code. Never share this code. Reply STOP ALL to +1 415-555-0403": "8841",
    "Use OTP 602914 to log in to your Airtel account. Valid for 10 mins. Call 18001034444 for help": "602914",
    "LinkedIn: your verification code is AB12CD": "AB12CD",
    "OTP is 4417 for Zomato, valid till 28/12/2026 17:05": "4417",
    "Your login code: 90210. https://t.me/login/90210": "90210",
    "Dinner at 8? call me on 9876543210": None,
    "Your order 4455667 has shipped": None,
    "Meeting moved to 2026": None,
}
PRIVATE = [
    "123456 is OTP for txn of INR 4,500 at AMAZON on HDFC Bank card ending 1234", "Your Aadhaar OTP is 991203 - UIDAI",
    "OTP for UPI registration is 445566", "Use 338812 to login to SBI NetBanking", "554433 is your OTP to log in to Groww",
    "OTP for e-verify of your Income Tax Return is 112233", "Your OTP is 445511 to pay Rs.500", "Chase: your one-time code is 118822",
    "PayPal: 662211 is your security code", "Your HMRC access code is 551144", "Your ID.me code is 771166", "Coinbase code 991188", "GOV.UK One Login: your code is 220011",
    "Your Mercury code is 220012", "Stripe verification code: 220013", "Code 4411 for your €20 order",
]


# A Google Authenticator export with one account, from the public documentation of github.com/dim13/otpauth
EXPORT = "otpauth-migration://offline?data=CjEKCkhlbGxvId6tvu8SGEV4YW1wbGU6YWxpY2VAZ29vZ2xlLmNvbRoHRXhhbXBsZTAC"


def export(part, size, *accounts):
    """One code of a Google Authenticator export, with made-up accounts."""
    block = lambda number, value: bytes([number << 3 | 2, len(value)]) + value
    data = b"".join(block(1, block(1, hashlib.sha1(name.encode()).digest()[:10]) + block(2, name.encode()) + bytes([4 << 3, 1, 5 << 3, 1, 6 << 3, 2])) for name in accounts)
    return "otpauth-migration://offline?data=" + urllib.parse.quote(base64.b64encode(data + bytes([2 << 3, 1, 3 << 3, size, 4 << 3, part - 1, 5 << 3, 77])), "")


def picture(path, *texts):
    """A screenshot with these QR codes under each other."""
    page = Image.new("RGB", (900, 900 * len(texts) or 900), "white")
    for i, text in enumerate(texts): page.paste(Image.fromarray(zxingcpp.create_barcode(text, zxingcpp.BarcodeFormat.QRCode).to_image(scale=6)), (40, 40 + 900 * i))
    path.parent.mkdir(exist_ok=True); page.save(path); return path


class Server(unittest.TestCase):
    def setUp(self):
        self.home = tempfile.TemporaryDirectory(prefix="pt", dir="/tmp"); self.addCleanup(self.home.cleanup)
        self.env = {**os.environ, "PINGTHROUGH_HOME": self.home.name, "PYTHONUNBUFFERED": "1"}
        if HUB:
            self.env = {k: v for k, v in self.env.items() if not k.startswith("PINGTHROUGH_HUB_")}
            self.env["PINGTHROUGH_HUB_HOME"] = self.home.name
        self.port = 20000 + os.getpid() % 20000; self.address = f"http://127.0.0.1:{self.port}"
        Path(self.home.name, "config.json").write_text(json.dumps({"url": "https://phone.test"}))
        self.log = open(Path(self.home.name, "log"), "w+"); self.addCleanup(self.log.close)
        self.server = subprocess.Popen([*COMMAND, "serve", "--listen", f"127.0.0.1:{self.port}"], env=self.env, stdout=self.log, stderr=self.log)
        self.addCleanup(self.server.wait); self.addCleanup(self.server.kill)
        for _ in range(100):
            if Path(self.home.name, "run/in.sock").exists(): break
            time.sleep(0.05)
        link = self.run_cli("add", "iphone").stdout
        self.token = link.split("/y/")[1].split("/")[0] if HUB else link.split("/setup#")[1].split()[0]

    def run_cli(self, *args, **more): return subprocess.run([*COMMAND, *args], env=self.env, capture_output=True, text=True, timeout=20, **more)

    def http(self, path, body=None):
        data = body if body is None or isinstance(body, bytes) else json.dumps(body).encode()
        try:
            with urllib.request.urlopen(urllib.request.Request(self.address + path, data), timeout=10) as r: return r.status, json.load(r)
        except urllib.error.HTTPError as e: return e.code, json.loads(e.read())

    def phone(self, text, sender="", app="Messages", **more): return self.http(f"/p/{self.token}", {"app": app, "sender": sender, "text": text, **more})[1]["result"]

    def test_a_waiting_agent_gets_the_code_once(self):
        got = {}
        agent = threading.Thread(target=lambda: got.update(out=self.run_cli("code", "github", "10"))); agent.start(); time.sleep(0.5)
        self.assertEqual(self.phone("Your Discord code is 339201"), "kept")            # another site's code must not be handed over
        self.assertEqual(self.phone("771203 is your code", sender="GitHub"), "kept")
        self.assertEqual(self.phone("771203 is your code", sender="GitHub"), "duplicate")
        agent.join()
        self.assertEqual((got["out"].returncode, got["out"].stdout.strip()), (0, "771203"))
        again = self.run_cli("code", "github", "0")
        self.assertEqual((again.returncode, again.stdout), (1, "")); self.assertNotIn("339201", again.stderr)

    def test_phones_can_only_put_messages_in(self):
        self.phone("771203 is your GitHub code")
        for path in ("/code?site=github", "/inbox"): self.assertEqual(self.http(path)[0], 404, path)
        self.assertEqual(self.http("/p/" + "x" * 43, {"text": "1"})[0], 403)
        self.assertEqual(self.http("/p/", {"text": "1"})[0], 403)
        self.assertEqual(oct(Path(self.home.name, "run/read.sock").stat().st_mode & 0o777), "0o600")
        self.assertNotIn(self.token, Path(self.home.name, "config.json").read_text())
        self.run_cli("remove", "iphone")
        self.assertEqual(self.http(f"/p/{self.token}", {"text": "Your GitHub code is 771204"})[0], 403)

    def test_money_and_blocked_words_never_reach_an_agent(self):
        self.run_cli("keep", "all"); self.run_cli("hold", "Dr. Smith")
        for text in PRIVATE + ["Dr Smith: your results are in"]: self.assertEqual(self.phone(text), "held-back", text)
        self.assertEqual(json.loads(self.run_cli("inbox").stdout), [])

    def test_notifications_are_kept_only_when_asked_and_nothing_is_written_down(self):
        self.assertEqual(self.phone("Lunch at one?", sender="Mum", app="WhatsApp"), "no-code")
        self.run_cli("keep", "all")
        self.assertEqual(self.phone("Lunch at two?", sender="Mum", subtitle="Family", app="", app_id="net.whatsapp.WhatsApp"), "kept")
        self.phone("771203 is your GitHub code")
        found = json.loads(self.run_cli("inbox", "whatsapp", "mum").stdout)
        self.assertEqual([(m["app"], m["from"], m["text"]) for m in found], [("net.whatsapp.WhatsApp", "Mum / Family", "Lunch at two?")])
        self.log.flush()
        written = "".join(p.read_text() for p in Path(self.home.name).rglob("*") if p.is_file())
        for secret in ("Lunch", "Mum", "771203", self.token): self.assertNotIn(secret, written)

    def test_odd_requests_do_not_stop_the_server(self):
        self.assertEqual(self.http(f"/p/{self.token}", "Your GitHub code\nis 771205 \u0915".encode())[1]["result"], "kept")   # plain text body
        self.assertEqual(self.http(f"/p/{self.token}", b"")[1]["result"], "empty")
        self.assertEqual(self.http(f"/p/{self.token}", b"x" * 70000)[0], 413)
        self.assertEqual(self.http("/health"), (200, {"ok": True, "app": "pingthrough"}))

    def test_authenticator_accounts_come_in_only_through_an_open_link_and_only_codes_go_out(self):
        self.assertEqual(self.http(f"/a/{self.token}", {"uris": [EXPORT]})[0], 403)                    # a phone link cannot add accounts
        key = self.run_cli("accounts", "add").stdout.split("/accounts#")[1].split()[0]
        uris = [EXPORT, "otpauth://totp/AWS:me@1111?secret=GEZDGNBVGY3TQOJQ&issuer=AWS", "otpauth://totp/AWS:me@2222?secret=MZXW6YTBOI======&issuer=AWS",
                "otpauth://totp/Zerodha:me?secret=MZXW6YTB", "otpauth://hotp/Old:me?secret=MZXW6YTB&counter=1"]
        self.assertEqual(self.http(f"/a/{key}", {"uris": uris})[1]["accounts"], {"Example:alice@google.com": "added", "AWS: me@1111": "added",
                         "AWS: me@2222": "added", "Zerodha: me": "held-back", "Old: me": "not supported"})
        self.assertEqual(self.http(f"/a/{key}", {"uris": ["otpauth://totp/AWS:me@1111?secret=MZXW6YTBMZXW&issuer=AWS"]})[1]["accounts"],
                         {"AWS: me@1111": "another one with this name is here"})
        self.assertEqual(self.http(f"/a/{key}", {"uris": ["https://example.com"]})[0], 400)
        self.assertEqual(oct(Path(self.home.name, "accounts.json").stat().st_mode & 0o777), "0o600")
        self.assertRegex(self.run_cli("auth", "example").stdout, r"^\d{6}\n$")
        two = self.run_cli("auth", "aws"); self.assertEqual((two.returncode, two.stdout), (1, "")); self.assertIn("me@2222", two.stderr)
        self.assertEqual(self.run_cli("auth", "aws", "2222").returncode, 0)
        config = json.loads(Path(self.home.name, "config.json").read_text()); config["adding"]["until"] = time.time() - 1
        Path(self.home.name, "config.json").write_text(json.dumps(config))
        self.assertEqual(self.http(f"/a/{key}", {"uris": [EXPORT]})[0], 403)                           # the link has ended

    def test_a_paired_phone_can_add_accounts_but_never_read_them(self):
        path = f"/p/{self.token}/accounts"
        self.assertEqual(self.http(path, {"uris": [EXPORT]}), (200, {"accounts": {"Example:alice@google.com": "added"}}))
        self.assertEqual(self.http(path)[0], 404)
        for bad in ({"uris": ["https://example.com"]}, {"uris": EXPORT}, {"uris": [EXPORT] * 51}, {}): self.assertEqual(self.http(path, bad)[0], 400)
        self.assertEqual(self.http("/p/not-a-phone/accounts", {"uris": [EXPORT]})[0], 403)
        self.assertRegex(self.run_cli("auth", "alice").stdout, r"^\d{6}\b")

    # ---- authenticator accounts from the terminal

    def in_terminal(self, *args, typed=""):
        """What a person sees who runs this in a terminal and types an answer."""
        ours, theirs = pty.openpty(); env = {k: v for k, v in self.env.items() if k != "COLUMNS"}
        command = subprocess.Popen([sys.executable, SCRIPT, *map(str, args)], env=env, stdin=theirs, stdout=theirs, stderr=theirs); os.close(theirs)
        os.write(ours, typed.encode() + b"\n"); seen = b""
        while True:
            try: more = os.read(ours, 4096)
            except OSError: break                                                                     # the command has ended
            if not more: break
            seen += more
        os.close(ours); command.wait(timeout=20); return seen.decode().replace("\r\n", "\n")

    def names(self): return [a for a in self.run_cli("accounts").stdout.splitlines() if not a.startswith("No accounts")]

    def test_otpauth_text_comes_in_on_stdin_and_never_as_an_argument(self):
        secret = "GEZDGNBVGY3TQOJQ"; uri = f"otpauth://totp/AWS:me?secret={secret}&issuer=AWS"
        refused = self.run_cli("accounts", "add", uri)
        self.assertEqual((refused.returncode, self.names()), (1, [])); self.assertNotIn(secret, refused.stdout + refused.stderr)
        added = self.run_cli("accounts", "add", "-", input=f"{export(2, 3, 'Figma:me', 'Zerodha:me')}\n{uri}\notpauth://totp/Broken:me?secret=1\n")
        self.assertEqual((added.returncode, self.names()), (0, ["AWS: me", "Figma:me"]))
        for said in ("Read 2 of 4 codes. 2 accounts are in.", "money or identity: Zerodha:me", "code 1, code 3"): self.assertIn(said, added.stdout)
        self.assertNotIn(secret, added.stdout + added.stderr)
        self.assertEqual(self.run_cli("accounts", "add", "-", input="https://example.com\n").returncode, 1)

    def test_without_the_picture_reader_nothing_happens_but_help(self):
        Path(self.home.name, "zxingcpp.py").write_text("raise ImportError"); shot = Path(self.home.name, "shot.png"); shot.write_bytes(b"x")
        self.env["PYTHONPATH"] = self.home.name; help = self.run_cli("accounts", "add", str(shot))
        self.assertEqual((help.returncode, help.stdout, shot.exists()), (1, "", True)); self.assertIn("pillow" if sys.prefix != sys.base_prefix else "pingthrough[pictures]", help.stderr)

    @reads_pictures
    def test_dropped_pictures_are_found_however_the_terminal_writes_them(self):
        folder = Path(self.home.name, "my shots"); self.env["HOME"] = self.home.name
        ways = [lambda p: [str(p)], lambda p: [f"'{p}'"], lambda p: [str(p).replace(" ", "\\ ")], lambda p: [f"~/my shots/{p.name}"], lambda p: [str(folder / f"{p.stem[:-1]}*.png")],
                lambda p: [str(p.parent)], lambda p: [p.as_uri()]]
        for i, way in enumerate(ways):
            with self.subTest(i):
                shot = picture(folder.with_name("a folder") / "x.PNG" if i == 5 else folder / f"shot {i}.png", export(1, 1, f"Site{i}:me"))
                self.assertEqual(self.run_cli("accounts", "add", *way(shot)).returncode, 0); self.assertIn(f"Site{i}:me", self.names())
        both = [picture(folder / f"both {i}.png", export(1, 1, f"Drop{i}:me")) for i in (1, 2)]          # dropped on the question, not on the command
        self.in_terminal("accounts", "add", typed=f"'{both[0]}' {str(both[1]).replace(' ', chr(92) + ' ')} \nno")
        self.assertLessEqual({"Drop1:me", "Drop2:me"}, set(self.names()))

    @reads_pictures
    def test_only_pictures_that_were_read_are_deleted_and_only_after_a_typed_yes(self):
        folder = Path(self.home.name, "shots")
        two = picture(folder / "two.png", export(1, 3, "Figma:me", "Zerodha:me"), export(2, 3, "Linear:me")); other = picture(folder / "other.png", "https://example.com")
        held = picture(folder / "held.png", "otpauth://totp/Zerodha:you?secret=MZXW6YTB"); text = folder / "notes.png"; text.write_text("not a picture"); beside = picture(folder / "beside.png", export(3, 3, "Later:me"))
        args = ("accounts", "add", two, other, held, text)
        piped = self.run_cli(*map(str, args), input="yes\n"); self.assertIn("Read 3 of 4 codes. 2 accounts are in.", piped.stdout); self.assertIn("missing: code 3", piped.stdout)
        for no in ("", "y", "no"): self.assertIn("Kept.", self.in_terminal(*args, typed=no))
        self.assertTrue(all(p.exists() for p in (two, other, held, text, beside)))
        self.assertIn("1 picture deleted", self.in_terminal(*args, typed="yes"))
        self.assertEqual([p.exists() for p in (two, other, held, text, beside)], [False, True, True, True, True])      # the held-back key may be nowhere else
        self.assertEqual(self.names(), ["Figma:me", "Linear:me"])

    @reads_pictures
    def test_a_camera_can_read_the_link_from_the_terminal(self):
        seen = self.in_terminal("accounts", "add"); link = re.search(r"https://phone.test/accounts#[\w-]{43}", seen)[0]
        rows = re.findall(r"\x1b\[38;5;16;48;5;231m([ ▄▀█]+)\x1b\[0m", seen); screen = Image.new("L", (len(rows[0]), 2 * len(rows)), 255)
        for y, row in enumerate(rows):
            for x, c in enumerate(row): screen.putpixel((x, 2 * y), 0 if c in "▀█" else 255); screen.putpixel((x, 2 * y + 1), 0 if c in "▄█" else 255)
        self.assertEqual([b.text for b in zxingcpp.read_barcodes(screen.resize((screen.width * 8, screen.height * 8)))], [link])

    def test_pages_get_everything_from_this_server_and_nothing_else_is_served(self):
        def get(path):
            try:
                with urllib.request.urlopen(self.address + path, timeout=10) as r: return r.status, r.headers, r.read()
            except urllib.error.HTTPError as e: return e.code, e.headers, b""
        wanted = {"/jsQR.js", "/y/sw.js", "/look/look.js", "/look/look.css"}
        for page in ("/setup", "/accounts", f"/y/{self.token}/"):
            status, headers, body = get(page); policy = headers["Content-Security-Policy"]; self.assertEqual(status, 200)
            self.assertIn("default-src 'none'", policy); self.assertNotRegex(policy, r"https?:|\*|data:|blob:|unsafe-eval")
            wanted |= set(re.findall(r"""["'`](/(?:look|y)/[\w-]+\.\w+)""", body.decode()))
        for name in re.findall(r"show\(.*?\)|data-pic=\"\w+\"", "".join(get(p)[2].decode() for p in ("/setup", "/accounts", f"/y/{self.token}/"))):
            wanted |= {f"/look/{n}{night}.webp" for n in re.findall(r"\"(\w+)\"", name) if n not in ("ask", "bad") for night in ("", "-night")}
        self.assertGreater(len(wanted), 20)
        for path in wanted: self.assertEqual(get(path)[0], 200, path)
        for path in ("/look/../config.json", "/look/%2e%2e/config.json", "/look/..", "/look/", "/look/../../pingthrough.py"): self.assertEqual(get(path)[0], 404, path)

    def test_an_mcp_client_can_wait_for_a_code(self):
        self.phone("771206 is your GitHub code")
        calls = [{"id": 1, "method": "initialize", "params": {"protocolVersion": "2025-06-18"}}, {"method": "notifications/initialized"},
                 {"id": 2, "method": "tools/list"}, {"id": 3, "method": "tools/call", "params": {"name": "get_code", "arguments": {"site": "github", "wait_seconds": 0}}},
                 {"id": 4, "method": "tools/call", "params": {"name": "get_code", "arguments": {"site": "github", "wait_seconds": 0}}}]
        out = [json.loads(l) for l in self.run_cli("mcp", input="".join(json.dumps({"jsonrpc": "2.0", **c}) + "\n" for c in calls)).stdout.splitlines()]
        self.assertEqual([o["id"] for o in out], [1, 2, 3, 4])
        self.assertEqual(json.loads(out[2]["result"]["content"][0]["text"])["code"], "771206")
        self.assertTrue(out[3]["result"]["isError"])

    # ---- questions for the person

    def tap(self, what="answer", token=None, kind="application/json", site="same-origin", **body):
        request = urllib.request.Request(f"{self.address}/p/{token or self.token}/{what}", json.dumps(body).encode(), {"Content-Type": kind, "Sec-Fetch-Site": site})
        try:
            with urllib.request.urlopen(request, timeout=10) as r: return r.status
        except urllib.error.HTTPError as e: return e.code

    def asking(self, *args):
        """An agent that waits in `pingthrough ask`, and its question as the phone sees it."""
        agent = subprocess.Popen([*COMMAND, "ask", *args], env=self.env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        self.addCleanup(agent.communicate); self.addCleanup(agent.kill)
        for _ in range(100):
            if found := self.http(f"/p/{self.token}/now")[1]["questions"]: return agent, found[0]
            time.sleep(0.05)
        self.fail("the question never came")

    def outcome(self, agent): out = agent.communicate(timeout=10)[0].strip(); return agent.returncode, out

    def test_only_the_first_tap_on_yes_for_this_question_is_a_yes(self):
        agent, q = self.asking("Pay 500 rupees to Airtel?", "--from", "Claude")
        self.assertEqual((q["text"], q["from"]), ("Pay 500 rupees to Airtel?", "Claude"))
        yes = {"id": q["id"], "answer": "yes"}
        self.assertEqual(self.tap(**{**yes, "id": "another"}), 409)
        self.assertEqual(self.tap(token="x" * 43, **yes), 403)
        self.assertEqual(self.tap(site="cross-site", **yes), 403)
        self.assertEqual(self.tap(kind="text/plain", **yes), 403)                                        # what a form on another site can send
        for path in ("/answer", f"/p/{self.token}/answer"):                                             # the agents' own socket cannot answer
            with socket.socket(socket.AF_UNIX) as local:
                local.connect(str(Path(self.home.name, "run/read.sock"))); body = json.dumps(yes)
                local.sendall(f"POST {path} HTTP/1.0\r\nContent-Type: application/json\r\nContent-Length: {len(body)}\r\n\r\n{body}".encode())
                self.assertIn(b" 403 ", local.recv(100))
        self.assertIsNone(agent.poll())
        self.assertEqual(self.tap(**yes), 200); self.assertEqual(self.tap(id=q["id"], answer="no"), 409)
        self.assertEqual(self.outcome(agent), (0, "yes"))
        agent, q = self.asking("Sell 40 shares?"); self.tap(id=q["id"], answer="no"); self.assertEqual(self.outcome(agent), (2, "no"))

    def test_silence_a_restart_or_a_lost_agent_is_never_a_yes(self):
        agent, q = self.asking("Pay now?", "--wait", "1"); self.assertEqual(self.outcome(agent), (3, "no answer")); self.assertEqual(self.tap(id=q["id"], answer="yes"), 409)
        agent, q = self.asking("Pay now?"); agent.kill(); agent.wait()                                   # nobody would get this answer
        self.assertEqual(self.tap(id=q["id"], answer="yes"), 409)
        time.sleep(1.2); self.assertEqual(self.http(f"/p/{self.token}/now")[1]["questions"], [])
        agent, q = self.asking("Pay now?"); self.server.kill(); self.assertEqual(self.outcome(agent), (1, ""))

    def test_a_choice_never_passes_for_a_yes(self):
        agent, q = self.asking("Which flight?", "--choices", "6E 204, 07:10", "AI 540, 09:30")
        for wrong in ({"answer": "yes"}, {"answer": "choice", "choice": "UK 812"}): self.assertEqual(self.tap(id=q["id"], **wrong), 409, wrong)
        self.assertEqual(self.tap(id=q["id"], answer="choice", choice=q["choices"][1]), 200); self.assertEqual(self.outcome(agent), (4, "AI 540, 09:30"))
        agent, q = self.asking("Which flight?", "--choices", "A 1", "B 2"); self.tap(id=q["id"], answer="no"); self.assertEqual(self.outcome(agent), (2, "no"))
        for bad in (["Yes, pay", "Later"], ["Only one"], ["Same", "same"]):
            refused = self.run_cli("ask", "Pay?", "--choices", *bad); self.assertEqual((refused.returncode, refused.stdout), (1, ""), bad)

    def test_the_person_sees_exactly_the_text_and_it_is_not_written_down(self):
        self.assertEqual(self.run_cli("tell", "Filed <b>\u202e005\u202c\u200b\n rupees\u3164", "--from", "Tax\u2066 agent").returncode, 0)
        seen = self.http(f"/p/{self.token}/now")[1]["recent"][0]
        self.assertEqual((seen["text"], seen["from"], seen["answer"]), ("Filed <b>005 rupees", "Tax agent", None))
        for bad in ("x" * 501, "\u200b"): self.assertEqual(self.run_cli("ask", bad, "--wait", "1").returncode, 1)      # too long is refused, not cut
        agent, q = self.asking("Pay the plumber?", "--from", "Claude"); self.tap(id=q["id"], answer="yes"); self.outcome(agent); self.log.flush()
        written = "".join(p.read_text() for p in Path(self.home.name).rglob("*") if p.is_file())
        for secret in ("Filed", "plumber", "Claude", self.token, q["id"]): self.assertNotIn(secret, written)

    def test_a_phone_cannot_make_the_server_call_other_addresses(self):
        for bad in ("http://fcm.googleapis.com/fcm/send/x", "https://127.0.0.1/x", "https://[::1]/x", "https://169.254.169.254/x", "https://100.100.1.1/x", "https://10.0.0.1/x",
                    "https://fcm.googleapis.com:8443/x", "https://fcm.googleapis.com@10.0.0.1/x", "https://fcm.googleapis.com.evil.test/x", "https://evilpush.apple.com.test/x",
                    "https://xfcm.googleapis.com/x", "https://web.push.apple.com/a\r\nHost: b", "https://web.push.apple.com/" + "x" * 2000, None):
            self.assertEqual(self.tap("push", endpoint=bad), 400, bad)
        self.assertEqual(self.tap("push", site="cross-site", endpoint="https://web.push.apple.com/abc"), 403)
        self.http(f"/p/{self.token}/now"); self.assertEqual(self.tap("push", endpoint="https://web.push.apple.com/abc"), 200)
        files = [p for p in Path(self.home.name, "push").iterdir()]
        self.assertEqual([oct(p.stat().st_mode & 0o777) for p in files], ["0o600"] * 2)                  # the server's key and this phone's address
        self.run_cli("remove", "iphone"); self.assertEqual([p.name for p in files if p.exists()], ["key.pem"])

    def test_push_services_can_check_who_sends(self):
        rfc = ("vapid t=eyJ0eXAiOiJKV1QiLCJhbGciOiJFUzI1NiJ9.eyJhdWQiOiJodHRwczovL3B1c2guZXhhbXBsZS5uZXQiLCJleHAiOjE0NTM1MjM3NjgsInN1YiI6Im1haWx0bzpwdXNoQGV4YW1wbGUuY29tIn0."
               "i3CYb7t4xfxCDquptFOepC9GAu_HLGkMlMuCGSK2rpiUfnK9ojFwDXb1JrErtmysazNjjvW2L9OkSSHzvoD1oA, k=BA1Hxzyi1RUM1b5wjxsn7nGxAszw2u61m164i3MrAIxHF6YK5h4SDYic-dRuU_RCPCfA5aq9ojSwk5Y2EmClBPs")
        self.assertTrue(signed(rfc)); self.assertFalse(signed(rfc.replace("i3CY", "i3CZ")))              # RFC 8292, section 2.4: the check itself works
        for slot in range(8):                                                                            # numbers of different lengths
            header = subprocess.run([sys.executable, "-c", f"import pingthrough; print(pingthrough.push_pass('https://web.push.apple.com', {slot}))"], env=self.env, cwd=SCRIPT.parent, capture_output=True, text=True).stdout.strip()
            self.assertTrue(signed(header), header)
        self.assertEqual(header.split("k=")[1], self.http(f"/p/{self.token}/now")[1]["key"])              # the key the phone subscribed with
        claims = json.loads(unb64(header.split(".")[1])); self.assertEqual((claims["aud"], claims["exp"]), ("https://web.push.apple.com", 9 * 21600))


def unb64(text): return base64.urlsafe_b64decode(text + "=" * (-len(text) % 4))


def signed(header):
    """Checks an ES256 signature with plain arithmetic on the curve P-256, so not with the openssl that made it."""
    p, n = 2**256 - 2**224 + 2**192 + 2**96 - 1, 0xffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551
    g = (0x6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296, 0x4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5)
    def add(a, b):
        if not a or not b: return a or b
        if a[0] == b[0] and (a[1] + b[1]) % p == 0: return None
        m = (3 * a[0] ** 2 - 3) * pow(2 * a[1], -1, p) if a == b else (b[1] - a[1]) * pow(b[0] - a[0], -1, p)
        x = (m * m - a[0] - b[0]) % p; return x, (m * (a[0] - x) - a[1]) % p
    def times(k, a):
        out = None
        while k: out = add(out, a) if k & 1 else out; a = add(a, a); k >>= 1
        return out
    token, key = header.removeprefix("vapid t=").split(", k="); text, _, mac = token.rpartition(".")
    mac, key = unb64(mac), unb64(key); number = lambda b: int.from_bytes(b, "big")
    if len(mac) != 64 or len(key) != 65: return False
    r, w = number(mac[:32]), pow(number(mac[32:]), -1, n); z = number(hashlib.sha256(text.encode()).digest())
    at = add(times(z * w % n, g), times(r * w % n, (number(key[1:33]), number(key[33:])))); return at is not None and at[0] % n == r


class Reading(unittest.TestCase):
    def test_codes_are_found_and_private_text_is_recognised(self):
        for text, code in CODES.items():
            with self.subTest(text): self.assertEqual((pt.find_code(text), bool(pt.PRIVATE.search(text))), (code, False))
        for text in PRIVATE:
            with self.subTest(text): self.assertTrue(pt.PRIVATE.search(text))


    def test_authenticator_codes_match_the_standard(self):
        seed = b"1234567890" * 7                                                                       # RFC 6238, appendix B
        for size, algorithm, at, code in ((20, "sha1", 59, "94287082"), (20, "sha1", 20000000000, "65353130"), (32, "sha256", 59, "46119246"), (64, "sha512", 1111111109, "25091201")):
            a = {"secret": pt.base64.b32encode(seed[:size]).decode(), "algorithm": algorithm, "digits": 8, "period": 30}
            self.assertEqual(pt.totp(a, at), code)
        self.assertEqual([a["secret"] for a in pt.read_uri(EXPORT)], ["JBSWY3DPEHPK3PXP"])


if __name__ == "__main__": unittest.main()
