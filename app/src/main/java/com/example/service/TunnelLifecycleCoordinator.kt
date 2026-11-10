package com.example.service

import com.example.model.TunnelProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Serializes connection, disconnection, replacement, and destruction. A new request cancels the
 * in-flight startup immediately; its rollback finishes under the mutex before another operation.
 */
class TunnelLifecycleCoordinator(
    parentScope: CoroutineScope,
    private val start: suspend (TunnelProfile) -> Unit,
    private val stop: suspend (String) -> Unit,
    private val onFailure: (Throwable) -> Unit = {},
    private val onDestroyed: suspend () -> Unit = {},
    dispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val lifecycleJob = SupervisorJob(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + lifecycleJob + dispatcher)
    private val lifecycleMutex = Mutex()
    private val requestLock = Any()

    private var generation = 0L
    private var activeStartup: Job? = null
    private var destroyed = false

    fun connect(profile: TunnelProfile): Job? {
        val token = synchronized(requestLock) {
            if (destroyed) return null
            generation++
            activeStartup?.cancel(CancellationException("Connection replaced"))
            generation
        }

        return scope.launch {
            lifecycleMutex.withLock {
                if (!isCurrent(token)) return@withLock
                val operation = currentCoroutineContext()[Job]!!
                synchronized(requestLock) { activeStartup = operation }
                try {
                    currentCoroutineContext().ensureActive()
                    stop("Preparing connection replacement")
                    start(profile)
                } catch (failure: Throwable) {
                    withContext(NonCancellable) {
                        try {
                            stop(if (failure is CancellationException) "Startup cancelled" else "Startup failed")
                        } catch (cleanupFailure: Throwable) {
                            if (cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
                        }
                    }
                    if (failure !is CancellationException) onFailure(failure)
                    throw failure
                } finally {
                    synchronized(requestLock) {
                        if (activeStartup === operation) activeStartup = null
                    }
                }
            }
        }
    }

    fun disconnect(reason: String): Job {
        val token = synchronized(requestLock) {
            if (destroyed) return scope.launch { }
            generation++
            activeStartup?.cancel(CancellationException("Disconnect requested: $reason"))
            generation
        }
        return scope.launch {
            lifecycleMutex.withLock {
                if (isCurrent(token)) {
                    try {
                        stop(reason)
                    } catch (failure: Throwable) {
                        onFailure(failure)
                    }
                }
            }
        }
    }

    /** Marks the coordinator closed synchronously and returns a job for its serialized cleanup. */
    fun destroy(): Job {
        synchronized(requestLock) {
            if (destroyed) return scope.launch { }
            destroyed = true
            generation++
            activeStartup?.cancel(CancellationException("Service destroyed"))
        }
        return scope.launch {
            lifecycleMutex.withLock {
                try {
                    stop("Service destroyed")
                } catch (failure: Throwable) {
                    onFailure(failure)
                } finally {
                    try {
                        onDestroyed()
                    } finally {
                        lifecycleJob.cancel()
                    }
                }
            }
        }
    }

    private fun isCurrent(token: Long): Boolean =
        synchronized(requestLock) { !destroyed && generation == token }
}
