package com.traceledger.app.core.designsystem

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * TraceLedger 7 套精选高定主题预设（融合 Linear 静曜设计语言 + Stringers 核验色板）：
 * 4 套深色 OLED / 暖黑主题 + 3 套浅色苹果原生 / 暖纸主题。
 */
enum class TraceThemePreset(
    val displayName: String,
    val subtitle: String,
    val slug: String,
    val isDark: Boolean
) {
    CALMER_INDIGO(
        displayName = "静曜靛蓝",
        subtitle = "Calmer Dark · 暖近黑画布 + 7% 极细线 + 克制靛蓝",
        slug = "calmer-indigo",
        isDark = true
    ),
    GRAPHITE_QUERY(
        displayName = "石墨仪器",
        subtitle = "Graphite Query · 24dp 微网格 + 青绿主控",
        slug = "graphite-query",
        isDark = true
    ),
    LUNAR_LEDGER(
        displayName = "月影账本",
        subtitle = "Lunar Ledger · 纯黑 OLED + 点线引导等宽账目",
        slug = "lunar-ledger",
        isDark = true
    ),
    ONYX_CHAPTERS(
        displayName = "曜石极简",
        subtitle = "Onyx Chapters · 纯黑高对比黑白无彩噪",
        slug = "onyx-chapters",
        isDark = true
    ),
    NATIVE_GLASS(
        displayName = "原生毛玻璃",
        subtitle = "Native · 暖白画布 + 悬浮玻璃 + 琥珀点缀",
        slug = "native",
        isDark = false
    ),
    PORCELAIN_DECK(
        displayName = "暖瓷叠卡",
        subtitle = "Porcelain Deck · 1pt 细线纯白卡 + 陶土橙",
        slug = "porcelain-deck",
        isDark = false
    ),
    LINEN_COBALT(
        displayName = "亚麻钴蓝",
        subtitle = "Linen Cobalt · 暖亚麻柔沙纸感 + 钴蓝交互",
        slug = "linen-cobalt",
        isDark = false
    )
}

/**
 * TraceLedger 全站语义色彩令牌。
 * 融合 Linear Calmer Refresh 视觉纪律：
 * - 层级依赖暖近黑底与极低透明度白边（7% white）；
 * - 强调色整屏最多 1–2 处焦点；语义色严格收束在微点、状态符号与收入数字中。
 */
@Immutable
data class TraceColorTokens(
    val background: Color,
    val surface: Color,
    val surfaceSub: Color,
    val glassBar: Color,
    val inkPrimary: Color,
    val inkSecondary: Color,
    val inkMuted: Color,
    val hairline: Color,
    val topHighlight: Color,
    val primaryCtaBg: Color,
    val primaryCtaText: Color,
    val accentTeal: Color,
    val accentSoft: Color,
    val incomeGreen: Color,
    val warningRed: Color,
    val warnAmber: Color,
    val chartSeries: List<Color>,
    val isDark: Boolean,
    val gridLineColor: Color = Color.Transparent,
    val showBlueprintGrid: Boolean = false,
    val showDottedLeader: Boolean = false
)

// 0. Dark · Calmer Indigo（默认融合主风格：暖近黑 #0E0E10 + 7% 白细线 + 极度克制的 #5E6AD2 / #8F98F5 靛蓝）
val CalmerIndigoColors = TraceColorTokens(
    background = Color(0xFF0E0E10),
    surface = Color(0xFF161618),
    surfaceSub = Color(0xFF1D1D20),
    glassBar = Color(0xC2161618),
    inkPrimary = Color(0xFFEDEDEF),
    inkSecondary = Color(0xFFA0A0A8),
    inkMuted = Color(0xFF75757D),
    hairline = Color(0x12FFFFFF),       // 7% white
    topHighlight = Color(0x1AFFFFFF),   // 10% top specular edge
    primaryCtaBg = Color(0xFF5E6AD2),   // Calmer Indigo 主控（全屏仅焦点处）
    primaryCtaText = Color(0xFFF7F7FA),
    accentTeal = Color(0xFF8F98F5),     // Indigo 亮字 / 活跃标识
    accentSoft = Color(0x215E6AD2),     // 13% Indigo 柔底
    incomeGreen = Color(0xFF4CB782),    // 语义 ok 绿
    warningRed = Color(0xFFF2784B),     // 语义 urgent 珊瑚橙红
    warnAmber = Color(0xFFF0BF4C),      // 语义 warn 琥珀
    chartSeries = listOf(
        Color(0xFF5E6AD2),
        Color(0xFF8F98F5),
        Color(0xFF4CB782),
        Color(0xFFF0BF4C),
        Color(0xFFF2784B),
        Color(0xFF75757D)
    ),
    isDark = true,
    showBlueprintGrid = false,
    showDottedLeader = false
)

