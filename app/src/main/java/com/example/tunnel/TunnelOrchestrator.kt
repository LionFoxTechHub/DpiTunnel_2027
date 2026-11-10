package com.example.tunnel

import android.os.ParcelFileDescriptor
import com.example.model.LogLevel
import com.example.model.TunnelProfile
import com.example.model.TunnelProtocol
import com.example.model.VpnStage
import com.example.model.VpnState
import com.example.model.VpnStatus
import com.example.tunnel.HttpDataPathTestRequest
import com.example.tunnel.HttpDataPathTestResult
import com.example.tunnel.HttpDataPathVerifier
import com.example.tunnel.HttpConnectFlowProvider
import com.example.service.DpiVpnService
import com.example.tunnel.adapters.EngineRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Generation-guarded lifecycle for tunnel engines and verified data-path publication. */
class TunnelOrchestrator(
    private val socketProtector: SocketProtector,
    private val onStateChanged: (VpnState) -> Unit,
    private val onNotificationUpdateNeeded: (status: String, profile: TunnelProfile) -> Unit,
    private val engineFactory: (() -> TunnelEngine)? = null,
    private val httpEngineFactory: (() -> TunnelEngine)? = null,
    dispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    private val orchestratorScope = CoroutineScope(dispatcher + SupervisorJob())
    private val lifecycleMutex = Mutex()
    private val requestLock = Any()

    private var generation = 0L
    private var startupJob: Job? = null
    private var activeEngine: TunnelEngine? = null
    private var engineStateJob: Job? = null
    private var flowStateJob: Job? = null
    private var telemetryJob: Job? = null
    private var activeProfile: TunnelProfile? = null

    private val _orchestratorState = MutableStateFlow(VpnState())
    val orchestratorState: StateFlow<VpnState> = _orchestratorState.asStateFlow()

    suspend fun startTunnel(
        profile: TunnelProfile,
        tunFd: ParcelFileDescriptor,
        mtu: Int,
        enableIpv6: Boolean,
        dnsServers: List<String>
    ): Result<Unit> {
        val operation = currentCoroutineContext()[Job]
            ?: error("Tunnel startup requires a coroutine Job")
        val token = synchronized(requestLock) {
            generation++
            startupJob?.takeIf { it !== operation }?.cancel(
                CancellationException("Superseded by a newer startup generation")
            )
            startupJob = operation
            generation
        }

        return lifecycleMutex.withLock {
            if (!isCurrent(token)) throw CancellationException("Startup generation was invalidated")
            try {
                stopActiveEngine(token, "Replacing active tunnel")
                publish(token) {
                    copy(
                        status = VpnStatus.CONNECTING,
                        stage = VpnStage.VALIDATING,
                        activeProfile = profile,
                        connectedDurationSeconds = 0L,
                        downloadSpeedBps = 0L,
                        uploadSpeedBps = 0L,
                        totalDownloadBytes = 0L,
                        totalUploadBytes = 0L,
                        httpConnectFlows = emptyList(),
                        activeObfuscationSummary = profile.dpiTweak.tcpFragmentMode.label
                    )
                }
                currentCoroutineContext().ensureActive()

                DpiVpnService.addLog(
                    LogLevel.INFO,
                    "ORCHESTRATOR",
                    "Locating HTTP Phase 1 engine for ${profile.protocol.displayName}"
                )
                val engine = engineFactory?.invoke()
                    ?: (if (profile.protocol == TunnelProtocol.HTTP) httpEngineFactory?.invoke() else null)
                    ?: EngineRegistry.getEngineForProtocol(profile.protocol)
                    ?: throw UnsupportedOperationException(
                        "No engine is registered for ${profile.protocol.displayName}"
                    )
                activeEngine = engine
                activeProfile = profile
                monitorEngineState(engine, token)

                val config = EngineConfig(
                    profile = profile,
                    tunFd = tunFd,
                    mtu = mtu,
                    enableIpv6 = enableIpv6,
                    dnsServers = dnsServers
                )
                publish(token) {
                    copy(status = VpnStatus.TUNNELING, stage = VpnStage.STARTING_GATEWAY)
                }
                DpiVpnService.addLog(LogLevel.INFO, "ENGINE", "Starting ${engine::class.simpleName}")
                engine.start(config, socketProtector).getOrThrow()
                currentCoroutineContext().ensureActive()
                if (!isCurrent(token)) throw CancellationException("Startup generation was invalidated")

                publish(token) {
                    copy(status = VpnStatus.TUNNELING, stage = VpnStage.VERIFYING_DATA_PATH)
                }
                val health = engine.checkHealth()
                currentCoroutineContext().ensureActive()
                if (!isCurrent(token)) throw CancellationException("Startup generation was invalidated")
                if (!health.isHealthy) {
                    throw IllegalStateException("Data-path verification failed: ${health.details}")
                }

                publish(token) {
                    copy(
                        status = VpnStatus.CONNECTED,
                        stage = VpnStage.CONNECTED,
                        currentVirtualIp = "10.8.0.2",
                        remoteServerIp = profile.serverHost
                    )
                }
                DpiVpnService.addLog(
                    LogLevel.INFO,
                    "HEALTH",
                    "HEV worker and local SOCKS5 readiness verified; destination flows are reported separately"
                )
                startTelemetryLoop(engine, profile, token)
                Result.success(Unit)
            } catch (failure: Throwable) {
                withContext(NonCancellable) {
                    cleanupFailedStartup(failure, token)
                }
                if (failure is CancellationException) throw failure
                Result.failure(failure)
            } finally {
                synchronized(requestLock) {
                    if (startupJob === operation) startupJob = null
                }
            }
        }
    }

    private fun monitorEngineState(engine: TunnelEngine, token: Long) {
        engineStateJob?.cancel()
        flowStateJob?.cancel()
        engineStateJob = orchestratorScope.launch {
            engine.state.collect { state ->
                val stage = when (state) {
                    is EngineState.Connecting -> if (state.stage.contains("CONNECTING_PROXY")) {
                        VpnStage.CONNECTING_PROXY
                    } else {
                        VpnStage.STARTING_GATEWAY
                    }
                    is EngineState.Handshaking -> when {
                        state.stage.contains("HEV", ignoreCase = true) -> VpnStage.STARTING_HEV
                        state.stage.contains("CONNECTING_PROXY") -> VpnStage.CONNECTING_PROXY
                        state.stage.contains("VERIFYING_DATA_PATH") -> VpnStage.VERIFYING_DATA_PATH
                        else -> VpnStage.VERIFYING_DATA_PATH
                    }
                    is EngineState.Connected -> VpnStage.CONNECTED
                    is EngineState.Error -> VpnStage.FAILED
                    EngineState.Idle, EngineState.Disconnected -> return@collect
                }
                publish(token) {
                    copy(
                        stage = stage,
                        status = if (state is EngineState.Error && status == VpnStatus.CONNECTED) {
                            VpnStatus.DISCONNECTED
                        } else status
                    )
                }
            }
        }
        val flowProvider = engine as? HttpConnectFlowProvider ?: return
        flowStateJob = orchestratorScope.launch {
            flowProvider.httpConnectFlows.collect { flows ->
                publish(token) { copy(httpConnectFlows = flows) }
            }
        }
    }

    private suspend fun cleanupFailedStartup(failure: Throwable, token: Long) {
        telemetryJob?.cancelAndJoin()
        telemetryJob = null
        engineStateJob?.cancelAndJoin()
        engineStateJob = null
        flowStateJob?.cancelAndJoin()
        flowStateJob = null
        val engine = activeEngine
        if (engine != null) {
            try {
                engine.stop()
                activeEngine = null
                activeProfile = null
            } catch (cleanupFailure: Throwable) {
                if (cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
            }
        }
        if (isCurrent(token)) {
            publish(token) {
                copy(
                    status = VpnStatus.DISCONNECTED,
                    stage = if (failure is CancellationException) VpnStage.DISCONNECTED else VpnStage.FAILED,
                    downloadSpeedBps = 0L,
                    uploadSpeedBps = 0L,
                    httpConnectFlows = emptyList()
                )
            }
        }
        if (failure !is CancellationException) {
            DpiVpnService.addLog(LogLevel.ERROR, "ENGINE", "Tunnel startup failed: ${failure.message}")
        }
    }

    suspend fun stopTunnel(reason: String) {
        val token = synchronized(requestLock) {
            generation++
            startupJob?.cancel(CancellationException("Disconnect requested: $reason"))
            generation
        }
        withContext(NonCancellable) {
            lifecycleMutex.withLock {
                if (isCurrent(token)) stopActiveEngine(token, reason)
            }
        }
    }

    private suspend fun stopActiveEngine(token: Long, reason: String) {
        val engine = activeEngine
        if (engine == null) {
            if (isCurrent(token)) {
                publish(token) {
                    copy(
                        status = VpnStatus.DISCONNECTED,
                        stage = VpnStage.DISCONNECTED,
                        downloadSpeedBps = 0L,
                        uploadSpeedBps = 0L,
                        httpConnectFlows = emptyList()
                    )
                }
            }
            return
        }

        publish(token) { copy(status = VpnStatus.STOPPING) }
        DpiVpnService.addLog(LogLevel.WARN, "ORCHESTRATOR", "Stopping tunnel: $reason")
        telemetryJob?.cancelAndJoin()
        telemetryJob = null
        engineStateJob?.cancelAndJoin()
        engineStateJob = null
        flowStateJob?.cancelAndJoin()
        flowStateJob = null
        engine.stop()
        if (activeEngine === engine) {
            activeEngine = null
            activeProfile = null
        }
        publish(token) {
            copy(
                status = VpnStatus.DISCONNECTED,
                stage = VpnStage.DISCONNECTED,
                downloadSpeedBps = 0L,
                uploadSpeedBps = 0L,
                httpConnectFlows = emptyList()
            )
        }
    }

    private fun startTelemetryLoop(engine: TunnelEngine, profile: TunnelProfile, token: Long) {
        telemetryJob?.cancel()
        telemetryJob = orchestratorScope.launch {
            var seconds = 0L
            while (isActive && isCurrent(token)) {
                delay(1_000)
                seconds++
                val (upRate, downRate) = engine.trafficMonitor.tick()
                val totalUp = engine.trafficMonitor.totalUploadedBytes
                val totalDown = engine.trafficMonitor.totalDownloadedBytes
                publish(token) {
                    copy(
                        connectedDurationSeconds = seconds,
                        downloadSpeedBps = downRate,
                        uploadSpeedBps = upRate,
                        totalDownloadBytes = totalDown,
                        totalUploadBytes = totalUp
                    )
                }
                if (seconds % 3 == 0L) {
                    onNotificationUpdateNeeded(
                        "Connected - ↓ ${VpnState.formatSpeed(downRate)} ↑ ${VpnState.formatSpeed(upRate)}",
                        profile
                    )
                }
            }
        }
    }

    fun handleNetworkLost() {
        orchestratorScope.launch {
            DpiVpnService.addLog(LogLevel.WARN, "NETWORK", "Physical network connection lost")
            synchronized(requestLock) {
                if (activeEngine != null) {
                    _orchestratorState.value = _orchestratorState.value.copy(
                        status = VpnStatus.CONNECTING,
                        stage = VpnStage.CONNECTING_PROXY
                    ).also(onStateChanged)
                }
            }
        }
    }

    suspend fun verifyDataPath(request: HttpDataPathTestRequest): Result<HttpDataPathTestResult> {
        val active = synchronized(requestLock) {
            if (_orchestratorState.value.status != VpnStatus.CONNECTED) {
                return Result.failure(IllegalStateException("VPN must be globally ready before running a data-path test"))
            }
            activeEngine as? HttpDataPathVerifier
                ?: return Result.failure(UnsupportedOperationException("The active engine does not support HTTP data-path tests"))
        }
        return active.verifyDataPath(request)
    }

    fun handleNetworkAvailable() {
        DpiVpnService.addLog(LogLevel.INFO, "NETWORK", "Physical network re-established")
    }

    private fun isCurrent(token: Long): Boolean =
        synchronized(requestLock) { generation == token }

    private fun publish(token: Long, transform: VpnState.() -> VpnState) {
        synchronized(requestLock) {
            if (generation == token) {
                val newState = _orchestratorState.value.transform()
                _orchestratorState.value = newState
                onStateChanged(newState)
            }
        }
    }

    fun release() {
        orchestratorScope.cancel()
    }
}
