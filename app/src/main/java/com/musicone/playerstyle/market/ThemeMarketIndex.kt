package com.musicone.playerstyle.market

import com.musicone.MusicOneVersion
import com.musicone.playerstyle.PlayerManagerForms
import com.musicone.playerstyle.isSafeMscsId
import java.net.URLEncoder
import org.json.JSONObject

/** 主题仓库根地址；索引里的包路径都相对于它。 */
internal const val THEME_MARKET_ROOT = "https://raw.githubusercontent.com/HGODLK/MusicOne-Themes/main/"
internal const val THEME_MARKET_INDEX_URL = THEME_MARKET_ROOT + "index.json"

/** 客户端能读懂的最高索引格式版本。 */
private const val THEME_MARKET_SCHEMA = 1
private val GITHUB_LOGIN = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?")
private val SHA256 = Regex("[0-9a-fA-F]{64}")

/** 市场里的一个播放器主题。[url] 已拼成完整地址，[github] 为空时没有头像和主页链接。 */
internal data class MarketTheme(
    val id: String,
    val name: String,
    val author: String,
    val github: String?,
    val description: String,
    val forms: Set<String>,
    val sha256: String,
    val url: String,
    val updatedAt: String? = null,
    val downloads: Long? = null,
    val releaseUrl: String? = null,
) {
    val avatarUrl: String? get() = github?.let { "https://github.com/$it.png?size=96" }
    val profileUrl: String? get() = github?.let { "https://github.com/$it" }
}

internal enum class MarketThemeState { NOT_INSTALLED, INSTALLED, UPDATE }

/**
 * 解析主题索引。不认识的字段和类型直接忽略；单条格式不对只跳过那一条；
 * 需要更高应用版本的主题不列出。索引格式比客户端新时整体报错，提示更新应用。
 */
internal fun parseThemeMarketIndex(text: String, appVersion: MusicOneVersion?): List<MarketTheme> {
    val root = JSONObject(text)
    require(root.optInt("schemaVersion", 1) <= THEME_MARKET_SCHEMA) { "主题市场已升级，请更新应用后查看" }
    val themes = root.optJSONArray("themes") ?: return emptyList()
    val seen = HashSet<String>()
    return (0 until themes.length()).mapNotNull { index ->
        val item = themes.optJSONObject(index) ?: return@mapNotNull null
        val id = item.optString("id").trim()
        val name = item.optString("name").trim()
        val sha = item.optString("sha256").trim()
        val url = themePackageUrl(item.optString("url").trim())
        if (!isSafeMscsId(id) || name.isEmpty() || !SHA256.matches(sha) || url == null || !seen.add(id)) return@mapNotNull null
        if (item.optString("type", "player") != "player") return@mapNotNull null
        val required = item.optString("minAppVersion").takeIf(String::isNotBlank)?.let(MusicOneVersion::parse)
        if (required != null && appVersion != null && appVersion < required) return@mapNotNull null
        val forms = item.optJSONArray("forms")?.let { array -> (0 until array.length()).map(array::optString) }
            .orEmpty().filter { it in PlayerManagerForms }.toSet()
        if (forms.isEmpty()) return@mapNotNull null
        MarketTheme(
            id = id,
            name = name,
            author = item.optString("author").trim(),
            github = item.optString("github").trim().takeIf(GITHUB_LOGIN::matches),
            description = item.optString("description").trim(),
            forms = forms,
            sha256 = sha.lowercase(),
            url = url,
            updatedAt = item.optString("updatedAt").takeIf { it.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")) },
            downloads = item.optLong("downloads", -1L).takeIf { it >= 0 },
            releaseUrl = if (item.optString("releaseSha256") == sha.lowercase())
                "https://github.com/HGODLK/MusicOne-Themes/releases/download/themes/$id--${sha.lowercase()}.mscs"
            else null,
        )
    }
}

/** 相对路径逐段编码后拼到仓库根；只接受仓库内的相对路径，不让索引把下载指到别处。 */
internal fun themePackageUrl(path: String): String? {
    if (path.isEmpty() || path.startsWith("/") || "://" in path || "\\" in path) return null
    val segments = path.split('/')
    if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
    return THEME_MARKET_ROOT + segments.joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
}

/**
 * 安装状态：本地没有同 id 播放器为未安装；有，并且记得是从市场装的、记录的哈希和索引不同，才算有更新。
 * 用户自己导入的同 id 包没有记录，只显示已安装，不提示更新，避免覆盖。
 */
internal fun marketThemeState(theme: MarketTheme, installedIds: Set<String>, recordedSha: String?): MarketThemeState = when {
    theme.id !in installedIds -> MarketThemeState.NOT_INSTALLED
    recordedSha != null && !recordedSha.equals(theme.sha256, ignoreCase = true) -> MarketThemeState.UPDATE
    else -> MarketThemeState.INSTALLED
}
