package com.traceledger.app.domain.parser

import org.junit.Assert.assertEquals
import org.junit.Test

/** 商户标签、名称边界和支付工具隔离的回归测试。 */
class ReceiptMerchantTest {
    private val parser = ReceiptOcrParser()

    private fun merchant(vararg lines: String) = parser.parseOcrLines(lines.toList())!!.merchant

    @Test
    fun explicitNameBeatsNearbyTitleInBothLayouts() {
        assertEquals("Oasis", merchant("账单详情", "平台服务", "-12.30", "支付成功", "商户名称：Oasis"))
        assertEquals("v茶社", merchant("支付成功", "12.30", "消费详情", "门店", "v茶社"))
        assertEquals("0号书屋", merchant("账单详情", "到店消费", "12.30", "收款方全称", "0号书屋"))
    }

    @Test
    fun splitLabelDoesNotBecomeTheName() {
        assertEquals("东街书店", merchant("支付成功", "12.30", "商户名", "东街书店"))
        assertEquals("西街书店", merchant("商户名称", "西街书店", "实付金额 12.30"))
        assertEquals("南街书店", merchant("收款方备注：商品", "收款方：南街书店", "实付 12.30"))
    }

    @Test
    fun paymentValuesNeverBecomeFallbackMerchants() {
        for (method in listOf("微信零钱", "校园卡", "余额宝(转出资金付款)", "招商银行信用卡(8848)")) {
            assertEquals("截图识别账单", merchant("支付成功", "12.30", "付款方式", method))
            assertEquals("截图识别账单", merchant("账单详情", "支付方式：$method", "-12.30"))
            assertEquals("截图识别账单", merchant("支付成功", "12.30", method))
        }
        assertEquals("截图识别账单", merchant("支付成功", "12.30", "商户名称", "付款方式", "自定义储值账户"))
    }

    @Test
    fun ordinaryNamesKeepTheirFirstCharacter() {
        for (name in listOf("O便利店", "vivo体验店", "0号站", "门店管家", "零钱咖啡")) {
            assertEquals(name, merchant("✓ 支付成功", "12.30", name, "付款方式", "零钱"))
        }
    }

    @Test
    fun conflictingLabelKeepsBothReadingsAndFirstPassEvidence() {
        val lines = listOf("账单详情", "青未花店", "-58.32", "支付成功", "商户名称：青禾花店")
        val draft = parser.parseOcrLines(lines)!!
        assertEquals("青禾花店", draft.merchant)
        assertEquals(listOf("青未花店"), draft.merchantAlternatives)
        assertEquals(lines.joinToString("\n"), draft.rawEvidence)
    }

    @Test
    fun repeatedExplicitFieldsDoNotHideDisagreement() {
        val lines = listOf("付款成功", "29.75", "商户：星光超市", "商户名称", "星广超市")
        val draft = parser.parseOcrLines(lines)!!
        assertEquals("星光超市", draft.merchant)
        assertEquals(listOf("星广超市"), draft.merchantAlternatives)
    }

    @Test
    fun gluedStrongLabelAndSeparatedPaymentPunctuationAreHandled() {
        assertEquals("蓝湾花店", merchant("支付成功", "58.32", "商户名称蓝湾花店"))
        assertEquals("截图识别账单", merchant("支付成功", "29.75", "付款方式：", "微信 零钱"))
        assertEquals("截图识别账单", merchant("支付成功", "29.75", "微信 零钱"))
    }

    private val bill = listOf("18:40", "", "支付成功", "青未花店", "¥58.32", "付款方式", "微信零钱")

    @Test
    fun reviewTargetsTheActualLabeledLineAfterFilteringAndDuplicates() {
        val lines = listOf("18:40", "", "账单详情", "北风书店", "-28.00", "商户名称", "北风书店")
        assertEquals(6, parser.parseForReview(lines)!!.merchantLineIndex)
        assertEquals(null, parser.parseForReview(listOf("支付成功", "12.30", "付款方式", "零钱"))!!.merchantLineIndex)
    }

    @Test
    fun singleDisagreementPreservesFirstReadingAndOffersOnlyPlausibleAlternative() {
        val draft = parser.parseForReview(bill, merchantChecks = listOf("青禾花店"))!!.draft
        assertEquals("青未花店", draft.merchant)
        assertEquals(listOf("青禾花店"), draft.merchantAlternatives)
        assertEquals(parser.parseOcrLines(bill)!!.rawEvidence, draft.rawEvidence)
    }

    @Test
    fun agreementAcrossBothCropsKeepsOriginalAsAlternativeAndEvidence() {
        val draft = parser.parseForReview(bill, merchantChecks = listOf("青禾花店", "青 禾 花 店"))!!.draft
        assertEquals("青禾花店", draft.merchant)
        assertEquals(listOf("青未花店"), draft.merchantAlternatives)
        assertEquals("支付成功\n青未花店\n¥58.32\n付款方式\n微信零钱", draft.rawEvidence)
        assertEquals(5832L, draft.amountCents)
        assertEquals("微信零钱", draft.paymentMethodHint)
        assertEquals(true, "青禾花店" in draft.sanitizedSnippet)
    }

    @Test
    fun rejectsNeighboringFieldsAndDoesNotRewriteCorrectReadings() {
        for ((name, amount, method) in listOf(
            Triple("松林咖啡", "42.65", "校园卡"),
            Triple("星光超市", "29.75", "微信零钱"),
            Triple("青禾花店", "58.32", "微信零钱")
        )) {
            val lines = listOf("支付成功", name, amount, "付款方式", method)
            val first = parser.parseOcrLines(lines, 123L)!!
            assertEquals(name, first.merchant)
            for (noise in listOf(name, method, "付款方式", "消费记录", "¥$amount", "")) {
                val draft = parser.parseForReview(lines, 123L, merchantChecks = listOf(noise, noise))!!.draft
                assertEquals(first, draft)
            }
        }
    }

    @Test
    fun threeDistinctReadingsKeepFirstAndExposeBothAlternatives() {
        val lines = listOf("支付成功", "商户名称：松林咖啡", "42.65")
        val checks = listOf("商户名称：松木咖啡", "松休咖啡")
        val draft = parser.parseForReview(lines, merchantChecks = checks)!!.draft
        assertEquals("松林咖啡", draft.merchant)
        assertEquals(listOf("松木咖啡", "松休咖啡"), draft.merchantAlternatives)
    }

    @Test
    fun twoOriginalFieldsOutweighRepeatedReadingsOfJustOneField() {
        val lines = listOf("账单详情", "北岸书屋", "-18.30", "商户名称：北岸书屋")
        val checks = listOf("北崖书屋", "北崖书屋")
        val draft = parser.parseForReview(lines, merchantChecks = checks)!!.draft
        assertEquals("北岸书屋", draft.merchant)
        assertEquals(listOf("北崖书屋"), draft.merchantAlternatives)
    }

    @Test
    fun paymentLabelsWithOcrSpacesCannotHideTheNextMerchantField() {
        assertEquals("截图识别账单", merchant("支付成功", "28.50", "付 款 方 式：校园卡"))
        assertEquals("北街花店", merchant("支付成功", "28.50", "付款方式", "商户名称：北街花店"))
        assertEquals("北街花店", merchant("支付成功", "28.50", "收款方北街花店"))
    }

    @Test
    fun statusIconLookalikesAreOnlyIgnoredForStatusLines() {
        assertEquals("截图识别账单", merchant("账单详情", "-28.50", "v 支付成功", "付款方式", "零钱"))
        assertEquals("0号店", merchant("账单详情", "0号店", "-28.50", "v 支付成功"))
    }
}
