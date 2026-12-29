package com.traceledger.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.traceledger.app.TraceLedgerApplication
import com.traceledger.app.core.common.RateBook
import com.traceledger.app.core.designsystem.GroupedSurfaceCard
import com.traceledger.app.core.designsystem.InsetDivider
import com.traceledger.app.core.designsystem.LocalTraceColors
import com.traceledger.app.core.designsystem.TraceIcons
import com.traceledger.app.core.designsystem.TraceTypography
import com.traceledger.app.core.designsystem.applePressable
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 记账偏好只占一行。需要核对时再显示更新时间、报价来源、自动更新与各币种折算价。 */
@Composable
internal fun ExchangeRatePreference() {
    val store = (LocalContext.current.applicationContext as TraceLedgerApplication).exchangeRates
    val state by store.ui.collectAsState()
    val book = state.book
    val expired = book != null && book.asOf.isBefore(LocalDate.now().minusDays(3))
    val label = when {
        state.loading -> "更新中"
        book == null -> "暂无报价"
        expired -> "报价已过期"
        state.failed || book.stale -> "使用缓存"
        else -> book.asOf.toString()
    }
    var visible by rememberSaveable { mutableStateOf(false) }
    PreferenceLine("外币参考汇率", { visible = true }, value = label)
    if (!visible) return
    val colors = LocalTraceColors.current
    Dialog(onDismissRequest = { visible = false }) {
        GroupedSurfaceCard {
            Row(
                Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("外币参考汇率", Modifier.weight(1f), style = TraceTypography.titleMedium, color = colors.inkPrimary)
                Box(Modifier.size(48.dp).applePressable { visible = false }, contentAlignment = Alignment.Center) {
                    Icon(TraceIcons.Close, "关闭", Modifier.size(20.dp), tint = colors.inkSecondary)
                }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                PreferenceSwitch("自动更新", "从本站获取 Frankfurter 报价，不上传账单", state.automatic, store::setAutomatic)
                InsetDivider(startIndent = 16.dp)
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (book != null) {
                        val fetched = Instant.ofEpochSecond(book.fetchedAt).atZone(ZoneId.systemDefault())
                            .format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
                        Text("报价日 ${book.asOf} · 获取于 $fetched", color = colors.inkSecondary,
                            style = TraceTypography.metaCaption)
                    }
                    val hint = when {
                        state.loading -> "正在更新参考汇率…"
                        book == null -> "暂无可用汇率。没有人民币实扣金额的外币账单请先核对后补记。"
                        expired -> "报价已过期，仅用于匹配历史交易。"
                        state.failed || book.stale -> "最新报价暂不可用，保留上次获取的汇率。"
                        else -> null
                    }
                    if (hint != null) Text(hint, color = colors.inkSecondary, style = TraceTypography.bodySecondary)
                    if (book != null) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("1 单位外币", style = TraceTypography.metaCaption, color = colors.inkMuted)
                            Text("折合人民币（元）", style = TraceTypography.metaCaption, color = colors.inkMuted)
                        }
                        RateBook.currencies.forEach { (code, name) ->
                            val rate = book.latest.getValue(code).setScale(6, RoundingMode.HALF_UP)
                                .stripTrailingZeros().toPlainString()
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("$name · $code", Modifier.weight(1f), style = TraceTypography.bodySecondary,
                                    color = colors.inkPrimary)
                                Text(rate, style = TraceTypography.listAmount, color = colors.inkPrimary)
                            }
                        }
                    }
                    Text("优先采用银行提供的人民币金额。仅有外币时按交易日折算，缺报价最多往前查 3 天。更新不改变已入账记录。",
                        style = TraceTypography.metaCaption, color = colors.inkSecondary)
                }
            }
            InsetDivider(startIndent = 16.dp)
            Box(
                Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    .applePressable { if (!state.loading) store.refresh(manual = true) },
                contentAlignment = Alignment.Center
            ) {
                Text(if (state.loading) "更新中…" else "立即更新", color = colors.accentTeal,
                    style = TraceTypography.sectionLabel)
            }
        }
    }
}
