package com.musicone.source.netease

import androidx.compose.runtime.Composable
import com.musicone.source.sdk.*

/** 整行提前 145ms，逐字按原始时间，两者相对播放进度独立计算。 */
internal const val NETEASE_LINE_LEAD_MS = 145L
internal const val NETEASE_WORD_LEAD_MS = 0L
internal val NETEASE_RADIO_PALETTE_LIGHT = listOf(0xFFB3282BL, 0xFFFFF5F4L, 0xFFFFB5B2L, 0xFFFFF8F7L, 0xFF5E1215L)
internal val NETEASE_RADIO_PALETTE_DARK = listOf(0xFFC9363AL, 0xFFFFF6F4L, 0xFFFFC0BCL, 0xFFFFEDEBL, 0xFF6D2124L)

/** 网易云音乐主音源，业务页面复用宿主公共模板，不自绘播放页。 */
class NeteaseSourceEntry : SourceEntry, SourceMembershipProvider, SourceArtworkSizing, SourceAccountBirthdayProvider {
    override val descriptor = SourceDescriptor(NETEASE_SOURCE_ID, "网易云音乐", SourceKind.MAIN, 3, "1.0",
        setOf(SourceCapability.HOME, SourceCapability.SEARCH, SourceCapability.ACCOUNT, SourceCapability.PLAYBACK,
            SourceCapability.PLAYLIST, SourceCapability.ARTIST, SourceCapability.ALBUM, SourceCapability.RADIO,
            SourceCapability.LYRICS, SourceCapability.SETTINGS),
        useCustomPages = false, requiresLogin = true,
        permissions = SourcePermissions(adjustLineOffset = true),
        presentation = SourcePresentation(pageColorArgb = NETEASE_PAGE_COLOR, radioColorArgb = 0xFFB3282BL,
            radioLabel = "猜你喜欢", lineLeadMs = NETEASE_LINE_LEAD_MS, wordLeadMs = NETEASE_WORD_LEAD_MS,
            radioPaletteLight = NETEASE_RADIO_PALETTE_LIGHT, radioPaletteDark = NETEASE_RADIO_PALETTE_DARK))
    override val implementedCapabilities get() = descriptor.capabilities

    private lateinit var session: NeteaseSession
    private lateinit var auth: NeteaseSourceAuthentication
    private lateinit var services: NeteaseServices
    private lateinit var loginPage: NeteaseAuthenticationPage
    private lateinit var settingsPage: NeteaseSourceSettingsPage
    private val membershipService by lazy { NeteaseMembershipDetection { if (::session.isInitialized) session else null } }
    override val membershipDetector: SourceMembershipDetector get() = membershipService

    override val authentication: SourceAuthentication get() = auth
    override val authenticationPage: SourceAuthenticationPage get() = loginPage
    override val settings: SourceSettings get() = settingsPage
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
    override suspend fun artwork(request: SourceArtworkRequest): SourceArtwork? = NeteaseArtworkSizing.artwork(request)
    override suspend fun birthday(): SourceBirthday? =
        if (::session.isInitialized) NeteaseAccountBirthday.birthday(session) else null

    override fun initialize(environment: SourceEnvironment) {
        check(!::session.isInitialized)
        session = NeteaseSession(environment.context)
        auth = NeteaseSourceAuthentication(session)
        val radioPreferences = NeteaseRadioPreferences(environment.context)
        services = NeteaseServices(environment.context, session, radioPreferences)
        settingsPage = NeteaseSourceSettingsPage(environment, radioPreferences)
        loginPage = NeteaseAuthenticationPage(session, auth) { environment.host.exitSource() }
    }

    override fun close() {
        if (::loginPage.isInitialized) loginPage.close()
        if (::services.isInitialized) services.close()
        if (::session.isInitialized) session.close()
    }

    @Composable override fun Content(route: SourceRoute) { }
}