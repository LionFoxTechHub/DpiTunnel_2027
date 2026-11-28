package com.example.tunnel.nativecore

import com.example.model.HttpConnectFlowStage
import com.example.model.HttpConnectFlowState
import com.example.model.TunnelProfile
import com.example.tunnel.SocketProtector
import com.example.tunnel.payload.PayloadBuilder
import com.example.tunnel.transport.TlsTransport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class GatewayTimeouts(
    val clientHandshakeMillis: Int = 15_000,
    val upstreamConnectMillis: Int = 8_000,
    val upstreamResponseMillis: Int = 15_000,
    val relayJoinMillis: Long = 60_000
)

class HttpConnectRejectedException(val statusCode: Int) :
    IOException("HTTP proxy rejected CONNECT with status $statusCode")

/** Local SOCKS5-to-HTTP-CONNECT adapter. Each CONNECT flow gets its own protected upstream socket. */
class HttpConnectSocksGateway(
    private val profile: TunnelProfile,
    private val protector: SocketProtector,
    private val timeouts: GatewayTimeouts = GatewayTimeouts()
) : AutoCloseable {
    private val executor = Executors.newCachedThreadPool()
    private val activeSockets = Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())
    private val closed = AtomicBoolean(false)
    private val acceptedConnects = AtomicInteger()
    private val nextFlowId = AtomicLong()
    private val flowLock = Any()
    private val mutableFlows = MutableStateFlow<List<HttpConnectFlowState>>(emptyList())
    val flows: StateFlow<List<HttpConnectFlowState>> = mutableFlows.asStateFlow()
    @Volatile private var listener: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null
    val port: Int
        get() = listener?.localPort ?: error("Gateway has not started")

    val isRunning: Boolean
        get() = !closed.get() && listener?.isClosed == false && acceptThread?.isAlive == true

    val acceptedConnectCount: Int
        get() = acceptedConnects.get()

    @Synchronized
    fun start(): Int {
        check(!closed.get()) { "Gateway cannot be restarted after close" }
        check(listener == null) { "Gateway is already started" }
        require(profile.protocol.name == "HTTP") { "HTTP CONNECT gateway requires an HTTP profile" }
        require(profile.serverHost.isNotBlank()) { "HTTP proxy host is required" }
        require(profile.serverPort in 1..65535) { "HTTP proxy port is invalid" }
        val template = profile.dpiTweak.httpPayload
        PayloadBuilder.validateHttpConnectPayload(template).also {
            require(it.isValid) { it.issues.joinToString("; ") }
        }
        val server = ServerSocket()
        server.reuseAddress = false
        server.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 64)
        listener = server
        acceptThread = Thread({ acceptLoop(server) }, "dpi-http-socks-accept").apply {
            isDaemon = true
            start()
        }
        return server.localPort
    }

    private fun acceptLoop(server: ServerSocket) {
        while (!closed.get()) {
            try {
                val client = server.accept()
                activeSockets += client
                executor.execute { handleClient(client) }
            } catch (_: IOException) {
                if (!closed.get()) close()
                return
            }
        }
    }

    private fun handleClient(client: Socket) {
        var upstream: Socket? = null
        val flowId = "flow-${nextFlowId.incrementAndGet()}"
        updateFlow(flowId) { it.copy(stage = HttpConnectFlowStage.SOCKS5_NEGOTIATION_STARTED) }
        activeSockets += client
        try {
            client.soTimeout = timeouts.clientHandshakeMillis
            val clientInput = BufferedInputStream(client.getInputStream())
            val clientOutput = BufferedOutputStream(client.getOutputStream())
            if (!negotiateNoAuth(clientInput, clientOutput)) return
            updateFlow(flowId) { it.copy(socksNegotiationSucceeded = true) }
            val request = readConnectRequest(clientInput)
            if (request == null) {
                updateFlow(flowId) { it.copy(stage = HttpConnectFlowStage.FAILED, error = "Unsupported SOCKS5 command") }
                writeSocksReply(clientOutput, SOCKS_COMMAND_NOT_SUPPORTED)
                return
            }
            updateFlow(flowId) {
                it.copy(
                    destination = "${request.host}:${request.port}",
                    stage = HttpConnectFlowStage.SOCKS5_CONNECT_PARSED,
                    socksConnectParsed = true
                )
            }
            updateFlow(flowId) { it.copy(upstreamSocketProtected = false) }
            upstream = openHttpTunnel(request.host, request.port)
            updateFlow(flowId) { it.copy(upstreamSocketProtected = true) }
            updateFlow(flowId) {
                it.copy(stage = HttpConnectFlowStage.HTTP_CONNECT_SENT, httpConnectSent = true)
            }
            activeSockets += upstream
            val response = BufferedInputStream(upstream.getInputStream())
            val status = readHttpStatus(response)
            updateFlow(flowId) {
                it.copy(
                    stage = HttpConnectFlowStage.HTTP_RESPONSE_RECEIVED,
                    httpStatusCode = status,
                    accepted = status in 200..299,
                    httpResponseReceived = true
                )
            }
            if (status !in 200..299) {
                updateFlow(flowId) {
                    it.copy(stage = HttpConnectFlowStage.REJECTED, error = "HTTP proxy rejected CONNECT with status $status")
                }
                writeSocksReply(clientOutput, SOCKS_GENERAL_FAILURE)
                return
            }

            acceptedConnects.incrementAndGet()
            updateFlow(flowId) {
                it.copy(stage = HttpConnectFlowStage.ACCEPTED, socksConnectAccepted = true)
            }
            writeSocksReply(clientOutput, SOCKS_SUCCESS)
            client.soTimeout = 0
            upstream.soTimeout = 0
            relay(flowId, client, upstream, clientInput, clientOutput, response)
        } catch (failure: Exception) {
            updateFlow(flowId) {
                if (failure is EOFException && it.stage == HttpConnectFlowStage.SOCKS5_NEGOTIATION_STARTED) {
                    it.copy(stage = HttpConnectFlowStage.CLOSED, closed = true)
                } else if (it.stage == HttpConnectFlowStage.CLOSED || it.stage == HttpConnectFlowStage.REJECTED) it
                else it.copy(stage = HttpConnectFlowStage.FAILED, error = failure.message ?: failure.javaClass.simpleName)
            }
            runCatching { writeSocksReply(BufferedOutputStream(client.getOutputStream()), SOCKS_GENERAL_FAILURE) }
        } finally {
            runCatching { upstream?.close() }
            runCatching {
                client.setSoLinger(true, 1)
                client.close()
            }
            activeSockets.remove(client)
            upstream?.let { activeSockets.remove(it) }
            updateFlow(flowId) {
                if (it.stage == HttpConnectFlowStage.FAILED || it.stage == HttpConnectFlowStage.REJECTED) {
                    it.copy(closed = true)
                } else {
                    it.copy(stage = HttpConnectFlowStage.CLOSED, closed = true)
                }
            }
        }
    }

    private fun negotiateNoAuth(input: BufferedInputStream, output: BufferedOutputStream): Boolean {
        if (input.read() != 5) return false
        val methodCount = input.read()
        if (methodCount !in 1..255) return false
        val methods = readExact(input, methodCount)
        if (methods.none { (it.toInt() and 0xff) == 0 }) {
            output.write(byteArrayOf(5, 0xff.toByte()))
            output.flush()
            return false
        }
        output.write(byteArrayOf(5, 0))
        output.flush()
        return true
    }

    private fun readConnectRequest(input: BufferedInputStream): Destination? {
        val version = input.read()
        val command = input.read()
        val reserved = input.read()
        val addressType = input.read()
        if (version != 5 || reserved != 0 || command != 1) return null
        val host = when (addressType) {
            1 -> InetAddress.getByAddress(readExact(input, 4)).hostAddress
            3 -> {
                val length = input.read()
                if (length !in 1..255) throw IOException("Invalid SOCKS domain length")
                String(readExact(input, length), StandardCharsets.UTF_8).also {
                    require(it.isNotBlank() && it.none(Char::isWhitespace)) { "Invalid SOCKS domain" }
                }
            }
            4 -> InetAddress.getByAddress(readExact(input, 16)).hostAddress
            else -> throw IOException("Unsupported SOCKS address type")
        }
        val portBytes = readExact(input, 2)
        val port = ((portBytes[0].toInt() and 0xff) shl 8) or (portBytes[1].toInt() and 0xff)
        if (port !in 1..65535) throw IOException("Invalid destination port")
        return Destination(host, port)
    }

    private fun openHttpTunnel(destinationHost: String, destinationPort: Int): Socket {
        val raw = Socket()
        if (!protector.protect(raw)) {
            raw.close()
            throw IOException("Could not protect outbound proxy socket")
        }
        raw.connect(
            InetSocketAddress(profile.serverHost, profile.serverPort),
            timeouts.upstreamConnectMillis
        )
        raw.soTimeout = timeouts.upstreamResponseMillis

        var socket: Socket = raw
        val tweak = profile.dpiTweak
        if (profile.serverPort == 443) {
            val sni = tweak.sniHost.ifBlank { profile.serverHost }
            socket = TlsTransport.upgradeToTls(
                underlyingSocket = raw,
                remoteHost = profile.serverHost,
                remotePort = profile.serverPort,
                config = TlsTransport.TlsConfig(sniHost = sni)
            )
        }

        val credentials = profile.uuidOrPassword.split(':', limit = 2)
        val evaluatedPayload = PayloadBuilder.buildPayload(
            template = tweak.httpPayload,
            targetHost = destinationHost,
            targetPort = destinationPort,
            bugHost = tweak.sniHost.takeIf { it.isNotBlank() && it != destinationHost },
            userAgent = tweak.customUserAgent,
            protocol = "HTTP/1.1",
            proxyUsername = credentials.getOrNull(0)?.takeIf { credentials.size == 2 && it.isNotEmpty() },
            proxyPassword = credentials.getOrNull(1)
        )
        val segments = PayloadBuilder.getPayloadSegments(evaluatedPayload)
        val output = BufferedOutputStream(socket.getOutputStream())
        for (segment in segments) {
            output.write(segment)
            output.flush()
        }
        return socket
    }

    private fun readHttpStatus(input: BufferedInputStream): Int {
        val header = StringBuilder()
        var matched = 0
        val marker = intArrayOf(13, 10, 13, 10)
        while (header.length < MAX_HTTP_HEADER_BYTES) {
            val value = input.read()
            if (value < 0) throw EOFException("HTTP proxy closed before replying")
            header.append(value.toChar())
            matched = if (value == marker[matched]) matched + 1 else if (value == 13) 1 else 0
            if (matched == marker.size) {
                val parts = header.toString()
                    .substringBefore("\r\n")
                    .trim()
                    .split(Regex("\\s+"), limit = 3)
                val status = parts.getOrNull(1)?.toIntOrNull()
                if (parts.firstOrNull() !in setOf("HTTP/1.0", "HTTP/1.1") ||
                    status == null ||
                    status !in 100..599
                ) {
                    throw IOException("Malformed HTTP proxy status line")
                }
                return status
            }
        }
        throw IOException("HTTP proxy response headers exceed limit")
    }

    private fun relay(
        flowId: String,
        client: Socket,
        upstream: Socket,
        clientInput: BufferedInputStream,
        clientOutput: BufferedOutputStream,
        upstreamInput: BufferedInputStream
    ) {
        val uploadedBytes = AtomicLong(0L)
        val downloadedBytes = AtomicLong(0L)
        val clientHelloInspector = TlsClientHelloInspector()

        val reverse = executor.submit {
            copyStream(upstreamInput, clientOutput) { _, bytes ->
                val count = downloadedBytes.addAndGet(bytes.toLong())
                updateFlow(flowId) {
                    val uploaded = uploadedBytes.get()
                    it.copy(
                        downloadedBytes = count,
                        stage = if (uploaded > 0L) HttpConnectFlowStage.BIDIRECTIONAL_DATA else it.stage,
                        bidirectionalDataObserved = it.bidirectionalDataObserved || uploaded > 0L
                    )
                }
            }
            client.shutdownOutput()
        }
        try {
            val upstreamOutput = BufferedOutputStream(upstream.getOutputStream())
            copyStream(clientInput, upstreamOutput) { buffer, bytes ->
                val count = uploadedBytes.addAndGet(bytes.toLong())
                updateFlow(flowId) {
                    val downloaded = downloadedBytes.get()
                    it.copy(
                        uploadedBytes = count,
                        stage = if (downloaded > 0L) HttpConnectFlowStage.BIDIRECTIONAL_DATA else it.stage,
                        bidirectionalDataObserved = it.bidirectionalDataObserved || downloaded > 0L
                    )
                }
                clientHelloInspector.offer(buffer, bytes)?.let { hello ->
                    updateFlow(flowId) {
                        it.copy(
                            tlsClientHelloParsed = hello.parsed,
                            tlsSniHost = hello.serverName
                        )
                    }
                }
            }
            upstream.shutdownOutput()
        } finally {
            try {
                reverse.get(timeouts.relayJoinMillis, TimeUnit.MILLISECONDS)
            } catch (failure: Exception) {
                updateFlow(flowId) {
                    if (it.closed) it
                    else it.copy(error = failure.message ?: failure.javaClass.simpleName)
                }
            }
        }
    }

    fun checkSocksHandshake(): Boolean {
        val serverPort = listener?.localPort ?: return false
        return try {
            Socket().use { socket ->
                socket.soTimeout = timeouts.clientHandshakeMillis
                socket.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), serverPort), 1_000)
                socket.getOutputStream().write(byteArrayOf(5, 1, 0))
                socket.getOutputStream().flush()
                val response = ByteArray(2)
                var offset = 0
                while (offset < response.size) {
                    val count = socket.getInputStream().read(response, offset, response.size - offset)
                    if (count < 0) return false
                    offset += count
                }
                response[0] == 5.toByte() && response[1] == 0.toByte()
            }
        } catch (_: IOException) {
            false
        }
    }

    private fun updateFlow(id: String, transform: (HttpConnectFlowState) -> HttpConnectFlowState) {
        synchronized(flowLock) {
            val current = mutableFlows.value
            val existing = current.firstOrNull { it.id == id } ?: HttpConnectFlowState(id = id)
            mutableFlows.value = if (current.any { it.id == id }) {
                current.map { if (it.id == id) transform(existing) else it }
            } else {
                val updated = current + transform(existing)
                if (updated.size <= MAX_RECORDED_FLOWS) updated
                else {
                    val oldestClosed = updated.indexOfFirst { it.closed && it.id != id }
                    if (oldestClosed >= 0) updated.filterIndexed { index, _ -> index != oldestClosed }
                    else updated
                }
            }
        }
    }

    private fun copyStream(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        onBytes: (ByteArray, Int) -> Unit
    ) {
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return
            if (count == 0) continue
            output.write(buffer, 0, count)
            output.flush()
            onBytes(buffer, count)
        }
    }

    private fun readExact(input: BufferedInputStream, length: Int): ByteArray {
        val bytes = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val count = input.read(bytes, offset, length - offset)
            if (count < 0) throw EOFException("Incomplete SOCKS5 request")
            offset += count
        }
        return bytes
    }

    private fun writeSocksReply(output: BufferedOutputStream, status: Int) {
        output.write(byteArrayOf(5, status.toByte(), 0, 1, 127, 0, 0, 1, 0, 0))
        output.flush()
    }

    @Synchronized
    override fun close() {
        val firstClose = closed.compareAndSet(false, true)
        var failure: Exception? = null
        if (firstClose) {
            try {
                listener?.close()
            } catch (closeFailure: Exception) {
                failure = closeFailure
            }
        }
        activeSockets.toList().forEach { socket ->
            try {
                socket.close()
            } catch (closeFailure: Exception) {
                if (failure == null) failure = closeFailure else failure.addSuppressed(closeFailure)
            }
        }
        executor.shutdownNow()
        val terminated = try {
            executor.awaitTermination(2, TimeUnit.SECONDS)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            if (failure == null) failure = interrupted else failure.addSuppressed(interrupted)
            false
        }
        val accept = acceptThread
        if (accept != null && accept !== Thread.currentThread()) {
            try {
                accept.join(2_000)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                if (failure == null) failure = interrupted else failure.addSuppressed(interrupted)
            }
        }
        val acceptStopped = accept == null || accept === Thread.currentThread() || !accept.isAlive
        if (terminated && acceptStopped) {
            listener = null
            acceptThread = null
        } else if (failure == null) {
            failure = IllegalStateException("Gateway worker threads did not terminate")
        }
        failure?.let { throw IllegalStateException("HTTP CONNECT gateway shutdown failed", it) }
    }

    private data class Destination(val host: String, val port: Int)

    companion object {
        private const val MAX_HTTP_HEADER_BYTES = 32 * 1024
        private const val MAX_RECORDED_FLOWS = 100
        private const val SOCKS_SUCCESS = 0
        private const val SOCKS_GENERAL_FAILURE = 1
        private const val SOCKS_COMMAND_NOT_SUPPORTED = 7
    }
}
