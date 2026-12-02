package com.musicone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ArtworkAtmosphereSofteningTest {
    private fun channel(color: Int, shift: Int) = color shr shift and 0xFF
    private fun luma(color: Int) = (channel(color, 16) * 299 + channel(color, 8) * 587 + channel(color, 0) * 114) / 1000

    /** 白封面里的一格纯黑不能保留成黑洞：收敛后应明显提亮，其余白格基本不变。 */
    @Test fun blackCellInWhiteFieldIsLiftedTowardTheWhole() {
        val white = 0xFFF5F5F5.toInt()
        val field = IntArray(16) { white }.also { it[5] = 0xFF000000.toInt() }
        val softened = softenAtmosphereField(field)
        assertTrue("黑格亮度 ${luma(softened[5])}", luma(softened[5]) > 110)
        assertTrue(abs(luma(softened[0]) - luma(white)) < 12)
    }

    /** 本来就接近的颜色几乎不动，透明度原样保留。 */
    @Test fun closeColorsAndAlphaArePreserved() {
        val field = intArrayOf(0xFF6A4C93.toInt(), 0xFF6F5098.toInt(), 0x80684A90.toInt(), 0xFF6C4E95.toInt())
        val softened = softenAtmosphereField(field)
        field.indices.forEach { index ->
            assertEquals(field[index] ushr 24, softened[index] ushr 24)
            for (shift in intArrayOf(16, 8, 0)) assertTrue(abs(channel(field[index], shift) - channel(softened[index], shift)) <= 3)
        }
    }
}
