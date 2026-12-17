package com.musicone.source.runtime

import com.musicone.source.sdk.*
import org.json.JSONArray
import org.json.JSONObject

/** 音源清单 players 数组的一项；asset 为音源包 assets 下的 .mscs 相对路径。 */
data class SourcePlayerDeclaration(
    val id: String,
    val name: String,
    val asset: String,
    val isDefault: Boolean = false,
)

/** 与 mscs 清单保持一致的长度与数量上限。 */
internal const val SOURCE_PLAYER_MAX_PATH_LENGTH = 200
internal const val SOURCE_PLAYER_MAX_COUNT = 256
internal const val SOURCE_PLAYER_MAX_NAME_LENGTH = 64
private val SOURCE_PLAYER_ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
private val SOURCE_PLAYER_ASSET_SEGMENT = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")

data class SourceManifest(
    val descriptor: SourceDescriptor,
    val entryClass: String,
    val apiVersion: Int,
    val minAndroid: Int,
    val kotlinVersion: String,
    val composeVersion: String,
    val minHostVersionCode: Long? = null,
    val minHostVersionName: String? = null,
    val players: List<SourcePlayerDeclaration> = emptyList(),
    val playerErrors: List<String> = emptyList(),
) {
    fun checkCompatibility(androidApi: Int, host: SourceHostCompatibility = SourceHostCompatibility(0, "未知")) {
        require(descriptor.id.matches(Regex("[a-z][a-z0-9_.-]{2,127}"))) { "音源 ID 无效" }
        require(descriptor.versionCode > 0 && descriptor.versionName.isNotBlank()) { "包版本无效" }
        require(apiVersion == SourceSdk.API_VERSION) { "SDK 接口版本不兼容" }
        require(minAndroid in 23..androidApi) { "Android 版本不兼容" }
        host.check(this)
        require(entryClass.contains('.') && entryClass.isNotBlank()) { "包入口无效" }
    }

    companion object {
        fun parse(text: String): SourceManifest {
            val json = JSONObject(text)
            val capabilities = json.getJSONArray("capabilities").let { array ->
                (0 until array.length()).map { SourceCapability.valueOf(array.getString(it)) }.toSet()
            }
            val permissions = json.optJSONObject("permissions") ?: JSONObject()
            val presentation = json.optJSONObject("presentation") ?: JSONObject()
            val (players, playerErrors) = parsePlayers(json)
            return SourceManifest(
                SourceDescriptor(
                    id = json.getString("id"), name = json.getString("name"),
                    kind = SourceKind.valueOf(json.getString("kind")),
                    versionCode = json.getLong("versionCode"), versionName = json.getString("versionName"),
                    capabilities = capabilities,
                    useCustomPages = json.optBoolean("useCustomPages", false),
                    requiresLogin = json.optBoolean("requiresLogin", false),
                    permissions = SourcePermissions(permissions.optBoolean("editTrackMetadata"),
                        permissions.optBoolean("replaceManualLyrics"), permissions.optBoolean("adjustLineOffset")),
                    presentation = SourcePresentation(
                        if (presentation.has("pageColorArgb")) presentation.getLong("pageColorArgb") else null,
                        if (presentation.has("radioColorArgb")) presentation.getLong("radioColorArgb") else null,
                        presentation.optString("radioLabel", "猜你喜欢"),
                        presentation.optLong("lineLeadMs"), presentation.optLong("wordLeadMs"),
                        presentation.optJSONArray("radioPaletteLight")?.let { colors ->
                            (0 until colors.length()).map { colors.getLong(it) }
                        }.orEmpty(),
                        presentation.optJSONArray("radioPaletteDark")?.let { colors ->
                            (0 until colors.length()).map { colors.getLong(it) }
                        }.orEmpty()
                    )
                ),
                json.getString("entryClass"), json.getInt("apiVersion"), json.getInt("minAndroid"),
                json.getString("kotlinVersion"), json.getString("composeVersion"),
                if (json.has("minHostVersionCode")) {
                    val value = json.get("minHostVersionCode")
                    require(value is Int || value is Long) { "最低宿主版本编号必须是正整数" }
                    (value as Number).toLong()
                } else null,
                if (json.has("minHostVersionName")) {
                    val value = json.get("minHostVersionName")
                    require(value is String && value.isNotBlank() && json.has("minHostVersionCode")) {
                        "最低宿主展示版本必须与版本编号一起声明"
                    }
                    value
                } else null,
                players,
                playerErrors,
            )
        }

        /**
         * 宽松读取 players：结构或单项有误只跳过该播放页并记录原因，不影响音源安装和其余能力。
         * 不写 players 的旧清单得到空列表，行为与以前一致。
         */
        private fun parsePlayers(json: JSONObject): Pair<List<SourcePlayerDeclaration>, List<String>> {
            if (!json.has("players") || json.isNull("players")) return emptyList<SourcePlayerDeclaration>() to emptyList()
            val array = json.opt("players") as? JSONArray
                ?: return emptyList<SourcePlayerDeclaration>() to listOf("players 必须是数组")
            val players = ArrayList<SourcePlayerDeclaration>()
            val errors = ArrayList<String>()
            val ids = HashSet<String>()
            var defaultTaken = false
            for (index in 0 until array.length()) {
                val label = "第 ${index + 1} 个播放页"
                val item = array.opt(index) as? JSONObject
                if (item == null) { errors += "$label 必须是对象"; continue }
                val id = (item.opt("id") as? String)?.takeIf { SOURCE_PLAYER_ID.matches(it) }
                if (id == null) { errors += "$label 的 id 不合法"; continue }
                if (!ids.add(id)) { errors += "$label 的 id 重复：$id"; continue }
                val name = (item.opt("name") as? String)?.trim()
                if (name.isNullOrEmpty() || name.length > SOURCE_PLAYER_MAX_NAME_LENGTH) {
                    errors += "$label 的 name 为空或超过 $SOURCE_PLAYER_MAX_NAME_LENGTH 字"
                    continue
                }
                val asset = (item.opt("asset") as? String)?.takeIf(::validPlayerAsset)
                if (asset == null) {
                    errors += "$label 的 asset 必须是包内 assets 下的 .mscs 相对路径"
                    continue
                }
                val isDefault = if (item.has("default") && !item.isNull("default")) {
                    val raw = item.get("default")
                    if (raw !is Boolean) { errors += "$label 的 default 必须是布尔值"; continue }
                    raw
                } else false
                if (isDefault && defaultTaken) { errors += "$label 重复声明 default，最多只能有一个"; continue }
                if (players.size >= SOURCE_PLAYER_MAX_COUNT) {
                    errors += "播放页数量超过 $SOURCE_PLAYER_MAX_COUNT 个上限，其余已忽略"
                    break
                }
                if (isDefault) defaultTaken = true
                players += SourcePlayerDeclaration(id, name, asset, isDefault)
            }
            return players to errors
        }

        private fun validPlayerAsset(path: String): Boolean {
            if (path.isEmpty() || path.length > SOURCE_PLAYER_MAX_PATH_LENGTH) return false
            if (path.startsWith("/") || path.contains('\\') || path.contains("://")) return false
            if (!path.endsWith(".mscs", ignoreCase = true)) return false
            return path.split('/').all { it != "." && it != ".." && SOURCE_PLAYER_ASSET_SEGMENT.matches(it) }
        }
    }
}

data class PackageIdentity(val sourceId: String, val signerSha256: String, val versionCode: Long)
enum class ImportDecision { INSTALL, UPDATE_ON_RESTART, ALREADY_INSTALLED }

object SourceImportPolicy {
    fun decide(previous: PackageIdentity?, incoming: PackageIdentity, allowDowngrade: Boolean = true,
        sameContent: Boolean = false): ImportDecision {
        if (previous == null) return ImportDecision.INSTALL
        require(previous.sourceId == incoming.sourceId) { "音源 ID 不匹配" }
        require(previous.signerSha256 == incoming.signerSha256) { "相同音源 ID 的签名身份不一致" }
        if (previous.versionCode == incoming.versionCode && sameContent) return ImportDecision.ALREADY_INSTALLED
        require(incoming.versionCode >= previous.versionCode || allowDowngrade) { "当前安装入口不允许降级" }
        return ImportDecision.UPDATE_ON_RESTART
    }
}
