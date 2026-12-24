package com.musicone.playerstyle

import androidx.compose.runtime.*
import kotlin.math.abs

internal val tempoSources = setOf("@audio.bpm", "@audio.phase", "@audio.confidence")

/** 基于宿主已有的低频瞬态估算节拍，不在播放线程添加分析或保留 PCM。 */
internal class MscsTempo {
    var bpm by mutableFloatStateOf(0f)
        private set
    var phase by mutableFloatStateOf(0f)
        private set
    var confidence by mutableFloatStateOf(0f)
        private set
    private var beat = -1L
    private var armed = true
    private var period = 0f
    private var peak = 0f

    fun advance(ms: Long, pulse: Float) {
        peak = maxOf(pulse, peak * .985f)
        if (pulse <= peak * .45f) armed = true
        if (beat >= 0 && ms - beat > 1500L) {
            period = 0f
            confidence = 0f
            bpm = 0f
            phase = 0f
            beat = -1L
        }
        if (armed && pulse > .04f && pulse >= peak * .8f && (beat < 0 || ms - beat >= 250L)) {
            val interval = (ms - beat).toFloat()
            if (beat >= 0) {
                if (period == 0f || abs(interval - period) > period * .18f) {
                    period = interval
                    confidence = 0f
                    bpm = 0f
                } else {
                    period += (interval - period) * .2f
                    confidence = (confidence + .25f).coerceAtMost(1f)
                    bpm = 60000f / period
                }
            }
            beat = ms
            armed = false
        }
        if (bpm > 0) phase = ((ms - beat) / period) % 1f
    }
}

@Composable
internal fun rememberMscsTempo(env: MscsEnvironment, enabled: Boolean): MscsTempo {
    val now = env.signals.timeline.value
    val active = enabled && now.advancing && LocalMscsFixedHost.current == null
    val tempo = remember(now.trackId, active) { MscsTempo() }
    if (active) LaunchedEffect(tempo, env) {
        while (true) {
            val time = withFrameNanos { it }
            tempo.advance(time / 1000000L, env.signals.value("@audio.beat"))
        }
    }
    return tempo
}
