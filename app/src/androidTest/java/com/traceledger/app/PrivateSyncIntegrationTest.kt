package com.traceledger.app

import android.content.ContextWrapper
import android.util.AtomicFile
import com.traceledger.app.data.local.CloudAccount
import com.traceledger.app.data.local.CloudStore
import com.traceledger.app.data.local.LocalRollback
import com.traceledger.app.sync.LedgerSyncManager
import java.io.File
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.traceledger.app.data.local.TraceLedgerDatabase
import com.traceledger.app.data.remote.CloudApi
import com.traceledger.app.data.remote.CloudFailure
import com.traceledger.app.data.remote.CloudProfile
import com.traceledger.app.data.remote.CloudSession
import com.traceledger.app.data.repository.RoomLedgerRepository
import com.traceledger.app.domain.backup.LedgerBackupSerializer
import com.traceledger.app.domain.backup.LedgerSync
import com.traceledger.app.domain.backup.PortableBackup
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.CaptureTrace
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import com.traceledger.app.sync.PushBody
import com.traceledger.app.sync.Receipt
import com.traceledger.app.sync.SyncAttempt
import com.traceledger.app.sync.SyncBatch
import com.traceledger.app.sync.SyncCursor
import com.traceledger.app.sync.SyncProtocol
import com.traceledger.app.sync.SyncTransport
import java.security.GeneralSecurityException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 仅限专用 QA 设备。两端各用独立内存库，不读取应用账本、登录状态或同步配置。 */
@RunWith(AndroidJUnit4::class)
class PrivateSyncIntegrationTest {
    private class Transport(private val api: CloudApi, private val session: CloudSession) : SyncTransport {
        var posts = 0
        var lastAfter = -1L
        lateinit var batch: SyncBatch

        override fun get(after: Long): SyncBatch {
            lastAfter = after
            batch = Json.decodeFromString<SyncBatch>(api.syncGet(session, after))
            return batch
        }

        override fun post(body: PushBody): Receipt {
            check(body.blob.startsWith(PortableBackup.HEADER))
            posts++
            return Json.decodeFromString<Receipt>(api.syncPost(session, Json.encodeToString(body)))
        }
    }

