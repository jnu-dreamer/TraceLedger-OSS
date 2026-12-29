package com.traceledger.app.domain.backup

import org.junit.Assert.*
import org.junit.Test

class BackupValidationTest {
    private val serializer = LedgerBackupSerializer
    private val tx = BackupTransactionDto(1, 80, "EXPENSE", 1, 1, merchant = "公交", occurredAt = 1)
    private val base = LedgerBackupPayload(exportedAt = 1,
        accounts = listOf(BackupAccountDto(1, "现金", "CASH",  balanceCents = 500)),
        categories = listOf(BackupCategoryDto(1, "交通", "EXPENSE", "transport")),
        transactions = listOf(tx))
    private fun reject(data: LedgerBackupPayload) = assertTrue(serializer.decodeJson(serializer.encodeJson(data)).isFailure)
    private fun rejectTx(row: BackupTransactionDto) = reject(base.copy(transactions = listOf(row)))

    @Test fun timestampAloneIsNotABackup() = assertTrue(serializer.decodeJson("""{"exportedAt":1}""").isFailure)
    @Test fun rejectUnknownVersion() = reject(base.copy(schemaVersion = 42))
    @Test fun rejectDuplicateAccountIds() = reject(base.copy(accounts = base.accounts + base.accounts))
    @Test fun rejectDuplicateTransactionIds() = reject(base.copy(transactions = listOf(tx, tx)))
    @Test fun rejectZeroPrimaryKey() = rejectTx(tx.copy(id = 0))
    @Test fun rejectOrphanAccount() = rejectTx(tx.copy(accountId = 5))
    @Test fun rejectOrphanCategory() = rejectTx(tx.copy(categoryId = 5))
    @Test fun rejectNegativeAmount() = rejectTx(tx.copy(amountCents = -1))
    @Test fun rejectSelfTransfer() = rejectTx(tx.copy(type = "TRANSFER", targetAccountId = 1))
    @Test fun rejectDanglingTransfer() = rejectTx(tx.copy(type = "TRANSFER", targetAccountId = 2))
    @Test fun rejectOrphanTrace() = reject(base.copy(captureTraces = listOf(BackupCaptureTraceDto(1,2,"SMS","sms","",1,"test"))))
    @Test fun rejectInvalidSubscriptionDay() = reject(base.copy(recurringBills = listOf(BackupRecurringBillDto(1,"租金",100,"EXPENSE",1,1,32,createdAt = 1))))
    @Test fun rejectOrphanRule() = reject(base.copy(merchantRules = listOf(BackupMerchantRuleDto(1,"店",2,updatedAt = 1))))
    @Test fun rejectOrphanBudget() = reject(base.copy(budgets = listOf(BackupBudgetDto(1, 2, 100))))
    @Test fun validZeroPaymentSurvives() = assertTrue(serializer.decodeJson(serializer.encodeJson(base.copy(transactions = listOf(tx.copy(amountCents = 0))))).isSuccess)
}
