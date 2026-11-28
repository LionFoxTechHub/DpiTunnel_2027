package com.example.tunnel

import com.example.model.HttpConnectFlowState
import com.example.model.TunnelProtocol
import kotlinx.coroutines.flow.StateFlow

sealed class EngineState {
    object Idle : EngineState()
    data class Connecting(val stage: String) : EngineState()
    data class Handshaking(val stage: String) : EngineState()
    data class Connected(val remoteAddress: String, val latencyMs: Long) : EngineState()
    data class Error(val cause: Throwable, val message: String) : EngineState()
    object Disconnected : EngineState()
}

/**
 * Common contract for all VPN tunnel engines (Direct Socket / HTTP Injector,
 * Xray-core, sing-box, SSH, and WireGuard).
 */
interface TunnelEngine {
    val supportedProtocols: List<TunnelProtocol>
    val state: StateFlow<EngineState>
    val trafficMeter: TrafficMeter
    val trafficMonitor: TrafficMonitor

    /**
     * Initializes the engine, validates configuration, starts remote socket connections
     * with outbound protection, and begins bidirectional forwarding with the TUN interface.
     */
    suspend fun start(config: EngineConfig, protector: SocketProtector): Result<Unit>

    /**
     * Stops the engine, cancels background jobs, flushes sockets, and releases resources.
     */
    suspend fun stop()

    /**
     * Performs an active end-to-end health check of the remote tunnel.
     */
    suspend fun checkHealth(): HealthCheckResult
}

interface HttpConnectFlowProvider {
    val httpConnectFlows: StateFlow<List<HttpConnectFlowState>>
}

data class HttpDataPathTestRequest(
    val destinationIpv4: String,
    val destinationPort: Int,
    val tlsPeerHost: String,
    val sniHost: String?,
    val httpHostHeader: String,
    val requestPath: String,
    val expectedResponseBody: String
)

data class HttpDataPathTestResult(
    val destination: String,
    val socks5Negotiated: Boolean,
    val controlledSocketProtected: Boolean,
    val connectResponseStatus: Int?,
    val connectAccepted: Boolean,
    val upstreamProxySocketProtected: Boolean,
    val tcpConnected: Boolean,
    val tlsAttempted: Boolean,
    val tlsHandshakeSuccessful: Boolean,
    val sniSent: String?,
    val wireSniObserved: Boolean,
    val wireSniHost: String?,
    val sniMatchesExpected: Boolean,
    val certificateSubject: String?,
    val certificateSans: List<String>,
    val certificateValidated: Boolean,
    val tlsFailure: String?,
    val probeFailure: String?,
    val httpResponseStatus: Int?,
    val responseBody: String?,
    val expectedBodyMatched: Boolean,
    val uploadBytesDelta: Long,
    val downloadBytesDelta: Long,
    val hevTxBytesBefore: Long?,
    val hevTxBytesAfter: Long?,
    val hevRxBytesBefore: Long?,
    val hevRxBytesAfter: Long?,
    val flowId: String?
) {
    val tunnelPathVerified: Boolean
        get() = socks5Negotiated && connectAccepted && upstreamProxySocketProtected &&
                !controlledSocketProtected && tlsHandshakeSuccessful &&
                certificateValidated && wireSniObserved && sniMatchesExpected &&
                httpResponseStatus in 200..299 && expectedBodyMatched &&
                flowId != null && uploadBytesDelta > 0L && downloadBytesDelta > 0L
}

interface HttpDataPathVerifier {
    suspend fun verifyDataPath(request: HttpDataPathTestRequest): Result<HttpDataPathTestResult>
}
