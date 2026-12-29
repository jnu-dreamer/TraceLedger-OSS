"""仅使用临时 SQLite 和模拟模型，无需网络或真实用户数据。"""
import base64
import hashlib
import json
import secrets
from contextlib import closing
import sqlite3
import tempfile
import unittest
from pathlib import Path

from fastapi.testclient import TestClient

from ledger import create_app, issue_invite


class CloudTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.db = Path(self.temp.name) / "test.db"
        self.client = TestClient(create_app(self.db))
        self.addCleanup(self.client.close)
        self.secret = secrets.token_urlsafe(18)
        self.invite = issue_invite(self.db, 3600)
        self.auth = self.register("student", self.invite)
        self.blob = b"TraceLedger-v1:" + base64.b64encode(secrets.token_bytes(80))

    def credentials(self, name="student"):
        return dict(username=name, password=self.secret, device="测试手机")

    def register(self, name, invite):
        result = self.client.post("/v1/register", json=dict(self.credentials(name), invite=invite))
        self.assertEqual(result.status_code, 201, result.text)
        return {"Authorization": "Bearer " + result.json()["token"]}

    def upload(self, blob=None):
        return self.client.post("/v1/backups", content=blob or self.blob,
                                headers={**self.auth, "Content-Type": "application/octet-stream"})

    def test_upload_accepts_media_type_parameters_but_rechecks_revocation(self):
        from unittest.mock import patch
        import ledger
        headers = {**self.auth, "Content-Type": "Application/Octet-Stream; charset=binary"}
        self.assertEqual(self.client.post("/v1/backups", headers=headers, content=self.blob).status_code, 201)
        validate = ledger.validate_envelope
        def revoke_while_reading(blob):
            validate(blob)
            with ledger.connection(self.db) as db:
                db.execute("DELETE FROM sessions")
        with patch("ledger.validate_envelope", side_effect=revoke_while_reading):
            self.assertEqual(self.upload().status_code, 401)

    def test_sqlite_writer_is_free_during_registration_and_recovery(self):
        from unittest.mock import patch
        import ledger
        derive = ledger.derive
        calls = []
        def asserting_derive(password, salt):
            with closing(sqlite3.connect(self.db, timeout=0.1)) as check:
                self.assertEqual(check.execute("PRAGMA journal_mode").fetchone()[0], "wal")
                check.execute("BEGIN IMMEDIATE")
            calls.append(1)
            return derive(password, salt)
        with patch("ledger.derive", side_effect=asserting_derive):
            self.register("second", issue_invite(self.db, 60))
            recovery = self.client.post("/v1/recovery-code", headers=self.auth).json()["code"]
            result = self.client.post("/v1/reset-password", json={
                "username": "student", "code": recovery, "password": secrets.token_urlsafe(20)})
            self.assertEqual(result.status_code, 200)
        self.assertEqual(len(calls), 2)

    def test_invite_is_single_use_and_expires(self):
        for token in (self.invite, issue_invite(self.db, -5)):
            response = self.client.post("/v1/register", json=dict(self.credentials("bob"), invite=token))
            self.assertEqual(response.status_code, 403)

    def test_login_and_secrets_not_stored_in_plaintext(self):
        self.assertEqual(self.client.post("/v1/login", json=self.credentials()).status_code, 200)
        raw = self.db.read_bytes()
        for value in (self.secret, self.invite, self.auth["Authorization"][7:]):
            self.assertNotIn(value.encode(), raw)

    def test_login_error_never_echoes_input(self):
        credentials = dict(self.credentials(), password="short")
        res = self.client.post("/v1/login", json=credentials)
        self.assertIn(res.status_code, (400, 422))
        self.assertNotIn("short", res.text)
        res = self.client.post("/v1/login", json=dict(credentials, password=secrets.token_urlsafe()))
        self.assertEqual(res.status_code, 401)

    def test_device_revoke_and_logout(self):
        result = self.client.post("/v1/login", json=self.credentials())
        header = {"Authorization": "Bearer " + result.json()["token"]}
        devices = self.client.get("/v1/devices", headers=self.auth).json()
        self.assertEqual(len(devices), 2)
        target = next(d for d in devices if not d["current"])
        self.assertEqual(self.client.delete("/v1/devices/" + target["id"], headers=self.auth).status_code, 204)
        self.assertEqual(self.client.get("/v1/devices", headers=header).status_code, 401)
        self.assertEqual(self.client.post("/v1/logout", headers=self.auth).status_code, 204)
        self.assertEqual(self.client.get("/v1/backups", headers=self.auth).status_code, 401)

    def test_expired_session(self):
        with closing(sqlite3.connect(self.db)) as db, db:
            db.execute("UPDATE sessions SET expires=1")
        self.assertEqual(self.client.get("/v1/backups", headers=self.auth).status_code, 401)

    def test_backup_round_trip_and_retry(self):
        first = self.upload()
        self.assertEqual(first.status_code, 201)
        self.assertEqual(self.upload().json(), first.json())
        record = self.client.get("/v1/backups", headers=self.auth).json()
        self.assertEqual(record, [first.json()])
        self.assertEqual(record[0]["sha256"], hashlib.sha256(self.blob).hexdigest())
        path = "/v1/backups/" + record[0]["id"]
        self.assertEqual(self.client.get(path, headers=self.auth).content, self.blob)
        self.assertEqual(self.client.delete(path, headers=self.auth).status_code, 204)
        self.assertEqual(self.client.get(path, headers=self.auth).status_code, 404)

    def test_isolation_of_devices_and_versions(self):
        bob = self.register("bob", issue_invite(self.db, 1000))
        path = "/v1/backups/" + self.upload().json()["id"]
        for method in ("get", "delete"):
            self.assertEqual(getattr(self.client, method)(path, headers=bob).status_code, 404)
        device = self.client.get("/v1/devices", headers=self.auth).json()[0]
        self.assertEqual(self.client.delete("/v1/devices/" + device["id"], headers=bob).status_code, 404)
        self.assertEqual(self.client.get(path, headers=self.auth).content, self.blob)

    def test_reject_plaintext_and_invalid_envelopes(self):
        for blob in (b'{"transactions":[]}', b"TraceLedger-v1:bad", b"TraceLedger-v1:QUJD"):
            self.assertEqual(self.upload(blob).status_code, 400)
        self.assertEqual(self.client.get("/v1/backups", headers=self.auth).json(), [])

    def test_quota_never_replaces_old_versions(self):
        self.client.app.state.max_versions = 1
        self.assertEqual(self.upload().status_code, 201)
        self.assertEqual(self.upload(b"TraceLedger-v1:" + base64.b64encode(secrets.token_bytes(87))).status_code, 409)
        self.assertEqual(len(self.client.get("/v1/backups", headers=self.auth).json()), 1)

    def test_unauthenticated_and_private_responses(self):
        self.assertEqual(self.client.get("/healthz").status_code, 200)
        self.assertEqual(self.client.get("/v1/backups").status_code, 401)
        self.assertIn("no-store", self.client.get("/v1/backups", headers=self.auth).headers["cache-control"])
        self.assertEqual(self.client.get("/docs").status_code, 404)

    def summary(self):
        return {"mode": "L1_AGGREGATE_ONLY", "period": "2026年12月", "ratio_perturbed": False,
                "net_expense": "1,234.50", "income": "0.00", "budget_used_percent": 52,
                "daily_safe_to_spend": "45.00", "unusual_payment_count": 1,
                "price_group_counts_ascending": [5, 3, 2],
                "categories": [{"name": "餐饮", "amount": "12.50", "ratio": "1.0%"}]}

    def prompt(self, summary):
        return "分析目标：分析本周期消费结构与变化\n本地脱敏聚合数据：\n" + json.dumps(summary, ensure_ascii=False)

    def test_gateway_rejects_free_text_extra_fields_and_custom_categories(self):
        calls = []
        self.client.app.state.advisor = lambda prompt: calls.append(prompt) or "测试回答"
        summary = self.summary()
        for question in (
            self.prompt(summary).replace("分析本周期消费结构与变化", "自定义提问"),
            self.prompt(dict(summary, memo="模拟原始备注")),
            self.prompt(dict(summary, period="模拟地址")),
            self.prompt(dict(summary, mode="L2_PII_MASK")),
            self.prompt(dict(summary, categories=[dict(summary["categories"][0], name="模拟姓名")])),
            self.prompt(dict(summary, net_expense="非金额"))
        ):
            res = self.client.post("/v1/advice", json={"question": question}, headers=self.auth)
            self.assertEqual(res.status_code, 400)
        self.assertFalse(calls)

    def test_gateway_off_by_default_and_scoped(self):
        req = {"question": self.prompt(self.summary())}
        self.assertEqual(self.client.post("/v1/advice", json=req).status_code, 401)
        self.assertEqual(self.client.post("/v1/advice", json=req, headers=self.auth).status_code, 503)
        called = []
        self.client.app.state.advisor = lambda prompt: called.append(prompt) or "测试回答"
        result = self.client.post("/v1/advice", json=req, headers=self.auth)
        self.assertEqual(result.json()["answer"], "测试回答")
        self.assertEqual(len(called), 1)
        self.assertEqual(json.loads(called[0].split("\n")[-1]), self.summary())
        bad = self.client.post("/v1/advice", json={**req, "url": "https://invalid.example"}, headers=self.auth)
        self.assertEqual(bad.status_code, 422)
        self.assertEqual(len(called), 1)