    private suspend fun <T> withLedger(block: suspend (RoomLedgerRepository) -> T): T {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TraceLedgerDatabase::class.java).build()
        try {
            val repo = RoomLedgerRepository(db)
            repo.ensureSeedData(false)
            return block(repo)
        } finally {
            db.close()
        }
    }

    private fun expectStatus(status: Int, request: () -> Unit) {
        try {
            request()
        } catch (e: CloudFailure) {
            if (e.status == status) return
            throw AssertionError("期望 HTTP $status，收到 HTTP ${e.status}")
        }
        throw AssertionError("期望 HTTP $status，请求却成功了")
    }

    // 网络、JSON 和数据库异常可能携带输入片段。只报告阶段和状态码，不输出原始异常。
    private inline fun <T> stage(label: String, action: () -> T): T = try {
        action()
    } catch (e: CloudFailure) {
        throw AssertionError("$label 失败，HTTP ${e.status}")
    } catch (e: Exception) {
        val line = e.stackTrace.firstOrNull { it.fileName == "PrivateSyncIntegrationTest.kt" }?.lineNumber
        val site = e.stackTrace.firstOrNull()?.let { it.className.substringAfterLast('.') + "." + it.methodName }
        val cause = e.cause?.javaClass?.simpleName.orEmpty()
        throw AssertionError("$label 失败，${e.javaClass.simpleName} $cause $site，用例行 $line")
    }

    /** 这个测试的会话、同步文件和 Room 都独立，禁止注册实际后台任务。 */
    private suspend fun checkBackupKey(api: CloudApi, a: CloudSession, b: CloudSession, head: SyncCursor, secret: String) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as TraceLedgerApplication
        val testId = "cloud-qa-" + UUID.randomUUID()
        val sandbox = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int) = app.getSharedPreferences(testId, mode)
        }
        val store = CloudStore(sandbox)
        val file = AtomicFile(File(app.cacheDir, testId))
        val db = Room.inMemoryDatabaseBuilder(app, TraceLedgerDatabase::class.java).build()
        try {
            val repo = RoomLedgerRepository(db)
            repo.restoreBackupPayload(head.ledger)
            val info = CloudAccount(api.profile, a)
            store.save(info)
            val manager = LedgerSyncManager(app, db, repo, store, file, null)
            check(api.syncRevision(a) == head.revision)
            if (!manager.runOnce(secret, requireExisting = true)) {
                throw AssertionError("核对同步基线失败：" + manager.ui.value.message)
            }
            if (manager.ui.value.review != null) throw AssertionError("还原后的账本出现分歧")
            check(manager.ui.value.enabled)
            val plain = LedgerSync.snapshot(head.ledger)
            val cipher = manager.encryptBackup(info, plain)
            // 模拟用户在预览页停留，超过隔离服务器的 5 秒 HTTP 空闲期限再上传。
            kotlinx.coroutines.delay(5500)
            val backup = api.upload(a, cipher.toByteArray())
            try {
                val downloaded = api.download(b, backup)
                check(manager.openBackup(info, downloaded) == plain)
                check(PortableBackup.decrypt(downloaded, secret) == plain)
                val other = PortableBackup.encrypt(plain, UUID.randomUUID().toString())
                check(manager.openBackup(info, other) == null)
                store.save(CloudAccount(api.profile, b))
                check(manager.openBackup(info, downloaded) == null)
                check(runCatching { manager.encryptBackup(info, plain) }.isFailure)
            } finally {
                api.delete(a, backup)
            }
        } finally {
            db.close()
            file.delete()
            app.deleteSharedPreferences(testId)
        }
    }

    /** 同时发生冲突和无冲突修改时，默认回滚与云端冲突副本必须能各自还原。 */
    private suspend fun checkConflictCopies(
        api: CloudApi, session: CloudSession, head: SyncCursor, secret: String
    ) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as TraceLedgerApplication
        val testId = "conflict-qa-" + UUID.randomUUID()
        val root = File(app.cacheDir, testId).also { check(it.mkdir()) }
        val sandbox = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int) = app.getSharedPreferences(testId, mode)
            override fun getNoBackupFilesDir() = root
        }
        val store = CloudStore(sandbox)
        val info = CloudAccount(api.profile, session)
        val db = Room.inMemoryDatabaseBuilder(app, TraceLedgerDatabase::class.java).build()
        try {
            val repo = RoomLedgerRepository(db)
            repo.restoreBackupPayload(head.ledger)
            store.save(info)
            val manager = LedgerSyncManager(app, db, repo, store, AtomicFile(File(root, "base")), null, sandbox)
            check(manager.runOnce(secret, requireExisting = true))
            check(!manager.hasConflictCopy())
            val rows = head.ledger.transactions.sortedBy { it.id }
            val local = head.ledger.copy(transactions = listOf(rows.first().copy(note = "本机改动"), rows.last()))
            val remote = head.ledger.copy(transactions = listOf(
                rows.first().copy(note = "云端改动"), rows.last().copy(note = "另一笔云端改动")
            ))
            repo.restoreBackupPayload(local)
            SyncProtocol(Transport(api, session), secret).publish(head, remote)
            check(manager.runOnce())
            val preview = checkNotNull(manager.ui.value.review)
            check(manager.runOnce(choice = false, preview = preview))
            val merged = repo.exportBackupPayload().transactions.sortedBy { it.id }
            check(merged.map { it.note } == listOf("本机改动", "另一笔云端改动"))
            val previous = LedgerBackupSerializer.decodeJson(LocalRollback(sandbox).read()).getOrThrow()
            check(LedgerSync.same(previous, local))
            check(manager.hasConflictCopy())
            val cloud = LedgerBackupSerializer.decodeJson(manager.readConflictCopy()).getOrThrow()
            check(LedgerSync.same(cloud, remote))
            store.save(info.copy(session = session.copy(username = "another_qa_user")))
            check(!manager.hasConflictCopy() && runCatching { manager.readConflictCopy() }.isFailure)
            store.save(null)
            check(!manager.hasConflictCopy())
            store.save(info)
            check(manager.hasConflictCopy())
        } finally {
            db.close()
            app.deleteSharedPreferences(testId)
            root.listFiles()?.forEach { it.delete() }
            root.delete()
        }
    }

    @Test fun privateSyncRoundTrip() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syncSmoke") == "yes")
        val file = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.resolve("cloud-qa.json")
        assumeTrue(file.isFile)

        val fixture = stage("校验 QA 夹具") {
            JSONObject(file.readText()).also {
                require(it.getString("username").matches(Regex("qa_[a-f0-9]{20}")))
                require(it.getString("invite").matches(Regex("[A-Za-z0-9_-]{27}")))
            }
        }
        val api = stage("验证私有站点") {
            val profile = Json.decodeFromString<CloudProfile>(fixture.getJSONObject("profile").toString())
            CloudApi(profile).also { it.health() }
        }
        val name = fixture.getString("username")
        val oldPassword = UUID.randomUUID().toString()
        val newPassword = UUID.randomUUID().toString()
        val syncPassword = UUID.randomUUID().toString()
        val sessions = mutableListOf<CloudSession>()
        fun signIn(device: String, password: String, invite: String? = null): CloudSession =
            api.authenticate(name, password, device, invite).also { sessions.add(it) }

        try {
            val a = stage("注册测试账号") { signIn("AndroidQA-A", oldPassword, fixture.getString("invite")) }
            stage("删除已使用的夹具") { check(file.delete()) }
            val b = stage("登录第二台设备") { signIn("AndroidQA-B", oldPassword) }
            stage("确认新账号无同步账本") { check(api.syncRevision(a) == 0L) }
            val head = stage("准备两个内存账本") {
                check(a.username == name && b.username == name && a.token != b.token)
                runBlocking {
                    withLedger { source ->
                        withLedger { target ->
                            exchange(source, target, Transport(api, a), Transport(api, b), syncPassword)
                        }
                    }
                }
            }
            stage("同步凭据备份、预览与跨会话隔离") {
                runBlocking { checkBackupKey(api, a, b, head, syncPassword) }
            }
            stage("轮换恢复码并重置登录密码") {
                val previous = api.recoveryCode(a)
                val current = api.recoveryCode(b)
                check(previous.code != current.code && current.expires > System.currentTimeMillis() / 1000)
                expectStatus(403) { api.resetPassword(name, previous.code, newPassword) }
                api.resetPassword(name, current.code, newPassword)
                expectStatus(403) { api.resetPassword(name, current.code, oldPassword) }
            }
            stage("检查全部旧会话和旧密码") {
                expectStatus(401) { api.syncGet(a, 0) }
                expectStatus(401) { api.syncGet(b, 0) }
                sessions.clear()
                expectStatus(401) { signIn("AndroidQA-A", oldPassword) }
            }
            val fresh = stage("使用新密码重新登录") {
                val session = signIn("AndroidQA-C", newPassword)
                check(session.username == name && api.devices(session).single().current)
                Transport(api, session)
            }
            stage("重登后用原同步口令重放完整历史") {
                val result = SyncProtocol(fresh, syncPassword).exchange(null, head.ledger) as SyncAttempt.Ready
                check(fresh.lastAfter == 0L && fresh.posts == 0)
                check(fresh.batch.entries.map { it.kind } == listOf("snapshot", "delta"))
                check(result.cursor.revision == 2L && LedgerSync.same(result.cursor.ledger, head.ledger))
                try {
                    PortableBackup.decrypt(fresh.batch.entries.first().blob, newPassword)
                    error("新登录密码不应解密旧快照")
                } catch (_: GeneralSecurityException) {
                    // 登录密码重置不改变独立的同步口令。
                }
            }
            stage("冲突合并后分别恢复两端副本") {
                runBlocking { checkConflictCopies(api, sessions.single(), head, syncPassword) }
            }
        } finally {
            sessions.forEach { session -> runCatching { api.logout(session) } }
        }
    }

    private suspend fun exchange(
        source: RoomLedgerRepository, target: RoomLedgerRepository,
        sender: Transport, receiver: Transport, syncPassword: String
    ): SyncCursor {
        val first = SyncProtocol(sender, syncPassword)
        val second = SyncProtocol(receiver, syncPassword)
        val lunch = Transaction(amountCents = 1250, type = TransactionType.EXPENSE, categoryId = 1,
            accountId = 1, merchant = "样例食堂", occurredAt = 1_750_000_000_000L,
            sourceChannel = CaptureChannel.NOTIFICATION)
        val v1 = stage("首次加密同步") {
            source.recordTransaction(lunch, CaptureTrace(0, 0, lunch.sourceChannel, "qa.sample",
                "样例午餐", lunch.occurredAt, "qa"))
            val local = source.exportBackupPayload()
            val cursor = (first.exchange(null, local) as SyncAttempt.Ready).cursor
            check(sender.batch.revision == 0L && sender.batch.entries.isEmpty() && sender.posts == 1)
            check(cursor.revision == 1L && LedgerSync.same(local, cursor.ledger))
            cursor
        }
        val baseline = stage("第二台设备解密并确认首次快照") {
            val review = second.exchange(null, target.exportBackupPayload()) as SyncAttempt.Review
            val snapshot = receiver.batch.entries.single()
            check(review.whole && receiver.lastAfter == 0L && receiver.posts == 0)
            check(review.remote.revision == 1L && LedgerSync.same(review.remote.ledger, v1.ledger))
            check(snapshot.kind == "snapshot" && snapshot.revision == 1L)
            check(snapshot.blob.startsWith(PortableBackup.HEADER) && lunch.merchant !in snapshot.blob)
            target.restoreBackupPayload(review.remoteChoice)
            check(LedgerSync.same(v1.ledger, target.exportBackupPayload()))
            review.remote
        }
        val v2 = stage("新增交易并上传增量") {
            source.recordTransaction(lunch.copy(amountCents = 200, categoryId = 3, merchant = "样例公交",
                occurredAt = lunch.occurredAt + 3_600_000, sourceChannel = CaptureChannel.MANUAL))
            val local = source.exportBackupPayload()
            val cursor = (first.exchange(v1, local) as SyncAttempt.Ready).cursor
            check(cursor.revision == 2L && sender.posts == 2 && LedgerSync.same(local, cursor.ledger))
            cursor
        }
        stage("拒绝过期基线的实际写入") {
            val stale = baseline.ledger.copy(transactions = listOf(baseline.ledger.transactions.single().copy(note = "样例修改")))
            expectStatus(409) { second.publish(baseline, stale) }
            check(receiver.posts == 1)
        }
        stage("仅拉取第 2 版并核对余额和来源") {
            val pulled = second.exchange(baseline, target.exportBackupPayload()) as SyncAttempt.Ready
            val delta = receiver.batch.entries.single()
            check(receiver.lastAfter == 1L && receiver.posts == 1 && pulled.cursor.revision == 2L)
            // Room 按交易时间倒序导出，增量重放保留插入顺序。
            check(LedgerSync.same(pulled.cursor.ledger, v2.ledger))
            check(delta.kind == "delta" && delta.revision == 2L && delta.blob.startsWith(PortableBackup.HEADER))
            val patch = Json.parseToJsonElement(PortableBackup.decrypt(delta.blob, syncPassword)).jsonObject
            check(patch.getValue("base").jsonPrimitive.long == 1L)
            val changed = patch.getValue("upserts").jsonObject.getValue("transactions").jsonArray.single().jsonObject
            check(changed.getValue("amountCents").jsonPrimitive.long == 200L)
            target.restoreBackupPayload(pulled.cursor.ledger)
            val restored = target.exportBackupPayload()
            check(LedgerSync.same(restored, source.exportBackupPayload()))
            check(restored.transactions.size == 2 && restored.accounts.single { it.id == 1L }.balanceCents == -1450L)
            check(restored.captureTraces.single().transactionId == restored.transactions.single { it.amountCents == 1250L }.id)
        }
        return v2
    }
}
