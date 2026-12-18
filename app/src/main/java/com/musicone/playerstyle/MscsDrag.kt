package com.musicone.playerstyle

import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineStart
import com.musicone.animateToWithGestureHandoff
import com.musicone.ExperiencePreferences
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import com.musicone.PHONE_LYRICS_OPEN_STIFFNESS
import com.musicone.PlayerGestureDisplacement
import com.musicone.lyricsDragHeaderProgress
import com.musicone.lyricsDragHeaderVelocity
import com.musicone.musicMotion
import com.musicone.musicSpring
import com.musicone.playerGestureSettlingVelocity
import com.musicone.playerGestureTarget
import org.json.JSONObject

internal data class MscsDragSpec(val state: String, val direction: String, val dp: Float? = null,
    val fraction: Float? = null, val reverse: Boolean = true, val spring: Boolean = true,
    val threshold: Float = .5f, val velocity: Float = 500f,
    /** 作者没写、由宿主补上的整页手势；只有它避开播控和进度条。 */
    val hostDefault: Boolean = false,
    /** 松手收尾的弹簧，分打开与收起；没写的沿用宿主。 */
    val opening: MscsSpring? = null, val closing: MscsSpring? = opening) {
    val vertical get() = direction == "up" || direction == "down"
    fun project(delta: Offset) = when (direction) {
        "up" -> -delta.y; "down" -> delta.y; "left" -> -delta.x; else -> delta.x
    }
    /** 没写死行程的歌词开合，行程取歌词在两端布局里真正走过的距离，手指和画面才同步。 */
    val adaptive get() = state == MSCS_LYRICS_STATE && vertical && dp == null && (hostDefault || fraction == null)
    fun travel(density: Float, area: Float, page: Float) =
        (dp?.times(density) ?: fraction?.times(area) ?: page).coerceAtLeast(1f)
}

internal fun validateMscsDrag(owner: JSONObject, label: String, scope: MscsExtendedScope) {
    if (!hasMscsValue(owner, "drag")) return
    // 整页写 false 表示不要宿主默认的上拉开歌词。
    if (owner.opt("drag") == false && !owner.has("type")) return
    val drag = requireNotNull(owner.optJSONObject("drag")) { "$label.drag 必须是对象" }
    val type = owner.optString("type")
    mscsGuard { require(type !in setOf("playPause", "controls")) { "$label 播放键不能声明 drag" } }
    val state = drag.optString("state")
    mscsGuard { require(drag.opt("state") is String && state in scope.switches) { "$label.drag 不能控制状态 $state" } }
    val direction = drag.optString("direction")
    require(direction in setOf("up", "down", "left", "right")) { "$label.drag.direction 无效，可用：up、down、left、right" }
    require(type !in setOf("progress", "volume") || direction in setOf("up", "down")) {
        "$label ${if (type == "volume") "音量条" else "进度条"}不能横向拖动页面" }
    val distance = drag.opt("distance") ?: "auto"
    val percent = (distance as? String)?.takeIf { it.endsWith('%') }?.dropLast(1)?.toFloatOrNull()
    require(distance == "auto" || distance is Number && distance.toFloat() in 1f..MSCS_MAX_SIZE_DP.toFloat() ||
        percent != null && percent > 0f && percent <= 100f) { "$label.drag.distance 应为 auto、正数 dp 或 0～100% 的正比例" }
    mscsGuard { require(!drag.has("reverse") || drag.opt("reverse") is Boolean) { "$label.drag.reverse 必须是布尔值" } }
    mscsGuard { require(drag.optString("settle", "spring") in setOf("spring", "smooth")) { "$label.drag.settle 无效，可用：spring、smooth" } }
    validateMscsSpring(drag, "$label.drag", listOf("settle"))
    validateMscsLeave(drag, "$label.drag", MSCS_SPRING_NUMBERS.keys.toList()) { leave, name ->
        require(drag.optString("settle", "spring") == "spring") { "$name 只能配合弹簧收尾，去掉 settle: smooth" }
        validateMscsSpring(leave, name, emptyList())
    }
    for (key in listOf("threshold", "velocity")) if (drag.has(key)) mscsGuard {
        val n = (drag.opt(key) as? Number)?.toFloat()
        require(n != null && n.isFinite() && n > 0f && (key != "threshold" || n < 1f)) { "$label.drag.$key 无效" }
    }
}

internal fun parseMscsDrag(owner: JSONObject): MscsDragSpec? {
    val drag = owner.optJSONObject("drag") ?: return null
    val distance = drag.opt("distance")
    val opening = parseMscsSpring(drag)
    return MscsDragSpec(drag.getString("state"), drag.getString("direction"), (distance as? Number)?.toFloat(),
        (distance as? String)?.removeSuffix("%")?.toFloatOrNull()?.div(100f), drag.optBoolean("reverse", true),
        drag.optString("settle", "spring") == "spring", drag.optDouble("threshold", .5).toFloat(),
        drag.optDouble("velocity", 500.0).toFloat(), opening = opening,
        closing = drag.optJSONObject(MSCS_LEAVE)?.let(::parseMscsSpring) ?: opening)
}

