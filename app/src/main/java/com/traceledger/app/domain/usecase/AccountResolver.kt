package com.traceledger.app.domain.usecase

import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.AccountType
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.parser.ParsedDraft
import com.traceledger.app.domain.parser.RuleBasedPaymentParser
import com.traceledger.app.domain.repository.LedgerRepository

/**
 * 统一账户映射策略（供实时自动捕获与批量导入共用，杜绝银行短信误落到微信零钱）。
 */
object AccountResolver {

    const val UNSPECIFIED_BANK_CARD_NAME = "银行卡（未指定）"

    private val knownBankNames = listOf(
        "工商银行", "建设银行", "招商银行", "农业银行", "中国银行", "交通银行",
        "邮储银行", "邮政储蓄", "光大银行", "浦发银行", "中信银行", "平安银行",
        "民生银行", "广发银行", "兴业银行", "华夏银行", "北京银行", "上海银行",
        "江苏银行", "宁波银行", "花旗银行", "汇丰银行"
    )

    private fun bank(draft: ParsedDraft): String? {
        val source = draft.paymentMethodHint.orEmpty() + " " +
            draft.rawEvidence.takeIf { draft.sourceChannel == CaptureChannel.SMS }.orEmpty()
        return knownBankNames.firstOrNull { it in source }
    }

    private fun kind(draft: ParsedDraft): AccountType? {
        val method = draft.paymentMethodHint.orEmpty() + " " +
            draft.rawEvidence.takeIf { draft.sourceChannel == CaptureChannel.SMS }.orEmpty()
        return when {
            "信用卡" in method || "贷记卡" in method -> AccountType.CREDIT_CARD
            "储蓄卡" in method || "借记卡" in method -> AccountType.DEBIT_CARD
            else -> null
        }
    }

    /** 尾号只能用于缩小范围。银行或卡种冲突、多个候选均不能猜测归属。 */
    fun matchingCard(draft: ParsedDraft, accounts: List<Account>): Account? {
        val tail = draft.cardLast4
        val bank = bank(draft)
        val kind = kind(draft)
        if (tail == null && bank == null) return null
        if (tail != null && !tail.matches(Regex("[0-9]{4}"))) return null
        return accounts.filter { card ->
            val namedBank = knownBankNames.firstOrNull { it.removeSuffix("银行") in card.name }
            !card.isArchived && (card.type == AccountType.DEBIT_CARD || card.type == AccountType.CREDIT_CARD) &&
                (tail == null || card.cardLast4 == tail) &&
                (kind == null || card.type == kind) &&
                (bank == null || bank == namedBank || (namedBank == null && tail != null))
        }.singleOrNull()
    }

    /** 不明卡先进入单独的待确认账户，用户可在卡包核对银行和类型。 */
    suspend fun resolveOrCreateAccount(
        draft: ParsedDraft,
        accounts: MutableList<Account>,
        repository: LedgerRepository
    ): Account? {
        if (draft.sourceChannel == CaptureChannel.OCR) return OcrAccountMatcher.match(draft, accounts)
        val hint = draft.paymentMethodHint.orEmpty()
        val tail = draft.cardLast4?.takeIf { it.matches(Regex("[0-9]{4}")) }
        val issuer = bank(draft)
        val type = kind(draft)
        val isBank = draft.sourceChannel == CaptureChannel.SMS ||
            draft.sourcePackage in RuleBasedPaymentParser.SMS_AND_BANK_PKGS ||
            draft.sourcePackage in RuleBasedPaymentParser.UNIONPAY_PKGS ||
            tail != null || issuer != null || type != null
        if (isBank) {
            matchingCard(draft, accounts)?.let { return it }
            val label = when (type) {
                AccountType.CREDIT_CARD -> "信用卡"
                AccountType.DEBIT_CARD -> "储蓄卡"
                else -> "银行卡"
            }
            val name = when {
                tail == null -> UNSPECIFIED_BANK_CARD_NAME
                issuer != null && type != null -> issuer + label
                else -> (issuer ?: "") + label + "（待确认）"
            }
            accounts.singleOrNull {
                !it.isArchived && it.name == name && it.cardLast4 == tail && (type == null || type == it.type)
            }?.let { return it }
            val newCard = Account(name = name, type = type ?: AccountType.DEBIT_CARD, cardLast4 = tail)
            return newCard.copy(id = repository.upsertAccount(newCard)).also { accounts.add(it) }
        }
        if ("零钱" in hint || "微信" in hint) {
            accounts.firstOrNull { !it.isArchived && it.type == AccountType.WECHAT }?.let { return it }
        }
        if ("余额宝" in hint || "花呗" in hint || "支付宝" in hint || "账户余额" in hint) {
            accounts.firstOrNull { !it.isArchived && it.type == AccountType.ALIPAY }?.let { return it }
        }

        return when (draft.sourcePackage) {
            "com.tencent.mm" -> accounts.firstOrNull { !it.isArchived && it.type == AccountType.WECHAT }
            "com.eg.android.AlipayGphone" -> accounts.firstOrNull { !it.isArchived && it.type == AccountType.ALIPAY }
            else -> accounts.firstOrNull { !it.isArchived }
        } ?: accounts.firstOrNull()
    }
}
