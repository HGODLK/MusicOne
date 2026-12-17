package com.musicone.playerstyle

import org.junit.Assert.assertEquals
import org.junit.Test

class MscsSelfTurningTest {
    /** 只有组件内部自己接了转屏过渡的类型才能列进来；列错了外层不再套过渡，转屏时会直接跳位。 */
    @Test
    fun onlyElementsWithTheirOwnTurnAreListed() {
        assertEquals(setOf("controls", "progress", "time", "lyrics"), MSCS_SELF_TURNING)
    }
}
