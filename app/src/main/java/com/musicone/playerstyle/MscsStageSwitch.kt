package com.musicone.playerstyle

/** 声明的尺寸是否同时固定了宽高；都固定时换图片资源不会改变画布占位。 */
private fun MscsElementSpec.fixedSize() =
    sizedWidth && sizedHeight

private fun MscsElementSpec.squareFixed() = widthDp != null && heightDp != null && widthDp == heightDp

/**
 * 判断这次状态切换对单个元素是否只改了画面属性。
 * 画布测量会读到的几何、对齐、文字度量、图片自然尺寸等任一变化都返回 false，交回整块重排路径。
 */
internal fun mscsAppearanceOnlyChange(before: MscsElementSpec, after: MscsElementSpec): Boolean {
    if (before.id != after.id || before.type != after.type) return false
    if (before.anchor != after.anchor || before.relativeTo != after.relativeTo) return false
    if (before.x != after.x || before.y != after.y || before.dxDp != after.dxDp || before.dyDp != after.dyDp) return false
    if (before.widthFraction != after.widthFraction || before.heightFraction != after.heightFraction) return false
    if (before.widthDp != after.widthDp || before.heightDp != after.heightDp) return false
    if (before.limits != after.limits || before.aspect != after.aspect || before.stack != after.stack || before.flow != after.flow) return false
    if (before.visibleWhen != after.visibleWhen || before.visible != after.visible) return false
    val old = before.extras ?: return before == after
    val now = after.extras ?: return false

    // 文字排版与图标尺寸直接决定内容固有大小；对齐与竖排还会改变画布里的落点。
    if (before.style.vertical != after.style.vertical || before.style.align != after.style.align) return false
    if (before.style.fontSize != after.style.fontSize || before.style.fontWeight != after.style.fontWeight) return false
    if (before.style.lineHeight != after.style.lineHeight || before.style.letterSpacing != after.style.letterSpacing) return false
    if (before.style.iconSize != after.style.iconSize || before.style.fontFamily != after.style.fontFamily) return false
    if (old.maxLines != now.maxLines || old.font != now.font || old.text != now.text) return false
    if (old.icons != now.icons || old.thumb != now.thumb || old.thumbDp != now.thumbDp) return false
    // 覆盖尺寸的封面会让画布把缩放折算进排版；图片资源未固定宽高时也会按自然比例补尺寸。
    if ((old.cover == null) != (now.cover == null)) return false
    if (before.type == "artwork" && old.cover == null &&
        (old.scaleX != now.scaleX || old.scaleY != now.scaleY || old.pivot != now.pivot)) return false
    if (before.type == "artwork" && before.style.circle != after.style.circle && !before.squareFixed()) return false
    if (old.asset != now.asset && !before.fixedSize()) return false
    // 画布按有没有阴影决定是否走原地半透明图层。
    if ((old.shadow == null) != (now.shadow == null)) return false
    // 以下字段改变的是内容结构、手势或交互动画，不当作纯外观切换处理。
    if (old.preview != now.preview || old.queue != now.queue) return false
    if (old.gestures != now.gestures || old.drag != now.drag || old.motions != now.motions || old.binds != now.binds) return false
    if (old.lineMotion != now.lineMotion) return false
    if (old.wordBinds != now.wordBinds || old.entrance != now.entrance || old.fixedOrientation != now.fixedOrientation) return false
    if (old.extents != now.extents || old.stateful != now.stateful || old.moving != now.moving) return false
    return true
}

/** 一组元素同时只换外观，且键和顺序都没变；分组子元素的几何变化交给分组自己的画布处理。 */
internal fun mscsAppearanceOnlySwitch(previous: List<MscsStageNode>, next: List<MscsRenderElement>): Boolean {
    val active = previous.filter { it.departure == null }
    if (active.size != next.size) return false
    val keys = mscsPairedKeys(previous, next, byType = false)
    return active.indices.all { index ->
        keys[index] == active[index].key && active[index].element.shared == next[index].shared &&
            mscsAppearanceOnlyChange(active[index].element.spec, next[index].spec)
    }
}
