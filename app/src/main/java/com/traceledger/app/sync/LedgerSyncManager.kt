package com.traceledger.app.sync

import android.app.Activity
import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.util.AtomicFile
import androidx.room.InvalidationTracker
import androidx.room.withTransaction
import com.traceledger.app.TraceLedgerApplication
import com.traceledger.app.data.local.*
import com.traceledger.app.data.remote.*
import com.traceledger.app.domain.backup.LedgerBackupSerializer
import com.traceledger.app.domain.backup.LedgerSync
import com.traceledger.app.domain.backup.PortableBackup
import com.traceledger.app.domain.repository.LedgerRepository
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
private class LocalSync(val owner: String, val password: String, val cursor: SyncCursor)

internal data class SyncStatus(
    val enabled: Boolean = false, val busy: Boolean = false, val revision: Long = 0L,
    val message: String = "", val review: SyncAttempt.Review? = null
)

/** 自动同步单独授权。同步口令与上次确认的数据只以设备密钥加密保存，退出登录即清除。 */
internal class LedgerSyncManager(
    private val app: Application,
    private val db: TraceLedgerDatabase,
    private val repository: LedgerRepository,
    private val store: CloudStore,
    private val file: AtomicFile = AtomicFile(File(app.noBackupFilesDir, "ledger-sync.enc")),
    private val scheduler: JobScheduler? = app.getSystemService(JobScheduler::class.java),
    private val rollbackContext: Context = app
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val status = MutableStateFlow(SyncStatus())
    val ui = status.asStateFlow()
    private var debounce: Job? = null
    private var pending: Pair<String, String>? = null
    private var visible = 0
    private val jobId = 870122
    private val changes = AtomicLong()
    private var confirmedGeneration = -1L
    private var confirmedOwner: String? = null
    private var client: CloudApi? = null
    @Volatile private var active = false

    fun start() {
        store.onSessionChange = { disable(silent = true) }
        db.invalidationTracker.addObserver(object : InvalidationTracker.Observer(
            "transactions","accounts","categories","budgets","merchant_category_rules","recurring_bills","capture_traces"
        ) {
            override fun onInvalidated(tables: Set<String>) {
                changes.incrementAndGet()
                changed()
            }
        })
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                visible++
                active = true
                changed()
            }
            override fun onActivityStopped(activity: Activity) { active = --visible > 0 }
            override fun onActivityCreated(activity: Activity, saved: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, out: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        scope.launch {
            mutex.withLock {
                try {
                    if (file.baseFile.exists()) {
                        val key = owner()
                        val saved = read(key)
                        status.value = SyncStatus(true, revision = saved.cursor.revision)
                        schedule()
                    }
                } catch (_: Exception) {
                    status.value = SyncStatus(message = "请重新登录并用同步密码连接。")
                }
            }
            runOnce()
            while (isActive) {
                delay(30_000L)
                if (active) runOnce()
            }
        }
    }

    private fun schedule() {
        runCatching {
            scheduler?.schedule(JobInfo.Builder(jobId, ComponentName(app, LedgerSyncJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true).setPeriodic(15 * 60_000L).build())
        }
    }

    @Synchronized private fun changed() {
        if (!status.value.enabled) return
        debounce?.cancel()
        debounce = scope.launch {
            delay(1800L)
            scope.launch { runOnce() }
        }
    }

    private fun owner(info: CloudAccount = checkNotNull(store.read())): String {
        val session = checkNotNull(info.session)
        return sha256((info.profile.host + "/" + session.username + "/" + session.token).toByteArray())
    }

    private fun read(key: String): LocalSync {
        val text = DeviceSecrets.decrypt(file.readFully(), "sync").decodeToString()
        return Json.decodeFromString<LocalSync>(text).also { check(it.owner == key) }
    }

    private fun write(key: String, password: String, cursor: SyncCursor) {
        val data = LocalSync(key, password, cursor)
        val encoded = DeviceSecrets.encrypt(Json.encodeToString(data).encodeToByteArray(), "sync")
        val out = file.startWrite()
        try {
            out.write(encoded)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    private fun clearConnection() {
        file.delete()
        scheduler?.cancel(jobId)
        pending = null
        confirmedOwner = null
        confirmedGeneration = -1L
        client = null
    }

    fun disable(silent: Boolean = false) {
        scope.launch {
            mutex.withLock {
                clearConnection()
                status.value = SyncStatus(message = if (silent) "" else "本机同步已关闭，云端数据与本机账本均保留。")
            }
        }
    }

    /** 仅在当前会话、绑定账号和已启用的同步基线一致时复用，本机界面不接触保存的口令。 */
    private suspend fun useSecret(info: CloudAccount, transform: (String) -> String): String = mutex.withLock {
        check(status.value.enabled && status.value.review == null)
        val key = owner(info)
        check(key == owner() && checkNotNull(info.session).expires > System.currentTimeMillis() / 1000L)
        transform(read(key).password).also { check(key == owner()) }
    }

    suspend fun encryptBackup(info: CloudAccount, json: String) =
        useSecret(info) { PortableBackup.encrypt(json, it) }

    suspend fun openBackup(info: CloudAccount, encoded: String): String? {
        if (!status.value.enabled || status.value.review != null) return null
        return try {
            useSecret(info) { PortableBackup.decrypt(encoded, it) }
        } catch (_: GeneralSecurityException) {
            null // 历史文件可能单独设置过密码，回到手动解锁。
        } catch (_: IllegalStateException) {
            null
        }
    }

    private fun activeAccount(): CloudAccount? =
        store.read()?.takeIf { (it.session?.expires ?: 0L) > System.currentTimeMillis() / 1000L }

    /** 仅为当前站点的登录账号展示可用副本；无副本时不增加设置入口。 */
    suspend fun hasConflictCopy(): Boolean = withContext(Dispatchers.IO) {
        val account = runCatching { activeAccount() }.getOrNull() ?: return@withContext false
        LocalRollback.forConflict(rollbackContext, account).exists()
    }

    /** 读取与写入串行，返回明文前再次核对用户会话。恢复仍需用户在预览中确认。 */
    suspend fun readConflictCopy(): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            val account = checkNotNull(activeAccount())
            LocalRollback.forConflict(rollbackContext, account).read().also {
                check(account == activeAccount())
            }
        }
    }

    fun startWith(password: String, requireExisting: Boolean = false) {
        if (password.trim().length < 8) return
        scope.launch { runOnce(password, requireExisting = requireExisting) }
    }

    fun now() { scope.launch { runOnce() } }
    fun choose(remote: Boolean, preview: SyncAttempt.Review) {
        scope.launch { runOnce(choice = remote, preview = preview) }
    }

    /** 每次只允许一个同步回合。网络请求在事务外，落库前重新核对会话及本机数据。 */
    suspend fun runOnce(
        password: String? = null, choice: Boolean? = null, preview: SyncAttempt.Review? = null,
        requireExisting: Boolean = false
    ): Boolean = mutex.withLock {
        val initial = status.value
        if (preview !== initial.review || (!initial.enabled && password == null && preview == null)) return@withLock true
        status.value = initial.copy(busy = true, message = "")
        try {
            val info = checkNotNull(store.read())
            val session = checkNotNull(info.session)
            if (session.expires <= System.currentTimeMillis() / 1000L) throw CloudFailure(401)
            val key = owner(info)
            val generation = changes.get()
            val api = client?.takeIf { it.profile == info.profile } ?: CloudApi(info.profile).also { client = it }
            // 仅在本进程已完成整轮核对时走快速路径。网络等待期间若有写入，仍重新导出账本。
            val fetched = if (initial.enabled && preview == null && generation == confirmedGeneration &&
                key == confirmedOwner && file.baseFile.exists()) {
                Json.decodeFromString<SyncBatch>(api.syncGet(session, initial.revision))
            } else null
            if (fetched != null && fetched.entries.isEmpty() && fetched.revision == initial.revision &&
                generation == changes.get() && owner() == key) {
                status.value = initial.copy(busy = false, message = "已同步 · 账本无变化")
                return@withLock true
            }
            val previous = if (initial.enabled) read(key) else null
            val secret = previous?.password ?: password ?: checkNotNull(pending?.takeIf { it.first == key }?.second)
            val engine = SyncProtocol(object : SyncTransport {
                override fun get(after: Long): SyncBatch =
                    fetched?.takeIf { after == initial.revision } ?: Json.decodeFromString(api.syncGet(session, after))
                override fun post(body: PushBody): Receipt {
                    check(owner() == key)
                    return Json.decodeFromString(api.syncPost(session, Json.encodeToString(body)))
                }
            }, secret)
            val local = repository.exportBackupPayload()
            val result = if (preview != null) {
                if (!LedgerSync.same(preview.current, local)) throw CloudFailure(409)
                val selected = if (choice == true) preview.remoteChoice else preview.localChoice
                if (choice != true && !LedgerSync.same(selected, preview.remote.ledger)) {
                    // 确认保留本机冲突项前，先保存远端旧值，便于找回被替换的账目。
                    check(owner() == key)
                    LocalRollback.forConflict(rollbackContext, info)
                        .save(LedgerBackupSerializer.encodeJson(preview.remote.ledger))
                }
                SyncAttempt.Ready(engine.publish(preview.remote, selected))
            } else engine.exchange(previous?.cursor, local, requireExisting)
            check(owner() == key)
            if (result is SyncAttempt.Review) {
                pending = key to secret
                status.value = initial.copy(busy = false, message = "同步已暂停，请核对两端的账本。", review = result)
                return@withLock true
            }
            val next = (result as SyncAttempt.Ready).cursor
            if (!LedgerSync.same(local, next.ledger)) {
                val rollback = LocalRollback(rollbackContext)
                rollback.prepareSync(LedgerBackupSerializer.encodeJson(local)).use { copy ->
                    db.withTransaction {
                        val actual = repository.exportBackupPayload()
                        if (!LedgerSync.same(local, actual)) throw CloudFailure(409)
                        check(owner() == key)
                        copy.commit()
                        repository.restoreBackupPayload(next.ledger)
                        check(LedgerSync.same(repository.exportBackupPayload(), next.ledger))
                        check(owner() == key)
                    }
                }
            }
            if (previous?.cursor?.revision != next.revision) write(key, secret, next)
            if (!initial.enabled) schedule()
            // 不能把提交后到达的用户修改当成本轮已经同步的变更。失效通知不区分写入方。
            confirmedGeneration = generation
            confirmedOwner = key
            pending = null
            status.value = SyncStatus(true, revision = next.revision, message = "已同步 · " + next.ledger.transactions.size + " 笔")
            true
        } catch (e: CancellationException) {
            status.value = initial
            throw e
        } catch (e: Exception) {
            val text = when (e) {
                is CloudFailure -> when (e.status) {
                    401, 403 -> "登录已失效或访问受限，请重新登录。"
                    404 -> "此服务器尚未启用同步。"
                    409 -> "账本已变化，请重新核对后同步。"
                    413 -> "同步数据超过容量上限，请先导出备份。"
                    429 -> "操作频繁，请稍后重试。"
                    else -> "本次同步未完成，请稍后重试。"
                }
                is GeneralSecurityException -> "同步密码不正确或密文已损坏。请核对原同步密码。"
                is IOException -> "网络或存储不可用，已开启的同步将自动重试。"
                else -> "同步数据无法核对，请检查登录状态和账本版本。"
            }
            if (preview != null) pending = null
            if (e is CloudFailure && (e.status == 401 || e.status == 403)) {
                clearConnection()
                status.value = SyncStatus(message = text)
                return@withLock true
            }
            status.value = initial.copy(message = text, busy = false, review = null)
            false
        }
    }
}

/** 系统根据电量和联网情况调度。前台变动由 Room 观察器发送，不依赖定时任务。 */
class LedgerSyncJob : JobService() {
    private var task: Job? = null
    override fun onStartJob(params: JobParameters): Boolean {
        task = CoroutineScope(Dispatchers.IO).launch {
            val ok = (application as TraceLedgerApplication).ledgerSync.runOnce()
            if (isActive) jobFinished(params, !ok)
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        task?.cancel()
        return true
    }
}
