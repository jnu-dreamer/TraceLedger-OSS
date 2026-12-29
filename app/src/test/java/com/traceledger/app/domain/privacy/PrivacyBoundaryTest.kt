package com.traceledger.app.domain.privacy

import com.traceledger.app.domain.backup.PortableBackup
import org.junit.Assert.*
import org.junit.Test

class PrivacyBoundaryTest {
    private val sanitizer = PrivacySanitizer()
    private val prompt = "给祁栎转账，手机号15400069273，尾号9074，地址栖绘路76号"
    @Test fun aggregateQuestionDoesNotRelayFreeText() {
        val msg = sanitizer.financeRequest(prompt, "{}", PrivacyMode.L1_AGGREGATE_ONLY)
        assertFalse(msg.contains("祁栎"))
        assertFalse(msg.contains("15400069273"))
        assertFalse(msg.contains("栖绘路"))
        assertTrue(msg.contains("{}"))
    }
    @Test fun expandedQuestionMasksKnownPii() {
        val msg = sanitizer.financeRequest(prompt, "{}", PrivacyMode.L2_PII_MASK)
        for (personal in listOf("祁栎", "15400069273", "9074", "栖绘路")) assertFalse(msg.contains(personal))
    }
    @Test fun noSmsInAggregateMode() = assertFalse(sanitizer.allowCapture(PrivacyMode.L1_AGGREGATE_ONLY, true, true))
    @Test fun noSmsInAggregateEvenOnDemand() = assertFalse(sanitizer.allowCapture(PrivacyMode.L1_AGGREGATE_ONLY, false, false))
    @Test fun captureRequiresSwitchWhenAutomatic() = assertFalse(sanitizer.allowCapture(PrivacyMode.L2_PII_MASK, false, true))
    @Test fun explicitL2AllowsOnDemand() = assertTrue(sanitizer.allowCapture(PrivacyMode.L2_PII_MASK, false, false))
    @Test fun explicitL2AllowsOptedInAuto() = assertTrue(sanitizer.allowCapture(PrivacyMode.L2_PII_MASK, true, true))
    @Test fun redactParenthesizedCard() = assertFalse(sanitizer.sanitizeCaptureText("云舟储蓄卡（3648）支付59元").sanitizedPayload.contains("3648"))
    @Test fun redactLongOrder() = assertFalse(sanitizer.sanitizeCaptureText("单号68439175206831947725841039627").sanitizedPayload.contains("6843917520"))
    @Test fun encryptAndReopen() {
        val encoded = PortableBackup.encrypt("示例备份", "fixture-vault")
        assertFalse(encoded.contains("示例备份"))
        assertEquals("示例备份", PortableBackup.decrypt(encoded, "fixture-vault"))
    }
    @Test fun incorrectPasswordRejected() {
        val encoded = PortableBackup.encrypt("演示", "fixture-vault")
        assertTrue(runCatching { PortableBackup.decrypt(encoded, "other-vault") }.isFailure)
    }
    @Test fun modifiedBackupRejected() {
        val encoded = PortableBackup.encrypt("演示", "fixture-vault")
        assertTrue(runCatching { PortableBackup.decrypt(encoded.dropLast(5) + "BBBBB", "fixture-vault") }.isFailure)
    }
}
