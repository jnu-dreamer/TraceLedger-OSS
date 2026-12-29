"""与账号、账本事务无关的公共参考汇率。缓存只保存完整的同日人民币报价。"""
import json
import os
import re
import tempfile
import threading
import time
from contextlib import suppress
from datetime import date, datetime, timedelta, timezone
from decimal import Decimal, ROUND_HALF_UP
from pathlib import Path

import httpx
from fastapi import HTTPException, Request
from fastapi.responses import JSONResponse


URL = "https://api.frankfurter.dev/v2/rates"
CURRENCIES = ("USD", "EUR", "JPY", "GBP", "HKD", "TWD", "AUD", "CAD", "KRW", "SGD")
WINDOW = timedelta(days=366)  # 两端均包含在内。
MIN_DAYS = 200  # 允许各币种休市日不同，但不能只留下零散的完整报价。
REFRESH_SECONDS = 6 * 3600
RETRY_SECONDS = 5 * 60
MAX_BYTES = 512 * 1024
SCALE = Decimal("0.000000000001")


def _utc_day(timestamp):
    return datetime.fromtimestamp(timestamp, timezone.utc).date()


def _unique_object(pairs):
    """禁止 JSON 重名字段静默覆盖先前的币种、日期或数值。"""
    obj = dict(pairs)
    if len(obj) != len(pairs):
        raise ValueError("重复字段")
    return obj


def _day(key, today):
    if not isinstance(key, str):
        raise ValueError("缺失日期")
    day = date.fromisoformat(key)
    if day.isoformat() != key or not today - WINDOW <= day <= today:
        raise ValueError("日期不在请求窗口内")
    return day


def _as_of(rates, today):
    """允许周末和节假日停报，同时检查首尾、完整天数和中间的连续空档。"""
    if not isinstance(rates, dict) or not MIN_DAYS <= len(rates) <= WINDOW.days + 1:
        raise ValueError("全年完整报价不足")
    days = sorted(_day(key, today) for key in rates)
    if (days[0] > today - WINDOW + timedelta(days=14) or days[-1] < today - timedelta(days=7)
            or any((b - a).days > 14 for a, b in zip(days, days[1:]))):
        raise ValueError("历史截断或报价过旧")
    return days[-1].isoformat()


def _window(rates, today):
    """按当前 UTC 日裁去出窗记录，包括下载或命中缓存时恰好跨过午夜的情形。"""
    start = (today - WINDOW).isoformat()
    return {day: row for day, row in rates.items() if day >= start}


def _convert(body, today):
    """将每元人民币兑换的外币量取倒数。无完整篮子的日期整日略过，不跨日补价。"""
    rows = json.loads(body, parse_float=Decimal, parse_int=Decimal, parse_constant=Decimal,
                      object_pairs_hook=_unique_object)
    if not isinstance(rows, list) or len(rows) > (WINDOW.days + 1) * len(CURRENCIES):
        raise ValueError("上游数据格式错误")
    days = {}
    for row in rows:
        if not isinstance(row, dict) or row.get("base") != "CNY":
            raise ValueError("基准币错误")
        key, code, value = row.get("date"), row.get("quote"), row.get("rate")
        if not isinstance(key, str) or key not in days:
            _day(key, today)
            days[key] = {}
        if code not in CURRENCIES or code in days[key]:
            raise ValueError("币种未知或重复")
        if not isinstance(value, Decimal) or not value.is_finite() or value <= 0:
            raise ValueError("无效报价")
        price = (Decimal(1) / value).quantize(SCALE, rounding=ROUND_HALF_UP)
        if price <= 0:
            raise ValueError("报价超出精度")
        days[key][code] = format(price, "f").rstrip("0").rstrip(".")
    return {key: row for key, row in sorted(days.items()) if len(row) == len(CURRENCIES)}


