package com.traceledger.app.data.remote

import java.net.URI
import kotlinx.serialization.Serializable

internal const val DEFAULT_CLOUD_HOST = "ledger.example.org"
/** 示例域名只能用于说明或解析测试，绝不向它提交设备信息、账户或汇率请求。 */
internal fun isConfiguredCloudHost(host: String): Boolean =
    host.isNotBlank() && host != "example.org" && !host.endsWith(".example.org")

private val usernamePattern = Regex("[A-Za-z0-9_]{3,32}")
private val invitePattern = Regex("[A-Za-z0-9_-]{27}")
private val recoveryPattern = Regex("[A-Za-z0-9_-]{32}")

internal fun validInvite(code: String) = invitePattern.matches(code)

internal enum class AuthMode(val forbidden: String) {
    LOGIN("账号已暂停，请联系管理员。"),
    REGISTER("邀请码无效、已使用或已过期。"),
    RESET("恢复码无效、已过期或已使用，或账号已暂停。请核对账号与恢复码。")
}

internal data class AuthForm(
    val mode: AuthMode = AuthMode.LOGIN,
    val name: String = "",
    val password: String = "",
    val confirmation: String = "",
    val invite: String = "",
    val recovery: String = ""
) {
    val nameValid get() = usernamePattern.matches(name)
    val passwordValid get() = password.codePointCount(0, password.length) in 12..128
    val inviteValid get() = validInvite(invite)
    val recoveryValid get() = recoveryPattern.matches(recovery)
    val valid get() = nameValid && passwordValid && when (mode) {
        AuthMode.LOGIN -> true
        AuthMode.REGISTER -> inviteValid && password == confirmation
        AuthMode.RESET -> recoveryValid && password == confirmation
    }
    fun switchTo(next: AuthMode) = AuthForm(next, name, invite = invite)
    override fun toString() = "AuthForm(***)"
}

internal class CloudLink(val profile: CloudProfile, val invite: String?)

/** 只认完整片段，不解码混淆字符，也不从链接导入地址或证书。 */
internal fun parseCloudLink(raw: String, configured: CloudProfile?): CloudLink? {
    if (raw.length > 512) return null
    val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
    if (uri.rawQuery != null || uri.rawUserInfo != null || uri.isOpaque) return null
    val host = when (uri.scheme?.lowercase()) {
        "traceledger" -> {
            if (uri.rawAuthority != "join" || uri.rawPath != "") return null
            DEFAULT_CLOUD_HOST
        }
        "https" -> {
            val domain = uri.host?.lowercase() ?: return null
            if (domain != DEFAULT_CLOUD_HOST && domain != configured?.host) return null
            if (uri.rawAuthority.lowercase() !in listOf(domain, "$domain:443")) return null
            if (uri.rawPath !in listOf("", "/") || uri.rawFragment == null) return null
            domain
        }
        else -> return null
    }
    val code = uri.rawFragment?.let {
        if (!it.startsWith("invite=")) return null
        it.removePrefix("invite=").takeIf(::validInvite) ?: return null
    }
    return CloudLink(configured?.takeIf { it.host == host } ?: CloudProfile(host), code)
}

@Serializable
internal class RecoveryCode(val code: String, val expires: Long) {
    init { require(recoveryPattern.matches(code) && expires in 1..253402300799L) }
}