/** 整页拖动：作者没写、布局又随歌词变化时，用宿主默认的上拉打开、下拉收起。 */
internal fun mscsPageDrag(layout: JSONObject): MscsDragSpec? {
    if (layout.opt("drag") == false) return null
    parseMscsDrag(layout)?.let { return it }
    if (!layout.hostGesture("lyrics")) return null
    if (MSCS_LYRICS_STATE in mscsDragStates(layout) || !mscsFollowsLyrics(layout)) return null
    return MscsDragSpec(MSCS_LYRICS_STATE, "up", fraction = .42f, hostDefault = true)
}

/** 布局会随歌词状态变化：有对应的 states、按 `@lyrics` 显隐，或有切换歌词的操作。 */
internal fun mscsFollowsLyrics(node: Any?): Boolean = when (node) {
    is JSONObject -> node.keys().asSequence().any { key ->
        val value = node.opt(key)
        when (key) {
            "states" -> value is JSONObject && value.keys().asSequence().any { condition ->
                mscsConditionTerms(condition).any { it.removePrefix("!") == MSCS_LYRICS_STATE } }
            "visibleWhen" -> value.toString().contains("@$MSCS_LYRICS_STATE")
            else -> MscsGesture.entries.any { it.field == key } && value.toString().contains(":$MSCS_LYRICS_STATE") ||
                mscsFollowsLyrics(value)
        }
    }
    is org.json.JSONArray -> (0 until node.length()).any { mscsFollowsLyrics(node.opt(it)) }
    else -> false
}

internal class MscsRelease(val open: Boolean, val velocity: Float, val releaseTimeNanos: Long? = null)

internal fun mscsDragStates(layout: Any?): Set<String> = buildSet {
    fun visit(node: JSONObject) {
        parseMscsDrag(node)?.let { add(it.state) }
        val children = node.optJSONArray("elements") ?: return
        for (i in 0 until children.length()) children.optJSONObject(i)?.let(::visit)
    }
    if (layout is JSONObject) visit(layout)
}

/**
 * 两端的布尔值只在收尾完成时提交。中途接管从当前画面起步，不经过旧端点。
 * [stacked] 为手机竖屏的歌词开合：歌词与封面、歌名各用一根弹簧，参数与经典播放页相同。
 */
