package com.dashboard.app.dashboard_app.service

import android.util.Base64
import com.dashboard.app.dashboard_app.model.ConvoyWireCodec
import com.dashboard.app.dashboard_app.model.KonvoiConnStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArraySet
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.math.min

data class MqttBrokerEndpoint(
    val url: String,
    val label: String,
    val host: String,
    val port: Int,
    val path: String,
    val isTls: Boolean,
    val isWebSocket: Boolean
)

sealed interface DecodedMqttPacket {
    data class ConnAck(val returnCode: Int) : DecodedMqttPacket
    data class Publish(val topic: String, val payload: ByteArray, val dup: Boolean, val retained: Boolean) : DecodedMqttPacket
    data class SubAck(val packetId: Int) : DecodedMqttPacket
    data class UnsubAck(val packetId: Int) : DecodedMqttPacket
    data object PingResp : DecodedMqttPacket
    data class Other(val type: Int) : DecodedMqttPacket
}

data class WsFrame(val fin: Boolean, val opcode: Int, val payload: ByteArray)

object MqttEndpointParser {
    val DEFAULT_BROKERS = listOf(
        MqttBrokerEndpoint(
            url = "wss://broker.emqx.io:8084/mqtt",
            label = "EMQX",
            host = "broker.emqx.io",
            port = 8084,
            path = "/mqtt",
            isTls = true,
            isWebSocket = true
        ),
        MqttBrokerEndpoint(
            url = "wss://broker.hivemq.com:8884/mqtt",
            label = "HiveMQ",
            host = "broker.hivemq.com",
            port = 8884,
            path = "/mqtt",
            isTls = true,
            isWebSocket = true
        )
    )

    fun parse(rawUrl: String, labelOverride: String? = null): MqttBrokerEndpoint? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        val isWs = scheme == "wss" || scheme == "ws"
        val isTls = scheme == "wss" || scheme == "ssl" || scheme == "mqtts" || scheme == "tls"
        val defaultPort = when (scheme) {
            "wss" -> 443
            "ws" -> 80
            "ssl", "mqtts", "tls" -> 8883
            "tcp", "mqtt" -> 1883
            else -> return null
        }
        val port = if (uri.port > 0) uri.port else defaultPort
        val rawPath = uri.rawPath?.takeIf { it.isNotBlank() } ?: "/mqtt"
        val path = if (uri.rawQuery.isNullOrBlank()) rawPath else "$rawPath?${uri.rawQuery}"
        val label = labelOverride?.takeIf { it.isNotBlank() } ?: when {
            host.contains("emqx", ignoreCase = true) -> "EMQX"
            host.contains("hivemq", ignoreCase = true) -> "HiveMQ"
            else -> host
        }
        return MqttBrokerEndpoint(
            url = trimmed,
            label = label,
            host = host,
            port = port,
            path = path,
            isTls = isTls,
            isWebSocket = isWs
        )
    }

    fun buildBrokerChain(customBrokerUrl: String): List<MqttBrokerEndpoint> {
        val custom = parse(customBrokerUrl, labelOverride = "Custom EMQX")
        return if (custom != null) {
            listOf(custom) + DEFAULT_BROKERS.filterNot { it.host == custom.host && it.port == custom.port }
        } else {
            DEFAULT_BROKERS
        }
    }
}

object MqttPacketCodec {
    fun encodeUtf8(value: String): ByteArray {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val out = ByteArray(2 + bytes.size)
        out[0] = ((bytes.size shr 8) and 0xFF).toByte()
        out[1] = (bytes.size and 0xFF).toByte()
        bytes.copyInto(out, 2)
        return out
    }

    fun encodeRemainingLength(length: Int): ByteArray {
        val baos = ByteArrayOutputStream(4)
        var x = length
        do {
            var encodedByte = x % 128
            x /= 128
            if (x > 0) encodedByte = encodedByte or 128
            baos.write(encodedByte)
        } while (x > 0)
        return baos.toByteArray()
    }

    fun wrapPacket(fixedHeader: Int, body: ByteArray): ByteArray {
        val rem = encodeRemainingLength(body.size)
        val out = ByteArray(1 + rem.size + body.size)
        out[0] = fixedHeader.toByte()
        rem.copyInto(out, 1)
        body.copyInto(out, 1 + rem.size)
        return out
    }

