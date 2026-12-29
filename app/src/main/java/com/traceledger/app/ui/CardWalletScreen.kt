package com.traceledger.app.ui

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.traceledger.app.core.designsystem.WalletStackedCardsFan
import com.traceledger.app.domain.model.Account
import com.traceledger.app.domain.model.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * L2 沉浸式独立卡包页：
 * - 自动隐藏底部悬浮导航栏，底部留足安全距离，彻底解决最底层卡片被遮挡的问题；
 * - 支持任意数量账户卡纵向流畅滑动，点击卡片即可就地校准余额、编辑、查流水或移除。
 */
@Composable
fun CardWalletScreen(
    state: LedgerUiState,
    onTogglePrivacyMask: () -> Unit,
    onSaveAccount: (Account) -> Unit,
    onCalibrateBalance: (Long, String, Long) -> Unit,
    onArchiveAccount: (Long, String) -> Unit,
    observeAccountTransactions: (Long) -> Flow<List<Transaction>>,
    onClickTransaction: (Long) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val masked = state.privacyMaskEnabled
    var detailTarget by remember { mutableStateOf<Pair<Account, Boolean>?>(null) }
    var editingAccount by remember { mutableStateOf<Account?>(null) }
    var showCreateAccount by remember { mutableStateOf(false) }

    DetailPage("卡包（${state.accounts.size}）", onBack, modifier, actions = {
        HeaderAction(if (masked) "显示" else "隐藏", onTogglePrivacyMask)
        HeaderAction("添卡") { showCreateAccount = true }
    }) {
        item {
            WalletStackedCardsFan(
                accounts = state.accounts,
                masked = masked,
                onCalibrateAccount = { acc -> detailTarget = acc to true },
                onInspectAccount = { acc -> detailTarget = acc to false },
                onEditAccount = { acc -> editingAccount = acc },
                onArchiveAccount = { acc -> onArchiveAccount(acc.id, acc.name) }
            )
        }
    }

    detailTarget?.let { (acc, openCalibrate) ->
        val freshAcc = state.accounts.firstOrNull { it.id == acc.id } ?: acc
        AccountDetailDialog(
            account = freshAcc,
            masked = masked,
            observeTransactions = observeAccountTransactions,
            initialCalibrateOpen = openCalibrate,
            onCalibrate = { targetCents ->
                onCalibrateBalance(freshAcc.id, freshAcc.name, targetCents)
            },
            onEdit = {
                detailTarget = null
                editingAccount = freshAcc
            },
            onArchive = {
                detailTarget = null
                onArchiveAccount(freshAcc.id, freshAcc.name)
            },
            onClickTransaction = { txId ->
                detailTarget = null
                onClickTransaction(txId)
            },
            onDismiss = { detailTarget = null }
        )
    }

    if (showCreateAccount || editingAccount != null) {
        AccountEditorDialog(
            initial = editingAccount,
            onDismiss = {
                showCreateAccount = false
                editingAccount = null
            },
            onSave = { account ->
                onSaveAccount(account)
                showCreateAccount = false
                editingAccount = null
            }
        )
    }
}
