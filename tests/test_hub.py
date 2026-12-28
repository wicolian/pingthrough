"""Use a separate temporary home for every hub. Run with PINGTHROUGH_HUB_BIN set."""
import hashlib
import json
import os
import unittest
import urllib.error
import urllib.request
from pathlib import Path

import test_pingthrough as baseline


class Hub(unittest.TestCase):
    setUp = baseline.Server.setUp
    run_cli = baseline.Server.run_cli
    tap = baseline.Server.tap
    asking = baseline.Server.asking
    outcome = baseline.Server.outcome
    http = baseline.Server.http

    def cli(self, *args):
        r = self.run_cli(*args)
        self.assertEqual(r.returncode, 0, r.stderr)
        return r.stdout.strip()

    def request(self, path, data=None, token=None, status=200, method=None, **headers):
        if token:
            headers["Authorization"] = "Bearer " + token
        if data is not None and not isinstance(data, bytes):
            headers["Content-Type"] = "application/json"
            data = json.dumps(data).encode()
        req = urllib.request.Request(self.address + path, data, headers, method=method)
        try:
            r = urllib.request.urlopen(req, timeout=5)
        except urllib.error.HTTPError as e:
            r = e
        with r:
            body = r.read()
            self.assertEqual(r.status, status, path.partition("?")[0])
            return body

    def writer(self):
        self.cli("user", "publisher", "user")
        self.cli("access", "publisher", "build", "rw")
        return self.cli("token", "publisher")

    def test_large_pushover_request_requires_token_in_metadata(self):
        import base64
        app = self.cli("app")
        user = self.cli("recipient", "iphone")
        data = {"user": user, "message": "forecast"}
        attachment = base64.b64encode(b"abc" * 18000).decode()
        # Token placement is flexible for ordinary messages, including small files.
        self.request("/1/messages.json", {**data, "attachment_base64": "YWJj", "token": app})
        with self.subTest("missing credentials"):
            self.request("/1/messages.json", {**data, "attachment_base64": attachment}, status=413)
        with self.subTest("late credentials"):
            self.request("/1/messages.json", {**data, "attachment_base64": attachment, "token": app}, status=413)
        self.request("/1/messages.json", {"token": app, **data, "attachment_base64": attachment})
        self.assertEqual(len(self.http(f"/p/{self.token}/feed")[1]["messages"]), 2)

    def test_template_body_is_metadata_even_on_a_file_capable_route(self):
        token = self.writer()
        body = {"name": "forecast", "notes": "a" * 65536}
        self.request("/build", body, token, 413, Template="yes", Message="{{.name}}")
        self.request("/build", b"b" * 65537, token, Filename="forecast.csv")

    def test_concurrent_small_valid_posts_do_not_compete_for_upload_slots(self):
        import http.client
        import threading
        from concurrent.futures import ThreadPoolExecutor

        app = self.cli("app")
        user = self.cli("recipient", "iphone")
        together = threading.Barrier(10, timeout=5)

        def send(index):
            data = json.dumps(dict(token=app, user=user, message=f"build {index}")).encode()
            client = http.client.HTTPConnection("127.0.0.1", self.port, timeout=8)
            try:
                client.request("POST", "/1/messages.json", headers={
                    "Content-Type": "application/json", "Content-Length": str(len(data))})
                together.wait()
                client.send(data)
                return client.getresponse().status
            finally:
                client.close()

        with ThreadPoolExecutor(max_workers=10) as pool:
            self.assertEqual(list(pool.map(send, range(10))), [200] * 10)

    def test_delayed_upload_quota_is_per_publisher_and_released_on_cancel(self):
        first = self.writer()
        second = self.cli("token", "publisher")
        options = {"Delay": "1h", "Filename": "report.csv"}
        file = b"a" * 5_100_000
        self.request("/build/report1", file, first, **options)
        self.request("/build/report2", file, first, 429, **options)
        self.request("/build/report2", file, second, **options)
        self.request("/build/report1", token=first, method="DELETE")
        self.request("/build/report3", file, first, **options)

    def test_escaped_base64_is_charged_as_attachment_and_tags_are_bounded(self):
        import base64
        data = dict(token=self.cli("app"), user=self.cli("recipient", "iphone"), message="picture")
        raw = bytes([255]) * 60000
        encoded = json.dumps(dict(data, attachment_base64=base64.b64encode(raw).decode()))
        self.request("/1/messages.json", encoded.replace("/", "\\/").encode(), **{"Content-Type": "application/json"})
        item = self.http(f"/p/{self.token}/feed")[1]["messages"][0]
        self.assertEqual(self.request(f"/p/{self.token}/file/" + item["id"]), raw)
        self.request("/1/messages.json", dict(data, priority=2, retry=30, expire=300, tags="é" * 257), status=400)

    def test_mcp_null_fields_are_not_display_text(self):
        calls = [("tell_user", {"text": None}), ("publish", {"topic": "build", "message": None}),
                 ("tell_user", {"text": "Done", "from": None})]
        raw = "".join(json.dumps({"id": i, "method": "tools/call", "params": {"name": name, "arguments": args}}) + "\n"
                      for i, (name, args) in enumerate(calls))
        results = self.run_cli("mcp", input=raw).stdout.splitlines()
        self.assertEqual([json.loads(line)["result"]["isError"] for line in results], [True, True, False])
        recent = self.http(f"/p/{self.token}/now")[1]["recent"]
        self.assertEqual([(item["text"], item["from"]) for item in recent], [("Done", "An agent")])
        self.assertEqual(self.http(f"/p/{self.token}/feed")[1]["messages"], [])

    def test_template_bounds_apply_before_and_during_rendering(self):
        token = self.writer()
        for pattern, text in (("{{.job|trim}}", " " * 4096 + "x"),
                              ("{{.job}}" + "a" * 4096, "x"),
                              ("{{.job" + "|trim" * 40 + "}}", "ready"),
                              ("{{.job|upper|trim}}", " " * 4094 + "ŉ")):
            with self.subTest(size=len(pattern), text_length=len(text)):
                self.request("/build", {"job": text}, token, 400, Template="yes", Message=pattern)

    def test_published_actions_only_keep_protocol_fields(self):
        token = self.writer()
        action = {"action": "http", "label": "View", "url": "https://example.org",
                  "headers": {"Accept": "text/plain"}, "extra": {"nested": ["ignored"]}}
        m = json.loads(self.request("/build", b"go", token, Actions=json.dumps([action])))
        self.assertEqual(set(m["actions"][0]), {"id", "action", "label", "url", "headers"})
        action["headers"] = {"Accept": ["text/plain"]}
        self.request("/build", b"go", token, 400, Actions=json.dumps([action]))

    def test_damaged_cache_rows_do_not_hide_other_topics_or_stop_delivery(self):
        import sqlite3
        import time
        from contextlib import closing

        self.cli("publish", "other", "available")
        with closing(sqlite3.connect(Path(self.home.name, "messages.sqlite"))) as db:
            for sent in (0, 1):
                db.execute("INSERT INTO messages(id,topic,due,expires,sent,body) VALUES(?,?,?,?,?,?)",
                           (f"damaged{sent}", "build", 1, int(time.time()) + 60, sent, "{"))
            db.commit()
            self.request("/build", b"scheduled", self.writer(), Delay="1s")
            with self.subTest("history"):
                self.assertEqual(self.http(f"/p/{self.token}/feed")[1]["messages"][0]["message"], "available")
            end = time.monotonic() + 5
            while db.execute("SELECT count(*) FROM messages WHERE sent=0").fetchone()[0] and time.monotonic() < end:
                time.sleep(.05)
            self.assertEqual(db.execute("SELECT count(*) FROM messages WHERE sent=0 OR id LIKE 'damaged%'").fetchone()[0], 0)
            self.assertEqual(self.http(f"/p/{self.token}/feed")[1]["messages"][-1]["message"], "scheduled")

    def test_navigation_and_assets_accept_links_but_paired_api_stays_same_origin(self):
        for site in ("none", "cross-site"):
            headers = {"Sec-Fetch-Site": site}
            self.request(f"/y/{self.token}/", **headers)
            self.request("/y/sw.js", **headers)
            self.request(f"/p/{self.token}/now", status=403, **headers)
            self.request(f"/p/{self.token}/answer", {}, status=403, **headers)
            self.request(f"/y/{self.token}/", {}, status=403, **headers)

    def test_concurrent_admin_changes_keep_new_tokens_and_revocations(self):
        from concurrent.futures import ThreadPoolExecutor

        old = self.writer()
        with ThreadPoolExecutor(max_workers=4) as pool:
            for _ in range(15):
                revoke = pool.submit(self.cli, "revoke", hashlib.sha256(old.encode()).hexdigest())
                additions = [pool.submit(self.cli, "token", "publisher") for _ in range(3)]
                revoke.result()
                self.request("/build/json?poll=1", token=old, status=401)
                for future in additions:
                    old = future.result()
                    self.request("/build/json?poll=1", token=old)

    def test_topic_access_replay_filters_and_revocation(self):
        token = self.writer()
        self.request("/build", b"unpaired", status=401)
        self.request("/other", b"wrong topic", token, 403)
        self.request("/build,other/json?poll=1", token=token, status=403)
        first = json.loads(self.request("/build", b"one", token, method="PUT"))
        self.request("/build/send?message=two&priority=high&tags=ok,wave", token=token)
        self.request("/", {"topic": "build", "message": "three", "tags": ["wave"]}, token)
        url = "/build/json?poll=1&tags=wave&priority=4&since=" + first["id"]
        self.assertEqual(json.loads(self.request(url, token=token))["message"], "two")
        self.assertEqual(self.request("/build/raw?poll=1&since=latest", token=token), b"three\n")
        self.cli("revoke", hashlib.sha256(token.encode()).hexdigest())
        self.request("/build/json?poll=1", token=token, status=401)

    def test_question_changes_reach_only_the_phone_stream_within_one_second(self):
        import time

        topic = urllib.request.Request(self.address + "/build/json",
                                       headers={"Authorization": "Bearer " + self.writer()})
        with urllib.request.urlopen(topic, timeout=2) as subscriber, \
             urllib.request.urlopen(f"{self.address}/p/{self.token}/stream", timeout=1) as phone:
            for stream in (subscriber, phone):
                self.assertEqual(json.loads(stream.readline())["event"], "open")
            started = time.monotonic()
            agent, question = self.asking("Ship the build?")
            self.assertEqual(json.loads(phone.readline()), {"event": "questions"})
            self.assertLess(time.monotonic() - started, 1)
            self.assertEqual(self.tap(id=question["id"], answer="no"), 200)
            self.assertEqual(json.loads(phone.readline()), {"event": "questions"})
            self.assertEqual(self.outcome(agent), (2, "no"))

            # A real publication must be the next event on both streams.
            marker = json.loads(self.cli("publish", "build", "Finished"))
            for stream in (subscriber, phone):
                self.assertEqual(json.loads(stream.readline())["id"], marker["id"])

    def test_published_action_never_becomes_an_approval(self):
        agent, q = self.asking("Ship now?", "--json")
        m = json.loads(self.cli("publish", json.dumps({
            "topic": "build", "message": "yes", "id": q["id"], "event": "ask",
            "actions": [{"action": "copy", "label": "Yes", "value": "yes"}]})))
        self.assertNotEqual(q["id"], m["id"])
        self.assertEqual(self.tap("act", id=m["id"], action=m["actions"][0]["id"]), 200)
        self.assertEqual(json.loads(self.cli("wait", m["id"], "--wait", "0"))["device"], "iphone")
        self.assertEqual(self.tap(id=m["id"], answer="yes"), 409)
        self.assertEqual(self.tap("read", id=m["id"]), 200)
        self.assertTrue(self.http(f"/p/{self.token}/feed")[1]["messages"][0]["read"])
        self.assertEqual(self.tap(id=q["id"], answer="no"), 200)
        rc, answer = self.outcome(agent)
        self.assertEqual((rc, json.loads(answer)), (2, {"answer": "no"}))

    def test_scheduled_replacement_and_cancellation(self):
        token = self.writer()
        for text in (b"first", b"changed"):
            self.request("/build/job", text, token, Delay="2h")
        self.assertEqual(self.request("/build/json?poll=1", token=token), b"")
        url = "/build/json?poll=1&scheduled=1"
        self.assertEqual(json.loads(self.request(url, token=token))["message"], "changed")
        self.request("/build/job", token=token, method="DELETE")
        self.assertEqual(json.loads(self.request(url, token=token))["event"], "message_delete")

    def test_untrusted_urls_and_download(self):
        token = self.writer()
        for headers in [{"Icon":"http://localhost/x"}, {"Click":"javascript:alert(1)"},
                        {"Actions":"http,run,https://127.0.0.1/x"}, {"Filename":"../a"}]:
            self.request("/build", b"x", token, 400, **headers)
        m = json.loads(self.request("/build", b"<script>", token, Filename="a.html"))
        path = "/file/" + m["id"]
        self.request(path, status=401)
        with urllib.request.urlopen(self.address + "/p/" + self.token + path) as r:
            self.assertEqual(r.headers.get_content_type(), "application/octet-stream")
            self.assertEqual(r.headers["Content-Disposition"], "attachment")
            self.assertEqual(r.read(), b"<script>")

    def test_targeted_emergency_ack_and_quiet_preferences(self):
        other = self.cli("add", "other").split("/y/")[1].split("/")[0]
        app, user = self.cli("app"), self.cli("recipient", "iphone")
        data = dict(token=app, user=user, message="job stopped", priority=2, retry=30, expire=300)
        self.request("/1/messages.json", {**data,"retry":1}, status=400)
        receipt = json.loads(self.request("/1/messages.json", data))["receipt"]
        self.assertEqual(self.http(f"/p/{other}/feed")[1]["messages"], [])
        m = self.http(f"/p/{self.token}/feed")[1]["messages"][0]
        self.assertNotIn("_devices", m)
        path = f"/1/receipts/{receipt}.json?token={app}"
        result = self.request(path, **{"Content-Type": "application/json"})
        self.assertEqual(json.loads(result)["acknowledged"], 0)
        self.assertEqual(self.tap("ack", token=other, id=m["id"]), 400)
        self.assertEqual(self.tap("ack", id=m["id"]), 200)
        self.assertEqual(self.tap("ack", id=m["id"]), 409)
        self.assertEqual(json.loads(self.cli("receipt", receipt))["acknowledged_by_device"], "iphone")
        self.assertEqual(self.tap("topics", topic="pushover", mute=False, quiet=["22:00","07:00"]), 200)
        self.assertEqual(self.http(f"/p/{self.token}/topics")[1]["topics"][0]["quiet"], ["22:00","07:00"])

    def test_cancel_by_id_or_tag_preserves_acknowledged_receipts(self):
        app, user = self.cli("app"), self.cli("recipient", "iphone")
        data = dict(token=app, user=user, message="Alarm", priority=2, retry=30, expire=300)
        for mode in ("id", "tag"):
            with self.subTest(mode=mode):
                alarm = {**data, "tags": mode}
                receipt = json.loads(self.request("/1/messages.json", alarm))["receipt"]
                item = self.http(f"/p/{self.token}/feed?since=latest")[1]["messages"][0]
                self.assertEqual(self.tap("ack", id=item["id"]), 200)
                before = json.loads(self.cli("receipt", receipt))
                self.assertEqual((before["acknowledged"], before["expired"]), (1, 0))
                if mode == "tag":
                    pending = json.loads(self.request("/1/messages.json", alarm))["receipt"]
                    route = "cancel_by_tag/tag"
                else:
                    route = f"{receipt}/cancel"
                self.request(f"/1/receipts/{route}.json", {"token": app})
                if mode == "tag":
                    self.assertEqual(json.loads(self.cli("receipt", pending))["expired"], 1)
                self.assertEqual(json.loads(self.cli("receipt", receipt)), before)

    def test_ack_refreshes_only_the_target_phones_stream_and_timestamp_feed(self):
        second = self.cli("add", "tablet").split("/y/")[1].split("/")[0]
        third = self.cli("add", "other").split("/y/")[1].split("/")[0]
        app = self.cli("app")
        user = self.cli("recipient", "iphone", "tablet")

        def stream(token):
            response = urllib.request.urlopen(self.address + f"/p/{token}/stream", timeout=5)
            self.addCleanup(response.close)
            self.assertEqual(json.loads(response.readline())["event"], "open")
            return response

        tablet, other = stream(second), stream(third)
        data = dict(token=app, user=user, message="Job stopped", priority=2, retry=30, expire=300)
        receipt = json.loads(self.request("/1/messages.json", data))["receipt"]
        alarm = json.loads(tablet.readline())
        self.assertEqual(self.tap("ack", id=alarm["id"]), 200)

        # An event sent to all phones establishes the end of the observation window.
        marker = json.loads(self.cli("publish", "build", "Window closed"))
        changed = json.loads(tablet.readline())
        self.assertEqual(changed["id"], alarm["id"])
        self.assertEqual(alarm["receipt"], dict(id=receipt, acknowledged=False, expired=False, by=""))
        closed = dict(id=receipt, acknowledged=True, expired=False, by="iphone")
        self.assertEqual(changed, {**alarm, "receipt": closed})
        self.assertEqual(json.loads(other.readline())["id"], marker["id"])

        since = alarm["time"]
        for token in (self.token, second):
            messages = self.http(f"/p/{token}/feed?since={since}")[1]["messages"]
            self.assertEqual([m["receipt"] for m in messages if m["id"] == alarm["id"]], [closed])
        others = self.http(f"/p/{third}/feed?since={since}")[1]["messages"]
        self.assertEqual([m["id"] for m in others], [marker["id"]])

    def test_shared_pairing_is_read_only_and_revocable(self):
        path = Path(self.home.name, "config.json")
        shared = path.with_name("pairing.json")
        digest = hashlib.sha256(b"example").hexdigest()
        before = json.dumps({"devices": {"phone": digest}})
        shared.write_text(before)
        path.write_text(json.dumps({"devices_file": str(shared)}))
        self.assertEqual(self.http("/p/example/now")[1]["device"], "phone")
        self.assertEqual(self.run_cli("remove", "phone").returncode, 1)
        self.assertEqual(shared.read_text(), before)
        shared.write_text("{}")
        self.assertEqual(self.http("/p/example/feed")[0], 403)

    def test_template_unifiedpush_matrix_and_client_actions(self):
        token = self.writer()
        data = self.request("/build", {"job": "completed"}, token,
                            Template="yes", Message="{{ .job | upper }}")
        self.assertEqual(json.loads(data)["message"], "COMPLETED")
        binary = self.request("/build?up=1", bytes([255, 0]), token)
        self.assertEqual(json.loads(binary)["encoding"], "base64")
        good, foreign = "https://phone.test/build?up=1", "https://other.test/build"
        payload = {"notification": {"devices": [{"pushkey": good}, {"pushkey": foreign}]}}
        result = self.request("/_matrix/push/v1/notify", payload, token)
        self.assertEqual(json.loads(result)["rejected"], [foreign])
        last = self.request("/build/json?poll=1&since=latest", token=token)
        self.assertNotIn(foreign, json.loads(last)["message"])
        result = self.request("/build", b"go", token,
                              Actions="view, View, https://example.org; broadcast, Share; http, Check, https://example.org/check")
        self.assertEqual([a["action"] for a in json.loads(result)["actions"]], ["view", "broadcast", "http"])

    def test_local_sockets_assets_and_explicit_phone_allowlist(self):
        root = Path(self.home.name)
        self.assertEqual((root / "run").stat().st_mode & 0o777, 0o700)
        for name in ("read.sock", "in.sock"):
            self.assertEqual((root / "run" / name).stat().st_mode & 0o777, 0o600)
        for suffix in ("", "app.webmanifest"):
            self.assertTrue(self.request(f"/y/{self.token}/" + suffix))
        self.assertTrue(self.request("/y/sw.js"))
        self.assertTrue(self.request("/y/icon-180.png").startswith(b"\x89PNG"))
        self.assertEqual(json.loads(self.cli("status"))["version"], self.cli("--version"))
        self.assertEqual(self.cli("devices"), "iphone")
        self.assertEqual(self.cli("version"), self.cli("--version"))
        for route in ("/ask", "/tell", "/answer"):
            self.request(route, status=404)
        config = root / "config.json"
        raw = config.read_text()
        self.assertNotIn(self.token, raw)
        data = json.loads(raw)
        data["phone_topics"] = {hashlib.sha256(self.token.encode()).hexdigest(): ["allowed"]}
        config.write_text(json.dumps(data))
        self.cli("publish", "allowed", "one")
        self.cli("publish", "private", "two")
        messages = self.http(f"/p/{self.token}/feed")[1]["messages"]
        self.assertEqual([m["message"] for m in messages], ["one"])
        self.cli("remove", "iphone")
        self.assertEqual(self.http(f"/p/{self.token}/now")[0], 403)

    def test_public_approval_assets_are_cacheable_but_phone_data_is_private(self):
        with urllib.request.urlopen(f"{self.address}/y/{self.token}/") as page:
            policy = page.headers["Content-Security-Policy"]
            for kind in ("style", "font", "img"):
                self.assertIn(kind + "-src 'self'", policy)
            self.assertEqual(page.headers["Cache-Control"], "no-store")
        for asset, expected in (("look.css", "text/css"), ("look.js", "text/javascript"),
                                ("onest.woff2", "font/woff2"), ("gate-night.webp", "image/webp"),
                                ("github.png", "image/png")):
            with urllib.request.urlopen(self.address + "/look/" + asset) as r:
                self.assertEqual(r.headers.get_content_type(), expected)
                self.assertEqual(r.headers["Cache-Control"], "public, max-age=3600")
                self.assertTrue(r.read())
        for name in ("", "..", "../config.json", "%2e%2e/config.json", "look.css.bak", "missing.png"):
            self.request("/look/" + name, status=404)

    def test_mcp_roundtrip(self):
        calls = [("publish", {"topic": "build", "message": "done"}),
                 ("subscribe", {"topic": "build", "since": "all", "wait_seconds": 0})]
        raw = "".join(json.dumps({"id": i, "method": "tools/call", "params": {"name": name, "arguments": args}}) + "\n"
                      for i, (name, args) in enumerate(calls))
        out = self.run_cli("mcp", input=raw)
        self.assertEqual(out.returncode, 0)
        result = json.loads(out.stdout.splitlines()[1])["result"]
        self.assertEqual(json.loads(result["content"][0]["text"])[0]["message"], "done")


if __name__ == "__main__":
    if not os.environ.get("PINGTHROUGH_HUB_BIN"):
        raise SystemExit("Set PINGTHROUGH_HUB_BIN to the hub binary")
    unittest.main()
