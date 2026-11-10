# Phase 1A — Connection State Semantics & Counter Meaning Report

## 1. Executive Summary
This document defines the precise semantics of all five VPN states in `VpnStatus` ([VpnState.kt:3-9](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/model/VpnState.kt#L3-L9)), the health verification promotion conditions, and the technical boundaries of what `CONNECTED` proves.

## 2. State Enum Definitions & Promotion Conditions

| Enum Constant (`VpnStatus`) | Trigger Condition | Execution Actions | Health Verification Status | Semantic Meaning |
| :--- | :--- | :--- | :--- | :--- |
| `DISCONNECTED` | Initial state or tunnel stopped | UI idle; foreground service stopped. | None. | Tunnel pipeline is inactive; no VPN routing rules applied. |
| `CONNECTING` | User initiates connection or network re-established | Service launched, foreground notification posted, local HTTP gateway started. | Starting components. | Establishing local SOCKS5 gateway and preparing TUN interface. |
| `TUNNELING` | `pfd` established; HEV native core running | Native worker thread active; listening for TUN IP traffic. | `checkHealth()` polling active. | Android TUN interface active; local SOCKS gateway listening; awaiting bidirectional traffic. |
| `CONNECTED` | `checkHealth()` reports `dataPathVerified = true` | Notification updated to live throughput; telemetry loop polling every 1s. | Verified `tx > 0L && rx > 0L`. | Local TUN-to-bridge pipeline active; bidirectional byte counts observed on native counters. |
| `STOPPING` | User clicks Disconnect or error tearing down native core | Cancelling telemetry coroutine; calling `activeEngine.stop()`; joining native thread. | Shutdown in progress. | Native worker thread joining; tearing down sockets and releasing TUN descriptor. |

## 3. Promotion Logic in Source Code
- **State Promotion Code:** [TunnelOrchestrator.kt:155-165](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/TunnelOrchestrator.kt#L155-L165):
  ```kotlin
  val health = engine.checkHealth()
  if (!health.isHealthy) {
      DpiVpnService.addLog(LogLevel.WARN, "HEALTH", "Degraded link: ${health.details}")
  } else if (health.dataPathVerified && _orchestratorState.value.status != VpnStatus.CONNECTED) {
      updateState { copy(status = VpnStatus.CONNECTED) }
      DpiVpnService.addLog(LogLevel.INFO, "HEALTH", "Bidirectional VPN traffic verified")
  }
  ```
- **Health Verification Criteria:** In `HttpProxyEngine.checkHealth()` ([HttpProxyEngine.kt:100-118](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/engine/HttpProxyEngine.kt#L100-L118)), `dataPathVerified` evaluates to `true` when native counters report `tx > 0L && rx > 0L` (non-zero bytes transferred across the native HEV bridge during the current session).

## 4. Measurement Location of Native Counters
- Native counters (`stat_tx_packets`, `stat_rx_packets`, `stat_tx_bytes`, `stat_rx_bytes` in `hev-socks5-tunnel.c:63-66`) measure raw IP packet bytes processed at the native TUN device interface (`hev_tunnel_write` and `hev_tunnel_read` loop). They measure data passing across the native TUN bridge itself, NOT traffic measured directly at the local SOCKS gateway socket interface or upstream TCP socket interface.

## 5. Mandatory Semantic Boundary
- **What `CONNECTED` Proves:** `CONNECTED` proves that the Android TUN descriptor is established, the HEV native core is running, the local SOCKS5 gateway is accepting connections, and at least 1 byte of data has been successfully written and read across the native TUN bridge during the current session.
- **What `CONNECTED` Does NOT Prove:** `CONNECTED` does NOT independently prove remote proxy authentication success, end-to-end internet reachability to arbitrary remote destinations, or bypass of censorship on a physical network without physical device integration testing (scheduled for Phase 1C).
