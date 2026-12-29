package com.traceledger.app.capture.overlay

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.traceledger.app.R
import com.traceledger.app.TraceLedgerApplication
import com.traceledger.app.core.common.MoneyFormatter
import com.traceledger.app.domain.model.TransactionType
import com.traceledger.app.domain.repository.CaptureChange
import java.lang.ref.WeakReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 进程内悬浮窗管理器：直接通过 Application WindowManager 添加 TYPE_APPLICATION_OVERLAY 浮层，
 * 绕过 Android 12/14/15 对后台调用 startService 抛出的 BackgroundServiceStartNotAllowedException 限制。
 */
private object CaptureOverlayManager : View.OnAttachStateChangeListener {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    // 窗口由 WindowManager 持有，当前卡片和超时回调只在主线程更新。
    private var currentOverlayView: WeakReference<View>? = null
    private val autoDismissRunnable = Runnable { dismissNow() }

    fun show(
        context: Context,
        transactionId: Long,
        merchant: String,
        accountName: String,
        amountCents: Long,
        type: TransactionType,
        isMerged: Boolean,
        change: CaptureChange? = null
    ) {
        val appContext = context.applicationContext
        mainHandler.post {
            dismissNow()
            if (!Settings.canDrawOverlays(appContext)) return@post
            showOverlayCard(
                appContext = appContext,
                txId = transactionId,
                merchant = merchant,
                accountName = accountName,
                amountCents = amountCents,
                type = type,
                isMerged = isMerged,
                change = change
            )
        }
    }

    private fun showOverlayCard(
        appContext: Context,
        txId: Long,
        merchant: String,
        accountName: String,
        amountCents: Long,
        type: TransactionType,
        isMerged: Boolean,
        change: CaptureChange? = null
    ) {
        val wm = appContext.getSystemService(WindowManager::class.java) ?: return

        fun dp(value: Int): Int = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            appContext.resources.displayMetrics
        ).toInt()

