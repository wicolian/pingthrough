"""The Python server and the hub as one product: a real server, a real hub, and a phone that only knows the server's address.

    PINGTHROUGH_HUB_BIN=/path/to/hub python3 tests/test_one_command.py
"""
import base64, hashlib, http.client, json, os, shlex, shutil, socket, subprocess, sys, tempfile, time, unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parent.parent / "pingthrough.py"
HUB = os.environ.get("PINGTHROUGH_HUB_BIN")


class OneCommand(unittest.TestCase):
    def setUp(self):
        self.home = tempfile.TemporaryDirectory(prefix="pt", dir="/tmp"); self.addCleanup(self.home.cleanup); self.at = Path(self.home.name)
        # A PATH with no service manager: `hub on` then says what to keep running, and these tests do that.
        tools = self.at / "tools"; tools.mkdir(); (tools / "openssl").symlink_to(shutil.which("openssl"))
        self.env = {**{k: v for k, v in os.environ.items() if not k.startswith("PINGTHROUGH_")}, "PINGTHROUGH_HOME": self.home.name, "PYTHONUNBUFFERED": "1", "PATH": str(tools), "HOME": self.home.name}
        (self.at / "config.json").write_text(json.dumps({"url": "https://Phone.test:443"}))
        with socket.socket() as s: s.bind(("127.0.0.1", 0)); self.port = s.getsockname()[1]
        self.log = open(self.at / "log", "w+"); self.addCleanup(self.log.close)
        self.start([sys.executable, str(SCRIPT), "serve", "--listen", f"127.0.0.1:{self.port}"], self.at / "run/in.sock")
        self.token = self.add("iphone")

    def start(self, command, door):
        p = subprocess.Popen(command, env=self.env, stdout=self.log, stderr=self.log); self.addCleanup(p.wait); self.addCleanup(p.kill)
        self.until(lambda: self.opens(door)); return p

    def opens(self, door):
        with socket.socket(socket.AF_UNIX) as s: return s.connect_ex(str(door)) == 0

    def until(self, true, seconds=10):
        end = time.monotonic() + seconds
        while not true():
            if time.monotonic() > end: self.fail("it never happened")
            time.sleep(0.05)

    def cli(self, *args, code=0, **more):
        r = subprocess.run([sys.executable, SCRIPT, *args], env=self.env, capture_output=True, text=True, timeout=30, **more)
        self.assertEqual(r.returncode, code, r.stdout + r.stderr); return (r.stdout or r.stderr).strip()

    def add(self, name): return self.cli("add", name).split("/setup#")[1].split()[0]

    def with_hub(self):
        self.env["PINGTHROUGH_HUB_BIN"] = HUB; self.hub_command = ["/usr/bin/env", *shlex.split(self.cli("hub", "on", code=1).splitlines()[-1])]
        self.hub = self.start(self.hub_command, self.at / "hub/run/in.sock"); self.cli("hub", "on"); del self.env["PINGTHROUGH_HUB_BIN"]      # nobody has to keep that set

    def open(self, path, body=None, method=None, **headers):
        c = http.client.HTTPConnection("127.0.0.1", self.port, timeout=20); self.addCleanup(c.close)
        if isinstance(body, dict): body = json.dumps(body); headers["Content-Type"] = "application/json"
        c.request(method or ("GET" if body is None else "POST"), path, body, {k.replace("_", "-"): v for k, v in headers.items()}); return c.getresponse()

    def http(self, path, *args, **more):
        r = self.open(path, *args, **more); raw = r.read(); return r.status, json.loads(raw) if raw[:1] in b"{[" and raw[:1] and raw.count(b"\n") < 2 else raw

    def tap(self, what="answer", **body): return self.http(f"/p/{self.token}/{what}", body, Sec_Fetch_Site="same-origin", Origin="https://phone.test")[0]

    def asking(self, *args):
        agent = subprocess.Popen([sys.executable, SCRIPT, "ask", *args], env=self.env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        self.addCleanup(agent.communicate); self.addCleanup(agent.kill)
        self.until(lambda: self.http(f"/p/{self.token}/now")[1]["questions"]); return agent, self.http(f"/p/{self.token}/now")[1]["questions"][0]

    def outcome(self, agent): out = agent.communicate(timeout=20)[0].strip(); return agent.returncode, out

    def writer(self): self.cli("user", "me", "user"); self.cli("access", "me", "build", "rw"); return {"Authorization": "Bearer " + self.cli("token", "me")}

    # ----

    def test_without_the_hub_program_nothing_changes(self):
        self.assertIn("docs/hub.md", self.cli("hub", "on", code=1)); self.cli("publish", "build", "x", code=1)
        for path, body in (("/build/json", None), (f"/p/{self.token}/feed", None), ("/v1/health", None)): self.assertEqual(self.http(path, body)[0], 404, path)
        self.assertEqual(self.http("/build", b"x"), (403, {"error": "unknown device"})); self.assertEqual(self.open("/build", b"x", "PUT").status, 501)
        agent, q = self.asking("Go?"); self.assertEqual(self.tap(id=q["id"], answer="yes"), 200); self.assertEqual(self.outcome(agent), (0, "yes")); self.assertFalse((self.at / "hub").exists())

    def test_a_phone_from_before_keeps_its_link_its_key_and_its_notifications(self):
        key = self.http(f"/p/{self.token}/now")[1]["key"]; self.tap("push", endpoint="https://web.push.apple.com/before")
        file = self.at / "push" / (hashlib.sha256(self.token.encode()).hexdigest() + ".json")
        self.with_hub()
        self.assertEqual(self.http(f"/p/{self.token}/now")[1]["key"], key); self.assertEqual(json.loads((self.at / "hub/push" / file.name).read_text()), "https://web.push.apple.com/before")
        self.assertEqual(self.tap("push", endpoint="https://web.push.apple.com/after"), 200); self.assertEqual(json.loads(file.read_text()), "https://web.push.apple.com/after")
        self.assertEqual(self.http(f"/p/{self.token}/push", {"endpoint": "https://web.push.apple.com/x"}, Origin="https://other.test")[0], 403)      # the hub's own check sees the real headers
        self.cli("remove", "iphone"); self.assertFalse(file.exists())
        self.cli("hub", "off"); self.assertEqual(self.http(f"/p/{self.add('new')}/now")[1]["key"], key)

    def test_questions_live_in_one_place_and_mean_the_same_in_both(self):
        agent, q = self.asking("Before?"); self.env["PINGTHROUGH_HUB_BIN"] = HUB
        self.assertIn("question is open", self.cli("hub", "on", code=1)); self.tap(id=q["id"], answer="no"); self.assertEqual(self.outcome(agent), (2, "no"))
        self.with_hub()
        for answer, more, result in (("yes", {}, (0, "yes")), ("no", {}, (2, "no")), ("choice", {"choice": "B 2"}, (4, "B 2"))):
            with self.subTest(answer):
                agent, q = self.asking("Go?", *(["--choices", "A 1", "B 2"] if more else [])); self.assertEqual(self.tap(id=q["id"], answer=answer, **more), 200); self.assertEqual(self.outcome(agent), result)
        self.assertEqual(self.cli("ask", "Go?", "--wait", "1", code=3), "no answer")
        self.assertIn("1 to 500 characters", self.cli("ask", "x" * 501, code=1)); self.assertIn("cannot start with yes", self.cli("ask", "Go?", "--choices", "Yes, pay", "Later", code=1))
        with socket.socket(socket.AF_UNIX) as s:                                       # a program from before the switch
            s.connect(str(self.at / "run/read.sock")); s.sendall(b"GET /ask?text=Go&wait=5 HTTP/1.0\r\n\r\n"); self.assertIn(b" 503 ", s.recv(100))
        agent, q = self.asking("Go?"); self.hub.kill(); self.hub.wait(); self.assertEqual(self.outcome(agent), (1, ""))
        self.assertIn("nobody was asked", self.cli("ask", "Go?", code=1)); self.cli("hub", "off")
        agent, q = self.asking("After?"); self.assertEqual(self.tap(id=q["id"], answer="yes"), 200); self.assertEqual(self.outcome(agent), (0, "yes"))

    def test_streams_arrive_at_once_and_end_when_the_phone_is_removed(self):
        self.with_hub(); other = self.add("tablet")
        mine, kept = self.open(f"/p/{self.token}/stream"), self.open(f"/p/{other}/stream")
        for r in (mine, kept): self.assertEqual(json.loads(r.readline())["event"], "open")
        self.cli("publish", "build", "done"); began = time.monotonic()
        for r in (mine, kept): self.assertEqual(json.loads(r.readline())["message"], "done")
        self.assertLess(time.monotonic() - began, 2)
        self.cli("remove", "iphone"); began = time.monotonic()
        with self.assertRaises((http.client.IncompleteRead, ConnectionError)): mine.read()
        self.assertLess(time.monotonic() - began, 5)                                    # not at the next message or keepalive
        self.assertEqual(self.http(f"/p/{self.token}/feed"), (403, {"error": "unknown device"}))
        self.cli("publish", "build", "again"); self.assertEqual(json.loads(kept.readline())["message"], "again")

    def test_other_clients_can_use_events_websockets_and_large_files(self):
        self.with_hub(); auth = self.writer(); self.assertEqual(self.http("/build/json?poll=1")[0], 401)
        events = self.open("/build/sse", **auth); self.assertEqual(events.headers["Content-Type"], "text/event-stream"); self.assertIn(b"open", events.readline())
        with socket.create_connection(("127.0.0.1", self.port), 10) as ws:
            key = base64.b64encode(os.urandom(16)).decode()
            ws.sendall(f"GET /build/ws HTTP/1.1\r\nHost: phone.test\r\nConnection: Upgrade\r\nUpgrade: websocket\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: {key}\r\nAuthorization: {auth['Authorization']}\r\n\r\n".encode())
            seen = b""
            while b'"open"' not in seen: seen += ws.recv(4096)
            self.assertIn(b" 101 ", seen); self.assertIn(base64.b64encode(hashlib.sha1(f"{key}258EAFA5-E914-47DA-95CA-C5AB0DC85B11".encode()).digest()), seen)
            body = os.urandom(12 << 20)
            status, sent = self.http("/build", body, "PUT", Filename="a.bin", Title="Ålesund …".encode(), **auth); self.assertEqual((status, sent["title"]), (200, "Ålesund …"))
            while sent["id"].encode() not in seen: seen += ws.recv(4096)
            ws.sendall(b"\x89\x80\0\0\0\0")                                             # a ping. The other direction works too
            while b"\x8a\x00" not in seen: seen += ws.recv(4096)
        while sent["id"].encode() not in (line := events.readline()): self.assertTrue(line)
        self.assertEqual(self.open(f"/p/{self.token}/file/{sent['id']}").read(), body)
        self.assertEqual(self.http("/build", bytes(60 << 20), "PUT", Filename="b.bin", **auth)[0], 413)      # the answer is not lost, though the phone still sends
        self.assertEqual(self.http("/build", iter([b"in ", b"parts"]), "PUT", **auth)[1]["message"], "in parts")
        self.log.flush(); self.assertFalse(any(s in (self.at / "log").read_text() for s in ("a.bin", self.token, auth["Authorization"][7:], "build")))

    def test_only_the_hubs_phone_side_can_be_reached(self):
        self.with_hub(); auth = self.writer()
        for path in ("/ask?text=Go&wait=1", "/tell?text=x", "/subscribe?topic=build&since=all", "/receipt?id=x", "/code?site=github", "/inbox", "/accounts/json", "/no/such/path/here"):
            self.assertIn(self.http(path, **auth)[0], (400, 403, 404), path)
        self.assertNotIn("questions", str(self.http("/ask", {"text": "Go?"}, **auth))); self.assertEqual(self.http(f"/p/{self.token}/now")[1]["recent"], [])
        self.assertEqual(self.http("/unknown"), (404, {"error": "not found"})); self.assertEqual(self.http("/health"), (200, {"ok": True, "app": "pingthrough"}))

    def test_each_request_comes_past_the_door_also_after_one_that_asks_for_an_upgrade(self):
        self.with_hub(); ask = "GET {} HTTP/1.1\r\nHost: phone.test\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n\r\n"
        for path in (f"/p/{self.token}/now", "/v1/health", "/build/ws"):                # the last one is not a whole websocket request, so the hub refuses it
            with self.subTest(path.replace(self.token, "TOKEN")), socket.create_connection(("127.0.0.1", self.port), 5) as s:
                s.sendall((ask.format(path) + ask.format("/v1/health")).encode()); seen = b""
                while more := s.recv(4096): seen += more                                # a connection that stays open ends this test with a timeout
                self.assertEqual(seen.count(b"HTTP/1.1 "), 1)

    def test_a_dead_hub_is_said_and_the_rest_still_works(self):
        self.with_hub(); self.assertIn("Hub: on", self.cli("status")); self.hub.kill(); self.hub.wait()
        status, said = self.http(f"/p/{self.token}/now"); self.assertEqual(status, 503); self.assertIn("hub", said["error"]); self.assertEqual(self.http(f"/p/{'x' * 43}/now")[0], 403)
        self.assertIn("not running", self.cli("status")); self.assertEqual(self.http(f"/p/{self.token}", {"sender": "GitHub", "text": "771203 is your code"})[1], {"result": "kept"})
        self.assertEqual(self.cli("code", "github", "1"), "771203"); self.assertEqual(self.open(f"/y/{self.token}/").status, 200)
        self.cli("accounts", "add", "-", input="otpauth://totp/AWS:me?secret=GEZDGNBVGY3TQOJQ&issuer=AWS\n"); self.assertRegex(self.cli("auth", "aws"), r"^\d{6}$")
        self.start(self.hub_command, self.at / "hub/run/in.sock"); self.assertEqual(self.http(f"/p/{self.token}/now")[0], 200)

    def test_off_and_on_again_loses_nothing_and_agents_learn_one_name(self):
        self.with_hub(); auth = self.writer(); self.cli("publish", "build", "kept")
        calls = [{"id": 1, "method": "tools/list"}, {"id": 2, "method": "tools/call", "params": {"name": "subscribe", "arguments": {"topic": "build", "since": "all", "wait_seconds": 0}}},
                 {"id": 3, "method": "tools/call", "params": {"name": "tell_user", "arguments": {"text": "Filed", "from": "Me"}}}]
        talk = lambda: [json.loads(l)["result"] for l in self.cli("mcp", input="".join(json.dumps(c) + "\n" for c in calls)).splitlines()]
        tools, read, told = talk(); names = [t["name"] for t in tools["tools"]]; self.assertEqual(len(names), len(set(names))); self.assertLessEqual({"get_code", "ask_yes_no", "publish", "receipt"}, set(names))
        self.assertIn("kept", read["content"][0]["text"]); self.assertFalse(told["isError"]); self.assertEqual(self.http(f"/p/{self.token}/now")[1]["recent"][0]["text"], "Filed")
        self.assertIn("still runs", self.cli("hub", "off")); self.assertEqual(self.http("/build/json?poll=1", **auth)[0], 404); self.assertNotIn("publish", str(talk()[0]))
        self.cli("hub", "on"); self.assertEqual(self.http("/build/json?poll=1", **auth)[1]["message"], "kept")


if __name__ == "__main__":
    if not HUB: raise SystemExit("Set PINGTHROUGH_HUB_BIN to the hub program")
    unittest.main()
