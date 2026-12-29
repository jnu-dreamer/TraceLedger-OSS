package com.traceledger.app.domain.importer

import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.ByteArrayInputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory
import kotlin.math.roundToLong

/**
 * 零外部依赖轻量级 XLSX 工作表读取器（专为微信支付官方导出 .xlsx 账单优化）。
 *
 * 兼容：
 * 1. sharedStrings.xml 共享字符串 (t="s")
 * 2. inlineStr 内联字符串 (t="inlineStr"，微信官方导出常用)
 * 3. 普通数值 / 字符串单元格，按单元格列号 (A1, B1, ..., K1) 精确对齐，空单元格不错位
 * 4. Excel 日期序列号兼容还原
 */
object XlsxTableReader {

    private val excelEpoch: LocalDateTime = LocalDateTime.of(1899, 12, 30, 0, 0, 0)
    private val dateFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    fun isZipArchive(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() &&
            bytes[3] == 0x04.toByte()

    /**
     * 若字节流为 .xlsx 文件，提取首个工作表的所有行；若为外层 .zip，自动解包内层 .xlsx 或 .csv。
     */
    sealed interface ArchiveContent {
        data class TableRows(val rows: List<List<String>>) : ArchiveContent
        data class RawCsvBytes(val bytes: ByteArray, val entryName: String) : ArchiveContent
        data class EncryptedZip(val message: String) : ArchiveContent
        data object NotSupportedArchive : ArchiveContent
    }

    private const val FILE_LIMIT = 16 * 1024 * 1024
    private const val EXPANDED_LIMIT = 40 * 1024 * 1024
    private const val MAX_COLUMNS = 512

    fun readFile(input: InputStream): ByteArray = readEntry(input, FILE_LIMIT, true).first

    private fun readEntry(input: InputStream, budget: Int, keep: Boolean): Pair<ByteArray, Int> {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            require(total <= budget && (!keep || total <= FILE_LIMIT)) { "账单文件过大，请按月份分批导入" }
            if (keep) out.write(buf, 0, n)
        }
        return out.toByteArray() to total
    }

    fun inspectZipOrXlsx(bytes: ByteArray): ArchiveContent = inspect(bytes, 0, EXPANDED_LIMIT)

    private fun inspect(bytes: ByteArray, depth: Int, budget: Int): ArchiveContent {
        require(depth <= 1) { "压缩包嵌套过多，请先解压账单" }
        var remaining = budget
        var count = 0
        var sharedStringsBytes: ByteArray? = null
        var firstSheetBytes: ByteArray? = null
        var nestedXlsxBytes: ByteArray? = null
        var nestedCsvBytes: Pair<String, ByteArray>? = null

        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val name = entry.name.replace('\\', '/')
                    val lower = name.lowercase()
                    require(++count <= 1024) { "压缩包内文件过多" }
                    val shared = lower == "xl/sharedstrings.xml"
                    val sheet = lower == "xl/worksheets/sheet1.xml" ||
                        (firstSheetBytes == null && lower.startsWith("xl/worksheets/sheet") && lower.endsWith(".xml"))
                    val nested = !lower.startsWith("__macosx/") && (lower.endsWith(".xlsx") || lower.endsWith(".csv"))
                    val (content, size) = readEntry(zis, remaining, shared || sheet || nested)
                    remaining -= size
                    when {
                        shared -> sharedStringsBytes = content
                        sheet -> firstSheetBytes = content
                        nested && lower.endsWith(".xlsx") -> nestedXlsxBytes = content
                        nested -> nestedCsvBytes = name to content
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message.orEmpty().lowercase()
            if ("encrypt" in msg || "password" in msg || "invalid entry" in msg || "only deut" in msg) {
                return ArchiveContent.EncryptedZip(
                    "检测到加密压缩包（微信/支付宝导出常带 6 位解压密码），请先在手机「文件管理」中解压出 .xlsx 或 .csv 文件后再导入。"
                )
            }
            return ArchiveContent.EncryptedZip(
                "压缩包无法直接解压（可能已加密，请先在手机文件管理中用微信/支付宝通知的 6 位密码解压后再选择 .xlsx / .csv 导入）。"
            )
        }

        if (firstSheetBytes != null) {
            val sharedStrings = sharedStringsBytes?.let { parseSharedStrings(it) }.orEmpty()
            val rows = parseSheetXml(firstSheetBytes!!, sharedStrings)
            return ArchiveContent.TableRows(rows)
        }
        if (nestedXlsxBytes != null) {
            return inspect(nestedXlsxBytes!!, depth + 1, remaining)
        }
        if (nestedCsvBytes != null) {
            return ArchiveContent.RawCsvBytes(nestedCsvBytes!!.second, nestedCsvBytes!!.first)
        }
        return ArchiveContent.NotSupportedArchive
    }