    fun encodeConnect(
        clientId: String,
        keepAliveSec: Int = 30,
        username: String? = null,
        password: String? = null
    ): ByteArray {
        val cleanUser = username?.takeIf { it.isNotEmpty() }
        val cleanPass = password?.takeIf { it.isNotEmpty() && cleanUser != null }
        var connectFlags = 0x02 // clean session
        if (cleanUser != null) connectFlags = connectFlags or 0x80
        if (cleanPass != null) connectFlags = connectFlags or 0x40

        val body = ByteArrayOutputStream()
        body.write(encodeUtf8("MQTT"))
        body.write(0x04) // MQTT 3.1.1
        body.write(connectFlags)
        body.write((keepAliveSec shr 8) and 0xFF)
        body.write(keepAliveSec and 0xFF)
        body.write(encodeUtf8(clientId))
        if (cleanUser != null) body.write(encodeUtf8(cleanUser))
        if (cleanPass != null) body.write(encodeUtf8(cleanPass))
        return wrapPacket(0x10, body.toByteArray())
    }

    fun encodeSubscribe(packetId: Int, topic: String, qos: Int = 0): ByteArray {
        val body = ByteArrayOutputStream()
        body.write((packetId shr 8) and 0xFF)
        body.write(packetId and 0xFF)
        body.write(encodeUtf8(topic))
        body.write(qos and 0x03)
        return wrapPacket(0x82, body.toByteArray())
    }

    fun encodeUnsubscribe(packetId: Int, topic: String): ByteArray {
        val body = ByteArrayOutputStream()
        body.write((packetId shr 8) and 0xFF)
        body.write(packetId and 0xFF)
        body.write(encodeUtf8(topic))
        return wrapPacket(0xA2, body.toByteArray())
    }

    fun encodePublish(topic: String, payload: ByteArray, retained: Boolean = false): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(encodeUtf8(topic))
        body.write(payload)
        val header = if (retained) 0x31 else 0x30
        return wrapPacket(header, body.toByteArray())
    }

    fun encodePingReq(): ByteArray = byteArrayOf(0xC0.toByte(), 0x00)

    fun encodeDisconnect(): ByteArray = byteArrayOf(0xE0.toByte(), 0x00)

    fun tryDecodeNext(buffer: ByteArray, length: Int = buffer.size): Pair<DecodedMqttPacket, Int>? {
        if (length < 2) return null
        val header = buffer[0].toInt() and 0xFF
        val packetType = header ushr 4

        var multiplier = 1
        var remLen = 0
        var idx = 1
        while (true) {
            if (idx >= length || idx > 4) return null
            val b = buffer[idx].toInt() and 0xFF
            remLen += (b and 0x7F) * multiplier
            idx++
            if ((b and 0x80) == 0) break
            multiplier *= 128
        }
        val totalLen = idx + remLen
        if (length < totalLen) return null

        val packet = when (packetType) {
            2 -> { // CONNACK
                val rc = if (remLen >= 2) buffer[idx + 1].toInt() and 0xFF else 1
                DecodedMqttPacket.ConnAck(rc)
            }
            3 -> { // PUBLISH
                if (remLen < 2) return null
                val topicLen = ((buffer[idx].toInt() and 0xFF) shl 8) or (buffer[idx + 1].toInt() and 0xFF)
                var pos = idx + 2
                if (pos + topicLen > totalLen) return null
                val topic = String(buffer, pos, topicLen, Charsets.UTF_8)
                pos += topicLen
                val qos = (header ushr 1) and 0x03
                if (qos > 0) {
                    if (pos + 2 > totalLen) return null
                    pos += 2
                }
                val payload = buffer.copyOfRange(pos, totalLen)
                DecodedMqttPacket.Publish(
                    topic = topic,
                    payload = payload,
                    dup = (header and 0x08) != 0,
                    retained = (header and 0x01) != 0
                )
            }
            9 -> { // SUBACK
                val pid = if (remLen >= 2) ((buffer[idx].toInt() and 0xFF) shl 8) or (buffer[idx + 1].toInt() and 0xFF) else 0
                DecodedMqttPacket.SubAck(pid)
            }
            11 -> { // UNSUBACK
                val pid = if (remLen >= 2) ((buffer[idx].toInt() and 0xFF) shl 8) or (buffer[idx + 1].toInt() and 0xFF) else 0
                DecodedMqttPacket.UnsubAck(pid)
            }
            13 -> DecodedMqttPacket.PingResp
            else -> DecodedMqttPacket.Other(packetType)
        }
        return packet to totalLen
    }
}

