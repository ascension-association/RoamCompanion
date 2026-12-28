package org.ascensionassociation.roamcompanion

import android.app.Activity
import android.app.Application
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log

/**
 * Android doesn't restart an always-on VPN whose app crashed. So the VPN's
 * process and a second, nearly empty one each hold on to the other: whichever
 * dies is started again, and a restarted app turns its VPN back on. If both
 * are gone, [CheckJob] starts them again within about 15 minutes.
 */
class RoamApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Android may show "Roam Companion has stopped", and until someone closes
        // that, a crashed process stays: it answers nothing, and the other one
        // doesn't notice. So a crash ends the process at once, unannounced.
        Thread.setDefaultUncaughtExceptionHandler { thread, why ->
            try {
                Log.e(Lock.TAG, "crashed on ${thread.name}", why)
            } finally {
                Process.killProcess(Process.myPid())
            }
        }
        // The guard's process does its own checking.
        if (getProcessName() == packageName) {
            Lock(this).keepVpn()
            Sync.of(this).kick()
            ScreenTime.of(this)
        }
    }
}

/**
 * Keeps [service], in the other process, running. Android itself restarts a
 * service that something holds on to, but gives up when it crashes again
 * soon, so this asks again every two seconds until it's back.
 */
class Hold(private val context: Context, private val service: Class<out Service>, private val whileGone: () -> Unit = {}) {
    private val handler = Handler(Looper.getMainLooper())
    private val again: Runnable = object : Runnable {
        override fun run() {
            whileGone()
            runCatching { context.unbindService(connection) }
            bind()
            handler.postDelayed(this, 2_000)
        }
    }
    private val connection: ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            Log.i(Lock.TAG, "${service.simpleName} is running")
            handler.removeCallbacks(again)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            Log.w(Lock.TAG, "${service.simpleName} stopped")
            handler.removeCallbacks(again)
            handler.post(again)
        }
    }

    private fun bind() {
        runCatching { context.bindService(Intent(context, service), connection, Context.BIND_AUTO_CREATE) }
            .onFailure { Log.w(Lock.TAG, "holding ${service.simpleName}", it) }
    }

    fun start() {
        handler.postDelayed(again, 2_000)
        bind()
    }

    fun stop() {
        handler.removeCallbacks(again)
        runCatching { context.unbindService(connection) }
    }
}

/** Runs in a process of its own and brings the VPN back when the main one dies. */
class GuardService : Service() {
    private val main = Hold(this, AliveService::class.java, ::wake)
    private var wait = FIRST_WAIT
    private var next = 0L

    /**
     * After two crashes within a minute, Android starts an app again only
     * for something on the screen. A device owner may open a screen from the
     * background, so this opens [WakeActivity], which shows nothing; less
     * and less often, should the app keep crashing.
     */
    private fun wake() {
        val lock = Lock(this)
        lock.keepVpn()
        val now = SystemClock.elapsedRealtime()
        if (now - next > LONGEST_WAIT) wait = FIRST_WAIT // it ran well for a while
        if (now < next || !lock.isLocked) return
        next = now + wait
        wait = (wait * 2).coerceAtMost(LONGEST_WAIT)
        runCatching { startActivity(Intent(this, WakeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Log.w(Lock.TAG, "waking the app", it) }
    }

    override fun onCreate() {
        super.onCreate()
        main.start()
        // Android ends a service that is only held on to along with its holder,
        // just when it's needed; one that was started stays.
        runCatching { startService(Intent(this, GuardService::class.java)) }
            .onFailure { Log.w(Lock.TAG, "starting the guard", it) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onBind(intent: Intent): IBinder = Binder()

    override fun onDestroy() {
        main.stop()
        super.onDestroy()
    }

    private companion object {
        const val FIRST_WAIT = 4_000L
        const val LONGEST_WAIT = 5 * 60_000L
    }
}

/** Shows nothing and closes at once: opening it is what starts the main process. */
class WakeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        finish()
    }
}

/** Something in the main process for the guard to hold on to. */
class AliveService : Service() {
    override fun onBind(intent: Intent): IBinder = Binder()
}

/** After a restart, in case Android had cleared the always-on VPN before it. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Lock(context).keepVpn()
}

/**
 * The last resort: starting it starts the main process, which turns the VPN
 * back on. A linked phone also syncs in it: a released one is an ordinary app
 * again, which Android lets use the network in the background only in a job.
 */
class CheckJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Lock(this).keepVpn()
        val sync = Sync.of(this)
        if (!sync.isLinked) return false
        sync.now { jobFinished(params, params.jobId == TELL && sync.isLinked) }
        return true
    }

    override fun onStopJob(params: JobParameters) = false

    companion object {
        private const val ID = 1
        private const val TELL = 2

        fun schedule(context: Context) {
            context.getSystemService(JobScheduler::class.java).schedule(
                JobInfo.Builder(ID, ComponentName(context, CheckJob::class.java))
                    .setPeriodic(JobInfo.getMinPeriodMillis())
                    .setPersisted(true)
                    .build(),
            )
        }

        /** Runs once, as soon as there's a network, and again until the appliance knows of the release. */
        fun tellRelease(context: Context) {
            context.getSystemService(JobScheduler::class.java).schedule(
                JobInfo.Builder(TELL, ComponentName(context, CheckJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .build(),
            )
        }

        fun cancel(context: Context) = context.getSystemService(JobScheduler::class.java).cancel(ID)
    }
}
