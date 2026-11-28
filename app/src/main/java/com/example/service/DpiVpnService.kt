package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.TunnelRepository
import com.example.model.LogEntry
import com.example.model.LogLevel
import com.example.model.TunnelProfile
import com.example.model.VpnStage
import com.example.model.VpnState
import com.example.model.VpnStatus
import com.example.tunnel.HttpDataPathTestRequest
import com.example.tunnel.SocketProtector
import com.example.tunnel.TunnelOrchestrator
import com.example.tunnel.engine.HttpProxyEngine
import com.example.tunnel.repository.ConfigurationRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.net.DatagramSocket
import java.net.Socket

class DpiVpnService : VpnService(), SocketProtector {

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.Main + serviceJob)
    private val tunAcquisitionLock = Any()
    @Volatile private var destroying = false

    private lateinit var orchestrator: TunnelOrchestrator
    private lateinit var connectionSession: VpnConnectionSession
    private lateinit var lifecycleCoordinator: TunnelLifecycleCoordinator
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var tunDnsServers: List<String> = emptyList()

    override fun protect(socket: Socket): Boolean = super.protect(socket)
    override fun protect(socket: DatagramSocket): Boolean = super.protect(socket)
    override fun protect(socketFd: Int): Boolean = super.protect(socketFd)

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        orchestrator = TunnelOrchestrator(
            socketProtector = this,
            onStateChanged = { newState ->
                _vpnState.value = newState
                if (newState.stage == VpnStage.FAILED && ::lifecycleCoordinator.isInitialized && !destroying) {
                    lifecycleCoordinator.disconnect("Global tunnel component failed").invokeOnCompletion {
                        serviceScope.launch {
                            if (!destroying) {
                                stopForeground(STOP_FOREGROUND_REMOVE)
                                stopSelf()
                            }
                        }
                    }
                }
            },
            onNotificationUpdateNeeded = { statusText, profile ->
                val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
                manager.notify(NOTIFICATION_ID, buildNotification(statusText, profile))
            },
            httpEngineFactory = {
                HttpProxyEngine(hevRuntimeDirectory = File(filesDir, "hev"))
            }
        )
        connectionSession = VpnConnectionSession(
            establishTun = ::establishTun,
            startTunnel = { profile, tun ->
                orchestrator.startTunnel(profile, tun, TUN_MTU, false, tunDnsServers)
            },
            stopTunnel = { reason -> orchestrator.stopTunnel(reason) },
            onTunEstablished = {
                addLog(LogLevel.INFO, "TUN", "Android TUN interface established (MTU=$TUN_MTU)")
            },
            onStageChanged = ::publishStage
        )
        lifecycleCoordinator = TunnelLifecycleCoordinator(
            parentScope = serviceScope,
            start = { profile ->
                startForeground(NOTIFICATION_ID, buildNotification("Initializing tunnel...", profile))
                addLog(
                    LogLevel.INFO,
                    "VPN_SERVICE",
                    "Starting HTTP Phase 1 tunnel for profile: ${profile.name}"
                )
                connectionSession.connect(profile)
            },
            stop = { reason -> connectionSession.disconnect(reason) },
            onFailure = { failure ->
                addLog(LogLevel.ERROR, "VPN_SERVICE", "Tunnel operation failed: ${failure.message}")
                publishStage(VpnStage.FAILED)
                serviceScope.launch {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            },
            dispatcher = Dispatchers.IO
        )
        setupNetworkMonitoring()
    }

    private fun setupNetworkMonitoring() {
        connectivityManager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                orchestrator.handleNetworkAvailable()
            }

            override fun onLost(network: Network) {
                orchestrator.handleNetworkLost()
            }
        }
        networkCallback = callback
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        connectivityManager?.registerNetworkCallback(request, callback)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_VERIFY_DATA_PATH) {
            runDataPathTest(intent)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_DISCONNECT) {
            disconnectTunnel("User disconnected via notification")
            return START_NOT_STICKY
        }
        if (intent?.action != null && intent.action != ACTION_CONNECT) return START_NOT_STICKY

        val profileId = intent?.getStringExtra(EXTRA_PROFILE_ID)
        val profile = if (profileId != null) {
            TunnelRepository.profiles.value.firstOrNull { it.id == profileId }
        } else {
            TunnelRepository.selectedProfile.value
        }
        if (profile == null) {
            addLog(LogLevel.ERROR, "VPN_SERVICE", "No saved profile is explicitly selected")
            publishStage(VpnStage.FAILED)
            stopSelf()
            return START_NOT_STICKY
        }
        val validation = ConfigurationRepository.validateProfile(profile)
        if (!validation.isValid) {
            addLog(LogLevel.ERROR, "VPN_SERVICE", "Selected profile is invalid: ${validation.errorMessage}")
            publishStage(VpnStage.FAILED)
            stopSelf()
            return START_NOT_STICKY
        }
        connectTunnel(profile)
        return START_STICKY
    }

    private fun connectTunnel(profile: TunnelProfile) {
        if (destroying) return
        if (prepare(this) != null) {
            addLog(LogLevel.ERROR, "VPN_SERVICE", "VPN authorization is missing or revoked")
            publishStage(VpnStage.FAILED)
            stopSelf()
            return
        }

        val startup = lifecycleCoordinator.connect(profile)
        if (startup == null) {
            addLog(LogLevel.WARN, "VPN_SERVICE", "Ignoring startup request after service destruction")
            return
        }
        startup.invokeOnCompletion { failure ->
            if (failure != null && failure !is CancellationException) {
                addLog(LogLevel.ERROR, "VPN_SERVICE", "Startup worker ended: ${failure.message}")
            }
        }
    }

    private fun establishTun(profile: TunnelProfile): ParcelFileDescriptor? {
        val pfd = synchronized(tunAcquisitionLock) {
            if (destroying) throw CancellationException("Service is being destroyed")
            if (prepare(this) != null) {
                throw SecurityException("VPN authorization is missing or revoked")
            }

            val builder = Builder()
                .setSession("DpiTunnel [${profile.protocol.shortName}]")
                .addAddress(TUN_ADDRESS, 24)
                .addRoute("0.0.0.0", 0)
                .setMtu(TUN_MTU)

            tunDnsServers = systemDnsServers()
            tunDnsServers.forEach(builder::addDnsServer)
            if (tunDnsServers.isEmpty()) {
                addLog(LogLevel.WARN, "TUN", "No DNS servers are configured on the active network")
            }
            builder.establish()
        }
        if (pfd == null) {
            addLog(LogLevel.ERROR, "TUN", "VpnService.Builder.establish() returned null")
        }
        return pfd
    }

    private fun disconnectTunnel(reason: String) {
        if (destroying) return
        val cleanup = lifecycleCoordinator.disconnect(reason)
        cleanup.invokeOnCompletion {
            if (!destroying) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    override fun onRevoke() {
        disconnectTunnel("VPN permission revoked by system")
        super.onRevoke()
    }

    override fun onDestroy() {
        synchronized(tunAcquisitionLock) { destroying = true }
        networkCallback?.let { callback ->
            try {
                connectivityManager?.unregisterNetworkCallback(callback)
            } catch (failure: IllegalArgumentException) {
                addLog(LogLevel.WARN, "NETWORK", "Network callback was already unregistered")
            }
        }
        val cleanup = lifecycleCoordinator.destroy()
        cleanup.invokeOnCompletion {
            orchestrator.release()
            serviceJob.cancel()
        }
        super.onDestroy()
    }

    private fun systemDnsServers(): List<String> {
        val manager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = manager.activeNetwork ?: return emptyList()
        return manager.getLinkProperties(network)
            ?.dnsServers
            .orEmpty()
            .mapNotNull { it.hostAddress?.substringBefore('%') }
            .distinct()
    }

    private fun publishStage(stage: VpnStage) {
        val status = when (stage) {
            VpnStage.DISCONNECTED, VpnStage.FAILED -> VpnStatus.DISCONNECTED
            VpnStage.CONNECTED -> VpnStatus.CONNECTED
            VpnStage.VALIDATING, VpnStage.ESTABLISHING_TUN -> VpnStatus.CONNECTING
            else -> VpnStatus.TUNNELING
        }

        _vpnState.value = _vpnState.value.copy(stage = stage, status = status)
    }

    private fun runDataPathTest(intent: Intent) {
        val host = intent.getStringExtra(EXTRA_TEST_IPV4).orEmpty()
        val port = intent.getIntExtra(EXTRA_TEST_PORT, -1)
        val tlsPeerHost = intent.getStringExtra(EXTRA_TLS_PEER_HOST).orEmpty()
        val sniHost = intent.getStringExtra(EXTRA_TLS_SNI_HOST)
        val httpHost = intent.getStringExtra(EXTRA_HTTP_HOST).orEmpty()
        val requestPath = intent.getStringExtra(EXTRA_HTTP_PATH) ?: "/"
        val expectedBody = intent.getStringExtra(EXTRA_TEST_EXPECTED_BODY).orEmpty()
        val testName = intent.getStringExtra(EXTRA_TEST_NAME) ?: "TLS endpoint test"
        serviceScope.launch(Dispatchers.IO) {
            val result = orchestrator.verifyDataPath(
                HttpDataPathTestRequest(
                    destinationIpv4 = host,
                    destinationPort = port,
                    tlsPeerHost = tlsPeerHost,
                    sniHost = sniHost,
                    httpHostHeader = httpHost,
                    requestPath = requestPath,
                    expectedResponseBody = expectedBody
                )
            )
            result.onSuccess { evidence ->
                val socksStatus = when {
                    evidence.flowId == null -> "BLOCKED"
                    evidence.socks5Negotiated -> "PASS"
                    else -> "FAIL"
                }
                val connectStatus = when {
                    evidence.connectResponseStatus == null -> "BLOCKED"
                    evidence.connectAccepted -> "PASS"
                    else -> "FAIL"
                }
                val tlsStatus = when {
                    !evidence.tlsAttempted -> "BLOCKED"
                    evidence.tlsHandshakeSuccessful -> "PASS"
                    else -> "FAIL"
                }
                val certStatus = when {
                    !evidence.tlsAttempted -> "BLOCKED"
                    evidence.certificateValidated -> "PASS"
                    else -> "FAIL"
                }
                val sniStatus = when {
                    evidence.flowId == null -> "BLOCKED"
                    !evidence.wireSniObserved -> "BLOCKED"
                    evidence.sniMatchesExpected -> "PASS"
                    else -> "FAIL"
                }
                val httpStatus = when {
                    !evidence.tlsHandshakeSuccessful -> "BLOCKED"
                    evidence.httpResponseStatus in 200..599 -> "PASS"
                    else -> "FAIL"
                }
                val http2xxStatus = when {
                    evidence.httpResponseStatus == null -> "BLOCKED"
                    evidence.httpResponseStatus in 200..299 -> "PASS"
                    else -> "FAIL"
                }
                val bodyStatus = when {
                    evidence.httpResponseStatus == null -> "BLOCKED"
                    evidence.expectedBodyMatched -> "PASS"
                    else -> "FAIL"
                }
                addLog(
                    if (evidence.tunnelPathVerified) LogLevel.INFO else LogLevel.ERROR,
                    "TLS_PROBE",
                    "$testName destination=${evidence.destination}; " +
                        "SOCKS5=$socksStatus; " +
                        "HTTP_CONNECT=${evidence.connectResponseStatus ?: "none"} $connectStatus; " +
                        "TCP=${if (evidence.tcpConnected) "PASS" else "FAIL"}; " +
                        "TLS_HANDSHAKE=$tlsStatus; " +
                        "SNI_CONFIGURED=${evidence.sniSent ?: "none"}; " +
                        "WIRE_SNI=${evidence.wireSniHost ?: "none"} " +
                        "OBSERVATION=${if (evidence.wireSniObserved) sniStatus else "BLOCKED"}; " +
                        "CERT_VALIDATION=$certStatus; " +
                        "subject=${evidence.certificateSubject ?: "unavailable"}; " +
                        "SAN=${evidence.certificateSans.joinToString("|").ifBlank { "unavailable" }}; " +
                        "HTTP_STATUS=${evidence.httpResponseStatus ?: "none"} RESPONSE=$httpStatus 2XX=$http2xxStatus; " +
                        "BODY_MATCH=$bodyStatus; " +
                        "CONTROL_SOCKET_PROTECTED=${evidence.controlledSocketProtected}; " +
                        "UPSTREAM_PROXY_SOCKET_PROTECTED=${evidence.upstreamProxySocketProtected}; " +
                        "uploadDelta=${evidence.uploadBytesDelta}; downloadDelta=${evidence.downloadBytesDelta}; " +
                        "HEV_TX=${evidence.hevTxBytesBefore}->${evidence.hevTxBytesAfter}; " +
                        "HEV_RX=${evidence.hevRxBytesBefore}->${evidence.hevRxBytesAfter}; " +
                        "flowId=${evidence.flowId ?: "none"}; " +
                        "tunnelPath=${if (evidence.tunnelPathVerified) "PASS" else "FAIL"}; " +
                        "tlsFailure=${evidence.tlsFailure ?: "none"}; " +
                        "probeFailure=${evidence.probeFailure ?: "none"}; " +
                        "body=${evidence.responseBody ?: "unavailable"}"
                )
            }.onFailure { failure ->
                addLog(LogLevel.ERROR, "TLS_PROBE", "$testName BLOCKED: ${failure.message}")
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "DpiTunnel Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows VPN readiness, per-flow HTTP CONNECT status, and throughput"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(statusText: String, profile: TunnelProfile): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val disconnectIntent = Intent(this, DpiVpnService::class.java).apply {
            action = ACTION_DISCONNECT
        }
        val disconnectPendingIntent = PendingIntent.getService(
            this,
            1,
            disconnectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DpiTunnel: ${profile.name}")
            .setContentText(statusText)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .setContentIntent(openPendingIntent)
            .addAction(0, "Disconnect", disconnectPendingIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "dpi_tunnel_notification_channel"
        const val NOTIFICATION_ID = 1001
        const val ACTION_CONNECT = "com.lionfoxtech.DpiTunnel.ACTION_CONNECT"
        const val ACTION_DISCONNECT = "com.lionfoxtech.DpiTunnel.ACTION_DISCONNECT"
        const val ACTION_VERIFY_DATA_PATH = "com.lionfoxtech.DpiTunnel.ACTION_VERIFY_DATA_PATH"
        const val EXTRA_PROFILE_ID = "extra_profile_id"
        const val EXTRA_TEST_IPV4 = "extra_test_ipv4"
        const val EXTRA_TEST_PORT = "extra_test_port"
        const val EXTRA_TEST_NAME = "extra_test_name"
        const val EXTRA_TLS_PEER_HOST = "extra_tls_peer_host"
        const val EXTRA_TLS_SNI_HOST = "extra_tls_sni_host"
        const val EXTRA_HTTP_HOST = "extra_http_host"
        const val EXTRA_HTTP_PATH = "extra_http_path"
        const val EXTRA_TEST_EXPECTED_BODY = "extra_test_expected_body"

        private const val TUN_MTU = 1400
        private const val TUN_ADDRESS = "10.8.0.2"

        private val _vpnState = MutableStateFlow(VpnState())
        val vpnState: StateFlow<VpnState> = _vpnState.asStateFlow()

        fun start(context: Context, profile: TunnelProfile) {
            val intent = Intent(context, DpiVpnService::class.java).apply {
                action = ACTION_CONNECT
                putExtra(EXTRA_PROFILE_ID, profile.id)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, DpiVpnService::class.java).apply {
                action = ACTION_DISCONNECT
            }

            fun verifyTlsEndpoint(
                context: Context,
                testName: String,
                destinationIpv4: String,
                destinationPort: Int,
                tlsPeerHost: String,
                sniHost: String?,
                httpHostHeader: String,
                requestPath: String,
                expectedResponseBody: String
            ) {
                val intent = Intent(context, DpiVpnService::class.java).apply {
                    action = ACTION_VERIFY_DATA_PATH
                    putExtra(EXTRA_TEST_NAME, testName)
                    putExtra(EXTRA_TEST_IPV4, destinationIpv4)
                    putExtra(EXTRA_TEST_PORT, destinationPort)
                    putExtra(EXTRA_TLS_PEER_HOST, tlsPeerHost)
                    putExtra(EXTRA_TLS_SNI_HOST, sniHost)
                    putExtra(EXTRA_HTTP_HOST, httpHostHeader)
                    putExtra(EXTRA_HTTP_PATH, requestPath)
                    putExtra(EXTRA_TEST_EXPECTED_BODY, expectedResponseBody)
                }
                context.startService(intent)
            }
            context.startService(intent)
        }

        fun addLog(level: LogLevel, tag: String, message: String) {
            val entry = LogEntry(level = level, tag = tag, message = message)
            _vpnState.value = _vpnState.value.copy(logs = (_vpnState.value.logs + entry).takeLast(300))
        }

        fun clearLogs() {
            _vpnState.value = _vpnState.value.copy(logs = emptyList())
        }
    }
}
