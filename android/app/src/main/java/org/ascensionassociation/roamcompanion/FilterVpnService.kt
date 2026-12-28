package org.ascensionassociation.roamcompanion

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.ascensionassociation.fltr.filter.mobile.Mobile
import org.ascensionassociation.fltr.filter.mobile.Protection

/**
 * The phone's one VPN. Normally it carries DNS, answered on the phone by
 * FLTR's own filter ([Protection]), and passes on connections to Meta, for
 * WhatsApp's calls ([Mobile.carriedRoutes]). To stop the internet, it takes every
 * app's traffic and drops it. Roam Companion is left out of it, so it can
 * always download its lists and hear from the appliance.
 */
class FilterVpnService : VpnService() {
    /** The VPN that drops everything, while the internet is stopped. */
    @Volatile private var dropping: ParcelFileDescriptor? = null

    /** The VPN waiting for the lists to load; only [worker] uses it. */
    private var loading: ParcelFileDescriptor? = null

    /** Everything that changes the VPN or the filter runs here, one at a time. */
    private lateinit var worker: ScheduledExecutorService

    /** Loads and downloads the lists: that can take minutes, and stopping the internet mustn't wait for it. */
    private lateinit var loader: ScheduledExecutorService

    private val guard = Hold(this, GuardService::class.java)

    override fun onCreate() {
        super.onCreate()
        running = this
        guard.start()
        worker = Executors.newSingleThreadScheduledExecutor()
        loader = Executors.newSingleThreadScheduledExecutor()
        loader.scheduleWithFixedDelay(::refreshLists, 1, RETRY_MINUTES, TimeUnit.MINUTES)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        reconnect()
        return START_STICKY
    }

    private fun reconnect() {
        runCatching { worker.execute(::connect) } // refused once it's shutting down
    }

    private fun connect() {
        runCatching { if (isBlocking(this)) drop() else filter() }.onFailure(::retry)
    }

    private fun retry(why: Throwable) {
        Log.w(Lock.TAG, "starting the VPN", why)
        state = "failed: ${why.message}"
        // The last VPN, or one nothing answers, stays up meanwhile: lookups fail rather than get around it.
        runCatching { worker.schedule(::connect, 5, TimeUnit.SECONDS) }
    }

    private fun filter() {
        // WhatsApp sends its calls from this IPv4 address, or without one here from
        // the mobile network's even on Wi-Fi. Answers only find their way back if
        // the calls go through this VPN: see carriedRoutes below.
        val tun = build(Mobile.ClientV4, Mobile.ClientV6) {
            addRoute(Mobile.ResolverV6, 128)
            addDnsServer(Mobile.ResolverV6)
            for (route in (Mobile.blockedRoutes() + ' ' + Mobile.carriedRoutes()).split(' ')) {
                val (address, bits) = route.split('/')
                addRoute(address, bits.toInt())
            }
        }
        dropping = null
        loading?.close()
        loading = null
        current?.let { return answer(it, tun) }
        // Lookups already come here, and wait while the lists load.
        state = "loading"
        loading = tun
        loader.execute {
            val filter = runCatching { protection(this) }
            runCatching {
                worker.execute {
                    if (loading !== tun) return@execute // replaced, and closed, meanwhile
                    // On a failure the VPN stays up, unanswered, until the retry replaces it.
                    filter.mapCatching {
                        loading = null
                        answer(it, tun)
                    }.onFailure(::retry)
                }
            }
        }
    }

    /** Answers the lookups arriving on [tun], which the filter then owns. */
    private fun answer(filter: Protection, tun: ParcelFileDescriptor) {
        filter.start(tun.detachFd().toLong(), MTU.toLong())
        state = "filtering"
        if (filter.listsUpdated() == 0L) runCatching { loader.execute(::refreshLists) }
    }

    private fun drop() {
        val tun = build("10.111.223.2", "fd66:6c74:7201::2") {
            addRoute("0.0.0.0", 0)
            addRoute("::", 0)
            addDnsServer("10.111.223.1") // nothing is there: lookups are dropped too
        }
        dropping = tun
        state = "blocking"
        thread(name = "drop") { read(tun) }
        loading?.close()
        loading = null
        current?.stop()
    }

    private fun build(v4: String, v6: String, routes: Builder.() -> Unit): ParcelFileDescriptor =
        Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(MTU)
            .addAddress(v4, 32)
            .addAddress(v6, 128)
            .addDisallowedApplication(packageName)
            .setMetered(false)
            .apply(routes)
            .establish() ?: error("Android refused the VPN")

    /** Reads [mine]'s packets and drops them until it's no longer the VPN in use, then closes it. */
    private fun read(mine: ParcelFileDescriptor) {
        val packet = ByteArray(32 * 1024)
        val poll = StructPollfd().apply {
            fd = mine.fileDescriptor
            events = OsConstants.POLLIN.toShort()
        }
        runCatching {
            // Closing a VPN doesn't wake a waiting read, so wait in short turns.
            while (dropping === mine) {
                if (Os.poll(arrayOf(poll), 500) > 0) Os.read(mine.fileDescriptor, packet, 0, packet.size)
            }
        }.onFailure { Log.w(Lock.TAG, "reading the VPN", it) }
        mine.close()
    }

    /** Downloads the lists that are a day old or missing; the filter skips the others. */
    private fun refreshLists() {
        refreshing = true
        runCatching { current?.refreshLists() }.onFailure { Log.i(Lock.TAG, "lists: ${it.message}") }
        refreshing = false
    }

    override fun onRevoke() {
        close()
        super.onRevoke()
    }

    override fun onDestroy() {
        close()
        guard.stop()
        super.onDestroy()
    }

    private fun close() {
        if (running === this) running = null
        dropping = null
        runCatching {
            worker.execute {
                loading?.close()
                loading = null
                // A newer service may have the filter by now.
                if (running == null) {
                    current?.stop()
                    state = "off"
                }
            }
        }
        worker.shutdown()
        loader.shutdown()
    }

    companion object {
        private const val MTU = 1500
        private const val RETRY_MINUTES = 15L
        private const val BLOCKING = "blocking"

        @Volatile private var running: FilterVpnService? = null

        @Volatile private var current: Protection? = null

        @Volatile private var state = "off"

        @Volatile private var refreshing = false

        /** The filter, loading its lists from disk the first time. They must be readable before the first unlock. */
        @Synchronized
        private fun protection(context: Context): Protection = current ?: run {
            val dir = File(context.createDeviceProtectedStorageContext().filesDir, "protect").apply { mkdirs() }
            Mobile.newProtection(dir.path).also { current = it }
        }

        fun status(): String = buildString {
            append(state)
            current?.let {
                val lists = when {
                    refreshing -> "checking for newer lists"
                    it.listsUpdated() == 0L -> "lists not complete yet"
                    else -> "lists complete"
                }
                append(" (${it.domains()} sites blocked, $lists; ${it.blockedToday()} lookups blocked today)")
            }
        }

        private fun isBlocking(context: Context) = Lock.prefs(context).getBoolean(BLOCKING, false)

        /** Stops the internet for every other app, or lets it through the filter; kept over a restart. */
        fun setBlocking(context: Context, blocking: Boolean) {
            Lock.prefs(context).edit().putBoolean(BLOCKING, blocking).commit()
            running?.reconnect() ?: Lock(context).keepVpn()
        }
    }
}
