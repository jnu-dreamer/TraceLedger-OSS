package com.traceledger.app.ui

import android.net.Uri
import com.traceledger.app.domain.parser.ParsedDraft
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 只保存当前核对的输入，不把截图、原始凭据或编辑内容写入保存状态。 */
internal data class OcrReviewForm(
    val merchant: String,
    val accountId: Long?,
    val createAccount: Boolean = false,
    val saving: Boolean = false,
    val failed: Boolean = false
) {
    val canSubmit: Boolean
        get() = !saving && merchant.isNotBlank() && ((accountId != null) xor createAccount)
}

/** 一张截图对应一次核对。由 ViewModel 持有，保留原草稿供确认时校验与去重。 */
class OcrReview internal constructor(
    internal val draft: ParsedDraft,
    matchedAccountId: Long?,
    internal val imageUri: Uri? = null
) {
    private val input = MutableStateFlow(OcrReviewForm(draft.merchant, matchedAccountId))
    internal val form = input.asStateFlow()

    internal fun editMerchant(value: String) = edit { copy(merchant = value) }

    internal fun selectAccount(id: Long) = edit { copy(accountId = id, createAccount = false) }

    internal fun selectNewAccount() = edit { copy(accountId = null, createAccount = true) }

    private fun edit(change: OcrReviewForm.() -> OcrReviewForm) {
        input.update { if (it.saving) it else it.change().copy(failed = false) }
    }

    /** 在启动保存协程前占用提交权，连续点击只交付一次不可变快照。 */
    internal fun beginSave(): OcrReviewForm? {
        val current = input.value
        if (!current.canSubmit) return null
        val saving = current.copy(merchant = current.merchant.trim(), saving = true, failed = false)
        return saving.takeIf { input.compareAndSet(current, saving) }
    }

    internal fun saveFailed() {
        input.update { it.copy(saving = false, failed = true) }
    }
}
