"""智溯记账私有服务。备份和同步账本只接收客户端加密的信封。"""
import base64
import binascii
import hashlib
import hmac
import os
import secrets
import sqlite3
import threading
import time
from contextlib import contextmanager
from pathlib import Path
from typing import Annotated, Literal
from urllib.parse import urlsplit

import httpx
from fastapi import Depends, FastAPI, HTTPException, Query, Request, Response
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from pydantic import BaseModel, ConfigDict, Field

MAX_BYTES = 16 * 1024 * 1024
SYNC_MAX_BYTES = 32 * 1024 * 1024
SYNC_MAX_ENTRIES = 64
MAX_REVISION = 2**63 - 1
# 为 JSON 字段和客户端的斜杠转义预留 1 MiB，信封本身仍限 16 MiB。
BODY_LIMITS = {"/v1/backups": MAX_BYTES, "/v1/sync": MAX_BYTES + 1024 * 1024}
HEADER = b"TraceLedger-v1:"
SESSION_SECONDS = 30 * 86400
bearer = HTTPBearer(auto_error=False)
USER_COOKIE = "__Host-tl-user"
BROWSER_TTL = 7 * 86400
BROWSER_ID = "__Host-tl-browser"


def check_web_origin(request: Request):
    host = request.app.state.web_host
    origin = request.headers.get("origin")
    if (not host or request.headers.get("host") != host
            or request.headers.get("x-forwarded-proto") != "https"
            or request.headers.get("sec-fetch-site") not in (None, "same-origin")
            or (origin is not None or request.method != "GET") and origin != "https://" + host):
        raise HTTPException(403)


def browser_or_bearer(request: Request, auth=Depends(bearer)):
    # 网页标识和 HttpOnly Cookie 必须成对使用，切换账号后旧标签不能写入新账本。
    if not auth or not auth.credentials.startswith("web."):
        return auth
    marker, _, token = request.cookies.get(USER_COOKIE, "").rpartition(".")
    if not token or auth.credentials != marker:
        raise HTTPException(401)
    check_web_origin(request)
    return HTTPAuthorizationCredentials(scheme="Bearer", credentials=token)


UserAuth = Annotated[HTTPAuthorizationCredentials | None, Depends(browser_or_bearer)]
# 单进程内串行派生密码，限制小内存服务器的并发内存开销。
password_slot = threading.BoundedSemaphore(1)
ai_slot = threading.BoundedSemaphore(1)


@contextmanager
def connection(path):
    db = sqlite3.connect(path, timeout=8)
    db.row_factory = sqlite3.Row
    db.execute("PRAGMA foreign_keys=ON")
    try:
        with db:
            yield db
    finally:
        db.close()


def initialize(path):
    with connection(path) as db:
        # WAL 让读取不必等待上传提交。保留默认的完整同步策略。
        db.execute("PRAGMA journal_mode=WAL").fetchone()
        db.executescript("""
        CREATE TABLE IF NOT EXISTS accounts (
            id INTEGER PRIMARY KEY, username TEXT NOT NULL UNIQUE,
            salt BLOB NOT NULL, derived BLOB NOT NULL);
        CREATE TABLE IF NOT EXISTS invites (digest TEXT PRIMARY KEY, expires INTEGER NOT NULL);
        CREATE TABLE IF NOT EXISTS recovery_codes (
            owner INTEGER PRIMARY KEY REFERENCES accounts(id),
            digest TEXT NOT NULL, expires INTEGER NOT NULL);
        CREATE TABLE IF NOT EXISTS sessions (
            id TEXT PRIMARY KEY, owner INTEGER NOT NULL REFERENCES accounts(id),
            device TEXT NOT NULL, digest TEXT NOT NULL UNIQUE,
            created INTEGER NOT NULL, expires INTEGER NOT NULL);
        CREATE TABLE IF NOT EXISTS browser_sessions (
            owner INTEGER NOT NULL REFERENCES accounts(id),
            browser_hash TEXT NOT NULL,
            session_id TEXT NOT NULL UNIQUE REFERENCES sessions(id) ON DELETE CASCADE,
            PRIMARY KEY(owner, browser_hash));
        CREATE TABLE IF NOT EXISTS versions (
            id TEXT PRIMARY KEY, owner INTEGER NOT NULL REFERENCES accounts(id),
            created INTEGER NOT NULL, sha256 TEXT NOT NULL, bytes INTEGER NOT NULL,
            payload BLOB NOT NULL, UNIQUE(owner,sha256));
        CREATE TABLE IF NOT EXISTS sync_entries (
            owner INTEGER NOT NULL REFERENCES accounts(id), revision INTEGER NOT NULL,
            kind TEXT NOT NULL CHECK(kind IN ('snapshot','delta')), blob BLOB NOT NULL,
            PRIMARY KEY(owner,revision));
        CREATE TABLE IF NOT EXISTS usage (
            owner INTEGER PRIMARY KEY REFERENCES accounts(id), day INTEGER, calls INTEGER);
        """)


