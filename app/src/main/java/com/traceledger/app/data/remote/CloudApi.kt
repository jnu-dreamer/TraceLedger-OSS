package com.traceledger.app.data.remote

import com.traceledger.app.domain.backup.PortableBackup
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.Proxy
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.CertificatePinner
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

private const val MAX_BACKUP = 16 * 1024 * 1024
private const val MAX_SYNC_RESPONSE = 34 * 1024 * 1024
private val identifier = Regex("[0-9a-f]{32}")

/** 私有连接文件只指定受信任的站点，不能包含账号、路径或访问令牌。 */
@Serializable
internal data class CloudProfile(val host: String, val address: String = "", val certificate: String = "") {
    init {
        val labels = host.split('.')
        require(host.length <= 253 && labels.size >= 2 && labels.last().matches(Regex("[a-z]{2,63}")))
        require(labels.all { it.matches(Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")) })
        if (address.isNotEmpty()) {
            val octets = address.split('.')
            require(certificate.isNotEmpty() && octets.size == 4)
            require(octets.all { it.toIntOrNull() in 0..255 && it.toInt().toString() == it })
        }
    }
}

@Serializable
internal data class CloudSession(val username: String, val token: String, val expires: Long) {
    override fun toString() = "CloudSession(***)"
}

@Serializable
internal data class CloudDevice(
    val id: String, val device: String, val created: Long, val expires: Long, val current: Boolean
) {
    init { require(identifier.matches(id)) }
}

/** 下载必须与列表中的大小、摘要和文件格式一致，随后还需通过本机 GCM 认证。 */
@Serializable
internal data class CloudVersion(val id: String, val created: Long, val sha256: String, val bytes: Int) {
    init {
        require(identifier.matches(id) && bytes in 1..MAX_BACKUP && sha256.matches(Regex("[0-9a-f]{64}")))
    }

    fun verified(data: ByteArray): String {
        require(bytes == data.size && sha256(data) == sha256)
        return requireEnvelope(data)
    }
}

@Serializable
private data class Health(val service: String, val api: Int, val advice: Boolean)

@Serializable
private data class ResetResult(val ok: Boolean)

internal class CloudFailure(val status: Int) : IOException()

internal fun sha256(data: ByteArray) = MessageDigest.getInstance("SHA-256")
    .digest(data).joinToString("") { "%02x".format(it) }

internal fun requireEnvelope(data: ByteArray): String {
    require(data.size in 1..MAX_BACKUP)
    val text = data.decodeToString()
    require(text.startsWith(PortableBackup.HEADER))
    require(Base64.getDecoder().decode(text.substring(PortableBackup.HEADER.length)).size > 44)
    return text
}

/** 限制解压后的实际响应体和外部文件大小。 */
internal fun InputStream.bounded(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = read(buffer)
        if (n < 0) return out.toByteArray()
        require(out.size() + n <= limit)
        out.write(buffer, 0, n)
    }
}

/** 同步 HTTPS 接口，仅从 IO 调度器调用。私有证书只对本连接生效，始终保留主机名校验。 */
internal class CloudApi @JvmOverloads constructor(val profile: CloudProfile, builder: OkHttpClient.Builder = OkHttpClient.Builder()) {
    private val certificate = profile.certificate.takeIf { it.isNotEmpty() }?.let {
        val bytes = Base64.getDecoder().decode(it)
        (CertificateFactory.getInstance("X.509").generateCertificate(bytes.inputStream()) as X509Certificate)
            .apply {
                require(encoded.contentEquals(bytes) && basicConstraints < 0)
                checkValidity()
            }
    }
    val fingerprint = certificate?.let { sha256(it.encoded) }
    private val client = builder.apply {
        followRedirects(false)
        followSslRedirects(false)
        retryOnConnectionFailure(false)
        // 账本加解密可能超过服务端的空闲连接期限。短期复用连续请求，避免向失效连接写入，禁止自动重发。
        connectionPool(ConnectionPool(2, 3, TimeUnit.SECONDS))
        connectTimeout(10, TimeUnit.SECONDS)
        readTimeout(35, TimeUnit.SECONDS)
        writeTimeout(35, TimeUnit.SECONDS)
        callTimeout(60, TimeUnit.SECONDS)
        if (profile.address.isNotEmpty()) {
            proxy(Proxy.NO_PROXY)
            val address = InetAddress.getByAddress(profile.address.split('.').map { it.toInt().toByte() }.toByteArray())
            dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    require(hostname == profile.host)
                    return listOf(address)
                }
            })
        }
        certificate?.let { cert ->
            val trust = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                setCertificateEntry("server", cert)
            }
            val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            factory.init(trust)
            val manager = factory.trustManagers.single() as X509TrustManager
            val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }
            sslSocketFactory(tls.socketFactory, manager)
            certificatePinner(CertificatePinner.Builder().add(profile.host, CertificatePinner.pin(cert)).build())
        }
    }.build()

    private fun request(
        path: String, session: CloudSession? = null, method: String = "GET",
        body: RequestBody? = null, limit: Int = 256 * 1024
    ): ByteArray {
        if (!isConfiguredCloudHost(profile.host)) throw IOException("请先导入自托管站点配置")
        certificate?.checkValidity()
        val req = Request.Builder().url("https://${profile.host}/$path").method(method, body)
        session?.let { req.header("Authorization", "Bearer ${it.token}") }
        return client.newCall(req.build()).execute().use {
            if (!it.isSuccessful) throw CloudFailure(it.code)
            // 限制解压后的实际字节数，用 Okio 分段缓存避免大响应反复扩容和复制。
            val source = it.body?.source() ?: return@use byteArrayOf()
            require(!source.request(limit.toLong() + 1))
            source.readByteArray()
        }
    }

    private fun jsonBody(fields: Map<String, String>) =
        Json.encodeToString(fields).toRequestBody("application/json".toMediaType())

    fun health(): Boolean {
        val health = Json.decodeFromString<Health>(request("healthz").decodeToString())
        require(health.service == "TraceLedger" && health.api == 1)
        return health.advice
    }

    fun authenticate(name: String, password: String, device: String, invite: String?): CloudSession {
        val fields = mutableMapOf("username" to name, "password" to password, "device" to device)
        if (invite != null) {
            require(validInvite(invite))
            fields["invite"] = invite
        }
        val path = if (invite == null) "v1/login" else "v1/register"
        return Json.decodeFromString(request(path, method = "POST", body = jsonBody(fields)).decodeToString())
    }

    fun recoveryCode(s: CloudSession): RecoveryCode = Json.decodeFromString(
        request("v1/recovery-code", s, "POST", byteArrayOf().toRequestBody()).decodeToString()
    )

    fun resetPassword(username: String, code: String, password: String) {
        val body = jsonBody(mapOf("username" to username, "code" to code, "password" to password))
        val data = request("v1/reset-password", method = "POST", body = body)
        check(Json.decodeFromString<ResetResult>(data.decodeToString()).ok)
    }

    @Serializable
    private data class SyncHead(val revision: Long)

    /** 仅探测当前账号是否已有同步账本，不下载完整密文。 */
    internal fun syncRevision(s: CloudSession): Long {
        val bytes = request("v1/sync?head=1", s, limit = 1024)
        return Json.decodeFromString<SyncHead>(bytes.decodeToString()).revision.also { require(it >= 0) }
    }

    internal fun syncGet(s: CloudSession, after: Long): String {
        require(after >= 0)
        return request("v1/sync?after=$after", s, limit = MAX_SYNC_RESPONSE)
            .decodeToString(throwOnInvalidSequence = true)
    }

    internal fun syncPost(s: CloudSession, json: String): String {
        val bytes = json.encodeToByteArray()
        if (bytes.size > MAX_BACKUP + 1024) throw CloudFailure(413)
        val body = bytes.toRequestBody("application/json".toMediaType())
        return request("v1/sync", s, "POST", body, MAX_SYNC_RESPONSE)
            .decodeToString(throwOnInvalidSequence = true)
    }

    fun backups(s: CloudSession): List<CloudVersion> = Json.decodeFromString(request("v1/backups", s).decodeToString())
    fun devices(s: CloudSession): List<CloudDevice> = Json.decodeFromString(request("v1/devices", s).decodeToString())
    fun revoke(s: CloudSession, d: CloudDevice) { request("v1/devices/${d.id}", s, "DELETE") }
    fun logout(s: CloudSession) { request("v1/logout", s, "POST", byteArrayOf().toRequestBody()) }
    fun delete(s: CloudSession, v: CloudVersion) { request("v1/backups/${v.id}", s, "DELETE") }

    fun upload(s: CloudSession, data: ByteArray): CloudVersion {
        if (data.size > MAX_BACKUP) throw CloudFailure(413)
        requireEnvelope(data)
        val body = data.toRequestBody("application/octet-stream".toMediaType())
        val version = Json.decodeFromString<CloudVersion>(request("v1/backups", s, "POST", body).decodeToString())
        require(version.bytes == data.size && version.sha256 == sha256(data))
        return version
    }

    fun download(s: CloudSession, v: CloudVersion): String =
        v.verified(request("v1/backups/${v.id}", s, limit = v.bytes))

    /** 仅供 PrivacyGuardedAiClient 使用，客户端不提供任意上游地址。 */
    fun advice(s: CloudSession, sanitized: String): String {
        val data = request("v1/advice", s, "POST", jsonBody(mapOf("question" to sanitized)))
        return Json.decodeFromString<Map<String, String>>(data.decodeToString()).getValue("answer")
    }
}
