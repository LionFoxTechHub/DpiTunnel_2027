package com.example

import android.os.ParcelFileDescriptor
import com.example.tunnel.nativecore.HevNativeRuntime
import com.example.tunnel.nativecore.HevTunBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
@OptIn(ExperimentalCoroutinesApi::class)
class HevTunBridgeTest {
    private class FakeNativeRuntime : HevNativeRuntime {
        var starts = 0
        var stops = 0
        var running = false
        var activeWorkers = 0
        var maximumWorkers = 0
        var lastConfig: String? = null

        override fun startService(configPath: String, tunFd: Int): Boolean {
            starts++
            activeWorkers++
            maximumWorkers = maxOf(maximumWorkers, activeWorkers)
            running = true
            lastConfig = File(configPath).readText()
            return true
        }

        override fun stopService(): Boolean {
            stops++
            if (running) activeWorkers--
            running = false
            return true
        }

        override fun isRunning(): Boolean = running
        override fun stats(): LongArray = longArrayOf(1, 120, 1, 90)

        fun terminateWorker() {
            if (running) activeWorkers--
            running = false
        }
    }

    @Test
    fun invalidHevConfigurationIsRejectedBeforeNativeStartup() = runTest {
        val directory = createTempDirectory()
        val tun = createTun()
        val native = FakeNativeRuntime()
        val bridge = bridge(directory, native)

        val result = bridge.start(tun, mtu = 500, socksPort = 1080)

        assertTrue(result.isFailure)
        assertEquals(0, native.starts)
        assertEquals(0, native.stops)
        assertFalse(File(directory, "hev-socks5-tunnel.yml").exists())
        tun.close()
        directory.deleteRecursively()
    }

    @Test
    fun nativeWorkerTerminationIsDetected() = runTest {
        val directory = createTempDirectory()
        val tun = createTun()
        val native = FakeNativeRuntime()
        val bridge = bridge(directory, native)

        assertTrue(bridge.start(tun, mtu = 1400, socksPort = 1080).isSuccess)
        native.terminateWorker()

        assertFalse(bridge.isRunning())
        assertTrue(bridge.stop().isSuccess)
        assertEquals(1, native.starts)
        assertEquals(1, native.stops)
        assertTrue(tun.fileDescriptor.valid())
        tun.close()
        directory.deleteRecursively()
    }

    @Test
    fun repeatedStartStopDoesNotLeakWorkersOrTunDescriptor() = runTest {
        val directory = createTempDirectory()
        val tun = createTun()
        val native = FakeNativeRuntime()
        val bridge = bridge(directory, native)

        repeat(3) { cycle ->
            assertTrue(bridge.start(tun, mtu = 1400, socksPort = 1080 + cycle).isSuccess)
            assertTrue(tun.fileDescriptor.valid())
            assertTrue(native.lastConfig.orEmpty().contains("port: ${1080 + cycle}"))
            assertTrue(bridge.stop().isSuccess)
            assertTrue(tun.fileDescriptor.valid())
            assertFalse(bridge.isRunning())
            assertFalse(File(directory, "hev-socks5-tunnel.yml").exists())
        }

        assertEquals(3, native.starts)
        assertEquals(3, native.stops)
        assertEquals(0, native.activeWorkers)
        assertEquals(1, native.maximumWorkers)
        tun.close()
        directory.deleteRecursively()
    }

    private fun bridge(directory: File, native: FakeNativeRuntime) = HevTunBridge(
        runtimeDirectory = directory,
        nativeRuntime = native,
        ioDispatcher = Dispatchers.Unconfined,
        startupCheckDelayMillis = 0
    )

    private fun createTun(): ParcelFileDescriptor {
        val file = File.createTempFile("hev-bridge-test", ".tmp")
        file.deleteOnExit()
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)
    }

    private fun createTempDirectory(): File = Files.createTempDirectory("hev-bridge-test").toFile()
}
