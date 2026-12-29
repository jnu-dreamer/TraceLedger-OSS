package com.traceledger.app.data.remote

import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** 使用内存替身重放断网、服务端缓存和并发更新，不向外发出请求。 */
class ExchangeRateStoreTest {
    private val event = Instant.parse("2026-05-18T11:20:00Z")
    private fun data(price: String) = """{"base":"CNY","source":"Frankfurter","asOf":"2026-05-18",
        "fetchedAt":${event.epochSecond},"stale":false,"rates":{"2026-05-18":{
        "USD":"$price","EUR":"7.45","JPY":"0.05","GBP":"8.3","HKD":"0.89",
        "TWD":"0.2","AUD":"4.8","CAD":"5.2","KRW":"0.005","SGD":"5.4"}}}"""

    @Test fun cachedQuoteSurvivesBadResponsesAndDisabledNetwork() = runBlocking {
        var writes = 0
        var calls = 0
        val store = ExchangeRateStore(
            enabled = false, readCache = { data("6.85") }, writeCache = { writes++ }, setEnabled = {},
            download = { calls++; if (calls == 1) throw IOException() else data("-1") }, clock = { event }
        )
        store.prepare()
        assertEquals(0, calls)
        assertEquals(685L, store.quote("美元", event.toEpochMilli())?.convert("1"))
        repeat(2) { store.prepare(manual = true) }
        assertEquals(2, calls)
        assertEquals(0, writes)
        assertTrue(store.ui.value.failed)
        assertEquals(685L, store.quote("美元", event.toEpochMilli())?.convert("1"))
        assertNull(store.quote("美元", event.plusSeconds(4 * 86400L).toEpochMilli()))
    }

    @Test fun coldCacheAndConcurrentCapturesShareOneDownload() = runBlocking {
        var calls = 0
        var cache: String? = null
        val store = ExchangeRateStore(
            enabled = true, readCache = { cache }, writeCache = { cache = it }, setEnabled = {},
            download = { calls++; data("7.1") }, clock = { event }
        )
        List(6) { async(Dispatchers.Default) { store.prepare() } }.awaitAll()
        assertEquals(1, calls)
        assertEquals(710L, store.quote("USD", event.toEpochMilli())?.convert("1"))
        assertEquals(data("7.1"), cache)
        assertFalse(store.ui.value.failed)
        assertFalse(store.ui.value.loading)
    }

    @Test fun failedRequestsBackOffAndExplicitRefreshRecovers() = runBlocking {
        var calls = 0
        val store = ExchangeRateStore(
            enabled = true, readCache = { null }, writeCache = {}, setEnabled = {},
            download = { if (++calls == 1) throw IOException() else data("7.00") }, clock = { event }
        )
        repeat(4) { store.prepare() }
        assertEquals(1, calls)
        assertNull(store.quote("USD", event.toEpochMilli()))
        store.prepare(manual = true)
        assertEquals(2, calls)
        assertEquals(700L, store.quote("美元", event.toEpochMilli())?.convert("1"))
    }
}
