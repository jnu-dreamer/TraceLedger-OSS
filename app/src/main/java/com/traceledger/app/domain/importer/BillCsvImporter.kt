package com.traceledger.app.domain.importer

import com.traceledger.app.domain.rules.LocalCategoryHints
import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.domain.dedup.CrossChannelDeduplicator
import com.traceledger.app.domain.dedup.ImportMatchDecision
import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import com.traceledger.app.domain.parser.ParsedDraft
import com.traceledger.app.domain.parser.RawCaptureEvent
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class BillPlatform(val displayName: String, val packageName: String) {
    WECHAT("微信支付账单", "com.tencent.mm"),
    ALIPAY("支付宝电子回单", "com.eg.android.AlipayGphone"),
    SMS_HISTORY("手机历史银行短信", "com.oplus.mms"),
    UNKNOWN("未知格式", "csv.import")
}

/**
 * 单条解析出的官方账单记录（供预览页筛选、防重与跨渠道合并补全）。
 */
data class ImportedBillRow(
    val draft: ParsedDraft,
    val rawOrderId: String,
    val isNeutralTransfer: Boolean = false,
    val isYieldIncome: Boolean = false,
    val isDuplicate: Boolean = false,
    val needsReview: Boolean = false,
    val duplicateReason: String? = null,
    val mergeTargetId: Long? = null,
    val mergeTargetMerchant: String? = null,
    val mergedMerchant: String? = null,
    val mergedAccountId: Long? = null,
    val mergedNote: String? = null,
    val mergedFingerprint: String? = null,
    val mergeConfidence: Float = 0.95f,
    val sourceRow: Int? = null,
    val mergeTarget: Transaction? = null
) {
    fun selectionKey(): String =
        sourceRow?.let { "row:$it" }
            ?: rawOrderId.takeUnless { it.isBlank() || it == "/" }
            ?: "${draft.sourcePackage}_${draft.occurredAt}_${draft.amountCents}_${draft.merchant}"
}

/**
 * 官方账单（CSV / XLSX）及历史短信扫描预览结果汇总。
 */
data class BillImportPreview(
    val platform: BillPlatform,
    val fileName: String,
    val totalDataRows: Int,
    val rows: List<ImportedBillRow>,
    val skippedClosedCount: Int,
    val skippedInvalidCount: Int,
    val diagnosticHint: String? = null,
    val unmatchedCandidateEvents: List<RawCaptureEvent> = emptyList(),
    val previewId: Long = System.nanoTime()
) {
    fun filterReadyToImport(
        includeNeutralTransfers: Boolean,
        includeYieldIncomes: Boolean,
        excludedRowKeys: Set<String> = emptySet()
    ): List<ImportedBillRow> = rows.filter { row ->
        row.selectionKey() !in excludedRowKeys &&
            !row.isDuplicate &&
            row.mergeTargetId == null &&
            (includeNeutralTransfers || !row.isNeutralTransfer) &&
            (includeYieldIncomes || !row.isYieldIncome)
    }

    fun filterReadyToMerge(
        includeNeutralTransfers: Boolean,
        includeYieldIncomes: Boolean,
        excludedRowKeys: Set<String> = emptySet()
    ): List<ImportedBillRow> = rows.filter { row ->
        row.selectionKey() !in excludedRowKeys &&
            !row.isDuplicate &&
            row.mergeTargetId != null &&
            (includeNeutralTransfers || !row.isNeutralTransfer) &&
            (includeYieldIncomes || !row.isYieldIncome)
    }

    fun duplicateCount(): Int = rows.count { it.isDuplicate }
    fun mergeCount(): Int = rows.count { it.mergeTargetId != null && !it.isDuplicate }
    fun neutralTransferCount(): Int = rows.count { it.isNeutralTransfer && !it.isDuplicate }
    fun yieldIncomeCount(): Int = rows.count { it.isYieldIncome && !it.isDuplicate }
}

