package com.traceledger.app.domain.parser

import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/**
 * ReceiptOcrParser 支付截图与线下小票离线 OCR 结构化解析单元测试。
 * 覆盖微信账单、支付宝校园卡充值、支付宝无符号退款、支付宝哈啰骑行卡 -0.00 抵扣与普通截屏防误触。
 */
class ReceiptOcrParserTest {

    private val parser = ReceiptOcrParser()
    private val shanghaiZone = ZoneId.of("Asia/Shanghai")

    @Test
    fun parseOcrLines_extractsWeChatBillDetailScreenshot() {
        val lines = listOf(
            "账单详情",
            "霸王茶姬(岚汀店)",
            "-23.60",
            "当前状态",
            "支付成功",
            "支付方式",
            "招商银行信用卡(6382)",
            "交易单号",
            "7839602541849263751"
        )
        val draft = parser.parseOcrLines(lines, zoneId = shanghaiZone)
        assertNotNull(draft)
        assertEquals(2360L, draft!!.amountCents)
        assertEquals(TransactionType.EXPENSE, draft.type)
        assertEquals("霸王茶姬(岚汀店)", draft.merchant)
        assertEquals("饮品", draft.suggestedCategoryName)
        assertEquals("6382", draft.cardLast4)
        assertEquals(CaptureChannel.OCR, draft.sourceChannel)
    }

    @Test
    fun parseOcrLines_extractsAlipayCampusRechargeWithExplicitTimestamp() {
        val lines = listOf(
            "16:52",
            "42.6 KB/S",
            "5G",
            "<",
            "账单详情",
            "霁穗大学 >",
            "-320.00",
            "交易成功",
            "支付时间",
            "2024-08-23 16:47:31",
            "付款方式",
            "余额宝 >",
            "收单机构",
            "支付宝云砾科技有限公司",
            "收款方全称",
            "霁穗大学",
            "交易详情",
            "砾芽校园 >",
            "支付成功",
            "校园卡充值",
            "共3件",
            "账单分类",
            "教育培训 >"
        )
        assertTrue(parser.isLikelyPaymentScreenshot(lines))
        val draft = parser.parseOcrLines(lines, zoneId = shanghaiZone)
        assertNotNull(draft)
        assertEquals(32000L, draft!!.amountCents)
        assertEquals(TransactionType.EXPENSE, draft.type)
        assertEquals("霁穗大学", draft.merchant)
        assertEquals("余额宝", draft.paymentMethodHint)
        assertEquals("学习", draft.suggestedCategoryName)
        assertEquals("com.eg.android.AlipayGphone", draft.sourcePackage)
        assertTrue(draft.note.contains("校园卡充值"))
        val dt = Instant.ofEpochMilli(draft.occurredAt).atZone(shanghaiZone)
        assertEquals(2024, dt.year)
        assertEquals(8, dt.monthValue)
        assertEquals(23, dt.dayOfMonth)
        assertEquals(16, dt.hour)
        assertEquals(47, dt.minute)
    }

    @Test
    fun parseOcrLines_extractsAlipayUnsignedRefundScreenshot() {
        val lines = listOf(
            "16:52",
            "8.45 KB/S",
            "< 账单详情",
            "退",
            "沐屿生活服务商家",
            "36.70",
            "退款成功",
            "关联记录",
            "查看原账单",
            "创建时间",
            "2024-07-13 15:26:38",
            "退款方式",
            "余额宝 >",
            "商品说明",
            "退款-到店自取麦当劳澄屿店双人套餐QL取餐码V8",
            "麦当劳澄屿店APP",
            "账单分类",
            "退款 >"
        )
        assertTrue(parser.isLikelyPaymentScreenshot(lines))
        val draft = parser.parseOcrLines(lines, zoneId = shanghaiZone)
        assertNotNull(draft)
        assertEquals(3670L, draft!!.amountCents)
        assertEquals(TransactionType.REFUND, draft.type)
        assertEquals("沐屿生活服务商家", draft.merchant)
        assertEquals("余额宝", draft.paymentMethodHint)
        assertTrue(draft.note.contains("麦当劳澄屿店"))
    }

