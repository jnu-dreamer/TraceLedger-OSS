package com.traceledger.app.domain.privacy

import org.junit.Assert.*
import org.junit.Test

class LockWindowTest {
    private val window = LockWindow()
    @Test fun normalShortBackground() = assertFalse(window.shouldLock(1000, 30_000, false))
    @Test fun ordinaryTimeout() = assertTrue(window.shouldLock(1000, 32_000, false))
    @Test fun onlyDocumentReturnGetsGrace() {
        window.startDocument(1_000)
        window.documentReturned(50_000)
        assertFalse(window.shouldLock(2_000, 51_000, false))
        assertTrue(window.shouldLock(52_000, 100_000, false))
    }
    @Test fun stalePickerNeverGrantsGrace() {
        window.startDocument(1_000)
        window.documentReturned(200_000)
        assertTrue(window.shouldLock(2_000, 201_000, false))
    }
    @Test fun missingResultDoesNotGrantGrace() {
        window.startDocument(1_000)
        assertTrue(window.shouldLock(2_000, 51_000, false))
    }
    @Test fun phoneLockOverridesGrace() {
        window.startDocument(1_000)
        window.documentReturned(2_000)
        assertTrue(window.shouldLock(1_500, 2_300, true))
    }
}
