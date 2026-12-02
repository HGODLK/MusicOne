package com.musicone.source.qq.internal

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** MQTT 5.0 解析结果（仅涵盖官方安卓扫码通道使用的报文）。 */
internal sealed interface Mqtt5Packet {
    data class ConnAck(val reasonCode: Int, val userProperties: Map<String, String>) : Mqtt5Packet
    data class SubAck(val packetId: Int, val reasonCodes: List<Int>, val userProperties: Map<String, String>) : Mqtt5Packet
    data class Publish(
        val topic: String,
        val qos: Int,
        val packetId: Int?,
        val userProperties: Map<String, String>,
        val payload: ByteArray,
    ) : Mqtt5Packet
    data object PingResp : Mqtt5Packet
    data class Disconnect(val reasonCode: Int, val serverReference: String = "") : Mqtt5Packet
    data class Other(val type: Int) : Mqtt5Packet
}

/** 构造 MQTT 5.0 CONNECT 报文，支持匿名 pass 认证与用户属性。 */
internal fun encodeMqtt5Connect(
    clientId: String,
    keepAliveSeconds: Int = 45,
    authMethod: String = "pass",
    userProperties: Map<String, String>,
): ByteArray {
    val props = ByteArrayOutputStream().apply {
        if (authMethod.isNotBlank()) {
            write(0x15)
            writeMqttUtf8(authMethod)
            write(0x16)
            writeUint16(0)
        }
        for ((key, value) in userProperties) {
            write(0x26)
            writeMqttUtf8(key)
            writeMqttUtf8(value)
        }
    }.toByteArray()
    val variableHeader = ByteArrayOutputStream().apply {
        writeMqttUtf8("MQTT")
        write(5) // MQTT 5.0
        write(0x02) // Clean Start
        writeUint16(keepAliveSeconds)
        writeMqttVarInt(props.size)
        write(props)
    }.toByteArray()
    val payload = ByteArrayOutputStream().apply {
        writeMqttUtf8(clientId)
    }.toByteArray()
    return wrapMqttPacket(0x10, variableHeader, payload)
}

/** 构造 MQTT 5.0 SUBSCRIBE 报文，附加授权与单播用户属性。 */
internal fun encodeMqtt5Subscribe(
    packetId: Int,
    topic: String,
    userProperties: Map<String, String>,
): ByteArray {
    val props = ByteArrayOutputStream().apply {
        for ((key, value) in userProperties) {
            write(0x26)
            writeMqttUtf8(key)
            writeMqttUtf8(value)
        }
    }.toByteArray()
    val variableHeader = ByteArrayOutputStream().apply {
        writeUint16(packetId)
        writeMqttVarInt(props.size)
        write(props)
    }.toByteArray()
    val payload = ByteArrayOutputStream().apply {
        writeMqttUtf8(topic)
        write(0x00) // QoS 0
    }.toByteArray()
    return wrapMqttPacket(0x82, variableHeader, payload)
}

internal fun encodeMqtt5PubAck(packetId: Int): ByteArray = byteArrayOf(
    0x40.toByte(),
    0x02.toByte(),
    ((packetId ushr 8) and 0xFF).toByte(),
    (packetId and 0xFF).toByte(),
)

internal fun encodeMqtt5PingReq(): ByteArray = byteArrayOf(0xC0.toByte(), 0x00.toByte())

internal fun encodeMqtt5Disconnect(): ByteArray = byteArrayOf(0xE0.toByte(), 0x00.toByte())