    @Test
    fun parseOcrLines_extractsAlipayZeroPayRidingCardDeduction() {
        val lines = listOf(
            "08:53",
            "18.4 KB/S",
            "账单详情",
            "全部账单",
            "联系商家",
            "哈啰",
            "哈啰出行",
            "-0.00",
            "自动扣款成功",
            "管理免密支付",
            "骑行费用免密支付",
            "订单金额",
            "2.80",
            "哈啰骑行卡",
            "-2.80",
            "支付时间",
            "2024-06-15 08:31:57",
            "商品说明",
            "哈啰单车卡抵扣骑行费用",
            "收款方全称",
            "晴屿微行科技有限公司",
            "账单分类",
            "交通出行 >"
        )
        assertTrue(parser.isLikelyPaymentScreenshot(lines))
        val draft = parser.parseOcrLines(lines, zoneId = shanghaiZone)
        assertNotNull(draft)
        assertEquals(0L, draft!!.amountCents)
        assertEquals(TransactionType.EXPENSE, draft.type)
        assertEquals("哈啰出行", draft.merchant)
        assertEquals("交通", draft.suggestedCategoryName)
        assertTrue(draft.note.contains("2.80"))
        assertTrue(draft.note.contains("哈啰骑行卡"))
        assertEquals("mlkit_offline_ocr_zero_deduct_v2", draft.ruleId)
    }

    @Test
    fun parseOcrLines_extractsMeituanOrOfflineReceiptTotalPaid() {
        val lines = listOf(
            "美团外卖订单详情",
            "门店：穗禾坊(星桥南岸店)",
            "商品原价 ¥63.00",
            "红包抵扣 -¥9.00",
            "实付金额: ¥54.00",
            "支付宝免密支付"
        )
        val draft = parser.parseOcrLines(lines, zoneId = shanghaiZone)
        assertNotNull(draft)
        assertEquals(5400L, draft!!.amountCents)
        assertEquals("穗禾坊(星桥南岸店)", draft.merchant)
        assertEquals("com.eg.android.AlipayGphone", draft.sourcePackage)
    }

    @Test
    fun parseOcrLines_extractsAlipayBluePaymentSuccessResultPageWithoutStatusBarNoise() {
        val blueResultLines = listOf(
            "13:28",
            "喜A",
            "LTE",
            "247",
            "KB/S",
            "4GB",
            "73",
            "回首页",
            "✓ 支付成功",
            "¥36.70",
            "麦当劳澄屿店",
            "¥ 36.70",
            "交易方式",
            "余额宝(转出资金付款)",
            "会员成长+37",
            "支付宝积分+6",
            "去兑换",
            "支付好礼",
            "集章卡",
            "限时抽取价值26元甜品券",
            "立即抽",
            "1830m 晴屿新客专享",
            "去逛逛",
            "领取礼券",
            "初澜咖啡 | 初澜麦香甜点",
            "¥ 0.76"
        )
        assertTrue(parser.isLikelyPaymentScreenshot(blueResultLines))
        val draft = parser.parseOcrLines(blueResultLines, zoneId = shanghaiZone)
        assertNotNull(draft)
        assertEquals(3670L, draft!!.amountCents)
        assertEquals(TransactionType.EXPENSE, draft.type)
        assertEquals("麦当劳澄屿店", draft.merchant)
        assertEquals("余额宝(转出资金付款)", draft.paymentMethodHint)
        assertEquals("餐饮", draft.suggestedCategoryName)
        assertEquals("com.eg.android.AlipayGphone", draft.sourcePackage)

        // 商户与金额在同一行时，解析出的商户名应剔除价格。
        val sameRowMerchantLines = listOf(
            "喜A",
            "回首页",
            "✓ 支付成功",
            "¥36.70",
            "麦当劳澄屿店 ¥ 36.70",
            "交易方式",
            "余额宝(转出资金付款)"
        )
        val draftSameRow = parser.parseOcrLines(sameRowMerchantLines, zoneId = shanghaiZone)
        assertNotNull(draftSameRow)
        assertEquals(3670L, draftSameRow!!.amountCents)
        assertEquals("麦当劳澄屿店", draftSameRow.merchant)
        assertEquals("餐饮", draftSameRow.suggestedCategoryName)
    }

    @Test
    fun parseOcrLines_returnsNullAndRejectsNonPaymentScreenshot() {
        val chatLines = listOf("读书讨论日程", "周三 14:32 新篇章", "第8节 4.7")
        assertFalse(parser.isLikelyPaymentScreenshot(chatLines))
        assertNull(parser.parseOcrLines(chatLines))
    }
}
