package com.musicone.source.qq.internal

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets

class QqAndroidQrClientTest {
    private val png = byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13)
    private val pngBase64 = encodeWsBase64(png)

    private fun jsonResp(body: String, headers: Map<String, List<String>> = emptyMap()) =
        PlatformHttpResponse(200, body.toByteArray(StandardCharsets.UTF_8), headers)

    @Test
    fun mqtt5报文编解码正确支持认证与用户属性() {
        val connect = encodeMqtt5Connect(
            clientId = "17000000001234",
            keepAliveSeconds = 45,
            authMethod = "pass",
            userProperties = linkedMapOf("tmeAppID" to "qqmusic", "business" to "management"),
        )
        assertEquals(0x10, connect[0].toInt() and 0xFF)
        assertTrue(connect.toString(StandardCharsets.UTF_8).contains("MQTT"))
        assertTrue(connect.toString(StandardCharsets.UTF_8).contains("tmeAppID"))
        assertTrue(connect.toString(StandardCharsets.UTF_8).contains("pass"))

        val sub = encodeMqtt5Subscribe(
            packetId = 1,
            topic = "management.qrcode_login/qr-1",
            userProperties = linkedMapOf("authorization" to "tmelogin", "pubsub" to "unicast"),
        )
        assertEquals(0x82, sub[0].toInt() and 0xFF)
        assertTrue(sub.toString(StandardCharsets.UTF_8).contains("tmelogin"))
        assertTrue(sub.toString(StandardCharsets.UTF_8).contains("unicast"))

        // 构造一个真实 MQTT 5.0 PUBLISH 报文（含 userProperties 与 JSON 负载）
        val publishBytes = buildPublishPacket(
            topic = "management.qrcode_login/qr-1",
            props = mapOf("type" to "scanned", "msgID" to "1001"),
            payload = """{"appName":"微信","appType":2,"expiresIn":300}""",
        )
        val decoded = decodeMqtt5Packet(publishBytes) as Mqtt5Packet.Publish
        assertEquals("management.qrcode_login/qr-1", decoded.topic)
        assertEquals("scanned", decoded.userProperties["type"])
        assertEquals("1001", decoded.userProperties["msgID"])
        assertTrue(decoded.payload.toString(StandardCharsets.UTF_8).contains("微信"))

        // 校验 Base64 编解码往返一致
        assertArrayEquals(png, decodeBase64Bytes(pngBase64))
    }

    @Test
    fun 官方安卓扫码完整流程从生成到MQTT推送再到安卓换票() {
        val httpCalls = mutableListOf<Pair<String, String>>()
        var closedCount = 0
        val events = ArrayDeque(
            listOf(
                Mqtt5Packet.Publish(
                    topic = "management.qrcode_login/qr-android-1",
                    qos = 0,
                    packetId = null,
                    userProperties = mapOf("type" to "scanned", "msgID" to "10"),
                    payload = """{"appName":"微信","appType":2,"expiresIn":300}""".toByteArray(),
                ),
                Mqtt5Packet.Publish(
                    topic = "management.qrcode_login/qr-android-1",
                    qos = 0,
                    packetId = null,
                    userProperties = mapOf("type" to "cookies", "msgID" to "11"),
                    payload = """{"cookies":{"qqmusic_uin":{"value":"123456"},"qrcode_id":{"value":"qr-android-1"},"qqmusic_key":{"value":"qr-token-xyz"}},"commConf":{}}""".toByteArray(),
                ),
            ),
        )
        val fakePush = object : QqAndroidQrPushSession {
            override fun pollPublish(timeoutMs: Long): Mqtt5Packet.Publish? = events.removeFirstOrNull()
            override fun close() { closedCount++ }
        }
        val client = QqAndroidQrClient(
            postJson = { url, body, _, _, _ ->
                httpCalls += url to body
                if (httpCalls.size == 1) {
                    jsonResp(
                        """{"code":0,"req_0":{"code":0,"data":{"qrcodeID":"qr-android-1","expiresIn":900,"qrcode":"data:image/png;base64,$pngBase64","webConf":"{\"qrcodeDesc\":\"使用QQ/微信/QQ音乐扫码授权登录\"}"}}}""",
                    )
                } else {
                    jsonResp(
                        """{"code":0,"qrLogin":{"code":0,"data":{"musicid":123456,"str_musicid":"123456","musickey":"Q_H_L_android","openid":"qq-open","access_token":"qq-at","refresh_token":"qq-rt","refresh_key":"qq-rk","expired_at":999999,"loginType":2,"nick":"安卓扫码号"}}}""",
                    )
                }
            },
            openPushSession = { id ->
                assertEquals("qr-android-1", id)
                fakePush
            },
            nowSeconds = { 1_700_000_000L },
            diagnostic = {},
        )

        val qr = client.createQrCode("device-1")
        assertEquals("qr-android-1", qr.key)
        assertEquals(pngBase64, qr.imageBase64)
        assertEquals(900L, qr.expiresInSeconds)
        assertEquals("使用QQ/微信/QQ音乐扫码授权登录", qr.scanMessage)

        val scanned = client.checkQrCode(qr)
        assertEquals(PlatformQrLoginStatus.WAITING_CONFIRM, scanned.status)
        assertEquals("已在微信扫描，请在手机上确认登录", scanned.message)

        val done = client.checkQrCode(qr)
        assertEquals(PlatformQrLoginStatus.SUCCESS, done.status)
        assertNotNull(done.account)
        assertEquals("123456", done.account!!.userId)
        assertEquals(1, closedCount)

        val values = done.credential.cookieValues()
        assertEquals("Q_H_L_android", values["musickey"])
        assertEquals("qq-rk", values["refresh_key"])
        assertEquals("2", values["loginType"])
        assertEquals("3", values[QQ_LOGIN_METHOD_KEY])
        assertEquals("1700000000", values[QQ_REFRESHED_AT_KEY])
        assertEquals("1700000000", values["musickeyCreateTime"])

        val exchangeBody = JSONObject(httpCalls[1].second)
        assertEquals(6, exchangeBody.getJSONObject("comm").getInt("tmeLoginType"))
        assertEquals(6, exchangeBody.getJSONObject("comm").getInt("tmeLoginMethod"))
        val loginReq = exchangeBody.getJSONObject("qrLogin")
        assertEquals("music.login.LoginServer", loginReq.getString("module"))
        assertEquals("Login", loginReq.getString("method"))
        assertEquals("qqmusic", loginReq.getJSONObject("param").getString("tmeAppID"))
        assertEquals("123456", loginReq.getJSONObject("param").getString("str_musicid"))
        assertEquals("qr-android-1", loginReq.getJSONObject("param").getString("qrCodeID"))
        assertEquals("qr-token-xyz", loginReq.getJSONObject("param").getString("token"))
    }

    @Test
    fun mqtt通道异常时自动回退长轮询完成扫码换票() {
        val cookiesPayload = encodeWsBase64(
            """{"cookies":{"qqmusic_uin":{"value":"888888"},"qrcode_id":{"value":"qr-lp"},"qqmusic_key":{"value":"lp-token"}}}""".toByteArray(),
        )
        val urls = mutableListOf<String>()
        val client = QqAndroidQrClient(
            postJson = { url, _, _, _, _ ->
                urls += url
                if (url.contains("longpolling")) {
                    jsonResp("""{"packets":[{"metadata":{"type":"cookies","msgID":"99"},"payload":"$cookiesPayload"}]}""")
                } else {
                    jsonResp("""{"code":0,"qrLogin":{"code":0,"data":{"musicid":888888,"musickey":"W_X_android","openid":"wx-open","unionid":"wx-union","refresh_token":"wx-rt","refresh_key":"wx-rk"}}}""")
                }
            },
            openPushSession = { throw IOException("WSS 握手受限") },
            nowSeconds = { 1_700_000_500L },
            diagnostic = {},
        )
        val challenge = PlatformQrChallenge(MusicSource.QQ, key = "qr-lp", deviceId = "dev")
        val result = client.checkQrCode(challenge)
        assertEquals(PlatformQrLoginStatus.SUCCESS, result.status)
        assertTrue(urls[0].contains("mu.y.qq.com/longpolling/api/v1/subscribe"))
        assertEquals("1", result.credential.cookieValues()["loginType"])
        assertEquals("3", result.credential.cookieValues()[QQ_LOGIN_METHOD_KEY])
    }

    @Test
    fun 取消登录和授权失败均返回失败并释放推送连接() {
        listOf("canceled", "loginFailed").forEach { eventType ->
            var closed = false
            val client = QqAndroidQrClient(
                openPushSession = {
                    object : QqAndroidQrPushSession {
                        override fun pollPublish(timeoutMs: Long) = Mqtt5Packet.Publish(
                            topic = "management.qrcode_login/qr-x",
                            qos = 0,
                            packetId = null,
                            userProperties = mapOf("type" to eventType),
                            payload = "{}".toByteArray(),
                        )
                        override fun close() { closed = true }
                    }
                },
                diagnostic = {},
            )
            val result = client.checkQrCode(PlatformQrChallenge(MusicSource.QQ, key = "qr-x", deviceId = "dev"))
            assertEquals(PlatformQrLoginStatus.FAILED, result.status)
            assertTrue(closed)
        }
    }

    @Test
    fun 换票触发安全验证时保留原有安全验证流() {
        val client = QqAndroidQrClient(
            postJson = { _, _, cookie, _, _ ->
                assertEquals("verify=seed", cookie)
                jsonResp("""{"code":0,"qrLogin":{"code":20276,"data":{"securityURL":"https://y.qq.com/m/client/safety_captcha/index.html"}}}""")
            },
            diagnostic = {},
        )
        val error = runCatching {
            client.exchangeLogin("123456", "qr-1", "tok", "dev", "verify=seed")
        }.exceptionOrNull()
        assertTrue(error is PlatformSecurityVerificationRequired)
        assertFalse((error as PlatformSecurityVerificationRequired).challenge.url.isBlank())
    }

    private fun buildPublishPacket(topic: String, props: Map<String, String>, payload: String): ByteArray {
        val propBytes = ByteArrayOutputStream().apply {
            for ((k, v) in props) {
                write(0x26)
                writeUtf8(k)
                writeUtf8(v)
            }
        }.toByteArray()
        val body = ByteArrayOutputStream().apply {
            writeUtf8(topic)
            writeVarInt(propBytes.size)
            write(propBytes)
            write(payload.toByteArray(StandardCharsets.UTF_8))
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write(0x30)
            writeVarInt(body.size)
            write(body)
        }.toByteArray()
    }

    private fun ByteArrayOutputStream.writeUtf8(value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        write((bytes.size ushr 8) and 0xFF)
        write(bytes.size and 0xFF)
        write(bytes)
    }

    private fun ByteArrayOutputStream.writeVarInt(input: Int) {
        var value = input
        do {
            var encoded = value and 0x7F
            value = value ushr 7
            if (value > 0) encoded = encoded or 0x80
            write(encoded)
        } while (value > 0)
    }
}
