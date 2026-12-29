package com.traceledger.app.domain.rules

import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.CaptureTrace
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import com.traceledger.app.domain.parser.ParsedDraft

/** 本机零元骑行偏好只作用于捕获、导入候选及展示，不改变原始流水。 */
internal class ZeroFareRideRule(private val enabled: Boolean = false) {
    /** 自动捕获和批量导入均在入账前按实付分值判断。 */
    fun ignores(draft: ParsedDraft): Boolean =
        enabled && draft.amountCents == 0L && draft.type == TransactionType.EXPENSE &&
            isRide(draft.merchant, draft.note, draft.rawEvidence)

    /** 历史流水与新草稿使用同一判断，分类与标签不作为骑行证据。 */
    fun ignores(transaction: Transaction, evidence: String = ""): Boolean =
        enabled && transaction.amountCents == 0L && transaction.type == TransactionType.EXPENSE &&
            isRide(transaction.merchant, transaction.note, evidence)

    /** 只有零元通知的通用备注会丢失商品信息，按需核对该笔通知，不改写原始流水。 */
    suspend fun visible(
        transactions: List<Transaction>,
        tracesFor: suspend (Long) -> List<CaptureTrace>
    ): List<Transaction> {
        if (!enabled) return transactions
        return transactions.filterNot { tx ->
            val evidence = if (tx.amountCents == 0L && tx.type == TransactionType.EXPENSE &&
                tx.sourceChannel == CaptureChannel.NOTIFICATION && tx.note.compact() == notificationNote &&
                (tx.merchant.compact() == "哈啰出行" || rideMerchant.matches(tx.merchant.compact()))
            ) {
                tracesFor(tx.id).firstOrNull { it.channel == CaptureChannel.NOTIFICATION }?.rawEvidence.orEmpty()
            } else ""
            ignores(tx, evidence)
        }
    }

    private fun isRide(merchant: String, note: String, evidence: String): Boolean {
        val name = merchant.compact()
        val detail = note.compact()
        val text = "$name·$detail"
        if (otherBusiness.containsMatchIn(text)) return false
        // 通知解析器对所有零元支出写入相同备注，不能仅凭这条备注断定是免密扣款。
        if (detail == notificationNote) {
            val payment = evidence.substringBefore('，').substringBefore(',').compact()
            if (otherBusiness.containsMatchIn(payment) || passSale.containsMatchIn(payment)) return false
            if (name == "哈啰出行") return autoDebit.containsMatchIn(payment) || rideCharge.containsMatchIn(payment)
        }
        // 骑行卡作为抵扣项时是行程结算，单独的卡商品不能据此判定为骑行。
        if (rideCharge.containsMatchIn(text) || cardDeduction.containsMatchIn(text)) return true
        if (rideMerchant.matches(detail.substringBefore('·'))) return true
        return rideMerchant.matches(name) && (detail.isEmpty() || genericPayment.matches(detail))
    }

    private fun String.compact() = filterNot(Char::isWhitespace).replace("哈罗", "哈啰")

    private companion object {
        const val notificationNote = "免密/卡券0元实付"
        val otherBusiness = Regex("购买|购卡|开卡|续费|续卡|充值|押金|退款|转账|顺风车|打车|保险")
        val passSale = Regex("(?:月|周|季|年|次|会员|骑行|单车)卡(?!抵扣|减免)")
        val autoDebit = Regex("免密(?:/自动扣款)?支付|自动扣款")
        val rideCharge = Regex("""(?:骑行(?:费用?|订单|服务费)|(?:单车|助力车)(?:使用费|租赁费|订单))(?:免密支付|支付|结算|抵扣)?(?:$|[·，,（(：:\d-])""")
        val cardDeduction = Regex("""(?:骑行|单车|助力车)卡(?:全额)?(?:抵扣(?!券)|减免|-[¥￥]\d)""")
        val rideMerchant = Regex("(?:哈啰|美团|(?:滴滴)?青桔|共享)(?:(?:单车|电单车|助力车)(?:骑行)?|骑行)(?:支付|结算)?")
        val genericPayment = Regex("0元全额抵扣|免密/卡券0元实付|卡券/免密全额抵扣|月卡抵扣")
    }
}
