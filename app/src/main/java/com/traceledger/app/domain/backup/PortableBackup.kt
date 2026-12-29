package com.traceledger.app.domain.backup

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** 可在其他设备上用口令恢复。文件头版本固定盐、随机数和派生参数的含义。 */
object PortableBackup {
    const val HEADER = "TraceLedger-v1:"
    private val random = SecureRandom()

    private fun cipher(password: String, salt: ByteArray, iv: ByteArray, mode: Int): Cipher {
        require(password.isNotBlank()) { "请输入备份密码" }
        val spec = PBEKeySpec(password.toCharArray(), salt, 600_000, 256)
        val key = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            key.fill(0)
            updateAAD(HEADER.toByteArray())
        }
    }

    fun encrypt(json: String, password: String): String {
        require(password.trim().length >= 8) { "备份密码至少 8 位" }
        val salt = ByteArray(16).also(random::nextBytes)
        val iv = ByteArray(12).also(random::nextBytes)
        val data = cipher(password, salt, iv, Cipher.ENCRYPT_MODE).doFinal(json.toByteArray())
        return HEADER + Base64.getEncoder().encodeToString(salt + iv + data)
    }

    fun decrypt(text: String, password: String): String {
        require(text.startsWith(HEADER))
        val bytes = Base64.getDecoder().decode(text.removePrefix(HEADER))
        require(bytes.size > 44)
        val engine = cipher(password, bytes.copyOfRange(0, 16), bytes.copyOfRange(16, 28), Cipher.DECRYPT_MODE)
        return engine.doFinal(bytes, 28, bytes.size - 28).toString(Charsets.UTF_8)
    }
}
