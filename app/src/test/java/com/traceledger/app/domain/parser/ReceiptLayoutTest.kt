package com.traceledger.app.domain.parser

import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.AccountType
import com.traceledger.app.domain.usecase.OcrAccountMatcher
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

/** 合成两个平台的版式，分别覆盖付款工具、正文标题和收单方不同的情况。 */
class ReceiptLayoutTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val parser = ReceiptOcrParser()
    private val wallets = listOf(Account(1, "微信零钱", AccountType.WECHAT), Account(2, "支付宝余额", AccountType.ALIPAY))

    @Test fun chineseTimeAndRepeatedTitleTakePriorityOverSettlementEntity() {
        val draft = requireNotNull(parser.parseOcrLines(
            listOf("全部账单", "小巷食堂(东街店)", "-28.60", "当前状态", "支付成功",
                "支付时间", "2026年5月3日19:28:13", "商品", "小巷食堂(东街店)",
                "商户全称", "云朵餐饮管理有限公司", "收单机构", "示例支付公司", "支付方式", "零钱",
                "商家小程序", "小巷食堂", "账单服务"), 0, zone
        ))
        assertEquals(LocalDateTime.of(2026, 5, 3, 19, 28, 13).atZone(zone).toInstant().toEpochMilli(), draft.occurredAt)
        assertEquals("小巷食堂(东街店)", draft.merchant)
        assertTrue("云朵餐饮管理有限公司" in draft.merchantAlternatives)
        assertTrue("小巷食堂" in draft.merchantAlternatives)
        assertEquals(1L, OcrAccountMatcher.match(draft, wallets)?.id)
    }

    @Test fun installmentCreditIsNotWalletBalanceAndRewardsAreNotThePayment() {
        val draft = requireNotNull(parser.parseOcrLines(
            listOf("账单详情", "MOON小店（北门店）", "-26.30", "交易成功", "支付时间",
                "2026-03-11 15:03:05", "|付款方式", "花呗>", "商品说明", "MOON小店（北门店）",
                "支付奖励", "立即领取10积分", "收单机构", "示例银行股份有限公司", "清算机构",
                "某清算机构", "收款方全称", "商贸有限公司"), 0, zone
        ))
        assertEquals(2630L, draft.amountCents)
        assertEquals("MOON小店（北门店）", draft.merchant)
        assertEquals("花呗", draft.paymentMethodHint)
        assertNull(OcrAccountMatcher.match(draft, wallets))
        assertEquals(AccountType.CREDIT_CARD, OcrAccountMatcher.newAccount(draft, wallets)?.type)
        val credit = Account(3, "花呗", AccountType.CREDIT_CARD)
        assertEquals(credit, OcrAccountMatcher.match(draft, wallets + credit))
        assertNull(OcrAccountMatcher.newAccount(draft, wallets + credit))
    }
}
