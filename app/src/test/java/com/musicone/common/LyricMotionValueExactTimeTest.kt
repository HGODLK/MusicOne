package com.musicone

import androidx.compose.animation.core.spring
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LyricMotionValueExactTimeTest {
    /** 120Hz 下减速段每帧位移应单调递减，不能出现毫秒取整造成的“三帧一跳”。 */
    @Test
    fun decelerationStepsAreMonotonicAt120Hz() {
        val motion = LyricMotionValue(0f)
        motion.retarget(500f, spring(dampingRatio = 1f, stiffness = 200f))
        val frame = 8_333_333L
        var previous = motion.value
        val steps = ArrayList<Float>()
        repeat(120) {
            motion.advance(frame)
            steps += motion.value - previous
            previous = motion.value
        }
        val peak = steps.indices.maxBy { steps[it] }
        for (i in peak + 1 until steps.size) {
            if (steps[i] < .01f) break
            assertTrue("第 $i 帧位移 ${steps[i]} 大于上一帧 ${steps[i - 1]}", steps[i] <= steps[i - 1] + abs(steps[i - 1]) * .001f)
        }
    }
}