object WebSocketFrameCodec {
    fun buildUpgradeRequest(host: String, port: Int, path: String, secKeyBase64: String): ByteArray {
        val hostHeader = if (port == 80 || port == 443) host else "$host:$port"
        val req = buildString {
            append("GET ").append(path).append(" HTTP/1.1\r\n")
            append("Host: ").append(hostHeader).append("\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Key: ").append(secKeyBase64).append("\r\n")
            append("Sec-WebSocket-Version: 13\r\n")
            append("Sec-WebSocket-Protocol: mqtt\r\n")
            append("User-Agent: DashboardApp-EV-Android\r\n")
            append("\r\n")
        }
        return req.toByteArray(Charsets.US_ASCII)
    }

    fun encodeClientFrame(opcode: Int, payload: ByteArray, maskKey: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(payload.size + 14)
        out.write(0x80 or (opcode and 0x0F))
        val len = payload.size
        when {
            len <= 125 -> out.write(0x80 or len)
            len <= 65_535 -> {
                out.write(0x80 or 126)
                out.write((len shr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0x80 or 127)
                val l = len.toLong()
                for (shift in 56 downTo 0 step 8) {
                    out.write(((l ushr shift) and 0xFFL).toInt())
                }
            }
        }
        out.write(maskKey, 0, 4)
        for (i in payload.indices) {
            out.write((payload[i].toInt() xor maskKey[i and 3].toInt()) and 0xFF)
        }
        return out.toByteArray()
    }

    fun readNextFrame(input: InputStream): WsFrame? {
        val b0 = input.read()
        if (b0 < 0) return null
        val b1 = input.read()
        if (b1 < 0) return null
        val fin = (b0 and 0x80) != 0
        val opcode = b0 and 0x0F
        val masked = (b1 and 0x80) != 0
        var len = (b1 and 0x7F).toLong()
        if (len == 126L) {
            val hi = input.read()
            val lo = input.read()
            if (hi < 0 || lo < 0) return null
            len = ((hi shl 8) or lo).toLong()
        } else if (len == 127L) {
            var acc = 0L
            repeat(8) {
                val b = input.read()
                if (b < 0) return null
                acc = (acc shl 8) or b.toLong()
            }
            len = acc
        }
        if (len < 0L || len > 1_048_576L) {
            throw IOException("WS frame too large: $len")
        }
        val mask = if (masked) readExactBytes(input, 4) else null
        val payload = readExactBytes(input, len.toInt())
        if (mask != null) {
            for (i in payload.indices) {
                payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
            }
        }
        return WsFrame(fin = fin, opcode = opcode, payload = payload)
    }

    private fun readExactBytes(input: InputStream, size: Int): ByteArray {
        val out = ByteArray(size)
        var off = 0
        while (off < size) {
            val n = input.read(out, off, size - off)
            if (n < 0) throw EOFException("Unexpected EOF reading WS frame")
            off += n
        }
        return out
    }
}

class EmqxMqttClient(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    private val random = SecureRandom()
    private val writeMutex = Mutex()
    private val activeSubs = CopyOnWriteArraySet<String>()

    private var brokerChain: List<MqttBrokerEndpoint> = MqttEndpointParser.DEFAULT_BROKERS
    private var brokerIdx = 0
    private var clientId = ConvoyWireCodec.generateClientId()
    private var username: String = ""
    private var password: String = ""
    private var nextPacketId = 1

    private var wantActive = false
    private var runnerJob: Job? = null
    private var activeSocket: Socket? = null
    private var activeOutput: OutputStream? = null
    private var activeEndpoint: MqttBrokerEndpoint? = null

    private val _connStatus = MutableStateFlow(KonvoiConnStatus.IDLE)
    val connStatus: StateFlow<KonvoiConnStatus> = _connStatus.asStateFlow()

    private val _brokerLabel = MutableStateFlow("EMQX")
    val brokerLabel: StateFlow<String> = _brokerLabel.asStateFlow()

    var onMessage: ((topic: String, payload: String) -> Unit)? = null

    fun configure(
        clientId: String,
        customBrokerUrl: String = "",
        username: String = "",
        password: String = ""
    ) {
        val cleanId = clientId.trim().ifEmpty { this.clientId }
        val newChain = MqttEndpointParser.buildBrokerChain(customBrokerUrl)
        val changed = cleanId != this.clientId ||
            username != this.username ||
            password != this.password ||
            newChain.map { it.url } != this.brokerChain.map { it.url }

        this.clientId = cleanId
        this.username = username.trim()
        this.password = password
        this.brokerChain = newChain
        if (changed && wantActive) {
            brokerIdx = 0
            closeActiveSocket()
        }
    }

    fun isConnected(): Boolean = _connStatus.value == KonvoiConnStatus.CONNECTED

    fun start() {
        if (wantActive && runnerJob?.isActive == true) return
        wantActive = true
        brokerIdx = 0
        runnerJob?.cancel()
        runnerJob = scope.launch(Dispatchers.IO) {
            var backoffMs = 2_500L
            while (isActive && wantActive) {
                val ep = brokerChain[brokerIdx % brokerChain.size]
                _brokerLabel.value = ep.label
                _connStatus.value = if (backoffMs > 2_500L) KonvoiConnStatus.RECONNECTING else KonvoiConnStatus.CONNECTING

                val connectedOk = runCatching {
                    connectAndLoop(ep)
                }.getOrDefault(false)

                closeActiveSocket()
                if (!wantActive) break
                if (connectedOk) {
                    backoffMs = 2_500L
                } else {
                    brokerIdx = (brokerIdx + 1) % brokerChain.size
                    backoffMs = min(backoffMs * 2L, 20_000L)
                }
                _connStatus.value = KonvoiConnStatus.RECONNECTING
                delay(backoffMs)
            }
            _connStatus.value = KonvoiConnStatus.IDLE
        }
    }

    fun stop() {
        wantActive = false
        runnerJob?.cancel()
        runnerJob = null
        scope.launch(Dispatchers.IO) {
            runCatching {
                val out = activeOutput
                val ep = activeEndpoint
                if (out != null && ep != null) {
                    sendMqttRaw(out, ep, MqttPacketCodec.encodeDisconnect())
                }
            }
            closeActiveSocket()
            _connStatus.value = KonvoiConnStatus.IDLE
        }
    }

    fun subscribe(topic: String) {
        val t = topic.trim()
        if (t.isEmpty()) return
        val added = activeSubs.add(t)
        if (!added && !isConnected()) return
        if (isConnected()) {
            scope.launch(Dispatchers.IO) {
                val pid = nextPid()
                sendPacket(MqttPacketCodec.encodeSubscribe(pid, t))
            }
        }
    }

    fun unsubscribe(topic: String) {
        val t = topic.trim()
        if (t.isEmpty()) return
        activeSubs.remove(t)
        if (isConnected()) {
            scope.launch(Dispatchers.IO) {
                val pid = nextPid()
                sendPacket(MqttPacketCodec.encodeUnsubscribe(pid, t))
            }
        }
    }

    fun publish(topic: String, payload: String, retained: Boolean = false) {
        val t = topic.trim()
        if (t.isEmpty() || !isConnected()) return
        scope.launch(Dispatchers.IO) {
            sendPacket(MqttPacketCodec.encodePublish(t, payload.toByteArray(Charsets.UTF_8), retained))
        }
    }

    suspend fun publishImmediate(topic: String, payload: String, retained: Boolean = false) {
        val t = topic.trim()
        if (t.isEmpty() || !isConnected()) return
        sendPacket(MqttPacketCodec.encodePublish(t, payload.toByteArray(Charsets.UTF_8), retained))
    }

    @Synchronized
    private fun nextPid(): Int {
        nextPacketId = (nextPacketId % 65_534) + 1
        return nextPacketId
    }

    private suspend fun sendPacket(mqttBytes: ByteArray): Boolean {
        val out = activeOutput ?: return false
        val ep = activeEndpoint ?: return false
        return sendMqttRaw(out, ep, mqttBytes)
    }

    private suspend fun sendMqttRaw(out: OutputStream, ep: MqttBrokerEndpoint, mqttBytes: ByteArray): Boolean =
        writeMutex.withLock {
            runCatching {
                if (ep.isWebSocket) {
                    val mask = ByteArray(4).also { random.nextBytes(it) }
                    out.write(WebSocketFrameCodec.encodeClientFrame(0x02, mqttBytes, mask))
                } else {
                    out.write(mqttBytes)
                }
                out.flush()
                true
            }.getOrDefault(false)
        }

    private fun closeActiveSocket() {
        runCatching { activeSocket?.close() }
        activeSocket = null
        activeOutput = null
        activeEndpoint = null
    }

    private suspend fun connectAndLoop(ep: MqttBrokerEndpoint): Boolean {
        val rawSocket = Socket()
        rawSocket.connect(InetSocketAddress(ep.host, ep.port), 8_500)
        rawSocket.soTimeout = 45_000
        val socket: Socket = if (ep.isTls) {
            val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(
                rawSocket,
                ep.host,
                ep.port,
                true
            ) as SSLSocket
            ssl.startHandshake()
            ssl
        } else {
            rawSocket
        }

        val input = BufferedInputStream(socket.getInputStream())
        val output = socket.getOutputStream()

        if (ep.isWebSocket) {
            val secBytes = ByteArray(16).also { random.nextBytes(it) }
            val secKey = Base64.encodeToString(secBytes, Base64.NO_WRAP)
            output.write(WebSocketFrameCodec.buildUpgradeRequest(ep.host, ep.port, ep.path, secKey))
            output.flush()
            val statusLine = readHttpUpgradeHeaders(input)
            if (!statusLine.contains("101")) {
                runCatching { socket.close() }
                return false
            }
        }

        activeSocket = socket
        activeOutput = output
        activeEndpoint = ep

        val connectPkt = MqttPacketCodec.encodeConnect(
            clientId = clientId,
            keepAliveSec = 30,
            username = username.ifBlank { null },
            password = password.ifBlank { null }
        )
        if (!sendMqttRaw(output, ep, connectPkt)) return false

        val rxAccumulator = ByteArrayOutputStream()
        var pingJob: Job? = null
        var sawConnAck = false

        try {
            while (wantActive && !socket.isClosed) {
                val chunk: ByteArray? = if (ep.isWebSocket) {
                    val frame = WebSocketFrameCodec.readNextFrame(input) ?: break
                    when (frame.opcode) {
                        0x08 -> break // Close
                        0x09 -> { // Ping -> Pong
                            writeMutex.withLock {
                                val mask = ByteArray(4).also { random.nextBytes(it) }
                                runCatching {
                                    output.write(WebSocketFrameCodec.encodeClientFrame(0x0A, frame.payload, mask))
                                    output.flush()
                                }
                            }
                            null
                        }
                        0x0A -> null // Pong
                        0x00, 0x02, 0x01 -> frame.payload
                        else -> null
                    }
                } else {
                    val buf = ByteArray(4096)
                    val n = input.read(buf)
                    if (n < 0) break
                    buf.copyOf(n)
                }

                if (chunk == null || chunk.isEmpty()) continue
                rxAccumulator.write(chunk)

                while (true) {
                    val curBytes = rxAccumulator.toByteArray()
                    val decoded = MqttPacketCodec.tryDecodeNext(curBytes, curBytes.size) ?: break
                    val (pkt, consumed) = decoded
                    rxAccumulator.reset()
                    if (consumed < curBytes.size) {
                        rxAccumulator.write(curBytes, consumed, curBytes.size - consumed)
                    }

                    when (pkt) {
                        is DecodedMqttPacket.ConnAck -> {
                            if (pkt.returnCode != 0) {
                                _connStatus.value = KonvoiConnStatus.ERROR
                                return false
                            }
                            sawConnAck = true
                            _connStatus.value = KonvoiConnStatus.CONNECTED
                            activeSubs.forEach { sub ->
                                sendMqttRaw(output, ep, MqttPacketCodec.encodeSubscribe(nextPid(), sub))
                            }
                            pingJob?.cancel()
                            pingJob = scope.launch(Dispatchers.IO) {
                                while (isActive && wantActive && _connStatus.value == KonvoiConnStatus.CONNECTED) {
                                    delay(20_000L)
                                    val ok = sendMqttRaw(output, ep, MqttPacketCodec.encodePingReq())
                                    if (!ok) break
                                }
                            }
                        }
                        is DecodedMqttPacket.Publish -> {
                            val text = pkt.payload.toString(Charsets.UTF_8)
                            onMessage?.invoke(pkt.topic, text)
                        }
                        is DecodedMqttPacket.SubAck,
                        is DecodedMqttPacket.UnsubAck,
                        DecodedMqttPacket.PingResp,
                        is DecodedMqttPacket.Other -> Unit
                    }
                }
            }
        } catch (_: Exception) {
            if (!sawConnAck) _connStatus.value = KonvoiConnStatus.ERROR
        } finally {
            pingJob?.cancel()
        }
        return sawConnAck
    }

    private fun readHttpUpgradeHeaders(input: InputStream): String {
        val lineBuf = ByteArrayOutputStream(512)
        var lastFour = 0
        var firstLine = ""
        var count = 0
        while (count < 8192) {
            val b = input.read()
            if (b < 0) break
            count++
            lineBuf.write(b)
            lastFour = ((lastFour shl 8) or (b and 0xFF))
            if (firstLine.isEmpty() && (lastFour and 0xFFFF) == 0x0D0A) {
                firstLine = lineBuf.toString(Charsets.US_ASCII.name()).trim()
            }
            if (lastFour == 0x0D0A0D0A) break
        }
        return firstLine
    }
}