/** 解析单个完整 MQTT 5.0 报文。 */
internal fun decodeMqtt5Packet(bytes: ByteArray): Mqtt5Packet {
    if (bytes.size < 2) throw IOException("MQTT 报文长度不足")
    val header = bytes[0].toInt() and 0xFF
    val type = header ushr 4
    val flags = header and 0x0F
    val cursor = MqttCursor(bytes, 1)
    val remaining = cursor.readVarInt()
    val end = cursor.offset + remaining
    if (end > bytes.size) throw IOException("MQTT 报文截断")
    return when (type) {
        2 -> { // CONNACK
            cursor.readByte() // acknowledge flags
            val reason = cursor.readByte()
            val props = if (cursor.offset < end) cursor.readProperties().userProperties else emptyMap()
            Mqtt5Packet.ConnAck(reason, props)
        }
        9 -> { // SUBACK
            val packetId = cursor.readUint16()
            val props = if (cursor.offset < end) cursor.readProperties().userProperties else emptyMap()
            val reasons = mutableListOf<Int>()
            while (cursor.offset < end) reasons += cursor.readByte()
            Mqtt5Packet.SubAck(packetId, reasons, props)
        }
        3 -> { // PUBLISH
            val qos = (flags ushr 1) and 0x03
            val topic = cursor.readUtf8()
            val packetId = if (qos > 0) cursor.readUint16() else null
            val props = if (cursor.offset < end) cursor.readProperties().userProperties else emptyMap()
            val payload = bytes.copyOfRange(cursor.offset, end)
            Mqtt5Packet.Publish(topic, qos, packetId, props, payload)
        }
        13 -> Mqtt5Packet.PingResp
        14 -> { // DISCONNECT
            val reason = if (cursor.offset < end) cursor.readByte() else 0
            val props = if (cursor.offset < end) cursor.readProperties() else ParsedMqttProperties()
            Mqtt5Packet.Disconnect(reason, props.serverReference)
        }
        else -> Mqtt5Packet.Other(type)
    }
}

private data class ParsedMqttProperties(
    val userProperties: Map<String, String> = emptyMap(),
    val serverReference: String = "",
)

private class MqttCursor(private val data: ByteArray, var offset: Int = 0) {
    fun readByte(): Int {
        if (offset >= data.size) throw IOException("MQTT 报文读取越界")
        return data[offset++].toInt() and 0xFF
    }

    fun readUint16(): Int = (readByte() shl 8) or readByte()

    fun readUint32(): Long = ((readByte().toLong() shl 24) or
        (readByte().toLong() shl 16) or
        (readByte().toLong() shl 8) or
        readByte().toLong())

    fun readVarInt(): Int {
        var multiplier = 1
        var value = 0
        repeat(4) {
            val encoded = readByte()
            value += (encoded and 0x7F) * multiplier
            if ((encoded and 0x80) == 0) return value
            multiplier *= 128
        }
        throw IOException("MQTT 变长整数非法")
    }

    fun readUtf8(): String {
        val len = readUint16()
        if (offset + len > data.size) throw IOException("MQTT 字符串越界")
        val text = String(data, offset, len, StandardCharsets.UTF_8)
        offset += len
        return text
    }

    fun skipBinary() {
        val len = readUint16()
        if (offset + len > data.size) throw IOException("MQTT 二进制段越界")
        offset += len
    }

    fun readProperties(): ParsedMqttProperties {
        val len = readVarInt()
        val end = offset + len
        if (end > data.size) throw IOException("MQTT 属性段越界")
        val userProps = linkedMapOf<String, String>()
        var serverRef = ""
        while (offset < end) {
            when (val id = readByte()) {
                0x01, 0x17, 0x19, 0x22, 0x24, 0x25, 0x28, 0x29, 0x2A -> readByte()
                0x02, 0x11, 0x18, 0x27 -> readUint32()
                0x13, 0x21, 0x23 -> readUint16()
                0x0B -> readVarInt()
                0x03, 0x08, 0x12, 0x15, 0x1A, 0x1F -> readUtf8()
                0x1C -> serverRef = readUtf8()
                0x09, 0x16 -> skipBinary()
                0x26 -> {
                    val key = readUtf8()
                    val value = readUtf8()
                    userProps[key] = value
                }
                else -> {
                    // 未知属性无法安全判定长度，跳到属性段末尾避免影响负载读取
                    offset = end
                }
            }
        }
        return ParsedMqttProperties(userProps, serverRef)
    }
}

private fun wrapMqttPacket(fixedHeader: Int, variableHeader: ByteArray, payload: ByteArray): ByteArray =
    ByteArrayOutputStream().apply {
        write(fixedHeader)
        writeMqttVarInt(variableHeader.size + payload.size)
        write(variableHeader)
        write(payload)
    }.toByteArray()

private fun ByteArrayOutputStream.writeUint16(value: Int) {
    write((value ushr 8) and 0xFF)
    write(value and 0xFF)
}

