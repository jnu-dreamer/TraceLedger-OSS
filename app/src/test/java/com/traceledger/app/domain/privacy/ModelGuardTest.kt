package com.traceledger.app.domain.privacy

import org.junit.Assert.*
import org.junit.Test

class ModelGuardTest {
    @Test fun endpointRequiresHttpsWithoutCredentialsOrQuery() {
        assertTrue(ModelGuard.accepts("https://model.example.org/v2"))
        listOf("http://model.example.org", "https://", "https://qa@model.example.org", "https://model.example.org/?trial=6",
            "https://model.example.org/#draft", "https://model.example.org:72654").forEach { assertFalse(ModelGuard.accepts(it)) }
    }

    @Test fun oversizedBodyIsStoppedBeforeDecoding() {
        assertEquals("账", ModelGuard.read("账".byteInputStream(), 3))
        assertTrue(runCatching { ModelGuard.read("账z".byteInputStream(), 3) }.isFailure)
    }

    @Test fun independentFactorsAndEscapedPeriod() {
        val context = FinanceAggregateContext("11月\"\n", 768L, 925L, 0.5f, 32L, listOf("学习" to 768L))
        val sanitizer = PrivacySanitizer()
        val samples = List(24) { sanitizer.sanitizeAggregate(context, true) }
        assertTrue(samples.map { it.ratioFactor }.distinct().size > 1)
        assertTrue(samples.all { it.ratioFactor in 0.37..2.83 && it.ratioFactor !in 0.92..1.08 })
        samples.forEach { kotlinx.serialization.json.Json.parseToJsonElement(it.sanitizedPayload) }
    }
}
