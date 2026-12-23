package org.ascensionassociation.roamcompanion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecoveryCodeTest {
    @get:Rule val folder = TemporaryFolder()

    private val file by lazy { folder.root.resolve("code") }
    private val code by lazy { RecoveryCode(file) }

    @Test
    fun `codes have four groups of four and differ`() {
        val made = RecoveryCode.make()
        assertTrue(made, Regex("([0-9A-HJKMNP-TV-Z]{4}-){3}[0-9A-HJKMNP-TV-Z]{4}").matches(made))
        assertNotEquals(made, RecoveryCode.make())
    }

    @Test
    fun `only the code that was set matches`() {
        code.set("7K3M-Q0XT-9BWE-4HNA")
        assertTrue(code.matches("7K3M-Q0XT-9BWE-4HNA"))
        assertFalse(code.matches("7K3M-Q0XT-9BWE-4HNB"))
        assertFalse(code.matches("7K3M-Q0XT-9BWE"))
        assertFalse(code.matches(""))
    }

    @Test
    fun `it can be typed carelessly`() {
        code.set("1K3M-Q0XT-9BWE-4HNA")
        assertTrue(code.matches(" lk3m qoxt9bwe-4hna "))
    }

    @Test
    fun `nothing matches before one is set or after it's cleared`() {
        assertFalse(code.matches(RecoveryCode.make()))
        val made = RecoveryCode.make()
        code.set(made)
        code.clear()
        assertFalse(code.matches(made))
    }

    @Test
    fun `the code itself isn't kept`() {
        code.set("7K3M-Q0XT-9BWE-4HNA")
        assertFalse("7K3MQ0XT" in file.readText().replace("-", "").uppercase())
        assertEquals(2, file.readText().split(' ').size)
    }
}
