package com.traceledger.app.domain.parser

import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AccessibilityPageParser 无障碍完成态结果页纯函数状态机单元测试：
 * 验证微信/支付宝红包、转账、支付成功页提取以及聊天框/历史账单列表页严格防误触隔离。
 */
class AccessibilityPageParserTest {

    @Test
    fun parse_extractsWeChatRedPacketReceivedPage() {
        val draft = AccessibilityPageParser.parse(
            packageName = "com.tencent.mm",
            rawTexts = listOf("祁栎的红包", "6.37", "元", "已存入零钱，可供日常消费"),
            timestamp = 24600L
        )
        assertNotNull(draft)
        draft!!
        assertEquals(TransactionType.INCOME, draft.type)
        assertEquals(637L, draft.amountCents)
        assertEquals("祁栎的红包", draft.merchant)
        assertEquals(CaptureChannel.ACCESSIBILITY, draft.sourceChannel)
        assertEquals("收入", draft.suggestedCategoryName)
    }

    @Test
    fun parse_extractsAlipayPaymentSuccessAndRedPacketPages() {
        val payDraft = AccessibilityPageParser.parse(
            packageName = "com.eg.android.AlipayGphone",
            rawTexts = listOf("✓ 支付成功", "¥36.70", "麦当劳澄屿店", "交易方式", "余额宝"),
            timestamp = 27300L
        )
        assertNotNull(payDraft)
        payDraft!!
        assertEquals(TransactionType.EXPENSE, payDraft.type)
        assertEquals(3670L, payDraft.amountCents)
        assertEquals("麦当劳澄屿店", payDraft.merchant)
        assertEquals("余额宝", payDraft.paymentMethodHint)
        assertEquals("餐饮", payDraft.suggestedCategoryName)

        val rpDraft = AccessibilityPageParser.parse(
            packageName = "com.eg.android.AlipayGphone",
            rawTexts = listOf("来自郁杉的红包", "5.29元", "已存入余额", "完成"),
            timestamp = 30000L
        )
        assertNotNull(rpDraft)
        rpDraft!!
        assertEquals(TransactionType.INCOME, rpDraft.type)
        assertEquals(529L, rpDraft.amountCents)
        assertTrue(rpDraft.merchant.contains("郁杉的红包"))
    }

    @Test
    fun parse_rejectsChatWindowsBillListsAndNonWhitelistedPackages() {
        val wechatChat = AccessibilityPageParser.parse(
            packageName = "com.tencent.mm",
            rawTexts = listOf("祁栎", "我刚转了46.00元给你，已收款", "周五见面", "发送"),
            timestamp = 32700L
        )
        assertNull(wechatChat)

        val alipayBillList = AccessibilityPageParser.parse(
            packageName = "com.eg.android.AlipayGphone",
            rawTexts = listOf("全部账单", "月度统计", "本月支出 ¥2,731.00", "已收款"),
            timestamp = 35400L
        )
        assertNull(alipayBillList)

        val unrelatedApp = AccessibilityPageParser.parse(
            packageName = "org.example.reader",
            rawTexts = listOf("支付成功", "¥48.00", "麦当劳澄屿店"),
            timestamp = 38100L
        )
        assertNull(unrelatedApp)
    }
}
