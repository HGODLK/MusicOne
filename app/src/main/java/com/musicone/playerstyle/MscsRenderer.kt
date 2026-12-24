package com.musicone.playerstyle
import com.musicone.playerpage.*

import com.musicone.MiniPlayerSurfaceCorner
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import com.musicone.LocalMainSourcePlaylistSongMenu
import com.musicone.LocalPlayerQueueState
import com.musicone.PlayerPlayback
import com.musicone.LocalPhonePlayerPresentation
import com.musicone.LocalPhonePlayerRotation
import com.musicone.LocalPhonePlayerTurn
import com.musicone.PageMotion
import com.musicone.PhonePlayerTurn
import com.musicone.PlayerHighFrameRateWhile
import com.musicone.playerForegroundColor
import com.musicone.playerSurfaceReveal
import com.musicone.sourceintegration.LocalHostElementMotion
import com.musicone.sourceintegration.LocalSourcePlayerTurnHandoff
import kotlinx.coroutines.flow.drop
import org.json.JSONObject
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import java.util.concurrent.ConcurrentHashMap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.ui.draw.drawBehind

internal class MscsParsedScene(val layout: MscsLayoutSpec, val elements: List<MscsRenderElement>)

/** 同一份布局、同一套取值下，各组状态的解析结果；组合线程与后台预热共用。 */
internal class MscsLayoutCache(private val json: JSONObject, val values: Map<String, Any>, private val form: String,
    private val rootArtworkOnly: Boolean = true) {
    private val entries = ConcurrentHashMap<Set<String>, MscsParsedScene>()

    fun of(active: Set<String>): MscsParsedScene {
        entries[active]?.let { return it }
        val layout = parseMscsLayout(json, values, active)
        val scene = MscsParsedScene(layout, mscsSceneElements(layout.elements, values, active, form, rootArtworkOnly))
        // 两边同时算出来时统一用先放进去的那份，实例不变页面就不重排。
        return entries.putIfAbsent(active, scene) ?: scene
    }

    fun ready(active: Set<String>) = entries.containsKey(active)
}

/**
 * 只是换歌换色时，新颜色的布局先在后台解析好再换上，这期间继续用上一首的颜色，切歌那一帧不做解析；
 * 布局、设置或深浅色变了必须马上生效，仍在组合里解析。
 */
@Composable
private fun rememberMscsLayouts(preset: PreparedPreset, json: JSONObject, form: String, settings: Map<String, Any>,
    cover: Map<String, Any>, dark: Boolean, states: Set<String>): MscsLayoutCache {
    fun build() = MscsLayoutCache(json, (if (cover.isEmpty()) settings else settings + cover)
        .let { it + mscsColorValues(preset.pack.manifest, it, dark) }, form, preset.pack.manifest.optBoolean(ROOT_ARTWORK_ONLY, false))
    val holder = remember(json, form, settings, dark) { mutableStateOf(cover to build()) }
    val latestStates by rememberUpdatedState(states)
    LaunchedEffect(holder, cover) {
        if (holder.value.first == cover) return@LaunchedEffect
        val next = withContext(Dispatchers.Default) { build().also { it.of(latestStates) } }
        // 解析期间状态可能又变了，换上之前补齐眼前这一组。
        while (!next.ready(latestStates)) withContext(Dispatchers.Default) { next.of(latestStates) }
        holder.value = cover to next
    }
    return holder.value.second
}

