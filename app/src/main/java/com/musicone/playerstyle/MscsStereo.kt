package com.musicone.playerstyle

import androidx.compose.runtime.*
import com.musicone.AudioLevels
import com.musicone.StereoLevels
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val channelBand = Regex("""@audio\.(left|right)Band\.(\d{1,2})""")
internal fun stereoIndex(source: String): Int? {
    if (!source.startsWith("@audio.")) return null
    val parts = channelBand.matchEntire(source)?.groupValues ?: return null
    val i = parts[2].toInt().takeIf { it in 0..31 } ?: return null
    return if (parts[1] == "right") i + 32 else i
}

/** 同一时刻只由一个可见宿主驱动额外的左右声道分析。 */
private object StereoSubscribers {
    val owners = mutableStateListOf<Any>()
    val current = mutableStateOf<FloatArray?>(null)
}

@Composable
internal fun rememberMscsStereo(enabled: Boolean): State<FloatArray?> {
    val owners = StereoSubscribers.owners
    val latest = StereoSubscribers.current
    val owner = remember { Any() }
    if (enabled) {
        DisposableEffect(owner) {
            owners.add(owner)
            onDispose {
                owners.remove(owner)
                if (owners.isEmpty()) latest.value = null
            }
        }
        if (owners.firstOrNull() === owner) LaunchedEffect(owner) {
            val worker = StereoLevels()
            AudioLevels.stereo = worker
            try {
                var next = FloatArray(64)
                var last = FloatArray(64)
                while (true) {
                    withFrameNanos { }
                    withContext(Dispatchers.Default) {
                        worker.read(AudioLevels.outputTimeUs(System.nanoTime()), next)
                    }
                    if (!next.contentEquals(last)) {
                        latest.value = next.copyOf()
                        val swap = last
                        last = next
                        next = swap
                    }
                }
            } finally {
                if (AudioLevels.stereo === worker) AudioLevels.stereo = null
            }
        }
    }
    return latest
}
