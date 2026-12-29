package com.traceledger.app.data.remote

import org.junit.Assert.*
import org.junit.Test

class CloudAuthTest {
    private val code = "A_-".repeat(9)
    private val host = "ledger.example.org"
    private val site = "https://$host/"
    private val form = AuthForm(AuthMode.REGISTER, name = "A_1", invite = code,
        password = "测".repeat(12), confirmation = "测".repeat(12))

    @Test fun exampleHostsAreDocumentationOnly() {
        assertFalse(isConfiguredCloudHost("ledger.example.org"))
        assertFalse(isConfiguredCloudHost("example.org"))
        assertTrue(isConfiguredCloudHost("ledger.dev.test"))
    }

    @Test fun registrationRequiresConfirmationExactInviteAndUntruncatedName() {
        assertTrue(form.valid)
        assertFalse(form.copy(confirmation = "").valid)
        assertFalse(form.copy(confirmation = "错".repeat(12)).valid)
        assertFalse(form.copy(name = "a".repeat(33)).valid)
        assertFalse(form.copy(name = "ab").valid)
        for (bad in listOf(code.drop(1), code + "x", code.drop(1) + "+", code.drop(1) + "中")) {
            assertFalse(form.copy(invite = bad).valid)
        }
        assertEquals(code, form.copy(name = "retry").invite)
        val login = form.switchTo(AuthMode.LOGIN)
        assertEquals("", login.password)
        assertTrue(login.copy(password = form.password).valid)
        assertEquals(code, login.switchTo(AuthMode.REGISTER).invite)
        assertFalse(form.toString().contains(code))
    }

    @Test fun resetRequiresExactRecoveryCodeAndMatchingNewPassword() {
        val reset = form.copy(mode = AuthMode.RESET, recovery = "_-".repeat(16))
        assertTrue(reset.valid)
        assertFalse(reset.copy(recovery = code).valid)
        assertFalse(reset.copy(confirmation = "x").valid)
        assertFalse(reset.copy(recovery = "+".repeat(32)).valid)
        assertEquals("", reset.switchTo(AuthMode.LOGIN).recovery)
        val short = "😀".repeat(6)
        assertFalse(reset.copy(password = short, confirmation = short).valid)
    }

    @Test fun acceptsCanonicalWebsiteAndPinnedAppLinksWithoutLeakingTheCode() {
        val own = CloudProfile("local.example.org", "192.0.2.1", "mock")
        for (url in listOf(" ${site}#invite=$code ", "HTTPS://LEDGER.EXAMPLE.ORG:443#invite=$code",
            "traceledger://join#invite=$code")) {
            val target = parseCloudLink(url, own)
            assertEquals(CloudProfile(host), target?.profile)
            assertEquals(code, target?.invite)
            assertFalse(target.toString().contains(code))
        }
        assertSame(own, parseCloudLink("https://local.example.org/#invite=$code", own)?.profile)
        assertEquals(host, parseCloudLink("traceledger://join", own)?.profile?.host)
        assertNull(parseCloudLink("traceledger://join", own)?.invite)
    }

    @Test fun refusesHostConfusionAndMixedCredentialsBeforeNetworking() {
        for (base in listOf("http://$host/", "https://$host.bad.org/", "https://$host:444/",
            "https://evil.org@$host/", "https://$host@evil.org/", "https://$host./", "https://local.example.org/",
            "${site}panel", "${site}?a=1", "traceledger://join/x", "traceledger://join?server=evil.org")) {
            assertNull(parseCloudLink("${base}#invite=$code", null))
        }
        for (suffix in listOf("", "#invite=", "#ticket=$code", "#invite=${code}A", "#invite=$code&invite=$code",
            "#invite=%41${code.drop(1)}", "#invite=$code#ticket=x", "?invite=$code")) {
            assertNull(parseCloudLink(site + suffix, null))
        }
    }

    @Test fun distinguishesPausedLoginFromInvalidInviteAndReset() {
        assertTrue(AuthMode.LOGIN.forbidden.contains("暂停"))
        assertTrue(AuthMode.REGISTER.forbidden.contains("邀请"))
        assertTrue(AuthMode.RESET.forbidden.contains("恢复码"))
        assertTrue(AuthMode.RESET.forbidden.contains("暂停"))
    }
}
