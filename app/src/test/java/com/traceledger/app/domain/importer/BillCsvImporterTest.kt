package com.traceledger.app.domain.importer

import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 用虚构的微信和支付宝账单覆盖 CSV 编码、Excel 单元格读取和金额换算。
 * 同时检查退款、转账、收益、跨渠道合并与重复导入。
 */
class BillCsvImporterTest {

    private val importer = BillCsvImporter()
    private val zone = ZoneId.of("Asia/Shanghai")

    @Test
    fun parseWechatCsv_handlesExpenseRefundNeutralAndMerchantCleaning() {
        val sample = """
            微信支付账单明细,,,,,,,,,,
            微信昵称：[纸舟试账员],,,,,,,,,,
            ----------------------微信支付账单明细列表--------------------,,,,,,,,,,
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2032-09-24 18:43:16,商户消费,美团平台商户,杏帆铜炉火锅-大众点评App-双人餐6515368,支出,186.7,零钱,支付成功,9794587692411980863850596436,7171DEMO323990440095481263,/
            2032-09-18 09:27:51,商户消费,云栈绘星大学,云栈绘星大学学期微信缴费,支出,4720,建设银行储蓄卡(6583),支付成功,9798338504630641981807219477,8642973699924,/
            2032-09-14 12:32:09,雾铃（竹湾）餐饮服务有限公司-退款,雾铃（竹湾）餐饮服务有限公司,雾铃（竹湾）餐饮服务有限公司,收入,37.6,零钱,已全额退款,9792077896209156218405285083,,/
            2032-09-09 15:08:42,转入零钱通-零钱支付,/,/,/,280,零钱,支付成功,9797972584166088679789407515,97968299940169969002747,/
            2032-09-02 10:21:35,零钱提现,建设银行(6583),/,/,364.82,建设银行储蓄卡(6583),提现已到账,9791808560389089494327536510,/,服务费¥0.36
        """.trimIndent()

        val preview = importer.parseCsv(sample, fileName = "fixture_wechat.csv", zoneId = zone)
        assertEquals(BillPlatform.WECHAT, preview.platform)
        assertEquals(5, preview.totalDataRows)
        assertEquals(5, preview.rows.size)

        // 聚合平台的商品描述中，应用名之前的部分是店名。
        val hotpot = preview.rows[0].draft
        assertEquals("杏帆铜炉火锅", hotpot.merchant)
        assertEquals(18_670L, hotpot.amountCents)
        assertEquals(TransactionType.EXPENSE, hotpot.type)
        assertEquals("餐饮", hotpot.suggestedCategoryName)

        // 整数元的大额缴费也要按分入账，并提取括号内的卡尾。
        val tuition = preview.rows[1].draft
        assertEquals(472_000L, tuition.amountCents)
        assertEquals("6583", tuition.cardLast4)
        assertEquals("学习", tuition.suggestedCategoryName)

        // 退款行的收支方向为收入，交易类型仍应为退款。
        val refund = preview.rows[2].draft
        assertEquals(TransactionType.REFUND, refund.type)
        assertEquals(3_760L, refund.amountCents)

        // 转入零钱通和提现均为中性划转，提现服务费应保留在备注里。
        assertTrue(preview.rows[3].isNeutralTransfer)
        assertEquals(TransactionType.TRANSFER, preview.rows[3].draft.type)
        assertTrue(preview.rows[4].isNeutralTransfer)
        assertTrue(preview.rows[4].draft.note.contains("服务费"))

        // 排除中性划转后还剩两笔消费和一笔退款。
        val nonNeutral = preview.filterReadyToImport(includeNeutralTransfers = false, includeYieldIncomes = false)
        assertEquals(3, nonNeutral.size)
    }

