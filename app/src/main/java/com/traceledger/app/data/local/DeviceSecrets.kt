package com.traceledger.app.data.local

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.traceledger.app.data.remote.sha256
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 每种用途独立的 Android Keystore 密钥。只有可移植备份使用用户密码。 */
internal object DeviceSecrets {
    @Synchronized
    private fun key(purpose: String): SecretKey {
        val alias = "traceledger.v1.$purpose"
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build()
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").apply { init(spec) }.generateKey()
    }

    fun encrypt(data: ByteArray, purpose: String): ByteArray {
        val engine = Cipher.getInstance("AES/GCM/NoPadding")
        engine.init(Cipher.ENCRYPT_MODE, key(purpose))
        check(engine.iv.size == 12)
        return engine.iv + engine.doFinal(data)
    }

    fun decrypt(data: ByteArray, purpose: String): ByteArray {
        require(data.size >= 28)
        val engine = Cipher.getInstance("AES/GCM/NoPadding")
        engine.init(Cipher.DECRYPT_MODE, key(purpose), GCMParameterSpec(128, data.copyOf(12)))
        return engine.doFinal(data, 12, data.size - 12)
    }
}

/** 本机回滚与云端冲突各保留最近一份，文件和设备密钥相互独立。 */
internal class LocalRollback private constructor(
    context: Context,
    name: String,
    private val purpose: String
) {
    constructor(context: Context) : this(context, "ledger-previous.enc", "rollback")

    private val file = AtomicFile(File(context.noBackupFilesDir, name))
    fun exists(): Boolean = file.baseFile.isFile

    companion object {
        /** 同一站点、同一账号重新登录仍能取回冲突副本。文件名不包含账号或会话令牌。 */
        fun forConflict(context: Context, account: CloudAccount): LocalRollback {
            val user = checkNotNull(account.session).username.lowercase()
            val scope = sha256((account.profile.host.lowercase() + "/" + user).toByteArray())
            return LocalRollback(context, "ledger-conflict-$scope.enc", "conflict.$scope")
        }
    }

    fun save(json: String) {
        val plain = json.toByteArray()
        val bytes = try { DeviceSecrets.encrypt(plain, purpose) } finally { plain.fill(0) }
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
        check(file.readFully().contentEquals(bytes)) { "安全副本未写入" }
    }

    /** 在写事务外完成加密、持久化与校验。单次同步持有管理器互斥锁，未提交的临时文件不参与恢复。 */
    fun prepareSync(json: String): PreparedCopy {
        check(purpose == "rollback")
        val staged = File(file.baseFile.parentFile, "ledger-sync-staged.enc")
        val plain = json.toByteArray()
        val bytes = try { DeviceSecrets.encrypt(plain, purpose) } finally { plain.fill(0) }
        try {
            staged.outputStream().use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            check(staged.readBytes().contentEquals(bytes)) { "安全副本未写入" }
            return PreparedCopy(staged, file.baseFile)
        } catch (error: Exception) {
            staged.delete()
            throw error
        }
    }

    class PreparedCopy(private val staged: File, private val destination: File) : java.io.Closeable {
        fun commit() = android.system.Os.rename(staged.path, destination.path)
        override fun close() { staged.delete() }
    }

    fun read(): String {
        val plain = DeviceSecrets.decrypt(file.readFully(), purpose)
        return try { plain.decodeToString() } finally { plain.fill(0) }
    }
}
