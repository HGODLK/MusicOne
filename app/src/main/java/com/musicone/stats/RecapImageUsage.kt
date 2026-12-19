package com.musicone.stats

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.musicone.cacheSizeLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 缓存管理页里显示回顾图片占用：它属于历史数据，不计入缓存、不能单独清理，只随删除回顾一起清。 */
@Composable
internal fun RecapImageUsageText() {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { ListeningStore.get(context) }
    val revision by store.revision.collectAsState()
    val bytes by produceState<Long?>(null, revision) {
        value = withContext(Dispatchers.IO) { runCatching { RecapImageStore.get(context).bytes() }.getOrNull() }
    }
    Text("回顾图片 ${bytes?.let(::cacheSizeLabel) ?: "—"}（不计入缓存，随删除回顾清理）",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
