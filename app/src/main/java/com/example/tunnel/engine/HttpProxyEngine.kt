package com.example.tunnel.engine

import android.os.ParcelFileDescriptor
import com.example.model.HttpConnectFlowState
import com.example.model.TunnelProfile
import com.example.model.TunnelProtocol
import com.example.tunnel.EngineConfig
import com.example.tunnel.EngineState
import com.example.tunnel.HealthCheckResult
import com.example.tunnel.HttpConnectFlowProvider
import com.example.tunnel.HttpDataPathTestRequest
import com.example.tunnel.HttpDataPathTestResult
import com.example.tunnel.HttpDataPathVerifier
import com.example.tunnel.SocketProtector
import com.example.tunnel.TrafficMeter
import com.example.tunnel.TrafficMonitor
import com.example.tunnel.TunnelEngine
import com.example.tunnel.nativecore.HevTunBridge
import com.example.tunnel.nativecore.HttpConnectSocksGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.cert.X509Certificate
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

interface HttpProxyGatewayRuntime {
    val isRunning: Boolean
    val flows: StateFlow<List<HttpConnectFlowState>>
    fun start(): Int
    fun checkSocksHandshake(): Boolean
    fun close()
}

interface HttpProxyHevRuntime {
    suspend fun start(tunFd: ParcelFileDescriptor, mtu: Int, socksPort: Int): Result<Unit>
    suspend fun stop(): Result<Unit>
    suspend fun isRunning(): Boolean
    suspend fun stats(): LongArray?
}

