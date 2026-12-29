package com.traceledger.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TraceSummaryTest {
    @Test fun sourceCardHidesTechnicalRuleNamesButKeepsTheCapturedAmount() {
        val snippet = "通知监听 [semantic_slot_fallback_v1] · 商户「支付宝消费」· 金额 2.00"
        assertEquals("商户未注明 · 金额 2.00", traceSummary(snippet))
        val store = "银行短信 [bank_payment_v2] · 商户「书店[A]」· 金额 72.00 · 尾号 0000"
        assertEquals("商户「书店[A]」 · 金额 72.00 · 尾号 0000", traceSummary(store))
    }

    @Test fun otherSummariesAndUserEnteredBracketsArePreserved() {
        val note = "手动录入 · [咖啡] · 备注"
        assertEquals(note, traceSummary(note))
        val demo = "短信通知 (+3s) · 匹配同一笔支付并合并"
        assertEquals(demo, traceSummary(demo))
    }
}
