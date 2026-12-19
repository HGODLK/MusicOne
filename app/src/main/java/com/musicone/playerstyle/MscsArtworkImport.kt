package com.musicone.playerstyle

import com.musicone.playerpage.PlayerSharedElement

/** 只给新导入的成品写入标记。旧包读取、草稿编辑、预设和撤销恢复不走这个入口。 */
internal const val ROOT_ARTWORK_ONLY = "musiconeRootArtworkOnly"

internal fun MscsPackage.forPlayerImport(): MscsPackage {
    val defaults = decodeMscsValues(null, parseMscsSettings(manifest))
    val page = MscsPageState(parseMscsStateDefinitions(manifest), null, { null }, {})
    val declared = manifest.getJSONObject("layouts")
    require(MSCS_LAYOUT_FORMS.any { !declared.isNull(it) }) { "没有可用的播放器布局" }
    for (form in MSCS_LAYOUT_FORMS) {
        if (declared.isNull(form)) continue
        // 内联布局、布局文件和预设展开后使用同一个解析器，按默认设置检查普通播放页。
        val layout = requireNotNull(mscsLayout(this, form))
        for (dark in listOf(false, true)) {
            val values = defaults + mscsColorValues(manifest, defaults, dark)
            val cache = MscsLayoutCache(layout, values, form, rootArtworkOnly = true)
            for (playing in listOf(true, false)) {
                val active = page.active(playing, false, if (dark) setOf("dark") else emptySet())
                require(cache.of(active).elements.any { it.shared == PlayerSharedElement.ARTWORK }) {
                    "布局 $form 缺少可飞入的封面。请在最外层 elements 放置可见且尺寸非零的 artwork。"
                }
            }
        }
    }
    return copy(manifest = deepCopyMscsJson(manifest).put(ROOT_ARTWORK_ONLY, true))
}

/** relativeTo 只指定坐标参照。stack 子元素展开后还带有 flow，不能抢占根层的共享封面。 */
internal fun MscsElementSpec.acceptsArtworkFlight(): Boolean =
    flow == null && opacity > 0f && extras?.scaleX != 0f && extras?.scaleY != 0f &&
        (widthDp ?: widthFraction) != 0f && (heightDp ?: heightFraction) != 0f &&
        limits?.maxWidthDp != 0f && limits?.maxHeightDp != 0f
