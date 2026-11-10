package com.example.service

import android.os.ParcelFileDescriptor
import com.example.model.TunnelProfile
import com.example.model.VpnStage
import com.example.tunnel.payload.PayloadBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Production boundary for validating a profile, acquiring TUN, starting, and releasing resources. */
class VpnConnectionSession(
    private val establishTun: suspend (TunnelProfile) -> ParcelFileDescriptor?,
    private val startTunnel: suspend (TunnelProfile, ParcelFileDescriptor) -> Result<Unit>,
    private val stopTunnel: suspend (String) -> Unit,
    private val onTunEstablished: (ParcelFileDescriptor) -> Unit = {},
    private val onTunClosed: () -> Unit = {},
    private val onStageChanged: (VpnStage) -> Unit = {}
) {
    private var activeTun: ParcelFileDescriptor? = null
    private var pipelineStarted = false

    suspend fun connect(profile: TunnelProfile) {
        onStageChanged(VpnStage.VALIDATING)
        try {
            val validation = PayloadBuilder.validateHttpConnectPayload(profile.dpiTweak.httpPayload)
            if (!validation.isValid) {
                throw IllegalArgumentException(
                    "Invalid HTTP CONNECT payload: ${validation.issues.joinToString("; ")}"
                )
            }

            var acquiredTun: ParcelFileDescriptor? = null
            try {
                onStageChanged(VpnStage.ESTABLISHING_TUN)
                currentCoroutineContext().ensureActive()
                acquiredTun = establishTun(profile)
                    ?: throw IllegalStateException("Failed to establish TUN interface")
                currentCoroutineContext().ensureActive()
                activeTun = acquiredTun
                onTunEstablished(acquiredTun)
                onStageChanged(VpnStage.STARTING_GATEWAY)
                pipelineStarted = true
                startTunnel(profile, acquiredTun).exceptionOrNull()?.let { throw it }
            } catch (failure: Throwable) {
                onStageChanged(if (failure is CancellationException) VpnStage.DISCONNECTED else VpnStage.FAILED)
                val cleanupFailure = withContext(NonCancellable) {
                    cleanup("Connection startup failed", acquiredTun)
                }
                if (cleanupFailure != null && cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
                if (failure is CancellationException) throw failure
                throw failure
            }
        } catch (failure: Throwable) {
            if (failure !is CancellationException) onStageChanged(VpnStage.FAILED)
            throw failure
        }
    }

    suspend fun disconnect(reason: String) {
        val failure = withContext(NonCancellable) { cleanup(reason, null) }
        if (failure != null) {
            onStageChanged(VpnStage.FAILED)
            throw failure
        }
        onStageChanged(VpnStage.DISCONNECTED)
    }

    private suspend fun cleanup(reason: String, uncommittedTun: ParcelFileDescriptor?): Throwable? {
        val tun = activeTun ?: uncommittedTun
        var failure: Throwable? = null
        if (pipelineStarted || tun != null) {
            try {
                stopTunnel(reason)
            } catch (stopFailure: Throwable) {
                failure = stopFailure
            }
        }
        if (failure != null) {
            activeTun = tun
            pipelineStarted = true
            return failure
        }
        pipelineStarted = false
        if (tun != null) {
            try {
                tun.close()
                activeTun = null
                onTunClosed()
            } catch (closeFailure: Throwable) {
                activeTun = tun
                failure = closeFailure
            }
        } else {
            activeTun = null
        }
        return failure
    }
}
