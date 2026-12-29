package com.traceledger.app.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * 全站零 Emoji 的统一 1.75dp 描边、圆角端点线性矢量图标库（Lucide / SF 风格）。
 */
object TraceIcons {

    private fun strokeIcon(
        name: String,
        strokeWidth: Float = 1.75f,
        builder: ImageVector.Builder.() -> Unit
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply(builder).build()

    private fun ImageVector.Builder.strokePath(
        strokeWidth: Float = 1.75f,
        pathBuilder: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit
    ) {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = strokeWidth,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = pathBuilder
        )
    }

    val Ledger: ImageVector by lazy {
        strokeIcon("Ledger") {
            strokePath {
                moveTo(5f, 4f); lineTo(19f, 4f)
                quadTo(21f, 4f, 21f, 6f); lineTo(21f, 18f)
                quadTo(21f, 20f, 19f, 20f); lineTo(5f, 20f)
                quadTo(3f, 20f, 3f, 18f); lineTo(3f, 6f)
                quadTo(3f, 4f, 5f, 4f); close()
                moveTo(7f, 9f); lineTo(17f, 9f)
                moveTo(7f, 14f); lineTo(13f, 14f)
            }
        }
    }

    val Insights: ImageVector by lazy {
        strokeIcon("Insights") {
            strokePath {
                moveTo(4f, 4f); lineTo(4f, 20f); lineTo(20f, 20f)
                moveTo(9f, 16f); lineTo(9f, 12f)
                moveTo(14f, 16f); lineTo(14f, 7f)
                moveTo(19f, 16f); lineTo(19f, 10f)
            }
        }
    }

    val Wallet: ImageVector by lazy {
        strokeIcon("Wallet") {
            strokePath {
                moveTo(4f, 7f); lineTo(20f, 7f)
                quadTo(21f, 7f, 21f, 8f); lineTo(21f, 18f)
                quadTo(21f, 19f, 20f, 19f); lineTo(4f, 19f)
                quadTo(3f, 19f, 3f, 18f); lineTo(3f, 8f)
                quadTo(3f, 7f, 4f, 7f); close()
                moveTo(3f, 7f); lineTo(6f, 4.5f); lineTo(17f, 4.5f)
                moveTo(16f, 13f); lineTo(18f, 13f)
            }
        }
    }

    val Settings: ImageVector by lazy {
        strokeIcon("Settings") {
            strokePath {
                moveTo(4f, 7f); lineTo(20f, 7f)
                moveTo(4f, 12f); lineTo(20f, 12f)
                moveTo(4f, 17f); lineTo(20f, 17f)
                moveTo(9f, 5f); lineTo(9f, 9f)
                moveTo(15f, 10f); lineTo(15f, 14f)
                moveTo(11f, 15f); lineTo(11f, 19f)
            }
        }
    }

    val Person: ImageVector by lazy {
        strokeIcon("Person") {
            strokePath {
                moveTo(15.75f, 7f)
                arcToRelative(3.75f, 3.75f, 0f, true, true, -7.5f, 0f)
                arcToRelative(3.75f, 3.75f, 0f, true, true, 7.5f, 0f)
                moveTo(4.5f, 20.5f)
                curveTo(4.5f, 12.2f, 19.5f, 12.2f, 19.5f, 20.5f)
            }
        }
    }

