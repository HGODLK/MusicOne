package com.musicone

import org.junit.Assert.*
import org.junit.Test

class PlayerCoverResolutionTest {
    @Test fun usesMeasuredPixelsOnlyForVisibleCurrentCoversThatNeedAnUpgrade() {
        assertEquals(1370, playerCoverTarget(true, true, 1370, 768))
        assertEquals(630, playerCoverTarget(true, true, 630, 480))
        assertNull(playerCoverTarget(true, true, 450, 500))
        assertNull(playerCoverTarget(false, true, 1370, 500))
        assertNull(playerCoverTarget(true, false, 1370, 500))
    }
}
