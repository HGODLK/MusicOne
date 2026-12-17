package com.musicone.source.subsonic.internal

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger

/** 主地址／备用地址切换：用本机真实的 HTTP 服务模拟两个地址，覆盖“该换地址”与“不能换地址”的边界。 */
class SubsonicClientFailoverTest {
    private val running = mutableListOf<HttpServer>()

    @After fun stopServers() = running.forEach { it.stop(0) }

    /** 启动一个本机服务并返回地址；[hits] 统计收到的请求数，[delayMs] 模拟服务器慢到响应。 */
    private fun serve(body: String, hits: AtomicInteger = AtomicInteger(), delayMs: Long = 0): String {
        val http = HttpServer.create(InetSocketAddress(LOOPBACK, 0), 0)
        http.createContext("/") { exchange ->
            hits.incrementAndGet()
            if (delayMs > 0) Thread.sleep(delayMs)
            val bytes = body.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        http.start()
        running += http
        return "http://$LOOPBACK:${http.address.port}"
    }

    /** 刚释放的本机端口：连接会被拒绝，相当于“连不上”。 */
    private fun closedAddress(): String = ServerSocket(0, 1, InetAddress.getByName(LOOPBACK)).use { "http://$LOOPBACK:${it.localPort}" }

    private fun client(alternate: String = "", readTimeoutMs: Int = 2_000) = SubsonicClient(
        SubsonicServerSettingsSource { SubsonicServerSettings(alternateUrl = alternate) },
        connectTimeoutMs = 2_000,
        readTimeoutMs = readTimeoutMs,
    )

    private fun server(primary: String) = SubsonicServer("k", primary, "user", "salt", "token")

    @Test fun unreachablePrimaryFallsBackToAlternateAndSticksToIt() {
        val alternateHits = AtomicInteger()
        val alternate = serve(PING_OK, alternateHits)
        val client = client(alternate)
        val server = server(closedAddress())
        assertEquals("ok", client.get(server, "ping").optString("status"))
        assertEquals(1, alternateHits.get())
        assertEquals(alternate, client.activeAddress(server))
    }

    @Test fun nonSubsonicPrimaryResponseFallsBackForReads() {
        val alternate = serve(PING_OK)
        val primary = serve("<html>路由器登录页</html>")
        val client = client(alternate)
        assertEquals("ok", client.get(server(primary), "ping").optString("status"))
        assertEquals(alternate, client.activeAddress(server(primary)))
    }

    @Test fun slowPrimaryReadFallsBackForReads() {
        val alternate = serve(PING_OK)
        val slowPrimary = serve(PING_OK, delayMs = 1_500)
        val client = client(alternate, readTimeoutMs = 300)
        assertEquals("ok", client.get(server(slowPrimary), "ping").optString("status"))
    }

    @Test fun subsonicErrorFromPrimaryIsReturnedWithoutTryingAlternate() {
        val alternateHits = AtomicInteger()
        val alternate = serve(PING_OK, alternateHits)
        val primary = serve("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":40,"message":"Wrong"}}}""")
        try {
            client(alternate).get(server(primary), "ping")
            fail("账号错误应直接抛出")
        } catch (error: SubsonicApiException) {
            assertEquals(40, error.code)
        }
        assertEquals(0, alternateHits.get())
    }

    @Test fun writeWithNonSubsonicResponseIsNotReplayedOnAlternate() {
        val alternateHits = AtomicInteger()
        val alternate = serve(PING_OK, alternateHits)
        val primary = serve("<html>代理错误</html>")
        try {
            client(alternate).post(server(primary), "updatePlaylist", listOf("playlistId" to "1"))
            fail("写操作的请求已发出，不应换地址重放")
        } catch (error: SubsonicTransportException) {
            assertTrue(error.message.orEmpty().contains("不是 Subsonic 服务器"))
        }
        assertEquals(0, alternateHits.get())
    }

    @Test fun writeReadTimeoutAfterSendIsNotReplayedOnAlternate() {
        val alternateHits = AtomicInteger()
        val alternate = serve(PING_OK, alternateHits)
        val slowPrimary = serve(PING_OK, delayMs = 1_500)
        val client = client(alternate, readTimeoutMs = 300)
        try {
            client.post(server(slowPrimary), "updatePlaylist", listOf("playlistId" to "1"))
            fail("写操作超时后不应换地址重放")
        } catch (error: SubsonicTransportException) {
            assertTrue(error.message.orEmpty().contains("超时"))
        }
        assertEquals(0, alternateHits.get())
    }

    @Test fun writeToUnreachablePrimaryFallsBackBecauseNothingWasSent() {
        val alternateHits = AtomicInteger()
        val alternate = serve(PING_OK, alternateHits)
        val client = client(alternate)
        assertEquals("ok", client.post(server(closedAddress()), "updatePlaylist", listOf("playlistId" to "1")).optString("status"))
        assertEquals(1, alternateHits.get())
    }

    @Test fun singleAddressKeepsItsOwnError() {
        val error = runCatching { client().get(server(closedAddress()), "ping") }.exceptionOrNull()
        assertTrue(error is SubsonicTransportException)
        val message = error!!.message.orEmpty()
        assertTrue(message.startsWith("无法连接服务器"))
        assertFalse(message.contains("备用地址"))
    }

    @Test fun bothAddressesUnreachableReportsBothReasons() {
        val primary = closedAddress()
        val alternate = closedAddress()
        val error = runCatching { client(alternate).get(server(primary), "ping") }.exceptionOrNull()
        assertTrue(error is SubsonicTransportException)
        val message = error!!.message.orEmpty()
        assertTrue(message.contains("主地址"))
        assertTrue(message.contains("备用地址"))
    }

    private companion object {
        const val LOOPBACK = "127.0.0.1"
        const val PING_OK = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""
    }
}