private fun ByteArrayOutputStream.writeMqttUtf8(text: String) {
    val bytes = text.toByteArray(StandardCharsets.UTF_8)
    writeUint16(bytes.size)
    write(bytes)
}

private fun ByteArrayOutputStream.writeMqttVarInt(input: Int) {
    var value = input
    do {
        var encoded = value and 0x7F
        value = value ushr 7
        if (value > 0) encoded = encoded or 0x80
        write(encoded)
    } while (value > 0)
}

/** 独立零依赖 RFC 6455 Base64 编码，确保 Android 与纯 JVM 单测一致。 */
internal fun encodeWsBase64(bytes: ByteArray): String {
    val table = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    val out = StringBuilder(((bytes.size + 2) / 3) * 4)
    var i = 0
    while (i < bytes.size) {
        val b0 = bytes[i].toInt() and 0xFF
        val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else 0
        val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else 0
        val triple = (b0 shl 16) or (b1 shl 8) or b2
        out.append(table[(triple ushr 18) and 0x3F])
        out.append(table[(triple ushr 12) and 0x3F])
        out.append(if (i + 1 < bytes.size) table[(triple ushr 6) and 0x3F] else '=')
        out.append(if (i + 2 < bytes.size) table[triple and 0x3F] else '=')
        i += 3
    }
    return out.toString()
}

/** 官方安卓扫码实时推送会话接口（便于单测替换连接）。 */
internal interface QqAndroidQrPushSession : Closeable {
    /** 等待下一条业务推送，超时无事件返回 null。 */
    fun pollPublish(timeoutMs: Long): Mqtt5Packet.Publish?
}

/**
 * 轻量级 WSS + MQTT 5.0 实时推送客户端：连接 `wss://mu.y.qq.com/ws/handshake` 并订阅扫码主题。
 * 不引入额外第三方库，支持 keepalive 心跳、QoS 1 PUBACK 与 156/157 重定向。
 */
