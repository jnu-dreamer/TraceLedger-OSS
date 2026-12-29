package com.traceledger.app.capture.sms

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Telephony
import androidx.core.content.ContextCompat
import com.traceledger.app.domain.dedup.CrossChannelDeduplicator
import com.traceledger.app.domain.dedup.ImportMatchDecision
import com.traceledger.app.domain.importer.BillImportPreview
import com.traceledger.app.domain.importer.BillPlatform
import com.traceledger.app.domain.importer.ImportedBillRow
import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.parser.ParseResult
import com.traceledger.app.domain.parser.RawCaptureEvent
import com.traceledger.app.domain.parser.RuleBasedPaymentParser

enum class SmsScanRange(val label: String, val days: Int?) {
    DAYS_30("近 30 天", 30),
    DAYS_90("近 90 天", 90),
    DAYS_365("近 1 年", 365),
    ALL("全部历史", null)
}

/**
 * 本地离线历史银行短信扫描器：
 * - 仅在用户主动触发时按需申请 READ_SMS；
 * - 复用双层 RuleBasedPaymentParser（精准规则 + 无语序槽位语义兜底）；
 * - 复用 CrossChannelDeduplicator.matchForImport 实现严格防重与跨渠道合并补全。
 */
class SmsInboxHistoryScanner(
    private val parser: RuleBasedPaymentParser = RuleBasedPaymentParser(),
    private val deduplicator: CrossChannelDeduplicator = CrossChannelDeduplicator()
) {

    fun isPermissionGranted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    fun scanInbox(
        context: Context,
        range: SmsScanRange,
        existingFingerprints: Set<String>,
        existingTransactions: List<Transaction>,
        accounts: List<Account>
    ): BillImportPreview {
        if (!isPermissionGranted(context)) {
            return BillImportPreview(
                platform = BillPlatform.SMS_HISTORY,
                fileName = "手机短信收件箱 · ${range.label}",
                totalDataRows = 0,
                rows = emptyList(),
                skippedClosedCount = 0,
                skippedInvalidCount = 0,
                diagnosticHint = "尚未授予读取短信权限，请先允许授权后重试。"
            )
        }

        val cutoffMillis = range.days?.let { days ->
            System.currentTimeMillis() - days * 24L * 3_600_000L
        }
        val selection = cutoffMillis?.let { "${Telephony.Sms.DATE} >= ?" }
        val selectionArgs = cutoffMillis?.let { arrayOf(it.toString()) }

        val parsedRows = mutableListOf<ImportedBillRow>()
        val unmatchedCandidates = mutableListOf<RawCaptureEvent>()
        val seenFingerprints = HashSet<String>(existingFingerprints)
        val usedMergeTargets = HashSet<Long>()
        var totalScanned = 0
        var skippedNonPayment = 0

        val scanResult = runCatching {
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(
                    Telephony.Sms._ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE
                ),
                selection,
                selectionArgs,
                "${Telephony.Sms.DATE} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(Telephony.Sms._ID)
                val addrCol = cursor.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                val bodyCol = cursor.getColumnIndexOrThrow(Telephony.Sms.BODY)
                val dateCol = cursor.getColumnIndexOrThrow(Telephony.Sms.DATE)

                while (cursor.moveToNext()) {
                    totalScanned++
                    val smsId = cursor.getLong(idCol)
                    val address = cursor.getString(addrCol).orEmpty().trim()
                    val body = cursor.getString(bodyCol).orEmpty().trim()
                    val dateMs = cursor.getLong(dateCol).takeIf { it > 0L } ?: continue
                    if (body.isEmpty()) {
                        skippedNonPayment++
                        continue
                    }

                    val event = RawCaptureEvent(
                        channel = CaptureChannel.SMS,
                        sourcePackage = "com.oplus.mms",
                        title = address,
                        content = body,
                        timestamp = dateMs
                    )
                    val result = parser.parse(event)
                    val matched = result as? ParseResult.Matched
                    if (matched == null) {
                        skippedNonPayment++
                        if (result == ParseResult.Unmatched &&
                            unmatchedCandidates.size < 30 &&
                            com.traceledger.app.domain.privacy.PaymentEvidence.eligible(event)
                        ) {
                            unmatchedCandidates += event
                        }
                        continue
                    }

                    val fp = "sms:${smsId}_$dateMs"
                    val draft = matched.draft.copy(dedupFingerprint = fp)
                    val baseRow = ImportedBillRow(
                        draft = draft,
                        rawOrderId = fp
                    )

                    val availableExisting = existingTransactions.filter { it.id !in usedMergeTargets }
                    val marked = when (
                        val decision = deduplicator.matchForImport(
                            draft = draft,
                            existingTransactions = availableExisting,
                            accounts = accounts,
                            existingFingerprints = seenFingerprints
                        )
                    ) {
                        is ImportMatchDecision.ExactDuplicate -> {
                            baseRow.copy(isDuplicate = true, duplicateReason = decision.reason)
                        }
                        is ImportMatchDecision.MergeIntoExisting -> {
                            usedMergeTargets.add(decision.existingTransactionId)
                            seenFingerprints.add(fp)
                            baseRow.copy(
                                isDuplicate = false,
                                mergeTargetId = decision.existingTransactionId,
                                mergeTarget = availableExisting.first { it.id == decision.existingTransactionId },
                                mergeTargetMerchant = decision.existingMerchant,
                                mergedMerchant = decision.mergedMerchant,
                                mergedAccountId = decision.mergedAccountId,
                                mergedNote = decision.mergedNote,
                                mergedFingerprint = decision.mergedFingerprint,
                                mergeConfidence = decision.confidence
                            )
                        }
                        ImportMatchDecision.Review -> {
                            seenFingerprints.add(fp)
                            baseRow.copy(needsReview = true)
                        }
                        ImportMatchDecision.CreateNew -> {
                            seenFingerprints.add(fp)
                            baseRow
                        }
                    }
                    parsedRows += marked
                }
            }
        }

        if (scanResult.isFailure) {
            return BillImportPreview(
                platform = BillPlatform.SMS_HISTORY,
                fileName = "手机短信收件箱 · ${range.label}",
                totalDataRows = totalScanned,
                rows = emptyList(),
                skippedClosedCount = 0,
                skippedInvalidCount = skippedNonPayment,
                diagnosticHint = "读取收件箱失败：${scanResult.exceptionOrNull()?.message ?: "系统拒绝访问短信"}"
            )
        }

        return BillImportPreview(
            platform = BillPlatform.SMS_HISTORY,
            fileName = "收件箱 · ${range.label}（扫描 $totalScanned 条短信）",
            totalDataRows = parsedRows.size,
            rows = parsedRows,
            skippedClosedCount = 0,
            skippedInvalidCount = skippedNonPayment,
            unmatchedCandidateEvents = unmatchedCandidates
        )
    }
}
