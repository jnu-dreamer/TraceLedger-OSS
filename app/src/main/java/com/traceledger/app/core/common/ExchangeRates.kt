package com.traceledger.app.core.common

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 一单位外币折合人民币元。日期与单价一起保存到交易备注，已入账金额永不跟随新报价重算。 */
data class CurrencyQuote(val code: String, val day: LocalDate, val cnyPerUnit: BigDecimal) {
    fun convert(raw: String): Long? = MoneyFormatter.convertCurrencyToCents(raw, code, cnyPerUnit)

    fun note(original: String): String =
        "原币 $original · Frankfurter $day 参考汇率 1 $code ≈ ¥${cnyPerUnit.stripTrailingZeros().toPlainString()}"
}

/** 解析器只读本机价目，不能在解析短信期间逐笔联网。 */
fun interface RateLookup {
    fun quote(currency: String, timestamp: Long): CurrencyQuote?

    companion object {
        val EMPTY = RateLookup { _, _ -> null }
    }
}

@Serializable
private data class RateFeed(
    val source: String,
    val base: String,
    val asOf: String,
    val fetchedAt: Long,
    val stale: Boolean,
    val rates: Map<String, Map<String, String>>
)

/** 以交易发生地的设备日历日匹配参考价；缺报价只向过去找三天，禁止用未来报价去补历史账。 */
internal class RateBook private constructor(
    val asOf: LocalDate,
    val fetchedAt: Long,
    val stale: Boolean,
    private val days: Map<LocalDate, Map<String, BigDecimal>>,
    private val zone: ZoneId
) : RateLookup {
    val firstDay: LocalDate = days.keys.min()
    val latest: Map<String, BigDecimal> get() = days.getValue(asOf)

    override fun quote(currency: String, timestamp: Long): CurrencyQuote? {
        val code = MoneyFormatter.currencyCode(currency) ?: return null
        val day = Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate()
        for (offset in 0L..3L) {
            val date = day.minusDays(offset)
            val rate = days[date]?.get(code) ?: continue
            return CurrencyQuote(code, date, rate)
        }
        return null
    }

    companion object {
        val currencies = linkedMapOf(
            "USD" to "美元", "EUR" to "欧元", "JPY" to "日元", "HKD" to "港元", "GBP" to "英镑",
            "KRW" to "韩元", "TWD" to "新台币", "AUD" to "澳元", "CAD" to "加元", "SGD" to "新加坡元"
        )
        private val decimal = Regex("""(?:0|[1-9]\d{0,3})(?:\.\d{1,12})?""")

        /** 校验站点、币种篮子、基准币、日期和定点数，不用残缺响应覆盖完整缓存。 */
        fun parse(text: String, now: Instant, zone: ZoneId = ZoneId.systemDefault()): RateBook {
            val feed = Json.decodeFromString<RateFeed>(text)
            require(feed.source == "Frankfurter" && feed.base == "CNY")
            require(feed.fetchedAt in 1..now.epochSecond + 300)
            val last = LocalDate.parse(feed.asOf)
            val fetched = Instant.ofEpochSecond(feed.fetchedAt).atZone(ZoneOffset.UTC).toLocalDate()
            require(!last.isAfter(fetched) && feed.rates.size in 1..370)
            val days = feed.rates.mapKeys { (date, _) ->
                LocalDate.parse(date).also { require(it in last.minusDays(370)..last) }
            }.mapValues { (_, basket) ->
                require(basket.keys == currencies.keys)
                basket.mapValues { (_, raw) ->
                    require(decimal.matches(raw))
                    BigDecimal(raw).also { require(it.signum() > 0) }
                }
            }
            require(last in days)
            return RateBook(last, feed.fetchedAt, feed.stale, days, zone)
        }
    }
}