    val Gear: ImageVector by lazy {
        strokeIcon("Gear") {
            strokePath {
                moveTo(9.5f, 2.5f); lineTo(14.5f, 2.5f); lineTo(15.2f, 5f)
                lineTo(16.7f, 5.9f); lineTo(19.3f, 5.3f); lineTo(21.7f, 9.4f)
                lineTo(19.8f, 11.2f); lineTo(19.8f, 12.8f); lineTo(21.7f, 14.6f)
                lineTo(19.3f, 18.7f); lineTo(16.7f, 18.1f); lineTo(15.2f, 19f)
                lineTo(14.5f, 21.5f); lineTo(9.5f, 21.5f); lineTo(8.8f, 19f)
                lineTo(7.3f, 18.1f); lineTo(4.7f, 18.7f); lineTo(2.3f, 14.6f)
                lineTo(4.2f, 12.8f); lineTo(4.2f, 11.2f); lineTo(2.3f, 9.4f)
                lineTo(4.7f, 5.3f); lineTo(7.3f, 5.9f); lineTo(8.8f, 5f); close()
                moveTo(15.5f, 12f)
                arcToRelative(3.5f, 3.5f, 0f, true, true, -7f, 0f)
                arcToRelative(3.5f, 3.5f, 0f, true, true, 7f, 0f)
            }
        }
    }

    val ImportBills: ImageVector by lazy {
        strokeIcon("ImportBills") {
            strokePath {
                moveTo(12f, 3f); lineTo(12f, 15f)
                moveTo(7.5f, 10.5f); lineTo(12f, 15f); lineTo(16.5f, 10.5f)
                moveTo(3.5f, 14f); lineTo(3.5f, 18f)
                quadTo(3.5f, 20.5f, 6f, 20.5f); lineTo(18f, 20.5f)
                quadTo(20.5f, 20.5f, 20.5f, 18f); lineTo(20.5f, 14f)
            }
        }
    }

    val ImageScan: ImageVector by lazy {
        strokeIcon("ImageScan") {
            strokePath {
                moveTo(3f, 8f); lineTo(3f, 5f); quadTo(3f, 3f, 5f, 3f); lineTo(8f, 3f)
                moveTo(16f, 3f); lineTo(19f, 3f); quadTo(21f, 3f, 21f, 5f); lineTo(21f, 8f)
                moveTo(21f, 16f); lineTo(21f, 19f); quadTo(21f, 21f, 19f, 21f); lineTo(16f, 21f)
                moveTo(8f, 21f); lineTo(5f, 21f); quadTo(3f, 21f, 3f, 19f); lineTo(3f, 16f)
                moveTo(6f, 16f); lineTo(10f, 12f); lineTo(12.5f, 14.5f)
                lineTo(15.5f, 11.5f); lineTo(18f, 14f)
                moveTo(15.5f, 8f); arcToRelative(1.25f, 1.25f, 0f, true, true, -2.5f, 0f)
                arcToRelative(1.25f, 1.25f, 0f, true, true, 2.5f, 0f)
            }
        }
    }

    val Notification: ImageVector by lazy {
        strokeIcon("Notification") {
            strokePath {
                moveTo(6f, 9f); curveTo(6f, 1f, 18f, 1f, 18f, 9f)
                curveTo(18f, 13f, 19f, 14f, 20f, 16f)
                quadTo(20.5f, 17f, 19f, 17f); lineTo(5f, 17f)
                quadTo(3.5f, 17f, 4f, 16f); curveTo(5f, 14f, 6f, 13f, 6f, 9f)
                moveTo(10f, 20f); quadTo(12f, 22f, 14f, 20f)
            }
        }
    }

    val Cloud: ImageVector by lazy {
        strokeIcon("Cloud") {
            strokePath {
                moveTo(7f, 18.5f); curveTo(0.8f, 18.5f, 0.3f, 10f, 6f, 9.5f)
                curveTo(7.5f, 2f, 17f, 2.7f, 18f, 10f)
                curveTo(23.8f, 10.6f, 23f, 18.5f, 17.5f, 18.5f); close()
            }
        }
    }

    val Folder: ImageVector by lazy {
        strokeIcon("Folder") {
            strokePath {
                moveTo(3f, 6f); quadTo(3f, 4f, 5f, 4f)
                lineTo(10f, 4f); lineTo(12.5f, 7f); lineTo(19f, 7f)
                quadTo(21f, 7f, 21f, 9f); lineTo(21f, 17.5f)
                quadTo(21f, 20f, 18.5f, 20f); lineTo(5.5f, 20f)
                quadTo(3f, 20f, 3f, 17.5f); close()
                moveTo(3f, 10f); lineTo(21f, 10f)
            }
        }
    }

