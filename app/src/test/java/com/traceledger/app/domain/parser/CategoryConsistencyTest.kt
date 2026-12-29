package com.traceledger.app.domain.parser

import com.traceledger.app.domain.importer.BillCsvImporter
import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.MerchantRule
import com.traceledger.app.domain.rules.MerchantRuleMatcher
import com.traceledger.app.domain.model.TransactionType
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

/** 同一笔模拟消费分别从五个真实解析入口进入，比较类型、金额和初始分类。 */
class CategoryConsistencyTest {
    private val notification = RuleBasedPaymentParser()
    private val speech = NaturalLanguageLedgerParser()
    private val ocr = ReceiptOcrParser()
    private val importer = BillCsvImporter()
    private val zone = ZoneId.of("Asia/Shanghai")

    private fun suggestions(merchant: String): Map<String, ParsedDraft?> {
        val event = RawCaptureEvent(
            channel = CaptureChannel.NOTIFICATION, sourcePackage = "com.tencent.mm",
            title = "微信支付", content = "已向${merchant}付款23.60元", timestamp = 7300L
        )
        val csv = """
            微信支付账单明细,,,,,,,,,,
            微信昵称：[牧橙],,,,,,,,,,
            ----------------------微信支付账单明细列表--------------------,,,,,,,,,,
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2024-09-21 09:42:16,商户消费,$merchant,/,支出,23.60,零钱,支付成功,82673,90461,/
        """.trimIndent()
        return mapOf(
            "通知" to (notification.parse(event) as? ParseResult.Matched)?.draft,
            "文字" to speech.parseMultiple("${merchant}花了23.60元").singleOrNull(),
            "页面" to AccessibilityPageParser.parse("com.eg.android.AlipayGphone",
                listOf("✓ 支付成功", "¥23.60", merchant, "交易方式", "余额宝"), 7300L),
            "截图" to ocr.parseOcrLines(listOf("账单详情", merchant, "-23.60", "当前状态", "支付成功",
                "支付方式", "零钱"), zoneId = zone),
            "导入" to importer.parseCsv(csv, fileName = "fixture.csv", zoneId = zone).rows.singleOrNull()?.draft
        )
    }

    @Test fun categoryHintsAreConsistentAcrossSources() {
        val expectations = mapOf(
            "晴岫水电费" to "居家", "公寓洗衣机" to "居家", "青屿电信宽带" to "居家", "移动话费续缴" to "居家",
            "云梢书店" to "学习", "画帆打印店" to "学习", "辰木文具" to "学习", "霁穗校园一卡通" to "学习",
            "环城地铁" to "交通", "哈啰单车骑行" to "交通", "飞鹿打车" to "交通", "星堤铁路客运" to "交通",
            "禾岚面包店" to "餐饮", "霁穗食堂" to "餐饮", "风谷拉面" to "餐饮", "云麦饺子馆" to "餐饮",
            "瑞幸咖啡栖山店" to "饮品", "雪涧矿泉水" to "饮品", "风梨奶茶" to "饮品", "星巴克云洲店" to "饮品",
            "草木面膜店" to "日用", "袋装洗衣粉" to "日用", "便携移动电源" to "日用", "晨杏水果店" to "日用"
        )
        checkSources(expectations)
    }

    @Test fun carChargingAndHomeUtilitiesDoNotUseTheSameHint() {
        checkSources(mapOf(
            "新能源车充电费补缴" to "交通", "共享自行车充电费" to "交通",
            "公寓电费" to "居家", "合租水电费" to "居家"
        ))
    }

    @Test fun secondSetOfEverydayPurchases() {
        checkSources(mapOf(
            "香菇盖浇饭" to "餐饮", "寝室电费" to "居家", "桂花乌龙茶" to "饮品",
            "短途共享单车" to "交通", "数学错题本" to "学习", "清润牙膏" to "日用",
            "课堂讲义装订费" to "学习", "黑糖红豆小圆子" to "餐饮", "折叠晾衣架" to "居家",
            "榛果拿铁" to "饮品", "地铁单程票" to "交通", "轻柔纸巾" to "日用",
            "周末高铁票" to "交通", "青柚洗洁精" to "日用", "鲜虾瘦肉粥" to "餐饮",
            "感应床头台灯" to "居家", "英语阅读题集" to "学习", "黑芝麻豆浆" to "饮品",
            "寝室床帘" to "居家", "跨区拼车费" to "交通", "茉香奶绿" to "饮品",
            "蓝墨签字笔" to "学习", "菌汤小火锅" to "餐饮", "便携洗发水" to "日用",
            "香梨气泡水" to "饮品", "加厚洗脸巾" to "日用", "备考网课" to "学习",
            "鲜虾馄饨铺" to "餐饮", "夜间机场大巴" to "交通", "衣柜收纳箱" to "居家"
        ))
    }

