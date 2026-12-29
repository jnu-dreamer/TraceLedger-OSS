package com.traceledger.app.domain.parser

import com.traceledger.app.domain.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NaturalLanguageLedgerParser 自然语言一句记多笔单元测试。
 */
class NaturalLanguageLedgerParserTest {

    private val parser = NaturalLanguageLedgerParser()

    @Test
    fun parseMultiple_splitsMultiItemColloquialSentenceAccurately() {
        val sentence = "中午和阿栩吃火锅AA我付了47，微信付款，随后买了瓶水8块3"
        val drafts = parser.parseMultiple(sentence, nowMillis = 463000L)

        assertEquals(2, drafts.size)
        assertEquals(4700L, drafts[0].amountCents)
        assertEquals("餐饮", drafts[0].suggestedCategoryName)
        assertEquals("com.tencent.mm", drafts[0].sourcePackage)

        assertEquals(830L, drafts[1].amountCents)
        assertEquals("饮品", drafts[1].suggestedCategoryName)
        assertEquals("com.tencent.mm", drafts[1].sourcePackage)
    }

    @Test
    fun parseMultiple_detectsIncomeAndRefundAndIgnoresDates() {
        val drafts = parser.parseMultiple("11月9日收到助研津贴685元，傍晚淘宝退款31.7元")
        assertEquals(2, drafts.size)
        assertEquals(TransactionType.INCOME, drafts[0].type)
        assertEquals(68500L, drafts[0].amountCents)
        assertEquals(TransactionType.REFUND, drafts[1].type)
        assertEquals(3170L, drafts[1].amountCents)
    }

    @Test
    fun parseMultiple_returnsEmptyWhenNoValidAmountPresent() {
        assertTrue(parser.parseMultiple("今天风有点大").isEmpty())
    }
}
