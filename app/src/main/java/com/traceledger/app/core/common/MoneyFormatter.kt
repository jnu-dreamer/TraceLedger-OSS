package com.traceledger.app.core.common

import com.traceledger.app.domain.model.TransactionType
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs

/**
 * 金融金额定点解析与格式化工具。
 *
 * 工程铁律：
 * - 严禁使用 Float / Double 进行金额解析、存储或加减计算，彻底杜绝如 19.90 * 100 = 1989.9999 的精度误差。
 * - 全系统领域层与数据库统一采用 Long（单位：分）。
 */
object MoneyFormatter {

    /**
     * 将用户输入的元字符串（如 "18.5"、"1,234.50"、"0.05"）精确解析为「分」。
     * 采用纯字符串定点拆分，时间复杂度 O(L)，L 为字符串长度。
     *
     * @return 解析成功返回非负或有符号分值；非法格式返回 null。
     */
    fun parseYuanToCents(raw: String): Long? {
        val cleaned = raw.trim()
            .replace(",", "")
            .replace("¥", "")
            .replace("￥", "")
            .trim()
        if (cleaned.isEmpty()) return null

        val negative = cleaned.startsWith("-")
        val unsigned = if (negative || cleaned.startsWith("+")) cleaned.substring(1) else cleaned
        if (unsigned.isEmpty()) return null

        val parts = unsigned.split(".")
        if (parts.size > 2) return null

        val integerPartStr = parts[0].ifEmpty { "0" }
        val fractionPartStr = if (parts.size == 2) parts[1] else ""

        if (!integerPartStr.all { it.isDigit() } || !fractionPartStr.all { it.isDigit() }) {
            return null
        }
        // 超过两位小数拒绝（防止隐式截断导致账目不平）
        if (fractionPartStr.length > 2) return null

        val yuan = integerPartStr.toLongOrNull() ?: return null
        val centsFraction = when (fractionPartStr.length) {
            0 -> 0L
            1 -> (fractionPartStr[0] - '0') * 10L
            2 -> fractionPartStr.toLong()
            else -> return null
        }

        // 防溢出校验：最大支持约 900 万亿元（Long.MAX_VALUE / 100）
        if (yuan > (Long.MAX_VALUE - centsFraction) / 100L) return null

        val total = yuan * 100L + centsFraction
        return if (negative) -total else total
    }

    /**
     * 拆分为整数部分（带千分位逗号）与两位小数部分（不含小数点），
     * 专用于首页 DisplayAmount 的大整数 + 小小数基线对齐排版。
     */
    fun splitFormattedParts(cents: Long): Pair<String, String> {
        val absCents = abs(cents)
        val yuan = absCents / 100L
        val rem = absCents % 100L
        val intStr = formatWithCommas(yuan)
        val fracStr = rem.toString().padStart(2, '0')
        return intStr to fracStr
    }

    /**
     * 格式化为标准无符号金额字符串（如 "1,738.50"）。
     */
    fun formatUnsigned(cents: Long): String {
        val (intStr, fracStr) = splitFormattedParts(cents)
        return "$intStr.$fracStr"
    }

    /**
     * 格式化为带正负号金额字符串（支出 "-18.50"，收入 "+350.00"，转账 "100.00"）。
     */
    fun formatSigned(cents: Long, showPlusForPositive: Boolean = true): String {
        val body = formatUnsigned(cents)
        return when {
            cents < 0L -> "-$body"
            cents > 0L && showPlusForPositive -> "+$body"
            else -> body
        }
    }

    /** 统一账单方向。零元交易不展示正负号，遮罩下只按类型显示方向，不泄露实付是否为零。 */
    fun flow(cents: Long, type: TransactionType, withSymbol: Boolean = false, masked: Boolean = false): String {
        val sign = if (!masked && cents == 0L) "" else when (type) {
            TransactionType.EXPENSE -> "-"
            TransactionType.INCOME, TransactionType.REFUND -> "+"
            TransactionType.TRANSFER -> ""
        }
        return sign + (if (withSymbol) "¥" else "") + (if (masked) "****" else formatUnsigned(cents))
    }

    private fun formatWithCommas(value: Long): String {
        val s = value.toString()
        if (s.length <= 3) return s
        val sb = StringBuilder(s.length + s.length / 3)
        val firstGroup = s.length % 3
        for (i in s.indices) {
            if (i > 0 && (i - firstGroup) % 3 == 0) {
                sb.append(',')
            }
            sb.append(s[i])
        }
        return sb.toString()
    }

    // 只维护币种别名。所有外币牌价均来自带日期的参考汇率表。
    private val codes = mapOf(
        "元" to "CNY", "人民币" to "CNY", "RMB" to "CNY", "CNY" to "CNY", "¥" to "CNY", "￥" to "CNY",
        "美元" to "USD", "美金" to "USD", "日元" to "JPY", "港币" to "HKD", "港元" to "HKD",
        "欧元" to "EUR", "英镑" to "GBP", "韩元" to "KRW", "新台币" to "TWD", "澳元" to "AUD",
        "加元" to "CAD", "新币" to "SGD", "新加坡元" to "SGD"
    )

    fun currencyCode(currency: String): String? {
        val key = currency.trim().uppercase()
        return codes[key] ?: key.takeIf { it in RateBook.currencies }
    }

    fun isSupportedCurrency(currency: String): Boolean = currencyCode(currency) != null

    /** 只在最后一步按分四舍五入。未提供参考价、币种未知或金额越界均拒绝折算。 */
    fun convertCurrencyToCents(rawAmount: String, currency: String, cnyPerUnit: BigDecimal? = null): Long? {
        val code = currencyCode(currency) ?: return null
        val rate = if (code == "CNY") BigDecimal.ONE else cnyPerUnit ?: return null
        if (rate.signum() <= 0 || rate.scale() !in 0..12 || rate >= BigDecimal("10000")) return null
        val amount = rawAmount.trim().removePrefix("¥").removePrefix("￥").trim()
        if (!FOREIGN_NUMBER.matches(amount)) return null
        val units = parseYuanToCents(amount) ?: return null
        return runCatching {
            BigDecimal.valueOf(units).multiply(rate).setScale(0, RoundingMode.HALF_UP).longValueExact()
        }.getOrNull()
    }

    private val FOREIGN_NUMBER = Regex("""(?:[0-9]{1,17}|[0-9]{1,3}(?:,[0-9]{3}){1,5})(?:\.[0-9]{1,2})?""")
}
