package org.ascensionassociation.roamcompanion

import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ScreenTimeTest {
    @get:Rule val folder = TemporaryFolder()

    private val file by lazy { folder.root.resolve("minutes") }
    private val start = Instant.parse("2026-12-28T07:00:00Z")
    private val end = Instant.parse("2026-12-29T07:00:00Z")
    private val calls = setOf("com.whatsapp", "dialer")

    private fun Minutes.use(from: Instant, seconds: Int) {
        for (s in 5..seconds step 5) add(from.plusSeconds(s.toLong() - 1), Duration.ofSeconds(5))
    }

    private fun Minutes.today() = between(start, end).toMinutes()

    @Test
    fun `half a minute of use is a minute, less is none`() {
        val minutes = Minutes(file)
        minutes.use(start, 25)
        assertEquals(0, minutes.today())
        minutes.use(start.plusSeconds(60), 30)
        assertEquals(1, minutes.today())
        minutes.use(start.plusSeconds(120), 300)
        assertEquals(6, minutes.today())
    }

    @Test
    fun `a minute counts once`() {
        val minutes = Minutes(file)
        repeat(3) { minutes.use(start, 60) }
        assertEquals(1, minutes.today())
    }

    @Test
    fun `glances in different minutes don't add up`() {
        val minutes = Minutes(file)
        repeat(10) { minutes.use(start.plusSeconds(it * 60L), 20) }
        assertEquals(0, minutes.today())
    }

    @Test
    fun `only the day's minutes count`() {
        val minutes = Minutes(file)
        minutes.use(start.minusSeconds(60), 60)
        minutes.use(start, 60)
        minutes.use(end.minusSeconds(60), 60)
        minutes.use(end, 60)
        assertEquals(2, minutes.today())
    }

    @Test
    fun `minutes are kept over a restart, for two days`() {
        Minutes(file).use(start, 120)
        Minutes(file).use(start.plusSeconds(600), 60)
        assertEquals(3, Minutes(file).today())
        Minutes(file).use(end.plusSeconds(86_400 + 3600), 60)
        assertEquals(0, Minutes(file).today())
    }

    @Test
    fun `a damaged file starts over`() {
        for (bad in listOf("", "what", "1-99999999999", "5-1", "7")) {
            file.writeText(bad)
            val minutes = Minutes(file)
            minutes.use(start, 60)
            assertEquals(bad, 1, minutes.today())
        }
    }

    @Test
    fun `everything counts while unlocked`() {
        assertTrue(Use(unlocked = true).counts(calls))
        assertTrue(Use(unlocked = true, front = "com.whatsapp").counts(calls))
        assertFalse(Use(unlocked = false).counts(calls))
    }

    @Test
    fun `a call is free, but not what's done beside it`() {
        for (call in listOf(Call.PHONE, Call.INTERNET)) {
            assertFalse(Use(true, call, "com.whatsapp").counts(calls))
            assertTrue(Use(true, call, "browser").counts(calls))
        }
    }

    @Test
    fun `without usage access only a regular phone call is free`() {
        assertFalse(Use(true, Call.PHONE).counts(calls))
        assertTrue(Use(true, Call.INTERNET).counts(calls))
    }
}
