package com.traceledger.app.core.common

import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.parser.ParseResult
import com.traceledger.app.domain.parser.RawCaptureEvent
import com.traceledger.app.domain.parser.RuleBasedPaymentParser
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

/** 独立报价样本，模拟周末缺报、历史日与后来调整的价格。 */
class RateBookTest {
    private val now = Instant.parse("2026-05-18T07:00:00Z")
    private fun basket(usd: String) = RateBook.currencies.keys.joinToString(",", "{", "}") {
        val value = when (it) {
            "USD" -> usd
            "JPY" -> "0.051257"
            else -> "1.5"
        }
        "\"" + it + "\":\"" + value + "\""
    }
    private val json = """{"base":"CNY","source":"Frankfurter","asOf":"2026-05-18","fetchedAt":${now.epochSecond},
        "stale":false,"rates":{"2026-05-15":${basket("7.12")},"2026-05-18":${basket("6.80")}}}"""
    private val book = RateBook.parse(json, now, ZoneOffset.UTC)
    private val parser = RuleBasedPaymentParser(rates = book)
    private fun payment(text: String, daysAgo: Long = 0): ParseResult {
        val event = RawCaptureEvent(CaptureChannel.SMS, "sms", "交易提醒",
            "尾号4321信用卡消费$text", now.minusSeconds(daysAgo * 86400).toEpochMilli())
        return parser.parse(event)
    }

    @Test fun bookedAmountUsesPriorOrSameDayNeverFuture() {
        val friday = payment("19.99美元", 3) as ParseResult.Matched
        val sunday = payment("19.99 USD", 1) as ParseResult.Matched
        val monday = payment("USD 19.99") as ParseResult.Matched
        assertEquals(14233L, friday.draft.amountCents)
        assertEquals(friday.draft.amountCents, sunday.draft.amountCents)
        assertEquals(13593L, monday.draft.amountCents)
        assertTrue(sunday.draft.note.contains("2026-05-15"))
        assertTrue(sunday.draft.note.contains("7.12"))
        assertTrue(monday.draft.note.contains("Frankfurter"))
        assertTrue(monday.draft.note.contains("USD 19.99"))
        assertFalse(payment("USD19.99", 4) is ParseResult.Matched)
        assertFalse(payment("USD19.99", -4) is ParseResult.Matched)
    }

    @Test fun bankCnyOverridesRateAndBalanceIsNotAPayment() {
        val paid = payment("720日元，已冻结30.84人民币，可用额度2000元") as ParseResult.Matched
        assertEquals(3084L, paid.draft.amountCents)
        assertTrue(paid.draft.note.contains("720日元"))
        val actual = payment("720日元，余额2000元") as ParseResult.Matched
        assertEquals(3691L, actual.draft.amountCents)
    }

    @Test fun invalidBasketCannotReplaceTheWorkingPrices() {
        for (bad in listOf(
            json.replace("CNY", "USD"), json.replace("7.12", "0"), json.replace("6.80", "1e3"),
            json.replace("JPY", "XYZ"), json.replace("0.051257", "-1"),
            json.replace("Frankfurter", "another"), json.replace("2026-05-18", "2027-01-01"),
            json.replace("7.12", "0.0000000000001"), json.replace("6.80", "NaN")
        )) assertTrue(runCatching { RateBook.parse(bad, now) }.isFailure)
        assertEquals(680L, book.quote("美金", now.toEpochMilli())?.convert("1"))
        assertEquals(10, book.latest.size)
    }
}
