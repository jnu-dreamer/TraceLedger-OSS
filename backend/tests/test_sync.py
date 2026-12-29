"""用临时 SQLite、随机信封和独立设备会话测试同步协议。"""
import base64
import hashlib
import secrets
import tempfile
import time
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from threading import Barrier

from fastapi.testclient import TestClient

from ledger import connection, create_app, derive, issue_invite
from panel import issue_ticket


def envelope():
    return "TraceLedger-v1:" + base64.b64encode(secrets.token_bytes(80)).decode("ascii")


class UpgradeTest(unittest.TestCase):
    def test_existing_session_password_and_manual_backup_survive_upgrade(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "legacy.db"
            token, password = secrets.token_urlsafe(), secrets.token_urlsafe()
            salt, blob = secrets.token_bytes(16), envelope().encode("ascii")
            now = int(time.time())
            with connection(path) as db:
                db.executescript("""
                    CREATE TABLE accounts (id INTEGER PRIMARY KEY, username TEXT NOT NULL UNIQUE,
                        salt BLOB NOT NULL, derived BLOB NOT NULL);
                    CREATE TABLE sessions (id TEXT PRIMARY KEY, owner INTEGER NOT NULL REFERENCES accounts(id),
                        device TEXT NOT NULL, digest TEXT NOT NULL UNIQUE, created INTEGER NOT NULL, expires INTEGER NOT NULL);
                    CREATE TABLE versions (id TEXT PRIMARY KEY, owner INTEGER NOT NULL REFERENCES accounts(id),
                        created INTEGER NOT NULL, sha256 TEXT NOT NULL, bytes INTEGER NOT NULL, payload BLOB NOT NULL,
                        UNIQUE(owner,sha256));
                """)
                db.execute("INSERT INTO accounts VALUES (7,'alice',?,?)", (salt, derive(password, salt)))
                db.execute("INSERT INTO sessions VALUES ('sid',7,'手机',?,?,?)",
                           (hashlib.sha256(token.encode()).hexdigest(), now, now + 300))
                db.execute("INSERT INTO versions VALUES ('old',7,?,?,?,?)",
                           (now, hashlib.sha256(blob).hexdigest(), len(blob), blob))
            with TestClient(create_app(path)) as client:
                auth = {"Authorization": "Bearer " + token}
                self.assertEqual(client.get("/v1/backups/old", headers=auth).content, blob)
                self.assertEqual(client.get("/v1/sync", headers=auth).json(), dict(revision=0, entries=[]))
                self.assertEqual(client.post("/v1/recovery-code", headers=auth).status_code, 200)
                creds = dict(username="alice", device="Web", password=password)
                self.assertEqual(client.post("/v1/login", json=creds).status_code, 200)


class SyncTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = Path(tmp.name) / "test.db"
        self.client = TestClient(create_app(self.path), base_url="http://127.0.0.1:18660")
        self.addCleanup(self.client.close)
        self.creds = dict(username="alice", password=secrets.token_urlsafe(), device="手机")
        self.auth = self.register("alice")
        self.blob = envelope()

    def register(self, name):
        signup = dict(self.creds, username=name, invite=issue_invite(self.path, 120))
        response = self.client.post("/v1/register", json=signup)
        self.assertEqual(response.status_code, 201)
        return {"Authorization": "Bearer " + response.json()["token"]}

    def push(self, base, kind="delta", blob=None, auth=None):
        return self.client.post("/v1/sync", headers=auth or self.auth,
                                json=dict(base=base, kind=kind, blob=self.blob if blob is None else blob))

    def pull(self, after=0, auth=None):
        response = self.client.get("/v1/sync", headers=auth or self.auth, params={"after": after})
        self.assertEqual(response.status_code, 200)
        self.assertIn("no-store", response.headers["cache-control"])
        return response.json()

    def test_status_without_downloading_encrypted_entries(self):
        path = "/v1/sync?head=1"
        self.assertEqual(self.client.get(path).status_code, 401)
        self.assertEqual(self.push(0, "snapshot").status_code, 200)
        self.assertEqual(self.client.get(path, headers=self.auth).json(), {"revision": 1})
        other = self.register("another")
        self.assertEqual(self.client.get(path, headers=other).json(), {"revision": 0})

    def test_remembered_browser_is_origin_bound_revocable_and_separate_from_panel(self):
        from unittest.mock import patch
        with patch.dict("os.environ", TL_WEB_HOST="ledger.example.org"):
            web = TestClient(create_app(self.path), base_url="https://ledger.example.org",
                             headers={"Origin":"https://ledger.example.org","X-Forwarded-Proto":"https"})
        self.addCleanup(web.close)
        data = dict(self.creds, remember=True)
        self.assertEqual(self.client.post("/v1/login", json=data).status_code, 403)
        login = web.post("/v1/login", json=data)
        self.assertEqual(login.status_code, 200)
        self.assertIn("HttpOnly", login.headers["set-cookie"])
        self.assertIn("Max-Age=604800", login.headers["set-cookie"])
        session = {"Authorization":"Bearer "+login.json()["token"]}
        self.assertEqual(web.get("/v1/devices").status_code, 401)
        self.assertEqual(self.client.get("/v1/devices", headers=session).status_code, 401)
        self.assertEqual(web.get("/panel/state", headers=session).status_code, 401)
        self.assertEqual(web.get("/v1/devices", headers=session).status_code, 200)
        self.assertEqual(web.get("/v1/devices", headers=dict(session, Origin="https://example.net")).status_code, 403)
        newer = web.post("/v1/login", json=data).json()
        self.assertEqual(web.get("/v1/devices", headers=session).status_code, 401)
        current = {"Authorization":"Bearer "+newer["token"]}
        self.assertEqual(web.post("/v1/logout", headers=current).status_code, 204)
        self.assertEqual(web.get("/v1/devices", headers=current).status_code, 401)
        self.assertEqual(self.client.get("/v1/devices", headers=self.auth).status_code, 200)

    def test_one_browser_replaces_only_its_own_login(self):
        from unittest.mock import patch
        origin = "https://ledger.example.org"
        with patch.dict("os.environ", TL_WEB_HOST="ledger.example.org"):
            app = create_app(self.path)
        def browser():
            web = TestClient(app, base_url=origin, headers={"Origin": origin, "X-Forwarded-Proto": "https"})
            self.addCleanup(web.close)
            return web
        web, other = browser(), browser()
        data = dict(self.creds, device="TraceLedger Web")
        def log_in(client, **changes):
            response = client.post("/v1/login", json=dict(data, **changes))
            self.assertEqual(response.status_code, 200)
            return {"Authorization": "Bearer " + response.json()["token"]}
        first, separate = log_in(web), log_in(other)
        self.assertEqual(web.get("/v1/devices").status_code, 401)
        self.assertEqual(web.post("/v1/login", json=dict(data, password=secrets.token_urlsafe())).status_code, 401)
        self.assertEqual(web.get("/v1/devices", headers=first).status_code, 200)
        second = log_in(web, remember=True)
        self.assertEqual(web.get("/v1/devices", headers=first).status_code, 401)
        self.assertEqual(len(web.get("/v1/devices", headers=second).json()), 3)
        third = log_in(web)
        self.assertEqual(web.get("/v1/devices", headers=second).status_code, 401)
        self.assertEqual(other.get("/v1/devices", headers=separate).status_code, 200)
        self.assertEqual(len(self.client.get("/v1/devices", headers=self.auth).json()), 3)
        bob = dict(data, username="bob", invite=issue_invite(self.path, 120))
        registered = web.post("/v1/register", json=bob)
        self.assertEqual(registered.status_code, 201)
        bob_login = log_in(web, username="bob")
        self.assertEqual(len(web.get("/v1/devices", headers=bob_login).json()), 1)
        self.assertEqual(web.get("/v1/devices", headers=third).status_code, 200)
        self.assertEqual(web.post("/v1/logout", headers=third).status_code, 204)
        self.assertEqual(len(self.client.get("/v1/devices", headers=self.auth).json()), 2)

    def test_order_cursor_and_compaction(self):
        self.assertEqual(self.client.get("/v1/sync", headers=self.auth).json(), dict(revision=0, entries=[]))
        self.assertEqual(self.push(0).status_code, 400)
        self.assertEqual(self.push(0, "snapshot").json(), {"revision": 1})
        delta = envelope()
        self.assertEqual(self.push(1, blob=delta).json(), {"revision": 2})
        self.assertEqual(self.push(2).json(), {"revision": 3})
        tail = [dict(revision=2, kind="delta", blob=delta), dict(revision=3, kind="delta", blob=self.blob)]
        self.assertEqual(self.pull(1), dict(revision=3, entries=tail))
        self.assertEqual(self.pull(3), dict(revision=3, entries=[]))
        self.assertEqual(self.push(1, "snapshot").status_code, 409)
        self.assertEqual(len(self.pull()["entries"]), 3)
        self.assertEqual(self.push(3, "snapshot").json(), {"revision": 4})
        self.assertEqual(self.push(4, blob=delta).json(), {"revision": 5})
        expected = [dict(revision=4, kind="snapshot", blob=self.blob), dict(revision=5, kind="delta", blob=delta)]
        self.assertEqual(self.pull(1), dict(revision=5, entries=expected))
        self.assertEqual(self.pull()["entries"], expected)
        self.assertEqual(self.pull(4)["entries"], expected[1:])

    def test_owners_and_manual_versions_are_independent_even_after_reset_and_restart(self):
        manual = envelope().encode("ascii")
        version = self.client.post("/v1/backups", content=manual,
            headers={**self.auth, "Content-Type": "application/octet-stream"}).json()
        self.assertEqual(self.pull()["revision"], 0)
        self.assertEqual(self.push(0, "snapshot").status_code, 200)
        bob = self.register("bob")
        self.assertEqual(self.pull(auth=bob), dict(revision=0, entries=[]))
        self.assertEqual(self.push(1, auth=bob).status_code, 409)
        self.assertEqual(self.push(0, "snapshot", envelope(), bob).status_code, 200)
        self.assertEqual(self.push(1, "snapshot").status_code, 200)
        self.assertEqual(self.pull(auth=bob)["revision"], 1)
        code = self.client.post("/v1/recovery-code", headers=self.auth).json()["code"]
        self.creds["password"] = secrets.token_urlsafe()
        reset = dict(username="alice", password=self.creds["password"], code=code)
        self.assertEqual(self.client.post("/v1/reset-password", json=reset).status_code, 200)
        self.assertEqual(self.client.get("/v1/sync", headers=self.auth).status_code, 401)
        self.assertEqual(self.push(2).status_code, 401)
        self.assertEqual(self.pull(auth=bob)["revision"], 1)
        with TestClient(create_app(self.path)) as client:
            token = client.post("/v1/login", json=self.creds).json()["token"]
            auth = {"Authorization": "Bearer " + token}
            sync = client.get("/v1/sync", headers=auth).json()
            self.assertEqual(sync, dict(revision=2, entries=[dict(revision=2, kind="snapshot", blob=self.blob)]))
            self.assertEqual(client.get("/v1/backups", headers=auth).json(), [version])
            self.assertEqual(client.get("/v1/backups/" + version["id"], headers=auth).content, manual)

    def test_anonymous_operator_and_paused_user_have_no_access(self):
        token = self.client.post("/panel/login", json={"ticket": issue_ticket(self.path)}).json()["token"]
        admin = {"Authorization": "Bearer " + token}
        self.assertEqual(self.push(0, "snapshot").status_code, 200)
        state = self.client.get("/panel/state", headers=admin)
        self.assertNotIn(self.blob, state.text)
        self.assertEqual(state.json()["version"], self.client.app.version)
        url = "/panel/accounts/" + str(state.json()["accounts"][0]["id"])
        self.assertEqual(self.client.post(url, json={"paused": True}, headers=admin).status_code, 204)
        for headers in ({}, admin, self.auth):
            self.assertEqual(self.client.get("/v1/sync", headers=headers).status_code, 401)
            response = self.client.post("/v1/sync", headers=headers, json=dict(base=1, kind="delta", blob=self.blob))
            self.assertEqual(response.status_code, 401)

    def test_reject_unauthenticated_upload_before_envelope_validation(self):
        data = dict(base=0, kind="snapshot", blob="invalid")
        self.assertEqual(self.client.post("/v1/sync", json=data).status_code, 401)

    def test_concurrent_devices_cannot_overwrite_same_base(self):
        login = self.client.post("/v1/login", json=dict(self.creds, device="浏览器"))
        other = {"Authorization": "Bearer " + login.json()["token"]}
        self.assertEqual(self.push(0, "snapshot").status_code, 200)
        start = Barrier(2, timeout=10)

        def write(headers):
            blob = envelope()
            start.wait()
            return self.push(1, blob=blob, auth=headers).status_code, blob

        with ThreadPoolExecutor(2) as pool:
            results = dict(pool.map(write, (self.auth, other)))
        self.assertEqual(set(results), {200, 409})
        self.assertEqual(self.pull(1, other)["entries"], [dict(revision=2, kind="delta", blob=results[200])])

    def test_invalid_envelope_and_metadata_leave_revision_unchanged(self):
        for blob in ('{"transactions":[]}', "TraceLedger-v1:QUJD", self.blob + "!", self.blob + "中"):
            self.assertEqual(self.push(0, "snapshot", blob).status_code, 400)
        for base in (-1, True, 0.0, "0", 2**63):
            self.assertEqual(self.push(base, "snapshot").status_code, 422)
        self.assertEqual(self.push(0, "other").status_code, 422)
        for after in (-1, "x", 2**63):
            self.assertEqual(self.client.get(f"/v1/sync?after={after}", headers=self.auth).status_code, 422)
        data = dict(base=0, kind="snapshot", blob=self.blob, transactions=[])
        self.assertEqual(self.client.post("/v1/sync", headers=self.auth, json=data).status_code, 422)
        self.assertEqual(self.pull(), dict(revision=0, entries=[]))

    def test_entry_limit_allows_snapshot_retry_at_same_revision(self):
        self.assertEqual(self.push(0, "snapshot").status_code, 200)
        for base in range(1, 64):
            self.assertEqual(self.push(base).status_code, 200)
        self.assertEqual(self.push(64).status_code, 413)
        self.assertEqual(self.push(63).status_code, 409)
        self.assertEqual(len(self.pull()["entries"]), 64)
        self.assertEqual(self.push(64, "snapshot").json(), {"revision": 65})
        self.assertEqual(len(self.pull()["entries"]), 1)

    def test_envelope_size_and_total_bytes_allow_snapshot_retry(self):
        # 最大合法信封比 16 MiB 少 1 字节，JSON 包装另计。
        large = "TraceLedger-v1:" + "AAAA" * (4 * 1024 * 1024 - 4)
        self.assertEqual(self.push(0, "snapshot", large + "AAAA").status_code, 413)
        self.assertEqual(self.push(0, "snapshot", large).status_code, 200)
        self.assertEqual(self.push(1, blob=large).status_code, 200)
        self.assertEqual(self.push(2).status_code, 413)
        self.assertEqual(self.push(2, "snapshot").json(), {"revision": 3})
        self.assertEqual(len(self.pull()["entries"]), 1)

    def test_request_limits_check_declared_and_actual_size(self):
        data = dict(base=0, kind="snapshot", blob=self.blob)
        headers = {**self.auth, "Content-Length": str(17 * 1024 * 1024 + 1)}
        self.assertEqual(self.client.post("/v1/sync", headers=headers, json=data).status_code, 413)
        headers["Content-Length"] = "1"
        self.assertEqual(self.client.post("/v1/reset-password", headers=headers, content=b"x" * 65537).status_code, 413)
        self.assertEqual(self.pull()["revision"], 0)
