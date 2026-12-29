package com.traceledger.app.domain.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 同一张表在备份中只能出现一次，字段名按 JSON 解码后的值判断。 */
class BackupRecoveryBoundaryTest {
    private val ledger = LedgerBackupPayload(
        exportedAt = 1,
        accounts = listOf(BackupAccountDto(1, "现金", "CASH", balanceCents = 100)),
        categories = listOf(BackupCategoryDto(1, "日用", "EXPENSE", "shopping")),
        transactions = listOf(
            BackupTransactionDto(
                1, 100, "EXPENSE", 1, 1, merchant = "示例", occurredAt = 10,
                note = """备注里有 "transactions": []"""
            )
        )
    )
    private val json = LedgerBackupSerializer.encodeJson(ledger)

    @Test
    fun duplicateTableCannotSilentlyEmptyTransactions() {
        val damaged = json.dropLast(1) + """, "transactions": []}"""
        assertTrue(LedgerBackupSerializer.decodeJson(damaged).isFailure)
    }

    @Test
    fun escapedDuplicateTableIsAlsoRejected() {
        val damaged = json.dropLast(1) + """, "transactio\u006es": []}"""
        assertTrue(LedgerBackupSerializer.decodeJson(damaged).isFailure)
    }

    @Test
    fun tableNamesInsideNotesAndExtensionObjectsAreNotRootKeys() {
        val extended = json.dropLast(1) + """, "extra": {"transactions": []}}"""
        assertEquals(ledger, LedgerBackupSerializer.decodeJson(extended).getOrThrow())
    }
}
