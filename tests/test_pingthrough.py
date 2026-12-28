"""Runs the real server as a separate process and talks to it the way a phone and an agent do.

    python3 tests/test_pingthrough.py
"""
import json, os, subprocess, sys, tempfile, threading, time, unittest, urllib.error, urllib.request
from pathlib import Path

SCRIPT = Path(__file__).resolve().parent.parent / "pingthrough.py"
sys.path.insert(0, str(SCRIPT.parent))
import pingthrough as pt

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


class Server(unittest.TestCase):
    def setUp(self):
        self.home = tempfile.TemporaryDirectory(prefix="pt", dir="/tmp"); self.addCleanup(self.home.cleanup)
        self.env = {**os.environ, "PINGTHROUGH_HOME": self.home.name, "PYTHONUNBUFFERED": "1"}
        self.port = 20000 + os.getpid() % 20000; self.address = f"http://127.0.0.1:{self.port}"
        Path(self.home.name, "config.json").write_text(json.dumps({"url": "https://phone.test"}))
        self.log = open(Path(self.home.name, "log"), "w+"); self.addCleanup(self.log.close)
        self.server = subprocess.Popen([sys.executable, SCRIPT, "serve", "--listen", f"127.0.0.1:{self.port}"], env=self.env, stdout=self.log, stderr=self.log)
        self.addCleanup(self.server.wait); self.addCleanup(self.server.kill)
        for _ in range(100):
            if Path(self.home.name, "run/in.sock").exists(): break
            time.sleep(0.05)
        self.token = self.run_cli("add", "iphone").stdout.split("/setup#")[1].split()[0]

    def run_cli(self, *args, **more): return subprocess.run([sys.executable, SCRIPT, *args], env=self.env, capture_output=True, text=True, timeout=20, **more)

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

    def test_an_mcp_client_can_wait_for_a_code(self):
        self.phone("771206 is your GitHub code")
        calls = [{"id": 1, "method": "initialize", "params": {"protocolVersion": "2025-06-18"}}, {"method": "notifications/initialized"},
                 {"id": 2, "method": "tools/list"}, {"id": 3, "method": "tools/call", "params": {"name": "get_code", "arguments": {"site": "github", "wait_seconds": 0}}},
                 {"id": 4, "method": "tools/call", "params": {"name": "get_code", "arguments": {"site": "github", "wait_seconds": 0}}}]
        out = [json.loads(l) for l in self.run_cli("mcp", input="".join(json.dumps({"jsonrpc": "2.0", **c}) + "\n" for c in calls)).stdout.splitlines()]
        self.assertEqual([o["id"] for o in out], [1, 2, 3, 4])
        self.assertEqual(json.loads(out[2]["result"]["content"][0]["text"])["code"], "771206")
        self.assertTrue(out[3]["result"]["isError"])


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
