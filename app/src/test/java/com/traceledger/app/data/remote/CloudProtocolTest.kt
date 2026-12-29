package com.traceledger.app.data.remote

import com.traceledger.app.domain.backup.PortableBackup
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class CloudProtocolTest {
    @Test fun onlyDnsNamesCanBeUsedAsHosts() {
        assertEquals("ledger.example.org", CloudProfile("ledger.example.org").host)
        listOf("", "localhost", "https://bank.org", "x@bank.org", "a.org/b", "a.org:443",
            "x.org?foo", "*.example.org", "127.0.0.1", "a..com", "a.123", "-bad.org").forEach {
            assertTrue(it, runCatching { CloudProfile(it) }.isFailure)
        }
    }

    @Test fun addressOverrideRequiresCertificateAndStrictNumericAddress() {
        assertTrue(runCatching { CloudProfile("ledger.example.org", "192.0.2.5") }.isFailure)
        listOf("1.2.3", "01.2.3.4", "1.2.3.256", "1.2.3.-1", "other.org").forEach {
            assertTrue(runCatching { CloudProfile("ledger.example.org", it, "AQ==") }.isFailure)
        }
        assertTrue(runCatching { CloudApi(CloudProfile("ledger.example.org", "192.0.2.1", "AQ==")) }.isFailure)
    }

    @Test fun uploadAndDownloadRejectPlaintextAndTruncatedCiphertext() {
        val bytes = (PortableBackup.HEADER + Base64.getEncoder().encodeToString(ByteArray(100))).toByteArray()
        val version = CloudVersion("f".repeat(32), 100L, sha256(bytes), bytes.size)
        assertEquals(bytes.decodeToString(), version.verified(bytes))
        assertTrue(runCatching { version.verified(bytes.copyOf(bytes.size - 1)) }.isFailure)
        assertTrue(runCatching { version.copy(sha256 = "0".repeat(64)).verified(bytes) }.isFailure)
        listOf("{}", PortableBackup.HEADER, PortableBackup.HEADER + "!!!!").forEach {
            assertTrue(runCatching { requireEnvelope(it.toByteArray()) }.isFailure)
        }
    }

    @Test fun streamedResponsesStopAtDeclaredLimit() {
        val bytes = ByteArray(8193) { 7 }
        assertArrayEquals(bytes, bytes.inputStream().bounded(8193))
        assertTrue(runCatching { bytes.inputStream().bounded(8192) }.isFailure)
    }

    @Test fun profileCannotCarryAnInviteOrBearerToken() {
        for (field in listOf("invite", "token", "password")) {
            val text = """{"host":"ledger.example.org","$field":"dummy"}"""
            assertTrue(runCatching { kotlinx.serialization.json.Json.decodeFromString<CloudProfile>(text) }.isFailure)
        }
        assertFalse(CloudSession("test", "dummy", 1).toString().contains("dummy"))
    }

    @Test fun versionIdsCannotChangeRoutes() {
        assertTrue(runCatching { CloudVersion("../logout", 3, "a".repeat(64), 84) }.isFailure)
    }
}
