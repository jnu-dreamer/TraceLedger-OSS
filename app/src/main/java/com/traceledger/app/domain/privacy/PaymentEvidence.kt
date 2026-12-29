package com.traceledger.app.domain.privacy

import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.parser.RawCaptureEvent

/** 在调用可选模型前筛掉普通聊天和非交易消息，返回时再按原文核对币种与金额。 */
object PaymentEvidence {
    private val noise = Regex("领(?:取)?[^，,。；;]{0,24}(?:红包|代金券)|验证码|动态码|校验码|密码|请勿泄露|优惠|满减|赠送|积分|额度|待支付|失败|未成功|贷款|还款日")
    private val signal = Regex("已支付|支付成功|付款|扣款|扣费|支出|消费|退款|入账|到账|收款|转入|转出|交易金额")
    private val balance = Regex("""(?:可用余额|余额|结余|剩余)[^。，,；;\n]*""")
    private const val unit = "人民币|CNY|RMB|[¥￥]|美元|USD|港币|HKD|欧元|EUR|英镑|GBP|日元|JPY"
    private const val number = """(?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d{1,2})?"""
    private val money = Regex(
        """($unit)\s*($number)(?![\d.])|(?<![\d.,])($number)\s*($unit|元)""",
        RegexOption.IGNORE_CASE
    )

    private fun currency(value: String) = when (val code = value.uppercase()) {
        "人民币", "RMB", "元", "¥", "￥" -> "CNY"
        "美元" -> "USD"
        "港币" -> "HKD"
        "欧元" -> "EUR"
        "英镑" -> "GBP"
        "日元" -> "JPY"
        else -> code
    }

    private fun amount(text: String): Pair<String, Long>? =
        money.findAll(balance.replace(text, "")).mapNotNull { match ->
            val (_, prefix, left, right, suffix) = match.groupValues
            val value = MoneyFormatter.parseYuanToCents(left.ifEmpty { right }) ?: return@mapNotNull null
            currency(prefix.ifEmpty { suffix }) to value
        }.distinct().singleOrNull()

    fun eligible(event: RawCaptureEvent): Boolean {
        val text = event.combinedText
        if (event.channel == CaptureChannel.NOTIFICATION) {
            when (event.sourcePackage) {
                "com.tencent.mm" -> if (event.title.trim() !in setOf("微信支付", "微信收款助手", "微信支付凭证")) return false
                "com.eg.android.AlipayGphone" -> if (!Regex("支付宝|支付成功|收款|交易提醒|到账通知").containsMatchIn(event.title)) return false
            }
        }
        return !noise.containsMatchIn(text) && signal.containsMatchIn(text) && amount(text) != null
    }

    fun matches(text: String, rawAmount: String, rawCurrency: String): Boolean {
        val value = MoneyFormatter.parseYuanToCents(rawAmount) ?: return false
        val code = currency(rawCurrency.trim().ifEmpty { "CNY" })
        return value > 0 && !noise.containsMatchIn(text) && amount(text) == (code to value)
    }
}
