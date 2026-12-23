package org.ascensionassociation.roamcompanion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestrictionsTest {
    @Test
    fun `private space is only blocked where Android has it`() {
        assertFalse("no_add_private_profile" in Restrictions.forSdk(34))
        assertTrue("no_add_private_profile" in Restrictions.forSdk(35))
    }

    @Test
    fun `USB debugging is never part of the ordinary lock`() {
        assertFalse("no_debugging_features" in Restrictions.forSdk(37))
    }

    @Test
    fun `each restriction is listed once`() {
        assertEquals(Restrictions.all.size, Restrictions.all.map { it.key }.toSet().size)
    }
}
