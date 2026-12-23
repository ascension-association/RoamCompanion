package org.ascensionassociation.roamcompanion

import android.os.UserManager

/** An Android restriction, and the first Android version (API level) that has it. */
data class Restriction(val key: String, val sinceSdk: Int = 30)

/**
 * What a locked phone doesn't allow. Turning off USB debugging isn't here:
 * it cuts off the computer that sets the phone up, so it comes last, on its
 * own ([Lock.setDebuggingBlocked]).
 */
object Restrictions {
    val all = listOf(
        Restriction(UserManager.DISALLOW_FACTORY_RESET),
        Restriction(UserManager.DISALLOW_SAFE_BOOT),
        Restriction(UserManager.DISALLOW_ADD_USER),
        Restriction(UserManager.DISALLOW_USER_SWITCH),
        // The constant is only in Android 15 and later.
        Restriction("no_add_private_profile", 35),
        Restriction(UserManager.DISALLOW_CONFIG_VPN),
        Restriction(UserManager.DISALLOW_CONFIG_PRIVATE_DNS),
        Restriction(UserManager.DISALLOW_CONFIG_DATE_TIME),
        Restriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY),
        Restriction(UserManager.DISALLOW_CONFIG_TETHERING),
    )

    fun forSdk(sdk: Int) = all.filter { sdk >= it.sinceSdk }.map { it.key }
}
