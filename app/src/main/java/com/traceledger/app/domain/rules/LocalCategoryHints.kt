package com.traceledger.app.domain.rules

import com.traceledger.app.domain.model.TransactionType

/**
 * 通知、文本、支付页面、截图和账单文件共用的初始分类。
 * 先按交易类型和明确的商品词判定，再参考平台分类；用户的商户规则由入账层优先采用。
 * 关键词按词组判断，避免把水电费、面膜、洗衣粉、移动电源当成饮料、餐食或话费。
 */
internal object LocalCategoryHints {
    private val vehicleEnergy = listOf("车充电", "充电桩", "充电站", "换电站")
    private val household = listOf(
        "话费", "水电", "水费", "电费", "燃气费", "天然气费", "物业", "房租", "宽带", "洗衣机", "干衣机",
        "中国移动", "联通", "电信", "icloud", "房贷", "家居", "家具", "家纺", "床品",
        "床帘", "床单", "被套", "床垫", "枕头", "被子", "晾衣", "衣架", "窗帘", "收纳", "置物架", "台灯",
        "夜灯", "灯泡", "插座", "排插", "电扇", "风扇", "空调", "网费", "热水器"
    )
    private val drinks = listOf(
        "咖啡", "饮品", "饮料", "瑞幸", "luckin", "星巴克", "霸王茶姬", "蜜雪", "喜茶", "奈雪", "库迪",
        "coco", "茶百道", "古茗", "奶茶", "果茶", "茶饮", "茶馆", "可乐", "瓶水", "矿泉水", "纯净水",
        "苏打水", "气泡水", "柠檬水", "果汁", "鲜榨", "拿铁", "摩卡", "卡布奇诺", "冷萃",
        "乌龙茶", "绿茶", "红茶", "柠檬茶", "花茶", "奶绿", "奶盖", "豆浆", "豆奶", "酸奶", "鲜奶", "牛奶",
        "牛乳", "奶昔", "冰沙", "汽水", "椰汁", "椰乳", "冰饮", "酸梅汤", "红牛"
    )
    private val meals = listOf(
        "食堂", "饭", "餐饮", "早餐", "午餐", "晚餐", "快餐", "餐厅", "家常菜", "麦当劳", "金拱门", "肯德基",
        "subway", "赛百味", "必胜客", "萨莉亚", "德克士", "火锅", "烧烤", "鸡排", "小吃", "寿司", "寿喜烧",
        "盒马", "炸鸡", "烤鸭", "零食", "外卖", "饿了么", "面包", "面馆", "拉面", "面条", "小面", "牛肉面",
        "拌面", "方便面", "炒面", "米粉", "螺蛳粉", "酸辣粉", "饺子", "馄饨", "麻辣烫", "包子", "汉堡",
        "粥", "汤圆", "小圆子", "甜品", "甜点", "卤味", "蛋糕", "烘焙", "便当", "沙拉", "三明治", "披萨",
        "煎饼", "肉夹馍", "烤肉", "烧麦", "炒菜", "麻辣香锅", "烤鱼", "烤串", "米线", "关东煮", "饼干"
    )
    private val travel = listOf(
        "地铁", "公交", "交运", "打车", "滴滴", "出行", "哈啰", "单车", "骑行", "铁路", "高铁", "12306",
        "中铁网络", "公共汽车", "加油", "车费", "出租车", "停车费", "停车场", "大巴", "汽车票",
        "火车票", "机票", "车票", "客运", "航班", "交通卡", "网约车", "顺风车", "拼车", "巴士",
        "轮渡", "过路费", "高速费", "通行费", "共享电动车"
    )
    private val study = listOf(
        "书店", "买书", "图书", "书本", "教材", "学费", "校园卡", "一卡通", "课程", "文具", "打印", "图文",
        "印萌", "考试", "复印", "知网", "资料", "计算机学会", "ccf", "autodl", "智谱", "glm", "chatgpt",
        "openai", "claude", "github", "cursor", "试卷", "讲义", "装订", "学杂费", "教辅", "习题", "题集",
        "错题", "题库", "真题", "网课", "考研", "报名费", "四六级", "培训费", "研讨会", "词典", "字典",
        "笔记本", "草稿纸", "活页", "签字笔", "铅笔", "钢笔", "中性笔", "荧光笔", "圆珠笔", "笔芯", "墨水",
        "橡皮擦", "自习室", "学术", "期刊", "论文", "听力", "书籍"
    )

    /** 无法确定时沿用日用分类，保留用户单笔更正的机会。 */
    fun suggest(
        merchant: String,
        type: TransactionType,
        detail: String = "",
        platformCategory: String = ""
    ): String {
        if (type == TransactionType.INCOME) return "收入"
        if (type == TransactionType.TRANSFER) return "转账"
        val name = merchant.trim().lowercase()
        val text = "$name ${detail.lowercase()}"
        return when {
            // 先辨认车辆充电场景，再匹配包含“电费”的水电账单。
            vehicleEnergy.any { it in text } -> "交通"
            household.any { it in text } -> "居家"
            drinks.any { it in text } || name == "水" || name == "茶" || name == "dq" -> "饮品"
            meals.any { it in text } || name == "面" || name == "粉" -> "餐饮"
            travel.any { it in text } -> "交通"
            study.any { it in text } || name.endsWith("大学") || name == "书" -> "学习"
            "餐饮" in platformCategory -> "餐饮"
            "交通" in platformCategory -> "交通"
            "教育" in platformCategory -> "学习"
            "家居" in platformCategory || "住房" in platformCategory -> "居家"
            else -> "日用"
        }
    }
}
