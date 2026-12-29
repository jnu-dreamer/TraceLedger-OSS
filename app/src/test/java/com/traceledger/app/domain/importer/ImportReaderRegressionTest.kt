package com.traceledger.app.domain.importer

import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.TransactionType
import com.traceledger.app.domain.parser.ParsedDraft
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class ImportReaderRegressionTest {
    private fun pack(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun sheet(cells: String) = pack(
        "xl/sharedStrings.xml" to """<x:sst xmlns:x="urn:test"><x:si><x:t>交易</x:t><x:r><x:t>时间</x:t></x:r></x:si></x:sst>""".toByteArray(),
        "xl/worksheets/sheet1.xml" to """<x:worksheet xmlns:x="urn:test"><x:sheetData><x:row>$cells</x:row></x:sheetData></x:worksheet>""".toByteArray()
    )

    @Test fun prefixedInlineAndRichTextKeepColumnGaps() {
        val book = sheet("""<x:c r="A1" t="s"><x:v>0</x:v></x:c>
            <x:c r="C1" t="inlineStr"><x:is><x:t>示例</x:t></x:is></x:c><x:c><x:v>12.50</x:v></x:c>""")
        val archive = pack("记录.xlsx" to book)
        val rows = XlsxTableReader.inspectZipOrXlsx(archive) as XlsxTableReader.ArchiveContent.TableRows
        assertEquals(listOf(listOf("交易时间", "", "示例", "12.50")), rows.rows)
    }

    @Test fun tooManyNestedArchivesAreRejected() {
        var bytes = sheet("<x:c/>")
        repeat(4) { bytes = pack("账单.xlsx" to bytes) }
        assertTrue(runCatching { XlsxTableReader.inspectZipOrXlsx(bytes) }.isFailure)
    }

    @Test fun invalidColumnReferenceCannotAllocateAnOversizedRow() {
        val bytes = sheet("""<x:c r="ZZZ1"><x:v>1</x:v></x:c>""")
        assertTrue(runCatching { XlsxTableReader.inspectZipOrXlsx(bytes) }.isFailure)
    }

    @Test fun missingOrderIdsDoNotToggleUnrelatedRows() {
        val draft = ParsedDraft(100, TransactionType.EXPENSE, "店铺", "日用",
            sourceChannel = CaptureChannel.CSV_IMPORT, sourcePackage = "wx",
            ruleId = "test", occurredAt = 1, sanitizedSnippet = "")
        assertNotEquals(ImportedBillRow(draft, "/").selectionKey(),
            ImportedBillRow(draft.copy(occurredAt = 2), "/").selectionKey())
    }
}
