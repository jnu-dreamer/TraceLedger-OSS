package com.traceledger.app.domain.parser

import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.domain.model.CaptureChannel
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

/** 汇率缺失不能按人民币原值、预设价格或账户余额入账。 */
class ForeignPaymentTest {
    private val stamp = Instant.parse("2024-09-04T03:16:42Z").toEpochMilli()
    private fun sms(text: String) = RawCaptureEvent(
        CaptureChannel.SMS, "sms", "银行交易", "尾号5729信用卡消费$text", stamp
    )

    @Test fun noFixedExchangeRateWhenOffline() {
        assertNull(MoneyFormatter.convertCurrencyToCents("34.87", "USD"))
        assertFalse(RuleBasedPaymentParser().parse(sms("34.87美元")) is ParseResult.Matched)
    }

    @Test fun neverPassForeignValueOffAsYuan() {
        val event = RawCaptureEvent(CaptureChannel.NOTIFICATION,
            "com.eg.android.AlipayGphone", "付款通知", "支付成功 27.00美元", stamp)
        assertFalse(RuleBasedPaymentParser().parse(event) is ParseResult.Matched)
    }

    @Test fun explicitSettlementWinsEvenWithoutRates() {
        val paid = RuleBasedPaymentParser().parse(sms("16.00美元，实际扣款人民币115.28元，余额647元")) as ParseResult.Matched
        assertEquals(11528L, paid.draft.amountCents)
        assertTrue(paid.draft.note.contains("16.00美元"))
    }
}
