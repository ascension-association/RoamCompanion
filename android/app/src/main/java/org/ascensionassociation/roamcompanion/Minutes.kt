package org.ascensionassociation.roamcompanion

import java.io.File
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.TreeSet

/**
 * The minutes this phone was used, each only as a number since 1970, so a
 * change of time zone or day start moves none of them. It doesn't know what
 * the phone was used for.
 */
class Minutes(private val file: File) {
    private val used = TreeSet<Long>()

    /** The minute being used now, and for how long so far. */
    private var minute = 0L
    private var inMinute = Duration.ZERO

    init {
        // A damaged file loses its minutes, but mustn't stop the count.
        runCatching {
            if (file.exists()) for (line in file.readLines()) {
                val (from, to) = line.split('-').map(String::toLong)
                require(to - from in 0..KEEP)
                used += from..to
            }
        }
    }

    /** Adds [time] of use that ended at [now]. */
    @Synchronized
    fun add(now: Instant, time: Duration) {
        val m = now.epochSecond / 60
        if (m != minute) {
            minute = m
            inMinute = Duration.ZERO
        }
        inMinute += time
        if (inMinute < ENOUGH || !used.add(m)) return
        used.headSet(m - KEEP).clear()
        save()
    }

    /** Time used from [start], a day's start, until [end]. */
    @Synchronized
    fun between(start: Instant, end: Instant): Duration =
        Duration.ofMinutes(used.subSet(start.epochSecond / 60, end.epochSecond.plus(59) / 60).size.toLong())

    private fun save() {
        val runs = mutableListOf<LongArray>()
        for (m in used) if (runs.lastOrNull()?.get(1) == m - 1) runs.last()[1] = m else runs += longArrayOf(m, m)
        try {
            file.replaceWith(runs.joinToString("\n") { "${it[0]}-${it[1]}" })
        } catch (_: IOException) {
            // Such as a full disk: the count goes on, and the next minute tries again.
        }
    }

    private companion object {
        /** A shorter glance isn't a minute. */
        val ENOUGH: Duration = Duration.ofSeconds(30)

        /** Two days of minutes: a day can last longer than 24 hours, and yesterday's may still have to be sent. */
        const val KEEP = 2 * 24 * 60L
    }
}
