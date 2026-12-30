package com.traceledger.app.ui

import com.traceledger.app.domain.model.CaptureChannel
import com.traceledger.app.domain.model.TransactionType
import com.traceledger.app.domain.parser.ParsedDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 核对过程只操作内存中的草稿，不读写账本。 */
class OcrReviewTest {
    private val draft = ParsedDraft(
        amountCents = 4265L,
        type = TransactionType.EXPENSE,
        merchant = "松林咖啡",
        suggestedCategoryName = "餐饮",
        paymentMethodHint = "校园卡",
        sourceChannel = CaptureChannel.OCR,
        sourcePackage = "com.tencent.mm",
        ruleId = "test",
        occurredAt = 1L,
        sanitizedSnippet = ""
    )

    @Test
    fun unmatchedRequiresExplicitChoiceAndNeverDefaultsToCreatingCampus() {
        val review = OcrReview(draft, matchedAccountId = null)
        assertNull(review.form.value.accountId)
        assertFalse(review.form.value.createAccount)
        assertNull(review.beginSave())
        review.selectNewAccount()
        assertFalse(review.form.value.saving)
        val submission = checkNotNull(review.beginSave())
        assertNull(submission.accountId)
        assertTrue(submission.createAccount)
    }

    @Test
    fun switchingToExistingAccountClearsCampusRequest() {
        val review = OcrReview(draft, matchedAccountId = null)
        review.selectNewAccount()
        review.selectAccount(7L)
        val submission = checkNotNull(review.beginSave())
        assertEquals(7L, submission.accountId)
        assertFalse(submission.createAccount)
    }

    @Test
    fun correctedMerchantAndMatchedAccountSurviveFailureAndDoubleTap() {
        val flower = draft.copy(merchant = "青未花店", amountCents = 5832L, paymentMethodHint = "微信零钱")
        val review = OcrReview(flower, matchedAccountId = 9L)
        review.editMerchant("  ")
        assertNull(review.beginSave())
        review.editMerchant("  青禾花店  ")
        val submission = checkNotNull(review.beginSave())
        assertEquals("青禾花店", submission.merchant)
        assertEquals(9L, submission.accountId)
        assertTrue(review.form.value.saving)
        review.editMerchant("误触")
        review.selectAccount(3L)
        assertNull(review.beginSave())
        review.saveFailed()
        assertTrue(review.form.value.failed)
        assertFalse(review.form.value.saving)
        assertEquals(submission, review.beginSave())
        assertEquals("青未花店", flower.merchant)
    }
}
