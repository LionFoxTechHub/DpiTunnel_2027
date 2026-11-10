package com.example

import android.os.ParcelFileDescriptor
import com.example.model.DpiTweakSettings
import com.example.model.HttpConnectFlowStage
import com.example.model.HttpConnectFlowState
import com.example.model.TunnelProfile
import com.example.model.TunnelProtocol
import com.example.model.VpnStage
import com.example.model.VpnStatus
import com.example.service.TunnelLifecycleCoordinator
import com.example.service.VpnConnectionSession
import com.example.tunnel.EngineConfig
import com.example.tunnel.EngineState
import com.example.tunnel.HealthCheckResult
import com.example.tunnel.SocketProtector
import com.example.tunnel.TrafficMeter
import com.example.tunnel.TrafficMonitor
import com.example.tunnel.TunnelEngine
import com.example.tunnel.TunnelOrchestrator
import com.example.tunnel.engine.HttpProxyEngine
import com.example.tunnel.engine.HttpProxyGatewayRuntime
import com.example.tunnel.engine.HttpProxyHevRuntime
import com.example.tunnel.nativecore.GatewayTimeouts
import com.example.tunnel.nativecore.HttpConnectSocksGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.DatagramSocket
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
@OptIn(ExperimentalCoroutinesApi::class)
class TunnelLifecycleTest {
    private val protector = object : SocketProtector {
        override fun protect(socket: Socket) = true
        override fun protect(socket: DatagramSocket) = true
        override fun protect(socketFd: Int) = true
    }

    private class RecordingEngine(
        private val events: MutableList<String>,
        private val startGate: CompletableDeferred<Unit>? = null,
        private val healthGate: CompletableDeferred<Unit>? = null,
        private val startResult: Result<Unit> = Result.success(Unit),
        private val thrownStartFailure: Throwable? = null
    ) : TunnelEngine {
        override val supportedProtocols = listOf(TunnelProtocol.HTTP)
        private val mutableState = MutableStateFlow<EngineState>(EngineState.Idle)
        override val state: StateFlow<EngineState> = mutableState.asStateFlow()
        override val trafficMeter = TrafficMeter()
        override val trafficMonitor = TrafficMonitor()

        override suspend fun start(config: EngineConfig, protector: SocketProtector): Result<Unit> {
            events += "engine_start"
            startGate?.await()
            coroutineContext.ensureActive()
            thrownStartFailure?.let { throw it }
            if (startResult.isSuccess) mutableState.value = EngineState.Connected("proxy", 1)
            return startResult
        }

        override suspend fun stop() {
            events += "engine_stop"
            mutableState.value = EngineState.Disconnected
        }

        override suspend fun checkHealth(): HealthCheckResult {
            events += "health_check"
            healthGate?.await()
            coroutineContext.ensureActive()
            return HealthCheckResult(true, 1, "healthy")
        }
    }

    private fun profile(
        payload: String = DpiTweakSettings.DEFAULT_PAYLOAD,
        name: String = "test"
    ) = TunnelProfile(
        name = name,
        protocol = TunnelProtocol.HTTP,
        serverHost = "127.0.0.1",
        serverPort = 8080,
        dpiTweak = DpiTweakSettings(httpPayload = payload)
    )

