package com.musicone

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val INSPECTION_BATCH = 200

@Composable
internal fun ObserveLibraryFileAvailability(snapshot: LibrarySnapshot, store: MusicLibraryStore) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val local = remember(snapshot.tracks) { snapshot.tracks.filter { it.source == MusicSource.LOCAL } }
    val current by rememberUpdatedState(local)
    val mutex = remember { Mutex() }
    // 已检查过的歌曲和文件地址；导入时列表不断变化，只需检查新增或换了地址的部分。
    val checked = remember { mutableMapOf<String, String>() }
    suspend fun refresh(all: Boolean) = mutex.withLock {
        val tracks = current
        val targets = if (all) tracks else tracks.filter { checked[it.id] != it.localUri }
        targets.chunked(INSPECTION_BATCH).forEach { batch ->
            val changed = inspectLibraryFiles(context, batch)
            if (changed.isNotEmpty()) store.updateLocalAvailability(changed)
            batch.forEach { checked[it.id] = it.localUri }
        }
        checked.keys.retainAll(tracks.mapTo(hashSetOf()) { it.id })
    }
    LaunchedEffect(local) { refresh(all = false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { scope.launch { refresh(all = true) } }
}