    private fun checkSources(expectations: Map<String, String>) {
        val errors = mutableListOf<String>()
        for ((name, expected) in expectations) {
            for ((source, draft) in suggestions(name)) {
                if (draft?.amountCents != 2360L || draft.type != TransactionType.EXPENSE || draft.suggestedCategoryName != expected) {
                    errors += "$source/$name/${draft?.suggestedCategoryName}/${draft?.amountCents}"
                }
            }
        }
        assertEquals(errors.joinToString(), 0, errors.size)
    }

    /** 这一组用于描述初始分类效果；仅断言金额、类型、跨入口一致性及明确更正后的规则命中。 */
    @Test fun heldOutCategoryReview() {
        val samples = mapOf(
            "茉香奶茶" to "饮品", "浓缩冰咖啡" to "饮品", "鲜榨西柚汁" to "饮品",
            "青柠苏打水" to "饮品", "栀香茶拿铁" to "饮品", "海盐可可" to "饮品",
            "原味豆浆" to "饮品", "薄荷柠檬茶" to "饮品", "松岑食堂" to "餐饮",
            "香葱鸡蛋饼" to "餐饮", "菌菇焖鸡饭" to "餐饮", "酸汤米线" to "餐饮",
            "香辣烤冷面" to "餐饮", "青芹自助餐" to "餐饮", "虾仁小馄饨" to "餐饮",
            "南瓜发糕" to "餐饮", "山线巴士" to "交通", "单车次卡" to "交通",
            "城际网约车" to "交通", "高铁二等座" to "交通", "渡口船票" to "交通",
            "山口客运站" to "交通", "电动车充电桩" to "交通", "教案复印" to "学习",
            "英语词汇书" to "学习", "按动中性笔" to "学习", "实验记录纸" to "学习",
            "论文彩印费" to "学习", "线性代数网课" to "学习", "霁禾书店" to "学习",
            "静室自习卡" to "学习", "床上四件套" to "居家", "素色床帘" to "居家",
            "低枕枕芯" to "居家", "阳台置物架" to "居家", "亚麻床单" to "居家",
            "合租水费" to "居家", "硅胶防滑垫" to "居家", "竹浆抽纸" to "日用",
            "薄荷牙膏" to "日用", "洗衣凝珠补充装" to "日用", "细毛牙刷" to "日用",
            "独立装湿巾" to "日用", "温和洗手液" to "日用", "棉柔卫生巾" to "日用",
            "便携剃须刀" to "日用"
        )
        val categories = samples.values.distinct()
        val corrections = mutableListOf<MerchantRule>()
        var hits = 0
        for ((name, expected) in samples) {
            val drafts = suggestions(name).mapValues { (_, entry) -> requireNotNull(entry) }
            assertEquals(setOf(2360L), drafts.values.map { it.amountCents }.toSet())
            assertEquals(setOf(TransactionType.EXPENSE), drafts.values.map { it.type }.toSet())
            val answers = drafts.values.map { it.suggestedCategoryName }.toSet()
            val initial = answers.single()
            if (initial == expected) hits++ else {
                println("初次归类偏差 $name $expected $initial")
                val keyword = MerchantRuleMatcher.normalizeKeyword(drafts.getValue("通知").merchant)
                check(keyword.length >= 2)
                corrections += MerchantRule(
                    merchantKeyword = keyword, categoryId = categories.indexOf(expected).toLong() + 1, updatedAt = 1
                )
            }
        }
        var reused = 0
        for ((name, expected) in samples) {
            val learned = MerchantRuleMatcher.matchRule("$name（云屿店）", corrections) ?: continue
            assertEquals(expected, categories[learned.categoryId.toInt() - 1])
            reused++
        }
        println("首次一致 $hits/${samples.size}，更正后同名分店命中 $reused/${corrections.size}")
        assertEquals(corrections.size, reused)
    }
}
