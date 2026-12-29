"""控制台仅操作临时数据库，网络与上游使用本机模拟。"""
import hashlib
import secrets
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from fastapi.testclient import TestClient
from ledger import connection, create_app, issue_invite

BASE = "http://127.0.0.1:18660"


class MonitorTest(unittest.TestCase):
    def setUp(self):
        from panel import Monitor
        self.clock = self.enterContext(patch("panel.time"))
        self.clock.monotonic.return_value = 0
        self.monitor = Monitor(Path(__file__))

    def read_at(self, now):
        self.clock.monotonic.return_value = now
        self.clock.time.return_value = 1_700_000_000 + now
        return self.monitor.read()

    def test_timeline_uses_rolling_right_closed_buckets_and_nearest_rank(self):
        record = self.monitor.record
        record(500, 999, at=200.25)  # 恰好过期
        record(400, 12, at=200.26)
        record(499, 31, at=210.25)
        record(500, 0, at=210.26)
        record(599, 85, at=490.25)
        for ms in range(1, 21):
            record(200, ms, at=500.25)
        result = self.read_at(500.25)
        self.assertIn("apiTimeline", result)
        timeline = result["apiTimeline"]
        self.assertEqual([b["ts"] for b in timeline], list(range(1_700_000_210, 1_700_000_501, 10)))
        self.assertTrue(all(type(b["ts"]) is int for b in timeline))
        self.assertEqual(timeline[0], dict(ts=1_700_000_210, requests=2, clientErrors=2, serverErrors=0, p95Ms=31))
        self.assertEqual(timeline[1], dict(ts=1_700_000_220, requests=1, clientErrors=0, serverErrors=1, p95Ms=0))
        self.assertEqual(timeline[-2], dict(ts=1_700_000_490, requests=1, clientErrors=0, serverErrors=1, p95Ms=85))
        self.assertEqual(timeline[-1], dict(ts=1_700_000_500, requests=20, clientErrors=0, serverErrors=0, p95Ms=19))
        self.assertEqual(result["api"], dict(requests=24, clientErrors=2, serverErrors=2, p95Ms=31))
        for key in ("requests", "clientErrors", "serverErrors"):
            self.assertEqual(sum(b[key] for b in timeline), result["api"][key])

    def test_snapshot_excludes_future_requests_without_discarding_them(self):
        self.monitor.record(503, 800, at=501)
        empty = dict(requests=0, clientErrors=0, serverErrors=0, p95Ms=None)
        self.assertEqual(self.monitor.api_stats(now=500), empty)
        result = self.read_at(500)
        self.assertEqual(result["api"], empty)
        self.assertEqual(result["apiTimeline"],
                         [dict(ts=ts, **empty) for ts in range(1_700_000_210, 1_700_000_501, 10)])
        self.assertEqual(self.read_at(501)["apiTimeline"][-1]["serverErrors"], 1)
        self.assertEqual(self.read_at(801)["api"], empty)

    def test_request_during_host_metrics_read_waits_for_next_snapshot(self):
        from shutil import disk_usage

        def record_during_read(path):
            self.clock.monotonic.return_value = 501
            self.monitor.record(503, 42)
            return disk_usage(path)

        self.monitor.record(200, 10, at=201)
        with patch("panel.shutil.disk_usage", side_effect=record_during_read):
            result = self.read_at(500)
        self.assertEqual(result["api"], dict(requests=1, clientErrors=0, serverErrors=0, p95Ms=10))
        self.assertEqual(result["apiTimeline"][0]["requests"], 1)
        self.assertEqual(result["apiTimeline"][-1]["requests"], 0)
        self.assertEqual(self.read_at(501)["apiTimeline"][-1]["serverErrors"], 1)

    def test_truncation_requires_an_evicted_request_still_in_the_window(self):
        self.monitor.record(500, 700, at=400)
        for _ in range(1023):
            self.monitor.record(200, 8, at=500)
        self.assertIs(self.read_at(500).get("apiTruncated"), False)
        self.monitor.record(404, 25, at=501)
        result = self.read_at(501)
        self.assertIs(result["apiTruncated"], True)
        self.assertEqual(result["api"], dict(requests=1024, clientErrors=1, serverErrors=0, p95Ms=8))
        self.assertEqual(result["apiTimeline"][-1], dict(ts=1_700_000_501, **result["api"]))
        self.assertIs(self.read_at(700)["apiTruncated"], False)


class PanelTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = Path(tmp.name) / "panel.db"
        self.app = create_app(self.path)
        self.client = TestClient(self.app, base_url=BASE)
        self.addCleanup(self.client.close)

    def pair(self):
        from panel import issue_ticket
        code = issue_ticket(self.path)
        result = self.client.post("/panel/login", json={"ticket": code})
        self.assertEqual(result.status_code, 200)
        self.assertEqual(self.client.post("/panel/login", json={"ticket": code}).status_code, 401)
        return {"Authorization": "Bearer " + result.json()["token"]}

    def user(self):
        self.password = secrets.token_urlsafe(24)
        result = self.client.post("/v1/register", json={"username": "alice", "password": self.password,
            "device": "Android", "invite": issue_invite(self.path, 120)})
        return {"Authorization": "Bearer " + result.json()["token"]}

    def test_no_implicit_operator_or_public_host(self):
        self.assertEqual(self.client.get("/panel/state").status_code, 401)
        self.assertEqual(self.client.get("/panel/state", headers=self.user()).status_code, 401)
        self.assertEqual(self.client.get("/panel/state", headers={"Host": "public.example.org"}).status_code, 404)
        self.assertEqual(self.client.post("/panel/login", json={"ticket": "x"*43},
                         headers={"Origin": "https://other.invalid"}).status_code, 403)

    def public_app(self):
        with patch.dict("os.environ", TL_WEB_HOST="ledger.example.org"):
            client = TestClient(create_app(self.path), base_url="https://ledger.example.org",
                                headers={"X-Forwarded-Proto": "https", "Origin": "https://ledger.example.org"})
        self.addCleanup(client.close)
        return client

    def test_password_requires_ticket_bootstrap_and_revokes_sessions(self):
        import secrets
        from panel import issue_ticket
        client = self.public_app()
        def post(body, token=None):
            return client.post("/panel/login", json=body,
                               headers={"Authorization":"Bearer "+token} if token else {})
        password = secrets.token_urlsafe(24)
        change = {"new_password":password}
        self.assertEqual(post(change).status_code, 401)
        ticket = issue_ticket(self.path, public=True)
        token = post({"ticket":ticket}).json()["token"]
        self.assertEqual(post(change, token).status_code, 204)
        self.assertEqual(post(change, token).status_code, 401)
        creds = {"username":"admin", "password":password}
        self.assertEqual(post(dict(creds, username="other")).status_code, 401)
        short = post(creds).json()["token"]
        reply = post(dict(creds, remember=True))
        self.assertIn("HttpOnly", reply.headers["set-cookie"])
        self.assertIn("Max-Age=604800", reply.headers["set-cookie"])
        self.assertIn("Secure", reply.headers["set-cookie"])
        auth = {"Authorization":"Bearer remembered"}
        self.assertEqual(client.get("/panel/state", headers=auth).status_code, 200)
        self.assertEqual(client.get("/panel/state").status_code, 401)
        change = {"new_password":secrets.token_urlsafe(24)}
        self.assertEqual(post(change, short).status_code, 403)
        self.assertEqual(post(dict(change,current=password), short).status_code, 204)
        self.assertEqual(client.get("/panel/state", headers=auth).status_code, 401)
        self.assertEqual(post(creds).status_code, 401)
        reply = post(dict(creds,password=change["new_password"],remember=True))
        self.assertEqual(reply.status_code, 200)
        self.assertEqual(client.post("/panel/logout", headers=auth).status_code, 204)
        self.assertEqual(client.get("/panel/state", headers=auth).status_code, 401)

    def test_domain_requires_tls_and_exact_origin(self):
        client = self.public_app()
        self.assertEqual(client.get("/panel/state").status_code, 401)
        for headers in ({"Origin":"https://elsewhere.example.org"}, {"Origin":"null"},
                        {"X-Forwarded-Proto":"http"}, {"Sec-Fetch-Site":"cross-site"}):
            self.assertEqual(client.get("/panel/state", headers=headers).status_code, 403)
        self.assertEqual(client.get("/panel/state", headers={"Host":"unknown.example.org"}).status_code, 404)
        self.assertEqual(client.post("/panel/login", headers={"Origin":""},
                                     json={"ticket":"z"*43}).status_code, 403)

    def test_public_and_loopback_tickets_are_not_interchangeable(self):
        from panel import issue_ticket
        client = self.public_app()
        local = issue_ticket(self.path)
        self.assertEqual(client.post("/panel/login", json={"ticket":local}).status_code, 401)
        local_token = self.client.post("/panel/login", json={"ticket":local}).json()["token"]
        self.assertEqual(client.get("/panel/state", headers={"Authorization":"Bearer "+local_token}).status_code, 401)
        ticket = issue_ticket(self.path, public=True)
        self.assertEqual(self.client.post("/panel/login", json={"ticket":ticket}).status_code, 401)
        reply = client.post("/panel/login", json={"ticket":ticket})
        self.assertEqual(reply.status_code, 200)
        self.assertEqual(client.post("/panel/login", json={"ticket":ticket}).status_code, 401)
        headers = {"Authorization":"Bearer "+reply.json()["token"]}
        self.assertEqual(self.client.get("/panel/state",headers=headers).status_code, 401)
        self.assertEqual(client.get("/panel/state",headers=headers).status_code, 200)
        self.assertEqual(client.get("/v1/backups",headers=headers).status_code, 401)
        self.assertEqual(client.get("/panel/state",headers=self.user()).status_code, 401)
        self.assertEqual(client.post("/panel/logout", headers=headers).status_code, 204)
        self.assertEqual(client.get("/panel/state",headers=headers).status_code, 401)

    def test_ticket_and_operator_session_expire_and_do_not_grant_ledger_access(self):
        auth = self.pair()
        self.assertEqual(self.client.get("/v1/backups", headers=auth).status_code, 401)
        self.assertEqual(self.client.get("/panel/state", headers=auth).status_code, 200)
        self.assertEqual(self.client.post("/panel/logout", headers=auth).status_code, 204)
        self.assertEqual(self.client.get("/panel/state", headers=auth).status_code, 401)
        from panel import issue_ticket
        self.assertEqual(self.client.post("/panel/login", json={"ticket": issue_ticket(self.path, -1)}).status_code, 401)
        auth = self.pair()
        with connection(self.path) as db:
            db.execute("UPDATE panel_keys SET expires=1")
        self.assertEqual(self.client.get("/panel/state", headers=auth).status_code, 401)

    def test_invite_shares_only_configured_public_host(self):
        from panel import issue_ticket
        local = self.client.post("/panel/invites", json={"days": 1}, headers=self.pair())
        self.assertEqual(local.json()["webHost"], "")
        client = self.public_app()
        for is_public in (False, True):
            ticket = issue_ticket(self.path, public=is_public)
            headers = {} if is_public else {"Host": "127.0.0.1:18660", "Origin": BASE}
            login = client.post("/panel/login", json={"ticket": ticket}, headers=headers)
            headers["Authorization"] = "Bearer " + login.json()["token"]
            headers["X-Forwarded-Host"] = "other.example.org"
            reply = client.post("/panel/invites", json={"days": 3}, headers=headers).json()
            self.assertEqual(reply["webHost"], "ledger.example.org")
            self.assertEqual(reply["id"], hashlib.sha256(reply["invite"].encode()).hexdigest()[:16])
            live = client.get("/panel/state", headers=headers).json()["invites"]
            self.assertIn(dict(id=reply["id"], expires=reply["expires"]), live)

    def test_redemption_is_atomic_and_logs_only_short_reference(self):
        auth = self.pair()
        self.user()
        code = self.client.post("/panel/invites", json={"days": 7}, headers=auth).json()["invite"]
        ref = hashlib.sha256(code.encode()).hexdigest()
        registration = {"username": "alice", "device": "Web", "invite": code, "password": secrets.token_urlsafe(18)}
        def uses():
            state = self.client.get("/panel/state", headers=auth)
            self.assertNotIn(code, state.text)
            self.assertNotIn(ref, state.text)
            return [e["target"] for e in state.json()["events"]
                    if e["action"] == "invite.redeem" and e["target"] == ref[:8]]
        self.assertEqual(self.client.post("/v1/register", json=registration).status_code, 409)
        self.assertEqual(uses(), [])
        registration["username"] = "reader"
        self.assertEqual(self.client.post("/v1/register", json=registration).status_code, 201)
        self.assertEqual(self.client.post("/v1/register", json=registration).status_code, 403)
        self.assertEqual(uses(), [ref[:8]])
        self.assertFalse(self.client.get("/panel/state", headers=auth).json()["invites"])

    def test_invite_revocation_hides_credentials_and_is_logged(self):
        auth = self.pair()
        result = self.client.post("/panel/invites", json={"days": 7}, headers=auth)
        code = result.json()["invite"]
        state = self.client.get("/panel/state", headers=auth)
        self.assertNotIn(code, state.text)
        self.assertNotIn(hashlib.sha256(code.encode()).hexdigest(), state.text)
        row = state.json()["invites"][0]
        self.assertEqual(self.client.delete("/panel/invites/"+row["id"], headers=auth).status_code, 204)
        self.assertEqual(self.client.post("/v1/register", json={"username": "bob", "password": "a"*18,
            "invite": code, "device": "web"}).status_code, 403)
        state = self.client.get("/panel/state", headers=auth).json()
        self.assertFalse(state["invites"])
        self.assertEqual(state["events"][0]["action"], "invite.revoke")

    def test_windowed_metrics_are_admin_only_and_contain_no_request_data(self):
        auth = self.pair()
        private = "redacted-device"
        self.client.get("/healthz")
        self.client.get("/v1/devices?device="+private)
        self.assertEqual(self.client.get("/panel/metrics").status_code, 401)
        response = self.client.get("/panel/metrics", headers=auth)
        self.assertNotIn(private, response.text)
        metrics = response.json()
        stats = metrics["api"]
        self.assertEqual(stats["requests"], 1)
        self.assertEqual(stats["clientErrors"], 1)
        self.assertEqual(stats["serverErrors"], 0)
        self.assertGreaterEqual(stats["p95Ms"], 0)
        self.assertIn("apiTimeline", metrics)
        self.assertIs(metrics["apiTruncated"], False)
        self.assertEqual(sum(b["requests"] for b in metrics["apiTimeline"]), 1)
        for bucket in metrics["apiTimeline"]:
            self.assertEqual(set(bucket), {"ts", "requests", "clientErrors", "serverErrors", "p95Ms"})
            if bucket["requests"]:
                self.assertEqual(bucket, dict(ts=bucket["ts"], **stats))

    def test_metrics_ignore_expired_samples_and_bound_memory(self):
        from panel import Monitor
        monitor = Monitor(self.path)
        monitor.record(500, 700, at=1)
        for i in range(1, 21):
            monitor.record(200, i, at=500)
        self.assertEqual(monitor.api_stats(now=510),
            dict(requests=20, clientErrors=0, serverErrors=0, p95Ms=19))
        for i in range(1300):
            monitor.record(503, 200, at=600)
        self.assertEqual(monitor.api_stats(now=600)["serverErrors"], 1024)
        self.assertIsNone(monitor.api_stats(now=901)["p95Ms"])

    def test_device_removal_and_account_pause(self):
        user, auth = self.user(), self.pair()
        result = self.client.get("/panel/state", headers=auth)
        self.assertNotIn(self.password, result.text)
        self.assertNotIn(user["Authorization"].split()[1], result.text)
        state = result.json()
        self.assertEqual(len(state["accounts"]), 1)
        self.assertNotIn("derived", result.text)
        self.assertEqual(self.client.delete("/panel/devices/"+state["devices"][0]["id"], headers=auth).status_code, 204)
        self.assertEqual(self.client.get("/v1/devices", headers=user).status_code, 401)
        url = "/panel/accounts/" + str(state["accounts"][0]["id"])
        creds = dict(username="alice", password=self.password, device="test")
        fresh = self.client.post("/v1/login", json=creds).json()["token"]
        self.assertEqual(self.client.post(url, json={"paused": True}, headers=auth).status_code, 204)
        self.assertEqual(self.client.get("/v1/devices", headers={"Authorization": "Bearer "+fresh}).status_code, 401)
        self.assertEqual(self.client.post("/v1/login", json=creds).status_code, 403)
        self.assertEqual(self.client.post(url, json={"paused": False}, headers=auth).status_code, 204)
        self.assertEqual(self.client.post("/v1/login", json=creds).status_code, 200)

    def test_admin_gets_metadata_without_ciphertext_or_restore_power(self):
        import base64
        user, auth = self.user(), self.pair()
        payload = b"TraceLedger-v1:" + base64.b64encode(secrets.token_bytes(95))
        version = self.client.post("/v1/backups", content=payload,
            headers={**user, "Content-Type":"application/octet-stream"}).json()
        state = self.client.get("/panel/state", headers=auth)
        self.assertNotIn(payload, state.content)
        self.assertNotIn(version["sha256"], state.text)
        self.assertEqual(state.json()["versions"][0]["bytes"], len(payload))
        self.assertEqual(self.client.get("/v1/backups/"+version["id"], headers=auth).status_code, 401)
        self.assertEqual(self.client.get("/panel/metrics", headers=auth).status_code, 200)

    def test_web_summary_has_no_invented_budget_and_allows_net_refund(self):
        sent = []
        self.app.state.advisor = lambda body: sent.append(body) or "ok"
        question = '分析目标：分析本周期消费结构与变化\n本地脱敏聚合数据：\n' + (
            '{"mode":"L1_AGGREGATE_ONLY","period":"2026年12月","ratio_perturbed":false,'
            '"net_expense":"-25.00","income":"12.00","categories":[]}')
        result = self.client.post("/v1/advice", json={"question": question}, headers=self.user())
        self.assertEqual(result.status_code, 200)
        self.assertNotIn("budget_used_percent", sent[0])

    def test_ai_pause_blocks_calls_and_preserves_android_contract(self):
        self.app.state.advisor = lambda _: "ok"
        user, auth = self.user(), self.pair()
        self.assertTrue(self.client.get("/healthz").json()["advice"])
        self.assertEqual(self.client.post("/panel/advice", json={"paused": True}, headers=user).status_code, 401)
        self.assertEqual(self.client.post("/panel/advice", json={"paused": True}, headers=auth).status_code, 204)
        self.assertFalse(self.client.get("/healthz").json()["advice"])
        self.assertEqual(self.client.post("/v1/advice", json={"question":"test"}, headers=user).status_code, 503)
        self.assertEqual(self.client.post("/panel/advice", json={"paused": False}, headers=auth).status_code, 204)
        self.assertTrue(self.client.get("/healthz").json()["advice"])
