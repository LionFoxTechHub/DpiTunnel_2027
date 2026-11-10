# Phase 1A — Architecture Proposal: DpiTunnel (Formal Disposition Pass)

## 1. Component Responsibilities & State Machine Overview
- **`DpiVpnService`:** Manages `android.net.VpnService` lifecycle, notification foreground state, TUN file descriptor creation via `Builder()`, and socket loop prevention using `addDisallowedApplication(packageName)`. Implements `SocketProtector` to protect outbound proxy sockets.
- **`TunnelOrchestrator`:** Central orchestrator managing connection state machine transitions:
  - `VpnStatus.DISCONNECTED` (Initial state)
  - `VpnStatus.CONNECTING` (Starting services and local gateway)
  - `VpnStatus.TUNNELING` (TUN interface established; executing background health verification `checkHealth()`)
  - `VpnStatus.CONNECTED` (Bidirectional data flow verified)
  - `VpnStatus.STOPPING` (Tearing down engines and sockets)
  *(Note: `VERIFYING` does not exist as a separate enum constant; health verification occurs during the `TUNNELING` state before state promotion to `CONNECTED`.)*
- **`HttpProxyEngine`:** Implements `TunnelEngine` for the HTTP Custom protocol. Coordinates `HevTunBridge` and `HttpConnectSocksGateway`.
- **`HevTunBridge`:** Kotlin JNI wrapper bridging Android's TUN descriptor to the native `hev-socks5-tunnel` core (`TProxyService`). Generates runtime YAML configuration (`HevSocksConfigBuilder`).
- **`HttpConnectSocksGateway`:** Local SOCKS5 server listening on `127.0.0.1:<dynamic_port>`. Translates local SOCKS5 CONNECT requests from the HEV core into upstream HTTP CONNECT tunnels with custom header/payload injection (`PayloadBuilder`).

## 2. Data Flow & Socket Ownership
1. Application traffic on the device is intercepted by the Android TUN interface (`10.8.0.2/24`, route `0.0.0.0/0`).
2. Captured IP packets are passed via `pfd.fd` to the native HEV SOCKS5 tunnel C library (`hev-socks5-tunnel.c`).
3. The native lwIP stack processes packets and establishes SOCKS5 TCP flows directed to the local SOCKS5 gateway on `127.0.0.1`.
4. `HttpConnectSocksGateway` accepts SOCKS5 connections, opens outbound `Socket()` instances to the remote proxy server, calls `VpnService.protect(socket)` on each socket *before* `connect()`, evaluates custom HTTP CONNECT templates (`PayloadBuilder`), transmits payload segments with optional pacing (`Thread.sleep`), and relays bidirectionally.

## 3. Lifecycle, Routing Boundaries & Failure Handling
- **Routing Boundaries:** Upstream proxy sockets bypass the VPN TUN interface via explicit `VpnService.protect()` calls and app process UID exclusion (`addDisallowedApplication`). Auxiliary diagnostic sockets (`DpiObfuscationEngine`, `TunnelRepository`) operate on the underlying network directly.
- **Failure Handling:** If engine startup or post-launch health verification (`checkHealth()`) fails, `TunnelOrchestrator` halts active components, tears down `HevTunBridge` and `HttpConnectSocksGateway`, closes `pfd`, and reverts state to `DISCONNECTED`.