@Composable
internal fun rememberMscsScene(
    preset: PreparedPreset,
    form: String,
    styleKey: String,
    cover: Map<String, Any> = emptyMap(),
    active: Set<String> = emptySet(),
    dark: Boolean = false,
): MscsScene? {
    val chosen = rememberMscsValues(styleKey, preset.pack.manifest)
    preset.runtime.program?.settings?.let { api -> androidx.compose.runtime.SideEffect { api.refresh(chosen) } }
    val screen = LocalMscsFixedHost.current?.screenCornerDp ?: MiniPlayerSurfaceCorner.screenDp
    val settings = remember(chosen, screen) { chosen + (MSCS_SCREEN to screen) }
    val layoutJson = preset.layout(form) ?: return null
    val runtime = preset.runtime
    val states = active
    val layouts = rememberMscsLayouts(preset, layoutJson, form, settings, cover, dark, states)
    val values = layouts.values
    val first = layouts.of(states)
    val parsed = first.layout
    val resolved = first.elements
    // 手指或按键接下来可能切到的几个状态提前在后台解析好，切换那一帧不再现算整份布局。
    LaunchedEffect(layouts, states) {
        withContext(Dispatchers.Default) { runtime.page.nextStates(states, runtime.mentioned).forEach { ensureActive(); layouts.of(it) } }
    }
    // 与布局无关的状态变化（如没用到的收藏状态）得到的结果相同，沿用原来的实例，页面不重新排版。
    val travel = runtime.page.travel
    val pairCache = remember(layoutJson, form, values, runtime) { MscsPreviewPairCache() }
    return remember(layoutJson, parsed, resolved, states, travel, values, form) {
        val other = travel?.let { if (it.original) active - it.spec.state else active + it.spec.state }
        val paired = other?.let(layouts::of)
        val alternate = paired?.layout
        val elements = if (travel == null || alternate == null) resolved else {
            val next = paired.elements
            val key = MscsPreviewCacheKey(
                layout = MscsIdentity(layoutJson),
                resolved = MscsIdentity(resolved),
                paired = MscsIdentity(paired),
                states = states,
                values = MscsIdentity(values),
                form = form,
                state = travel.spec.state,
                original = travel.original,
            )
            pairCache.elements(key) {
                val order = (parsed.elements.map { it.id } + (resolved + next).map { it.spec.id }).distinct()
                val page = runtime.page
                // 手势刚结束时离场的元素仍停在最后的进度，不退回手势开始的位置。
                var last: MscsTravel = travel
                val travelOf: () -> MscsTravel? = {
                    page.travel?.takeIf { it.original == travel.original && it.spec.state == travel.spec.state }
                        ?.also { last = it } ?: last
                }
                if (travel.original) mscsPreviewElements(next, resolved, travelOf, travel.progress, order)
                else mscsPreviewElements(resolved, next, travelOf, travel.progress, order)
            }
        }
        val layers = if (travel == null || alternate == null) parsed.backgrounds else {
            val visible = parsed.backgrounds.associateBy { it.slot }
            val next = alternate.backgrounds.associateBy { it.slot }
            (visible.keys + next.keys).map { index ->
                val layer = visible[index] ?: next.getValue(index)
                if (index in visible && index in next) layer else layer.copy(preview = travel,
                    showWhenOn = (index in visible) == travel.original)
            }
        }
        MscsScene(parsed.background, elements, parsed.contentColor, layers,
            (layoutJson.optJSONArray("background")?.length() ?: 1), layoutJson, active, runtime,
            mscsBaseColor(parsed.baseColor),
            mscsPageDrag(layoutJson), preset.images, parsed.automixColor,
            resolveMscsFloat(layoutJson.opt("retainOnClose"), values) == 1f, parseMscsIdleActions(layoutJson, values), form, cover)
    }
}

