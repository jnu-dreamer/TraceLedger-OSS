"""只使用临时账本和离线 Frankfurter 响应，保留真实的 HTTP 请求构造和流式读取。"""
import json
import sqlite3
import tempfile
import threading
import unittest
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from datetime import date, timedelta
from pathlib import Path
from unittest.mock import patch

import httpx
from fastapi.testclient import TestClient

from ledger import create_app


TODAY = date(2026, 12, 24)
NOW = 1798092000  # UTC 06:00
QUOTES = "USD,EUR,JPY,GBP,HKD,TWD,AUD,CAD,KRW,SGD"
# 保留 JSON 中的原始数字。SGD 若先转二进制浮点数，倒数在第 12 位的舍入会改变。
NUMBERS = ("0.14953", "0.13", "21.37", "0.1", "1.25", "4", "0.2", "0.25", "200", "0.10000000000000500001")
EXPECTED = {"USD": "6.687621213134", "EUR": "7.692307692308", "JPY": "0.04679457183",
            "GBP": "10", "HKD": "0.8", "TWD": "0.25", "AUD": "5", "CAD": "4",
            "KRW": "0.005", "SGD": "9.999999999999"}


def fixture(today=TODAY, *, skip=(), missing=()):
    """按日期倒序生成上游数组，skip 为整日缺失，missing 为指定日缺少的币种。"""
    rows = []
    for offset in range(367):
        if offset in skip:
            continue
        day = today - timedelta(days=offset)
        for code, value in zip(QUOTES.split(","), NUMBERS):
            if (offset, code) not in missing:
                rows.append(f'{{"date":"{day}","base":"CNY","quote":"{code}","rate":{value}}}')
    return ("[" + ",".join(rows) + "]").encode()


FULL = fixture()


class RatesTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.db = Path(temp.name) / "test.db"
        self.sent = []
        self.body = FULL
        self.reply = lambda: httpx.Response(200, content=self.body)

        def offline(request):
            self.sent.append(request)
            return self.reply()

        transport = patch.object(httpx.HTTPTransport, "handle_request", side_effect=offline)
        transport.start()
        self.addCleanup(transport.stop)
        clock = self.enterContext(patch("rates.time"))
        self.clock = clock.time
        self.clock.return_value = NOW
        clock.monotonic.side_effect = lambda: self.clock.return_value
        self.restart()

    def restart(self):
        self.client = TestClient(create_app(self.db))
        self.addCleanup(self.client.close)

    def get(self):
        response = self.client.get("/v1/rates")
        self.assertEqual(response.status_code, 200, response.text[:100])
        return response.json()

    def cache_file(self):
        files = list(self.db.parent.glob("*.json"))
        self.assertEqual(len(files), 1)
        return files[0]

    def test_public_contract_ignores_credentials_and_only_sends_fixed_request(self):
        headers = {"Authorization": "Bearer web.private", "Cookie": "__Host-tl-user=private",
                   "User-Agent": "private", "X-Forwarded-For": "private", "X-Device": "private"}
        response = self.client.get("/v1/rates", headers=headers)
        self.assertEqual(response.status_code, 200)
        self.assertIn("no-store", response.headers["cache-control"])
        data = response.json()
        self.assertEqual(self.get(), data)
        rates = data.pop("rates")
        self.assertIs(type(data["fetchedAt"]), int)
        self.assertIs(data["stale"], False)
        self.assertEqual(data, dict(source="Frankfurter", base="CNY", asOf="2026-12-24",
                                    fetchedAt=NOW, stale=False))
        self.assertEqual(len(rates), 367)
        self.assertEqual(rates["2025-12-23"], EXPECTED)
        self.assertEqual(rates["2026-12-24"], EXPECTED)
        request, = self.sent
        self.assertEqual(request.method, "GET")
        self.assertEqual(str(request.url).split("?")[0], "https://api.frankfurter.dev/v2/rates")
        self.assertEqual(list(request.url.params.multi_items()), [
            ("base", "CNY"), ("quotes", QUOTES), ("from", "2025-12-23"), ("to", "2026-12-24")])
        self.assertFalse({"authorization", "cookie", "x-forwarded-for", "x-device"} & set(request.headers))
        self.assertNotIn("private", request.headers.get("user-agent", ""))
        self.assertEqual(request.content, b"")
        self.assertTrue(all(0 < n < 35 for n in request.extensions["timeout"].values()))

    def test_rejects_parameters_and_writes_before_fetch(self):
        for suffix in ("?base=USD", "?account=alice", "?from=2026-12-01&quotes=USD", "?x"):
            self.assertEqual(self.client.get("/v1/rates" + suffix).status_code, 422)
        self.assertEqual(self.client.post("/v1/rates", json={}).status_code, 405)
        self.assertEqual(self.client.get("/v1/rates/extra").status_code, 404)
        self.assertEqual(self.sent, [])

    def test_only_complete_dates_without_filling_weekends_or_mixing_quotes(self):
        weekends = {i for i in range(367) if (TODAY - timedelta(days=i)).weekday() >= 5}
        self.body = fixture(skip=weekends, missing={(0, "JPY"), (1, "TWD")})
        data = self.get()
        self.assertEqual(data["asOf"], "2026-12-22")
        self.assertEqual(len(data["rates"]), 367 - len(weekends) - 2)
        self.assertNotIn("2026-12-23", data["rates"])
        self.assertNotIn("2026-12-20", data["rates"])
        self.assertTrue(all(day == EXPECTED for day in data["rates"].values()))

    def test_invalid_rows_and_duplicate_quotes_invalidate_batch(self):
        invalid = [FULL.replace(b'0.14953', value, 1) for value in (
            b'0', b'-1', b'true', b'null', b'"0.14953"', b'NaN', b'Infinity', b'1e99', b'1e-9999999')]
        invalid.extend(FULL.replace(old, new, 1) for old, new in (
            (b'"CNY"', b'"USD"'), (b'"USD"', b'"XXX"'), (b'"USD"', b'"EUR"'),
            (b'2026-12-24', b'2026-12-25'), (b'2026-12-24', b'2025-12-22'),
            (b'2026-12-24', b'20261224'), (b'2026-12-24', b'2026-02-30'),
            (b'"quote":"USD"', b'"quote":"GBP","quote":"USD"')))
        partial = fixture(skip={3})
        duplicate = partial[:-1] + b',' + partial[1:partial.index(b'}') + 1] + b']'
        invalid.extend([b"not JSON", b"{}", b"[]", b"[null]", duplicate])
        for index, body in enumerate(invalid):
            with self.subTest(case=index):
                self.body = body
                self.assertEqual(self.client.get("/v1/rates").status_code, 503)
                self.clock.return_value += 600
        self.assertEqual(len(self.sent), len(invalid))

    def test_rejects_old_truncated_sparse_and_gapped_histories(self):
        for skip in (range(10), range(230, 367), range(1, 366, 2), range(95, 120)):
            with self.subTest(skip=skip):
                self.body = fixture(skip=skip)
                self.assertEqual(self.client.get("/v1/rates").status_code, 503)
                self.clock.return_value += 600
        self.assertEqual(len(self.sent), 4)

    def test_redirect_http_error_and_size_limits_fail_closed(self):
        def chunks():
            yield FULL
            for _ in range(20):
                yield b" " * 65536
            self.fail("超出体积上限后仍在读取")

        for response in (httpx.Response(302, headers={"Location": "https://example.invalid/"}),
                         httpx.Response(502, content=FULL), httpx.Response(206, content=FULL),
                         httpx.Response(200, headers={"Content-Length": "9000000"}, content=FULL),
                         httpx.Response(200, content=chunks())):
            with self.subTest(status=response.status_code):
                self.reply = lambda: response
                self.assertEqual(self.client.get("/v1/rates").status_code, 503)
                self.clock.return_value += 600
        self.assertEqual(len(self.sent), 5)

    def test_cold_failure_has_no_preset_and_retries_after_backoff(self):
        def timeout():
            raise httpx.ReadTimeout("private upstream details")

        self.reply = timeout
        for delta in (0, 1, 60):
            self.clock.return_value = NOW + delta
            response = self.client.get("/v1/rates")
            self.assertEqual(response.status_code, 503)
            self.assertNotIn("private", response.text)
            self.assertNotIn("rates", response.json())
        self.assertEqual(len(self.sent), 1)
        self.clock.return_value += 300
        self.reply = lambda: httpx.Response(200, content=FULL)
        self.assertFalse(self.get()["stale"])
        self.assertEqual(len(self.sent), 2)

    def test_six_hours_persist_across_restart_then_stale_and_recover(self):
        first = self.get()
        self.restart()
        self.clock.return_value = NOW + 6 * 3600 - 1
        self.assertEqual(self.get(), first)
        self.assertEqual(len(self.sent), 1)
        self.clock.return_value += 1
        self.body = b"[]"
        self.assertEqual(self.get(), dict(first, stale=True))
        self.assertEqual(self.get(), dict(first, stale=True))
        self.assertEqual(len(self.sent), 2)
        self.clock.return_value += 300
        self.body = FULL.replace(b'0.14953', b'0.125', 1)
        updated = self.get()
        self.assertFalse(updated["stale"])
        self.assertEqual(updated["fetchedAt"], self.clock.return_value)
        self.assertEqual(updated["rates"]["2026-12-24"]["USD"], "8")
        self.assertEqual(len(self.sent), 3)

    def test_never_replaces_richer_cache_but_allows_window_to_roll(self):
        first = self.get()
        saved = self.cache_file().read_bytes()
        self.clock.return_value += 86400
        tomorrow = TODAY + timedelta(days=1)
        self.body = fixture(tomorrow, missing={(57, "TWD")})
        stale = self.get()
        self.assertTrue(stale["stale"])
        self.assertEqual(stale["asOf"], first["asOf"])
        self.assertNotIn("2025-12-23", stale["rates"])
        self.assertEqual(self.cache_file().read_bytes(), saved)
        self.clock.return_value += 300
        self.body = fixture(tomorrow)
        fresh = self.get()
        self.assertFalse(fresh["stale"])
        self.assertEqual(fresh["asOf"], "2026-12-25")
        self.assertEqual(len(fresh["rates"]), 367)
        self.assertNotIn("2025-12-23", fresh["rates"])

    def test_fetch_crossing_utc_midnight_survives_restart(self):
        self.clock.return_value = NOW + 18 * 3600 - 1

        def across_midnight():
            self.clock.return_value += 2
            return httpx.Response(200, content=FULL)

        self.reply = across_midnight
        data = self.get()
        self.assertEqual(data["fetchedAt"], NOW + 18 * 3600 + 1)
        self.assertNotIn("2025-12-23", data["rates"])
        self.assertEqual(data["asOf"], "2026-12-24")
        self.restart()
        self.assertEqual(self.get(), data)
        self.assertEqual(len(self.sent), 1)

    def test_clock_rollback_cannot_serve_future_memory_snapshot(self):
        self.get()
        self.clock.return_value -= 86400
        self.body = b"[]"
        self.assertEqual(self.client.get("/v1/rates").status_code, 503)

    def test_old_cache_cannot_return_a_two_day_fragment(self):
        self.get()
        self.clock.return_value += 365 * 86400
        self.body = b"[]"
        self.assertEqual(self.client.get("/v1/rates").status_code, 503)

    def test_inaccessible_cache_does_not_require_database_or_disk_writes(self):
        self.get()
        cache = self.cache_file()
        cache.unlink()
        cache.mkdir()
        self.restart()
        fresh = self.get()
        self.assertFalse(fresh["stale"])
        self.assertEqual(self.get(), fresh)
        self.assertEqual(len(self.sent), 2)
        self.assertEqual(self.client.get("/healthz").status_code, 200)

    def test_bad_cache_cannot_serve_as_fallback_or_break_ledger(self):
        data = self.get()
        path = self.cache_file()
        self.body = b"[]"
        for raw in (b"\xff", b"[]", json.dumps(dict(data, fetchedAt=NOW + 1)).encode(),
                    json.dumps(dict(data, base="USD")).encode(), json.dumps(dict(data, rates={})).encode(),
                    json.dumps(data).replace('"0.005"', '"1e-3"', 1).encode()):
            path.write_bytes(raw)
            self.restart()
            self.assertEqual(self.client.get("/v1/rates").status_code, 503)
            self.assertEqual(self.client.get("/healthz").status_code, 200)

    def test_failed_atomic_replace_preserves_file_and_new_memory_cache(self):
        first = self.get()
        path = self.cache_file()
        saved = path.read_bytes()
        before = set(path.parent.iterdir())
        self.clock.return_value += 21600
        with patch("os.replace", side_effect=PermissionError):
            fresh = self.get()
        self.assertEqual(fresh, dict(first, fetchedAt=NOW + 21600))
        self.assertEqual(self.get(), fresh)
        self.assertEqual(len(self.sent), 2)
        self.assertEqual(path.read_bytes(), saved)
        self.assertEqual(set(path.parent.iterdir()), before)
        self.assertEqual(self.client.get("/healthz").status_code, 200)

    def test_concurrent_cold_requests_share_fetch_and_leave_sqlite_writer_free(self):
        entered = threading.Event()
        release = threading.Event()

        def slow():
            entered.set()
            self.assertTrue(release.wait(5))
            return httpx.Response(200, content=FULL)

        self.reply = slow
        with ThreadPoolExecutor(max_workers=6) as pool:
            jobs = [pool.submit(self.get) for _ in range(6)]
            try:
                self.assertTrue(entered.wait(5))
                with closing(sqlite3.connect(self.db, timeout=0)) as db:
                    db.execute("BEGIN IMMEDIATE")
            finally:
                release.set()
            for job in jobs:
                self.assertEqual(job.result()["rates"]["2026-12-24"], EXPECTED)
        self.assertEqual(len(self.sent), 1)
