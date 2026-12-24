package com.musicone.playerstyle

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.musicone.AiAssistantController
import com.musicone.FloatingTaskStatus
import com.musicone.PlaybackSettingsMenuHost
import com.musicone.SettingsCard
import com.musicone.SettingsHeader
import com.musicone.SettingsGroup
import com.musicone.isPhonePlayerConfiguration
import com.musicone.musicMotion
import com.musicone.playerQualityBackdropSnapshot
import com.musicone.playerstyle.draft.PlayerDraftStoreSignal
import com.musicone.playerstyle.draft.PlayerWorkspace
import com.musicone.playerstyle.market.ThemeMarketEntryRow
import com.musicone.playerstyle.market.ThemeMarketStore
import com.musicone.playerstyle.preview.PlayerDraftTrialOverlay
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PlayerManagerScreen(
    mainId: String,
    styles: List<PlayerStyle>,
    onBack: () -> Unit,
    onOpenSettings: (PlayerStyle) -> Unit,
    onOpenMarket: () -> Unit,
    bottomInset: Dp,
) {
    val config = LocalConfiguration.current
    val phone = isPhonePlayerConfiguration(config)
    val landscape = config.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    var editLandscape by rememberSaveable(phone, landscape) { mutableStateOf(landscape) }
    val slot = playerSlot(phone, editLandscape)
    val groups = playerManagerGroups(styles, mainId, slot)
    val selected = playerManagerChoice(styles, mainId, slot)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val backdrop = rememberGraphicsLayer()
    var hostBounds by remember { mutableStateOf(Rect.Zero) }
    var deleteTarget by remember { mutableStateOf<PlayerStyle?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var deleteError by remember { mutableStateOf<String?>(null) }
    var deleteDraftTarget by remember { mutableStateOf<PlayerManagerDraftItem?>(null) }
    var deletingDraft by remember { mutableStateOf(false) }
    var deleteDraftError by remember { mutableStateOf<String?>(null) }
    var trialDraftId by rememberSaveable { mutableStateOf<String?>(null) }
    val session = PlayerTransferSession
    val overlayVisible = deleteTarget != null || deleteDraftTarget != null || session.hasOverlay ||
        session.activeTask != null || session.notice != null

    fun confirmDelete(style: PlayerStyle) {
        if (deleting) return
        deleting = true
        deleteError = null
        scope.launch {
            val failure = try {
                withContext(Dispatchers.IO) {
                    val id = style.key.removePrefix("custom:")
                    MscsStore(context).delete(id)
                    clearMscsUserData(context, style.key)
                    ThemeMarketStore(context).forget(id)
                }
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                error
            }
            deleting = false
            if (failure == null) {
                PlayerChoices.remove(style.key)
                deleteTarget = null
                session.postNotice("已删除「${style.name}」")
            } else {
                deleteError = failure.message?.takeIf { it.isNotBlank() } ?: "删除失败，请重试"
            }
        }
    }

    fun confirmDeleteDraft(item: PlayerManagerDraftItem) {
        if (deletingDraft) return
        deletingDraft = true
        deleteDraftError = null
        scope.launch {
            val failure = try {
                val removed = withContext(Dispatchers.IO) { PlayerWorkspace.get(context).delete(item.id) }
                if (!removed) error("草稿已不存在")
                PlayerDraftStoreSignal.bump()
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                error
            }
            deletingDraft = false
            if (failure == null) {
                deleteDraftTarget = null
                session.postNotice("已删除草稿「${item.title}」")
            } else {
                deleteDraftError = failure.message?.takeIf { it.isNotBlank() } ?: "删除草稿失败，请重试"
            }
        }
    }

    PlaybackSettingsMenuHost(bottomInset) {
        Box(Modifier.fillMaxSize().onGloballyPositioned { hostBounds = it.boundsInRoot() }) {
            Surface(Modifier.fillMaxSize().playerQualityBackdropSnapshot(backdrop, overlayVisible),
                color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                    Box(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp)) { SettingsHeader("播放器管理", onBack) }
                    Column(
                        Modifier.fillMaxWidth().weight(1f)
                            .verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp,
                                top = 20.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        SettingsCard { ThemeMarketEntryRow(onOpenMarket) }
                        if (!phone) PlayerOrientationSelector(editLandscape) { editLandscape = it }
                        groups.forEach { (title, entries) ->
                            val rows: @Composable () -> Unit = {
                                entries.forEach { style ->
                                    key(style.key) {
                                        PlayerManagerStyleRow(style, selected.key == style.key,
                                            unavailableHint = if (playerSupports(style.forms, slot)) null
                                                else playerSupportHint(style.forms),
                                            onSelect = { PlayerChoices.select(slot, style.key) },
                                            onRequestDelete = { deleteTarget = style; deleteError = null },
                                            onOpenSettings = { onOpenSettings(style) })
                                    }
                                }
                            }
                            if (title.isEmpty()) SettingsCard(rows) else SettingsGroup(title, rows)
                        }
                        PlayerManagerDraftsSection(
                            slot = slot,
                            onTrialDraft = { trialDraftId = it },
                            onRequestDelete = { deleteDraftTarget = it; deleteDraftError = null },
                            onNotice = { message, isError -> session.postNotice(message, isError) },
                        )
                        PlayerManagerPresetsSection { message, isError -> session.postNotice(message, isError) }
                    }
                    PlayerImportButton(Modifier.align(Alignment.CenterHorizontally)
                        .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = bottomInset + 12.dp))
                }
            }
            PlayerDeleteOverlay(backdrop, hostBounds, deleteTarget, deleting, deleteError,
                onCancel = { if (!deleting) deleteTarget = null }, onConfirm = ::confirmDelete)
            PlayerDraftDeleteOverlay(backdrop, hostBounds, deleteDraftTarget, deletingDraft, deleteDraftError,
                onCancel = { if (!deletingDraft) deleteDraftTarget = null }, onConfirm = ::confirmDeleteDraft)
            FloatingTaskStatus(backdrop, hostBounds, bottomInset + PLAYER_IMPORT_BAR_HEIGHT, session.activeTask, session.notice,
                onCancel = if (session.cancellable) session::cancelActive else null,
                onNoticeEnd = session::clearNotice, modifier = Modifier.align(Alignment.BottomCenter), errorMillis = 6_000L)
            PlayerTransferOverlays(backdrop, hostBounds, phone)
            trialDraftId?.let { draftId ->
                val playbackFull = AiAssistantController.get(context).playbackState?.collectAsStateWithLifecycle()?.value
                PlayerDraftTrialOverlay(draftId, playbackFull) { trialDraftId = null }
            }
        }
    }
}

@Composable
private fun PlayerOrientationSelector(landscape: Boolean, onChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        BoxWithConstraints(Modifier.widthIn(max = 360.dp).fillMaxWidth().background(colors.surfaceContainer, shape)) {
            val half = maxWidth / 2
            val x by animateDpAsState(if (landscape) 0.dp else half, musicMotion(320), label = "播放器方向")
            Box(Modifier.offset(x = x).width(half).height(48.dp).background(colors.onSurface, shape))
            Row(Modifier.selectableGroup()) {
                listOf("横屏", "竖屏").forEachIndexed { index, label ->
                    val selected = (index == 0) == landscape
                    val color by androidx.compose.animation.animateColorAsState(
                        if (selected) colors.surface else colors.onSurfaceVariant, musicMotion(320), label = "方向文字")
                    Box(Modifier.width(half).height(48.dp).selectable(selected, role = Role.Tab,
                        onClick = { onChange(index == 0) }), contentAlignment = Alignment.Center) {
                        Text(label, color = color, style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }
}
