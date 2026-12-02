package com.musicone

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.cosh
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** 均衡与分频平衡使用的滤波器形状。 */
internal enum class BiquadShape { PEAKING, LOW_SHELF, HIGH_SHELF, LOW_PASS, HIGH_PASS }

/** 双二阶滤波器系数（a0 已归一为 1），按直接型 II 转置结构运算。 */
internal class BiquadCoefficients(
    val b0: Double, val b1: Double, val b2: Double,
    val a1: Double, val a2: Double,
) {
    /** 数字频率 w（弧度/样本）处的功率增益 |H|²。 */
    fun magnitudeSquared(w: Double): Double {
        val c1 = cos(w); val s1 = sin(w)
        val c2 = cos(2 * w); val s2 = sin(2 * w)
        val nr = b0 + b1 * c1 + b2 * c2
        val ni = -(b1 * s1 + b2 * s2)
        val dr = 1 + a1 * c1 + a2 * c2
        val di = -(a1 * s1 + a2 * s2)
        return (nr * nr + ni * ni) / (dr * dr + di * di)
    }

    /** 两个极点都在单位圆内（留一点余量）。 */
    val stable: Boolean get() = abs(a2) < 0.99999 && abs(a1) < 1 + a2

    companion object {
        val IDENTITY = BiquadCoefficients(1.0, 0.0, 0.0, 0.0, 0.0)
    }
}

/**
 * 滤波器设计：极点按冲激不变法匹配模拟原型，零点按 0、Nyquist、中心频率三点幅度匹配（Vicanek 匹配二阶滤波器）。
 * 普通双线性变换在高频会把峰形挤窄（44.1k 下 16k 频段明显），匹配法让高频段形状接近模拟原型。
 * 模拟原型与 RBJ 均衡手册一致：峰值增减对称、搁架以 f0 为半增益点。
 */
internal object BiquadDesign {
    /** 极点角频率上限：超过后冲激不变法折叠，三点匹配会在中频解出深坑，改用预畸变双线性设计。 */
    private const val MAX_POLE_W = 0.85 * PI
    /** 零点匹配点上限：太靠近 Nyquist 时 φ2 趋零，解出的系数不稳定。 */
    private const val MAX_MATCH_W = 0.9 * PI

    fun design(shape: BiquadShape, frequencyHz: Double, gainDb: Double, q: Double, sampleRate: Int): BiquadCoefficients {
        if (sampleRate <= 0 || frequencyHz <= 0.0) return BiquadCoefficients.IDENTITY
        // 峰值衰减用等量提升取倒数：极点匹配对窄极点（提升）更准，原型增减对称，倒数即精确的衰减。
        // 倒数的极点是提升的零点，零点不在单位圆内时退回直接设计。
        if (gainDb < 0 && shape == BiquadShape.PEAKING) {
            val boost = matched(shape, frequencyHz, -gainDb, q, sampleRate)
            val inverted = BiquadCoefficients(1 / boost.b0, boost.a1 / boost.b0, boost.a2 / boost.b0, boost.b1 / boost.b0, boost.b2 / boost.b0)
            if (inverted.stable) return inverted
        }
        return matched(shape, frequencyHz, gainDb, q, sampleRate)
    }

    private fun matched(shape: BiquadShape, frequencyHz: Double, gainDb: Double, q: Double, sampleRate: Int): BiquadCoefficients {
        val proto = prototype(shape, gainDb, q.coerceIn(0.05, 30.0))
        val w0 = 2 * PI * frequencyHz / sampleRate
        // 极点：模拟分母 d2 s² + d1 s + d0（s 按 f0 归一）
        val wn = sqrt(proto.d0 / proto.d2)
        val zeta = proto.d1 / (2 * sqrt(proto.d0 * proto.d2))
        val w = wn * w0
        if (w > MAX_POLE_W || w0 > MAX_POLE_W) return bilinear(shape, frequencyHz, gainDb, q, sampleRate)
        val decay = exp(-zeta * w)
        val a2 = exp(-2 * zeta * w)
        val a1 = if (zeta <= 1.0) -2 * decay * cos(sqrt(1 - zeta * zeta) * w)
            else -2 * decay * cosh(sqrt(zeta * zeta - 1) * w)
        val bigA0 = (1 + a1 + a2).pow(2)
        val bigA1 = (1 - a1 + a2).pow(2)
        val bigA2 = -4 * a2
        // 目标幅度取自模拟原型在真实频率处的值
        val nyquistHz = sampleRate / 2.0
        val target0 = proto.magnitudeSquared(0.0)
        val target1 = proto.magnitudeSquared(nyquistHz / frequencyHz)
        val wm = min(w0, MAX_MATCH_W)
        val matchHz = wm * sampleRate / (2 * PI)
        val targetM = proto.magnitudeSquared(matchHz / frequencyHz)
        val phi1 = sin(wm / 2).pow(2)
        val phi0 = 1 - phi1
        val phi2 = 4 * phi0 * phi1
        val denM = bigA0 * phi0 + bigA1 * phi1 + bigA2 * phi2
        // 高通：零点固定为 DC 双零点，只按匹配点定增益
        if (shape == BiquadShape.HIGH_PASS) {
            val b0 = sqrt(denM * targetM) / (4 * phi1)
            return BiquadCoefficients(b0, -2 * b0, b0, a1, a2)
        }
        // 低通：一阶分子（Nyquist 零点附近），按 DC 与匹配点两点定
        if (shape == BiquadShape.LOW_PASS) {
            val lpB0 = bigA0 * target0
            val lpB1 = max(0.0, (denM * targetM - lpB0 * phi0) / phi1)
            val b0 = (sqrt(lpB0) + sqrt(lpB1)) / 2
            return BiquadCoefficients(b0, sqrt(lpB0) - b0, 0.0, a1, a2)
        }
        val bigB0 = max(0.0, bigA0 * target0)
        val bigB1 = max(0.0, bigA1 * target1)
        val bigB2 = (denM * targetM - bigB0 * phi0 - bigB1 * phi1) / phi2
        val s0 = sqrt(bigB0)
        val s1 = sqrt(bigB1)
        val half = (s0 + s1) / 2
        val b1 = (s0 - s1) / 2
        val disc = max(0.0, half * half + bigB2)
        val b0 = (half + sqrt(disc)) / 2
        val b2 = if (b0 > 1e-12) half - b0 else 0.0
        return BiquadCoefficients(b0, b1, b2, a1, a2)
    }

