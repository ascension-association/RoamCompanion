package org.ascensionassociation.roamcompanion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.PowerManager
import android.util.Log
import java.io.File
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.concurrent.thread

/**
 * Keeps a linked phone's rules current. While the screen is on, one request
 * after another waits at the appliance for a change; with it off, [CheckJob]
 * asks once about every 15 minutes. The rules are only shown so far, except
 * for a release, which is carried out.
 */
class Sync private constructor(private val context: Context) {
    private val store = LinkStore(File(context.createDeviceProtectedStorageContext().filesDir, "link"))
    private val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    private val turn = Object()
    private var worker: Thread? = null

    /** Asked to look again at once: a new link, the screen coming on, a network, or [CheckJob]. */
    private var kicked = false

    @Volatile private var lastTry = "not yet"

    val isLinked get() = store.load() != null

    /** Starts syncing if the phone is linked, or has it look again now. */
    fun kick() {
        synchronized(turn) {
            kicked = true
            turn.notifyAll()
            if (worker != null || !isLinked) return
            worker = thread(name = "sync") { run() }
        }
    }

    /** Makes one request beside the waiting one, then calls [done]. */
    fun now(done: () -> Unit) {
        thread(name = "sync now") {
            store.load()?.let(::once)
            kick()
            done()
        }
    }

    /** The appliance knows this phone is released. */
    private fun forget(link: Link) {
        store.clear(link.phone)
        if (!isLinked && !Lock(context).isLocked) CheckJob.cancel(context)
    }

    private fun run() {
        var pause = FIRST_PAUSE
        while (true) {
            synchronized(turn) { kicked = false }
            val link = store.load()
            val ok = link != null && once(link)
            synchronized(turn) {
                if (!isLinked) {
                    worker = null
                    return
                }
                if (ok) pause = FIRST_PAUSE
                val end = System.nanoTime() + (if (ok) 0 else pause) * 1_000_000
                if (!ok) pause = (pause * 2).coerceAtMost(LONGEST_PAUSE)
                // Wait out a failure, or the screen being off.
                while (!kicked) {
                    val left = (end - System.nanoTime()) / 1_000_000
                    if (isScreenOn()) {
                        if (left <= 0) break
                        turn.wait(left)
                    } else {
                        turn.wait()
                    }
                }
                if (kicked) pause = FIRST_PAUSE
            }
        }
    }

    /** Notes how a request went, unless the phone has been linked anew since. */
    private fun tried(link: Link, how: String) {
        if (store.load()?.phone == link.phone) lastTry = how
    }

    /** One request, and what follows from its answer. False to try again later. */
    private fun once(link: Link): Boolean {
        val appliance = Appliance(link.url, link.pin, link.token)
        return try {
            if (link.released) {
                appliance.released()
                forget(link)
                return true
            }
            // Read again, so rules changed on the disk don't count.
            val have = runCatching { Rules.read(link.rules, link.familyKey) }.getOrNull()
            // A release that couldn't be finished doesn't need the appliance again.
            if (have?.release == true) return release(link)
            val lock = Lock(context)
            val signed = appliance.sync(have?.version ?: 0, if (isScreenOn()) WAIT_SECONDS else 0, version, lock.isProtecting, lock.isOwner)
            val rules = Rules.accept(signed, link.familyKey, link.phone, have)
            store.update(link.phone) { it.copy(rules = signed) }
            tried(link, "up to date, ${clock(Instant.now())}")
            if (rules.release) release(link) else true
        } catch (e: AnswerException) {
            Log.i(Lock.TAG, "sync: ${e.code} ${e.message}")
            if (e.code == 401 && link.released) forget(link) // it had heard already
            tried(link, if (e.code == 401) "FLTR no longer knows this phone. Ask a parent to link it again." else "${e.message}")
            false
        } catch (e: IOException) {
            Log.i(Lock.TAG, "sync: $e")
            tried(link, "can’t reach FLTR; the last rules stay")
            false
        } catch (e: Refused) {
            Log.w(Lock.TAG, "sync: ${e.message}")
            tried(link, e.message.orEmpty())
            false
        }
    }