internal class QqAndroidQrSocket(
    private val qrcodeId: String,
    private val host: String = "mu.y.qq.com",
    private val port: Int = 443,
    private val basePath: String = "/ws/handshake",
    private val connectTimeoutMs: Int = 10_000,
    private val keepAliveSeconds: Int = 45,
) : QqAndroidQrPushSession {
    private val random = SecureRandom()
    @Volatile private var closed = false
    @Volatile private var socket: SSLSocket? = null
    private var input: BufferedInputStream? = null
    private var output: OutputStream? = null
    private var lastActivityMs = 0L

    fun connect() {
        connectWithPath(basePath, allowRedirect = true)
    }

    private fun connectWithPath(path: String, allowRedirect: Boolean) {
        if (closed) throw IOException("扫码推送连接已关闭")
        closeSocketOnly()
        val ssl = (SSLSocketFactory.getDefault().createSocket() as SSLSocket)
        ssl.connect(InetSocketAddress(host, port), connectTimeoutMs)
        ssl.soTimeout = connectTimeoutMs
        ssl.startHandshake()
        val bis = BufferedInputStream(ssl.inputStream)
        val out = ssl.outputStream
        socket = ssl
        input = bis
        output = out

        // 1. RFC 6455 WebSocket 握手升级
        val nonce = ByteArray(16).also(random::nextBytes)
        val handshake = buildString {
            append("GET ").append(path).append(" HTTP/1.1\r\n")
            append("Host: ").append(host).append("\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Key: ").append(encodeWsBase64(nonce)).append("\r\n")
            append("Sec-WebSocket-Version: 13\r\n")
            append("Sec-WebSocket-Protocol: mqtt\r\n")
            append("Origin: https://y.qq.com\r\n")
            append("User-Agent: ").append(QQ_ANDROID_USER_AGENT).append("\r\n\r\n")
        }
        out.write(handshake.toByteArray(StandardCharsets.US_ASCII))
        out.flush()
        val statusLine = readHttpHeaders(bis)
        if (!statusLine.contains(" 101 ")) throw IOException("WebSocket 升级失败：$statusLine")

        // 2. MQTT 5.0 CONNECT
        val clientId = "${System.currentTimeMillis()}${random.nextInt(10_000)}"
        val connectPacket = encodeMqtt5Connect(
            clientId = clientId,
            keepAliveSeconds = keepAliveSeconds,
            authMethod = "pass",
            userProperties = linkedMapOf(
                "tmeAppID" to "qqmusic",
                "business" to "management",
                "hashTag" to qrcodeId,
                "clientTag" to "management.user",
                "userID" to qrcodeId,
            ),
        )
        sendWsFrame(opcode = 0x2, payload = connectPacket)
        when (val ack = readMqttPacket(connectTimeoutMs)) {
            is Mqtt5Packet.ConnAck -> {
                if (ack.reasonCode != 0) throw IOException("MQTT 连接被拒绝（${ack.reasonCode}）")
            }
            is Mqtt5Packet.Disconnect -> {
                if (allowRedirect && (ack.reasonCode == 156 || ack.reasonCode == 157)) {
                    val nextPath = if (ack.serverReference.isNotBlank()) "$basePath/${ack.serverReference}" else basePath
                    connectWithPath(nextPath, allowRedirect = false)
                    return
                }
                throw IOException("MQTT 连接断开（${ack.reasonCode}）")
            }
            else -> throw IOException("MQTT 连接未收到 CONNACK")
        }

        // 3. MQTT 5.0 SUBSCRIBE
        val subscribePacket = encodeMqtt5Subscribe(
            packetId = 1,
            topic = "$QR_TOPIC_PREFIX$qrcodeId",
            userProperties = linkedMapOf(
                "authorization" to "tmelogin",
                "pubsub" to "unicast",
            ),
        )
        sendWsFrame(opcode = 0x2, payload = subscribePacket)
        val subAck = readMqttPacket(connectTimeoutMs)
        if (subAck !is Mqtt5Packet.SubAck || subAck.reasonCodes.firstOrNull()?.let { it in 0..2 } != true) {
            throw IOException("MQTT 扫码主题订阅失败")
        }
        lastActivityMs = System.currentTimeMillis()
    }

    override fun pollPublish(timeoutMs: Long): Mqtt5Packet.Publish? {
        if (closed) return null
        val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(500L)
        while (!closed) {
            val now = System.currentTimeMillis()
            val remaining = deadline - now
            if (remaining <= 0L) return null
            if (now - lastActivityMs >= (keepAliveSeconds - 10) * 1_000L) {
                sendWsFrame(opcode = 0x2, payload = encodeMqtt5PingReq())
                lastActivityMs = now
            }
            val readWindow = minOf(remaining, 15_000L).toInt().coerceAtLeast(200)
            val packet = try {
                readMqttPacket(readWindow)
            } catch (_: SocketTimeoutException) {
                continue
            }
            when (packet) {
                is Mqtt5Packet.Publish -> {
                    if (packet.qos == 1 && packet.packetId != null) {
                        runCatching { sendWsFrame(opcode = 0x2, payload = encodeMqtt5PubAck(packet.packetId)) }
                    }
                    return packet
                }
                is Mqtt5Packet.PingResp -> Unit
                is Mqtt5Packet.Disconnect -> {
                    if (packet.reasonCode == 156 || packet.reasonCode == 157) {
                        val nextPath = if (packet.serverReference.isNotBlank()) "$basePath/${packet.serverReference}" else basePath
                        connectWithPath(nextPath, allowRedirect = false)
                    } else {
                        throw IOException("扫码推送连接被服务端断开（${packet.reasonCode}）")
                    }
                }
                else -> Unit
            }
        }
        return null
    }

    override fun close() {
        closed = true
        runCatching {
            if (output != null) {
                sendWsFrame(opcode = 0x2, payload = encodeMqtt5Disconnect())
                sendWsFrame(opcode = 0x8, payload = ByteArray(0))
            }
        }
        closeSocketOnly()
    }

    private fun closeSocketOnly() {
        runCatching { socket?.close() }
        socket = null
        input = null
        output = null
    }

    private fun readMqttPacket(timeoutMs: Int): Mqtt5Packet {
        val current = socket ?: throw IOException("推送连接未建立")
        current.soTimeout = timeoutMs
        val bis = input ?: throw IOException("推送输入流未建立")
        while (!closed) {
            val frame = readWsMessage(bis)
            lastActivityMs = System.currentTimeMillis()
            when (frame.opcode) {
                0x2, 0x1 -> return decodeMqtt5Packet(frame.payload)
                0x9 -> sendWsFrame(opcode = 0xA, payload = frame.payload) // Ping -> Pong
                0xA -> Unit // Pong
                0x8 -> throw EOFException("WebSocket 收到关闭帧")
            }
        }
        throw EOFException("扫码推送已关闭")
    }

    private fun sendWsFrame(opcode: Int, payload: ByteArray) {
        val out = output ?: throw IOException("推送输出流未建立")
        val mask = ByteArray(4).also(random::nextBytes)
        val header = ByteArrayOutputStream().apply {
            write(0x80 or (opcode and 0x0F))
            val len = payload.size
            when {
                len < 126 -> write(0x80 or len)
                len < 65_536 -> {
                    write(0x80 or 126)
                    write((len ushr 8) and 0xFF)
                    write(len and 0xFF)
                }
                else -> {
                    write(0x80 or 127)
                    val longLen = len.toLong()
                    for (shift in 56 downTo 0 step 8) write(((longLen ushr shift) and 0xFF).toInt())
                }
            }
            write(mask)
        }.toByteArray()
        val masked = ByteArray(payload.size) { index ->
            (payload[index].toInt() xor mask[index and 3].toInt()).toByte()
        }
        synchronized(out) {
            out.write(header)
            out.write(masked)
            out.flush()
        }
    }

    private data class WsMessage(val opcode: Int, val payload: ByteArray)

    private fun readWsMessage(bis: InputStream): WsMessage {
        var messageOpcode = -1
        val assembled = ByteArrayOutputStream()
        while (true) {
            val b0 = readRequiredByte(bis)
            val b1 = readRequiredByte(bis)
            val fin = (b0 and 0x80) != 0
            val opcode = b0 and 0x0F
            val masked = (b1 and 0x80) != 0
            var length = (b1 and 0x7F).toLong()
            if (length == 126L) {
                length = ((readRequiredByte(bis) shl 8) or readRequiredByte(bis)).toLong()
            } else if (length == 127L) {
                length = 0L
                repeat(8) { length = (length shl 8) or readRequiredByte(bis).toLong() }
            }
            if (length < 0L || length > MAX_WS_FRAME_BYTES) throw IOException("WebSocket 帧超出限制：$length")
            val maskKey = if (masked) readFully(bis, 4) else null
            val chunk = readFully(bis, length.toInt())
            if (maskKey != null) {
                for (i in chunk.indices) chunk[i] = (chunk[i].toInt() xor maskKey[i and 3].toInt()).toByte()
            }
            // 控制帧可插在分片消息中间，直接返回处理
            if (opcode >= 0x8) return WsMessage(opcode, chunk)
            if (opcode != 0x0) messageOpcode = opcode
            assembled.write(chunk)
            if (fin) return WsMessage(if (messageOpcode >= 0) messageOpcode else opcode, assembled.toByteArray())
        }
    }

    private fun readHttpHeaders(bis: InputStream): String {
        val buffer = ByteArrayOutputStream()
        var matched = 0
        while (buffer.size() < 8_192) {
            val value = bis.read()
            if (value < 0) throw EOFException("WebSocket 握手响应提前结束")
            buffer.write(value)
            matched = when {
                (matched == 0 || matched == 2) && value == '\r'.code -> matched + 1
                (matched == 1 || matched == 3) && value == '\n'.code -> matched + 1
                value == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) break
        }
        val text = buffer.toByteArray().toString(StandardCharsets.ISO_8859_1)
        return text.substringBefore("\r\n")
    }

    private fun readRequiredByte(bis: InputStream): Int {
        val value = bis.read()
        if (value < 0) throw EOFException("WebSocket 连接已关闭")
        return value
    }

    private fun readFully(bis: InputStream, size: Int): ByteArray {
        val result = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val count = bis.read(result, offset, size - offset)
            if (count < 0) throw EOFException("WebSocket 帧数据提前结束")
            offset += count
        }
        return result
    }

    companion object {
        const val QR_TOPIC_PREFIX = "management.qrcode_login/"
        private const val MAX_WS_FRAME_BYTES = 1024L * 1024L
    }
}
