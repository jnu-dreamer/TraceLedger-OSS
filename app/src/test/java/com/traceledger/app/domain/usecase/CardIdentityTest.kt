package com.traceledger.app.domain.usecase

import com.traceledger.app.domain.model.*
import com.traceledger.app.domain.parser.ParsedDraft
import com.traceledger.app.domain.repository.LedgerRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class CardIdentityTest {
    private val debit = Account(1, "工商银行储蓄卡", AccountType.DEBIT_CARD, "1111")
    private val second = Account(2, "交通银行储蓄卡", AccountType.DEBIT_CARD, "1111")
    private val credit = Account(3, "工商银行信用卡", AccountType.CREDIT_CARD, "1111")
    private val store = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(LedgerRepository::class.java)) { _, method, _ ->
        check(method.name == "upsertAccount")
        42L
    } as LedgerRepository

    private fun resolve(hint: String, tail: String?, vararg cards: Account): Account = runBlocking {
        val draft = ParsedDraft(100, TransactionType.EXPENSE, "商店", "日用", tail, hint,
            sourceChannel = CaptureChannel.SMS, sourcePackage = "sms", ruleId = "sms",
            occurredAt = 1, sanitizedSnippet = "")
        requireNotNull(AccountResolver.resolveOrCreateAccount(draft, cards.toMutableList(), store))
    }
    @Test fun differentTailNeverSelectsFirstDebit() = assertNotEquals(1L, resolve("储蓄卡", "2222", debit).id)
    @Test fun bankDisambiguatesMatchingSuffix() = assertEquals(2L, resolve("交通银行储蓄卡", "1111", debit, second).id)
    @Test fun creditDisambiguatesMatchingSuffix() = assertEquals(3L, resolve("工商银行信用卡", "1111", debit, credit).id)
    @Test fun conflictingBankNeverWinsBySuffix() = assertNotEquals(1L, resolve("交通银行借记卡", "1111", debit).id)
    @Test fun ambiguousTailDoesNotPickByOrder() = assertEquals(42L, resolve("储蓄卡", "1111", debit, second).id)
    @Test fun ambiguousBankWithoutTailNeedsReview() = assertEquals(42L, resolve("工商银行", null, debit, credit).id)
    @Test fun archivedCardCannotReceiveFunds() = assertNotEquals(1L, resolve("银行卡", "1111", debit.copy(isArchived = true)).id)
    @Test fun exactBankAndTypeRetained() = assertEquals(1L, resolve("工商银行借记卡", "1111", second, debit, credit).id)
}
