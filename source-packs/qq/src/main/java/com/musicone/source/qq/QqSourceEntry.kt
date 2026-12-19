package com.musicone.source.qq

import androidx.compose.runtime.Composable
import com.musicone.source.sdk.*
import com.musicone.source.qq.internal.QqSessionRequestCoordinator
import com.musicone.source.qq.internal.qqNetworkAvailability
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.filterNotNull

/** QQ 音乐音源入口，业务页面复用宿主公共模板。 */
class QqSourceEntry : SourceEntry, SourceMembershipProvider, SourceArtworkSizing, SourceAccountBirthdayProvider {
    override val descriptor = SourceDescriptor(QQ_SOURCE_ID, "QQ音乐", SourceKind.MAIN, 7, "1.6",
        setOf(SourceCapability.HOME, SourceCapability.SEARCH, SourceCapability.ACCOUNT, SourceCapability.PLAYBACK,
            SourceCapability.PLAYLIST, SourceCapability.ARTIST, SourceCapability.ALBUM, SourceCapability.RADIO,
            SourceCapability.LYRICS), false, true,
        SourcePermissions(adjustLineOffset = true), SourcePresentation(0xFF31C27C, 0xFF09664C, "猜你喜欢", 275, 168,
            listOf(0xFF09664C, 0xFFF4FAED, 0xFF9EE7B9, 0xFFF3FAED, 0xFF073D2F),
            listOf(0xFF0D624B, 0xFFF2F8E9, 0xFF8ED5B0, 0xFFEBF5DF, 0xFF133B2B)))
    override val implementedCapabilities get() = descriptor.capabilities
    private lateinit var auth: QqAuthentication
    private lateinit var services: QqServices
    private lateinit var pages: QqPackagePages
    private val membershipService = QqMembershipDetection(session = { if (::auth.isInitialized) auth.membershipSession() else null })
    override val membershipDetector: SourceMembershipDetector = membershipService
    private var scope: CoroutineScope? = null
    private var registration: AutoCloseable? = null
    override val authentication: SourceAuthentication get() = auth
    override val authenticationPage: SourceAuthenticationPage get() = pages
    override val playback: SourcePlayback get() = services
    override val mediaPlayback: SourceMediaPlayback get() = services
    override val catalog: SourceCatalog get() = services
    override val discovery: SourceDiscovery get() = services
    override val search: SourceSearch get() = services
    override val entities: SourceEntities get() = services.entityService
    override val collections: SourceCollections get() = services
    override val favorites: SourceFavorites get() = services
    override val collectionEditing: SourceCollectionEditing get() = services
    override val radio: SourceRadio get() = services
    override val lyricProvider: SourceLyricProvider get() = services
    override val trackTheme: SourceTrackTheme get() = services
    override suspend fun artwork(request: SourceArtworkRequest): SourceArtwork? = QqArtworkSizing.artwork(request)
    override suspend fun birthday(): SourceBirthday? =
        if (::auth.isInitialized) QqAccountBirthday.birthday(auth) else null
    override fun initialize(environment: SourceEnvironment) {
        auth = QqAuthentication(environment.context, environment.host::exitSource, { environment.host.reduceMotion },
            onExpired = { reason -> environment.host.reportError("QQ 音乐登录失效：$reason") })
        services = QqServices(environment.context, auth)
        pages = QqPackagePages(auth)
        val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = jobs
        registration = environment.host.registerTask { close() }
        if (!environment.validationOnly) jobs.launch {
            // 冷启动避开首帧动画后先检查一次是否已超过保活周期，再进入定时轮询；未到期只读本地时间，不联网。
            delay(QQ_STARTUP_TICKET_CHECK_DELAY_MS)
            while (true) {
                try { auth.renewIfDue() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { }
                delay(QQ_TICKET_CHECK_INTERVAL_MS)
            }
        }
        if (!environment.validationOnly) jobs.launch {
            // 失效后的自动复核：只读本地状态判断是否到点，未失效时不联网。
            val network = qqNetworkAvailability(environment.context) { auth.networkAvailable() }
            try {
                while (true) {
                    delay(QQ_RECOVERY_TICK_MS)
                    auth.recoverIfDue()
                }
            } finally { network?.close() }
        }
        jobs.launch {
            QqSessionRequestCoordinator.verification.filterNotNull().collect {
                val ui = environment.host.ui
                if (ui == null || environment.validationOnly) {
                    QqSessionRequestCoordinator.cancel()
                    environment.host.reportError("QQ播放需要完成安全验证")
                } else ui.openDestination("source-authentication", mapOf("sourceId" to QQ_SOURCE_ID))
            }
        }
    }
    @Composable override fun Content(route: SourceRoute) { }
    override fun close() {
        scope?.cancel(); scope = null
        val registered = registration; registration = null; registered?.close()
        if (::auth.isInitialized) auth.close()
        if (::services.isInitialized) services.close()
    }
}

private const val QQ_STARTUP_TICKET_CHECK_DELAY_MS = 3_000L
private const val QQ_TICKET_CHECK_INTERVAL_MS = 5 * 60 * 1000L
private const val QQ_RECOVERY_TICK_MS = 10_000L
