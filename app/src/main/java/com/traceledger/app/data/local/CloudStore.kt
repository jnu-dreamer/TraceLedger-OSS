package com.traceledger.app.data.local

import android.content.Context
import com.traceledger.app.data.remote.CloudApi
import com.traceledger.app.data.remote.CloudProfile
import com.traceledger.app.data.remote.CloudSession
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class CloudAccount(
    val profile: CloudProfile,
    val session: CloudSession? = null,
    val advice: Boolean = false
)

/** 仅保存加密连接配置与会话。登录密码、邀请码和备份密码均不落盘。 */
class CloudStore(context: Context) {
    @Volatile internal var onSessionChange: (() -> Unit)? = null
    private val prefs = context.getSharedPreferences("traceledger_cloud", Context.MODE_PRIVATE)

    @Synchronized
    internal fun read(): CloudAccount? {
        val encrypted = prefs.getString("account", null) ?: return null
        val plain = DeviceSecrets.decrypt(Base64.getDecoder().decode(encrypted), "cloud")
        return Json.decodeFromString<CloudAccount>(plain.decodeToString())
    }

    @Synchronized
    internal fun save(account: CloudAccount?) {
        val changed = runCatching { read()?.session?.token != account?.session?.token }.getOrDefault(true)
        val value = account?.let {
            val encrypted = DeviceSecrets.encrypt(Json.encodeToString(it).toByteArray(), "cloud")
            Base64.getEncoder().encodeToString(encrypted)
        }
        check(prefs.edit().putString("account", value).commit())
        if (changed) onSessionChange?.invoke()
    }

    /** 绑定同一次登录与用户明确开启的开关，切换账号后不复用旧授权。 */
    internal fun advisor(): ((String) -> String)? {
        val account = read() ?: return null
        val session = account.session ?: return null
        if (!account.advice) return null
        return { sanitized ->
            check(account == read() && session.expires > System.currentTimeMillis() / 1000L)
            CloudApi(account.profile).advice(session, sanitized)
        }
    }
}
