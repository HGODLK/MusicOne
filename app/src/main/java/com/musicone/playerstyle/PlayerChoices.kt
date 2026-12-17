package com.musicone.playerstyle

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateMapOf
import com.musicone.source.runtime.SourceInstance

internal object PlayerChoices {
    private val slots = listOf("global", "phone", "tabletPortrait", "tabletLandscape")
    private val values = mutableStateMapOf<String, String>()
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.getSharedPreferences("player_styles", Context.MODE_PRIVATE)
        for (slot in slots) values[slot] = prefs.getString(slot, null) ?: fallback(slot)
    }

    private fun fallback(slot: String) = if (slot == "global") "default" else ""
    fun selected(slot: String) = values[slot] ?: fallback(slot)
    fun select(slot: String, key: String) {
        require(slot in slots)
        val value = key.ifEmpty { fallback(slot) }
        prefs.edit().putString(slot, value).apply()
        values[slot] = value
    }

    fun inUse(key: String) = slots.any { selected(it) == key }

    fun remove(key: String) {
        for (slot in slots) if (selected(slot) == key) select(slot, "host:classic")
    }
}

internal val playerForms = setOf("phonePortrait", "phoneLandscape", "phoneLandscapeReverse", "tabletPortrait", "tabletLandscape")

internal data class PlayerStyle(
    val key: String, val name: String, val kind: String,
    val author: String = "", val version: String = "", val description: String = "",
    val sourceName: String? = null, val forms: Set<String> = playerForms,
    val hasSettings: Boolean = false,
    val load: (suspend () -> MscsPackage)? = null,
    val instance: SourceInstance? = null,
    val sourceId: String? = null, val preferred: Boolean = false,
    val revision: Int = 0,
)

internal fun playerSlot(phone: Boolean, landscape: Boolean) = when {
    phone -> "phone"
    landscape -> "tabletLandscape"
    else -> "tabletPortrait"
}

internal enum class PlayerFallback { NONE, UNAVAILABLE, UNSUPPORTED }
internal data class PlayerResolution(val style: PlayerStyle?, val reason: PlayerFallback = PlayerFallback.NONE)

/** 空目标始终走原生经典路径。手机只按竖屏准入，横屏能力由方向策略消费。 */
internal fun resolvePlayer(styles: List<PlayerStyle>, key: String, mainId: String, slot: String): PlayerResolution {
    if (key == "host:classic") return PlayerResolution(null)
    val style = if (key == "default") styles.firstOrNull { it.sourceId == mainId && it.preferred }
        else styles.firstOrNull { it.key == key }
    if (style == null) return PlayerResolution(null, PlayerFallback.UNAVAILABLE)
    if (!playerSupports(style.forms, slot)) return PlayerResolution(null, PlayerFallback.UNSUPPORTED)
    return PlayerResolution(style)
}
