package com.traceledger.app.ui

import com.traceledger.app.sync.LedgerSyncManager
import com.traceledger.app.data.local.CloudAccount
import com.traceledger.app.data.local.CloudStore
import com.traceledger.app.data.remote.*
import com.traceledger.app.domain.backup.LedgerBackupSerializer
import com.traceledger.app.domain.backup.PortableBackup
import com.traceledger.app.domain.repository.LedgerRepository
import java.io.InputStream
import java.security.GeneralSecurityException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** 界面无需持有访问令牌。导入的邀请仅在内存中用于预填，切换连接或登录后丢弃。 */
internal data class CloudState(
    val host: String = "",
    val pin: String? = null,
    val username: String = "",
    val syncRevision: Long? = null,
    val versions: List<CloudVersion> = emptyList(),
    val devices: List<CloudDevice> = emptyList(),
    val canForget: Boolean = false,
    val entry: CloudLink? = null,
    val busy: Boolean = false,
    val message: String = ""
)

/** 手动云备份操作串行化。下载只打开原有解密流程，最终覆盖仍由账本维护模块控制。 */
internal class CloudController(
    private val store: CloudStore,
    private val repository: LedgerRepository,
    private val scope: CoroutineScope,
    private val maintenance: LedgerMaintenance
) {
    private val state = MutableStateFlow(CloudState())
    val ui = state.asStateFlow()
    fun clearFormMessage() {
        if (!state.value.busy) state.value = state.value.copy(message = "")
    }
    private var account: CloudAccount? = null
    private var client: CloudApi? = null
    private val api get() = checkNotNull(client)
    private val session get() = checkNotNull(account?.session)

    init {
        work("无法读取本机凭据，请清除连接后重新导入。") {
            state.value = state.value.copy(canForget = true)
            val saved = store.read() ?: run {
                state.value = state.value.copy(canForget = false)
                return@work ""
            }
            val expired = saved.session?.let { it.expires <= System.currentTimeMillis() / 1000L } == true
            if (expired) replace(CloudAccount(saved.profile)) else bind(saved, CloudApi(saved.profile))
            if (expired) "登录已过期，请重新登录。" else ""
        }
    }

    private fun bind(next: CloudAccount?, connection: CloudApi?) {
        account = next
        client = connection
        state.value = CloudState(
            host = next?.profile?.host.orEmpty(), pin = connection?.fingerprint,
            username = next?.session?.username.orEmpty(),
            canForget = next != null, busy = true
        )
    }

    private fun replace(next: CloudAccount?, connection: CloudApi? = next?.let { CloudApi(it.profile) }) {
        store.save(next)
        bind(next, connection)
    }

    private fun work(failure: String, auth: AuthMode? = null, block: suspend () -> String) {
        if (state.value.busy) return
        state.value = state.value.copy(busy = true, message = "")
        scope.launch(Dispatchers.IO) {
            val message = try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: CloudFailure) {
                when (e.status) {
                    401 -> if (account?.session == null) "账号或登录密码不正确。" else {
                        runCatching { replace(CloudAccount(api.profile), api) }
                        "会话已过期或被撤销，请重新登录。"
                    }
                    403 -> auth?.forbidden ?: "服务器拒绝访问，请检查账号状态或权限。"
                    404 -> if (auth == AuthMode.RESET) "服务器暂不支持密码恢复。" else "记录已变更，请刷新。"
                    409 -> if (account?.session == null) "此账号已注册。" else "空间或版本数已满，请先清理旧备份。"
                    413 -> "备份超过 16 MiB，仍可导出到本机。"
                    422 -> if (auth == AuthMode.RESET) "请检查账号、恢复码和新密码格式。" else "请检查账号格式、密码长度和邀请码。"
                    429 -> "请求较多，请稍后重试。"
                    else -> failure
                }
            } catch (_: SSLException) {
                "无法验证服务器证书，已停止连接。"
            } catch (_: GeneralSecurityException) {
                "密钥或证书不可用，请检查日期和连接文件。"
            } catch (_: Exception) {
                failure
            }
            state.value = state.value.copy(busy = false, message = message)
        }
    }

    fun connect(open: () -> InputStream) = work("连接失败，请检查文件和网络。") {
        check(account?.session == null)
        val profile = open().use { Json.decodeFromString<CloudProfile>(it.bounded(16_384).decodeToString()) }
        val connection = CloudApi(profile)
        connection.health()
        replace(CloudAccount(profile), connection)
        "HTTPS 校验通过，请核对站点与证书后再登录。"
    }

    /** 外部链接不能覆盖登录或无法解密的凭据。先检查服务身份，成功后才保存连接。 */
    fun join(read: () -> String?) = work("连接未完成，请检查网络或重新导入邀请。") {
        if (account?.session != null) return@work "当前已登录，未更换账号或连接。"
        if (account == null && state.value.canForget) return@work "无法读取已有凭据，未更换连接。"
        val raw = read() ?: return@work "未识别到二维码，请换用清晰图片或粘贴邀请链接。"
        val target = parseCloudLink(raw, account?.profile)
            ?: return@work "链接无效。请使用默认站点或当前站点的完整邀请链接。"
        val connection = CloudApi(target.profile)
        connection.health()
        synchronized(store) {
            if (store.read() != account) return@work "本机登录状态已变化，未更换连接。"
            replace(CloudAccount(target.profile), connection)
        }
        state.value = state.value.copy(entry = target)
        if (target.invite == null) "HTTPS 校验通过，请使用网页账号登录。" else "已验证站点并填入邀请码，请核对后注册。"
    }

    fun authenticate(form: AuthForm) = work(
        if (form.mode == AuthMode.RESET) "重置未确认，请先尝试用新密码登录。" else "登录未完成。若刚注册，请尝试直接登录。",
        form.mode
    ) {
        check(account?.session == null)
        require(form.valid)
        // 默认站点在用户提交表单时才发起连接。损坏的已有配置不得自动覆盖。
        val target = client ?: run {
            check(!state.value.canForget && account == null)
            CloudApi(CloudProfile(DEFAULT_CLOUD_HOST)).also { it.health() }
        }
        if (form.mode == AuthMode.RESET) {
            target.resetPassword(form.name, form.recovery, form.password)
            if (client == null) replace(CloudAccount(target.profile), target)
            state.value = state.value.copy(entry = CloudLink(api.profile, null))
            return@work "登录密码已重置，所有设备已退出。请使用新密码登录。"
        }
        val login = target.authenticate(form.name, form.password, android.os.Build.MODEL.take(48).ifBlank { "Android" },
            form.invite.takeIf { form.mode == AuthMode.REGISTER })
        replace(CloudAccount(target.profile, login), target)
        refreshLists("已登录，列表暂未更新，请刷新。", "已登录")
    }

    fun issueRecoveryCode(show: (RecoveryCode) -> Unit) = work("生成未确认，旧码可能已失效，请重新生成。") {
        val result = try {
            api.recoveryCode(session)
        } catch (e: CloudFailure) {
            if (e.status == 404) return@work "服务器暂不支持生成恢复码。"
            throw e
        }
        withContext(Dispatchers.Main) { show(result) }
        "已生成新的单次恢复码，旧码已失效。"
    }

    private fun refreshLists(fallback: String, success: String): String {
        state.value = state.value.copy(syncRevision = null)
        return try {
            val revision = try {
                api.syncRevision(session)
            } catch (e: CloudFailure) {
                if (e.status == 401 || e.status == 403) throw e
                null
            } catch (_: Exception) { null }
            state.value = state.value.copy(syncRevision = revision)
            val versions = api.backups(session)
            val devices = api.devices(session)
            state.value = state.value.copy(versions = versions, devices = devices)
            success
        } catch (e: CloudFailure) {
            if (e.status == 401) throw e
            fallback
        } catch (_: Exception) {
            fallback
        }
    }

    fun refresh() = work("无法连接，请检查网络。") {
        if (account?.session == null) "" else refreshLists("列表未更新，请检查网络。", "已更新")
    }

    fun upload(password: String) = uploadWith { PortableBackup.encrypt(it, password) }

    fun uploadWithSync(manager: LedgerSyncManager) = uploadWith {
        manager.encryptBackup(checkNotNull(account), it)
    }

    private fun uploadWith(encrypt: suspend (String) -> String) = work("备份未确认，请检查同步状态或刷新版本列表。") {
        val data = repository.exportBackupPayload()
        LedgerBackupSerializer.validate(data)
        val envelope = encrypt(LedgerBackupSerializer.encodeJson(data))
        check(account == store.read())
        val version = api.upload(session, envelope.toByteArray())
        state.value = state.value.copy(versions = (listOf(version) + state.value.versions).distinctBy { it.id })
        "密文已上传，摘要校验通过。"
    }

    fun restore(version: CloudVersion, manager: LedgerSyncManager) = work("下载或完整性校验失败，本机账本未改变。") {
        val encrypted = api.download(session, version)
        val decoded = manager.openBackup(checkNotNull(account), encrypted)
        check(account == store.read())
        withContext(Dispatchers.Main) { maintenance.openCloud(encrypted, decoded) }
        if (decoded == null) "请输入这份备份的密码。" else "已解密预览，确认前不会更改本机账本。"
    }

    fun delete(version: CloudVersion) = work("未确认删除，请刷新列表。") {
        api.delete(session, version)
        state.value = state.value.copy(versions = state.value.versions - version)
        "已删除所选云端版本，本机账本保留。"
    }

    fun revoke(device: CloudDevice) = work("撤销失败，请刷新重试。") {
        check(!device.current)
        api.revoke(session, device)
        state.value = state.value.copy(devices = state.value.devices - device)
        "已撤销该设备的登录。"
    }

    fun logout() = work("未能注销远端会话。可离线清除连接，再从其他设备撤销。") {
        api.logout(session)
        replace(CloudAccount(api.profile), api)
        "已退出，本机账本保留。"
    }

    fun forget() = work("未能清除连接。") {
        replace(null)
        "已移除本机凭据，其他设备上的会话不受影响。"
    }
}