/**
 * MSCS 布局渲染入口。
 *
 * 背景铺满整页（可延伸进刘海区），元素画布按宿主给出的绝对安全边距避让；形态切换只替换布局数据，
 * 不重建根组合，元素按 id 保持组合状态，反向横屏缺布局时复用正向横屏。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun MscsRenderer(pack: MscsPackage, scene: MscsScene, context: PlayerPageContext, motion: PageMotion,
    playback: PlayerPlayback, overlayOpen: Boolean) {
    val imageCache = scene.images
    val components = (context as PlayerPageComponentsAccess).components
    val rotation = LocalPhonePlayerRotation.current
    // 经典那套转向状态由原生播放页独占，这里用同一实现的独立实例；平板转屏由系统负责。
    val phone = LocalPhonePlayerPresentation.current?.isPhone == true
    val scope = rememberCoroutineScope()
    val stage = remember(pack, phone) { MscsTurnStage(scope, if (phone) PhonePlayerTurn(scope) else null) }
    val hidden by remember(context) { derivedStateOf { context.transition.progress <= 0f } }
    val menuId = scene.runtime?.navigation?.top?.id
    val pageCover = remember(MscsIdentity(scene.elements)) { mscsPageCover(scene.elements) }
    val interactive by remember(context) { derivedStateOf { context.transition.interactive } }
    val elements = remember(MscsIdentity(scene.elements), menuId, pageCover != null && interactive) {
        mscsMenuElements(scene.elements, menuId, interactive)
    }
    stage.sync(elements, rotation, if (scene.runtime == null) null else MscsStageEpoch(scene.layout, scene.active,
        scene.runtime.page.travel != null, menuArtwork = pageCover == null && elements !== scene.elements,
        snapMenuArtwork = pageCover != null && elements !== scene.elements), instant = hidden)
    val env = rememberMscsEnvironment(scene, context, playback)
    val layout = scene.layout as? org.json.JSONObject
    val dismissEnabled = layout.hostGesture("dismiss")
    if (env != null) MscsInteractionHost(env, layout, scene.retainOnClose)
    val plain = remember(pack) { MscsDragRouter() }
    val router = env?.router ?: plain
    if (env != null) MscsPageBehavior(env, overlayOpen, scene)
    stage.turn?.let { turn ->
        PlayerHighFrameRateWhile { turn.isTurning }
        LaunchedEffect(turn, turn.generation) { if (turn.isTurning) turn.awaitSettled() }
    }
    val handoff = LocalSourcePlayerTurnHandoff.current
    DisposableEffect(handoff, stage) {
        stage.turn?.let { handoff?.attach(it, stage::turnKey) }
        onDispose { stage.turn?.let { handoff?.detach(it) } }
    }
    CompositionLocalProvider(LocalMscsAutoMixColor provides scene.automixColor) {
    Box(Modifier.fillMaxSize().then(if (env == null) Modifier else Modifier.mscsIdleTouches(env))
        // 整页手势在外层先判断，接管后下拉收起自然让开。
        .then(if (env == null) Modifier else Modifier.mscsRoute(env)).then(if (dismissEnabled) Modifier.mscsDismissDrag(context, router, resets = env == null) else Modifier)) {
        // 底板与各层背景先合成为最终画面，再一次淡入；分别淡入会先露出底板颜色，看着先暗后亮。
        val base = rememberMscsColor(scene.baseColor)
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = playerSurfaceReveal(context.transition.progress) }
            .drawBehind { drawRect(base.value) }) {
        repeat(scene.backgroundSlots) { slot -> key(slot) {
            val layer = scene.backgrounds.firstOrNull { it.slot == slot }
            MscsBackgroundStage(layer, rotation, pack.assets, imageCache, context,
                Modifier.fillMaxSize().graphicsLayer {
                    alpha = layer?.preview?.let { if (layer.showWhenOn) it.progress else 1f - it.progress } ?: 1f
                }, env)
        } }
        }
        // 不跟随应用主题：默认与经典一致用浅色，流动背景跟随其自身前景色。
        val ink = scene.contentColor
            ?: if (scene.backgrounds.any { it.type == MscsBackgroundType.FLOW }) playerForegroundColor() else Color.White
        // 按钮不画系统水波纹，只留按下缩放。
        val canvasInput = remember(context, components, ink, env) { MscsCanvasInput(context, components, ink, env) }
        CompositionLocalProvider(LocalPhonePlayerTurn provides stage.turn, LocalHostElementMotion provides motion,
            LocalMenuCover provides pageCover, LocalRippleConfiguration provides null, LocalMscsRouter provides router) {
            MscsElementCanvas(stage, rotation, canvasInput)
        }
    }
    }
}

/** 返回键先收歌词、闲置计时，以及页面关上以后恢复默认状态。 */
@Composable
private fun MscsPageBehavior(env: MscsEnvironment, overlayOpen: Boolean, scene: MscsScene) {
    val page = env.runtime.page
    val interactive by remember(env) { derivedStateOf { env.context.transition.interactive } }
    val menu = LocalMainSourcePlaylistSongMenu.current
    val covered = overlayOpen || LocalPlayerQueueState.current.visible || menu?.expanded == true || menu?.visible == true ||
        LocalPhonePlayerPresentation.current?.menuLocks?.active == true
    val panels = remember(scene.layout) { mscsDragStates(scene.layout) + listOfNotNull(scene.drag?.state) }
    env.router.root = scene.drag
    env.router.panels = panels
    val lyricsPage = remember(scene.layout) { mscsFollowsLyrics(scene.layout) }
    env.router.lyricsPage = lyricsPage && (scene.layout as? org.json.JSONObject).hostGesture("lyrics")
    env.router.blocked = covered
    val panel = page.topPanel(panels, lyricsPage)
    BackHandler(enabled = interactive && !covered && panel != null) { panel?.let { page.set(it, false) } }
    val travel = page.travel
    val owner = rememberCoroutineScope()
    DisposableEffect(page, owner) {
        page.attach(owner)
        onDispose { page.detach(owner) }
    }
    LaunchedEffect(covered, interactive, travel) { if (covered || !interactive) travel?.finish(0f, true) }
    page.DriveIdle(interactive && !covered && travel == null)
    MscsIdleActionsDriver(env, scene.idleActions, interactive && !covered && travel == null)
    val retain = rememberUpdatedState(scene.retainOnClose)
    val currentLayout = rememberUpdatedState(scene.layout as? org.json.JSONObject)
    fun onClosed() {
        env.runtime.navigation.close(retain.value)
        if (!retain.value) {
            env.runtime.program?.memory = ""
            page.reset()
            env.runtime.controls.configure(currentLayout.value)
        }
        else page.touched()
    }
    LaunchedEffect(env) {
        snapshotFlow { env.visible }.drop(1).collect { visible -> if (!visible) onClosed() }
    }
    DisposableEffect(env) { onDispose { if (!env.visible) onClosed() } }
}

/** 碰一下页面就重新计时；从闲置里唤醒的那一下要不要生效，由手指下的元素自己决定。 */
private fun Modifier.mscsIdleTouches(env: MscsEnvironment): Modifier = pointerInput(env) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val page = env.runtime.page
        env.router.waking = page.idling
        page.touched()
        env.runtime.navigation.touch()
        do { val event = awaitPointerEvent(PointerEventPass.Final) } while (event.changes.any { it.pressed })
        page.touched()
    }
}