    val Plus: ImageVector by lazy {
        strokeIcon("Plus", 2f) {
            strokePath(2f) {
                moveTo(12f, 5f); lineTo(12f, 19f)
                moveTo(5f, 12f); lineTo(19f, 12f)
            }
        }
    }

    val Back: ImageVector by lazy {
        strokeIcon("Back", 2f) {
            strokePath(2f) {
                moveTo(15f, 18f); lineTo(9f, 12f); lineTo(15f, 6f)
            }
        }
    }

    val ChevronDown: ImageVector by lazy {
        strokeIcon("ChevronDown") {
            strokePath {
                moveTo(6f, 9f); lineTo(12f, 15f); lineTo(18f, 9f)
            }
        }
    }

    val ChevronRight: ImageVector by lazy {
        strokeIcon("ChevronRight") {
            strokePath {
                moveTo(9f, 18f); lineTo(15f, 12f); lineTo(9f, 6f)
            }
        }
    }

    val Merge: ImageVector by lazy {
        strokeIcon("Merge", 2f) {
            strokePath(2f) {
                moveTo(8f, 6f); lineTo(12f, 2f); lineTo(16f, 6f)
                moveTo(12f, 2f); lineTo(12f, 13f); lineTo(5f, 20f)
                moveTo(19f, 20f); lineTo(14f, 15f)
            }
        }
    }

    val ShieldCheck: ImageVector by lazy {
        strokeIcon("ShieldCheck") {
            strokePath {
                moveTo(12f, 21f); lineTo(5f, 17f); lineTo(5f, 6f)
                lineTo(12f, 3f); lineTo(19f, 6f); lineTo(19f, 17f); close()
                moveTo(9f, 12f); lineTo(11f, 14f); lineTo(15f, 10f)
            }
        }
    }

    val Backspace: ImageVector by lazy {
        strokeIcon("Backspace") {
            strokePath {
                moveTo(21f, 5f); lineTo(9f, 5f); lineTo(3f, 12f)
                lineTo(9f, 19f); lineTo(21f, 19f); close()
                moveTo(17f, 9f); lineTo(12f, 15f)
                moveTo(12f, 9f); lineTo(17f, 15f)
            }
        }
    }

    val Search: ImageVector by lazy {
        strokeIcon("Search") {
            strokePath {
                moveTo(11f, 4f)
                quadTo(18f, 4f, 18f, 11f)
                quadTo(18f, 18f, 11f, 18f)
                quadTo(4f, 18f, 4f, 11f)
                quadTo(4f, 4f, 11f, 4f); close()
                moveTo(16.2f, 16.2f); lineTo(20.5f, 20.5f)
            }
        }
    }

    val CreditCard: ImageVector by lazy {
        strokeIcon("CreditCard") {
            strokePath {
                moveTo(4f, 6f); lineTo(20f, 6f)
                quadTo(21.5f, 6f, 21.5f, 7.5f); lineTo(21.5f, 16.5f)
                quadTo(21.5f, 18f, 20f, 18f); lineTo(4f, 18f)
                quadTo(2.5f, 18f, 2.5f, 16.5f); lineTo(2.5f, 7.5f)
                quadTo(2.5f, 6f, 4f, 6f); close()
                moveTo(2.5f, 10f); lineTo(21.5f, 10f)
                moveTo(6f, 14.5f); lineTo(10f, 14.5f)
            }
        }
    }

    val Close: ImageVector by lazy {
        strokeIcon("Close", 2f) {
            strokePath(2f) {
                moveTo(6f, 6f); lineTo(18f, 18f)
                moveTo(18f, 6f); lineTo(6f, 18f)
            }
        }
    }

