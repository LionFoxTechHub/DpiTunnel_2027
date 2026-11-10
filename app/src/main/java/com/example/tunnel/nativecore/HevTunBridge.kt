package com.example.tunnel.nativecore

import android.os.ParcelFileDescriptor
import hev.htproxy.TProxyService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

interface HevNativeRuntime {
    fun startService(configPath: String, tunFd: Int): Boolean
    fun stopService(): Boolean
    fun isRunning(): Boolean
    fun stats(): LongArray
}

private object JniHevNativeRuntime : HevNativeRuntime {
    override fun startService(configPath: String, tunFd: Int): Boolean =
        TProxyService.TProxyStartService(configPath, tunFd)

    override fun stopService(): Boolean = TProxyService.TProxyStopService()
    override fun isRunning(): Boolean = TProxyService.TProxyIsRunning()
    override fun stats(): LongArray = TProxyService.TProxyGetStats()
}

/**
 * Owns the Hev native-core lifecycle while borrowing Android's TUN descriptor.
 * The VpnService remains the descriptor owner and must close it only after stop() returns.
 */
class HevTunBridge(
    private val runtimeDirectory: File,
    private val nativeRuntime: HevNativeRuntime = JniHevNativeRuntime,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val startupCheckDelayMillis: Long = 200
) {
    private val instanceMutex = Mutex()
    private var tunDescriptor: ParcelFileDescriptor? = null
    private var configFile: File? = null
    private var started = false
    private var nativeMayBeRunning = false

    suspend fun start(tun: ParcelFileDescriptor, mtu: Int, socksPort: Int): Result<Unit> =
        withContext(ioDispatcher) {
            instanceMutex.withLock {
                if (started) return@withLock Result.failure(IllegalStateException("Hev is already running"))
                if (!tun.fileDescriptor.valid()) {
                    return@withLock Result.failure(IllegalArgumentException("TUN descriptor is closed"))
                }
                val config = try {
                    HevSocksConfigBuilder.build(mtu, socksPort)
                } catch (failure: IllegalArgumentException) {
                    return@withLock Result.failure(failure)
                }
                if (!runtimeDirectory.exists() && !runtimeDirectory.mkdirs()) {
                    return@withLock Result.failure(IllegalStateException("Cannot create native runtime directory"))
                }

                val file = File(runtimeDirectory, "hev-socks5-tunnel.yml")
                var nativeStartAttempted = false
                try {
                    file.writeText(config, Charsets.UTF_8)
                    nativeStartAttempted = true
                    nativeMayBeRunning = true
                    val accepted = nativeRuntime.startService(file.absolutePath, tun.fd)
                    if (!accepted) throw IllegalStateException("Hev rejected native startup")

                    // JNI reports successful thread creation immediately. Allow the worker to
                    // enter the core, then confirm that it has not exited on configuration error.
                    delay(startupCheckDelayMillis)
                    if (!nativeRuntime.isRunning()) {
                        throw IllegalStateException("Hev core exited during startup")
                    }

                    tunDescriptor = tun // borrowed; never detach or close it here
                    configFile = file
                    started = true
                    Result.success(Unit)
                } catch (failure: Exception) {
                    if (nativeStartAttempted) {
                        try {
                            if (!nativeRuntime.stopService()) {
                                failure.addSuppressed(IllegalStateException("Hev cleanup returned failure"))
                            } else {
                                nativeMayBeRunning = false
                            }
                        } catch (cleanupFailure: Throwable) {
                            if (cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
                        }
                    }
                    if (file.exists() && !file.delete()) {
                        configFile = file
                        failure.addSuppressed(IllegalStateException("Could not delete HEV config file"))
                    }
                    Result.failure(failure)
                } catch (failure: LinkageError) {
                    if (nativeStartAttempted) {
                        try {
                            if (!nativeRuntime.stopService()) {
                                failure.addSuppressed(IllegalStateException("Hev cleanup returned failure"))
                            } else {
                                nativeMayBeRunning = false
                            }
                        } catch (cleanupFailure: Throwable) {
                            if (cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
                        }
                    }
                    if (file.exists() && !file.delete()) {
                        configFile = file
                        failure.addSuppressed(IllegalStateException("Could not delete HEV config file"))
                    }
                    Result.failure(IllegalStateException("Hev native library could not be loaded", failure))
                }
            }
        }

    suspend fun stop(): Result<Unit> = withContext(ioDispatcher) {
        instanceMutex.withLock {
            if (!started && !nativeMayBeRunning) {
                val staleConfig = configFile
                if (staleConfig != null && staleConfig.exists() && !staleConfig.delete()) {
                    return@withLock Result.failure(IllegalStateException("Could not delete HEV config file"))
                }
                configFile = null
                tunDescriptor = null
                return@withLock Result.success(Unit)
            }
            try {
                if ((started || nativeMayBeRunning) && !nativeRuntime.stopService()) {
                    throw IllegalStateException("Hev native shutdown failed")
                }
                nativeMayBeRunning = false
                started = false
                tunDescriptor = null
                val file = configFile
                if (file != null && file.exists() && !file.delete()) {
                    return@withLock Result.failure(IllegalStateException("Could not delete HEV config file"))
                }
                configFile = null
                Result.success(Unit)
            } catch (failure: Exception) {
                Result.failure(failure)
            } catch (failure: LinkageError) {
                Result.failure(IllegalStateException("Hev native shutdown could not be called", failure))
            }
        }
    }

    suspend fun isRunning(): Boolean = withContext(ioDispatcher) {
        instanceMutex.withLock {
            if (!started) false else nativeRuntime.isRunning()
        }
    }

    suspend fun stats(): LongArray? = withContext(ioDispatcher) {
        instanceMutex.withLock {
            if (!started) return@withLock null
            nativeRuntime.stats().takeIf { it.size == 4 }
        }
    }
}
