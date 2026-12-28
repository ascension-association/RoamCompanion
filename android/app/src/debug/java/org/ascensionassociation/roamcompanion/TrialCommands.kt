package org.ascensionassociation.roamcompanion

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Process
import android.os.SystemClock
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** Commands for the trial, sent by android/trial.sh; the answer is the broadcast's result. */
class TrialCommands : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val lock = Lock(context)
        val app = intent.getStringExtra("app")
        if (intent.getStringExtra("do") == "online") return online(goAsync())
        if (intent.getStringExtra("do") == "link") return link(context, app!!, goAsync())
        val answer = runCatching {
            when (val command = intent.getStringExtra("do")) {
                "status" -> lock.status()
                "lock" -> {
                    val code = RecoveryCode.make()
                    val had = lock.isLocked
                    report(lock.lock(code)) + if (had) "" else "\nrecovery code: $code"
                }
                "unlock" -> report(lock.unlock())
                // Tries a recovery code as the app does, and changes nothing else.
                "code" -> lock.refusal(app!!) ?: "That is the recovery code."
                "release" -> report(lock.release().also { if (it.isEmpty()) Sync.of(context).releasedHere() })
                "rules" -> Sync.of(context).status()
                "time" -> ScreenTime.of(context).status()
                "block" -> "ok".also { FilterVpnService.setBlocking(context, true) }
                "allow" -> "ok".also { FilterVpnService.setBlocking(context, false) }
                "suspend" -> "ok".also { lock.setSuspended(listOf(app!!), true) }
                "resume" -> "ok".also { lock.setSuspended(listOf(app!!), false) }
                // USB debugging goes off for a minute, then comes back by itself.
                "debugging-off" -> "ok".also {
                    DebuggingBack.schedule(context)
                    lock.setDebuggingBlocked(true)
                }
                // Ends the app the way Android does when memory runs out.
                "die" -> "ok".also { thread { Thread.sleep(500); Process.killProcess(Process.myPid()) } }
                else -> "unknown command: $command"
            }
        }.getOrElse { "failed: $it" }
        resultData = answer
    }

    private fun report(failed: List<String>) =
        if (failed.isEmpty()) "ok" else failed.joinToString("\n", "failed:\n")

    /** Links the phone, without asking, with the text of the FLTR app's code. */
    private fun link(context: Context, code: String, result: PendingResult) {
        thread {
            result.resultData = runCatching { "linked for ${Sync.of(context).link(LinkCode.parse(code)).user}" }
                .getOrElse { "failed: $it" }
            result.finish()
        }
    }

    /** Whether Roam Companion itself reaches the internet. */
    private fun online(result: PendingResult) {
        thread {
            result.resultData = runCatching {
                val c = URL("https://fltr.us/").openConnection() as HttpURLConnection
                c.connectTimeout = 4000
                c.readTimeout = 4000
                "online: ${c.responseCode}"
            }.getOrElse { "offline: $it" }
            result.finish()
        }
    }
}

/** Allows USB debugging again, a minute after a test turned it off or at the next restart. */
class DebuggingBack : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val lock = Lock(context)
        if (lock.isOwner) lock.setDebuggingBlocked(false)
    }

    companion object {
        fun schedule(context: Context) {
            val back = PendingIntent.getBroadcast(
                context,
                0,
                Intent(context, DebuggingBack::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
            context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + 60_000,
                back,
            )
        }
    }
}
