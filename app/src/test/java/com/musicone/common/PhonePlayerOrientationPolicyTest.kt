package com.musicone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhonePlayerOrientationPolicyTest {
    private val policy = PhonePlayerOrientationPolicy

    @Test fun phonePolicyStopsAt600DpAndRejectsUnknownWidth() {
        assertFalse(policy.isPhone(0))
        assertTrue(policy.isPhone(360))
        assertTrue(policy.isPhone(599))
        assertFalse(policy.isPhone(600))
        assertFalse(policy.isPhone(840))
    }

    @Test fun systemRotationLockIsRespectedUnlessUserOverridesIt() {
        assertTrue(policy.shouldListen(true, true, false, true))
        assertFalse(policy.shouldListen(true, false, false, true))
        assertTrue(policy.shouldListen(true, false, true, true))
        assertTrue(policy.shouldListen(true, true, true, true))
    }

    @Test fun overrideCannotEnableSensorsInBackgroundOrWithoutSensorSupport() {
        for (systemAllowsRotation in listOf(false, true)) {
            for (ignoreRotationLock in listOf(false, true)) {
                assertFalse(policy.shouldListen(false, systemAllowsRotation, ignoreRotationLock, true))
                assertFalse(policy.shouldListen(true, systemAllowsRotation, ignoreRotationLock, false))
            }
        }
    }
}
