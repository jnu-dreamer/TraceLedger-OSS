package com.traceledger.app

import androidx.room.Room
import com.traceledger.app.capture.CaptureCoordinator
import com.traceledger.app.domain.parser.ParsedDraft
import com.traceledger.app.domain.parser.RawCaptureEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.traceledger.app.data.local.DeviceSecrets
import com.traceledger.app.data.local.AiPrivacyConfig
import com.traceledger.app.data.remote.PrivacyGuardedAiClient
import com.traceledger.app.data.remote.CloudApi
import com.traceledger.app.data.remote.CloudFailure
import com.traceledger.app.data.remote.CloudProfile
import kotlinx.serialization.json.Json
import com.traceledger.app.domain.privacy.FinanceAggregateContext
import com.traceledger.app.domain.privacy.PrivacyMode
import kotlinx.coroutines.flow.first
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject
import com.traceledger.app.data.local.TraceLedgerDatabase
import com.traceledger.app.data.repository.RoomLedgerRepository
import com.traceledger.app.domain.backup.LedgerBackupSerializer
import com.traceledger.app.domain.backup.PortableBackup
import com.traceledger.app.domain.dedup.CrossChannelDeduplicator
import com.traceledger.app.domain.model.*
import com.traceledger.app.domain.usecase.SpendingClusters
import com.traceledger.app.domain.importer.XlsxTableReader
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import com.traceledger.app.domain.repository.LedgerRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 只操作临时内存数据库。每项独立创建并关闭，不读写用户账本。 */
@RunWith(AndroidJUnit4::class)
class RoomLedgerIntegrationTest {
    // 自行构造等长占位序列，只用于验证隐私过滤，不使用通讯录数据。
    private val simulatedPhone = "139" + "0".repeat(8)
    private val expense = Transaction(amountCents = 1250, type = TransactionType.EXPENSE, categoryId = 1,
        accountId = 1, merchant = "样例餐厅", occurredAt = 60_000, sourceChannel = CaptureChannel.NOTIFICATION)
    private val trace = CaptureTrace(0, 0, CaptureChannel.SMS, "test", "样例", 60_000, "rule")
    private fun ledger(block: suspend LedgerRepository.() -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TraceLedgerDatabase::class.java).build()
        try {
            val repo = RoomLedgerRepository(db)
            runBlocking {
                repo.ensureSeedData(false)
                repo.block()
            }
        } finally { db.close() }
    }

    private suspend fun LedgerRepository.balances() = getAccountsSnapshot().map { it.balanceCents }

    @Test fun categoryFeedbackCanBeTemporaryAndUndoNewOrExistingRule() = ledger {
        val id = recordTransaction(expense)
        val once = correctCategory(id, 2, remember = false)!!
        assertTrue(observeMerchantRules().first().isEmpty())
        assertTrue(undoCategoryCorrection(once))
        val learned = correctCategory(id, 2, remember = true)!!
        assertEquals(2L, observeMerchantRules().first().single().categoryId)
        assertTrue(undoCategoryCorrection(learned))
        assertTrue(observeMerchantRules().first().isEmpty())
        learnMerchantRule(expense.merchant, 3)
        val previous = observeMerchantRules().first().single()
        val changed = correctCategory(id, 2, remember = true)!!
        assertTrue(undoCategoryCorrection(changed))
        assertEquals(previous, observeMerchantRules().first().single())
        assertEquals(1L, getAllTransactionsSnapshot().single().categoryId)
        assertEquals(listOf(-1250L, 0L), balances())
    }

    @Test fun categoryCorrectionProtectsLaterChangesAndRejectsOtherFlowTypes() = ledger {
        val id = recordTransaction(expense)
        assertNull(correctCategory(id, 7, remember = true))
        val correction = correctCategory(id, 2, remember = true)!!
        assertNull(matchLearnedCategoryId(expense.merchant, TransactionType.INCOME))
        learnMerchantRule(expense.merchant, 3)
        assertFalse(undoCategoryCorrection(correction))
        assertEquals(3L, observeMerchantRules().first().single().categoryId)
        assertEquals(2L, getAllTransactionsSnapshot().single().categoryId)
        val once = correctCategory(id, 1, remember = false)!!
        updateTransactionCategory(id, 4)
        assertFalse(undoCategoryCorrection(once))
        assertEquals(4L, getAllTransactionsSnapshot().single().categoryId)
    }

    @Test fun preserveImportDeleteAndUndo() = ledger {
        importTransactionsBatch(listOf(expense to trace), false)
        val snapshot = deleteTransaction(getAllTransactionsSnapshot().single().id)!!
        assertEquals(listOf(0L, 0L), balances())
        restoreTransactionSnapshot(snapshot)
        assertEquals(listOf(0L, 0L), balances())
        assertEquals(1, exportBackupPayload().captureTraces.size)
    }

    @Test fun preserveExistingDebitThenDeleteCreditsOriginalAccount() = ledger {
        val id = recordTransaction(expense)
        enrichMergedTransaction(id, "餐厅", 2, "", "wx:A", 0.98f, trace, false)
        assertEquals(listOf(-1250L, 0L), balances())
        assertEquals(1L, getAllTransactionsSnapshot().single().accountId)
        deleteTransaction(id)
        assertEquals(listOf(0L, 0L), balances())
    }

    @Test fun reassignPostedPaymentThenUndo() = ledger {
        val id = recordTransaction(expense)
        enrichMergedTransaction(id, "餐厅", 2, "", "wx:A", 0.98f, trace, true)
        assertEquals(listOf(0L, -1250L), balances())
        deleteTransaction(id)
        assertEquals(listOf(0L, 0L), balances())
    }

    @Test fun missingTransferTargetNeverDebits() = ledger {
        importTransactionsBatch(listOf(expense.copy(type = TransactionType.TRANSFER) to trace), true)
        assertEquals(listOf(0L, 0L), balances())
        assertFalse(getAllTransactionsSnapshot().single().affectsBalance)
    }

    @Test fun transferCanBeReversed() = ledger {
        val id = recordTransaction(expense.copy(type = TransactionType.TRANSFER, targetAccountId = 2))
        assertEquals(listOf(-1250L, 1250L), balances())
        deleteTransaction(id)
        assertEquals(listOf(0L, 0L), balances())
    }

    @Test fun failedBatchRollsBackEverything() = ledger {
        val result = runCatching { atomically {
            recordTransaction(expense, trace)
            error("模拟中途失败")
        } }
        assertTrue(result.isFailure)
        assertEquals(0, getAllTransactionsSnapshot().size)
        assertEquals(0, exportBackupPayload().captureTraces.size)
        assertEquals(listOf(0L, 0L), balances())
    }

    @Test fun recurringDoubleTapPostsExactlyOnce() = ledger {
        val id = upsertRecurringBill(RecurringBill(name = "月租", amountCents = 1250, categoryId = 1,
            accountId = 1, dayOfMonth = 1, createdAt = 1))
        assertNotNull(postRecurringBillNow(id, "2026-12"))
        assertNull(postRecurringBillNow(id, "2026-12"))
        assertEquals(listOf(-1250L, 0L), balances())
    }

    @Test fun mergePreservesPostedSideWhenOtherSideIsHistory() = ledger {
        recordTransaction(expense.copy(sourceChannel = CaptureChannel.SMS), trace)
        importTransactionsBatch(listOf(expense.copy(sourceChannel = CaptureChannel.CSV_IMPORT, dedupFingerprint = "wx:A") to trace), false)
        val plans = CrossChannelDeduplicator().planExistingCrossChannelMerges(getAllTransactionsSnapshot(), getAccountsSnapshot())
        assertEquals(1, executeCrossChannelMergePlans(plans))
        assertEquals(listOf(-1250L, 0L), balances())
        assertEquals(2, exportBackupPayload().captureTraces.size)
        val kept = getAllTransactionsSnapshot().single()
        assertEquals("wx:A", kept.dedupFingerprint)
        assertTrue(kept.affectsBalance)
    }

    @Test fun duplicateBatchNeverDoubleCharges() = ledger {
        val rows = listOf(expense.copy(dedupFingerprint = "wx:repeat") to trace)
        assertEquals(1, importTransactionsBatch(rows))
        assertEquals(0, importTransactionsBatch(rows))
        assertEquals(listOf(-1250L, 0L), balances())
    }

    @Test fun deletingOriginalUnlinksRefundAndUndoRestoresLink() = ledger {
        val original = recordTransaction(expense)
        val refund = recordTransaction(expense.copy(type = TransactionType.REFUND, linkedTransactionId = original))
        val snapshot = deleteTransaction(original)!!
        assertNull(getAllTransactionsSnapshot().single().linkedTransactionId)
        restoreTransactionSnapshot(snapshot)
        assertEquals(original, getAllTransactionsSnapshot().first { it.id == refund }.linkedTransactionId)
    }

    @Test fun restoreRejectsIncompleteSnapshotWithoutErasingLedger() = ledger {
        recordTransaction(expense)
        val before = exportBackupPayload()
        assertTrue(runCatching { restoreBackupPayload(before.copy(accounts = emptyList())) }.isFailure)
        assertEquals(1, getAllTransactionsSnapshot().size)
        assertEquals(listOf(-1250L, 0L), balances())
    }

    @Test fun resetAndPasswordRestoreRoundTrip() = ledger {
        recordTransaction(expense, trace)
        val before = exportBackupPayload()
        val file = PortableBackup.encrypt(LedgerBackupSerializer.encodeJson(before), "test-only-password")
        resetLedger()
        assertTrue(getAllTransactionsSnapshot().isEmpty())
        assertEquals(2, getAccountsSnapshot().size)
        assertEquals(8, getCategoriesSnapshot().size)
        restoreBackupPayload(LedgerBackupSerializer.decodeJson(PortableBackup.decrypt(file, "test-only-password")).getOrThrow())
        assertEquals(before, exportBackupPayload().copy(exportedAt = before.exportedAt))
    }

    @Test fun clearUndoPreservesNewPostingsAndDoesNotRepeat() = ledger {
        recordTransaction(expense, trace)
        val snapshot = clearAllTransactions()
        recordTransaction(expense.copy(amountCents = 300))
        restoreClearSnapshot(snapshot)
        assertEquals(listOf(-1550L, 0L), balances())
        restoreClearSnapshot(snapshot)
        assertEquals(listOf(-1550L, 0L), balances())
        assertEquals(1, exportBackupPayload().captureTraces.size)
    }

    @Test fun deletingCategoryReassignsRulesAndScheduledPayments() = ledger {
        val id = addCustomCategory("测试餐饮", TransactionType.EXPENSE, "food")
        learnMerchantRule(expense.merchant, id)
        upsertRecurringBill(RecurringBill(name = "月租", amountCents = 1250, categoryId = id,
            accountId = 1, dayOfMonth = 1, createdAt = 1))
        deleteCustomCategory(id, 1)
        val backup = exportBackupPayload()
        assertEquals(1L, backup.merchantRules.single().categoryId)
        assertEquals(1L, backup.recurringBills.single().categoryId)
        LedgerBackupSerializer.validate(backup)
    }

    @Test fun offsetUndoRetainsIdsAndRefundLink() = ledger {
        val original = recordTransaction(expense, trace)
        val refund = recordTransaction(expense.copy(type = TransactionType.REFUND, linkedTransactionId = original))
        val snapshot = applyRefundOffsetOnExisting(original, 1250, refund)!!
        assertTrue(getAllTransactionsSnapshot().isEmpty())
        restoreRefundOffsetSnapshot(snapshot)
        assertEquals(setOf(original, refund), getAllTransactionsSnapshot().map { it.id }.toSet())
        assertEquals(original, getAllTransactionsSnapshot().first { it.id == refund }.linkedTransactionId)
        assertEquals(listOf(0L, 0L), balances())
        LedgerBackupSerializer.validate(exportBackupPayload())
    }

    @Test fun invalidOffsetKeepsBothRows() = ledger {
        val original = recordTransaction(expense)
        val other = recordTransaction(expense.copy(type = TransactionType.REFUND, accountId = 2))
        assertNull(applyRefundOffsetOnExisting(original, 1300))
        assertNull(applyRefundOffsetOnExisting(original, 1250, other))
        assertEquals(listOf(-1250L, 1250L), balances())
    }

    @Test fun unknownOcrDoesNotDebitWalletAndExplicitCampusChoiceIsAtomic() = ledger {
        val coordinator = CaptureCoordinator(InstrumentationRegistry.getInstrumentation().targetContext, this)
        val draft = ParsedDraft(
            4265, TransactionType.EXPENSE, "松林咖啡", "饮品", paymentMethodHint = "校园卡",
            sourceChannel = CaptureChannel.OCR, sourcePackage = "ocr.local", ruleId = "ocr",
            occurredAt = 60_000, sanitizedSnippet = "商户「松林咖啡」", rawEvidence = "松林咖啡 -42.65 校园卡"
        )
        coordinator.processParsedDraft(draft, false)
        assertTrue(getAllTransactionsSnapshot().isEmpty())
        assertEquals(listOf(0L, 0L), balances())
        coordinator.confirmOcr(draft, draft.merchant, null, createAccount = true)
        coordinator.processParsedDraft(draft, false)
        val campus = getAccountsSnapshot().single { it.type == AccountType.CAMPUS_CARD }
        assertEquals(-4265L, campus.balanceCents)
        assertEquals(campus.id, getAllTransactionsSnapshot().single().accountId)
        assertEquals(0L, getAccountsSnapshot().first { it.type == AccountType.WECHAT }.balanceCents)
    }

    @Test fun ocrCorrectionPreservesRawEvidenceAndRejectsInvalidAccounts() = ledger {
        val coordinator = CaptureCoordinator(InstrumentationRegistry.getInstrumentation().targetContext, this)
        val draft = ParsedDraft(
            5832, TransactionType.EXPENSE, "青未花店", "日用", paymentMethodHint = "微信零钱",
            sourceChannel = CaptureChannel.OCR, sourcePackage = "ocr.local", ruleId = "ocr",
            occurredAt = 60_000, sanitizedSnippet = "商户「青未花店」",
            rawEvidence = "青未花店 -58.32", merchantAlternatives = listOf("青禾花店")
        )
        coordinator.processParsedDraft(draft, false)
        assertTrue(getAllTransactionsSnapshot().isEmpty())
        assertTrue(runCatching { coordinator.confirmOcr(draft, "青禾花店", 999, false) }.isFailure)
        assertEquals(listOf(0L, 0L), balances())
        coordinator.confirmOcr(draft, "青禾花店", 1L, false)
        coordinator.confirmOcr(draft, "青禾花店", 1L, false)
        val tx = getAllTransactionsSnapshot().single()
        assertEquals("青禾花店", tx.merchant)
        assertEquals(-5832L, getAccountsSnapshot().single { it.id == 1L }.balanceCents)
        val origin = captureTraces(tx.id).single()
        assertEquals(draft.rawEvidence, origin.rawEvidence)
        assertTrue(origin.sanitizedSnippet.contains("青禾花店"))
    }

    @Test fun concurrentCaptureCoalescesTheSameEventOnly() = ledger {
        val coordinator = CaptureCoordinator(InstrumentationRegistry.getInstrumentation().targetContext, this)
        val draft = ParsedDraft(1250, TransactionType.EXPENSE, "样例餐厅", "餐饮",
            sourceChannel = CaptureChannel.NOTIFICATION, sourcePackage = "com.tencent.mm",
            ruleId = "test", occurredAt = 60_000, sanitizedSnippet = "样例", rawEvidence = "支付12.50元")
        coroutineScope {
            List(5) { async(Dispatchers.IO) { coordinator.processParsedDraft(draft, false) } }.awaitAll()
        }
        assertEquals(1, getAllTransactionsSnapshot().size)
        coordinator.processParsedDraft(draft.copy(occurredAt = 61_000), false)
        assertEquals(2, getAllTransactionsSnapshot().size)
        assertEquals(listOf(-2500L, 0L), balances())
    }

    @Test fun alipayPromotionUsesPostedAmountOnceAndCannotTrainPlaceholder() = ledger {
        val coordinator = CaptureCoordinator(InstrumentationRegistry.getInstrumentation().targetContext, this,
            aiFallbackParser = { error("明确交易不应调用外部服务") })
        val event = RawCaptureEvent(CaptureChannel.NOTIFICATION, "com.eg.android.AlipayGphone", "交易提醒",
            "你有一笔72.00元的支出，领2元小荷包支付红包。", 60_000L)
        coordinator.processEvent(event, false)
        coordinator.processEvent(event, false)
        val tx = getAllTransactionsSnapshot().single()
        assertEquals(7200L, tx.amountCents)
        assertEquals(TransactionType.EXPENSE, tx.type)
        assertEquals(-7200L, balances().sum())
        val newCategory = if (tx.categoryId == 1L) 2L else 1L
        assertNotNull(correctCategory(tx.id, newCategory, remember = true))
        assertTrue(observeMerchantRules().first().isEmpty())
    }

    @Test fun chatNeverReachesRemoteFallback() = ledger {
        var calls = 0
        val coordinator = CaptureCoordinator(InstrumentationRegistry.getInstrumentation().targetContext, this,
            aiFallbackParser = { calls++; null })
        coordinator.processEvent(RawCaptureEvent(CaptureChannel.NOTIFICATION, "com.tencent.mm", "同学", "明天12点一起去教室", 1), false)
        assertEquals(0, calls)
    }

    @Test fun undoCaptureRestoresAccountAndOnlyRemovesNewEvidence() = ledger {
        val id = recordTransaction(expense, trace)
        val before = getAllTransactionsSnapshot().single()
        val change = mergeIntoExistingTransaction(id, "新名称", 2, 0.95f, trace)!!
        assertEquals(listOf(0L, -1250L), balances())
        assertTrue(undoCapture(change))
        assertFalse(undoCapture(change))
        assertEquals(before, getAllTransactionsSnapshot().single())
        assertEquals(listOf(-1250L, 0L), balances())
        assertEquals(1, exportBackupPayload().captureTraces.size)
    }

    @Test fun undoCaptureDoesNotOverwriteLaterChanges() = ledger {
        val id = recordTransaction(expense, trace)
        val change = mergeIntoExistingTransaction(id, "新名称", 2, 0.95f, trace)!!
        updateTransactionCategory(id, 2)
        assertFalse(undoCapture(change))
        assertEquals(2L, getAllTransactionsSnapshot().single().categoryId)
        assertEquals(2, exportBackupPayload().captureTraces.size)
    }

    @Test fun demoNeverDeletesRealPaymentsWithTheSameMerchant() = ledger {
        val real = recordTransaction(expense.copy(merchant = "校内一食堂二楼"))
        clearDemoTransactions()
        assertEquals(real, getAllTransactionsSnapshot().single().id)
    }

    @Test fun demoSupportsOfflineAnalysisAndLeavesBalancesAlone() = ledger {
        val ids = injectDemoTransactions()
        assertEquals(12, ids.size)
        assertTrue(injectDemoTransactions().isEmpty())
        assertEquals(listOf(0L, 0L), balances())
        val pattern = SpendingClusters.analyze(getAllTransactionsSnapshot())!!
        assertEquals(11, pattern.bands.sumOf { it.count })
        assertEquals(1, pattern.unusualCount)
        val today = java.time.LocalDate.now()
        val progress = com.traceledger.app.domain.usecase.MonthlyOutlook.analyze(
            getAllTransactionsSnapshot(), 100000L, today, java.time.ZoneId.systemDefault()
        )
        if (today.dayOfMonth in 7 until today.lengthOfMonth()) assertNotNull(progress.projectedCents)
        assertEquals(12, clearDemoTransactions().transactions.size)
        assertTrue(getAllTransactionsSnapshot().isEmpty())
    }

    @Test fun androidReadsPrefixedWorkbook() {
        val archive = ByteArrayOutputStream()
        ZipOutputStream(archive).use { zip ->
            zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            zip.write("""<x:worksheet xmlns:x="urn:test"><x:sheetData><x:row>
                <x:c r="B1" t="inlineStr"><x:is><x:t>测试账单</x:t></x:is></x:c>
                </x:row></x:sheetData></x:worksheet>""".toByteArray())
            zip.closeEntry()
        }
        val table = XlsxTableReader.inspectZipOrXlsx(archive.toByteArray()) as XlsxTableReader.ArchiveContent.TableRows
        assertEquals(listOf(listOf("", "测试账单")), table.rows)
    }

    // 仅捕获请求字节并返回固定 JSON。该测试不会打开网络连接或读取用户配置。
    private class StubConnection(url: URL, private val response: String, private val code: Int = 200) :
        HttpURLConnection(url) {
        val request = ByteArrayOutputStream()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getOutputStream() = request
        override fun getResponseCode() = code
        override fun getInputStream() =
            """{"choices":[{"message":{"content":${JSONObject.quote(response)}}}]}""".byteInputStream()

        fun userContent() = JSONObject(request.toString("UTF-8")).getJSONArray("messages")
            .getJSONObject(1).getString("content")
    }

    private val config = AiPrivacyConfig(baseUrl = "https://test.invalid/v1", apiKey = "synthetic")
    private val aggregate = FinanceAggregateContext("12月", 1250, 5000, .3f, 300,
        listOf("餐饮" to 1000L, "私人分类" to 250L), 1, listOf(5, 4))

    @Test fun aggregateRequestExactlyMatchesAuditAndContainsNoQuestionText() = ledger {
        lateinit var connection: StubConnection
        val ai = PrivacyGuardedAiClient({ config }, this, openConnection = {
            StubConnection(it, "示例回答").also { c -> connection = c }
        })
        val result = ai.askFinanceQuestion("我在某店消费，手机号${simulatedPhone}，预算如何", aggregate)
        assertTrue(result.usedRemoteLlm)
        assertEquals("示例回答", result.answer)
        val content = connection.userContent()
        assertFalse(connection.instanceFollowRedirects)
        assertEquals("/v1/chat/completions", connection.url.path)
        assertEquals(content, observePrivacyAuditLogs().first().single().sanitizedPayload)
        for (value in listOf("某店", "私人分类", "${simulatedPhone}", "synthetic")) assertFalse(value in content)
    }

    @Test fun privateGatewayForcesAggregateEvenWhenDirectModeIsL2() = ledger {
        var sent = ""
        val ai = PrivacyGuardedAiClient({ config.copy(privacyMode = PrivacyMode.L2_PII_MASK) }, this,
            cloudAdvisor = { { content -> sent = content; "聚合回答" } },
            openConnection = { error("不应转发给其他提供商") })
        val result = ai.askFinanceQuestion("某商家${simulatedPhone}，预算如何", aggregate)
        val audit = observePrivacyAuditLogs().first().single()
        assertTrue(result.usedRemoteLlm)
        assertEquals(PrivacyMode.L1_AGGREGATE_ONLY, audit.mode)
        assertEquals(sent, audit.sanitizedPayload)
        assertTrue("预算" in sent && "本地脱敏聚合数据" in sent)
        assertFalse("某商家" in sent || "${simulatedPhone}" in sent || "私人分类" in sent)
    }

    @Test fun privateGatewayErrorDoesNotFallThroughToDirectProvider() = ledger {
        var direct = false
        val ai = PrivacyGuardedAiClient({ config }, this,
            cloudAdvisor = { { _ -> error("模拟上游故障") } },
            openConnection = { direct = true; error("不应发送") })
        assertFalse(ai.askFinanceQuestion("本月消费", aggregate).usedRemoteLlm)
        assertFalse(direct)
        assertEquals("FALLBACK_LOCAL", observePrivacyAuditLogs().first().single().status)
    }

    /** 仅由显式指定的专用测试设备调用，以一次性邀请码和临时内存账本实测 HTTPS。 */
    @Test fun privateServerRoundTrip() = ledger {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("cloudSmoke") == "yes")
        val file = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.resolve("cloud-qa.json")
        val fixture = JSONObject(file.readText())
        val api = CloudApi(Json.decodeFromString<CloudProfile>(fixture.getJSONObject("profile").toString()))
        api.health()
        val name = fixture.getString("username")
        require(name.matches(Regex("qa_[a-f0-9]{20}")))
        val password = java.util.UUID.randomUUID().toString()
        val backupPassword = java.util.UUID.randomUUID().toString()
        val s = api.authenticate(name, password, "TraceLedgerQA", fixture.getString("invite"))
        file.delete()
        try {
            recordTransaction(expense, trace)
            val data = LedgerBackupSerializer.encodeJson(exportBackupPayload())
            val cipher = PortableBackup.encrypt(data, backupPassword).toByteArray()
            val version = api.upload(s, cipher)
            try {
                assertEquals(version, api.backups(s).single())
                val second = api.authenticate(name, password, "TraceLedgerQA2", null)
                try {
                    val encrypted = api.download(second, version)
                    assertTrue(runCatching { PortableBackup.decrypt(encrypted, password) }.isFailure)
                    val restored = PortableBackup.decrypt(encrypted, backupPassword)
                    resetLedger()
                    restoreBackupPayload(LedgerBackupSerializer.decodeJson(restored).getOrThrow())
                    assertEquals(1250L, getAllTransactionsSnapshot().single().amountCents)
                    assertEquals(1, exportBackupPayload().captureTraces.size)
                    api.revoke(s, api.devices(s).single { !it.current })
                    val error = runCatching { api.devices(second) }.exceptionOrNull()
                    assertEquals(401, (error as? CloudFailure)?.status)
                } finally {
                    runCatching { api.logout(second) }
                }
            } finally {
                api.delete(s, version)
            }
            assertTrue(api.backups(s).isEmpty())
        } finally {
            api.logout(s)
        }
    }

    @Test fun remoteFailureKeepsQuestionSpecificLocalResult() = ledger {
        val ai = PrivacyGuardedAiClient({ config }, this, openConnection = { StubConnection(it, "", 503) })
        val result = ai.askFinanceQuestion("餐饮超支了吗", aggregate)
        assertFalse(result.usedRemoteLlm)
        assertTrue("未设置" in result.answer)
        assertTrue("10.00" in result.answer)
        assertEquals("FALLBACK_LOCAL", observePrivacyAuditLogs().first().single().status)
    }

    @Test fun maskedSmsAuditMatchesOutgoingContentAndRejectsInventedPayment() = ledger {
        var cfg = config.copy(aiCaptureFallbackEnabled = true)
        val event = RawCaptureEvent(CaptureChannel.SMS, "sms", "", "尾号0000，消费12.50元。手机号${simulatedPhone}", 1)
        var calls = 0
        lateinit var connection: StubConnection
        val ai = PrivacyGuardedAiClient({ cfg }, this, openConnection = {
            calls++
            val amount = if (calls == 1) "15.00" else "12.50"
            StubConnection(it, """{"is_payment":true,"type":"EXPENSE","amount":"$amount"}""")
                .also { c -> connection = c }
        })
        assertNull(ai.parseUnmatchedCapture(event))
        assertEquals(0, calls)
        cfg = cfg.copy(privacyMode = PrivacyMode.L2_PII_MASK)
        assertNull(ai.parseUnmatchedCapture(event))
        val audit = observePrivacyAuditLogs().first().single()
        assertEquals("L3_CAPTURE_UNVERIFIED", audit.status)
        assertEquals(connection.userContent(), audit.sanitizedPayload)
        assertFalse("0000" in audit.sanitizedPayload || "${simulatedPhone}" in audit.sanitizedPayload)
        assertEquals(1250L, ai.parseUnmatchedCapture(event)?.amountCents)
    }

    @Test fun offlineAdviceUsesActualCategoryLimitAndOutlierCounts() = ledger {
        val ai = PrivacyGuardedAiClient({ config.copy(apiKey = "") }, this, openConnection = { error("不能联网") })
        val advice = ai.askFinanceQuestion("餐饮超支了吗", aggregate.copy(categoryLimits = mapOf("餐饮" to 800L)))
        assertTrue("超出" in advice.answer && "2.00" in advice.answer)
        val unusual = ai.askFinanceQuestion("本期有几笔大额支出", aggregate)
        assertTrue("1 笔" in unusual.answer && "9 笔" in unusual.answer)
        assertFalse(unusual.usedRemoteLlm)
    }

    @Test fun keystoreCiphertextAuthenticates() {
        val bytes = "synthetic data".toByteArray()
        val encrypted = DeviceSecrets.encrypt(bytes, "instrumented-test")
        assertArrayEquals(bytes, DeviceSecrets.decrypt(encrypted, "instrumented-test"))
        encrypted[encrypted.lastIndex] = (encrypted.last().toInt() xor 1).toByte()
        assertTrue(runCatching { DeviceSecrets.decrypt(encrypted, "instrumented-test") }.isFailure)
    }
}
