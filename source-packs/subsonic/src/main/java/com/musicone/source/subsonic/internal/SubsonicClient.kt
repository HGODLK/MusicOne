package com.musicone.source.subsonic.internal

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/** Subsonic 协议错误；code 沿用协议定义（40 账号或密码错误、50 无权限、70 不存在等）。 */
internal class SubsonicApiException(val code: Int, message: String) : Exception(message)
/** 网络、HTTP 状态或非 Subsonic 响应；消息不含带凭据的地址。[unreachable] 表示根本连不上这个地址，可以换备用地址重试。 */
internal class SubsonicTransportException(message: String, cause: Throwable? = null, val unreachable: Boolean = false) : IOException(message, cause)

/**
 * Subsonic REST 请求封装：查询走 GET，批量传歌曲 ID 的写操作走表单 POST。
 * 有 [settings] 时附加自定义请求头、按音乐库范围过滤，并在主地址和备用地址之间自动切换。
 */
internal class SubsonicClient(
    private val settings: SubsonicSettingsStore? = null,
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Route(val baseUrl: String, val checkedAtMs: Long)
    // 每台服务器当前能用的地址；只记在进程内，重启后从主地址开始。
    private val routes = ConcurrentHashMap<String, Route>()
    private val probing = ConcurrentHashMap.newKeySet<String>()

    fun get(server: SubsonicServer, method: String, parameters: List<Pair<String, String>> = emptyList()): JSONObject =
        execute(server, method, parameters, post = false)

    fun post(server: SubsonicServer, method: String, parameters: List<Pair<String, String>>): JSONObject =
        execute(server, method, parameters, post = true)

    /** 媒体地址直接给播放器，认证参数随地址携带；跟随当前能用的地址。 */
    fun url(server: SubsonicServer, method: String, parameters: List<Pair<String, String>>): String =
        "${addresses(server).first()}/rest/$method?${encode(server.authParameters() + scoped(server, method, parameters))}"

    /** 封面地址会被宿主长期保存，固定用设置里选的地址，不随网络切换。 */
    fun coverUrl(server: SubsonicServer, parameters: List<Pair<String, String>>): String {
        val options = settings?.server(server.key)
        val base = options?.alternateUrl?.takeIf { options.coverUsesAlternate && it.isNotBlank() } ?: server.baseUrl
        return "$base/rest/getCoverArt?${encode(server.authParameters() + parameters)}"
    }

    /** 这台服务器的主地址与备用地址（均已规范化）。 */
    fun knownAddresses(server: SubsonicServer): List<String> =
        listOf(server.baseUrl, settings?.server(server.key)?.alternateUrl.orEmpty()).filter(String::isNotBlank).distinct()

    fun headers(server: SubsonicServer): Map<String, String> = settings?.server(server.key)?.headers.orEmpty()

    /** 有备用地址时先 ping 一次，让随后拼出的媒体地址跟上当前网络；没有备用地址不额外请求。 */
    fun refreshRoute(server: SubsonicServer) {
        if (knownAddresses(server).size > 1) runCatching { get(server, "ping") }
    }

    /** 当前能用的地址；设置页展示用。 */
    fun activeAddress(server: SubsonicServer): String = addresses(server).first()

    /** 当前优先的地址在前；在用备用地址且距上次检查超过 [PRIMARY_RECHECK_MS] 时，后台用短超时试一下主地址。 */
    private fun addresses(server: SubsonicServer): List<String> {
        val known = knownAddresses(server)
        if (known.size < 2) return known
        val route = routes[server.key]?.takeIf { it.baseUrl in known }
        val active = route?.baseUrl ?: server.baseUrl
        if (route != null && active != server.baseUrl && clock() - route.checkedAtMs >= PRIMARY_RECHECK_MS) probePrimary(server)
        return listOf(active) + known.filter { it != active }
    }

    private fun probePrimary(server: SubsonicServer) {
        if (!probing.add(server.key)) return
        Thread({
            try {
                val (text, status) = request(server, server.baseUrl, "ping", emptyList(), post = false,
                    connectTimeout = PROBE_TIMEOUT_MS, readTimeout = PROBE_TIMEOUT_MS)
                parseSubsonicResponse(text, status)
                routes[server.key] = Route(server.baseUrl, clock())
            } catch (_: Exception) {
                routes.computeIfPresent(server.key) { _, route -> Route(route.baseUrl, clock()) }
            } finally { probing.remove(server.key) }
        }, "subsonic-probe").apply { isDaemon = true }.start()
    }

    private fun execute(server: SubsonicServer, method: String, parameters: List<Pair<String, String>>, post: Boolean): JSONObject {
        val candidates = addresses(server)
        val scopedParameters = scoped(server, method, parameters)
        var failure: SubsonicTransportException? = null
        for (base in candidates) {
            val (text, status) = try { request(server, base, method, scopedParameters, post, connectTimeoutMs, readTimeoutMs) }
            catch (error: SubsonicTransportException) {
                // 只有连不上才换地址；服务器已经应答的错误，换地址也没用。
                if (!error.unreachable) throw error
                failure = failure ?: error
                continue
            }
            if (candidates.size > 1) routes[server.key] = Route(base, clock())
            return parseSubsonicResponse(text, status)
        }
        throw failure ?: SubsonicTransportException("服务器地址无效")
    }

    private fun request(server: SubsonicServer, base: String, method: String, parameters: List<Pair<String, String>>,
        post: Boolean, connectTimeout: Int, readTimeout: Int): Pair<String, Int> {
        val query = encode(server.authParameters() + parameters)
        val target = if (post) "$base/rest/$method" else "$base/rest/$method?$query"
        val connection = try { URL(target).openConnection() as HttpURLConnection }
        catch (error: Exception) { throw SubsonicTransportException("服务器地址无效", error) }
        try {
            connection.connectTimeout = connectTimeout
            connection.readTimeout = readTimeout
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "$SUBSONIC_CLIENT_NAME/1.0")
            headers(server).forEach { (name, value) -> connection.setRequestProperty(name, value) }
            if (post) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                connection.outputStream.use { it.write(query.toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            return stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty() to status
        } catch (error: SubsonicTransportException) { throw error }
        catch (error: java.net.UnknownHostException) { throw SubsonicTransportException("找不到服务器，请检查地址", error, unreachable = true) }
        catch (error: java.net.ConnectException) { throw SubsonicTransportException("无法连接服务器，请确认服务器已启动且网络可达", error, unreachable = true) }
        catch (error: java.net.NoRouteToHostException) { throw SubsonicTransportException("无法连接服务器，请确认网络可达", error, unreachable = true) }
        catch (error: java.net.SocketTimeoutException) { throw SubsonicTransportException("连接服务器超时", error, unreachable = true) }
        catch (error: javax.net.ssl.SSLException) { throw SubsonicTransportException("HTTPS 证书校验失败；自签名证书请先在系统设置中安装为用户证书", error) }
        catch (error: IOException) { throw SubsonicTransportException("与服务器通信失败", error) }
        finally { connection.disconnect() }
    }

    /** 支持音乐库过滤的接口附加 musicFolderId；选了多个库时重复传参（Navidrome 支持，其他服务器通常只认第一个）。 */
    private fun scoped(server: SubsonicServer, method: String, parameters: List<Pair<String, String>>): List<Pair<String, String>> {
        if (method !in FOLDER_SCOPED_METHODS || parameters.any { it.first == "musicFolderId" }) return parameters
        val folders = settings?.server(server.key)?.musicFolderIds.orEmpty()
        return parameters + folders.sorted().map { "musicFolderId" to it }
    }

    private fun encode(parameters: List<Pair<String, String>>): String = parameters.joinToString("&") { (key, value) ->
        "${URLEncoder.encode(key, "UTF-8")}=${URLEncoder.encode(value, "UTF-8")}"
    }

    private companion object {
        const val PRIMARY_RECHECK_MS = 5 * 60_000L
        const val PROBE_TIMEOUT_MS = 2_000
        val FOLDER_SCOPED_METHODS = setOf("search3", "getRandomSongs", "getAlbumList2", "getStarred2")
    }
}

/** 解析 Subsonic 响应体；优先检查协议层错误码（再看 HTTP 状态），方便准确识别账号失效。 */
internal fun parseSubsonicResponse(text: String, status: Int): JSONObject {
    val root = try { JSONObject(text).optJSONObject("subsonic-response") } catch (_: JSONException) { null }
    if (root == null) {
        val reason = when (status) {
            401, 403 -> "服务器拒绝了请求，请检查账号"
            404 -> "该地址不是 Subsonic 服务器，请检查地址或路径"
            in 500..599 -> "服务器内部错误（HTTP $status）"
            else -> if (status in 200..299) "该地址不是 Subsonic 服务器，请检查地址或路径" else "服务器返回异常（HTTP $status）"
        }
        throw SubsonicTransportException(reason)
    }
    if (root.optString("status") != "ok") {
        val error = root.optJSONObject("error")
        val code = error?.optInt("code", 0) ?: 0
        throw SubsonicApiException(code, subsonicErrorMessage(code, error?.optString("message").orEmpty()))
    }
    return root
}

private fun subsonicErrorMessage(code: Int, serverMessage: String): String = when (code) {
    10 -> "请求缺少必要参数"
    20 -> "客户端协议版本过旧，服务器不兼容"
    30 -> "服务器协议版本过旧，请升级服务器"
    40 -> "用户名或密码不正确"
    41 -> "服务器不支持 token 认证"
    42, 43, 44 -> "服务器不支持这种登录方式"
    50 -> "当前账号没有执行此操作的权限"
    60 -> "服务器试用期已结束"
    70 -> "服务器上找不到该内容"
    else -> serverMessage.take(120).ifBlank { "服务器返回错误（$code）" }
}
