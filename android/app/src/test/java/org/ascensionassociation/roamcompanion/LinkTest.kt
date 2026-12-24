package org.ascensionassociation.roamcompanion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LinkTest {
    @get:Rule val folder = TemporaryFolder()

    private val token = "ab".repeat(32)
    private val good = "roamcompanion://link?pin=sha256%2F47DEQpj8HBSa%2B%2FTImW%2B5JCeuQeRkm5NMpJWZG3hSuFU%3D&token=$token&url=https%3A%2F%2F192.168.1.1%3A8443"

    @Test
    fun `reads the FLTR app's code`() {
        val code = LinkCode.parse(" $good\n")
        assertEquals("https://192.168.1.1:8443", code.url)
        assertEquals("192.168.1.1", code.host)
        assertEquals("sha256/47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU=", code.pin)
        assertEquals(token, code.token)
    }

    @Test
    fun `refuses anything else`() {
        for (bad in listOf(
            "", "https://example.org", good.replace("https%3A", "http%3A"), good.replace(token, "short"),
            good.replace("sha256%2F47", "sha256%2F"), good.replace("pin=", "nip="), good.replace("%3A%2F%2F192.168.1.1%3A8443", ""),
        )) {
            assertThrows(bad, Refused::class.java) { LinkCode.parse(bad) }
        }
        val pairing = assertThrows(Refused::class.java) { LinkCode.parse(good.replace("roamcompanion://link", "fltr://pair")) }
        assertTrue(pairing.message, "parent" in pairing.message.orEmpty())
    }

    @Test
    fun `keeps the link until it's cleared`() {
        val file = folder.root.resolve("link")
        val link = Link("https://192.168.1.1:8443", "sha256/x", "p1", token, "key", SignedRules("a", "b"))
        assertNull(LinkStore(file).load())
        LinkStore(file).save(link)
        assertEquals(link, LinkStore(file).load())
        assertFalse(link.toString(), token in link.toString())

        assertTrue(LinkStore(file).update("p1") { it.copy(released = true) })
        assertTrue(LinkStore(file).load()!!.released)
        // A sync for a phone's earlier link changes nothing.
        assertFalse(LinkStore(file).update("p0") { it.copy(released = false) })
        LinkStore(file).clear("p0")
        assertTrue(LinkStore(file).load()!!.released)
        LinkStore(file).clear("p1")
        assertNull(LinkStore(file).load())
    }
}