def _fetch(today, previous):
    """仅向固定 HTTPS 主机发送公共参数，流式限制实际大小和读取时长。"""
    start = (today - WINDOW).isoformat()
    params = {"base": "CNY", "quotes": ",".join(CURRENCIES), "from": start, "to": today.isoformat()}
    deadline = time.monotonic() + 20
    body = bytearray()
    with httpx.stream("GET", URL, params=params, headers={"Accept-Encoding": "identity"},
                      timeout=httpx.Timeout(10, connect=4), follow_redirects=False, trust_env=False) as res:
        if (res.status_code != 200 or res.headers.get("content-encoding", "identity").lower() != "identity"
                or int(res.headers.get("content-length", "0")) > MAX_BYTES):
            raise ValueError("上游响应无效")
        for chunk in res.iter_bytes():
            if len(body) + len(chunk) > MAX_BYTES or time.monotonic() > deadline:
                raise ValueError("上游响应过大或超时")
            body.extend(chunk)
    rates = _convert(body, today)
    fetched_at = int(time.time())
    completed = _utc_day(fetched_at)
    rates = _window(rates, completed)
    latest = _as_of(rates, completed)
    if previous and not _window(previous["rates"], completed).keys() <= rates.keys():
        raise ValueError("刷新丢失窗口内已有的完整报价")
    return dict(source="Frankfurter", base="CNY", asOf=latest, fetchedAt=fetched_at, stale=False, rates=rates)


def _load(path, now):
    """重启时按原抓取日校验磁盘快照。损坏、越界或无法读取的文件不能作为回退数据。"""
    try:
        with path.open("rb") as file:
            raw = file.read(MAX_BYTES + 1)
        if len(raw) > MAX_BYTES:
            return None
        data = json.loads(raw, parse_float=Decimal, parse_constant=Decimal, object_pairs_hook=_unique_object)
        if (not isinstance(data, dict) or data.keys() != {"source", "base", "asOf", "fetchedAt", "stale", "rates"}
                or data["source"] != "Frankfurter" or data["base"] != "CNY" or data["stale"] is not False
                or type(data["fetchedAt"]) is not int or not 0 < data["fetchedAt"] <= now):
            return None
        if data["asOf"] != _as_of(data["rates"], _utc_day(data["fetchedAt"])):
            return None
        for quotes in data["rates"].values():
            if not isinstance(quotes, dict) or quotes.keys() != set(CURRENCIES):
                return None
            for value in quotes.values():
                if (not isinstance(value, str) or not re.fullmatch(r"(0|[1-9][0-9]{0,15})(\.[0-9]{1,12})?", value)
                        or Decimal(value) <= 0):
                    return None
        return data
    except (OSError, ValueError, ArithmeticError, RecursionError):
        return None


def _save(path, snapshot):
    """同目录写完再原子替换。写入失败保留旧文件，当前进程仍可使用新快照。"""
    with suppress(OSError):
        tmp = tempfile.NamedTemporaryFile(dir=path.parent, prefix=path.name + ".", delete=False)
        try:
            with tmp:
                tmp.write(json.dumps(snapshot, separators=(",", ":")).encode())
                tmp.flush()
                os.fsync(tmp.fileno())
            os.replace(tmp.name, path)
        finally:
            Path(tmp.name).unlink(missing_ok=True)


def mount_rates(app, db_path):
    """在单进程服务内合并并发刷新。独立锁只保护汇率快照，不打开账本连接。"""
    db_path = Path(db_path)
    path = db_path.with_name(db_path.name + ".rates.json")
    lock = threading.Lock()
    snapshot = None
    retry_at = 0

    @app.get("/v1/rates")
    def reference_rates(request: Request):
        """匿名读取滚动 367 天内的完整报价，不接受查询参数或解析登录身份。"""
        nonlocal snapshot, retry_at
        if request.scope["query_string"]:
            raise HTTPException(422, "invalid request")
        with lock:
            now = int(time.time())
            if snapshot and snapshot["fetchedAt"] > now:
                snapshot = None
            if time.monotonic() >= retry_at:
                if snapshot is None:
                    snapshot = _load(path, now)
                if snapshot is None or now - snapshot["fetchedAt"] >= REFRESH_SECONDS:
                    try:
                        snapshot = _fetch(_utc_day(now), snapshot)
                    except (httpx.HTTPError, OSError, ValueError, ArithmeticError, RecursionError):
                        retry_at = time.monotonic() + RETRY_SECONDS
                    else:
                        _save(path, snapshot)
                        retry_at = 0
            current = snapshot
        now = int(time.time())
        if current is None or current["fetchedAt"] > now:
            raise HTTPException(503)
        rates = _window(current["rates"], _utc_day(now))
        if len(rates) < MIN_DAYS:
            raise HTTPException(503)
        return JSONResponse(dict(current, rates=rates, stale=now - current["fetchedAt"] >= REFRESH_SECONDS))