    // 业务分类图标（全部统一 1.75dp 线性矢量）
    val Dining: ImageVector by lazy {
        strokeIcon("Dining") {
            strokePath {
                moveTo(4f, 3f); lineTo(4f, 10f); lineTo(10f, 10f); lineTo(10f, 3f)
                moveTo(7f, 3f); lineTo(7f, 21f)
                moveTo(18f, 3f); lineTo(18f, 21f)
                moveTo(15f, 4f); lineTo(15f, 13f); lineTo(18f, 13f)
            }
        }
    }

    val Coffee: ImageVector by lazy {
        strokeIcon("Coffee") {
            strokePath {
                moveTo(4f, 8f); lineTo(16f, 8f); lineTo(16f, 16f)
                quadTo(16f, 20f, 12f, 20f); lineTo(8f, 20f)
                quadTo(4f, 20f, 4f, 16f); close()
                moveTo(16f, 9f); lineTo(19f, 9f)
                quadTo(21f, 9f, 21f, 12f)
                quadTo(21f, 15f, 19f, 15f); lineTo(16f, 15f)
                moveTo(7f, 3f); lineTo(7f, 5f)
                moveTo(11f, 3f); lineTo(11f, 5f)
            }
        }
    }

    val Transport: ImageVector by lazy {
        strokeIcon("Transport") {
            strokePath {
                moveTo(6f, 4f); lineTo(18f, 4f); lineTo(18f, 18f); lineTo(6f, 18f); close()
                moveTo(6f, 11f); lineTo(18f, 11f)
                moveTo(12f, 4f); lineTo(12f, 11f)
                moveTo(8f, 18f); lineTo(6f, 21f)
                moveTo(16f, 18f); lineTo(18f, 21f)
            }
        }
    }

    val Shopping: ImageVector by lazy {
        strokeIcon("Shopping") {
            strokePath {
                moveTo(6f, 3f); lineTo(4f, 7f); lineTo(4f, 20f)
                lineTo(20f, 20f); lineTo(20f, 7f); lineTo(18f, 3f); close()
                moveTo(4f, 7f); lineTo(20f, 7f)
                moveTo(9f, 11f); quadTo(12f, 15f, 15f, 11f)
            }
        }
    }

    val Study: ImageVector by lazy {
        strokeIcon("Study") {
            strokePath {
                moveTo(5f, 4f); lineTo(19f, 4f); lineTo(19f, 20f); lineTo(5f, 20f); close()
                moveTo(5f, 16f); lineTo(19f, 16f)
                moveTo(9f, 4f); lineTo(9f, 16f)
            }
        }
    }

    val Home: ImageVector by lazy {
        strokeIcon("Home") {
            strokePath {
                moveTo(3f, 11f); lineTo(12f, 3f); lineTo(21f, 11f)
                moveTo(5f, 10f); lineTo(5f, 20f); lineTo(19f, 20f); lineTo(19f, 10f)
            }
        }
    }

    val Income: ImageVector by lazy {
        strokeIcon("Income") {
            strokePath {
                moveTo(17f, 7f); lineTo(7f, 17f)
                moveTo(16f, 17f); lineTo(7f, 17f); lineTo(7f, 8f)
            }
        }
    }

    val Transfer: ImageVector by lazy {
        strokeIcon("Transfer") {
            strokePath {
                moveTo(4f, 9f); lineTo(20f, 9f); lineTo(16f, 5f)
                moveTo(20f, 15f); lineTo(4f, 15f); lineTo(8f, 19f)
            }
        }
    }

    fun forCategoryKey(key: String): ImageVector = when (key) {
        "dining" -> Dining
        "coffee" -> Coffee
        "transport" -> Transport
        "shopping" -> Shopping
        "study" -> Study
        "home" -> Home
        "income" -> Income
        "transfer" -> Transfer
        else -> Shopping
    }
}
