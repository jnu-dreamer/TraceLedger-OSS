package com.traceledger.app.domain.privacy

import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.parser.RawCaptureEvent
import org.junit.Assert.*
import org.junit.Test

class PaymentEvidenceTest {
    private fun wx(title: String, text: String) =
        RawCaptureEvent(CaptureChannel.NOTIFICATION, "com.tencent.mm", title, text, 1)

    @Test fun requireOfficialMessageAndTransactionSignal() {
        assertFalse(PaymentEvidence.eligible(wx("同窗", "我已支付47.30元")))
        assertFalse(PaymentEvidence.eligible(wx("微信支付", "支付验证码 376812，金额 47.30元")))
        assertFalse(PaymentEvidence.eligible(wx("微信支付", "消费满68元享优惠")))
        assertTrue(PaymentEvidence.eligible(wx("微信支付", "商户扣款人民币47.30元")))
    }

    @Test fun amountMustAgreeWithPaymentNotBalanceOrCard() {
        val text = "尾号3952，消费人民币2,762.40元，余额5487.00元"
        assertTrue(PaymentEvidence.matches(text, "2762.4", "CNY"))
        assertFalse(PaymentEvidence.matches(text, "762.4", "CNY"))
        assertFalse(PaymentEvidence.matches(text, "2762.4", "USD"))
        assertFalse(PaymentEvidence.matches(text, "5487", "CNY"))
        assertFalse(PaymentEvidence.matches(text, "3952", "CNY"))
        assertFalse(PaymentEvidence.matches("支付39.72元，又扣款28.00元", "39.72", "CNY"))
    }

    @Test fun missingCurrencyStillRequiresUnambiguousYuanEvidence() {
        assertTrue(PaymentEvidence.matches("消费 56.00元", "56", ""))
        assertFalse(PaymentEvidence.matches("消费 USD 56.00", "56", ""))
        assertFalse(PaymentEvidence.matches("交易提醒，领8元专属支付红包", "8", ""))
        assertFalse(PaymentEvidence.matches("已支付 56.00元，领8元红包", "8", "CNY"))
    }

    @Test fun foreignCurrencyRequiresExplicitUnit() {
        assertTrue(PaymentEvidence.matches("消费 USD 64.20", "64.2", "USD"))
        assertFalse(PaymentEvidence.matches("消费 USD 64.20", "64.2", "CNY"))
    }
}
