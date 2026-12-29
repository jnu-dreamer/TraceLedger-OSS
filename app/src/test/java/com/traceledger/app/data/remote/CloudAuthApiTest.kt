package com.traceledger.app.data.remote

import java.util.UUID
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class CloudAuthApiTest {
    private val session = CloudSession("test_user", UUID.randomUUID().toString(), Long.MAX_VALUE)
    private val recovery = "_A-1".repeat(8)
    private lateinit var sent: Request
    private var status = 200
    private var reply = "{}"
    private val api = CloudApi(CloudProfile("ledger.mock.test"), OkHttpClient.Builder().addInterceptor {
        sent = it.request()
        Response.Builder().request(sent).protocol(Protocol.HTTP_1_1).code(status).message("")
            .body(reply.toResponseBody()).build()
    })

    @Test fun placeholderHostDoesNotDispatchCloudRequests() {
        var sentToTransport = false
        val placeholder = CloudApi(CloudProfile("ledger.example.org"), OkHttpClient.Builder().addInterceptor {
            sentToTransport = true
            throw AssertionError("unexpected request to documentation host")
        })
        assertThrows(java.io.IOException::class.java) { placeholder.health() }
        assertFalse(sentToTransport)
    }

    private fun body() = Buffer().apply { sent.body!!.writeTo(this) }.readUtf8()

    @Test fun registrationRejectsMalformedInvitesThenRetriesWithOriginalWireFormat() {
        val invite = "_-a".repeat(9)
        val password = UUID.randomUUID().toString()
        reply = """{"username":"retry","token":"${session.token}","expires":2000000000}"""
        assertThrows(IllegalArgumentException::class.java) {
            api.authenticate("retry", password, "Android", invite.drop(1))
        }
        status = 409
        assertEquals(409, assertThrows(CloudFailure::class.java) {
            api.authenticate("taken", password, "Android", invite)
        }.status)
        status = 200
        assertEquals("retry", api.authenticate("retry", password, "Android", invite).username)
        val fields = mapOf("username" to "retry", "device" to "Android", "password" to password)
        assertEquals("/v1/register", sent.url.encodedPath)
        assertEquals(fields + ("invite" to invite), Json.decodeFromString<Map<String, String>>(body()))
        api.authenticate("retry", password, "Android", null)
        assertEquals("/v1/login", sent.url.encodedPath)
        assertEquals(fields, Json.decodeFromString<Map<String, String>>(body()))
    }

    @Test fun recoveryIsAuthenticatedAndResetIsAnonymousWithNoConfirmationOnWire() {
        reply = """{"code":"$recovery","expires":2000000000}"""
        val issued = api.recoveryCode(session)
        assertEquals(recovery, issued.code)
        assertEquals(2_000_000_000L, issued.expires)
        assertFalse(issued.toString().contains(recovery))
        assertEquals("POST", sent.method)
        assertEquals("/v1/recovery-code", sent.url.encodedPath)
        assertEquals("", body())
        assertEquals("Bearer " + session.token, sent.header("Authorization"))
        reply = """{"ok":true}"""
        val password = UUID.randomUUID().toString()
        api.resetPassword(session.username, recovery, password)
        assertEquals("/v1/reset-password", sent.url.encodedPath)
        assertEquals("POST", sent.method)
        assertNull(sent.header("Authorization"))
        assertEquals(mapOf("username" to session.username, "code" to recovery, "password" to password),
            Json.decodeFromString<Map<String, String>>(body()))
        reply = """{"ok":false}"""
        assertTrue(runCatching { api.resetPassword(session.username, recovery, password) }.isFailure)
        status = 403
        assertEquals(403, assertThrows(CloudFailure::class.java) {
            api.resetPassword(session.username, recovery, password)
        }.status)
    }

    @Test fun syncHeaderOnlyAcceptsExplicitNonNegativeRevisions() {
        reply = """{"revision":8}"""
        assertEquals(8L, api.syncRevision(session))
        assertEquals("https://ledger.mock.test/v1/sync?head=1", sent.url.toString())
        assertEquals("Bearer ${session.token}", sent.header("Authorization"))
        for (bad in listOf("{}", """{"revision":-1}""", """{"revision":0,"entries":[]}""")) {
            reply = bad
            assertTrue(runCatching { api.syncRevision(session) }.isFailure)
        }
    }

    @Test fun syncIsGuardedAndDoesNotTruncateUtf8OrEncodeTheQueryAsPath() {
        reply = """{"值":"${"x".repeat(300_000)}尾"}"""
        assertEquals(reply, api.syncGet(session, Long.MAX_VALUE))
        assertEquals("GET", sent.method)
        assertEquals("https://ledger.mock.test/v1/sync?after=9223372036854775807", sent.url.toString())
        assertEquals("Bearer " + session.token, sent.header("Authorization"))
        val json = """{"data":"测试"}"""
        assertEquals(reply, api.syncPost(session, json))
        assertEquals("POST", sent.method)
        assertEquals("Bearer " + session.token, sent.header("Authorization"))
        assertEquals("https://ledger.mock.test/v1/sync", sent.url.toString())
        assertTrue(sent.body!!.contentType().toString().startsWith("application/json"))
        assertEquals(json, body())
        status = 409
        assertEquals(409, assertThrows(CloudFailure::class.java) { api.syncPost(session, json) }.status)
    }

    @Test fun syncPostLimitCountsUtf8BytesBeforeSending() {
        val limit = 16 * 1024 * 1024 + 1024
        val nearLimit = "x".repeat(limit - 2)
        api.syncPost(session, nearLimit + "ab")
        assertEquals(limit.toLong(), sent.body!!.contentLength())
        val first = sent
        assertEquals(413, assertThrows(CloudFailure::class.java) { api.syncPost(session, nearLimit + "账") }.status)
        assertSame(first, sent)
    }

    @Test fun syncRejectsOversizedResponseInsteadOfReturningAPrefix() {
        val limit = 34 * 1024 * 1024
        reply = "x".repeat(limit)
        assertEquals(limit, api.syncGet(session, 0).length)
        reply += "x"
        assertThrows(IllegalArgumentException::class.java) { api.syncGet(session, 0) }
    }
}