    /** RBJ 均衡手册的双线性设计（中心频率预畸变），只用于极点贴近 Nyquist、匹配法不适用的高频搁架与峰值。 */
    private fun bilinear(shape: BiquadShape, frequencyHz: Double, gainDb: Double, q: Double, sampleRate: Int): BiquadCoefficients {
        val w0 = 2 * PI * min(frequencyHz, sampleRate * 0.49) / sampleRate
        val a = 10.0.pow(gainDb / 40.0)
        val sa = sqrt(a)
        val cw = cos(w0)
        val alpha = sin(w0) / (2 * q.coerceIn(0.05, 30.0))
        val (b, d) = when (shape) {
            BiquadShape.PEAKING -> doubleArrayOf(1 + alpha * a, -2 * cw, 1 - alpha * a) to doubleArrayOf(1 + alpha / a, -2 * cw, 1 - alpha / a)
            BiquadShape.LOW_SHELF -> doubleArrayOf(
                a * ((a + 1) - (a - 1) * cw + 2 * sa * alpha), 2 * a * ((a - 1) - (a + 1) * cw), a * ((a + 1) - (a - 1) * cw - 2 * sa * alpha),
            ) to doubleArrayOf((a + 1) + (a - 1) * cw + 2 * sa * alpha, -2 * ((a - 1) + (a + 1) * cw), (a + 1) + (a - 1) * cw - 2 * sa * alpha)
            BiquadShape.HIGH_SHELF -> doubleArrayOf(
                a * ((a + 1) + (a - 1) * cw + 2 * sa * alpha), -2 * a * ((a - 1) + (a + 1) * cw), a * ((a + 1) + (a - 1) * cw - 2 * sa * alpha),
            ) to doubleArrayOf((a + 1) - (a - 1) * cw + 2 * sa * alpha, 2 * ((a - 1) - (a + 1) * cw), (a + 1) - (a - 1) * cw - 2 * sa * alpha)
            BiquadShape.LOW_PASS -> doubleArrayOf((1 - cw) / 2, 1 - cw, (1 - cw) / 2) to doubleArrayOf(1 + alpha, -2 * cw, 1 - alpha)
            BiquadShape.HIGH_PASS -> doubleArrayOf((1 + cw) / 2, -(1 + cw), (1 + cw) / 2) to doubleArrayOf(1 + alpha, -2 * cw, 1 - alpha)
        }
        val n = d[0]
        return BiquadCoefficients(b[0] / n, b[1] / n, b[2] / n, d[1] / n, d[2] / n)
    }

    /** 模拟原型在频率 f 处的功率增益，频响曲线与自动前置增益用（与数字实现吻合到 Nyquist 附近）。 */
    fun analogMagnitudeSquared(shape: BiquadShape, frequencyHz: Double, gainDb: Double, q: Double, atHz: Double): Double =
        if (frequencyHz <= 0.0) 1.0 else prototype(shape, gainDb, q.coerceIn(0.05, 30.0)).magnitudeSquared(atHz / frequencyHz)

    private class Prototype(val n2: Double, val n1: Double, val n0: Double, val d2: Double, val d1: Double, val d0: Double) {
        fun magnitudeSquared(omega: Double): Double {
            val o2 = omega * omega
            val nr = n0 - n2 * o2; val ni = n1 * omega
            val dr = d0 - d2 * o2; val di = d1 * omega
            return (nr * nr + ni * ni) / (dr * dr + di * di)
        }
    }

    private fun prototype(shape: BiquadShape, gainDb: Double, q: Double): Prototype {
        val a = 10.0.pow(gainDb / 40.0)
        val sa = sqrt(a)
        return when (shape) {
            BiquadShape.PEAKING -> Prototype(1.0, a / q, 1.0, 1.0, 1 / (a * q), 1.0)
            BiquadShape.LOW_SHELF -> Prototype(a, a * sa / q, a * a, a, sa / q, 1.0)
            BiquadShape.HIGH_SHELF -> Prototype(a * a, a * sa / q, a, 1.0, sa / q, a)
            BiquadShape.LOW_PASS -> Prototype(0.0, 0.0, 1.0, 1.0, 1 / q, 1.0)
            BiquadShape.HIGH_PASS -> Prototype(1.0, 0.0, 0.0, 1.0, 1 / q, 1.0)
        }
    }
}