/**
 * L4 官方账单（微信支付 XLSX/CSV、支付宝电子客户回单 CSV）解析与智能防重引擎。
 *
 * 特性：
 * 1. 原生零依赖支持微信官方导出的 .xlsx Excel 账单与 .csv 文本账单；
 * 2. 自动探测 UTF-8(含 BOM) 与支付宝默认 GB18030/GBK 编码；
 * 3. 基于列名语义动态定位表头与列索引，完全兼容双引号、BOM、空列与列顺序微调；
 * 4. 精确过滤未付款的「交易关闭」取消单，自动将退款归类 REFUND、中性划转归类 TRANSFER；
 * 5. 完整支持 0.00 元优惠全额抵扣单与双层防重（官方单号指纹 + ±5 分钟模糊匹配）。
 */
class BillCsvImporter {

    private val timestampPatterns = listOf(
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
        DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss"),
        DateTimeFormatter.ofPattern("yyyy-M-d H:mm:ss"),
        DateTimeFormatter.ofPattern("yyyy/M/d H:mm:ss"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"),
        DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm")
    )
    private val cardTailRegex = Regex("""[（(](\d{4})[）)]""")

    /**
     * 统一文件字节流入口：自动识别微信原生 .xlsx、未加密 .zip、UTF-8/GBK .csv。
     */
    fun parseBytes(
        bytes: ByteArray,
        fileName: String = "bill.csv",
        existingFingerprints: Set<String> = emptySet(),
        existingTransactions: List<Transaction> = emptyList(),
        accounts: List<Account> = emptyList(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): BillImportPreview {
        if (bytes.isEmpty()) {
            return emptyUnknown(fileName, "所选文件为空（0 字节）。")
        }

        if (XlsxTableReader.isZipArchive(bytes)) {
            return when (val archive = XlsxTableReader.inspectZipOrXlsx(bytes)) {
                is XlsxTableReader.ArchiveContent.TableRows -> {
                    parseTable(
                        tableRows = archive.rows,
                        fileName = fileName,
                        existingFingerprints = existingFingerprints,
                        existingTransactions = existingTransactions,
                        accounts = accounts,
                        zoneId = zoneId
                    )
                }
                is XlsxTableReader.ArchiveContent.RawCsvBytes -> {
                    val decoded = decodeCsvBytes(archive.bytes)
                    parseCsv(
                        rawText = decoded,
                        fileName = archive.entryName,
                        existingFingerprints = existingFingerprints,
                        existingTransactions = existingTransactions,
                        accounts = accounts,
                        zoneId = zoneId
                    )
                }
                is XlsxTableReader.ArchiveContent.EncryptedZip -> {
                    emptyUnknown(fileName, archive.message)
                }
                XlsxTableReader.ArchiveContent.NotSupportedArchive -> {
                    emptyUnknown(fileName, "压缩包内未找到微信/支付宝的 .xlsx 或 .csv 账单文件。")
                }
            }
        }

        val text = decodeCsvBytes(bytes)
        return parseCsv(
            rawText = text,
            fileName = fileName,
            existingFingerprints = existingFingerprints,
            existingTransactions = existingTransactions,
            accounts = accounts,
            zoneId = zoneId
        )
    }

    /**
     * 自动探测 UTF-8 / GB18030(GBK) 编码并解码字节数组。
     */
    fun decodeCsvBytes(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            return String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
        }
        val utf8Text = String(bytes, StandardCharsets.UTF_8)
        val hasUtf8Header = utf8Text.contains("交易时间") || utf8Text.contains("微信支付") || utf8Text.contains("支付宝")
        if (hasUtf8Header && !utf8Text.contains('\uFFFD')) {
            return utf8Text
        }
        val gbkCharset = runCatching { Charset.forName("GB18030") }.getOrDefault(Charset.forName("GBK"))
        val gbkText = String(bytes, gbkCharset)
        return if (gbkText.contains("交易时间") || gbkText.contains("支付宝") || gbkText.contains("微信支付")) {
            gbkText
        } else {
            utf8Text
        }
    }

    fun parseCsv(
        rawText: String,
        fileName: String = "bill.csv",
        existingFingerprints: Set<String> = emptySet(),
        existingTransactions: List<Transaction> = emptyList(),
        accounts: List<Account> = emptyList(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): BillImportPreview {
        val cleaned = rawText.removePrefix("\uFEFF")
        val lines = cleaned
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split('\n')

        val tableRows = lines.map { splitCsvLine(it) }
        return parseTable(
            tableRows = tableRows,
            fileName = fileName,
            existingFingerprints = existingFingerprints,
            existingTransactions = existingTransactions,
            accounts = accounts,
            zoneId = zoneId
        )
    }

    /**
     * 统一二维表格解析引擎（同时承接 CSV 与 XLSX 表格）。
     */
    fun parseTable(
        tableRows: List<List<String>>,
        fileName: String = "bill.csv",
        existingFingerprints: Set<String> = emptySet(),
        existingTransactions: List<Transaction> = emptyList(),
        accounts: List<Account> = emptyList(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        deduplicator: CrossChannelDeduplicator = CrossChannelDeduplicator()
    ): BillImportPreview {
        var headerIndex = -1
        var platform = BillPlatform.UNKNOWN
        var colMap: Map<String, Int> = emptyMap()

        // 扫描前 50 行，按列名语义识别微信 / 支付宝表头（容忍 BOM、引号、多余空格、列顺序差异）
        for (i in 0 until tableRows.size.coerceAtMost(50)) {
            val normalizedCols = tableRows[i].map { normalizeHeaderCell(it) }
            if (normalizedCols.size < 6) continue

            val hasTime = normalizedCols.any { it == "交易时间" }
            val hasCounterparty = normalizedCols.any { it == "交易对方" }
            if (!hasTime || !hasCounterparty) continue

            val isWechat = normalizedCols.any { it == "交易类型" } &&
                normalizedCols.any { it.startsWith("金额") || it == "金额(元)" }
            val isAlipay = normalizedCols.any { it == "交易分类" } &&
                normalizedCols.any { it == "商品说明" || it == "交易状态" }

            if (isWechat) {
                headerIndex = i
                platform = BillPlatform.WECHAT
                colMap = normalizedCols.withIndex().associate { (idx, name) -> name to idx }
                break
            }
            if (isAlipay) {
                headerIndex = i
                platform = BillPlatform.ALIPAY
                colMap = normalizedCols.withIndex().associate { (idx, name) -> name to idx }
                break
            }
        }

        if (headerIndex < 0 || platform == BillPlatform.UNKNOWN) {
            val previewHead = tableRows
                .firstOrNull { row -> row.any { it.isNotBlank() } }
                ?.filter { it.isNotBlank() }
                ?.take(3)
                ?.joinToString(" | ")
                ?.take(48)
                .orEmpty()
            val hint = if (previewHead.isNotEmpty()) {
                "未匹配到微信或支付宝账单表头（首行内容：$previewHead）。请确认选中的是官方导出的 .xlsx 或 .csv 账单。"
            } else {
                "未匹配到微信或支付宝账单表头，请确认选中的是官方导出的 .xlsx 或 .csv 账单。"
            }
            return emptyUnknown(fileName, hint)
        }

        val parsedRows = mutableListOf<ImportedBillRow>()
        val seenFingerprintsInBatch = HashSet<String>(existingFingerprints)
        val usedMergeTargetsInBatch = HashSet<Long>()
        var totalDataRows = 0
        var skippedClosed = 0
        var skippedInvalid = 0

        for (i in (headerIndex + 1) until tableRows.size) {
            val cols = tableRows[i]
            if (cols.size < 6 || cols.all { it.isBlank() }) continue

            totalDataRows++
            val rowResult = when (platform) {
                BillPlatform.WECHAT -> parseWechatRow(cols, colMap, zoneId)
                BillPlatform.ALIPAY -> parseAlipayRow(cols, colMap, zoneId)
                else -> RowParseOutcome.Invalid
            }

            when (rowResult) {
                RowParseOutcome.SkippedClosed -> skippedClosed++
                RowParseOutcome.Invalid -> skippedInvalid++
                is RowParseOutcome.Parsed -> {
                    val row = rowResult.row.copy(sourceRow = i)
                    val fp = row.draft.dedupFingerprint
                    val availableExisting = existingTransactions.filter { it.id !in usedMergeTargetsInBatch }
                    val marked = when (
                        val decision = deduplicator.matchForImport(
                            draft = row.draft,
                            existingTransactions = availableExisting,
                            accounts = accounts,
                            existingFingerprints = seenFingerprintsInBatch
                        )
                    ) {
                        is ImportMatchDecision.ExactDuplicate -> {
                            row.copy(isDuplicate = true, duplicateReason = decision.reason)
                        }
                        is ImportMatchDecision.MergeIntoExisting -> {
                            usedMergeTargetsInBatch.add(decision.existingTransactionId)
                            if (fp.isNotEmpty()) seenFingerprintsInBatch.add(fp)
                            row.copy(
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
                            if (fp.isNotEmpty()) seenFingerprintsInBatch.add(fp)
                            row.copy(needsReview = true)
                        }
                        ImportMatchDecision.CreateNew -> {
                            if (fp.isNotEmpty()) seenFingerprintsInBatch.add(fp)
                            row
                        }
                    }
                    parsedRows.add(marked)
                }
            }
        }

        return BillImportPreview(
            platform = platform,
            fileName = fileName,
            totalDataRows = totalDataRows,
            rows = parsedRows,
            skippedClosedCount = skippedClosed,
            skippedInvalidCount = skippedInvalid
        )
    }

    private sealed interface RowParseOutcome {
        data class Parsed(val row: ImportedBillRow) : RowParseOutcome
        data object SkippedClosed : RowParseOutcome
        data object Invalid : RowParseOutcome
    }

    private fun parseWechatRow(
        cols: List<String>,
        colMap: Map<String, Int>,
        zoneId: ZoneId
    ): RowParseOutcome {
        val timeStr = cols.byHeader(colMap, "交易时间", 0)
        val tradeType = cols.byHeader(colMap, "交易类型", 1)
        val counterparty = cols.byHeader(colMap, "交易对方", 2)
        val product = cols.byHeader(colMap, "商品", 3)
        val direction = cols.byHeader(colMap, "收/支", 4)
        val rawAmount = cols.byHeader(colMap, listOf("金额(元)", "金额（元）", "金额"), 5)
            .removePrefix("¥").removePrefix("￥").trim()
        val payMethod = cols.byHeader(colMap, "支付方式", 6)
        val status = cols.byHeader(colMap, "当前状态", 7)
        val orderId = cols.byHeader(colMap, "交易单号", 8)
        val remark = cols.byHeader(colMap, "备注", 10)

        val occurredAt = parseTimestamp(timeStr, zoneId) ?: return RowParseOutcome.Invalid
        val amountCents = MoneyFormatter.parseYuanToCents(rawAmount) ?: return RowParseOutcome.Invalid
        if (amountCents < 0L) return RowParseOutcome.Invalid

        val isRefund = tradeType.contains("退款") ||
            (direction == "收入" && (status.contains("已全额退款") || status.contains("已退款")))
        val isNeutral = !isRefund && (
            direction == "/" || direction.isEmpty() || direction == "不计收支" ||
                tradeType.contains("零钱通") || tradeType.contains("提现") ||
                tradeType.contains("充值") || tradeType.contains("信用卡还款")
            )

        val txType = when {
            isRefund -> TransactionType.REFUND
            isNeutral -> TransactionType.TRANSFER
            direction == "收入" -> TransactionType.INCOME
            direction == "支出" -> TransactionType.EXPENSE
            else -> return RowParseOutcome.Invalid
        }

        val merchant = cleanAggregatedMerchant(counterparty, product, tradeType)
        val cardLast4 = cardTailRegex.find(payMethod)?.groupValues?.get(1)
        val category = LocalCategoryHints.suggest(merchant, txType, detail = product)

        val noteParts = mutableListOf<String>()
        if (product.isNotEmpty() && product != "/" && product != merchant) {
            noteParts.add(product.take(48))
        }
        if (remark.isNotEmpty() && remark != "/") {
            noteParts.add(remark.take(36))
        }
        if (txType == TransactionType.EXPENSE && status.contains("退款")) {
            noteParts.add(status)
        }
        val note = noteParts.joinToString(" · ").take(120)
        val fingerprint = if (orderId.isNotEmpty() && orderId != "/") "wx:$orderId" else ""
        val merchantOrderId = cols.byHeader(colMap, "商户单号", 9)
        val rawEvidence = buildString {
            appendLine("平台：微信支付账单")
            appendLine("交易时间：$timeStr")
            if (tradeType.isNotEmpty()) appendLine("交易类型：$tradeType")
            if (counterparty.isNotEmpty()) appendLine("交易对方：$counterparty")
            if (product.isNotEmpty() && product != "/") appendLine("商品：$product")
            appendLine("收/支：$direction · 金额：¥$rawAmount")
            if (payMethod.isNotEmpty() && payMethod != "/") appendLine("支付方式：$payMethod")
            if (status.isNotEmpty()) appendLine("当前状态：$status")
            if (orderId.isNotEmpty() && orderId != "/") appendLine("交易单号：$orderId")
            if (merchantOrderId.isNotEmpty() && merchantOrderId != "/") appendLine("商户单号：$merchantOrderId")
            if (remark.isNotEmpty() && remark != "/") appendLine("备注：$remark")
        }.trim()

        val draft = ParsedDraft(
            amountCents = amountCents,
            type = txType,
            merchant = merchant,
            suggestedCategoryName = category,
            cardLast4 = cardLast4,
            paymentMethodHint = payMethod.takeIf { it != "/" && it.isNotEmpty() },
            note = note,
            dedupFingerprint = fingerprint,
            sourceChannel = CaptureChannel.CSV_IMPORT,
            sourcePackage = BillPlatform.WECHAT.packageName,
            ruleId = "csv_wechat_v2",
            occurredAt = occurredAt,
            sanitizedSnippet = "微信账单导入 · 「$merchant」· ${MoneyFormatter.formatUnsigned(amountCents)}",
            rawEvidence = rawEvidence
        )

        return RowParseOutcome.Parsed(
            ImportedBillRow(
                draft = draft,
                rawOrderId = orderId,
                isNeutralTransfer = isNeutral,
                isYieldIncome = false
            )
        )
    }

    private fun parseAlipayRow(
        cols: List<String>,
        colMap: Map<String, Int>,
        zoneId: ZoneId
    ): RowParseOutcome {
        val timeStr = cols.byHeader(colMap, "交易时间", 0)
        val alipayCategory = cols.byHeader(colMap, "交易分类", 1)
        val counterparty = cols.byHeader(colMap, "交易对方", 2)
        val product = cols.byHeader(colMap, "商品说明", 4)
        val direction = cols.byHeader(colMap, "收/支", 5)
        val rawAmount = cols.byHeader(colMap, listOf("金额", "金额(元)"), 6)
            .removePrefix("¥").removePrefix("￥").trim()
        val rawPayMethod = cols.byHeader(colMap, "收/付款方式", 7)
        val status = cols.byHeader(colMap, "交易状态", 8)
        val orderId = cols.byHeader(colMap, "交易订单号", 9)
        val remark = cols.byHeader(colMap, "备注", 11)

        val occurredAt = parseTimestamp(timeStr, zoneId) ?: return RowParseOutcome.Invalid
        val amountCents = MoneyFormatter.parseYuanToCents(rawAmount) ?: return RowParseOutcome.Invalid
        if (amountCents < 0L) return RowParseOutcome.Invalid

        if (status == "交易关闭" && (direction == "不计收支" || rawPayMethod.isEmpty())) {
            return RowParseOutcome.SkippedClosed
        }

        val isRefund = alipayCategory == "退款" || status.contains("退款成功")
        val isYield = product.contains("收益发放") || (alipayCategory == "投资理财" && product.contains("收益"))
        val isNeutral = !isRefund && !isYield && (
            direction == "不计收支" || direction.isEmpty() || direction == "/" ||
                product.contains("转账收款到余额宝") || product.contains("自动还款") ||
                alipayCategory == "投资理财" || alipayCategory == "信用借还"
            )

        val txType = when {
            isRefund -> TransactionType.REFUND
            isYield -> TransactionType.INCOME
            isNeutral -> TransactionType.TRANSFER
            direction == "收入" -> TransactionType.INCOME
            direction == "支出" -> TransactionType.EXPENSE
            else -> return RowParseOutcome.Invalid
        }

        val paySegments = rawPayMethod.split('&').map { it.trim() }.filter { it.isNotEmpty() }
        val primaryPayMethod = paySegments.firstOrNull().orEmpty()
        val promoHint = paySegments.drop(1).joinToString(" + ")

        val merchant = cleanAggregatedMerchant(counterparty, product, alipayCategory)
        val cardLast4 = cardTailRegex.find(primaryPayMethod)?.groupValues?.get(1)
        val category = LocalCategoryHints.suggest(merchant, txType, product, alipayCategory)

        val noteParts = mutableListOf<String>()
        if (product.isNotEmpty() && product != "/" && product != merchant) {
            noteParts.add(product.take(54))
        }
        if (promoHint.isNotEmpty()) {
            noteParts.add("含$promoHint")
        }
        if (remark.isNotEmpty() && remark != "/") {
            noteParts.add(remark.take(36))
        }
        if (amountCents == 0L) {
            noteParts.add("0元全额抵扣")
        }
        val note = noteParts.joinToString(" · ").take(120)
        val fingerprint = if (orderId.isNotEmpty() && orderId != "/") "ali:$orderId" else ""
        val merchantOrderId = cols.byHeader(colMap, "商家订单号", 10)
        val rawEvidence = buildString {
            appendLine("平台：支付宝电子回单")
            appendLine("交易时间：$timeStr")
            if (alipayCategory.isNotEmpty()) appendLine("交易分类：$alipayCategory")
            if (counterparty.isNotEmpty()) appendLine("交易对方：$counterparty")
            if (product.isNotEmpty() && product != "/") appendLine("商品说明：$product")
            appendLine("收/支：$direction · 金额：¥$rawAmount")
            if (rawPayMethod.isNotEmpty() && rawPayMethod != "/") appendLine("收/付款方式：$rawPayMethod")
            if (status.isNotEmpty()) appendLine("交易状态：$status")
            if (orderId.isNotEmpty() && orderId != "/") appendLine("交易订单号：$orderId")
            if (merchantOrderId.isNotEmpty() && merchantOrderId != "/") appendLine("商家订单号：$merchantOrderId")
            if (remark.isNotEmpty() && remark != "/") appendLine("备注：$remark")
        }.trim()

        val draft = ParsedDraft(
            amountCents = amountCents,
            type = txType,
            merchant = merchant,
            suggestedCategoryName = category,
            cardLast4 = cardLast4,
            paymentMethodHint = primaryPayMethod.takeIf { it.isNotEmpty() },
            note = note,
            dedupFingerprint = fingerprint,
            sourceChannel = CaptureChannel.CSV_IMPORT,
            sourcePackage = BillPlatform.ALIPAY.packageName,
            ruleId = "csv_alipay_v2",
            occurredAt = occurredAt,
            sanitizedSnippet = "支付宝账单导入 · 「$merchant」· ${MoneyFormatter.formatUnsigned(amountCents)}",
            rawEvidence = rawEvidence
        )

        return RowParseOutcome.Parsed(
            ImportedBillRow(
                draft = draft,
                rawOrderId = orderId,
                isNeutralTransfer = isNeutral,
                isYieldIncome = isYield
            )
        )
    }

    private fun cleanAggregatedMerchant(counterparty: String, product: String, fallbackType: String): String {
        val cp = counterparty.trim()
        val prod = product.trim()
        val isShell = cp.isEmpty() || cp == "/" || cp in setOf(
            "美团", "美团平台商户", "抖音生活服务商家", "抖音电商商家", "淘宝平台商户", "拼多多平台商户"
        )
        if (isShell && prod.isNotEmpty() && prod != "/") {
            val extracted = prod
                .removePrefix("退款-")
                .substringBefore("-大众点评App")
                .substringBefore("-美团App")
                .substringBefore("-美团微信小程序")
                .substringBefore("-订单")
                .trim()
            if (extracted.length in 2..24 &&
                !extracted.startsWith("团购") &&
                !extracted.startsWith("美团订单") &&
                !extracted.startsWith("大众点评订单") &&
                !extracted.startsWith("商户单号") &&
                extracted != "先用后付"
            ) {
                return extracted
            }
        }
        return when {
            cp.isNotEmpty() && cp != "/" -> cp.take(28)
            prod.isNotEmpty() && prod != "/" -> prod.take(28)
            fallbackType.isNotEmpty() -> fallbackType.take(28)
            else -> "导入账单"
        }
    }

    private fun parseTimestamp(raw: String, zoneId: ZoneId): Long? {
        val normalized = XlsxTableReader.tryFormatExcelSerialDate(raw.trim()) ?: raw.trim()
        for (fmt in timestampPatterns) {
            val dt = runCatching { LocalDateTime.parse(normalized, fmt) }.getOrNull()
            if (dt != null) {
                return dt.atZone(zoneId).toInstant().toEpochMilli()
            }
        }
        return null
    }

    private fun normalizeHeaderCell(cell: String): String =
        cell.removePrefix("\uFEFF")
            .trim()
            .removeSurrounding("\"")
            .replace("\u3000", "")
            .replace(" ", "")

    private fun splitCsvLine(line: String): List<String> {
        val result = ArrayList<String>(14)
        val sb = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        sb.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                c == ',' && !inQuotes -> {
                    result.add(sb.toString().trim())
                    sb.setLength(0)
                }
                else -> sb.append(c)
            }
            i++
        }
        result.add(sb.toString().trim())
        return result
    }

    private fun List<String>.byHeader(colMap: Map<String, Int>, name: String, fallbackIdx: Int): String {
        val idx = colMap[name] ?: fallbackIdx
        return getOrNull(idx)?.trim().orEmpty()
    }

    private fun List<String>.byHeader(colMap: Map<String, Int>, names: List<String>, fallbackIdx: Int): String {
        for (n in names) {
            colMap[n]?.let { idx -> return getOrNull(idx)?.trim().orEmpty() }
        }
        return getOrNull(fallbackIdx)?.trim().orEmpty()
    }

    private fun emptyUnknown(fileName: String, hint: String) = BillImportPreview(
        platform = BillPlatform.UNKNOWN,
        fileName = fileName,
        totalDataRows = 0,
        rows = emptyList(),
        skippedClosedCount = 0,
        skippedInvalidCount = 0,
        diagnosticHint = hint
    )
}