internal class MscsTravel(val spec: MscsDragSpec, val original: Boolean, distance: Float,
    private val density: Float, private val start: Float = if (original) 1f else 0f,
    private val lyricsStart: Float = start, private val stacked: Boolean = false,
    private val released: ((MscsTravel, MscsRelease) -> Unit)? = null) {
    private val displacement = PlayerGestureDisplacement(original)
    private var moved = 0f
    private var measured = false
    var distance = distance
        private set
    /** 封面/页眉等元素的从容行程；手机竖屏与经典宿主页一致采用全屏级行程，避免轻滑时封面猛缩。 */
    private var bodyDistance = distance
    /** 封面、歌名等其余元素的进度。 */
    val progress: Float get() = motion.coerceIn(0f, 1f)
    /** 没收在两端之间的进度；只有作者调出来的弹簧收尾时才会越界。 */
    var motion by mutableFloatStateOf(start)
        private set
    /** 歌词窗口的进度；以歌词位移为主轴 1:1 贴手，与经典 PhoneLyricsMotion 同源。 */
    val lyrics: Float get() = lyricsMotion.coerceIn(0f, 1f)
    var lyricsMotion by mutableFloatStateOf(lyricsStart)
        private set
    var release by mutableStateOf<MscsRelease?>(null)
        private set
    private var progressVelocity = 0f
    private var lyricsVelocity = 0f

    /** 完整位移用来判断松手意图；启动阈值那一段只算意图，不算进画面。 */
    fun observe(delta: Float) { if (release == null) displacement.move(delta) }

    fun move(delta: Float) {
        if (release != null) return
        displacement.move(delta)
        moved += delta
        follow()
    }

    private fun follow() {
        // 在冲过头的途中按住：画面先停在原处，往回拖再连续跟手。
        if (start !in 0f..1f || lyricsStart !in 0f..1f) {
            lyricsMotion = (lyricsStart + moved / distance).coerceIn(minOf(0f, lyricsStart), maxOf(1f, lyricsStart))
            motion = (start + moved / distance).coerceIn(minOf(0f, start), maxOf(1f, start))
            return
        }
        val nextLyrics = (lyricsStart + moved / distance).coerceIn(0f, 1f)
        lyricsMotion = nextLyrics
        if (!stacked || bodyDistance <= distance) {
            motion = lyricsDragHeaderProgress(nextLyrics, lyricsStart, start)
        } else {
            // 手机竖屏对齐宿主页：歌词 1:1 跟手，封面/页眉按更从容的全屏级行程变化，不死板猛缩；
            // 推到两端点时仍精确贴合，松手后由 180 刚度弹簧接管优雅飞缩到位。
            val bodyStep = (lyricsStart + moved / bodyDistance).coerceIn(0f, 1f)
            motion = lyricsDragHeaderProgress(bodyStep, lyricsStart, start)
        }
    }

    /** 两端布局第一次量出来时，把行程换成真实距离；[pageHeightPx] 用于竖屏给封面保留宿主页同款从容行程。 */
    fun fit(px: Float, pageHeightPx: Float = 0f) {
        if (measured || release != null || !spec.adaptive || px <= 0f) return
        measured = true
        distance = px
        bodyDistance = if (stacked && pageHeightPx > 0f) maxOf(px, pageHeightPx * .95f) else px
        follow()
    }

    /** velocity 判断往哪边收，settling 只用来接上收尾动画；抬手微抖不会改变方向。 */
    fun finish(velocity: Float, cancelled: Boolean = false, settling: Float = velocity, releaseTimeNanos: Long? = null) {
        if (release != null) return
        val open = if (cancelled) original else playerGestureTarget(lyrics, velocity / density,
            displacement.distancePx / density, original, true, spec.threshold,
            reverseDistanceDp = displacement.reverseDistancePx / density, flingVelocityDp = spec.velocity)
        settle(open, settling, releaseTimeNanos)
    }

    fun settle(open: Boolean, velocity: Float = 0f, releaseTimeNanos: Long? = null) {
        val lyricSpeed = playerGestureSettlingVelocity(open, (velocity / distance).coerceIn(-6f, 6f))
        val bodyScale = (distance / bodyDistance.coerceAtLeast(1f)).coerceIn(.2f, 1f)
        val bodySpeed = lyricsDragHeaderVelocity(lyrics, lyricsStart, start, lyricSpeed * bodyScale)
        val end = MscsRelease(open, lyricSpeed, releaseTimeNanos)
        if (release == null) { progressVelocity = bodySpeed; lyricsVelocity = lyricSpeed }
        release = end
        released?.invoke(this, end)
    }

    /** 抬手当帧就接着动，不等重组。 */
    suspend fun run(end: MscsRelease) {
        val target = if (end.open) 1f else 0f
        if (ExperiencePreferences.options.reduceMotion) { motion = target; lyricsMotion = target; return }
        val own = if (end.open) spec.opening else spec.closing
        // 只有会弹的弹簧才越过两端，其余与原来一样收在 0～1。
        fun bound(value: Float) = if (own.bouncy) value else value.coerceIn(0f, 1f)
        suspend fun drive(from: Float, velocity: Float, stiffness: Float, update: (Float, Float) -> Unit) {
            if (from == target) return
            val animation = if (!spec.spring) musicMotion<Float>(360)
                else (if (stacked) .0005f else .05f / distance).let { still ->
                    if (own == null) musicSpring(stiffness, still) else spring(own.damping ?: 1f, own.stiffness ?: stiffness, still) }
            Animatable(from, visibilityThreshold = .0005f).animateToWithGestureHandoff(target, animation, velocity, end.releaseTimeNanos) {
                if (release === end) update(bound(value), this.velocity)
            }
        }
        val side = if (end.open) PHONE_LYRICS_OPEN_STIFFNESS else 210f
        coroutineScope {
            launch(start = CoroutineStart.UNDISPATCHED) {
                drive(motion, progressVelocity, if (stacked) STACKED_BODY else side) { value, speed -> motion = value; progressVelocity = speed }
            }
            launch(start = CoroutineStart.UNDISPATCHED) {
                drive(lyricsMotion, lyricsVelocity, if (!stacked) side else if (end.open) STACKED_OPEN else STACKED_CLOSE) { value, speed ->
                    lyricsMotion = value; lyricsVelocity = speed }
            }
        }
    }
}

// 与 PhoneLyricsMotion 的竖屏参数相同。
internal const val STACKED_OPEN = 160f
internal const val STACKED_CLOSE = 300f
internal const val STACKED_BODY = 180f

/** 把弹簧刚度写成时长，供点按切换时与作者写的时长走同一条路。 */
internal fun mscsSpringTiming(stiffness: Float) =
    MscsTiming((9.2f / kotlin.math.sqrt(stiffness) * 1000f).roundToInt(), 0, MscsCurve.SPRING)
