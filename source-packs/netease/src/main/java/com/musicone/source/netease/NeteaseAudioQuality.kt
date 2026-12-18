package com.musicone.source.netease

import org.json.JSONObject

/**
 * 网易云标准码率梯队门槛映射：
 * 128k -> 标准 (MP3L)
 * 320k -> 极高 (MP3H)
 * 350k -> 无损 SQ（最高 16位/48kHz，精准对应 sqMusic，避免被超配为 HiRes）
 * 999k -> 高解析 Hi-Res（最高 24位/192kHz，对应 hrMusic）
 */
internal fun neteaseQualityBitrate(quality: NeteaseQuality): Int = when (quality) {
    NeteaseQuality.STANDARD -> 128_000
    NeteaseQuality.HIGHER -> 192_000
    NeteaseQuality.EXHIGH -> 320_000
    NeteaseQuality.LOSSLESS -> 350_000
    NeteaseQuality.HI_RES -> 999_000
    NeteaseQuality.DOLBY -> 999_000
}

/** 根据实际返回的编码格式判断音质；FLAC 压缩率不固定，不能光看码率猜位深和采样率。 */
internal fun neteaseAudioQuality(level: String, format: String, bitRate: Int,
    info: NeteaseFlacInfo? = null): NeteaseQuality {
    val normalizedLevel = level.lowercase()
    if (info != null) return if (info.highResolution) NeteaseQuality.HI_RES else NeteaseQuality.LOSSLESS
    val encoding = format.lowercase()
    if (encoding in setOf("flac", "alac")) {
        return if (normalizedLevel == "hires") NeteaseQuality.HI_RES else NeteaseQuality.LOSSLESS
    }
    if (encoding in setOf("mp3", "aac", "m4a")) return when {
        normalizedLevel == "standard" -> NeteaseQuality.STANDARD
        normalizedLevel == "higher" -> NeteaseQuality.HIGHER
        normalizedLevel == "exhigh" -> NeteaseQuality.EXHIGH
        bitRate > 192_000 -> NeteaseQuality.EXHIGH
        bitRate > 128_000 -> NeteaseQuality.HIGHER
        else -> NeteaseQuality.STANDARD
    }
    return when (normalizedLevel) {
        "hires" -> NeteaseQuality.HI_RES
        "lossless" -> NeteaseQuality.LOSSLESS
        "exhigh" -> NeteaseQuality.EXHIGH
        "higher" -> NeteaseQuality.HIGHER
        else -> NeteaseQuality.STANDARD
    }
}

internal fun neteasePlaybackSource(value: JSONObject, requested: NeteaseQuality,
    inspect: (String) -> NeteaseFlacInfo? = { readNeteaseFlacInfo(it) }): NeteasePlaybackAddress {
    val url = value.optString("url").takeIf { it.isNotBlank() && it != "null" }?.asNeteasePlaybackUrl()
        ?: throw NeteaseProtocolException("歌曲暂无可用播放地址")
    val format = value.optString("type").ifBlank { value.optString("encodeType") }.ifBlank { "audio" }
    val bitRate = value.optInt("br").coerceAtLeast(0)
    val sampleRate = value.optInt("sr")
    val bitDepth = value.optInt("bitDepth", value.optInt("bitdepth"))
    val info = if (format.equals("flac", true)) inspect(url) ?: if (sampleRate > 0 && bitDepth in 1..32)
        NeteaseFlacInfo(0, sampleRate, bitDepth) else null else null
    return NeteasePlaybackAddress(url, requested,
        neteaseAudioQuality(value.optString("level"), format, bitRate, info),
        bitRate, format, value.has("freeTrialInfo") && !value.isNull("freeTrialInfo"),
        actualFormat = info?.description)
}

/** 校验拿到的音频是否真的符合目标音质：必须是完整音频（排除试听），且规格要对应上，比如只返回 Hi-Res 时不能算普通 FLAC 可用。 */
internal fun verifiedNeteaseQuality(quality: NeteaseQuality, media: NeteasePlaybackAddress): Boolean =
    !media.trial && media.actualQuality == quality


internal const val NETEASE_DEFAULT_QUALITY_ID = "LOSSLESS"

internal fun neteaseNormalizePreferredQuality(savedQualityId: String?, mainQualityId: String?): String = when (savedQualityId?.uppercase()) {
    "HIGHER" -> "EXHIGH"
    "DOLBY" -> "LOSSLESS"
    "STANDARD", "EXHIGH", "LOSSLESS", "HI_RES" -> savedQualityId.uppercase()
    else -> NETEASE_DEFAULT_QUALITY_ID
}

internal fun neteaseFallbackQualityIds(preferredId: String): List<String> {
    val order = listOf("STANDARD", "EXHIGH", "LOSSLESS", "HI_RES")
    return order.take((order.indexOf(neteaseNormalizePreferredQuality(preferredId, null)).coerceAtLeast(0)) + 1).asReversed()
}