    private fun createTun(): ParcelFileDescriptor {
        val file = File.createTempFile("dpi-tun-test", ".tmp")
        file.deleteOnExit()
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)
    }

    private fun orchestrator(
        dispatcher: CoroutineDispatcher,
        engineFactory: () -> TunnelEngine,
        published: MutableList<VpnStatus> = mutableListOf()
    ) = TunnelOrchestrator(
        socketProtector = protector,
        onStateChanged = { published += it.status },
        onNotificationUpdateNeeded = { _, _ -> },
        engineFactory = { engineFactory() },
        dispatcher = dispatcher
    )

    private fun session(
        tun: ParcelFileDescriptor,
        orchestrator: TunnelOrchestrator,
        events: MutableList<String>,
        establish: suspend (TunnelProfile) -> ParcelFileDescriptor? = { tun }
    ) = VpnConnectionSession(
        establishTun = establish,
        startTunnel = { selected, descriptor ->
            orchestrator.startTunnel(selected, descriptor, 1400, false, emptyList())
        },
        stopTunnel = { reason -> orchestrator.stopTunnel(reason) },
        onTunClosed = { events += "tun_closed" }
    )

    @Test
    fun cancellationDuringSuspendedEngineStartRollsBack() = runTest {
        val events = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        val engine = RecordingEngine(events, startGate = gate)
        val orchestrator = orchestrator(UnconfinedTestDispatcher(testScheduler), { engine })
        val startup = launch {
            orchestrator.startTunnel(profile(), createTun(), 1400, false, emptyList())
        }
        runCurrent()

        assertTrue(events.contains("engine_start"))
        startup.cancel()
        runCurrent()
        assertTrue(startup.isCancelled)
        assertEquals(1, events.count { it == "engine_stop" })
        assertEquals(VpnStatus.DISCONNECTED, orchestrator.orchestratorState.value.status)
        orchestrator.release()
    }

    @Test
    fun returnedCancellationFailureIsRethrown() = runTest {
        val events = mutableListOf<String>()
        val cancellation = CancellationException("returned cancellation")
        val engine = RecordingEngine(events, startResult = Result.failure(cancellation))
        val orchestrator = orchestrator(UnconfinedTestDispatcher(testScheduler), { engine })

        val caught = try {
            orchestrator.startTunnel(profile(), createTun(), 1400, false, emptyList())
            null
        } catch (failure: CancellationException) {
            failure
        }
        assertSame(cancellation, caught)
        assertEquals(1, events.count { it == "engine_stop" })
        orchestrator.release()
    }

    @Test
    fun thrownEngineCancellationRollsBackAndIsRethrown() = runTest {
        val events = mutableListOf<String>()
        val cancellation = CancellationException("thrown by engine.start")
        val engine = RecordingEngine(events, thrownStartFailure = cancellation)
        val orchestrator = orchestrator(UnconfinedTestDispatcher(testScheduler), { engine })

        val caught = try {
            orchestrator.startTunnel(profile(), createTun(), 1400, false, emptyList())
            null
        } catch (failure: CancellationException) {
            failure
        }
        assertSame(cancellation, caught)
        assertEquals(1, events.count { it == "engine_stop" })
        assertEquals(VpnStatus.DISCONNECTED, orchestrator.orchestratorState.value.status)
        orchestrator.release()
    }

    @Test
    fun restartAfterStopCreatesNewActiveGeneration() = runTest {
        val events = mutableListOf<String>()
        var created = 0
        val orchestrator = orchestrator(UnconfinedTestDispatcher(testScheduler), {
            created++
            RecordingEngine(events)
        })
        val first = orchestrator.startTunnel(profile(), createTun(), 1400, false, emptyList())
        assertTrue(first.isSuccess)
        orchestrator.stopTunnel("first stop")
        assertEquals(VpnStatus.DISCONNECTED, orchestrator.orchestratorState.value.status)

        val second = orchestrator.startTunnel(profile(), createTun(), 1400, false, emptyList())
        assertTrue(second.isSuccess)
        assertEquals(2, created)
        assertEquals(VpnStatus.CONNECTED, orchestrator.orchestratorState.value.status)
        orchestrator.stopTunnel("test cleanup")
        orchestrator.release()
    }

    @Test
    fun cumulativeCounterPollsAreConvertedToNonDuplicatedDeltas() {
        assertEquals(25L, HttpProxyEngine.counterDelta(100L, 125L))
        assertEquals(0L, HttpProxyEngine.counterDelta(125L, 125L))
        assertEquals(8L, HttpProxyEngine.counterDelta(125L, 8L))
    }

    @Test
    fun globalHevFailureTransitionsReadyVpnToFailed() = runTest {
        val tun = createTun()
        var hevRunning = true
        val gateway = object : HttpProxyGatewayRuntime {
            override val isRunning = true
            override val flows = MutableStateFlow<List<HttpConnectFlowState>>(emptyList())
            override fun start() = 1080
            override fun checkSocksHandshake() = true
            override fun close() = Unit
        }
        val bridge = object : HttpProxyHevRuntime {
            override suspend fun start(tunFd: ParcelFileDescriptor, mtu: Int, socksPort: Int) =
                Result.success(Unit)
            override suspend fun stop(): Result<Unit> {
                hevRunning = false
                return Result.success(Unit)
            }
            override suspend fun isRunning() = hevRunning
            override suspend fun stats() = longArrayOf(0, 0, 0, 0)
        }
        val engine = HttpProxyEngine(
            gatewayFactory = { _, _ -> gateway },
            hevFactory = { bridge },
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val orchestrator = orchestrator(UnconfinedTestDispatcher(testScheduler), { engine })
        val session = session(tun, orchestrator, mutableListOf())
        session.connect(profile())
        assertEquals(VpnStatus.CONNECTED, orchestrator.orchestratorState.value.status)

        hevRunning = false
        advanceTimeBy(1_000)
        runCurrent()

        assertEquals(VpnStage.FAILED, orchestrator.orchestratorState.value.stage)
        assertEquals(VpnStatus.DISCONNECTED, orchestrator.orchestratorState.value.status)
        session.disconnect("global HEV failure cleanup")
        assertFalse(tun.fileDescriptor.valid())
        orchestrator.release()
    }

    @Test
    fun disconnectInterruptsStartupBeforeConnected() = runTest {
        val events = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        val published = mutableListOf<VpnStatus>()
        val engine = RecordingEngine(events, startGate = gate)
        val orchestrator = orchestrator(UnconfinedTestDispatcher(testScheduler), { engine }, published)
        val startup = launch {
            orchestrator.startTunnel(profile(), createTun(), 1400, false, emptyList())
        }
        runCurrent()
        val stop = async { orchestrator.stopTunnel("disconnect") }
        runCurrent()
        stop.await()
        runCurrent()

        assertTrue(startup.isCancelled)
        assertFalse(published.contains(VpnStatus.CONNECTED))
        assertEquals(1, events.count { it == "engine_stop" })
        assertEquals(VpnStatus.DISCONNECTED, orchestrator.orchestratorState.value.status)
        orchestrator.release()
    }

    @Test
    fun serviceDestroyCoordinatesWithSuspendedStartup() = runTest {
        val events = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        val tun = createTun()
        val engine = RecordingEngine(events, startGate = gate)
        val orchestrator = orchestrator(UnconfinedTestDispatcher(testScheduler), { engine })
        val session = session(tun, orchestrator, events)
        val coordinator = TunnelLifecycleCoordinator(
            parentScope = backgroundScope,
            start = { session.connect(it) },
            stop = { session.disconnect(it) },
            dispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        coordinator.connect(profile())
        runCurrent()
        val destruction = coordinator.destroy()
        runCurrent()
        destruction.join()

        assertTrue(events.contains("engine_stop"))
        assertTrue(events.contains("tun_closed"))
        assertFalse(tun.fileDescriptor.valid())
        assertEquals(VpnStatus.DISCONNECTED, orchestrator.orchestratorState.value.status)
        assertNull(coordinator.connect(profile()))
        orchestrator.release()
    }

    @Test
    fun tunCloseOccursAfterGatewayAndEngineShutdown() = runTest {
        val events = mutableListOf<String>()
        val tun = createTun()
        val gateway = object : HttpProxyGatewayRuntime {
            override val isRunning = true
            override val flows = MutableStateFlow<List<HttpConnectFlowState>>(emptyList())
            override fun start(): Int {
                events += "gateway_start"
                return 1080
            }
            override fun checkSocksHandshake() = true
            override fun close() { events += "gateway_close" }
        }
        val bridge = object : HttpProxyHevRuntime {
            override suspend fun start(
                tunFd: ParcelFileDescriptor,
                mtu: Int,
                socksPort: Int
            ): Result<Unit> {
                events += "hev_start"
                return Result.success(Unit)
            }
            override suspend fun stop(): Result<Unit> {
                events += "hev_stop"
                return Result.success(Unit)
            }
            override suspend fun isRunning() = true
            override suspend fun stats(): LongArray = longArrayOf(1, 120, 1, 90)
        }
        val engine = HttpProxyEngine(
            gatewayFactory = { _, _ -> gateway },
            hevFactory = { bridge },
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val orchestrator = orchestrator(UnconfinedTestDispatcher(testScheduler), { engine })
        val session = session(tun, orchestrator, events)
        session.connect(profile())
        session.disconnect("order test")

        assertTrue(events.indexOf("hev_stop") >= 0)
        assertTrue(events.indexOf("gateway_close") >= 0)
        assertTrue(events.indexOf("hev_stop") < events.indexOf("gateway_close"))
        assertTrue(events.indexOf("gateway_close") < events.indexOf("tun_closed"))
        assertFalse(tun.fileDescriptor.valid())
        orchestrator.release()
    }

    @Test
    fun invalidProfileNeverCallsTunEstablisher() = runTest {
        val events = mutableListOf<String>()
        var establishCalls = 0
        val tun = createTun()
        val orchestrator = orchestrator(UnconfinedTestDispatcher(testScheduler), {
            RecordingEngine(events)
        })
        val session = session(tun, orchestrator, events) {
            establishCalls++
            tun
        }

        val failure = runCatching { session.connect(profile(payload = "")) }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertEquals(0, establishCalls)
        assertFalse(events.contains("engine_start"))
        assertTrue(tun.fileDescriptor.valid())
        tun.close()
        orchestrator.release()
    }

    @Test
    fun gatewayStartupFailureCleansGatewayAndTun() = runTest {
        val events = mutableListOf<String>()
        val tun = createTun()
        val gateway = object : HttpProxyGatewayRuntime {
            override val isRunning = false
            override val flows = MutableStateFlow<List<HttpConnectFlowState>>(emptyList())
            override fun start(): Int {
                events += "gateway_start"
                throw IllegalStateException("gateway bind failed")
            }
            override fun checkSocksHandshake() = false
            override fun close() { events += "gateway_close" }
        }
        val engine = HttpProxyEngine(
            gatewayFactory = { _, _ -> gateway },
            hevFactory = { error("HEV must not start when gateway startup fails") },
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val orchestrator = orchestrator(UnconfinedTestDispatcher(testScheduler), { engine })
        val session = session(tun, orchestrator, events)

        val failure = runCatching { session.connect(profile()) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(1, events.count { it == "gateway_start" })
        assertEquals(1, events.count { it == "gateway_close" })
        assertTrue(events.indexOf("gateway_close") < events.indexOf("tun_closed"))
        assertFalse(tun.fileDescriptor.valid())
        orchestrator.release()
    }

    @Test
    fun hevStartupFailureCleansHevGatewayAndTun() = runTest {
        val events = mutableListOf<String>()
        val tun = createTun()
        val gateway = object : HttpProxyGatewayRuntime {
            private var running = false
            override val isRunning: Boolean get() = running
            override val flows = MutableStateFlow<List<HttpConnectFlowState>>(emptyList())
            override fun start(): Int {
                events += "gateway_start"
                running = true
                return 1080
            }
            override fun checkSocksHandshake() = true
            override fun close() {
                running = false
                events += "gateway_close"
            }
        }
        val bridge = object : HttpProxyHevRuntime {
            override suspend fun start(
                tunFd: ParcelFileDescriptor,
                mtu: Int,
                socksPort: Int
            ): Result<Unit> {
                events += "hev_start"
                return Result.failure(IllegalStateException("HEV rejected startup"))
            }
            override suspend fun stop(): Result<Unit> {
                events += "hev_stop"
                return Result.success(Unit)
            }
            override suspend fun isRunning() = false
            override suspend fun stats(): LongArray? = null
        }
        val engine = HttpProxyEngine(
            gatewayFactory = { _, _ -> gateway },
            hevFactory = { bridge },
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val orchestrator = orchestrator(UnconfinedTestDispatcher(testScheduler), { engine })
        val session = session(tun, orchestrator, events)

        val failure = runCatching { session.connect(profile()) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(1, events.count { it == "hev_start" })
        assertEquals(1, events.count { it == "hev_stop" })
        assertEquals(1, events.count { it == "gateway_close" })
        assertTrue(events.indexOf("hev_stop") < events.indexOf("gateway_close"))
        assertTrue(events.indexOf("gateway_close") < events.indexOf("tun_closed"))
        assertFalse(tun.fileDescriptor.valid())
        orchestrator.release()
    }

    @Test
    fun concurrentConnectAndDisconnectDoNotLeakWorkers() = runTest {
        val gate = CompletableDeferred<Unit>()
        var workers = 0
        var maximumWorkers = 0
        var createdWorkers = 0
        var workerShutdowns = 0
        var stopRequests = 0
        val coordinator = TunnelLifecycleCoordinator(
            parentScope = backgroundScope,
            start = {
                createdWorkers++
                workers++
                maximumWorkers = maxOf(maximumWorkers, workers)
                try {
                    gate.await()
                } finally {
                    workers--
                    workerShutdowns++
                }
            },
            stop = { stopRequests++ },
            dispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        val first = coordinator.connect(profile(name = "one"))!!
        runCurrent()
        val second = coordinator.connect(profile(name = "two"))!!
        runCurrent()
        val disconnect1 = coordinator.disconnect("parallel disconnect one")
        val disconnect2 = coordinator.disconnect("parallel disconnect two")
        runCurrent()
        joinAll(first, second, disconnect1, disconnect2)

        assertTrue(createdWorkers <= 2)
        assertTrue(createdWorkers > 0)
        assertEquals(1, maximumWorkers)
        assertEquals(0, workers)
        assertEquals(createdWorkers, workerShutdowns)
        assertTrue(stopRequests > 0)
        coordinator.destroy().join()
    }

    @Test
    fun rejectedHttpConnectFailsOnlyItsFlow() = runTest {
        val events = mutableListOf<String>()
        val published = mutableListOf<VpnStatus>()
        val tun = createTun()
        val proxy = ServerSocket(0)
        val proxyWorker = Executors.newSingleThreadExecutor()
        val responseSent = proxyWorker.submit {
            proxy.accept().use { upstream ->
                readHttpHeader(upstream)
                upstream.getOutputStream().write(
                    "HTTP/1.1 407 Proxy Authentication Required\r\n\r\n".toByteArray()
                )
                upstream.getOutputStream().flush()
            }
        }
        var localGateway: HttpConnectSocksGateway? = null
        val engine = actualGatewayEngine(
            events = events,
            gatewayTimeouts = GatewayTimeouts(),
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            gatewayCapture = { localGateway = it }
        )
        val orchestrator = orchestrator(UnconfinedTestDispatcher(testScheduler), { engine }, published)
        val session = session(tun, orchestrator, events)
        var startupFailure: Throwable? = null
        var finalStatus: VpnStatus? = null
        var finalFlow: HttpConnectFlowState? = null
        try {
            val startup = launch {
                try {
                    session.connect(profile().copy(serverPort = proxy.localPort))
                } catch (failure: Throwable) {
                    startupFailure = failure
                }
            }
            runCurrent()
            val gateway = checkNotNull(localGateway)
            assertTrue(published.contains(VpnStatus.CONNECTED))

            val (client, status) = sendSocksConnect(gateway.port)
            client.close()
            assertEquals(1, status)
            responseSent.get(5, TimeUnit.SECONDS)
            runCurrent()
            startup.join()

            finalStatus = orchestrator.orchestratorState.value.status
            finalFlow = orchestrator.orchestratorState.value.httpConnectFlows.lastOrNull()
        } finally {
            try {
                session.disconnect("rejected flow cleanup")
            } finally {
                orchestrator.release()
                proxy.close()
                proxyWorker.shutdownNow()
            }
        }

        assertNull(startupFailure)
        assertEquals(VpnStatus.CONNECTED, finalStatus)
        assertEquals(407, finalFlow?.httpStatusCode)
        assertEquals(HttpConnectFlowStage.REJECTED, finalFlow?.stage)
        assertTrue(events.indexOf("hev_stop") < events.indexOf("gateway_close"))
        assertTrue(events.indexOf("gateway_close") < events.indexOf("tun_closed"))
        assertFalse(tun.fileDescriptor.valid())
    }

    @Test
    fun idleVpnIsReadyAndLaterSuccessfulHttpConnectVerifiesFlow() = runTest {
        val events = mutableListOf<String>()
        val published = mutableListOf<VpnStatus>()
        val tun = createTun()
        val proxy = ServerSocket(0)
        val proxyWorker = Executors.newSingleThreadExecutor()
        val responseSent = proxyWorker.submit {
            proxy.accept().use { upstream ->
                val request = readHttpHeader(upstream)
                assertTrue(request.startsWith("CONNECT destination.invalid:443 "))
                upstream.getOutputStream().write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                upstream.getOutputStream().flush()
                val payload = ByteArray(5)
                var read = 0
                while (read < payload.size) {
                    val count = upstream.getInputStream().read(payload, read, payload.size - read)
                    if (count < 0) break
                    read += count
                }
                assertEquals(5, read)
                upstream.getOutputStream().write(payload)
                upstream.getOutputStream().flush()
            }
        }
        var localGateway: HttpConnectSocksGateway? = null
        val engine = actualGatewayEngine(
            events = events,
            gatewayTimeouts = GatewayTimeouts(),
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            gatewayCapture = { localGateway = it }
        )
        val orchestrator = orchestrator(UnconfinedTestDispatcher(testScheduler), { engine }, published)
        val session = session(tun, orchestrator, events)
        try {
        var startupFailure: Throwable? = null
        val startup = launch {
            try {
                session.connect(profile().copy(serverPort = proxy.localPort))
            } catch (failure: Throwable) {
                startupFailure = failure
            }
        }
        runCurrent()
        val gateway = checkNotNull(localGateway)
        assertTrue(published.contains(VpnStatus.CONNECTED))
        assertEquals(VpnStatus.CONNECTED, orchestrator.orchestratorState.value.status)

        val (client, status) = sendSocksConnect(gateway.port)
        assertEquals(0, status)
        val payload = "hello".toByteArray()
        client.getOutputStream().write(payload)
        client.getOutputStream().flush()
        client.shutdownOutput()
        val response = ByteArray(payload.size)
        var received = 0
        while (received < response.size) {
            val count = client.getInputStream().read(response, received, response.size - received)
            if (count < 0) break
            received += count
        }
        client.close()
        assertEquals(payload.size, received)
        assertArrayEquals(payload, response)
        responseSent.get(5, TimeUnit.SECONDS)
        runCurrent()
        startup.join()

        assertNull(startupFailure)
        assertEquals(VpnStatus.CONNECTED, orchestrator.orchestratorState.value.status)
        assertTrue(published.contains(VpnStatus.CONNECTED))
        assertTrue(orchestrator.orchestratorState.value.httpConnectFlows.last().bidirectionalDataObserved)
        assertTrue(orchestrator.orchestratorState.value.httpConnectFlows.last().httpResponseReceived)
        session.disconnect("verified-flow test")
        assertTrue(orchestrator.orchestratorState.value.httpConnectFlows.isEmpty())
        assertTrue(events.indexOf("hev_stop") < events.indexOf("gateway_close"))
        assertTrue(events.indexOf("gateway_close") < events.indexOf("tun_closed"))
        } finally {
            try {
                session.disconnect("verified-flow test")
            } finally {
                orchestrator.release()
                proxy.close()
                proxyWorker.shutdownNow()
            }
        }
    }

    @Test
    fun gatewayTimeoutFailsOnlyTheFlowAndVpnRemainsReady() = runTest {
        val events = mutableListOf<String>()
        val published = mutableListOf<VpnStatus>()
        val tun = createTun()
        val proxy = ServerSocket(0)
        val proxyWorker = Executors.newSingleThreadExecutor()
        val responseSent = proxyWorker.submit {
            proxy.accept().use { upstream ->
                readHttpHeader(upstream)
                Thread.sleep(500)
            }
        }
        var localGateway: HttpConnectSocksGateway? = null
        val engine = actualGatewayEngine(
            events = events,
            gatewayTimeouts = GatewayTimeouts(upstreamResponseMillis = 100),
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            gatewayCapture = { localGateway = it }
        )
        val orchestrator = orchestrator(UnconfinedTestDispatcher(testScheduler), { engine }, published)
        val session = session(tun, orchestrator, events)
        try {
        var startupFailure: Throwable? = null
        val startup = launch {
            try {
                session.connect(profile().copy(serverPort = proxy.localPort))
            } catch (failure: Throwable) {
                startupFailure = failure
            }
        }
        runCurrent()
        val gateway = checkNotNull(localGateway)
        assertEquals(VpnStatus.CONNECTED, orchestrator.orchestratorState.value.status)

        val (client, status) = sendSocksConnect(gateway.port)
        client.close()
        assertEquals(1, status)
        responseSent.get(5, TimeUnit.SECONDS)
        runCurrent()
        startup.join()

        assertNull(startupFailure)
        assertEquals(VpnStatus.CONNECTED, orchestrator.orchestratorState.value.status)
        assertEquals(HttpConnectFlowStage.FAILED, orchestrator.orchestratorState.value.httpConnectFlows.last().stage)
            session.disconnect("timeout flow cleanup")
        assertTrue(events.indexOf("hev_stop") < events.indexOf("gateway_close"))
        assertTrue(events.indexOf("gateway_close") < events.indexOf("tun_closed"))
        assertFalse(tun.fileDescriptor.valid())
        } finally {
            try {
                session.disconnect("timeout flow cleanup")
            } finally {
                orchestrator.release()
                proxy.close()
                proxyWorker.shutdownNow()
            }
        }
    }

    @Test
    fun cancellationDuringHealthVerificationRollsBack() = runTest {
        val events = mutableListOf<String>()
        val healthGate = CompletableDeferred<Unit>()
        val published = mutableListOf<VpnStatus>()
        val engine = RecordingEngine(events, healthGate = healthGate)
        val orchestrator = orchestrator(UnconfinedTestDispatcher(testScheduler), { engine }, published)
        val startup = launch {
            orchestrator.startTunnel(profile(), createTun(), 1400, false, emptyList())
        }
        runCurrent()
        assertTrue(events.contains("health_check"))
        startup.cancel()
        runCurrent()

        assertTrue(startup.isCancelled)
        assertFalse(published.contains(VpnStatus.CONNECTED))
        assertEquals(1, events.count { it == "engine_stop" })
        assertEquals(VpnStatus.DISCONNECTED, orchestrator.orchestratorState.value.status)
        orchestrator.release()
    }

    private fun actualGatewayEngine(
        events: MutableList<String>,
        gatewayTimeouts: GatewayTimeouts,
        dispatcher: CoroutineDispatcher,
        gatewayCapture: (HttpConnectSocksGateway) -> Unit
    ) = HttpProxyEngine(
        gatewayFactory = { selected, socketProtector ->
            val gateway = HttpConnectSocksGateway(selected, socketProtector, gatewayTimeouts)
            gatewayCapture(gateway)
            object : HttpProxyGatewayRuntime {
                override val isRunning: Boolean get() = gateway.isRunning
                override val flows: StateFlow<List<HttpConnectFlowState>> get() = gateway.flows
                override fun start(): Int {
                    events += "gateway_start"
                    return gateway.start()
                }
                override fun checkSocksHandshake() = gateway.checkSocksHandshake()
                override fun close() {
                    gateway.close()
                    events += "gateway_close"
                }
            }
        },
        hevFactory = {
            object : HttpProxyHevRuntime {
                private var running = false
                override suspend fun start(
                    tunFd: ParcelFileDescriptor,
                    mtu: Int,
                    socksPort: Int
                ): Result<Unit> {
                    events += "hev_start"
                    running = true
                    return Result.success(Unit)
                }
                override suspend fun stop(): Result<Unit> {
                    events += "hev_stop"
                    running = false
                    return Result.success(Unit)
                }
                override suspend fun isRunning() = running
                override suspend fun stats(): LongArray = longArrayOf(1, 120, 1, 90)
            }
        },
        ioDispatcher = dispatcher
    )

    private fun sendSocksConnect(port: Int): Pair<Socket, Int> {
        val client = Socket("127.0.0.1", port)
        client.soTimeout = 5_000
        val input = client.getInputStream()
        val output = client.getOutputStream()
        output.write(byteArrayOf(5, 1, 0))
        output.flush()
        assertEquals(5, input.read())
        assertEquals(0, input.read())
        val host = "destination.invalid".toByteArray(StandardCharsets.UTF_8)
        output.write(byteArrayOf(5, 1, 0, 3, host.size.toByte()))
        output.write(host)
        output.write(byteArrayOf(1, -69))
        output.flush()
        assertEquals(5, input.read())
        val status = input.read()
        repeat(8) { input.read() }
        return client to status
    }

    private fun readHttpHeader(socket: Socket): String {
        val output = ByteArrayOutputStream()
        var matched = 0
        val ending = byteArrayOf(13, 10, 13, 10)
        while (output.size() < 8192) {
            val value = socket.getInputStream().read()
            if (value < 0) break
            output.write(value)
            matched = when (value) {
                (ending[matched].toInt() and 0xff) -> matched + 1
                13 -> 1
                else -> 0
            }
            if (matched == ending.size) return output.toString(StandardCharsets.US_ASCII.name())
        }
        throw AssertionError("HTTP request header did not terminate")
    }
}
