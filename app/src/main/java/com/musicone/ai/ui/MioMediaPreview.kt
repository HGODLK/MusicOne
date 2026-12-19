package com.musicone

import android.media.AudioManager
import android.os.Build
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.musicone.playerstyle.draft.PlayerWorkspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun MioVideoBadge(id: String) {
    if (id.isMioVideo()) Icon(Icons.Rounded.PlayArrow,"预览视频",
        Modifier.size(34.dp).background(Color.Black.copy(alpha=.56f),CircleShape).padding(5.dp), tint=Color.White)
}

@Composable
internal fun MioVideoPreview(id: String, close: () -> Unit) {
    val context = LocalContext.current
    val path by produceState<String?>(null,id) {
        value = withContext(Dispatchers.IO) { PlayerWorkspace.get(context).original(id)?.absolutePath.orEmpty() }
    }
    var error by remember(id) { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Color.Black),contentAlignment=Alignment.Center) {
        val source = path
        when {
            source == null -> CircularProgressIndicator()
            source.isEmpty() || error -> Text("视频不可用或设备不支持此编码",color=Color.White)
            else -> AndroidView(factory = { host ->
                VideoView(host).apply {
                    if (Build.VERSION.SDK_INT >= 26) setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE)
                    setMediaController(MediaController(host))
                    setOnErrorListener { _,_,_ -> error=true; true }
                    setOnPreparedListener { player ->
                        player.setVolume(0f,0f)
                        player.isLooping = true
                        start()
                    }
                    setVideoPath(source)
                }
            },modifier=Modifier.fillMaxSize(),onRelease={ it.stopPlayback() })
        }
        IconButton(close,Modifier.align(Alignment.TopStart).safeDrawingPadding().padding(12.dp)
            .background(Color.Black.copy(alpha=.56f),CircleShape)) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack,"返回 Mio", tint=Color.White)
        }
    }
}
