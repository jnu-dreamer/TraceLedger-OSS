"""仅在临时库中验证恢复码、设备会话和管理权限。"""
import secrets
import tempfile
import time
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from threading import Event
from unittest.mock import patch

from fastapi import HTTPException
from fastapi.testclient import TestClient

from ledger import create_app, derive, issue_invite
from panel import issue_ticket


class RecoveryTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = Path(tmp.name) / "test.db"
        self.client = TestClient(create_app(self.path), base_url="http://127.0.0.1:18660")
        self.addCleanup(self.client.close)
        self.creds = dict(username="Alice", device="手机", password=secrets.token_urlsafe())
        signup = self.client.post("/v1/register", json=dict(self.creds, invite=issue_invite(self.path, 120)))
        self.user = self.auth(signup)
        self.admin = self.auth(self.client.post("/panel/login", json={"ticket": issue_ticket(self.path)}))
        account = self.client.get("/panel/state", headers=self.admin).json()["accounts"][0]
        self.account = f"/panel/accounts/{account['id']}"
        self.new_password = secrets.token_urlsafe()

    def auth(self, response):
        self.assertIn(response.status_code, (200, 201))
        return {"Authorization": "Bearer " + response.json()["token"]}

    def issue(self, admin=False):
        url = self.account + "/recovery-code" if admin else "/v1/recovery-code"
        before = int(time.time())
        response = self.client.post(url, headers=self.admin if admin else self.user)
        self.assertEqual(response.status_code, 200)
        self.assertIn("no-store", response.headers["cache-control"])
        result = response.json()
        self.assertEqual(set(result), {"code", "expires"})
        self.assertRegex(result["code"], r"^[A-Za-z0-9_-]{32}$")
        ttl = 600 if admin else 30 * 86400
        self.assertIn(result["expires"], range(before + ttl, int(time.time()) + ttl + 1))
        return result["code"]

    def reset(self, value, **changes):
        data = dict(username="ALICE", code=value, password=self.new_password)
        return self.client.post("/v1/reset-password", json={**data, **changes})

    def test_invite_format_and_retry(self):
        invite = issue_invite(self.path, 120)
        for invalid in (invite[:-1], invite + "A", invite[:-1] + ".", invite[:-1] + "中"):
            data = dict(self.creds, username="bob", invite=invalid)
            self.assertEqual(self.client.post("/v1/register", json=data).status_code, 422)
        data["invite"] = invite
        self.assertEqual(self.client.post("/v1/register", json=data).status_code, 201)
        self.assertEqual(self.client.post("/v1/register", json=data).status_code, 403)

    def test_empty_issue_requests_with_or_without_length(self):
        for url, auth in (("/v1/recovery-code", self.user), (self.account + "/recovery-code", self.admin)):
            request = self.client.build_request("POST", url, headers=auth)
            request.headers.pop("content-length", None)
            self.assertEqual(self.client.send(request).status_code, 200)
            self.assertEqual(self.client.post(url, json={"owner": 2}, headers=auth).status_code, 422)

    def test_invalid_admin_target_is_rejected_without_rotating(self):
        code = self.issue()
        url = f"/panel/accounts/{2**63}/recovery-code"
        self.assertEqual(self.client.post(url, headers=self.admin).status_code, 422)
        self.assertEqual(self.reset(code).status_code, 200)

    def test_busy_password_derivation_rolls_back_consumption(self):
        code = self.issue()
        with patch("ledger.derive", side_effect=HTTPException(429)):
            self.assertEqual(self.reset(code).status_code, 429)
        self.assertEqual(self.client.get("/v1/devices", headers=self.user).status_code, 200)
        self.assertEqual(self.reset(code).status_code, 200)

    def test_rotation_and_retry_revoke_all_sessions(self):
        second = self.auth(self.client.post("/v1/login", json=dict(self.creds, device="浏览器")))
        old = self.issue()
        code = self.issue()
        self.assertEqual(self.reset(old).status_code, 403)
        self.assertEqual(self.reset(code, username="unknown").status_code, 403)
        self.assertEqual(self.reset(secrets.token_urlsafe(24)).status_code, 403)
        self.assertEqual(self.client.get("/v1/devices", headers=second).status_code, 200)
        response = self.reset(code)
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json(), {"ok": True})
        self.assertEqual(self.reset(code).status_code, 403)
        for auth in (self.user, second):
            self.assertEqual(self.client.get("/v1/devices", headers=auth).status_code, 401)
            self.assertEqual(self.client.post("/v1/recovery-code", headers=auth).status_code, 401)
        self.assertEqual(self.client.post("/v1/login", json=self.creds).status_code, 401)
        fresh = dict(self.creds, password=self.new_password)
        self.assertEqual(self.client.post("/v1/login", json=fresh).status_code, 200)

    def test_malformed_reset_never_echoes_or_consumes_code(self):
        code = self.issue()
        for changes in ({"password": "x"}, {"username": "x"}, {"code": code[:-1]},
                        {"code": code[:-1] + "+"}, {"device": "额外字段"}):
            response = self.reset(code, **changes)
            self.assertEqual(response.status_code, 422)
            self.assertNotIn(code, response.text)
            self.assertNotIn(self.new_password, response.text)
        self.assertEqual(self.reset(code).status_code, 200)

    def test_operator_and_owner_rotate_same_code_without_disclosing_secrets(self):
        url = self.account + "/recovery-code"
        self.assertEqual(self.client.post(url, headers=self.user).status_code, 401)
        self.assertEqual(self.client.post("/v1/recovery-code", headers=self.admin).status_code, 401)
        self.assertEqual(self.client.post("/panel/accounts/999/recovery-code", headers=self.admin).status_code, 404)
        first = self.issue()
        code = self.issue(admin=True)
        self.assertEqual(self.reset(first).status_code, 403)
        self.assertEqual(self.reset(code).status_code, 200)
        state = self.client.get("/panel/state", headers=self.admin)
        actions = [e["action"] for e in state.json()["events"] if e["target"] == "alice"]
        for action in ("recovery.create", "recovery.admin", "account.reset"):
            self.assertIn(action, actions)
        raw = self.path.read_bytes()
        for secret in (first, code, self.new_password):
            self.assertNotIn(secret, state.text)
            self.assertNotIn(secret.encode(), raw)

    def test_expired_or_paused(self):
        code = self.issue(admin=True)
        with patch("time.time", return_value=time.time() + 601):
            self.assertEqual(self.reset(code).status_code, 403)
        code = self.issue()
        self.assertEqual(self.client.post(self.account, headers=self.admin, json={"paused": True}).status_code, 204)
        self.assertEqual(self.reset(code).status_code, 403)
        self.assertEqual(self.client.post(self.account + "/recovery-code", headers=self.admin).status_code, 403)
        self.assertEqual(self.client.post("/v1/recovery-code", headers=self.user).status_code, 401)

    def test_concurrent_redeem_has_one_winner(self):
        code = self.issue()
        with ThreadPoolExecutor(2) as pool:
            statuses = list(pool.map(lambda _: self.reset(code).status_code, range(2)))
        self.assertCountEqual(statuses, [200, 403])

    def test_reset_during_login_cannot_create_session_with_old_password(self):
        code = self.issue()
        verified, resume = Event(), Event()

        def delay_old_login(password, salt):
            result = derive(password, salt)
            if password == self.creds["password"]:
                verified.set()
                self.assertTrue(resume.wait(15))
            return result

        with patch("ledger.derive", delay_old_login), ThreadPoolExecutor(1) as pool:
            login = pool.submit(self.client.post, "/v1/login", json=self.creds)
            try:
                self.assertTrue(verified.wait(10))
                self.assertEqual(self.reset(code).status_code, 200)
            finally:
                resume.set()
            self.assertEqual(login.result().status_code, 401)
