package com.musicone.playerstyle.market

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.musicone.SongGlassPopup
import com.musicone.SongMenuAnchorLock
import com.musicone.SongMenuRow
import com.musicone.songMenuAnchoredPlacement

private val themeOrders = listOf(
    MarketOrder(MarketSort.NAME, false) to "名称正序",
    MarketOrder(MarketSort.NAME, true) to "名称倒序",
    MarketOrder(MarketSort.UPDATED, true) to "更新时间从新到旧",
    MarketOrder(MarketSort.UPDATED, false) to "更新时间从旧到新",
    MarketOrder(MarketSort.DOWNLOADS, true) to "下载量从高到低",
    MarketOrder(MarketSort.DOWNLOADS, false) to "下载量从低到高",
)

@Composable
internal fun ThemeMarketSortPopup(
    open: Boolean, anchor: Rect, backdrop: GraphicsLayer, bounds: Rect, bottomInset: Dp,
    order: MarketOrder, onSelect: (MarketOrder) -> Unit, onDismiss: () -> Unit,
) {
    BackHandler(enabled = open, onBack = onDismiss)
    val visibility = remember { MutableTransitionState(false) }
    visibility.targetState = open
    if (!open && !visibility.currentState && visibility.isIdle) return

    val local = anchor.translate(-bounds.topLeft)
    val area = Rect(0f, 0f, bounds.width, bounds.height)
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    val bottom = maxOf(bottomInset, insets.calculateBottomPadding()) + 12.dp
    val density = LocalDensity.current
    // 页头按钮下方留出间距，横屏高度不足时在菜单内部滚动。
    val top = with(density) { local.bottom.toDp() } + 8.dp
    val height = with(density) { area.height.toDp() } - bottom - top
    val lock = remember(anchor, bounds, height) { SongMenuAnchorLock() }
    val placement = with(density) {
        Modifier.songMenuAnchoredPlacement(
            session = 0L, anchor = local, leftLimit = 12.dp.toPx(), rightLimit = area.width - 12.dp.toPx(),
            topLimit = top.toPx(), bottomLimit = area.height - bottom.toPx(), editingTopLimit = top.toPx(),
            gap = 8.dp.toPx(), editing = false, lock = lock,
        )
    }
    SongGlassPopup(visibility, backdrop, bounds, local, area, placement, onDismiss) {
        Column(Modifier.width(236.dp).heightIn(max = height.coerceAtLeast(1.dp))
            .verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 8.dp)) {
            themeOrders.forEach { (option, label) ->
                SongMenuRow(label, enabled = true, trailing = {
                    if (option == order) Icon(Icons.Default.Check, "已选中", tint = MaterialTheme.colorScheme.primary)
                }) {
                    onSelect(option)
                    onDismiss()
                }
            }
        }
    }
}
