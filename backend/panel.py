"""本机与显式配置的 HTTPS 站点共用控制台，登录票和管理会话按入口隔离。"""
import asyncio
import os
import platform
import secrets
import shutil
from threading import Lock
import sqlite3
import time
from bisect import bisect_left
from collections import deque
from contextlib import asynccontextmanager, suppress
from pathlib import Path

from fastapi import Depends, HTTPException, Request, Response
from fastapi import Path as PathParam
from fastapi.responses import FileResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, ConfigDict, Field

from ledger import connection, digest, derive

LOCAL = "127.0.0.1:18660"
WEB = Path(__file__).with_name("static")
HOUR = 3600
API_WINDOW = 300
API_BUCKET = 10


def setup_panel(path):
    """只创建独立附表，保留 Android v1 接口和旧版数据库表。"""
    with connection(path) as db:
        db.executescript("""
        CREATE TABLE IF NOT EXISTS panel_password (
            id INTEGER PRIMARY KEY CHECK(id=1), salt BLOB NOT NULL, derived BLOB NOT NULL);
        CREATE TABLE IF NOT EXISTS panel_keys (
            digest TEXT PRIMARY KEY, kind TEXT NOT NULL, expires INTEGER NOT NULL);
        CREATE TABLE IF NOT EXISTS panel_events (
            id INTEGER PRIMARY KEY, created INTEGER NOT NULL, action TEXT NOT NULL, target TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS panel_paused (owner INTEGER PRIMARY KEY);
        CREATE TABLE IF NOT EXISTS panel_settings (name TEXT PRIMARY KEY, value INTEGER NOT NULL);
        """)


def issue_ticket(path, ttl=120, *, public=False):
    """仅允许 VPS 命令行签发一次性登录票，明文不写入 SQLite。"""
    setup_panel(path)
    ticket = secrets.token_urlsafe(32)
    now = int(time.time())
    with connection(path) as db:
        db.execute("DELETE FROM panel_keys WHERE expires<=?", (now,))
        db.execute("INSERT INTO panel_keys VALUES (?,?,?)",
                   (digest(ticket), "web-ticket" if public else "ticket", now + ttl))
    return ticket


def event(db, action, target=""):
    """仅保留最近 500 条操作，禁止记录邀请、令牌、登录密码或请求体。"""
    db.execute("INSERT INTO panel_events(created,action,target) VALUES (?,?,?)",
               (int(time.time()), action, str(target)))
    db.execute("DELETE FROM panel_events WHERE id <= (SELECT max(id)-500 FROM panel_events)")


def issue_recovery(db, owner, *, admin=False):
    """在调用方的写事务中轮换，同一账号的自助码和管理员临时码互斥。"""
    row = db.execute("SELECT username,p.owner AS paused FROM accounts a "
                     "LEFT JOIN panel_paused p ON p.owner=a.id WHERE a.id=?", (owner,)).fetchone()
    if row is None:
        raise HTTPException(404)
    if row["paused"] is not None:
        raise HTTPException(403)
    code = secrets.token_urlsafe(24)
    expires = int(time.time()) + (600 if admin else 30 * 86400)
    db.execute("INSERT OR REPLACE INTO recovery_codes(owner,digest,expires) VALUES(?,?,?)",
               (owner, digest(code), expires))
    event(db, "recovery.admin" if admin else "recovery.create", row["username"])
    return dict(code=code, expires=expires)


def ai_paused(path):
    with connection(path) as db:
        return bool(db.execute("SELECT 1 FROM panel_settings WHERE name='ai' AND value=1").fetchone())


def storage_bytes(path):
    """统计主库与未回写日志。检查点可能在采样期间清除日志。"""
    size = path.stat().st_size
    try:
        return size + path.with_name(path.name + "-wal").stat().st_size
    except FileNotFoundError:
        return size