// 1. Dark · Graphite Query（深色石墨精密仪器 + 24dp 0.5dp 微弱制图方格网 + 青绿主控）
val GraphiteQueryColors = TraceColorTokens(
    background = Color(0xFF121315),
    surface = Color(0xFF1B1C1F),
    surfaceSub = Color(0xFF25272B),
    glassBar = Color(0xCC191A1E),
    inkPrimary = Color(0xFFF5F5F3),
    inkSecondary = Color(0xFF94989E),
    inkMuted = Color(0xFF5D6168),
    hairline = Color(0x18FFFFFF),
    topHighlight = Color(0x16FFFFFF),
    primaryCtaBg = Color(0xFF22B8CF),
    primaryCtaText = Color(0xFF072328),
    accentTeal = Color(0xFF22B8CF),
    accentSoft = Color(0x2622B8CF),
    incomeGreen = Color(0xFF4CB782),
    warningRed = Color(0xFFF2784B),
    warnAmber = Color(0xFFF0BF4C),
    chartSeries = listOf(
        Color(0xFF22B8CF),
        Color(0xFFF5F5F3),
        Color(0xFF818CF8),
        Color(0xFFF0BF4C),
        Color(0xFF94A3B8),
        Color(0xFF52525B)
    ),
    isDark = true,
    gridLineColor = Color(0x142A3236),
    showBlueprintGrid = true,
    showDottedLeader = false
)

// 2. Dark · Lunar Ledger（纯黑 OLED 等宽账本 + 点线引导明细）
val LunarLedgerColors = TraceColorTokens(
    background = Color(0xFF000000),
    surface = Color(0xFF111112),
    surfaceSub = Color(0xFF1C1C1E),
    glassBar = Color(0xCC0D0D0F),
    inkPrimary = Color(0xFFFFFFFF),
    inkSecondary = Color(0xFF8C8C8C),
    inkMuted = Color(0xFF545458),
    hairline = Color(0x18FFFFFF),
    topHighlight = Color(0x14FFFFFF),
    primaryCtaBg = Color(0xFFFFFFFF),
    primaryCtaText = Color(0xFF000000),
    accentTeal = Color(0xFFE6E6E3),
    accentSoft = Color(0x1FFFFFFF),
    incomeGreen = Color(0xFF4CB782),
    warningRed = Color(0xFFF2784B),
    warnAmber = Color(0xFFF0BF4C),
    chartSeries = listOf(
        Color(0xFFFFFFFF),
        Color(0xFFBDBDBA),
        Color(0xFF4CB782),
        Color(0xFF8C8C8C),
        Color(0xFF5C5C60),
        Color(0xFF3A3A3D)
    ),
    isDark = true,
    showBlueprintGrid = false,
    showDottedLeader = true
)

// 3. Dark · Onyx Chapters（高对比纯黑 OLED 极简，黑白层级分明）
val OnyxChaptersColors = TraceColorTokens(
    background = Color(0xFF000000),
    surface = Color(0xFF17171A),
    surfaceSub = Color(0xFF2E2E31),
    glassBar = Color(0xCC141417),
    inkPrimary = Color(0xFFF2F2F4),
    inkSecondary = Color(0xFF9A9AA0),
    inkMuted = Color(0xFF636369),
    hairline = Color(0x1AFFFFFF),
    topHighlight = Color(0x1AFFFFFF),
    primaryCtaBg = Color(0xFFFFFFFF),
    primaryCtaText = Color(0xFF000000),
    accentTeal = Color(0xFFF2F2F4),
    accentSoft = Color(0x22FFFFFF),
    incomeGreen = Color(0xFF4CB782),
    warningRed = Color(0xFFF2784B),
    warnAmber = Color(0xFFF0BF4C),
    chartSeries = listOf(
        Color(0xFFFFFFFF),
        Color(0xFFA1A1AA),
        Color(0xFF71717A),
        Color(0xFF52525B),
        Color(0xFF3F3F46),
        Color(0xFF27272A)
    ),
    isDark = true
)

