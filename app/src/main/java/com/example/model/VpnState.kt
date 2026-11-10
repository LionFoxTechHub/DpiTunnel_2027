package com.example.model

enum class VpnStatus {
    DISCONNECTED,
    CONNECTING,
    TUNNELING,
    CONNECTED,
    STOPPING
}

enum class VpnStage(val label: String) {
    DISCONNECTED("Disconnected"),
    VALIDATING("Validating profile"),
    ESTABLISHING_TUN("Establishing VPN interface"),
    STARTING_GATEWAY("Starting SOCKS5 gateway"),
    STARTING_HEV("Starting HEV"),
    CONNECTING_PROXY("Connecting to HTTP proxy"),
    VERIFYING_DATA_PATH("Verifying TCP data path"),
    CONNECTED("Connected"),
    FAILED("Failed")
}

data class VpnState(
    val status: VpnStatus = VpnStatus.DISCONNECTED,
    val stage: VpnStage = VpnStage.DISCONNECTED,
    val httpConnectFlows: List<HttpConnectFlowState> = emptyList(),
    val activeProfile: TunnelProfile? = null,
    val connectedDurationSeconds: Long = 0L,
    val downloadSpeedBps: Long = 0L,
    val uploadSpeedBps: Long = 0L,
    val totalDownloadBytes: Long = 0L,
    val totalUploadBytes: Long = 0L,
    val currentVirtualIp: String = "10.8.0.2",
    val remoteServerIp: String = "185.199.108.153",
    val activeObfuscationSummary: String = "Inactive",
    val logs: List<LogEntry> = emptyList()
) {
    val isConnected: Boolean
        get() = status == VpnStatus.CONNECTED

    val isTransitioning: Boolean
        get() = status == VpnStatus.CONNECTING || status == VpnStatus.TUNNELING || status == VpnStatus.STOPPING

    val formattedDuration: String
        get() {
            val hrs = connectedDurationSeconds / 3600
            val mins = (connectedDurationSeconds % 3600) / 60
            val secs = connectedDurationSeconds % 60
            return if (hrs > 0) {
                String.format("%02d:%02d:%02d", hrs, mins, secs)
            } else {
                String.format("%02d:%02d", mins, secs)
            }
        }

    val formattedDownloadSpeed: String
        get() = formatSpeed(downloadSpeedBps)

    val formattedUploadSpeed: String
        get() = formatSpeed(uploadSpeedBps)

    val formattedTotalDownload: String
        get() = formatBytes(totalDownloadBytes)

    val formattedTotalUpload: String
        get() = formatBytes(totalUploadBytes)

    companion object {
        fun formatSpeed(bytesPerSec: Long): String {
            return when {
                bytesPerSec >= 1_048_576 -> String.format("%.2f MB/s", bytesPerSec / 1_048_576.0)
                bytesPerSec >= 1024 -> String.format("%.1f KB/s", bytesPerSec / 1024.0)
                else -> "$bytesPerSec B/s"
            }
        }

        fun formatBytes(bytes: Long): String {
            return when {
                bytes >= 1_073_741_824 -> String.format("%.2f GB", bytes / 1_073_741_824.0)
                bytes >= 1_048_576 -> String.format("%.1f MB", bytes / 1_048_576.0)
                bytes >= 1024 -> String.format("%.1f KB", bytes / 1024.0)
                else -> "$bytes B"
            }
        }
    }
}