class Monitor:
    """采样主机的总资源与非回环网络速率，不收集地址、进程明细或其他应用的数据。"""
    def __init__(self, path):
        self.path = path
        self.history = deque(maxlen=301)
        self.requests = deque(maxlen=1024)
        self._last_evicted_at = None
        self.requests_lock = Lock()
        self.previous = None
        self.cpu = self.used = self.total = self.uptime = None
        self.started = time.monotonic()

    def record(self, status, elapsed_ms, *, at=None):
        """只采集账本 API 时间、状态码和耗时，避免保留用户、路径及请求内容。"""
        with self.requests_lock:
            if len(self.requests) == self.requests.maxlen:
                # 只记被挤出的最后一个时间点，恰好满 1024 条不算截断。
                self._last_evicted_at = self.requests[0][0]
            self.requests.append((time.monotonic() if at is None else at, status, elapsed_ms))

    def _api_snapshot(self, *, now=None):
        """以同一时刻截取近五分钟的请求，单调时钟用于划窗，Unix 秒只用于展示。"""
        with self.requests_lock:
            now = time.monotonic() if now is None else now
            ts = int(time.time())
            cutoff = now - API_WINDOW
            while self.requests and self.requests[0][0] <= cutoff:
                self.requests.popleft()
            if self._last_evicted_at is not None and self._last_evicted_at <= cutoff:
                self._last_evicted_at = None
            truncated = self._last_evicted_at is not None and self._last_evicted_at <= now
            rows = list(self.requests)
        return now, ts, [row for row in rows if cutoff < row[0] <= now], truncated

    @staticmethod
    def _api_summary(rows):
        """汇总和各桶独立计算响应首部耗时的最近秩 P95。"""
        times = sorted(t for _, _, t in rows)
        n = len(rows)
        return dict(requests=n, clientErrors=sum(400 <= status < 500 for _, status, _ in rows),
                    serverErrors=sum(status >= 500 for _, status, _ in rows),
                    p95Ms=times[(95*n - 1)//100] if n else None)

    def api_stats(self, *, now=None):
        """近五分钟内最近 1024 个账本 API 请求的汇总。"""
        _, _, rows, _ = self._api_snapshot(now=now)
        return self._api_summary(rows)

    def _api_timeline(self, now, ts, rows):
        """从旧到新划分左开右闭的十秒桶，恰在边界的请求归入该时刻结束的桶。"""
        offsets = range(API_WINDOW - API_BUCKET, -1, -API_BUCKET)
        ends = [now - offset for offset in offsets]
        buckets = [[] for _ in ends]
        for row in rows:
            buckets[bisect_left(ends, row[0])].append(row)
        return [dict(ts=ts - offset, **self._api_summary(bucket))
                for offset, bucket in zip(offsets, buckets)]

    def sample(self):
        try:
            counters = list(map(int, Path("/proc/stat").read_text().splitlines()[0].split()[1:9]))
            cpu_total, idle = sum(counters), sum(counters[3:5])
            memory = dict((line.split(":")[0], int(line.split()[1]) * 1024)
                          for line in Path("/proc/meminfo").read_text().splitlines() if "kB" in line)
            self.total = memory["MemTotal"]
            self.used = self.total - memory["MemAvailable"]
            self.uptime = int(float(Path("/proc/uptime").read_text().split()[0]))
            rx = tx = 0
            for line in Path("/proc/net/dev").read_text().splitlines()[2:]:
                device, values = line.split(":", 1)
                if device.strip() != "lo":
                    fields = values.split()
                    rx += int(fields[0])
                    tx += int(fields[8])
            now = time.monotonic()
            if self.previous:
                last, total, old_idle, old_rx, old_tx = self.previous
                span = max(now - last, 0.01)
                self.cpu = round(max(0, min(100, 100 - 100 * (idle - old_idle) / max(1, cpu_total - total))), 1)
                self.history.append({"ts": int(time.time()), "down": max(0, round((rx-old_rx)/span)),
                                     "up": max(0, round((tx-old_tx)/span)), "cpu": self.cpu})
            self.previous = (now, cpu_total, idle, rx, tx)
        except (OSError, KeyError, ValueError, IndexError):
            self.previous = self.cpu = self.used = self.total = self.uptime = None

    @asynccontextmanager
    async def lifespan(self, _app):
        async def run():
            while True:
                self.sample()
                await asyncio.sleep(2)
        task = asyncio.create_task(run())
        try:
            yield
        finally:
            task.cancel()
            with suppress(asyncio.CancelledError):
                await task

    def read(self):
        """先截取请求快照，再在锁外读取主机信息、计算汇总和时间桶。"""
        now, ts, rows, truncated = self._api_snapshot()
        disk = shutil.disk_usage(self.path.parent)
        return dict(api=self._api_summary(rows), apiTimeline=self._api_timeline(now, ts, rows),
                    apiTruncated=truncated, cpu=self.cpu, cores=os.cpu_count(), memUsed=self.used, memTotal=self.total,
                    diskUsed=disk.used, diskTotal=disk.total, diskFree=disk.free, uptime=self.uptime,
                    age=int(now - self.started), history=list(self.history),
                    platform=platform.system(), arch=platform.machine(), dbBytes=storage_bytes(self.path),
                    python=platform.python_version(), sqlite=sqlite3.sqlite_version)


class Ticket(BaseModel):
    model_config = ConfigDict(extra="forbid")
    ticket: str = Field(pattern="^[A-Za-z0-9_-]{43}$")


COOKIE = "__Host-tl-admin"


class PasswordLogin(BaseModel):
    model_config = ConfigDict(extra="forbid")
    username: str = Field(max_length=32)
    password: str = Field(min_length=1, max_length=128)
    remember: bool = False


class ChangePassword(BaseModel):
    model_config = ConfigDict(extra="forbid")
    current: str = Field(default="", max_length=128)
    new_password: str = Field(min_length=12, max_length=128)


class Duration(BaseModel):
    days: int = Field(strict=True, ge=1, le=30)


class Switch(BaseModel):
    paused: bool = Field(strict=True)


def mount_panel(app, path, monitor):
    """默认只允许固定回环入口。启用公网时核对 Nginx 写入的协议与浏览器来源。"""
    host = os.getenv("TL_WEB_HOST", "").strip().lower()
    if host and (host == LOCAL or "." not in host or not all(
            part and part.isascii() and part.replace("-", "").isalnum()
            for part in host.split("."))):
        raise ValueError("TL_WEB_HOST 须为单个域名")

    def public(request: Request):
        return bool(host and request.headers.get("host") == host)

    @app.middleware("http")
    async def trusted_panel(request: Request, call_next):
        url = request.url.path
        if url == "/" or url.startswith(("/panel", "/assets")):
            origin = request.headers.get("origin")
            if public(request):
                expected = "https://" + host
                if (request.headers.get("x-forwarded-proto") != "https"
                        or origin not in (None, expected)
                        or (request.method not in ("GET", "HEAD") and origin != expected)
                        or (url.startswith("/panel/") and
                            request.headers.get("sec-fetch-site") not in (None, "same-origin"))):
                    return Response(status_code=403)
            elif request.headers.get("host") != LOCAL:
                return Response(status_code=404)
            elif origin not in (None, "http://" + LOCAL):
                return Response(status_code=403)
            response = await call_next(request)
            response.headers["Content-Security-Policy"] = (
                "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; "
                "connect-src 'self'; object-src 'none'; frame-ancestors 'none'; base-uri 'none'; "
                "form-action 'self'; img-src 'self' data:")
            response.headers["Referrer-Policy"] = "no-referrer"
            response.headers["X-Content-Type-Options"] = "nosniff"
            response.headers["Cache-Control"] = "no-store"
            return response
        return await call_next(request)

    def require_operator(db, request):
        scheme, _, token = request.headers.get("Authorization", "").partition(" ")
        online = public(request)
        kinds = ("web-admin", "password") if online else ("admin", "admin")
        if token == "remembered" and online:
            token = request.cookies.get(COOKIE, "")
            kinds = ("remember", "remember")
        if scheme != "Bearer" or len(token) != 43:
            raise HTTPException(401)
        key = digest(token)
        if not db.execute("SELECT 1 FROM panel_keys WHERE digest=? AND kind IN (?,?) AND expires>?",
                          (key, *kinds, int(time.time()))).fetchone():
            raise HTTPException(401)
        return key

    def operator(request: Request):
        with connection(path) as db:
            return require_operator(db, request)

    @app.post("/panel/login")
    def login(data: Ticket | PasswordLogin | ChangePassword, request: Request, response: Response):
        now = int(time.time())
        token = secrets.token_urlsafe(32)
        online = public(request)
        expires = now + (HOUR // 2 if online else HOUR)
        kind = "web-admin" if online else "admin"
        with connection(path) as db:
            # 先验证密码，避免占用写锁。提交前再检查管理员凭据、会话是否被并发修改。
            if not isinstance(data, Ticket):
                row = db.execute("SELECT salt,derived FROM panel_password WHERE id=1").fetchone()

                def matches(password):
                    return row is not None and secrets.compare_digest(
                        derive(password, row["salt"]), row["derived"])

                if isinstance(data, ChangePassword):
                    key = require_operator(db, request)
                    source = db.execute("SELECT kind FROM panel_keys WHERE digest=?", (key,)).fetchone()
                    if not source or (source[0] not in ("web-admin", "admin") and not matches(data.current)):
                        raise HTTPException(403)
                    if len(data.new_password.strip()) < 12:
                        raise HTTPException(422)
                    salt = secrets.token_bytes(16)
                    derived = derive(data.new_password, salt)
                elif not online or data.username != "admin" or not matches(data.password):
                    raise HTTPException(401)

            db.execute("BEGIN IMMEDIATE")
            now = int(time.time())
            db.execute("DELETE FROM panel_keys WHERE expires<=?", (now,))
            if isinstance(data, Ticket):
                if not db.execute("DELETE FROM panel_keys WHERE digest=? AND kind=? AND expires>?",
                                  (digest(data.ticket), "web-ticket" if online else "ticket", now)).rowcount:
                    raise HTTPException(401)
            else:
                if db.execute("SELECT salt,derived FROM panel_password WHERE id=1").fetchone() != row:
                    raise HTTPException(401)
                if isinstance(data, ChangePassword):
                    require_operator(db, request)
                    db.execute("INSERT OR REPLACE INTO panel_password VALUES (1,?,?)", (salt, derived))
                    db.execute("DELETE FROM panel_keys")
                    event(db, "panel.password", "admin")
                    done = Response(status_code=204)
                    if online:
                        done.delete_cookie(COOKIE, secure=True, httponly=True, samesite="strict")
                    return done
                kind = "password"
                if data.remember:
                    kind = "remember"
                    expires = now + 7 * 24 * HOUR
                    response.set_cookie(COOKIE, token, max_age=7 * 24 * HOUR, secure=True,
                                        httponly=True, samesite="strict")
            db.execute("INSERT INTO panel_keys VALUES (?,?,?)", (digest(token), kind, expires))
            event(db, "panel.login", kind)
        return dict(token="remembered" if kind == "remember" else token, expires=expires,
                    byTicket=isinstance(data, Ticket))

    @app.post("/panel/logout", status_code=204)
    def logout(request: Request, key=Depends(operator)):
        with connection(path) as db:
            db.execute("DELETE FROM panel_keys WHERE digest=?", (key,))
            event(db, "panel.logout")
        done = Response(status_code=204)
        if request.headers.get("authorization") == "Bearer remembered":
            done.delete_cookie(COOKIE, secure=True, httponly=True, samesite="strict")
        return done

    @app.get("/panel/metrics")
    def metrics(_key=Depends(operator)):
        return monitor.read()

    @app.get("/panel/state")
    def state(_key=Depends(operator)):
        now = int(time.time())
        with connection(path) as db:
            db.execute("BEGIN")
            def rows(sql, params=()):
                return [dict(row) for row in db.execute(sql, params)]
            accounts = rows("""SELECT id,username,p.owner IS NOT NULL AS paused,
                CASE WHEN u.day=? THEN min(u.calls,30) ELSE 0 END AS calls
                FROM accounts a LEFT JOIN panel_paused p ON p.owner=a.id
                LEFT JOIN usage u ON u.owner=a.id ORDER BY id DESC""", (now // 86400,))
            devices = rows("""SELECT s.id,username,device,created,expires FROM sessions s
                JOIN accounts a ON a.id=s.owner WHERE expires>? ORDER BY created DESC""", (now,))
            versions = rows("""SELECT username,created,bytes FROM versions v
                JOIN accounts a ON a.id=v.owner ORDER BY created DESC""")
            invites = rows("SELECT substr(digest,1,16) AS id,expires FROM invites WHERE expires>? ORDER BY expires, rowid DESC",
                           (now,))
            events = rows("SELECT created,action,target FROM panel_events ORDER BY id DESC LIMIT 500")
        return dict(accounts=accounts, devices=devices, versions=versions, invites=invites, events=events,
                    configured=app.state.advisor is not None, paused=ai_paused(path), version=app.version)

    @app.post("/panel/invites", status_code=201)
    def invite(data: Duration, _key=Depends(operator)):
        value = secrets.token_urlsafe(20)
        ref = digest(value)
        now = int(time.time())
        expires = now + data.days * 86400
        with connection(path) as db:
            db.execute("DELETE FROM invites WHERE expires<=?", (now,))
            db.execute("INSERT INTO invites VALUES(?,?)", (ref, expires))
            event(db, "invite.create", ref[:8])
        return dict(invite=value, id=ref[:16], expires=expires, webHost=host)

    @app.delete("/panel/invites/{code}", status_code=204)
    def cancel(code: str, _key=Depends(operator)):
        with connection(path) as db:
            if len(code) != 16 or db.execute("DELETE FROM invites WHERE substr(digest,1,16)=?", (code,)).rowcount != 1:
                raise HTTPException(404)
            event(db, "invite.revoke", code[:8])
        return Response(status_code=204)

    @app.post("/panel/accounts/{uid}/recovery-code")
    def recovery_code(request: Request, uid: int = PathParam(ge=1, le=2**63 - 1)):
        """管理员须线下核验本人身份，在控制台明确确认后签发，仅当面交付十分钟临时码。"""
        with connection(path) as db:
            db.execute("BEGIN IMMEDIATE")
            require_operator(db, request)
            return issue_recovery(db, uid, admin=True)

    @app.post("/panel/accounts/{uid}", status_code=204)
    def pause_account(uid: int, data: Switch, _key=Depends(operator)):
        with connection(path) as db:
            db.execute("BEGIN IMMEDIATE")
            row = db.execute("SELECT username FROM accounts WHERE id=?", (uid,)).fetchone()
            if not row:
                raise HTTPException(404)
            if data.paused:
                db.execute("INSERT OR IGNORE INTO panel_paused VALUES(?)", (uid,))
                db.execute("DELETE FROM sessions WHERE owner=?", (uid,))
            else:
                db.execute("DELETE FROM panel_paused WHERE owner=?", (uid,))
            event(db, "account.pause" if data.paused else "account.resume", row[0])
        return Response(status_code=204)

    @app.delete("/panel/devices/{sid}", status_code=204)
    def revoke(sid: str, _key=Depends(operator)):
        with connection(path) as db:
            row = db.execute("DELETE FROM sessions WHERE id=? RETURNING owner", (sid,)).fetchone()
            if not row:
                raise HTTPException(404)
            event(db, "device.revoke", db.execute("SELECT username FROM accounts WHERE id=?", (row[0],)).fetchone()[0])
        return Response(status_code=204)

    @app.post("/panel/advice", status_code=204)
    def pause_advice(data: Switch, _key=Depends(operator)):
        with connection(path) as db:
            db.execute("INSERT OR REPLACE INTO panel_settings VALUES ('ai',?)", (int(data.paused),))
            event(db, "ai.pause" if data.paused else "ai.resume")
        return Response(status_code=204)

    if (WEB / "index.html").is_file():
        @app.get("/")
        def dashboard():
            return FileResponse(WEB / "index.html")
        app.mount("/assets", StaticFiles(directory=WEB / "assets"), name="assets")
