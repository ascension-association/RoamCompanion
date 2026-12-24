package org.ascensionassociation.roamcompanion

import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RulesTest {
    private val family = newKey()
    private val public = base64(family.public.encoded)

    private fun newKey(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp384r1")) }.generateKeyPair()

    private fun base64(b: ByteArray) = Base64.getEncoder().encodeToString(b)

    private fun payload(phone: String = "p1", version: Long = 5, issued: String = "2026-12-24T18:00:00Z", more: String = "") =
        """{"phone":"$phone","version":$version,"issued":"$issued","user":"alice","timezone":"America/New_York",
            "day_start":"2026-12-24T09:00:00Z","day_end":"2026-12-25T09:00:00Z","allowance_seconds":7200,
            "extra_seconds":0,"used_seconds":3600,"paused":false,"allow":[]$more}"""

    private fun sign(payload: String, key: KeyPair = family, purpose: String = "fltr-companion-rules-v1"): SignedRules {
        val signature = Signature.getInstance("SHA384withECDSA").run {
            initSign(key.private)
            update("$purpose\n$payload".toByteArray())
            sign()
        }
        return SignedRules(base64(payload.toByteArray()), base64(signature))
    }

    private fun accept(signed: SignedRules, have: Rules? = null) = Rules.accept(signed, public, "p1", have)

    private fun refused(signed: SignedRules, have: Rules? = null) {
        assertThrows(Refused::class.java) { accept(signed, have) }
    }

    /** Made by the appliance's own code (FLTR-appliance internal/family). */
    @Test
    fun `reads rules an appliance signed`() {
        val rules = Rules.accept(SignedRules(PAYLOAD, SIGNATURE), FAMILY_KEY, "0123456789abcdef", null)
        assertEquals("alice", rules.user)
        assertEquals(1798106400000, rules.version)
        assertEquals(Duration.ofMinutes(75), rules.left(Instant.parse("2026-12-24T18:00:00Z")))
        assertEquals(mapOf(DayOfWeek.SATURDAY to Duration.ofHours(4), DayOfWeek.SUNDAY to Duration.ofHours(3)), rules.allowanceDays)
        assertEquals("21:00 to 06:00", rules.bedtime)
        assertTrue(rules.isHomePaused(Instant.parse("2026-12-24T18:59:59Z")))
        assertFalse(rules.isHomePaused(Instant.parse("2026-12-24T19:00:00Z")))
        assertEquals(listOf("example.org"), rules.allow)
        assertFalse(rules.release)
    }

    @Test
    fun `refuses rules the family's key didn't sign`() {
        accept(sign(payload()))
        refused(sign(payload(), key = newKey()))
        refused(sign(payload(), purpose = "something-else"))
        val good = sign(payload())
        refused(good.copy(payload = base64(payload(more = ""","release":true""").toByteArray())))
        refused(good.copy(signature = ""))
        refused(good.copy(signature = "%"))
        refused(good.copy(payload = "%"))
    }

    @Test
    fun `refuses another phone's rules and older ones`() {
        val have = accept(sign(payload()))
        refused(sign(payload(phone = "p2")))
        refused(sign(payload(version = 4, issued = "2026-12-24T19:00:00Z")), have)
        refused(sign(payload(issued = "2026-12-24T17:59:59Z")), have)
        accept(sign(payload()), have)
        accept(sign(payload(issued = "2026-12-24T18:00:01Z")), have)
        accept(sign(payload(version = 6)), have)
    }

    @Test
    fun `refuses rules it can't read, and ignores what it doesn't know`() {
        refused(sign("{}"))
        refused(sign("not JSON"))
        refused(sign(payload(issued = "yesterday")))
        refused(sign(payload().replace("America/New_York", "Nowhere")))
        assertTrue(accept(sign(payload(more = ""","release":true,"later":{"x":1}"""))).release)
    }

    @Test
    fun `a new day starts with its own allowance`() {
        val rules = accept(sign(payload(more = ""","allowance_days":{"sat":14400}""")))
        assertEquals(Duration.ofHours(1), rules.left(Instant.parse("2026-12-25T08:59:59Z")))
        assertEquals("Friday", Duration.ofHours(2), rules.left(Instant.parse("2026-12-25T09:00:00Z")))
        assertEquals("Friday, until 4 AM", Duration.ofHours(2), rules.left(Instant.parse("2026-12-26T08:59:59Z")))
        assertEquals("Saturday", Duration.ofHours(4), rules.left(Instant.parse("2026-12-26T09:00:00Z")))
        assertEquals("paused only today", Duration.ZERO, rules.copy(paused = true).left(Instant.parse("2026-12-24T20:00:00Z")))
        assertEquals(Duration.ofHours(2), rules.copy(paused = true).left(Instant.parse("2026-12-25T09:00:00Z")))
        assertEquals("never below zero", Duration.ZERO, rules.copy(used = Duration.ofHours(9)).left(Instant.parse("2026-12-24T20:00:00Z")))
    }

    private companion object {
        const val FAMILY_KEY = "MHYwEAYHKoZIzj0CAQYFK4EEACIDYgAEfE5VwyD1KHrxhS3LY4NJHQOI2SKHzMuFIRhW1SILsp9A2pxLH+glGYiQspZKz/k/6oUQOrqFddEoEaboUDOPZ1PW90kgAIUi84Z5hFjAA5UNb7CfNssn71wt7TIkccoN"
        const val PAYLOAD = "eyJwaG9uZSI6IjAxMjM0NTY3ODlhYmNkZWYiLCJ2ZXJzaW9uIjoxNzk4MTA2NDAwMDAwLCJpc3N1ZWQiOiIyMDI2LTEyLTI0VDE4OjAwOjAwLjEyMzQ1Njc4OVoiLCJ1c2VyIjoiYWxpY2UiLCJ0aW1lem9uZSI6IkFtZXJpY2EvTmV3X1lvcmsiLCJkYXlfc3RhcnQiOiIyMDI2LTEyLTI0VDA5OjAwOjAwWiIsImRheV9lbmQiOiIyMDI2LTEyLTI1VDA5OjAwOjAwWiIsImFsbG93YW5jZV9zZWNvbmRzIjo3MjAwLCJhbGxvd2FuY2VfZGF5cyI6eyJzYXQiOjE0NDAwLCJzdW4iOjEwODAwfSwiZXh0cmFfc2Vjb25kcyI6OTAwLCJ1c2VkX3NlY29uZHMiOjM2MDAsInBhdXNlZCI6ZmFsc2UsImJlZHRpbWUiOnsiZnJvbSI6IjIxOjAwIiwidG8iOiIwNjowMCJ9LCJob21lX3BhdXNlIjp7ImZyb20iOiIyMDI2LTEyLTI0VDE3OjAwOjAwWiIsInVudGlsIjoiMjAyNi0xMi0yNFQxOTowMDowMFoifSwiYWxsb3ciOlsiZXhhbXBsZS5vcmciXX0="
        const val SIGNATURE = "MGUCMQCgy48uInqmKJocFVDIayAqgkHm1d9jIzqG4PBo6yiz+2seMy93TBa3guzHXEXN0UsCMDvd4ZhSk00MPj9oyJMxqEShkyqkDPJitYF/8kKwoRyAB0QCNI/fWWEE1ro/urtzpg=="
    }
}
