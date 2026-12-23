package org.ascensionassociation.roamcompanion

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import kotlin.concurrent.thread

/**
 * The trial's VPN. Normally it carries nothing: it routes one unused address
 * and only holds the phone's single VPN place. To stop the internet, it takes
 * every app's traffic and drops it. RoamCompanion is left out of it, so it
 * can still hear from the appliance. FLTR's filter comes later.
 */
class BlockVpnService : VpnService() {
    @Volatile private var tun: ParcelFileDescriptor? = null

    private val guard = Hold(this, GuardService::class.java)

    override fun onCreate() {
        super.onCreate()
        guard.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        running = this
        connect()
        return START_STICKY
    }

    private fun connect() {
        val blocking = isBlocking(this)
        val next = runCatching {
            Builder()
                .setSession(getString(R.string.app_name))
                .addAddress("10.111.223.2", 32)
                .addAddress("fd66:6c74:7201::2", 128)
                .addDisallowedApplication(packageName)
                .setMetered(false)
                .apply {
                    if (blocking) {
                        addRoute("0.0.0.0", 0)
                        addRoute("::", 0)
                        addDnsServer(UNUSED) // lookups are dropped too
                    } else {
                        addRoute(UNUSED, 32)
                    }
                }
                .establish()
        }.onFailure { Log.w(Lock.TAG, "starting the VPN", it) }.getOrNull()
        if (next == null) {
            state = "failed"
            return
        }
        // Android moves traffic to the new one before the old one's thread closes
        // it, so nothing gets out in between.
        tun = next
        state = if (blocking) "blocking" else "on"
        thread(name = "drop") { drop(next) }
    }

    /** Reads [mine]'s packets and drops them until it's no longer the VPN in use, then closes it. */
    private fun drop(mine: ParcelFileDescriptor) {
        val packet = ByteArray(32 * 1024)
        val poll = StructPollfd().apply {
            fd = mine.fileDescriptor
            events = OsConstants.POLLIN.toShort()
        }
        runCatching {
            // Closing a VPN doesn't wake a waiting read, so wait in short turns.
            while (tun === mine) {
                if (Os.poll(arrayOf(poll), 500) > 0) Os.read(mine.fileDescriptor, packet, 0, packet.size)
            }
        }.onFailure { Log.w(Lock.TAG, "reading the VPN", it) }
        mine.close()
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
        tun = null // its thread closes it
        if (running === this) running = null
        state = "off"
    }

    companion object {
        private const val UNUSED = "10.111.223.1"
        private const val BLOCKING = "blocking"

        @Volatile private var running: BlockVpnService? = null

        @Volatile var state = "off"
            private set

        private fun isBlocking(context: Context) = Lock.prefs(context).getBoolean(BLOCKING, false)

        /** Stops the internet for every other app, or lets it through; kept over a restart. */
        fun setBlocking(context: Context, blocking: Boolean) {
            Lock.prefs(context).edit().putBoolean(BLOCKING, blocking).commit()
            running?.connect() ?: Lock(context).keepVpn()
        }
    }
}