    @Test
    fun parseAlipayGbkCsv_handlesClosedYieldZeroPayAndDedup() {
        val rawAlipay = """
            ------------------------------------------------------------------------------------
            导出信息：
            ------------------------支付宝  电子客户回单------------------------
            交易时间,交易分类,交易对方,对方账号,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注,
            2033-04-26 11:47:38,餐饮美食,萤屿馄饨铺,mi7***@mist.invalid,SIM 鲜菇馄饨 2PC,支出,8.42,花呗&新店券立减,交易成功,979927054927252134495552452	,FIX3769X344440394072152257	,,
            2033-04-28 15:36:17,餐饮美食,风筝麦坊,fza***@orders.bake.test.invalid,绘丘烘焙食品供应有限公司,不计收支,26.75,,交易关闭,979953941737712559706719339	,979728380812636746262576	,,
            2033-04-23 16:23:54,退款,抖音生活服务商家,ktx***@kite.invalid,退款-彩石陶艺屋-陶艺体验2人-周末场,不计收支,43.68,余额宝,退款成功,979531519062474023280175131_SIM37434549503924767074	,9796125064685557161193	,,
            2033-04-20 07:19:48,信用借还,花呗,/,花呗-2033年4月账单自动还款,不计收支,316.84,余额宝,还款成功,979317603756850727217928047	,	,,
            2033-04-15 14:28:03,交通出行,苔**铺,763***@reed.invalid,折叠自行车防雨坐垫套装,支出,0.00,,支付成功,979449297472693581049530730	,LAB263Y7694633506066908221	,,
            2033-04-12 05:49:53,投资理财,岚穗基金管理有限公司,/,余额宝-2033.04.11-收益发放,不计收支,0.57,余额宝,交易成功,979894469197168425145808727	,	,,
        """.trimIndent()

        // 先编码成 GBK 字节，再走账单编码检测和解码。
        val gbkBytes = rawAlipay.toByteArray(Charset.forName("GB18030"))
        val decoded = importer.decodeCsvBytes(gbkBytes)

        // 通知比账单早几秒，商户、金额和交易类型相同。
        val existingAutoTx = Transaction(
            id = 671L,
            amountCents = 842L,
            type = TransactionType.EXPENSE,
            categoryId = 42L,
            accountId = 79L,
            merchant = "萤屿馄饨铺",
            occurredAt = LocalDateTime.of(2033, 4, 26, 11, 47, 21).atZone(zone).toInstant().toEpochMilli(),
            sourceChannel = CaptureChannel.NOTIFICATION
        )

        val preview = importer.parseCsv(
            rawText = decoded,
            fileName = "fixture_alipay_gbk.csv",
            existingFingerprints = emptySet(),
            existingTransactions = listOf(existingAutoTx),
            zoneId = zone
        )

        assertEquals(BillPlatform.ALIPAY, preview.platform)
        assertEquals(6, preview.totalDataRows)
        // 关闭的交易只计入跳过数。
        assertEquals(1, preview.skippedClosedCount)
        assertEquals(5, preview.rows.size)

        // 消费应合并到已有通知，主支付方式与优惠备注分别保留。
        assertFalse(preview.rows[0].isDuplicate)
        assertEquals(671L, preview.rows[0].mergeTargetId)
        assertEquals(1, preview.mergeCount())
        assertTrue(preview.rows[0].mergedNote.orEmpty().contains("新店券立减"))
        assertEquals("花呗", preview.rows[0].draft.paymentMethodHint)

        // 退款优先于“不计收支”的方向标记。
        assertEquals(TransactionType.REFUND, preview.rows[1].draft.type)
        assertEquals(4_368L, preview.rows[1].draft.amountCents)

        // 自动还款属于中性划转。
        assertTrue(preview.rows[2].isNeutralTransfer)
        assertEquals(TransactionType.TRANSFER, preview.rows[2].draft.type)

        // 全额抵扣的订单仍应保留为零元支出。
        assertEquals(0L, preview.rows[3].draft.amountCents)
        assertEquals(TransactionType.EXPENSE, preview.rows[3].draft.type)
        assertTrue(preview.rows[3].draft.note.contains("0元全额抵扣"))

        // 开启收益导入时，可新增的记录多一笔。
        assertTrue(preview.rows[4].isYieldIncome)
        assertEquals(3, preview.filterReadyToImport(includeNeutralTransfers = true, includeYieldIncomes = false).size)
        assertEquals(4, preview.filterReadyToImport(includeNeutralTransfers = true, includeYieldIncomes = true).size)

        // 用本批次全部指纹再次导入，每一行都应标记为重复。
        val allFps = preview.rows.map { it.draft.dedupFingerprint }.toSet()
        val reimport = importer.parseCsv(decoded, existingFingerprints = allFps, zoneId = zone)
        assertEquals(0, reimport.filterReadyToImport(true, true).size)
        assertEquals(5, reimport.duplicateCount())
    }

