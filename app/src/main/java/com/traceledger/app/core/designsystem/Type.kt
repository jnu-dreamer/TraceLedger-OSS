package com.traceledger.app.core.designsystem

import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.traceledger.app.R

/**
 * TraceLedger 饱满中文可变字体族（打包开源 NotoSansSC-VF.ttf，Android API 29+ 原生支持精确 wght 轴）：
 * 彻底解决 ColorOS / 系统默认中文字体在 Medium(500) 静默回退为 400 细丝体的问题。
 */
@OptIn(ExperimentalTextApi::class)
val TraceFontFamily: FontFamily = FontFamily(
    Font(
        resId = R.font.noto_sans_sc_vf,
        weight = FontWeight.Normal,
        variationSettings = FontVariation.Settings(FontVariation.weight(520))
    ),
    Font(
        resId = R.font.noto_sans_sc_vf,
        weight = FontWeight.Medium,
        variationSettings = FontVariation.Settings(FontVariation.weight(580))
    ),
    Font(
        resId = R.font.noto_sans_sc_vf,
        weight = FontWeight.SemiBold,
        variationSettings = FontVariation.Settings(FontVariation.weight(660))
    ),
    Font(
        resId = R.font.noto_sans_sc_vf,
        weight = FontWeight.Bold,
        variationSettings = FontVariation.Settings(FontVariation.weight(740))
    ),
    Font(
        resId = R.font.noto_sans_sc_vf,
        weight = FontWeight.ExtraBold,
        variationSettings = FontVariation.Settings(FontVariation.weight(800))
    )
)

/**
 * TraceLedger 全站字阶系统（饱满字重阶梯 + `tnum` 等宽数字 + 居中行高基线）。
 */
@Immutable
object TraceTypography {

    @Suppress("DEPRECATION")
    private val CleanPlatformStyle = PlatformTextStyle(includeFontPadding = false)

    private val BalancedLineHeight = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.None
    )

    // 一屏唯一核心大数字（ExtraBold 800 + tabular）
    val displayAmount = TextStyle(
        fontFamily = TraceFontFamily,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 38.sp,
        lineHeight = 44.sp,
        letterSpacing = (-0.025).em,
        fontFeatureSettings = "tnum",
        platformStyle = CleanPlatformStyle,
        lineHeightStyle = BalancedLineHeight
    )

    val displayAmountFraction = TextStyle(
        fontFamily = TraceFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 25.sp,
        fontFeatureSettings = "tnum",
        platformStyle = CleanPlatformStyle,
        lineHeightStyle = BalancedLineHeight
    )

    // 中文页面大标题（Bold 740 · 饱满有分量）
    val titleLarge = TextStyle(
        fontFamily = TraceFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 25.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.3).sp,
        platformStyle = CleanPlatformStyle,
        lineHeightStyle = BalancedLineHeight
    )

    // 面板/二级页标题
    val titleMedium = TextStyle(
        fontFamily = TraceFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.01).em,
        platformStyle = CleanPlatformStyle,
        lineHeightStyle = BalancedLineHeight
    )

    // 列表主名称 / 关键条目（SemiBold 660）
    val bodyPrimary = TextStyle(
        fontFamily = TraceFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 21.sp,
        letterSpacing = 0.002.em,
        platformStyle = CleanPlatformStyle,
        lineHeightStyle = BalancedLineHeight
    )

    // 正文与说明（Medium 580）
    val bodySecondary = TextStyle(
        fontFamily = TraceFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.002.em,
        platformStyle = CleanPlatformStyle,
        lineHeightStyle = BalancedLineHeight
    )

    // 列表右对齐金额（Bold 740 · tabular）
    val listAmount = TextStyle(
        fontFamily = TraceFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 15.5.sp,
        lineHeight = 21.sp,
        letterSpacing = (-0.01).em,
        fontFeatureSettings = "tnum",
        platformStyle = CleanPlatformStyle,
        lineHeightStyle = BalancedLineHeight
    )

    // 分组标题 / 标签（SemiBold 660）
    val sectionLabel = TextStyle(
        fontFamily = TraceFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.003.em,
        fontFeatureSettings = "tnum",
        platformStyle = CleanPlatformStyle,
        lineHeightStyle = BalancedLineHeight
    )

    // 副标题 / 次要说明（Normal -> 实际 wght 520 · 清晰饱满不发虚）
    val metaCaption = TextStyle(
        fontFamily = TraceFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.5.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.003.em,
        fontFeatureSettings = "tnum",
        platformStyle = CleanPlatformStyle,
        lineHeightStyle = BalancedLineHeight
    )

    // 含中文的数字指标/对比标签（SemiBold 660 + tnum）
    val monoCaption = TextStyle(
        fontFamily = TraceFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.5.sp,
        lineHeight = 17.sp,
        fontFeatureSettings = "tnum",
        platformStyle = CleanPlatformStyle,
        lineHeightStyle = BalancedLineHeight
    )

    // 纯 ASCII 编号、规则 ID、图轴刻度与快捷键帽专用等宽体
    val codeCaption = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
        fontFeatureSettings = "tnum",
        platformStyle = CleanPlatformStyle,
        lineHeightStyle = BalancedLineHeight
    )

    // 供 MaterialTheme 统管 M3 AlertDialog / OutlinedTextField 等默认控件字体，防止回退成系统细体
    val materialTypography = Typography(
        titleLarge = titleLarge,
        titleMedium = titleMedium,
        bodyLarge = bodyPrimary,
        bodyMedium = bodySecondary,
        bodySmall = metaCaption,
        labelLarge = sectionLabel,
        labelMedium = monoCaption
    )
}
