package com.traceledger.app.domain.parser

import com.traceledger.app.domain.model.CaptureChannel

/**
 * 责任链第一环：防误记预过滤器（Anti-Noise Filter）。
 *
 * 拦截验证码、登录确认、营销优惠券、银行信贷/分期/储备金推销、权益福利广告以及不含金额的折叠聚合通知，
 * 避免产生垃圾账单。时间复杂度 O(K * L)，K 为噪声关键词数量，L 为文本长度。
 */
object AntiNoiseFilter {

    private val hardNoiseKeywords = listOf(
        // 1. 验证码与账单还款提醒
        "验证码", "动态码", "校验码", "确认码", "短信码",
        "登录确认", "安全验证", "请勿泄露",
        "信用额度", "额度调整", "账单已出", "到期还款日", "还款提醒",
        "申请进度", "积分兑换", "广告",
        // 2. 合规营销尾标与推销话术
        "退订", "回TD", "回复TD", "回复N", "回复R", "拒收请回复",
        "点击申请", "立即领取", "立即申请", "详询", "诚邀", "特邀", "尊享", "限时特惠", "开卡礼",
        // 3. 银行借贷 / 授信 / 分期 / 储备金推销
        "借款", "贷款", "借钱", "现金贷", "随借随还",
        "储备金", "备用金", "可以办理", "可办理", "办理一笔",
        "预审批", "授信", "提额", "可借", "可贷", "最高可",
        "年化", "年利率", "日利率", "账单分期", "分期礼", "专属额度", "免息期", "放款额度", "额度已批",
        // 4. 权益 / 福利 / 虚拟金诱导
        "权益", "体验金", "抵扣金", "立减金", "刷卡金", "还款金",
        "消费券", "满减券", "领券", "优惠券", "抽奖", "邀请您",
        "福利", "礼包", "好礼", "盲盒", "会员日", "免费领", "待领取", "速领", "过期作废",
        "现金红包", "红包已到账", "权益到账", "权益已到账"
    )

    // 微信折叠通知特征（如 "[3条]微信支付"）且不含明确数字金额时拦截
    private val aggregatedNotificationRegex = Regex("""^\[\d+条]""")
    private val anyAmountRegex = Regex("""\d+(?:\.\d{1,2})?""")
    private val smsPromoUrlRegex = Regex("""(?:https?://|t\.cn/|dwz\.|u\.10010|戳)""", RegexOption.IGNORE_CASE)
    private val cardTailMarkerRegex = Regex("""(?:尾号|借记卡|储蓄卡|信用卡|账号\*)\s*\*?\d{4}""")

    /**
     * @return 若判定为噪声，返回拦截原因；若允许进入规则解析，返回 null。
     */
    fun filterReason(event: RawCaptureEvent): String? {
        val text = event.combinedText.trim()
        if (text.isEmpty()) return "空通知内容"

        for (keyword in hardNoiseKeywords) {
            if (text.contains(keyword, ignoreCase = true)) {
                return "命中防误记黑名单关键词: $keyword"
            }
        }

        // 仅查询余额且无消费/收入/退款动作时拦截
        if (text.contains("余额为") && !hasMovementVerb(text)) {
            return "纯余额查询通知（无动账行为）"
        }

        // 含推广短链的短信（若不带具体卡尾号动账特征）直接作为广告拦截
        if ((event.channel == CaptureChannel.SMS || event.sourcePackage in RuleBasedPaymentParser.SMS_AND_BANK_PKGS) &&
            smsPromoUrlRegex.containsMatchIn(text) &&
            !cardTailMarkerRegex.containsMatchIn(text)
        ) {
            return "含营销推广链接短信"
        }

        // 折叠聚合摘要且不带金额（如 "[2条]微信支付：微信支付凭证"）
        if (aggregatedNotificationRegex.containsMatchIn(event.content.trim()) &&
            !anyAmountRegex.containsMatchIn(event.content.replace(aggregatedNotificationRegex, ""))
        ) {
            return "系统折叠聚合通知（缺失具体金额）"
        }

        return null
    }

    private fun hasMovementVerb(text: String): Boolean {
        val verbs = listOf("消费", "支出", "付款", "支付", "扣款", "转出", "收入", "入账", "收款", "转入", "退款")
        return verbs.any { text.contains(it) }
    }
}