    @Test
    fun parseBytes_readsNativeWechatXlsxWorkbook() {
        // 在内存中构造微信工作簿，表头引用共享字符串，数据行混用内联文本与数值。
        val sharedStringsXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                <si><t>微信支付账单明细</t></si>
                <si><t>交易时间</t></si>
                <si><t>交易类型</t></si>
                <si><t>交易对方</t></si>
                <si><t>商品</t></si>
                <si><t>收/支</t></si>
                <si><t>金额(元)</t></si>
                <si><t>支付方式</t></si>
                <si><t>当前状态</t></si>
                <si><t>交易单号</t></si>
                <si><t>商户单号</t></si>
                <si><t>备注</t></si>
            </sst>
        """.trimIndent()

        val sheetXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                <sheetData>
                    <row r="1"><c r="A1" t="s"><v>0</v></c></row>
                    <row r="17">
                        <c r="A17" t="s"><v>1</v></c>
                        <c r="B17" t="s"><v>2</v></c>
                        <c r="C17" t="s"><v>3</v></c>
                        <c r="D17" t="s"><v>4</v></c>
                        <c r="E17" t="s"><v>5</v></c>
                        <c r="F17" t="s"><v>6</v></c>
                        <c r="G17" t="s"><v>7</v></c>
                        <c r="H17" t="s"><v>8</v></c>
                        <c r="I17" t="s"><v>9</v></c>
                        <c r="J17" t="s"><v>10</v></c>
                        <c r="K17" t="s"><v>11</v></c>
                    </row>
                    <row r="18">
                        <c r="A18" t="inlineStr"><is><t>2034-11-08 13:42:59</t></is></c>
                        <c r="B18" t="inlineStr"><is><t>商户消费</t></is></c>
                        <c r="C18" t="inlineStr"><is><t>风铃屿面馆</t></is></c>
                        <c r="D18" t="inlineStr"><is><t>绒帆餐饮服务有限公司扫码收款</t></is></c>
                        <c r="E18" t="inlineStr"><is><t>支出</t></is></c>
                        <c r="F18"><v>52.73</v></c>
                        <c r="G18" t="inlineStr"><is><t>零钱</t></is></c>
                        <c r="H18" t="inlineStr"><is><t>支付成功</t></is></c>
                        <c r="I18" t="inlineStr"><is><t>9799074668471041679640651873</t></is></c>
                        <c r="J18" t="inlineStr"><is><t>3405676727783</t></is></c>
                        <c r="K18" t="inlineStr"><is><t>/</t></is></c>
                    </row>
                </sheetData>
            </worksheet>
        """.trimIndent()

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("xl/sharedStrings.xml"))
            zos.write(sharedStringsXml.toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            zos.write(sheetXml.toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()
        }

        val preview = importer.parseBytes(
            bytes = baos.toByteArray(),
            fileName = "fixture_wechat.xlsx",
            zoneId = zone
        )
        assertEquals(BillPlatform.WECHAT, preview.platform)
        assertEquals(1, preview.rows.size)
        assertEquals("风铃屿面馆", preview.rows[0].draft.merchant)
        assertEquals(5_273L, preview.rows[0].draft.amountCents)
        assertEquals("wx:9799074668471041679640651873", preview.rows[0].draft.dedupFingerprint)
    }
}