// 4. Light · Native（苹果原生暖白毛玻璃 + 克制琥珀强调）
val NativeGlassColors = TraceColorTokens(
    background = Color(0xFFF6F6F4),
    surface = Color(0xFFFFFFFF),
    surfaceSub = Color(0xFFECECE9),
    glassBar = Color(0xD4FFFFFF),
    inkPrimary = Color(0xFF111113),
    inkSecondary = Color(0xFF6B6B70),
    inkMuted = Color(0xFFA3A3A8),
    hairline = Color(0x140B0B0D),
    topHighlight = Color(0x99FFFFFF),
    primaryCtaBg = Color(0xFF111113),
    primaryCtaText = Color(0xFFFFFFFF),
    accentTeal = Color(0xFFB4791F),
    accentSoft = Color(0x1EB4791F),
    incomeGreen = Color(0xFF0D9488),
    warningRed = Color(0xFFDC2626),
    warnAmber = Color(0xFFD97706),
    chartSeries = listOf(
        Color(0xFFB4791F),
        Color(0xFF18181B),
        Color(0xFF0D9488),
        Color(0xFF64748B),
        Color(0xFF94A3B8),
        Color(0xFFD4D4D8)
    ),
    isDark = false
)

// 5. Light · Porcelain Deck（暖瓷纸感 + 1pt 细线纯白卡 + 陶土橙点缀）
val PorcelainDeckColors = TraceColorTokens(
    background = Color(0xFFF7F5F0),
    surface = Color(0xFFFFFFFF),
    surfaceSub = Color(0xFFECEAE5),
    glassBar = Color(0xD9FFFFFF),
    inkPrimary = Color(0xFF111111),
    inkSecondary = Color(0xFF6A6762),
    inkMuted = Color(0xFFA5A19A),
    hairline = Color(0x18111111),
    topHighlight = Color.Transparent,
    primaryCtaBg = Color(0xFF111111),
    primaryCtaText = Color(0xFFFFFFFF),
    accentTeal = Color(0xFFD9714E),
    accentSoft = Color(0x20D9714E),
    incomeGreen = Color(0xFF0D9488),
    warningRed = Color(0xFFDC2626),
    warnAmber = Color(0xFFD97706),
    chartSeries = listOf(
        Color(0xFFD9714E),
        Color(0xFF111111),
        Color(0xFF0D9488),
        Color(0xFF78716C),
        Color(0xFFA8A29E),
        Color(0xFFD6D3D1)
    ),
    isDark = false
)

// 6. Light · Linen Cobalt（暖亚麻纸面 + 柔沙分组卡 + 钴蓝交互主色）
val LinenCobaltColors = TraceColorTokens(
    background = Color(0xFFFBF4EC),
    surface = Color(0xFFF3EAE0),
    surfaceSub = Color(0xFFE9DFD5),
    glassBar = Color(0xDCFBF4EC),
    inkPrimary = Color(0xFF1C1917),
    inkSecondary = Color(0xFF6E655E),
    inkMuted = Color(0xFFA89E96),
    hairline = Color(0xFFDFD3C6),
    topHighlight = Color.Transparent,
    primaryCtaBg = Color(0xFF2E5AD8),
    primaryCtaText = Color(0xFFFFFFFF),
    accentTeal = Color(0xFF2E5AD8),
    accentSoft = Color(0x1E2E5AD8),
    incomeGreen = Color(0xFF0F766E),
    warningRed = Color(0xFFDC2626),
    warnAmber = Color(0xFFD97706),
    chartSeries = listOf(
        Color(0xFF2E5AD8),
        Color(0xFF1C1917),
        Color(0xFF0F766E),
        Color(0xFFD97706),
        Color(0xFF78716C),
        Color(0xFFB5ABA2)
    ),
    isDark = false
)

// 向后兼容原有常量引用
val LightTraceColors = NativeGlassColors
val DarkTraceColors = CalmerIndigoColors

fun TraceThemePreset.toColorTokens(): TraceColorTokens = when (this) {
    TraceThemePreset.CALMER_INDIGO -> CalmerIndigoColors
    TraceThemePreset.GRAPHITE_QUERY -> GraphiteQueryColors
    TraceThemePreset.LUNAR_LEDGER -> LunarLedgerColors
    TraceThemePreset.ONYX_CHAPTERS -> OnyxChaptersColors
    TraceThemePreset.NATIVE_GLASS -> NativeGlassColors
    TraceThemePreset.PORCELAIN_DECK -> PorcelainDeckColors
    TraceThemePreset.LINEN_COBALT -> LinenCobaltColors
}