/** Bridges HEV TUN-to-SOCKS with one protected HTTP CONNECT socket per TCP flow. */
class HttpProxyEngine(
    private val gatewayFactory: (TunnelProfile, SocketProtector) -> HttpProxyGatewayRuntime =
        { profile, protector ->
            val gateway = HttpConnectSocksGateway(profile, protector)
            object : HttpProxyGatewayRuntime {
                override val isRunning: Boolean get() = gateway.isRunning
                override val flows get() = gateway.flows
                override fun start(): Int = gateway.start()
                override fun checkSocksHandshake(): Boolean = gateway.checkSocksHandshake()
                override fun close() = gateway.close()
            }
        },
    private val hevFactory: (File) -> HttpProxyHevRuntime = { directory ->
        val bridge = HevTunBridge(directory)
        object : HttpProxyHevRuntime {
            override suspend fun start(
                tunFd: ParcelFileDescriptor,
                mtu: Int,
                socksPort: Int
            ): Result<Unit> = bridge.start(tunFd, mtu, socksPort)

            override suspend fun stop(): Result<Unit> = bridge.stop()
            override suspend fun isRunning(): Boolean = bridge.isRunning()
            override suspend fun stats(): LongArray? = bridge.stats()
        }
    },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val hevRuntimeDirectory: File =
        File(System.getProperty("java.io.tmpdir") ?: ".", "hev_runtime")
) : TunnelEngine, HttpConnectFlowProvider, HttpDataPathVerifier {
    override val supportedProtocols = listOf(TunnelProtocol.HTTP)
    private val mutableState = MutableStateFlow<EngineState>(EngineState.Idle)
    override val state: StateFlow<EngineState> = mutableState.asStateFlow()
    override val trafficMonitor = TrafficMonitor()
    override val trafficMeter = TrafficMeter()
    private val mutableFlows = MutableStateFlow<List<HttpConnectFlowState>>(emptyList())
    override val httpConnectFlows: StateFlow<List<HttpConnectFlowState>> = mutableFlows.asStateFlow()

    private var gateway: HttpProxyGatewayRuntime? = null
    private var bridge: HttpProxyHevRuntime? = null
    private var engineScope: CoroutineScope? = null
    private var remoteHost = ""
    private var remotePort = 0
    private val activeVerificationSockets =
        Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())

    override suspend fun start(config: EngineConfig, protector: SocketProtector): Result<Unit> =
        withContext(ioDispatcher) {
            stop()
            val profile = config.profile
            remoteHost = profile.serverHost.trim()
            remotePort = profile.serverPort
            if (remoteHost.isEmpty() || remotePort !in 1..65535) {
                val failure = IllegalArgumentException("Invalid HTTP proxy profile")
                mutableState.value = EngineState.Error(failure, failure.message.orEmpty())
                return@withContext Result.failure(failure)
            }

            trafficMonitor.reset()
            trafficMeter.reset()
            mutableFlows.value = emptyList()
            engineScope = CoroutineScope(ioDispatcher + SupervisorJob())
            try {
                mutableState.value = EngineState.Connecting("Starting SOCKS5-to-HTTP CONNECT gateway")
                val localGateway = gatewayFactory(profile, protector)
                gateway = localGateway
                engineScope?.launch {
                    localGateway.flows.collect { mutableFlows.value = it }
                }
                val socksPort = localGateway.start()
                if (!localGateway.isRunning) {
                    throw IllegalStateException("Local SOCKS5 gateway failed to accept connections")
                }

                mutableState.value = EngineState.Handshaking("Starting HEV native TUN-to-SOCKS worker")
                val nativeBridge = hevFactory(hevRuntimeDirectory)
                bridge = nativeBridge
                nativeBridge.start(config.tunFd, config.mtu, socksPort)
                    .exceptionOrNull()
                    ?.let { throw it }
                if (!nativeBridge.isRunning()) {
                    throw IllegalStateException("HEV worker terminated during startup")
                }

                mutableState.value = EngineState.Handshaking("HEV worker started; checking local SOCKS5 readiness")
                startStatsMonitor(nativeBridge)
                startRuntimeMonitor(nativeBridge, localGateway)
                Result.success(Unit)
            } catch (failure: CancellationException) {
                cleanupAfterStartupFailure(failure)
                throw failure
            } catch (failure: Throwable) {
                cleanupAfterStartupFailure(failure)
                Result.failure(failure)
            }
        }

    private fun startRuntimeMonitor(
        nativeBridge: HttpProxyHevRuntime,
        localGateway: HttpProxyGatewayRuntime
    ) {
        engineScope?.launch {
            while (isActive) {
                delay(1_000)
                if (!localGateway.isRunning || !nativeBridge.isRunning()) {
                    mutableState.value = EngineState.Error(
                        IllegalStateException("Global HEV worker or SOCKS5 listener stopped"),
                        "Global tunnel component stopped"
                    )
                    return@launch
                }
            }
        }
    }

    private fun startStatsMonitor(nativeBridge: HttpProxyHevRuntime) {
        engineScope?.launch {
            val initial = nativeBridge.stats()
            var previousTxBytes = initial?.getOrNull(1) ?: 0L
            var previousRxBytes = initial?.getOrNull(3) ?: 0L
            while (isActive) {
                delay(1_000)
                val stats = nativeBridge.stats() ?: continue
                if (stats.size != 4) continue
                // TProxyGetStats order: [tx_packets, tx_bytes, rx_packets, rx_bytes].
                val txBytes = stats[1]
                val rxBytes = stats[3]
                trafficMonitor.recordUpload(counterDelta(previousTxBytes, txBytes))
                trafficMonitor.recordDownload(counterDelta(previousRxBytes, rxBytes))
                previousTxBytes = txBytes
                previousRxBytes = rxBytes
            }
        }
    }

    private suspend fun cleanupAfterStartupFailure(startupFailure: Throwable) {
        mutableState.value = EngineState.Error(startupFailure, "HTTP tunnel startup failed")
        try {
            stop()
        } catch (cleanupFailure: Throwable) {
            if (cleanupFailure !== startupFailure) startupFailure.addSuppressed(cleanupFailure)
        }
    }

    override suspend fun stop(): Unit = withContext(ioDispatcher) {
        val nativeBridge = bridge
        val localGateway = gateway
        var failure: Throwable? = null
        var nativeStopped = nativeBridge == null
        var gatewayStopped = localGateway == null
        activeVerificationSockets.toList().forEach { socket ->
            try {
                socket.close()
            } catch (closeFailure: Throwable) {
                if (failure == null) failure = closeFailure else failure.addSuppressed(closeFailure)
            }
        }

        try {
            if (nativeBridge != null) {
                nativeBridge.stop().exceptionOrNull()?.let { throw it }
                nativeStopped = true
            }
        } catch (stopFailure: Throwable) {
            failure = stopFailure
        }

        if (nativeStopped) {
            bridge = null
            try {
                localGateway?.close()
                gatewayStopped = true
            } catch (closeFailure: Throwable) {
                if (failure == null) failure = closeFailure else failure.addSuppressed(closeFailure)
            }
            if (gatewayStopped) gateway = null
        }

        engineScope?.coroutineContext?.get(Job)?.cancelAndJoin()
        engineScope = null
        mutableFlows.value = emptyList()
        mutableState.value = failure?.let {
            EngineState.Error(it, "HTTP tunnel shutdown failed")
        } ?: EngineState.Disconnected
        failure?.let { throw it }
        Unit
    }

    override suspend fun checkHealth(): HealthCheckResult = withContext(ioDispatcher) {
        val nativeBridge = bridge
        val localGateway = gateway
        if (nativeBridge?.isRunning() != true || localGateway?.isRunning != true) {
            return@withContext HealthCheckResult(false, -1, "HEV worker or local SOCKS5 gateway is inactive")
        }

        if (!localGateway.checkSocksHandshake()) {
            return@withContext HealthCheckResult(false, -1, "Local SOCKS5 listener did not complete a readiness handshake")
        }
        if (!nativeBridge.isRunning()) {
            return@withContext HealthCheckResult(false, -1, "HEV worker terminated during readiness verification")
        }

        mutableState.value = EngineState.Connected(
            "$remoteHost:$remotePort (HEV and local SOCKS5 ready)",
            0L
        )
        HealthCheckResult(true, 0L, "VPN ready: HEV is running and the local SOCKS5 handshake succeeded; no destination flow required")
    }

    override suspend fun verifyDataPath(request: HttpDataPathTestRequest): Result<HttpDataPathTestResult> =
        withContext(ioDispatcher) {
            try {
                require(request.destinationIpv4.matches(Regex("""(?:\d{1,3}\.){3}\d{1,3}"""))) {
                    "Controlled data-path destination must be an IPv4 literal"
                }
                val destination = InetAddress.getByName(request.destinationIpv4)
                require(destination is Inet4Address && destination.hostAddress == request.destinationIpv4) {
                    "Controlled data-path destination is not a valid IPv4 address"
                }
                require(request.destinationPort in 1..65535) { "Destination port is invalid" }
                require(
                    request.tlsPeerHost.isNotBlank() && !request.tlsPeerHost.contains('\r') &&
                            !request.tlsPeerHost.contains('\n')
                ) { "TLS peer hostname is invalid" }
                require(
                    request.httpHostHeader.isNotBlank() && !request.httpHostHeader.contains('\r') &&
                            !request.httpHostHeader.contains('\n')
                ) { "HTTP Host header is invalid" }
                require(
                    request.requestPath.startsWith("/") && !request.requestPath.contains('\r') &&
                            !request.requestPath.contains('\n')
                ) { "HTTP request path is invalid" }
                require(request.expectedResponseBody.isNotEmpty()) { "Expected response body is required" }
                val nativeBridge = bridge ?: error("HEV is not started")
                val localGateway = gateway ?: error("SOCKS5 gateway is not started")
                check(nativeBridge.isRunning() && localGateway.isRunning) { "Global tunnel components are not ready" }

                val before = nativeBridge.stats()?.takeIf { it.size == 4 }
                    ?: error("HEV traffic counters are unavailable before the test flow")
                val priorFlowIds = localGateway.flows.value.mapTo(mutableSetOf()) { it.id }
                val rawSocket = Socket()
                var tlsSocket: SSLSocket? = null
                activeVerificationSockets += rawSocket
                var tlsSucceeded = false
                var rawConnected = false
                var tlsAttempted = false
                var certificateSubject: String? = null
                var certificateSans = emptyList<String>()
                var tlsFailure: String? = null
                var probeFailure: String? = null
                var httpStatus: Int? = null
                var responseBody: String? = null
                try {
                    rawSocket.soTimeout = 20_000
                    rawSocket.connect(
                        InetSocketAddress(destination, request.destinationPort),
                        10_000
                    )
                    rawConnected = true

                    val sslContext = SSLContext.getInstance("TLS")
                    sslContext.init(null, null, null)
                    tlsAttempted = true
                    tlsSocket = sslContext.socketFactory.createSocket(
                        rawSocket,
                        request.tlsPeerHost,
                        request.destinationPort,
                        true
                    ) as SSLSocket
                    activeVerificationSockets += tlsSocket
                    val sslParameters = tlsSocket.sslParameters
                    sslParameters.endpointIdentificationAlgorithm = "HTTPS"
                    sslParameters.serverNames =
                        request.sniHost?.let { listOf(SNIHostName(it)) } ?: emptyList()
                    tlsSocket.sslParameters = sslParameters
                    tlsSocket.soTimeout = 20_000
                    tlsSocket.startHandshake()

                    val leafCertificate = tlsSocket.session.peerCertificates
                        .filterIsInstance<X509Certificate>()
                        .firstOrNull()
                        ?: throw javax.net.ssl.SSLPeerUnverifiedException("TLS peer supplied no X.509 certificate")
                    tlsSucceeded = true
                    certificateSubject = leafCertificate.subjectX500Principal.name
                    certificateSans = leafCertificate.subjectAlternativeNames
                        ?.mapNotNull { san ->
                            val type = san.getOrNull(0)?.toString() ?: return@mapNotNull null
                            val value = san.getOrNull(1)?.toString() ?: return@mapNotNull null
                            "$type:$value"
                        }
                        .orEmpty()

                } catch (failure: Exception) {
                    tlsFailure = failure.message ?: failure.javaClass.simpleName
                }
                if (tlsSucceeded) {
                    try {
                        val httpRequest = buildString {
                            append("GET ${request.requestPath} HTTP/1.1\r\n")
                            append("Host: ${request.httpHostHeader}\r\n")
                            append("Accept-Encoding: identity\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        tlsSocket!!.getOutputStream()
                            .write(httpRequest.toByteArray(StandardCharsets.US_ASCII))
                        tlsSocket.getOutputStream().flush()
                        val parsedResponse = parseHttpResponse(tlsSocket.getInputStream())
                        httpStatus = parsedResponse.first
                        responseBody = parsedResponse.second
                    } catch (failure: Exception) {
                        probeFailure = failure.message ?: failure.javaClass.simpleName
                    }
                }
                try {
                    tlsSocket?.close()
                } catch (failure: Exception) {
                    if (probeFailure == null) probeFailure =
                        "TLS socket close failed: ${failure.message}"
                }
                try {
                    rawSocket.close()
                } catch (failure: Exception) {
                    if (probeFailure == null) probeFailure =
                        "TCP socket close failed: ${failure.message}"
                }
                tlsSocket?.let { activeVerificationSockets.remove(it) }
                activeVerificationSockets.remove(rawSocket)

                val initialFlow = withTimeoutOrNull(FLOW_EVIDENCE_TIMEOUT_MILLIS) {
                    localGateway.flows.first { records ->
                        records.any { flow ->
                            flow.id !in priorFlowIds &&
                                    flow.destination == "${request.destinationIpv4}:${request.destinationPort}" &&
                                    flow.httpResponseReceived &&
                                    (flow.closed || flow.bidirectionalDataObserved)
                        }
                    }.firstOrNull { flow ->
                        flow.id !in priorFlowIds &&
                                flow.destination == "${request.destinationIpv4}:${request.destinationPort}" &&
                                flow.httpResponseReceived &&
                                (flow.closed || flow.bidirectionalDataObserved)
                    }
                }
                val flow = initialFlow?.let { initial ->
                    if (!tlsAttempted) initial
                    else withTimeoutOrNull(TLS_SNI_EVIDENCE_TIMEOUT_MILLIS) {
                        localGateway.flows.first { records ->
                            records.any { it.id == initial.id && it.tlsClientHelloParsed }
                        }.first { it.id == initial.id }
                    } ?: localGateway.flows.value.firstOrNull { it.id == initial.id } ?: initial
                }
                val after = nativeBridge.stats()?.takeIf { it.size == 4 }
                val txAfter = after?.getOrNull(1)
                val rxAfter = after?.getOrNull(3)
                val uploadDelta = txAfter?.let { counterDelta(before[1], it) } ?: 0L
                val downloadDelta = rxAfter?.let { counterDelta(before[3], it) } ?: 0L
                val bodyMatched = responseBody?.contains(request.expectedResponseBody) == true
                Result.success(
                    HttpDataPathTestResult(
                        destination = "${request.destinationIpv4}:${request.destinationPort}",
                        socks5Negotiated = flow?.socksNegotiationSucceeded == true,
                        controlledSocketProtected = false,
                        connectResponseStatus = flow?.httpStatusCode,
                        connectAccepted = flow?.socksConnectAccepted == true && flow.accepted == true,
                        upstreamProxySocketProtected = flow?.upstreamSocketProtected == true,
                        tcpConnected = rawConnected,
                        tlsAttempted = tlsAttempted,
                        tlsHandshakeSuccessful = tlsSucceeded,
                        sniSent = request.sniHost,
                        wireSniObserved = flow?.tlsClientHelloParsed == true,
                        wireSniHost = flow?.tlsSniHost,
                        sniMatchesExpected = flow?.let {
                            it.tlsClientHelloParsed && it.tlsSniHost == request.sniHost
                        } == true,
                        certificateSubject = certificateSubject,
                        certificateSans = certificateSans,
                        certificateValidated = tlsSucceeded,
                        tlsFailure = tlsFailure,
                        probeFailure = probeFailure,
                        httpResponseStatus = httpStatus,
                        responseBody = responseBody,
                        expectedBodyMatched = bodyMatched,
                        uploadBytesDelta = uploadDelta,
                        downloadBytesDelta = downloadDelta,
                        hevTxBytesBefore = before[1],
                        hevTxBytesAfter = txAfter,
                        hevRxBytesBefore = before[3],
                        hevRxBytesAfter = rxAfter,
                        flowId = flow?.id
                    )
                )
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                Result.failure(failure)
            }
        }

    private fun parseHttpResponse(input: InputStream): Pair<Int, String> {
        val response = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (response.size() < MAX_PROBE_RESPONSE_BYTES) {
            val count = input.read(
                buffer,
                0,
                minOf(buffer.size, MAX_PROBE_RESPONSE_BYTES - response.size())
            )
            if (count < 0) break
            response.write(buffer, 0, count)
        }
        val bytes = response.toByteArray()
        val raw = String(bytes, StandardCharsets.ISO_8859_1)
        val headerEnd = raw.indexOf("\r\n\r\n")
        require(headerEnd >= 0) { "HTTP response headers were incomplete or exceeded the response limit" }
        val status = raw.substring(0, headerEnd)
            .lineSequence()
            .firstOrNull()
            ?.split(Regex("\\s+"))
            ?.getOrNull(1)
            ?.toIntOrNull()
            ?: throw IllegalStateException("HTTP response status line was malformed")
        require(status in 100..599) { "HTTP response status code was invalid" }
        val headers = raw.substring(0, headerEnd).lineSequence()
            .drop(1)
            .mapNotNull { line ->
                val separator = line.indexOf(':')
                if (separator <= 0) null
                else line.substring(0, separator).trim()
                    .lowercase() to line.substring(separator + 1).trim()
            }.toMap()
        var body = bytes.copyOfRange(headerEnd + 4, bytes.size)
        if (headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true) {
            body = decodeChunkedBody(body)
        }
        return status to String(body, StandardCharsets.UTF_8)
    }

    private fun decodeChunkedBody(encoded: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        var offset = 0
        while (offset < encoded.size) {
            val lineEnd = findCrlf(encoded, offset)
            require(lineEnd >= 0) { "Malformed chunked HTTP response" }
            val sizeText = String(encoded, offset, lineEnd - offset, StandardCharsets.US_ASCII)
                .substringBefore(';')
            val chunkSize = sizeText.toIntOrNull(16)
                ?: throw IllegalStateException("Malformed HTTP chunk size")
            offset = lineEnd + 2
            if (chunkSize == 0) break
            require(chunkSize >= 0 && offset + chunkSize + 2 <= encoded.size) {
                "Incomplete chunked HTTP response"
            }
            output.write(encoded, offset, chunkSize)
            offset += chunkSize
            require(encoded[offset] == 13.toByte() && encoded[offset + 1] == 10.toByte()) {
                "Malformed HTTP chunk terminator"
            }
            offset += 2
        }
        return output.toByteArray()
    }

    private fun findCrlf(bytes: ByteArray, start: Int): Int {
        for (index in start until bytes.size - 1) {
            if (bytes[index] == 13.toByte() && bytes[index + 1] == 10.toByte()) return index
        }
        return -1
    }

    companion object {
        internal fun counterDelta(previous: Long, current: Long): Long =
            if (current >= previous) current - previous else current.coerceAtLeast(0L)

        private const val FLOW_EVIDENCE_TIMEOUT_MILLIS = 5_000L
        private const val TLS_SNI_EVIDENCE_TIMEOUT_MILLIS = 1_000L
        private const val MAX_PROBE_RESPONSE_BYTES = 2 * 1024 * 1024
    }
}
