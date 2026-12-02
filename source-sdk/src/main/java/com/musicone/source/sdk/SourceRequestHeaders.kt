package com.musicone.source.sdk

/**
 * 可选：宿主替音源发起的请求（目前是封面图片下载）需要额外请求头时由音源入口实现，
 * 例如自建服务器放在需要鉴权的反向代理后面。播放请求头仍由 [PlaybackAddress.headers] 提供。
 *
 * 宿主对每个请求地址询问所有正在运行的音源，返回空表示不是自己的地址；实现必须快速、不做网络或磁盘 IO。
 * 不能用来覆盖 Host、Content-Length 等由宿主管理的请求头。实现本接口的音源需要声明支持它的最低宿主版本。
 */
interface SourceRequestHeaderProvider {
    fun requestHeaders(url: String): Map<String, String>
}
