package org.ascensionassociation.roamcompanion

import android.app.AppOpsManager
import android.app.KeyguardManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.telecom.TelecomManager
import android.util.Log
import java.io.File
import java.time.Duration
import java.time.Instant

enum class Call { NONE, PHONE, INTERNET }

/** What the phone is doing: [front] is the app in front, null if that isn't known. */
data class Use(val unlocked: Boolean, val call: Call = Call.NONE, val front: String? = null) {
    /**
     * Whether this is screen time. Everything is, except being on a call and
     * looking at nothing else: [callApps] are the apps to look at then. If the
     * app in front isn't known, only a regular phone call is left out, so
     * turning off usage access gains nothing.
     */
    fun counts(callApps: Set<String>) = when {
        !unlocked -> false
        call == Call.NONE -> true
        front == null -> call != Call.PHONE
        else -> front !in callApps
    }
}

/**
 * Counts the minutes this phone is used, on any network or none. So far
 * they're only shown. Which app is in front is looked up only during a call,
 * and neither kept nor sent.
 */
class ScreenTime private constructor(private val context: Context) {
    private val minutes = Minutes(File(context.createDeviceProtectedStorageContext().filesDir, "minutes"))
    private val worker = Handler(HandlerThread("screen time").apply { start() }.looper)
    private val power = context.getSystemService(PowerManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val usage = context.getSystemService(UsageStatsManager::class.java)

    /** Since when the phone has been used as [counting] says; only [worker] uses these four. */
    private var since = 0L
    private var counting = false
    private var front: String? = null
    private var asked = 0L

    private val look: Runnable = Runnable { look() }

    private fun look() {
        worker.removeCallbacks(look)
        val now = SystemClock.elapsedRealtime()
        // Late by more than a turn: the app was held up, and nobody knows what happened meanwhile.
        if (counting) minutes.add(Instant.now(), Duration.ofMillis((now - since).coerceAtMost(2 * EVERY)))
        since = now
        counting = runCatching { use().counts(callApps()) }
            .onFailure { Log.w(Lock.TAG, "screen time", it) }
            .getOrDefault(true)
        // The screen coming on starts it again.
        if (power.isInteractive) worker.postDelayed(look, EVERY)
    }

    private fun use(): Use {
        val call = when (audio.mode) {
            AudioManager.MODE_IN_CALL -> Call.PHONE
            AudioManager.MODE_IN_COMMUNICATION -> Call.INTERNET
            else -> Call.NONE
        }
        return Use(
            unlocked = power.isInteractive && !keyguard.isKeyguardLocked,
            call = call,
            front = if (call == Call.NONE) null else front(),
        )
    }

    /** The app opened last, from what Android has noted since it was last asked. */
    private fun front(): String? {
        if (!hasUsageAccess) {
            front = null
            asked = 0
            return null
        }
        val now = System.currentTimeMillis()
        val events = usage.queryEvents(maxOf(asked, now - LOOK_BACK), now + 1) ?: return front
        val event = UsageEvents.Event()
        while (events.getNextEvent(event)) {
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) front = event.packageName
        }
        // Again a little later: Android may note things a moment late.
        asked = now - EVERY
        return front
    }

    private fun callApps(): Set<String> = CALL_APPS + setOfNotNull(
        context.getSystemService(TelecomManager::class.java).defaultDialerPackage,
        // Where a call answered from its notification leaves the phone.
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).resolveActivity(context.packageManager)?.packageName,
    )

    /** Android's "Usage access". The computer grants it at setup; the phone's user can turn it off. */
    val hasUsageAccess: Boolean
        get() {
            val mode = context.getSystemService(AppOpsManager::class.java)
                .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            return mode == AppOpsManager.MODE_ALLOWED ||
                mode == AppOpsManager.MODE_DEFAULT &&
                context.checkSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS) == android.content.pm.PackageManager.PERMISSION_GRANTED
        }

    /** Time this phone was used from [start], a day's start, until [end]. */
    fun used(start: Instant, end: Instant) = minutes.between(start, end)

    /** For the trial: what it sees now. */
    fun status(): String {
        val use = use()
        return "$use, counts: ${use.counts(callApps())}, usage access: $hasUsageAccess"
    }

    companion object {
        private const val EVERY = 5_000L
        private const val LOOK_BACK = 60 * 60_000L

        /**
         * The apps of the appliance's Calls category (nDPI's VoIP), and the
         * screens phone makers show a regular call on.
         */
        val CALL_APPS = setOf(
            "com.android.incallui",
            "com.android.server.telecom",
            "com.discord",
            "com.facebook.orca",
            "com.google.android.apps.googlevoice",
            "com.google.android.apps.tachyon",
            "com.google.android.dialer",
            "com.imo.android.imoim",
            "com.kakao.talk",
            "com.microsoft.teams",
            "com.samsung.android.incallui",
            "com.snapchat.android",
            "com.viber.voip",
            "com.whatsapp",
            "com.whatsapp.w4b",
            "jp.naver.line.android",
            "org.telegram.messenger",
            "org.thoughtcrime.securesms",
        )

        @Volatile private var instance: ScreenTime? = null

        /** Starts counting the first time. */
        fun of(context: Context): ScreenTime = instance ?: synchronized(this) {
            instance ?: ScreenTime(context.applicationContext).also { time ->
                instance = time
                // At once on these, so the time in between is right to the second.
                context.applicationContext.registerReceiver(
                    object : BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: Intent) = time.look()
                    },
                    IntentFilter().apply {
                        addAction(Intent.ACTION_SCREEN_ON)
                        addAction(Intent.ACTION_SCREEN_OFF)
                        addAction(Intent.ACTION_USER_PRESENT)
                    },
                    null,
                    time.worker,
                )
                time.worker.post(time.look)
            }
        }
    }
}
