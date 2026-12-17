package com.musicone.sourceintegration

import com.musicone.source.sdk.SourceKind
import com.musicone.source.sdk.SourceRequestHeaderProvider

// 这些请求头由宿主或连接层管理，音源不能改。
private val reservedRequestHeaders = setOf("host", "content-length", "connection", "transfer-encoding")

/**
 * 询问正在运行的音源是否要给这个地址补充请求头（如自建服务器的反向代理鉴权）。
 * 没实现接口的旧包直接跳过；音源抛错或返回非法请求头时忽略，不影响请求本身。
 */
internal fun sourceRequestHeaders(url: String): Map<String, String> {
    val controller = SourcePackageController.current() ?: return emptyMap()
    val result = linkedMapOf<String, String>()
    SourceKind.entries.flatMap(controller::available).forEach { instance ->
        val provider = instance.entry as? SourceRequestHeaderProvider ?: return@forEach
        val headers = runCatching { provider.requestHeaders(url) }.getOrNull().orEmpty()
        headers.forEach { (name, value) ->
            val valid = name.isNotBlank() && name.all { it.isLetterOrDigit() || it in "-_" } &&
                name.lowercase() !in reservedRequestHeaders && value.none { it == '\r' || it == '\n' }
            if (valid && name !in result) result[name] = value
        }
    }
    return result
}
