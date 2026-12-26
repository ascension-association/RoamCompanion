package org.ascensionassociation.roamcompanion

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import java.io.File

/** Everything Roam Companion does as Android's device owner, and undoing it. */
class Lock(private val context: Context) {
    private val dpm = context.getSystemService(DevicePolicyManager::class.java)
    private val users = context.getSystemService(UserManager::class.java)
    private val admin = ComponentName(context, AdminReceiver::class.java)
    private val self = context.packageName

    val isOwner get() = dpm.isDeviceOwnerApp(self)

    /**
     * Kept here rather than read from Android's always-on VPN setting, which
     * Android itself clears when it can't start the VPN, such as after crashes.
     * A file, as both processes read it and each caches its preferences.
     */
    var isLocked: Boolean
        get() = isOwner && lockedFile.exists()
        private set(value) {
            if (value) lockedFile.createNewFile() else lockedFile.delete()
        }
    private val files get() = context.createDeviceProtectedStorageContext().filesDir
    private val lockedFile get() = File(files, "locked")
    private val code get() = RecoveryCode(File(files, "recovery")) {
        RecoveryCode.Moment(
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT),
            SystemClock.elapsedRealtime(),
        )
    }

    /** Null if [typed] may undo things: any time while the phone isn't locked, else only the recovery code. If not, why. */
    fun refusal(typed: String): String? {
        if (!isLocked || code.matches(typed)) return null
        waitMessage()?.let { return it }
        return "That isn’t the recovery code. Tries left before a wait: ${code.freeTriesLeft()}."
    }

    /** How long until a code can be tried again, or null if one can be now. */
    fun waitMessage(): String? {
        val minutes = (code.waitLeft() + 59_999) / 60_000
        if (!isLocked || minutes == 0L) return null
        return "Too many wrong codes. Try again in $minutes ${if (minutes == 1L) "minute" else "minutes"}."
    }

    /**
     * Locks the phone. Each step stands alone, so one that a phone maker's
     * Android refuses doesn't stop the rest; returns the ones that failed.
     * [newCode] opens it again; the parent must have it before this. Locking
     * a locked phone again keeps the code it has.
     */
    fun lock(newCode: String): List<String> = steps {
        if (!isLocked) code.set(newCode)
        isLocked = true
        for (key in Restrictions.forSdk(Build.VERSION.SDK_INT)) {
            step(key) {
                dpm.addUserRestriction(admin, key)
                check(users.hasUserRestriction(key)) { "not in effect" }
            }
        }
        step("uninstall") { dpm.setUninstallBlocked(admin, self, true) }
        step("user control") { dpm.setUserControlDisabledPackages(admin, listOf(self)) }
        step("automatic time") { dpm.setAutoTimeEnabled(admin, true) }
        // The restriction above keeps the setting as it is, also a provider
        // chosen before, whose lookups would go around the filter.
        step("private DNS") {
            val result = dpm.setGlobalPrivateDnsModeOpportunistic(admin)
            check(result == DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR) { "refused ($result)" }
        }
        step("Chrome") { dpm.setApplicationRestrictions(admin, CHROME, chromeSettings()) }
        step("support message") {
            dpm.setShortSupportMessage(admin, context.getString(R.string.support_message))
        }
        step("home network") { allowHomeNetwork() }
        // Without lockdown: it would cut off everything the VPN doesn't carry.
        step("always-on VPN") { dpm.setAlwaysOnVpnPackage(admin, self, false) }
        step("check") { CheckJob.schedule(context) }
    }

    /** Undoes [lock] and the rest, and leaves Roam Companion the device owner. */
    fun unlock(): List<String> = steps {
        isLocked = false
        code.clear()
        step("internet") { FilterVpnService.setBlocking(context, false) }
        step("check") {
            if (!Sync.of(context).isLinked) CheckJob.cancel(context)
            context.stopService(Intent(context, GuardService::class.java))
        }
        step("always-on VPN") { dpm.setAlwaysOnVpnPackage(admin, null, false) }
        step("suspended apps") { setSuspended(suspended(), false) }
        for (key in Restrictions.forSdk(Build.VERSION.SDK_INT)) {
            step(key) { dpm.clearUserRestriction(admin, key) }
        }
        step("debugging") { setDebuggingBlocked(false) }
        step("uninstall") { dpm.setUninstallBlocked(admin, self, false) }
        step("user control") { dpm.setUserControlDisabledPackages(admin, emptyList()) }
        step("Chrome") { dpm.setApplicationRestrictions(admin, CHROME, Bundle()) }
        step("support message") { dpm.setShortSupportMessage(admin, null) }
    }

    /**
     * Gives the phone back: unlocks it, then stops being the device owner.
     * If something couldn't be undone, it stays the device owner, as nothing
     * else could undo it afterwards.
     */
    fun release(): List<String> {
        // Android refuses the last step until then, so don't start on the others.
        if (!users.isUserUnlocked) return listOf("unlock the phone’s screen first; nothing has changed")
        val failed = unlock()
        if (failed.isNotEmpty()) return failed
        return steps {
            @Suppress("DEPRECATION") // Still the only way for a device owner to step down.
            step("device owner") { dpm.clearDeviceOwnerApp(self) }
        }
    }

    /** Turns USB debugging off and keeps it off, or allows it and turns it back on. */
    fun setDebuggingBlocked(blocked: Boolean) {
        if (blocked) {
            dpm.addUserRestriction(admin, UserManager.DISALLOW_DEBUGGING_FEATURES)
        } else if (users.hasUserRestriction(UserManager.DISALLOW_DEBUGGING_FEATURES)) {
            dpm.clearUserRestriction(admin, UserManager.DISALLOW_DEBUGGING_FEATURES)
            dpm.setGlobalSetting(admin, Settings.Global.ADB_ENABLED, "1")
        }
    }

    /** Suspends [packages] or lets them run again; throws with the ones Android refused. */
    fun setSuspended(packages: List<String>, suspended: Boolean) {
        if (packages.isEmpty()) return
        val refused = dpm.setPackagesSuspended(admin, packages.toTypedArray(), suspended)
        check(refused.isEmpty()) { "refused: ${refused.joinToString()}" }
        val prefs = prefs(context)
        val now = suspended().toSet().let { if (suspended) it + packages else it - packages.toSet() }
        prefs.edit().putStringSet(SUSPENDED, now).commit()
    }

    private fun suspended() = prefs(context).getStringSet(SUSPENDED, emptySet()).orEmpty().toList()

    /** Starts the always-on VPN again if the phone is locked and Android let it stop. */
    fun keepVpn() {
        if (!isLocked) return
        // Setting it again makes Android start it; a VPN that's running is left alone.
        runCatching { dpm.setAlwaysOnVpnPackage(admin, self, false) }
            .onFailure { Log.w(TAG, "restarting the VPN", it) }
    }

    /** Whether Android lets this app reach the appliance; from Android 17 that takes a permission. */
    val mayUseHomeNetwork
        get() = Build.VERSION.SDK_INT < 37 || context.checkSelfPermission(HOME_NETWORK) == PackageManager.PERMISSION_GRANTED

    /** Grants it without asking, and for good, if this app is the device owner. */
    fun allowHomeNetwork() {
        if (Build.VERSION.SDK_INT < 37 || !isOwner) return
        check(dpm.setPermissionGrantState(admin, self, HOME_NETWORK, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED)) { "refused" }
    }

    /** Whether the lock and the filter are both on, for the parent to see. */
    val isProtecting get() = isLocked && dpm.getAlwaysOnVpnPackage(admin) == self

    fun status(): String = buildString {
        appendLine("device owner: $isOwner")
        appendLine("Android ${Build.VERSION.RELEASE} (${Build.MANUFACTURER} ${Build.MODEL})")
        if (!isOwner) return@buildString
        for (key in Restrictions.forSdk(Build.VERSION.SDK_INT) + UserManager.DISALLOW_DEBUGGING_FEATURES) {
            appendLine("$key: ${users.hasUserRestriction(key)}")
        }
        appendLine("uninstall blocked: ${dpm.isUninstallBlocked(admin, self)}")
        appendLine("user control off: ${self in dpm.getUserControlDisabledPackages(admin)}")
        appendLine("private DNS: ${privateDns()}")
        appendLine("locked: $isLocked")
        appendLine("always-on VPN: ${dpm.getAlwaysOnVpnPackage(admin) == self}")
        appendLine("VPN: ${FilterVpnService.status()}")
        append("suspended: ${suspended().joinToString().ifEmpty { "none" }}")
    }

    private fun privateDns() = when (val mode = dpm.getGlobalPrivateDnsMode(admin)) {
        DevicePolicyManager.PRIVATE_DNS_MODE_OFF -> "off"
        DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC -> "automatic"
        DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME -> "a provider"
        else -> "unknown ($mode)"
    }

    private fun chromeSettings() = Bundle().apply {
        putString("DnsOverHttpsMode", "off")
        putBoolean("ForceGoogleSafeSearch", true)
        putInt("IncognitoModeAvailability", 1) // 1 turns it off
    }

    private class Steps(val failed: MutableList<String> = mutableListOf()) {
        fun step(name: String, run: () -> Unit) {
            runCatching(run).onFailure {
                Log.w(TAG, name, it)
                failed += "$name: ${it.message ?: it.javaClass.simpleName}"
            }
        }
    }

    private fun steps(run: Steps.() -> Unit): List<String> = Steps().apply(run).failed

    companion object {
        const val TAG = "RoamCompanion"
        const val HOME_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val CHROME = "com.android.chrome"
        private const val SUSPENDED = "suspended"

        /** Readable before the phone is first unlocked after a restart. */
        fun prefs(context: Context) =
            context.createDeviceProtectedStorageContext().getSharedPreferences("lock", Context.MODE_PRIVATE)
    }
}
