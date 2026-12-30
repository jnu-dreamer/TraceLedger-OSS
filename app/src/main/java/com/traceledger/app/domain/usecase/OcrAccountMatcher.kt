package com.traceledger.app.domain.usecase

import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.AccountType
import com.traceledger.app.domain.parser.ParsedDraft

/** 截图中的支付平台只指明来源，不能替代付款账户。没有唯一依据时交给用户选择。 */
object OcrAccountMatcher {
    private val spaces = Regex("""[\s　]+""")
    private val campus = Regex("""(?:校园一卡通|校园卡|学生卡|饭卡|食堂卡)(?:[（(][^()（）]{1,20}[）)])?""")
    private val bankCard = Regex("银行|储蓄卡|借记卡|信用卡|贷记卡")

    private fun compact(text: String?) = text.orEmpty().trim().replace(spaces, "")

    /** 仅当用户选择并确认时，才按明确的付款方式创建对应类型的账户。 */
    fun newAccount(draft: ParsedDraft, accounts: List<Account>): Account? {
        val method = compact(draft.paymentMethodHint)
        return when {
            campus.matches(method) && accounts.none {
                it.type == AccountType.CAMPUS_CARD || compact(it.name) == "校园卡"
            } -> Account(name = "校园卡", type = AccountType.CAMPUS_CARD)
            method == "花呗" && accounts.none { compact(it.name) == "花呗" } ->
                Account(name = "花呗", type = AccountType.CREDIT_CARD)
            else -> null
        }
    }

    fun match(draft: ParsedDraft, accounts: List<Account>): Account? {
        val method = compact(draft.paymentMethodHint)
        val active = accounts.filterNot { it.isArchived }
        if (campus.matches(method)) {
            val cards = active.filter { it.type == AccountType.CAMPUS_CARD }
            return cards.singleOrNull { compact(it.name) == method }
                ?: cards.singleOrNull()
        }
        if (method.isBlank()) return null
        if (method == "花呗") {
            return active.singleOrNull { it.type == AccountType.CREDIT_CARD && compact(it.name) == method }
        }
        if (draft.cardLast4 != null || bankCard.containsMatchIn(method)) {
            return AccountResolver.matchingCard(draft, active)
        }
        val kind = when (method) {
            "微信零钱", "零钱", "微信支付-零钱", "微信支付（零钱）" -> AccountType.WECHAT
            "支付宝余额", "支付宝账户余额", "账户余额" -> AccountType.ALIPAY
            "现金" -> AccountType.CASH
            else -> null
        }
        val candidates = active.filter { kind == null || it.type == kind }
        val named = candidates.filter { compact(it.name) == method }
        if (named.isNotEmpty()) return named.singleOrNull()
        return if (kind != null) candidates.singleOrNull() else null
    }
}