def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()


def issue_invite(path, ttl):
    """仅由服务器本地管理命令签发，注册成功后失效。"""
    initialize(path)
    value = secrets.token_urlsafe(20)
    with connection(path) as db:
        db.execute("DELETE FROM invites WHERE expires<=?", (int(time.time()),))
        db.execute("INSERT INTO invites VALUES (?,?)", (digest(value), int(time.time()) + ttl))
    return value


def derive(password, salt):
    if not password_slot.acquire(timeout=2):
        raise HTTPException(429)
    try:
        return hashlib.scrypt(password.encode(), salt=salt, n=32768, r=8, p=1,
                              maxmem=64 * 1024 * 1024, dklen=32)
    finally:
        password_slot.release()


class Password(BaseModel):
    model_config = ConfigDict(extra="forbid")
    username: str = Field(pattern=r"^[a-zA-Z0-9_]{3,32}$")
    password: str = Field(min_length=12, max_length=128)


class ResetPassword(Password):
    code: str = Field(pattern=r"^[A-Za-z0-9_-]{32}$")


class Credentials(Password):
    device: str = Field(min_length=1, max_length=48, pattern=r"^[^\x00-\x1f\x7f]+$")


class Login(Credentials):
    remember: bool = Field(default=False, strict=True)


class Enroll(Credentials):
    invite: str = Field(pattern=r"^[A-Za-z0-9_-]{27}$")