        val root = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(16))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F5141417"))
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), Color.parseColor("#24FFFFFF"))
            }
        }

        // 状态小行（克制简洁）
        val statusLabel = TextView(appContext).apply {
            setText(if (isMerged) R.string.capture_overlay_merged else R.string.capture_overlay_recorded)
            setTextColor(Color.parseColor("#14B8A6"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        }
        root.addView(statusLabel)

        // P1：商户 + 金额
        val headerRow = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(12))
        }
        val leftCol = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val merchantView = TextView(appContext).apply {
            text = merchant
            setTextColor(Color.parseColor("#F5F5F7"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(Typeface.DEFAULT_BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val accountView = TextView(appContext).apply {
            text = accountName
            setTextColor(Color.parseColor("#8E8E93"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        leftCol.addView(merchantView)
        leftCol.addView(accountView)

        val amountFormat = if (amountCents == 0L) R.string.capture_overlay_amount_neutral else when (type) {
            TransactionType.INCOME, TransactionType.REFUND -> R.string.capture_overlay_amount_income
            TransactionType.EXPENSE -> R.string.capture_overlay_amount_expense
            TransactionType.TRANSFER -> R.string.capture_overlay_amount_neutral
        }
        val amountView = TextView(appContext).apply {
            text = appContext.getString(amountFormat, MoneyFormatter.formatUnsigned(amountCents))
            setTextColor(
                if (type == TransactionType.INCOME || type == TransactionType.REFUND) {
                    Color.parseColor("#2DD4BF")
                } else {
                    Color.parseColor("#F5F5F7")
                }
            )
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
            setTypeface(Typeface.DEFAULT_BOLD)
        }
        headerRow.addView(leftCol)
        headerRow.addView(amountView)
        root.addView(headerRow)

        // 底部操作栏：忽略撤销 + 确认入账
        val actionRow = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val ignoreBtn = TextView(appContext).apply {
            setText(
                when {
                    change == null -> R.string.capture_overlay_close
                    isMerged -> R.string.capture_overlay_undo_merge
                    else -> R.string.capture_overlay_undo_record
                }
            )
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#8E8E93"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E1E22"))
                cornerRadius = dp(12).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply {
                marginEnd = dp(8)
            }
            setOnClickListener {
                if (currentOverlayView?.get() !== root) return@setOnClickListener
                if (change != null && change.after.id == txId) {
                    val app = appContext as? TraceLedgerApplication
                    scope.launch {
                        val undone = runCatching { app?.ledgerRepository?.undoCapture(change) }.getOrNull()
                        mainHandler.post {
                            val message = if (undone == true) {
                                R.string.capture_overlay_undo_success
                            } else {
                                R.string.capture_overlay_undo_failed
                            }
                            Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                dismissNow()
            }
        }
        val confirmBtn = TextView(appContext).apply {
            setText(if (isMerged) R.string.capture_overlay_keep_merge else R.string.capture_overlay_confirm)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#09090B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTypeface(Typeface.DEFAULT_BOLD)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F5F5F7"))
                cornerRadius = dp(12).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 2f)
            setOnClickListener {
                if (currentOverlayView?.get() === root) dismissNow()
            }
        }
        actionRow.addView(ignoreBtn)
        actionRow.addView(confirmBtn)
        root.addView(actionRow)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(28)
            horizontalMargin = 0.04f
        }

        if (runCatching { wm.addView(root, params) }.isFailure) return
        currentOverlayView = WeakReference(root)
        root.addOnAttachStateChangeListener(this)
        if (!mainHandler.postDelayed(autoDismissRunnable, 4_000L)) dismissNow()
    }

    override fun onViewAttachedToWindow(view: View) = Unit

    override fun onViewDetachedFromWindow(view: View) {
        // 旧窗口可能在新卡片显示后才完成移除。
        if (currentOverlayView?.get() === view) clearCurrentView()
    }

    private fun clearCurrentView() {
        mainHandler.removeCallbacks(autoDismissRunnable)
        currentOverlayView = null
    }

    private fun dismissNow() {
        val view = currentOverlayView?.get()
        clearCurrentView()
        if (view != null) {
            view.removeOnAttachStateChangeListener(this)
            runCatching { view.context.getSystemService(WindowManager::class.java)?.removeView(view) }
        }
    }
}

/**
 * L0 零打开层：极客石墨风格 4 秒快捷确认悬浮窗入口（保留 Service 声明以兼容 Manifest）。
 */
class CaptureOverlayService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val txId = intent?.getLongExtra(EXTRA_TX_ID, -1L) ?: -1L
        val merchant = intent?.getStringExtra(EXTRA_MERCHANT) ?: getString(R.string.capture_overlay_default_merchant)
        val accountName = intent?.getStringExtra(EXTRA_ACCOUNT) ?: getString(R.string.capture_overlay_default_account)
        val amountCents = intent?.getLongExtra(EXTRA_AMOUNT_CENTS, 0L) ?: 0L
        val typeName = intent?.getStringExtra(EXTRA_TYPE) ?: TransactionType.EXPENSE.name
        val isMerged = intent?.getBooleanExtra(EXTRA_IS_MERGED, false) ?: false
        val type = runCatching { TransactionType.valueOf(typeName) }.getOrDefault(TransactionType.EXPENSE)

        CaptureOverlayManager.show(
            context = applicationContext,
            transactionId = txId,
            merchant = merchant,
            accountName = accountName,
            amountCents = amountCents,
            type = type,
            isMerged = isMerged
        )
        stopSelf(startId)
        return START_NOT_STICKY
    }

    companion object {
        private const val EXTRA_TX_ID = "tx_id"
        private const val EXTRA_MERCHANT = "merchant"
        private const val EXTRA_ACCOUNT = "account"
        private const val EXTRA_AMOUNT_CENTS = "amount_cents"
        private const val EXTRA_TYPE = "type"
        private const val EXTRA_IS_MERGED = "is_merged"

        fun showConfirmation(
            context: Context,
            transactionId: Long,
            merchant: String,
            accountName: String,
            amountCents: Long,
            type: TransactionType,
            isMerged: Boolean,
            change: CaptureChange? = null
        ) {
            CaptureOverlayManager.show(
                context = context,
                transactionId = transactionId,
                merchant = merchant,
                accountName = accountName,
                amountCents = amountCents,
                type = type,
                isMerged = isMerged,
                change = change
            )
        }
    }
}