    /** 流式读取工作表，避免为每个单元格保留完整的 XML 节点树。 */
    private fun parseXml(bytes: ByteArray, handler: DefaultHandler) {
        // 仅接受 UTF-8 账单。Android 部分 XML 实现不支持禁用 DTD 的特性开关。
        require(0.toByte() !in bytes && !bytes.toString(Charsets.UTF_8).contains("<!DOCTYPE", ignoreCase = true)) {
            "工作表采用了不支持的 XML 格式"
        }
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
        factory.newSAXParser().parse(ByteArrayInputStream(bytes), handler)
    }

    private fun parseSharedStrings(bytes: ByteArray): List<String> {
        val strings = mutableListOf<String>()
        parseXml(bytes, object : DefaultHandler() {
            val text = StringBuilder()
            var reading = false

            override fun startElement(uri: String, localName: String, qName: String, attrs: Attributes) {
                if (localName == "si") text.clear()
                if (localName == "t") reading = true
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (reading) text.append(ch, start, length)
            }

            override fun endElement(uri: String, localName: String, qName: String) {
                if (localName == "t") reading = false
                if (localName == "si") {
                    require(strings.size < 250_000) { "共享文本过多，请分批导入" }
                    strings.add(text.toString())
                }
            }
        })
        return strings
    }

    private fun parseSheetXml(bytes: ByteArray, strings: List<String>): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        parseXml(bytes, object : DefaultHandler() {
            var cells = mutableListOf<String>()
            var column = -1
            var totalCells = 0
            var cellType = ""
            var reading = false
            val text = StringBuilder()

            override fun startElement(uri: String, localName: String, qName: String, attrs: Attributes) {
                when (localName) {
                    "row" -> cells = mutableListOf()
                    "c" -> {
                        val ref = attrs.getValue("r").orEmpty()
                        column = if (ref.isBlank()) cells.size else columnIndexFromRef(ref)
                        require(column in 0 until MAX_COLUMNS) { "工作表列数超限" }
                        cellType = attrs.getValue("t").orEmpty()
                        text.clear()
                    }
                    "v" -> reading = cellType != "inlineStr"
                    "t" -> reading = cellType == "inlineStr"
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (reading) text.append(ch, start, length)
            }

            override fun endElement(uri: String, localName: String, qName: String) {
                when (localName) {
                    "v", "t" -> reading = false
                    "c" -> {
                        val raw = text.toString().trim()
                        val value = if (cellType == "s") {
                            raw.toIntOrNull()?.let { strings.getOrNull(it) }?.trim()
                                ?: error("共享文本缺失，请检查原始工作表")
                        } else raw
                        while (cells.size <= column) cells.add("")
                        cells[column] = value
                    }
                    "row" -> if (cells.isNotEmpty()) {
                        totalCells += cells.size
                        require(totalCells <= 650_000 && rows.size < 50_000) { "账单行数过多，请分批导入" }
                        rows.add(cells)
                    }
                }
            }
        })
        return rows
    }

    private fun columnIndexFromRef(ref: String): Int {
        var col = 0
        for (ch in ref) {
            require(col <= MAX_COLUMNS) { "无效的单元格列号" }
            if (ch in 'A'..'Z') {
                col = col * 26 + (ch - 'A' + 1)
            } else if (ch in 'a'..'z') {
                col = col * 26 + (ch - 'a' + 1)
            } else {
                break
            }
        }
        return (col - 1).coerceAtLeast(0)
    }

    /**
     * 将 Excel 日期序列号（如 46269.7483912）转为 yyyy-MM-dd HH:mm:ss（用于处理被 Excel 重存的日期列）。
     */
    fun tryFormatExcelSerialDate(raw: String): String? {
        val serial = raw.toDoubleOrNull() ?: return null
        if (!serial.isFinite() || serial < 35_000.0 || serial > 65_000.0) return null
        val days = serial.toLong()
        val secondsOfDay = ((serial - days) * 86_400.0).roundToLong()
        return excelEpoch.plusDays(days).plusSeconds(secondsOfDay).format(dateFmt)
    }

}
