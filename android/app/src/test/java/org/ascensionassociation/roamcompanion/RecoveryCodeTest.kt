package org.ascensionassociation.roamcompanion

import org.ascensionassociation.roamcompanion.RecoveryCode.Moment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecoveryCodeTest {
    @get:Rule val folder = TemporaryFolder()

    private var now = Moment(boot = 7, sinceBoot = 500_000)
    private val file by lazy { folder.root.resolve("code") }

    /** A new one each time, as after the app restarts. */
    private val code get() = RecoveryCode(file) { now }

    private fun pass(minutes: Int) {
        now = now.copy(sinceBoot = now.sinceBoot + minutes * MINUTE)
    }

    private fun wrong(times: Int) = repeat(times) { assertFalse(code.matches("000000")) }

    @Test
    fun `codes are six digits and differ`() {
        val made = List(20) { RecoveryCode.make() }
        made.forEach { assertTrue(it, Regex("[0-9]{6}").matches(it)) }
        assertNotEquals(1, made.toSet().size)
    }

    @Test
    fun `only the code that was set matches`() {
        code.set("482719")
        assertFalse(code.matches("482718"))
        assertFalse(code.matches("48271"))
        assertFalse(code.matches(""))
        assertTrue(code.matches("482719"))
        assertTrue(code.matches(" 482 719 "))
    }

    @Test
    fun `nothing matches before one is set or after it's cleared`() {
        assertFalse(code.matches("482719"))
        code.set("482719")
        code.clear()
        assertFalse(code.matches("482719"))
    }

    @Test
    fun `the code itself isn't kept`() {
        code.set("482719")
        assertFalse("482719" in file.readText())
    }

    @Test
    fun `five wrong codes start waits that grow to an hour`() {
        code.set("482719")
        wrong(4)
        assertEquals(0, code.waitLeft())
        assertEquals(1, code.freeTriesLeft())
        for (minutes in listOf(1, 5, 15, 60, 60, 60)) {
            wrong(1)
            assertEquals(minutes * MINUTE, code.waitLeft())
            pass(minutes)
            assertEquals(0, code.waitLeft())
        }
        assertTrue(code.matches("482719"))
    }

    @Test
    fun `during a wait even the right code is refused, and tries don't extend it`() {
        code.set("482719")
        wrong(6 - 1)
        assertFalse(code.matches("482719"))
        wrong(3)
        assertEquals(1 * MINUTE, code.waitLeft())
        pass(1)
        assertTrue(code.matches("482719"))
    }

    @Test
    fun `a restart starts the wait over`() {
        code.set("482719")
        wrong(5)
        now = Moment(boot = 8, sinceBoot = 20_000)
        assertEquals(1 * MINUTE - 20_000, code.waitLeft())
        assertFalse(code.matches("482719"))
        pass(1)
        assertTrue(code.matches("482719"))
    }

    @Test
    fun `the right code gives the free tries back, and part of a code isn't a try`() {
        code.set("482719")
        wrong(4)
        assertFalse(code.matches("4827"))
        assertEquals(1, code.freeTriesLeft())
        assertTrue(code.matches("482719"))
        assertEquals(5, code.freeTriesLeft())
    }

    private companion object {
        const val MINUTE = 60_000L
    }
}
