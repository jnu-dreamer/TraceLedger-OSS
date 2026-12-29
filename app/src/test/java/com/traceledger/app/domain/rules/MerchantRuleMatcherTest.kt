package com.traceledger.app.domain.rules

import com.traceledger.app.domain.model.MerchantRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MerchantRuleMatcherTest {
    @Test
    fun exactMatchAlsoRequiresTwoCharactersAfterBranchRemoval() {
        val legacy = MerchantRule(1, "松", 2, 10, 1)
        val valid = MerchantRule(2, "松舍", 3, 1, 1)
        val rules = listOf(legacy, valid)

        assertNull(MerchantRuleMatcher.matchRule(" 松（远岑店） ", rules))
        assertNull(MerchantRuleMatcher.matchRule("松庭", rules))
        assertEquals(valid, MerchantRuleMatcher.matchRule("松舍（星岚店）", rules))
    }

    @Test
    fun screenshotAndImportDefaultsCannotTrainOrReuseLegacyRules() {
        for (name in listOf("截图识别账单", "导入账单", "语音/自然语言记账")) {
            val legacy = MerchantRule(1, name, 2, 5, 1)
            assertEquals("", MerchantRuleMatcher.normalizeKeyword(" $name（分店） "))
            assertNull(MerchantRuleMatcher.matchRule(name, listOf(legacy)))
            assertNull(MerchantRuleMatcher.matchRule("${name}服务", listOf(legacy)))
            assertEquals("${name}服务", MerchantRuleMatcher.normalizeKeyword("${name}服务"))
        }
    }

    @Test fun placeholdersMustNeverTrainOrApplyMerchantRules() {
        val bad = MerchantRule(1, "支付宝消费", 2, 5, 1)
        assertEquals("", MerchantRuleMatcher.normalizeKeyword(" 支付宝消费 "))
        assertNull(MerchantRuleMatcher.matchRule("支付宝消费", listOf(bad)))
        assertNull(MerchantRuleMatcher.matchRule("支付宝消费服务", listOf(bad)))
    }


    @Test
    fun `normalizeKeyword strips parenthesized branch and dash branch suffix`() {
        assertEquals("栖露茶坊", MerchantRuleMatcher.normalizeKeyword("栖露茶坊 (云屿店)"))
        assertEquals("瑞幸咖啡", MerchantRuleMatcher.normalizeKeyword("瑞幸咖啡（霁穗大学店）"))
        assertEquals("霁穗大学食堂", MerchantRuleMatcher.normalizeKeyword("霁穗大学食堂-星湾分店"))
    }

    @Test
    fun `matchRule prefers exact match and longest keyword`() {
        val rules = listOf(
            MerchantRule(id = 1L, merchantKeyword = "茶坊", categoryId = 1L, hitCount = 5, updatedAt = 1L),
            MerchantRule(id = 2L, merchantKeyword = "栖露茶坊", categoryId = 2L, hitCount = 1, updatedAt = 2L),
            MerchantRule(id = 3L, merchantKeyword = "哈啰出行", categoryId = 3L, hitCount = 2, updatedAt = 3L)
        )

        val matchedTea = MerchantRuleMatcher.matchRule("栖露茶坊（晴谷店）", rules)
        assertEquals(2L, matchedTea?.categoryId)

        val matchedSubstring = MerchantRuleMatcher.matchRule("哈啰出行-单车骑行卡扣费", rules)
        assertEquals(3L, matchedSubstring?.categoryId)

        assertNull(MerchantRuleMatcher.matchRule("藤月小卖部", rules))
    }
}
