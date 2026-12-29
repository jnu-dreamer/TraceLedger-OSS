package com.traceledger.app.data.remote

import android.content.Context
import android.util.AtomicFile
import com.traceledger.app.core.common.RateBook
import com.traceledger.app.core.common.RateLookup
import java.io.File
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** 汇率是公开辅助数据，不读写 Room 流水，也不使用用户的云端会话。 */
internal data class ExchangeRateState(
    val automatic: Boolean,
    val book: RateBook? = null,
    val loading: Boolean = false,
    val failed: Boolean = false
)

/** 复用按日缓存。只请求固定币种篮子，不将短信、金额、交易日或账号交给报价方。 */
internal class ExchangeRateStore(
    enabled: Boolean,
    private val readCache: () -> String?,
    private val writeCache: (String) -> Unit,
    private val setEnabled: (Boolean) -> Unit,
    private val download: () -> String,
    private val clock: () -> Instant = Instant::now
) : RateLookup {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val state = MutableStateFlow(ExchangeRateState(automatic = enabled))
    val ui = state.asStateFlow()
    private var restored = false
    private var nextTry = 0L

    override fun quote(currency: String, timestamp: Long) = state.value.book?.quote(currency, timestamp)

    fun setAutomatic(enabled: Boolean) {
        setEnabled(enabled)
        state.update { it.copy(automatic = enabled) }
        if (enabled) refresh()
    }

    fun refresh(manual: Boolean = false) {
        scope.launch { prepare(manual) }
    }

    /** 启动后首笔外币可等待一次初始化。已有可用历史时不让识别等待网络。 */
    suspend fun prepareForCapture() {
        if (state.value.book == null) prepare() else refresh()
    }

    /** 先恢复磁盘历史。自动更新最多每六小时一次，失败后十分钟内不再触发自动重试。 */
    suspend fun prepare(manual: Boolean = false) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val now = clock()
            if (!restored) {
                val disk = runCatching { readCache()?.let { RateBook.parse(it, now) } }.getOrNull()
                state.update { it.copy(book = disk) }
                restored = true
            }
            val old = state.value.book
            val recent = old != null && !old.stale && now.epochSecond - old.fetchedAt < 6 * 3600
            if (!manual && (!state.value.automatic || now.epochSecond < nextTry || recent)) return@withLock
            nextTry = now.epochSecond + 600
            state.update { it.copy(loading = true, failed = false) }
            try {
                val raw = download()
                val remote = RateBook.parse(raw, clock())
                require(old == null || remote.asOf >= old.asOf && remote.fetchedAt >= old.fetchedAt)
                if (!remote.stale || old == null || remote.fetchedAt > old.fetchedAt) writeCache(raw)
                state.update { it.copy(book = remote, failed = remote.stale) }
                if (!remote.stale) nextTry = now.epochSecond + 6 * 3600
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                state.update { it.copy(failed = true) }
            } finally {
                state.update { it.copy(loading = false) }
            }
        }
        Unit
    }

    companion object {
        private const val MAX_BYTES = 384 * 1024

        fun create(context: Context): ExchangeRateStore {
            val prefs = context.getSharedPreferences("public_reference_rates", Context.MODE_PRIVATE)
            val cache = AtomicFile(File(context.noBackupFilesDir, "reference-rates.json"))
            val client by lazy {
                OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                    .retryOnConnectionFailure(false).callTimeout(7, TimeUnit.SECONDS)
                    .connectTimeout(4, TimeUnit.SECONDS).build()
            }
            return ExchangeRateStore(
                enabled = isConfiguredCloudHost(DEFAULT_CLOUD_HOST) && prefs.getBoolean("automatic", true),
                readCache = {
                    cache.openRead().use { it.bounded(MAX_BYTES).decodeToString() }
                },
                writeCache = { raw ->
                    val out = cache.startWrite()
                    try {
                        out.write(raw.encodeToByteArray())
                        cache.finishWrite(out)
                    } catch (error: Exception) {
                        cache.failWrite(out)
                        throw error
                    }
                },
                setEnabled = { prefs.edit().putBoolean("automatic", it).apply() },
                download = {
                    check(isConfiguredCloudHost(DEFAULT_CLOUD_HOST))
                    val req = Request.Builder().url("https://$DEFAULT_CLOUD_HOST/v1/rates").build()
                    client.newCall(req).execute().use { response ->
                        check(response.isSuccessful)
                        checkNotNull(response.body).byteStream().use { it.bounded(MAX_BYTES).decodeToString() }
                    }
                }
            )
        }
    }
}
