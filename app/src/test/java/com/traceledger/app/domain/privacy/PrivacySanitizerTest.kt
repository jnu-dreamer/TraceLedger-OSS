package com.traceledger.app.domain.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PrivacySanitizer 本地隐私脱敏网关与金额比例扰动单元测试。
 */
class PrivacySanitizerTest {

    private val sanitizer = PrivacySanitizer()

    @Test
    fun sanitizeAggregate_stripsAllIndividualTransactionPiiAndPerturbsAmounts() {
        val ctx = FinanceAggregateContext(
            periodLabel = "2024年11月",
            netExpenseCents = 185_700L, // 餐饮和饮品支出合计，单位为分。
            incomeCents = 392_800L, // 与支出使用相同的扰动因子。
            budgetUsedRatio = 0.5f,
            dailySafeToSpendCents = 23_400L,
            categoryTotals = listOf("餐饮" to 96_500L, "饮品" to 89_200L)
        )

        val packet = sanitizer.sanitizeAggregate(
            context = ctx,
            enableRatioPerturbation = true,
            customFactor = 2.0
        )

        assertEquals(PrivacyMode.L1_AGGREGATE_ONLY, packet.mode)
        assertEquals(2.0, packet.ratioFactor, 0.0001)
        // 汇总结果应包含扰动后的金额，并排除原始金额。
        assertTrue(packet.sanitizedPayload.contains("3,714.00"))
        assertFalse(packet.sanitizedPayload.contains("\"1,857.00\""))
        assertTrue(packet.strippedFieldCount >= 5)

        // 模拟云端基于扰动后数值回复，验证本地精确还原
        val restored = sanitizer.restorePerturbedText("建议把餐饮类预算控制在 ¥1,628.00，日均可用 ¥316.00。", 2.0)
        assertEquals("建议把餐饮类预算控制在 ¥814.00，日均可用 ¥158.00。", restored)
    }

    @Test
    fun sanitizeFreeText_masksCardPhoneIdEmailOrderAndPersonTransferName() {
        val raw = "向祁栎转账457元，尾号6382，订单号7839602541849263751，联系15400069273，邮箱mira@dawn.example.org，身份证45989819850426821X"
        val packet = sanitizer.sanitizeFreeText(raw)

        assertEquals(PrivacyMode.L2_PII_MASK, packet.mode)
        assertEquals(6, packet.strippedFieldCount)
        assertFalse(packet.sanitizedPayload.contains("祁栎"))
        assertFalse(packet.sanitizedPayload.contains("6382"))
        assertFalse(packet.sanitizedPayload.contains("15400069273"))
        assertFalse(packet.sanitizedPayload.contains("7839602541849263751"))
        assertFalse(packet.sanitizedPayload.contains("mira@dawn.example.org"))
        assertFalse(packet.sanitizedPayload.contains("45989819850426821X"))
        assertTrue(packet.sanitizedPayload.contains("[PERSON_1]"))
        assertTrue(packet.sanitizedPayload.contains("[CARD_1]"))
        assertTrue(packet.sanitizedPayload.contains("[PHONE]"))
        assertTrue(packet.sanitizedPayload.contains("[ID_CARD]"))
    }

    @Test
    fun sanitizeCaptureText_masksPiiUrlsAndCardWhilePreservingAmountAndMerchant() {
        val raw = "您尾号5729信用卡POS支出(消费FABLEX*LUNAPOD)34.87美元，流水号7839602541849263751，联系15400069273，详情https://news.example.test/q"
        val packet = sanitizer.sanitizeCaptureText(raw)

        assertEquals(PrivacyMode.L2_PII_MASK, packet.mode)
        assertEquals(4, packet.strippedFieldCount)
        assertFalse(packet.sanitizedPayload.contains("5729"))
        assertTrue(packet.sanitizedPayload.contains("FABLEX*LUNAPOD"))
        assertTrue(packet.sanitizedPayload.contains("34.87美元"))
        assertFalse(packet.sanitizedPayload.contains("7839602541849263751"))
        assertFalse(packet.sanitizedPayload.contains("15400069273"))
        assertFalse(packet.sanitizedPayload.contains("https://news.example.test"))
    }
}
