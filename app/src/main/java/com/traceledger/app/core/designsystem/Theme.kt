package com.traceledger.app.core.designsystem

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

val LocalTraceColors = staticCompositionLocalOf { CalmerIndigoColors }
val LocalTraceThemePreset = staticCompositionLocalOf { TraceThemePreset.CALMER_INDIGO }

@Composable
fun TraceLedgerTheme(
    preset: TraceThemePreset = TraceThemePreset.CALMER_INDIGO,
    content: @Composable () -> Unit
) {
    val traceColors = preset.toColorTokens()
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !traceColors.isDark
            controller.isAppearanceLightNavigationBars = !traceColors.isDark
        }
    }

    val m3Scheme = if (traceColors.isDark) {
        darkColorScheme(
            primary = traceColors.primaryCtaBg,
            onPrimary = traceColors.primaryCtaText,
            secondary = traceColors.accentTeal,
            background = traceColors.background,
            onBackground = traceColors.inkPrimary,
            surface = traceColors.surface,
            onSurface = traceColors.inkPrimary,
            error = traceColors.warningRed
        )
    } else {
        lightColorScheme(
            primary = traceColors.primaryCtaBg,
            onPrimary = traceColors.primaryCtaText,
            secondary = traceColors.accentTeal,
            background = traceColors.background,
            onBackground = traceColors.inkPrimary,
            surface = traceColors.surface,
            onSurface = traceColors.inkPrimary,
            error = traceColors.warningRed
        )
    }

    CompositionLocalProvider(
        LocalTraceColors provides traceColors,
        LocalTraceThemePreset provides preset
    ) {
        MaterialTheme(
            colorScheme = m3Scheme,
            typography = TraceTypography.materialTypography,
            content = content
        )
    }
}

/**
 * Graphite Query 专属 24dp 0.5dp 微弱制图方格网背景修饰符（其他主题下零开销空操作）。
 */
fun Modifier.traceThemeCanvasBackground(colors: TraceColorTokens): Modifier =
    this.drawBehind {
        drawRect(colors.background)
        if (colors.showBlueprintGrid) {
            val step = 24.dp.toPx()
            val stroke = 0.6.dp.toPx()
            var x = step
            while (x < size.width) {
                drawLine(colors.gridLineColor, Offset(x, 0f), Offset(x, size.height), stroke)
                x += step
            }
            var y = step
            while (y < size.height) {
                drawLine(colors.gridLineColor, Offset(0f, y), Offset(size.width, y), stroke)
                y += step
            }
        }
    }
