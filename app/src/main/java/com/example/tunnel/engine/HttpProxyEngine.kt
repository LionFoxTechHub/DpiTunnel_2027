package com.example.tunnel.engine

import android.os.ParcelFileDescriptor
import com.example.model.HttpConnectFlowState
import com.example.model.TunnelProtocol
import com.example.model.TunnelProfile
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
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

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
                require(request.request.isNotBlank()) { "Controlled request is required" }
                require(request.expectedResponseBody.isNotEmpty()) { "Expected response body is required" }
                val nativeBridge = bridge ?: error("HEV is not started")
                val localGateway = gateway ?: error("SOCKS5 gateway is not started")
                check(nativeBridge.isRunning() && localGateway.isRunning) { "Global tunnel components are not ready" }

                val before = nativeBridge.stats()?.takeIf { it.size == 4 }
                    ?: error("HEV traffic counters are unavailable before the test flow")
                val socket = Socket()
                activeVerificationSockets += socket
                val response = try {
                    socket.use {
                        socket.soTimeout = 20_000
                        socket.connect(
                            InetSocketAddress(destination, request.destinationPort),
                            10_000
                        )
                        socket.getOutputStream().write(request.request.toByteArray(StandardCharsets.UTF_8))
                        socket.getOutputStream().flush()
                        socket.shutdownOutput()
                        socket.getInputStream().bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                    }
                } finally {
                    activeVerificationSockets.remove(socket)
                }
                check(response.contains(request.expectedResponseBody)) {
                    "Controlled response did not contain the expected body"
                }
                val after = nativeBridge.stats()?.takeIf { it.size == 4 }
                    ?: error("HEV traffic counters are unavailable after the test flow")
                val uploadDelta = counterDelta(before[1], after[1])
                val downloadDelta = counterDelta(before[3], after[3])
                check(uploadDelta > 0L && downloadDelta > 0L) {
                    "HEV counters did not increase in both directions for the controlled flow"
                }
                Result.success(HttpDataPathTestResult(response, uploadDelta, downloadDelta))
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                Result.failure(failure)
            }
        }

    companion object {
        internal fun counterDelta(previous: Long, current: Long): Long =
            if (current >= previous) current - previous else current.coerceAtLeast(0L)
    }
}
