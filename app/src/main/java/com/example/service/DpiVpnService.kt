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
                orchestrator.startTunnel(profile, tun, TUN_MTU, false, DNS_SERVERS)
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
        val profile = TunnelRepository.profiles.value.firstOrNull { it.id == profileId }
            ?: TunnelRepository.selectedProfile.value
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
                .addDnsServer(DNS_SERVERS[0])
                .addDnsServer(DNS_SERVERS[1])
                .addRoute("0.0.0.0", 0)
                .setMtu(TUN_MTU)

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
        val request = intent.getStringExtra(EXTRA_TEST_REQUEST).orEmpty()
        val expectedBody = intent.getStringExtra(EXTRA_TEST_EXPECTED_BODY).orEmpty()
        serviceScope.launch(Dispatchers.IO) {
            val result = orchestrator.verifyDataPath(
                HttpDataPathTestRequest(host, port, request, expectedBody)
            )
            result.onSuccess {
                addLog(
                    LogLevel.INFO,
                    "DATA_PATH",
                    "Controlled flow verified: $host:$port, upload +${it.uploadBytesDelta} B, download +${it.downloadBytesDelta} B"
                )
            }.onFailure {
                addLog(LogLevel.ERROR, "DATA_PATH", "Controlled flow failed: ${it.message}")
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
        const val EXTRA_TEST_REQUEST = "extra_test_request"
        const val EXTRA_TEST_EXPECTED_BODY = "extra_test_expected_body"

        private const val TUN_MTU = 1400
        private const val TUN_ADDRESS = "10.8.0.2"
        private val DNS_SERVERS = listOf("1.1.1.1", "8.8.8.8")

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

            fun verifyDataPath(
                context: Context,
                destinationIpv4: String,
                destinationPort: Int,
                request: String,
                expectedResponseBody: String
            ) {
                val intent = Intent(context, DpiVpnService::class.java).apply {
                    action = ACTION_VERIFY_DATA_PATH
                    putExtra(EXTRA_TEST_IPV4, destinationIpv4)
                    putExtra(EXTRA_TEST_PORT, destinationPort)
                    putExtra(EXTRA_TEST_REQUEST, request)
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
