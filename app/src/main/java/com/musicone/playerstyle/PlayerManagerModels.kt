package com.musicone.playerstyle

/** 播放器样式在所有设备形态上的固定顺序，与 MSCS 清单的布局键保持一致。 */
internal val PlayerManagerForms = listOf(
    "phonePortrait",
    "phoneLandscape",
    "phoneLandscapeReverse",
    "tabletPortrait",
    "tabletLandscape",
)

/** 保留旧版全局偏好的读取，点击时只写当前窗口对应的偏好。 */
internal fun playerManagerChoice(styles: List<PlayerStyle>, mainId: String, slot: String,
    key: String = PlayerChoices.selected(slot).ifEmpty { PlayerChoices.selected("global") }): PlayerStyle {
    val resolved = resolvePlayer(styles, key, mainId, slot).style
    return if (resolved == null) styles.first { it.kind == "classic" }
        else if (key == "default") styles.first { it.kind == "default" } else resolved
}

/** 手机只按竖屏准入，与 [resolvePlayer] 的规则一致。 */
internal fun playerSupports(forms: Set<String>, slot: String): Boolean =
    (if (slot == "phone") "phonePortrait" else slot) in forms

/** 已导入的播放器始终列出，当前形态用不上的排在后面，保证能查看和删除；其余来源只列可用的。 */
internal fun playerManagerGroups(styles: List<PlayerStyle>, mainId: String, slot: String): Map<String, List<PlayerStyle>> {
    val available = styles.filter { style ->
        when (style.kind) {
            "default" -> resolvePlayer(styles, style.key, mainId, slot).style != null
            "custom" -> true
            else -> playerSupports(style.forms, slot)
        }
    }
    return linkedMapOf(
        "" to available.filter { it.kind == "default" },
        "内置" to available.filter { it.kind == "classic" },
        "音源提供" to available.filter { it.kind == "bundled" },
        "已导入" to available.filter { it.kind == "custom" }.sortedBy { !playerSupports(it.forms, slot) },
    ).filterValues { it.isNotEmpty() }
}

/** 导入后可直接启用的位置；平板横竖屏独立选择，空列表表示当前设备形态用不上。 */
internal fun playerApplyTargets(phone: Boolean, forms: Set<String>): List<Pair<String, List<String>>> {
    if (phone) return if (playerSupports(forms, "phone")) listOf("立即使用" to listOf("phone")) else emptyList()
    val landscape = "用于横屏" to listOf("tabletLandscape")
    val portrait = "用于竖屏" to listOf("tabletPortrait")
    val single = listOf(landscape, portrait).filter { playerSupports(forms, it.second.single()) }
    return if (single.size == 2) listOf("横竖屏都使用" to single.flatMap { it.second }) + single else single
}

internal fun playerSupportHint(forms: Set<String>): String {
    val supported = buildList {
        if ("phonePortrait" in forms) add("手机")
        when {
            "tabletPortrait" in forms && "tabletLandscape" in forms -> add("平板")
            "tabletPortrait" in forms -> add("平板竖屏")
            "tabletLandscape" in forms -> add("平板横屏")
        }
    }
    return if (supported.isEmpty()) "缺少手机竖屏布局" else "仅支持${supported.joinToString("、")}"
}

internal fun playerFormLabel(form: String): String = when (form) {
    "phonePortrait" -> "手机竖屏"
    "phoneLandscape" -> "手机横屏"
    "phoneLandscapeReverse" -> "手机反向横屏"
    "tabletPortrait" -> "平板竖屏"
    "tabletLandscape" -> "平板横屏"
    else -> form
}

internal fun playerStyleDeletable(style: PlayerStyle): Boolean = style.kind.equals("custom", ignoreCase = true)

internal fun playerStyleFormsLabel(forms: Set<String>): String {
    if (forms.isEmpty()) return "未声明"
    val ordered = PlayerManagerForms.filter { it in forms } +
        forms.filter { it !in PlayerManagerForms }
    return ordered.joinToString("、") { playerFormLabel(it) }
}