    /** A parent released the phone. */
    private fun release(link: Link): Boolean {
        val lock = Lock(context)
        val failed = if (lock.isOwner) lock.release() else emptyList()
        if (failed.isNotEmpty()) {
            Log.w(Lock.TAG, "release: $failed")
            tried(link, "released by a parent, but not finished: ${failed.joinToString()}")
            return false
        }
        releasedHere(link.phone)
        return true
    }

    /** The phone is released: tell the appliance, now or when it can be reached. */
    fun releasedHere(phone: String? = store.load()?.phone) {
        if (phone == null || !store.update(phone) { it.copy(released = true) }) return
        // Not behind the request that's waiting for new rules: someone may be about to remove the app.
        now { if (isLinked) CheckJob.tellRelease(context) }
    }

    /** Links this phone with a scanned [code]. Not for the main thread. */
    fun link(code: LinkCode): Rules {
        runCatching { Lock(context).allowHomeNetwork() }.onFailure { Log.w(Lock.TAG, "home network", it) }
        val link = Appliance(code.url, code.pin, code.token).link(Build.MODEL.take(64), version.take(32))
        val rules = Rules.accept(link.rules, link.familyKey, link.phone, null)
        store.save(link)
        lastTry = "linked, ${clock(Instant.now())}"
        CheckJob.schedule(context)
        kick()
        return rules
    }

    private fun isScreenOn() = context.getSystemService(PowerManager::class.java).isInteractive

    /** The link and its rules, for the app's screen. */
    fun status(now: Instant = Instant.now()): String {
        val link = store.load() ?: return "Not linked to FLTR\n${counted(LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant(), now)}"
        if (link.released) return "Released. Telling FLTR when it can be reached."
        val rules = try {
            Rules.read(link.rules, link.familyKey)
        } catch (e: Refused) {
            return "Linked to FLTR. ${e.message}"
        }
        return buildString {
            appendLine("Linked to FLTR for ${rules.person}")
            if (!Lock(context).isOwner) appendLine(context.getString(R.string.cannot_lock))
            appendLine("Last check: $lastTry")
            appendLine(counted(rules.dayStartAt(now), now))
            appendLine("Time left today: ${text(rules.left(now))}" + if (rules.paused && now < rules.dayEnd) " (paused)" else "")
            appendLine("Bedtime: ${rules.bedtime ?: "none"}")
            if (rules.isHomePaused(now)) appendLine("The whole home is paused" + rules.homePauseUntil?.let { " until ${clock(it)}" }.orEmpty())
            append("Allowed sites: ${rules.allow.joinToString().ifEmpty { "none" }}")
        }
    }

    /** Not taken off the time left yet. */
    private fun counted(dayStart: Instant, now: Instant): String {
        val time = ScreenTime.of(context)
        return "Used on this phone today: ${text(time.used(dayStart, now))}" +
            if (time.hasUsageAccess) "" else ". Usage access is off, so internet calls count too"
    }

    private fun text(d: Duration) = if (d.toHours() > 0) "${d.toHours()} h ${d.toMinutes() % 60} min" else "${d.toMinutes()} min"

    private fun clock(t: Instant): String =
        LocalDateTime.ofInstant(t, ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))

    companion object {
        private const val WAIT_SECONDS = 25
        private const val FIRST_PAUSE = 5_000L
        private const val LONGEST_PAUSE = 60_000L

        /** A release waits for the first unlock after a restart. */
        private val WAKING = setOf(Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_UNLOCKED)

        @Volatile private var instance: Sync? = null

        fun of(context: Context): Sync = instance ?: synchronized(this) {
            instance ?: Sync(context.applicationContext).also { sync ->
                instance = sync
                // Only a running app can hear about the screen.
                context.applicationContext.registerReceiver(
                    object : BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: Intent) {
                            if (intent.action in WAKING) sync.kick()
                        }
                    },
                    IntentFilter().apply { WAKING.forEach(::addAction) },
                )
                // Such as coming home.
                context.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(
                    object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) = sync.kick()
                    },
                )
            }
        }
    }
}
