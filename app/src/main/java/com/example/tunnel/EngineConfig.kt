package com.example.tunnel

import android.os.ParcelFileDescriptor
import com.example.model.TunnelProfile

data class EngineConfig(
    val profile: TunnelProfile,
    val tunFd: ParcelFileDescriptor,
    val mtu: Int = 1400,
    val enableIpv6: Boolean = false,
    val dnsServers: List<String> = emptyList(),
    val appPackageName: String = "com.lionfoxtech.DpiTunnel"
)

data class HealthCheckResult(
    val isHealthy: Boolean,
    val latencyMs: Long,
    val details: String
)
