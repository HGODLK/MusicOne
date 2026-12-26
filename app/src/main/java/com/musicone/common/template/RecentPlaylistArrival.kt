package com.musicone

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot

/** 最近播放换成新列表时的动效；[hold] 表示保持滑动位置，让眼前的歌单往后让位。 */
internal enum class RecentPlaylistChange(val hold: Boolean) { DIRECT(false), SHIFT(true), ARRIVE(true) }

/**
 * 判断新列表该怎么换上。前 [slot] 张是“已播歌曲”，之后第一张才是最新歌单。
 * 与旧列表没有共同歌单说明换了账号，直接换上；听过的歌单再听一次只移动，不当作新来的。
 */
internal fun recentPlaylistChange(old: List<String>, new: List<String>, slot: Int, slotVisible: Boolean): RecentPlaylistChange {
    val head = new.getOrNull(slot) ?: return RecentPlaylistChange.DIRECT
    if (old.isEmpty() || old.getOrNull(slot) == head) return RecentPlaylistChange.DIRECT
    val previous = old.drop(slot)
    if (previous.isNotEmpty() && previous.none(new::contains)) return RecentPlaylistChange.DIRECT
    return if (head !in old && slotVisible) RecentPlaylistChange.ARRIVE else RecentPlaylistChange.SHIFT
}

/** 位置只露出一点也算看得见。 */
internal fun recentSlotVisible(start: Int, size: Int, viewportStart: Int, viewportEnd: Int): Boolean =
    start < viewportEnd && start + size > viewportStart

/**
 * 新歌单从屏幕底部滑入。滑入期间卡片录进图层、由列表外层代画，不受横向列表的上下裁剪限制；
 * 页面不可见时先留着旧列表，回来看得见了再换。
 */
internal class RecentPlaylistArrival(initial: List<MusicPlaylist>, private val list: LazyListState, private val layer: GraphicsLayer) {
    private var shown by mutableStateOf(initial)
    private var arriving by mutableStateOf<String?>(null)
    private val offset = Animatable(0f)
    private var row: LayoutCoordinates? = null
    val active: Boolean get() = arriving != null

    /** 从空到有、从有到空都立即生效，不等页面可见。 */
    fun displayed(target: List<MusicPlaylist>): List<MusicPlaylist> = if (target.isEmpty() || shown.isEmpty()) target else shown

    suspend fun update(target: List<MusicPlaylist>, ready: Boolean, spacing: Int) {
        if (target == shown) return
        val slot = if (target.firstOrNull()?.isRecentSongs == true) 1 else 0
        val old = shown.map { it.id }
        val new = target.map { it.id }
        if (!ready && old.isNotEmpty() && target.isNotEmpty() && old.any(new::contains)) return
        val root = row?.takeIf { it.isAttached }
        val top = root?.positionInRoot()?.y ?: 0f
        val screen = root?.findRootCoordinates()?.size?.height ?: 0
        // 整排都在屏幕外时直接排好，不播任何动画。
        val onScreen = root != null && top < screen && top + root.size.height > 0
        val change = if (!onScreen) RecentPlaylistChange.DIRECT else recentPlaylistChange(old, new, slot, slotVisible(slot, spacing))
        if (change.hold) list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        if (change != RecentPlaylistChange.ARRIVE || ExperiencePreferences.options.reduceMotion) { shown = target; return }
        try {
            offset.snapTo(screen - top)
            arriving = new[slot]
            shown = target
            // 旧歌单先让出位置，新歌单稍后跟上。
            offset.animateTo(0f, musicMotion(480, 90))
        } finally { arriving = null }
    }

    private fun slotVisible(slot: Int, spacing: Int): Boolean {
        val layout = list.layoutInfo
        val items = layout.visibleItemsInfo
        val here = items.firstOrNull { it.index == slot }
        // 之前一个歌单都没有时，位置在“已播歌曲”之后。
        val before = items.firstOrNull { it.index == slot - 1 }
        val size = (here ?: before)?.size ?: return false
        val start = here?.offset ?: (requireNotNull(before).offset + before.size + spacing)
        return recentSlotVisible(start, size, layout.viewportStartOffset, layout.viewportEndOffset)
    }

    /** 挂在列表外层，代画滑入中的卡片。 */
    val host: Modifier = Modifier.onPlaced { row = it }.drawWithContent {
        drawContent()
        val id = arriving ?: return@drawWithContent
        val layout = list.layoutInfo
        val item = layout.visibleItemsInfo.firstOrNull { it.key == id } ?: return@drawWithContent
        translate(left = (item.offset - layout.viewportStartOffset).toFloat(), top = offset.value) { drawLayer(layer) }
    }

    /** 挂在每张卡片上：滑入期间只录制，不在原位画出来。 */
    fun card(id: String): Modifier = Modifier.drawWithContent {
        if (arriving == id) layer.record { this@drawWithContent.drawContent() } else drawContent()
    }
}

@Composable
internal fun rememberRecentPlaylistArrival(target: List<MusicPlaylist>, list: LazyListState, ready: Boolean, spacing: Int): RecentPlaylistArrival {
    val layer = rememberGraphicsLayer()
    val arrival = remember(list, layer) { RecentPlaylistArrival(target, list, layer) }
    val latest by rememberUpdatedState(target to ready)
    // 逐个处理：滑入途中又刷新时先播完，再换成最新数据，不会半路跳掉。
    LaunchedEffect(arrival, spacing) {
        snapshotFlow { latest }.collect { (playlists, visible) -> arrival.update(playlists, visible, spacing) }
    }
    return arrival
}
