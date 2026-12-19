package com.musicone.playerstyle
import com.musicone.playerpage.*

import com.musicone.sourceintegration.HostElementStyle

private data class PlaySlot(val spec: MscsElementSpec, val group: MscsElementSpec?)

/** 在建立开合目标之前补齐播放键，正常布局和拖动两端走同一条路径。 */
internal fun mscsSceneElements(elements: List<MscsElementSpec>, values: Map<String, Any>,
    active: Set<String>?, form: String, rootArtworkOnly: Boolean = true): List<MscsRenderElement> {
    val visible = mscsRenderElements(elements, values, active, rootArtworkOnly)
    val shared = PlayerSharedElement.PLAY_PAUSE
    if (visible.any { it.shared == shared }) return visible

    fun findSlot(test: (MscsElementSpec) -> Boolean): PlaySlot? {
        visible.firstOrNull { test(it.spec) }?.let { return PlaySlot(it.spec, null) }
        for ((group) in visible) if (group.type == "group") {
            group.extras?.children?.firstOrNull { it.flow == null && test(it) }?.let { return PlaySlot(it, group) }
        }
        return null
    }
    val target = findSlot { it.type == "playPause" } ?: findSlot { it.type == "controls" }
        ?: findSlot { it.isPlayImage() }
    val group = target?.group
    val slot = target?.spec
    val children = group?.extras?.children.orEmpty()
    val result = visible.toMutableList()
    val ids = elements.mapTo(hashSetOf()) { it.id }
    fun hostId(): String {
        var id = "@host-play"
        while (!ids.add(id)) id += "_"
        return id
    }
    val id = elements.firstOrNull { it.type == "playPause" }?.id ?: hostId()
    val extra = if (active == null) null else MscsElementExtras.None
    val landscape = form == "phoneLandscape" || form == "phoneLandscapeReverse"
    val side = if (landscape || (slot?.type == "controls" && (slot.heightDp ?: 84f) < 84f)) 56f else 64f
    val y = when (form) {
        "tabletPortrait" -> .92f
        "tabletLandscape" -> .905f
        else -> if (landscape) .91f else .9175f
    }
    val fallback = MscsElementSpec(id, "playPause", MscsAnchor.CENTER, null,
        if (landscape || form == "tabletLandscape") .72f else .5f, y, 0f, 0f, null, null, side, side, null, extras = extra)

    // 分组内的播放键提升到整页参加飞行。保留参照链的空槽，不重复绘制图片或接收点击。
    val visited = hashSetOf<String>()
    fun reference(name: String?): String? {
        if (group == null) return name
        val parent = children.firstOrNull { it.id == name } ?: return group.id
        if (!visited.add(parent.id)) return group.id
        val proxy = parent.emptySlot().copy(id = hostId(), relativeTo = reference(parent.relativeTo))
        result += MscsRenderElement(proxy, null)
        return proxy.id
    }
    val play = when {
        slot == null -> fallback
        slot.type == "controls" -> fallback.copy(relativeTo = reference(slot.id), x = .5f, y = .5f)
        else -> {
            if (group != null) {
                val index = visible.indexOfFirst { it.spec === group }
                val remaining = if (children.any { it.relativeTo == slot.id })
                    children.map { if (it === slot) it.emptySlot() else it } else children - slot
                result[index] = result[index].copy(spec = group.copy(extras = group.extras!!.copy(children = remaining)))
            } else result.removeAll { it.spec === slot }
            slot.copy(id = if (group == null) slot.id else id, type = "playPause", relativeTo = reference(slot.relativeTo),
                opacity = 1f, blurDp = 0f, extras = extra,
                // 图案由宿主画，颜色照作者的来，深浅底上都看得见。
                style = HostElementStyle.None.copy(color = slot.style.color ?: slot.extras?.tint))
        }
    }
    result += MscsRenderElement(play, shared)
    return result
}

private fun MscsElementSpec.emptySlot() = copy(type = "shape", opacity = 0f, blurDp = 0f,
    style = HostElementStyle.None, extras = MscsElementExtras.None)

/** 只接管专用的播放图片，不吞掉复合操作或其他手势。 */
private fun MscsElementSpec.isPlayImage(): Boolean = type == "image" && extras != null &&
    extras.drag == null && extras.gestures.size == 1 &&
    extras.gestures[MscsGesture.TAP]?.singleOrNull()?.name == "playPause"
