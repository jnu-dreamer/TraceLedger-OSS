package com.traceledger.app.domain.usecase

import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.AccountType
import com.traceledger.app.domain.parser.ReceiptOcrParser
import com.traceledger.app.domain.repository.LedgerRepository
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 与截图回放使用相同的分行结构，验证付款工具不会被平台或列表顺序覆盖。 */
class OcrAccountMatcherTest {
    private val wallet = Account(1, "微信零钱", AccountType.WECHAT)
    private val alipay = Account(2, "支付宝余额", AccountType.ALIPAY)
    private val campus = Account(3, "饭卡", AccountType.CAMPUS_CARD)
    private val store = Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(LedgerRepository::class.java)
    ) { _, _, _ -> error("匹配时不能擅自建卡") } as LedgerRepository

    private fun draft(method: String) = requireNotNull(ReceiptOcrParser().parseOcrLines(
        listOf("账单详情", "松林咖啡", "-42.65", "当前状态", "支付成功",
            "支付时间", "2026-12-30 16:32:18", "支付方式", method)
    ))

    private fun resolve(method: String, vararg accounts: Account) = runBlocking {
        AccountResolver.resolveOrCreateAccount(draft(method), accounts.toMutableList(), store)
    }

    @Test fun absentCampusCardMustNotDebitWallet() {
        assertEquals("校园卡", draft("校园卡").paymentMethodHint)
        assertNull(resolve("校园卡", wallet, alipay))
    }

    @Test fun uniqueCampusCardWinsRegardlessOfOrder() {
        assertEquals(campus, resolve("校园卡", wallet, campus))
        assertEquals(campus, resolve("校园一卡通", alipay, campus))
    }

    @Test fun ambiguousOrArchivedCampusCardsRequireChoice() {
        assertNull(resolve("校园卡", wallet, campus.copy(isArchived = true)))
        assertNull(resolve("校园卡", wallet, campus, campus.copy(id = 5, name = "另一张饭卡")))
    }

    @Test fun unsupportedMethodNeverFallsBackToFirstOrArchivedAccount() {
        assertNull(resolve("其他支付", alipay, wallet))
        assertNull(resolve("微信零钱", wallet.copy(isArchived = true)))
    }

    @Test fun wellKnownWalletStillResolves() {
        assertEquals(wallet, resolve("微信零钱", alipay, wallet))
        assertEquals(alipay, resolve("支付宝余额", wallet, alipay))
    }
}