class SyncEntry(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    base: int = Field(ge=0, lt=MAX_REVISION)
    kind: Literal["snapshot", "delta"]
    blob: str


def validate_envelope(blob):
    """只校验 PortableBackup 信封格式，不解密或解析账本。"""
    if len(blob) > MAX_BYTES:
        raise HTTPException(413)
    if not blob.startswith(HEADER):
        raise HTTPException(400)
    try:
        if len(base64.b64decode(memoryview(blob)[len(HEADER):], validate=True)) <= 44:
            raise HTTPException(400)
    except binascii.Error:
        raise HTTPException(400) from None


class PostBodyLimit:
    """在 FastAPI 拼接请求体前逐块计数，不单独信任 Content-Length。"""
    def __init__(self, app):
        self.app = app

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http" or scope["method"] != "POST":
            return await self.app(scope, receive, send)
        headers = Request(scope).headers
        # 空 POST 可能未带长度。签发目标仅由会话或管理路径确定。
        issuing = scope["path"].endswith("/recovery-code")
        length = headers.get("content-length", "0" if issuing else "")
        if not length.isascii() or not length.isdigit():
            return await Response(status_code=411)(scope, receive, send)
        limit = BODY_LIMITS.get(scope["path"], 64 * 1024)
        if len(length) > 20 or int(length) > limit:
            return await Response(status_code=413)(scope, receive, send)
        remaining = int(length)
        if issuing and (remaining or "transfer-encoding" in headers):
            return await Response(status_code=422)(scope, receive, send)

        async def bounded_receive():
            nonlocal remaining
            message = await receive()
            remaining -= len(message.get("body", b""))
            if remaining < 0:
                raise HTTPException(413)
            return message

        await self.app(scope, bounded_receive, send)


class Advice(BaseModel):
    model_config = ConfigDict(extra="forbid")
    question: str = Field(min_length=1, max_length=8192)


Money = Annotated[str, Field(pattern=r"^[0-9]{1,3}(,[0-9]{3}){0,6}\.[0-9]{2}$")]


class CategoryStat(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    name: Literal["餐饮", "饮品", "交通", "日用", "学习", "居家", "其他"]
    amount: Money
    ratio: str = Field(pattern=r"^[0-9]{1,3}\.[0-9]%$")


class Aggregate(BaseModel):
    """仅重建预定义 L1 统计，不向模型透传客户端的原始文本。"""
    model_config = ConfigDict(extra="forbid", strict=True)
    mode: Literal["L1_AGGREGATE_ONLY"]
    period: str = Field(pattern=r"^([0-9]{4}年([0-9]{1,2}月)?|[0-9]{1,2}/[0-9]{1,2} - [0-9]{1,2}/[0-9]{1,2})$")
    ratio_perturbed: bool
    net_expense: str = Field(pattern=r"^-?[0-9]{1,3}(,[0-9]{3}){0,6}\.[0-9]{2}$")
    income: Money
    budget_used_percent: int | None = Field(default=None, ge=-2147483648, le=2147483647)
    daily_safe_to_spend: Money | None = None
    unusual_payment_count: int | None = Field(default=None, ge=0, le=2147483647)
    price_group_counts_ascending: list[Annotated[int, Field(ge=0, le=2147483647)]] | None = Field(
        default=None, max_length=3)
    categories: list[CategoryStat] = Field(max_length=6)


def aggregate_prompt(question):
    separator = "\n本地脱敏聚合数据：\n"
    intent, _, payload = question.partition(separator)
    if intent not in ("分析目标：分析预算使用与节省空间", "分析目标：结合偏高笔数分析支出分布，不推测具体交易",
                      "分析目标：分析收支结余", "分析目标：分析本周期消费结构与变化"):
        raise HTTPException(400)
    try:
        summary = Aggregate.model_validate_json(payload)
    except ValueError:
        raise HTTPException(400) from None
    return intent + separator + summary.model_dump_json(exclude_none=True)


def configured_advisor():
    """固定上游、模型及系统指令，不接受客户端提供的 URL、密钥和任意消息数组。"""
    base = os.getenv("TL_AI_BASE", "").rstrip("/")
    model = os.getenv("TL_AI_MODEL", "")
    key = os.getenv("TL_AI_KEY", "")
    if not all((base, model, key)):
        return None
    url = urlsplit(base)
    if url.scheme != "https" or not url.hostname or url.username or url.password or url.query or url.fragment:
        raise ValueError("TL_AI_BASE 必须是 HTTPS 接口前缀")

    def ask(prompt):
        data = {"model": model, "temperature": 0.2, "max_tokens": 600, "messages": [
            {"role": "system", "content": "仅按给出的脱敏财务摘要用中文简要解释消费和预算，不虚构交易。金额前加 ¥。"},
            {"role": "user", "content": prompt}
        ]}
        res = httpx.post(base + "/chat/completions", headers={"Authorization": "Bearer " + key},
                         json=data, timeout=18, follow_redirects=False, trust_env=False)
        res.raise_for_status()
        answer = res.json()["choices"][0]["message"]["content"]
        if not isinstance(answer, str) or not answer.strip():
            raise ValueError("empty")
        return answer.strip()[:5000]

    return ask


def create_app(path: Path | None = None):
    path = path or Path(os.getenv("TL_DB", "/var/lib/traceledger/ledger.db"))
    initialize(path)
    from panel import Monitor, ai_paused, event, issue_recovery, mount_panel, setup_panel
    from rates import mount_rates
    setup_panel(path)
    monitor = Monitor(path)
    app = FastAPI(title="TraceLedger", version="1.4.0", lifespan=monitor.lifespan,
                  docs_url=None, redoc_url=None, openapi_url=None)
    app.state.web_host = os.getenv("TL_WEB_HOST", "").strip().lower()
    app.state.max_versions = 20
    app.state.advisor = configured_advisor()
    app.add_middleware(PostBodyLimit)

    @app.middleware("http")
    async def privacy_headers(request, call_next):
        result = await call_next(request)
        result.headers["Cache-Control"] = "no-store"
        return result

    @app.middleware("http")
    async def sample_api(request, call_next):
        if not request.url.path.startswith("/v1/"):
            return await call_next(request)
        start = time.monotonic()
        status = 500
        try:
            result = await call_next(request)
            status = result.status_code
            return result
        finally:
            monitor.record(status, round((time.monotonic() - start) * 1000))

    @app.exception_handler(RequestValidationError)
    async def invalid(_request, _error):
        return JSONResponse({"detail": "invalid request"}, status_code=422)

    def require_session(db, auth):
        if auth is None:
            raise HTTPException(401)
        row = db.execute("SELECT id,owner FROM sessions WHERE digest=? AND expires>? "
                         "AND NOT EXISTS (SELECT 1 FROM panel_paused p WHERE p.owner=sessions.owner)",
                         (digest(auth.credentials), int(time.time()))).fetchone()
        if row is None:
            raise HTTPException(401)
        return row

    def session(auth: UserAuth):
        with connection(path) as db:
            return require_session(db, auth)

    def new_session(db, owner, credentials, request, response, remember=False):
        token = secrets.token_urlsafe(32)
        now = int(time.time())
        db.execute("DELETE FROM sessions WHERE expires<=?", (now,))
        expires = now + (BROWSER_TTL if remember else SESSION_SECONDS)
        sid = secrets.token_hex(16)
        # 只有同站 HTTPS 登录才关联浏览器。该随机标识不授予访问权，也不替代登录凭据。
        browser_hash = None
        if (request.headers.get("origin") and request.app.state.web_host
                and request.headers.get("host") == request.app.state.web_host):
            check_web_origin(request)
            browser = request.cookies.get(BROWSER_ID, "")
            if len(browser) != 64 or any(c not in "0123456789abcdef" for c in browser):
                browser = secrets.token_hex(32)
            browser_hash = digest(str(owner) + ":" + browser)
            response.set_cookie(BROWSER_ID, browser, max_age=SESSION_SECONDS,
                                secure=True, httponly=True, samesite="strict")
            # 已通过凭据验证且在写事务内。只替换同一账号、同一浏览器的旧会话。
            db.execute("DELETE FROM sessions WHERE owner=? AND id IN "
                       "(SELECT session_id FROM browser_sessions WHERE owner=? AND browser_hash=?)",
                       (owner, owner, browser_hash))
            # 升级前记住登录的 Cookie 也能确定归属，未绑定的旧会话保留给本人核对。
            old = request.cookies.get(USER_COOKIE, "").rpartition(".")[2]
            if old:
                db.execute("DELETE FROM sessions WHERE owner=? AND digest=?", (owner, digest(old)))
                if not remember:
                    response.delete_cookie(USER_COOKIE, secure=True, httponly=True, samesite="strict")
        db.execute("INSERT INTO sessions VALUES(?,?,?,?,?,?)",
                   (sid, owner, credentials.device, digest(token), now, expires))
        if browser_hash:
            db.execute("INSERT INTO browser_sessions VALUES(?,?,?)", (owner, browser_hash, sid))
        if remember:
            marker = "web." + secrets.token_hex(16)
            response.set_cookie(USER_COOKIE, marker + "." + token, max_age=BROWSER_TTL,
                                secure=True, httponly=True, samesite="strict")
            token = marker
        return {"token": token, "username": credentials.username.lower(), "expires": expires}

    @app.get("/healthz")
    def health():
        return {"service": "TraceLedger", "api": 1, "advice": app.state.advisor is not None and not ai_paused(path)}

    @app.post("/v1/register", status_code=201)
    def register(data: Enroll, request: Request, response: Response):
        with connection(path) as db:
            if not db.execute("SELECT 1 FROM invites WHERE digest=? AND expires>?",
                              (digest(data.invite), int(time.time()))).fetchone():
                raise HTTPException(403)
            salt = secrets.token_bytes(16)
            derived = derive(data.password, salt)
            db.execute("BEGIN IMMEDIATE")
            if not db.execute("DELETE FROM invites WHERE digest=? AND expires>?",
                              (digest(data.invite), int(time.time()))).rowcount:
                raise HTTPException(403)
            try:
                owner = db.execute("INSERT INTO accounts(username,salt,derived) VALUES (?,?,?)",
                                   (data.username.lower(), salt, derived)).lastrowid
            except sqlite3.IntegrityError:
                raise HTTPException(409) from None
            # 与账号和会话在同一事务内提交，仅记录与签发、撤销对应的短编号。
            event(db, "invite.redeem", digest(data.invite)[:8])
            event(db, "account.register", data.username.lower())
            return new_session(db, owner, data, request, response)

    @app.post("/v1/login")
    def login(data: Login, request: Request, response: Response):
        if data.remember:
            check_web_origin(request)
        with connection(path) as db:
            user = db.execute("SELECT * FROM accounts WHERE username=?", (data.username.lower(),)).fetchone()
            actual = derive(data.password, user["salt"] if user else bytes(16))
            if not user or not hmac.compare_digest(actual, user["derived"]):
                raise HTTPException(401)
            db.execute("BEGIN IMMEDIATE")
            # 密码派生期间可能已完成重置，旧凭据不得在重置后创建会话。
            if not db.execute("SELECT 1 FROM accounts WHERE id=? AND salt=?",
                              (user["id"], user["salt"])).fetchone():
                raise HTTPException(401)
            if db.execute("SELECT 1 FROM panel_paused WHERE owner=?", (user["id"],)).fetchone():
                raise HTTPException(403)
            event(db, "account.login", data.username.lower())
            return new_session(db, user["id"], data, request, response, data.remember)

    @app.post("/v1/recovery-code")
    def recovery_code(auth: UserAuth):
        with connection(path) as db:
            db.execute("BEGIN IMMEDIATE")
            return issue_recovery(db, require_session(db, auth)["owner"])

    @app.post("/v1/reset-password")
    def reset_password(data: ResetPassword):
        """仅重置登录密码并撤销全部设备会话，旧密文仍须使用原加密密码解密。"""
        username = data.username.lower()
        with connection(path) as db:
            if not db.execute("SELECT 1 FROM recovery_codes r JOIN accounts a ON r.owner=a.id "
                              "WHERE a.username=? AND r.digest=? AND r.expires>?",
                              (username, digest(data.code), int(time.time()))).fetchone():
                raise HTTPException(403)
            salt = secrets.token_bytes(16)
            derived = derive(data.password, salt)
            db.execute("BEGIN IMMEDIATE")
            used = db.execute("""
                DELETE FROM recovery_codes
                WHERE owner=(SELECT id FROM accounts WHERE username=?)
                  AND digest=? AND expires>?
                  AND NOT EXISTS (SELECT 1 FROM panel_paused WHERE owner=recovery_codes.owner)
                RETURNING owner
            """, (username, digest(data.code), int(time.time()))).fetchone()
            if used is None:
                raise HTTPException(403)
            db.execute("UPDATE accounts SET salt=?,derived=? WHERE id=?",
                       (salt, derived, used["owner"]))
            db.execute("DELETE FROM sessions WHERE owner=?", (used["owner"],))
            event(db, "account.reset", username)
            return {"ok": True}

    @app.get("/v1/devices")
    def devices(s=Depends(session)):
        with connection(path) as db:
            rows = db.execute("SELECT id,device,created,expires FROM sessions WHERE owner=? AND expires>? "
                              "ORDER BY created DESC,rowid DESC", (s["owner"], int(time.time())))
            return [dict(row, current=row["id"] == s["id"]) for row in rows]

    @app.delete("/v1/devices/{device_id}", status_code=204)
    def revoke(device_id: str, s=Depends(session)):
        with connection(path) as db:
            if not db.execute("DELETE FROM sessions WHERE owner=? AND id=?", (s["owner"], device_id)).rowcount:
                raise HTTPException(404)
        return Response(status_code=204)

    @app.post("/v1/logout", status_code=204)
    def logout(request: Request, s=Depends(session)):
        result = revoke(s["id"], s)
        if request.headers.get("authorization", "").startswith("Bearer web."):
            result.delete_cookie(USER_COOKIE, secure=True, httponly=True, samesite="strict")
        return result

    @app.get("/v1/sync")
    def pull_sync(auth: UserAuth, after: int = Query(0, ge=0, le=MAX_REVISION), head: bool = False):
        with connection(path) as db:
            # 会话、最新版本和返回的条目必须来自同一个读事务。
            db.execute("BEGIN")
            owner = require_session(db, auth)["owner"]
            revision = db.execute("SELECT coalesce(max(revision),0) FROM sync_entries WHERE owner=?",
                                  (owner,)).fetchone()[0]
            if head:
                return {"revision": revision}
            rows = db.execute("SELECT revision,kind,CAST(blob AS TEXT) AS blob FROM sync_entries "
                              "WHERE owner=? AND revision>? ORDER BY revision", (owner, after))
            entries = [dict(row) for row in rows]
        return {"revision": revision, "entries": entries}

    @app.post("/v1/sync")
    def push_sync(data: SyncEntry, auth: UserAuth):
        with connection(path) as db:
            # 先鉴权，再在写锁外检查可能很大的信封。
            require_session(db, auth)
            if not data.blob.isascii():
                raise HTTPException(400)
            blob = data.blob.encode("ascii")
            validate_envelope(blob)
            # 取得写锁后再验证设备，避免等待期间密码已重置或设备已撤销。
            db.execute("BEGIN IMMEDIATE")
            owner = require_session(db, auth)["owner"]
            revision, count, size = db.execute("""
                SELECT coalesce(max(revision),0),count(*),coalesce(sum(length(blob)),0)
                FROM sync_entries WHERE owner=?
            """, (owner,)).fetchone()
            if data.base != revision:
                raise HTTPException(409)
            if data.kind == "snapshot":
                db.execute("DELETE FROM sync_entries WHERE owner=?", (owner,))
            elif revision == 0:
                raise HTTPException(400)
            elif count >= SYNC_MAX_ENTRIES or size + len(blob) > SYNC_MAX_BYTES:
                raise HTTPException(413)
            db.execute("INSERT INTO sync_entries(owner,revision,kind,blob) VALUES(?,?,?,?)",
                       (owner, revision + 1, data.kind, blob))
            return {"revision": revision + 1}

    @app.get("/v1/backups")
    def backups(s=Depends(session)):
        with connection(path) as db:
            rows = db.execute("SELECT id,created,sha256,bytes FROM versions WHERE owner=? "
                              "ORDER BY created DESC,rowid DESC", (s["owner"],))
            return [dict(row) for row in rows]

    @app.post("/v1/backups", status_code=201)
    async def upload(request: Request, auth: UserAuth, s=Depends(session)):
        if request.headers.get("content-type", "").partition(";")[0].strip().lower() != "application/octet-stream":
            raise HTTPException(415)
        blob = await request.body()
        validate_envelope(blob)
        from starlette.concurrency import run_in_threadpool
        return await run_in_threadpool(save_version, auth, blob)

    def save_version(auth, blob):
        sha = hashlib.sha256(blob).hexdigest()
        with connection(path) as db:
            db.execute("BEGIN IMMEDIATE")
            owner = require_session(db, auth)["owner"]
            found = db.execute("SELECT id,created,sha256,bytes FROM versions WHERE owner=? AND sha256=?",
                               (owner, sha)).fetchone()
            if found:
                return dict(found)
            count, size = db.execute("SELECT count(*),coalesce(sum(bytes),0) FROM versions WHERE owner=?",
                                     (owner,)).fetchone()
            if count >= app.state.max_versions or size + len(blob) > 128 * 1024 * 1024:
                raise HTTPException(409)
            record = dict(id=secrets.token_hex(16), created=int(time.time()), sha256=sha, bytes=len(blob))
            db.execute("INSERT INTO versions VALUES (?,?,?,?,?,?)",
                       (record["id"], owner, record["created"], sha, len(blob), blob))
            return record

    @app.get("/v1/backups/{version_id}")
    def download(version_id: str, s=Depends(session)):
        with connection(path) as db:
            row = db.execute("SELECT payload FROM versions WHERE owner=? AND id=?", (s["owner"], version_id)).fetchone()
        if not row:
            raise HTTPException(404)
        return Response(row["payload"], media_type="application/octet-stream")

    @app.delete("/v1/backups/{version_id}", status_code=204)
    def delete_version(version_id: str, s=Depends(session)):
        with connection(path) as db:
            if not db.execute("DELETE FROM versions WHERE owner=? AND id=?", (s["owner"], version_id)).rowcount:
                raise HTTPException(404)
        return Response(status_code=204)

    @app.post("/v1/advice")
    def advice(data: Advice, s=Depends(session)):
        advisor = app.state.advisor
        if advisor is None or ai_paused(path):
            raise HTTPException(503)
        prompt = aggregate_prompt(data.question)
        if not ai_slot.acquire(blocking=False):
            raise HTTPException(429)
        try:
            with connection(path) as db:
                day = int(time.time()) // 86400
                db.execute("INSERT INTO usage VALUES (?,?,1) ON CONFLICT(owner) DO UPDATE SET "
                           "calls=CASE WHEN day=? THEN calls+1 ELSE 1 END, day=?", (s["owner"], day, day, day))
                if db.execute("SELECT calls FROM usage WHERE owner=?", (s["owner"],)).fetchone()[0] > 30:
                    raise HTTPException(429)
            try:
                return {"answer": advisor(prompt)}
            except (httpx.HTTPError, ValueError, IndexError, KeyError, TypeError):
                raise HTTPException(502) from None
        finally:
            ai_slot.release()

    mount_rates(app, path)
    mount_panel(app, path, monitor)
    return app
