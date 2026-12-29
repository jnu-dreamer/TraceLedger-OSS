package com.traceledger.app.domain.privacy

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI

/** 模型配置与实际请求共用校验。在字节流上限制大小，兼容未提供长度的响应。 */
object ModelGuard {
    fun accepts(address: String): Boolean = runCatching {
        val uri = URI(address.trim())
        uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() &&
            uri.userInfo == null && uri.query == null && uri.fragment == null &&
            (uri.port == -1 || uri.port in 1..65535)
    }.getOrDefault(false)

    fun read(input: InputStream, limit: Int = 256 * 1024): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer, 0, minOf(buffer.size, limit - output.size() + 1))
            if (n == -1) break
            require(n > 0 && output.size() + n <= limit) { "模型返回内容过长或读取失败" }
            output.write(buffer, 0, n)
        }
        return output.toString("UTF-8")
    }
}
