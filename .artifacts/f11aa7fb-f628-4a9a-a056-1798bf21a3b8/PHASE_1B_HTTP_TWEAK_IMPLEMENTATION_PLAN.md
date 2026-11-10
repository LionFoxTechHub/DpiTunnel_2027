# Phase 1B — Controlled HTTP Tweak Implementation Package & Progression Plan

## 1. Executive Summary & Purpose
This document specifies the Phase 1B implementation package for adding controlled HTTP Custom / HTTP Tweak functionality to DpiTunnel once Phase 1A is accepted and explicit user approval is granted.

## 2. Feature Classification & Implementation Status

| Feature Component | Sub-Feature / Detail | Current Status | Classification | Planned Phase 1B Action |
| :--- | :--- | :--- | :--- | :--- |
| **HTTP Proxy Config** | Server Host & Port validation | Implemented | IMPLEMENTED AND VERIFIED | Maintain strict validation (1..65535, non-blank host). |
| **CONNECT Header Injection** | Payload template token evaluation | Implemented | IMPLEMENTED AND VERIFIED | `PayloadBuilder` replaces `[host]`, `[port]`, `[bug_host]`, `[crlf]`, `[raw]`, `[auth]`. |
| **Proxy Authentication** | Basic Auth header generation | Implemented | IMPLEMENTED AND VERIFIED | Encodes `username:password` when present. |
| **Payload Segment Pacing** | Micro-delay injection (`Thread.sleep`) | Implemented | IMPLEMENTED BUT NOT VERIFIED | Pacing split segments during HTTP CONNECT handshake. |
| **TLS Proxy Transport** | SSLSocket wrapping with SNI | Implemented | IMPLEMENTED AND VERIFIED | Upgrades raw socket when `proxyTlsEnabled` is true. |
| **WebSocket Framing** | RFC 6455 client upgrade handshake | Implemented | IMPLEMENTED BUT NOT VERIFIED | WebSocket upgrade headers over connected proxy socket. |
| **Local SOCKS5 Gateway** | SOCKS5 CONNECT (`0x01`) adapter | Implemented | IMPLEMENTED AND VERIFIED | `HttpConnectSocksGateway` translates SOCKS5 CONNECT flows to HTTP CONNECT. |
| **SOCKS5 UDP ASSOCIATE** | UDP proxying (`0x03`) | Not Implemented | OUT OF SCOPE | Formally out of scope for HTTP Tweak baseline. |
| **Socket Protection** | `VpnService.protect()` before `connect()` | Implemented | IMPLEMENTED AND VERIFIED | Ensures upstream proxy sockets bypass VPN TUN interface. |
| **State Machine Promotion** | `TUNNELING` -> `CONNECTED` on `tx>0 && rx>0` | Implemented | IMPLEMENTED AND VERIFIED | Promotes status when non-zero traffic is observed. |
| **ByeDPI Integration** | ByeDPI native engine | Not Implemented | DEFERRED / OUT OF SCOPE | Deferred; not a current architectural dependency. |

## 3. Incremental Implementation Package Steps (Phase 1B Execution Sequence)
1. **Step 1B.1 — Lint Defect Remediation:** Replace API 26 `java.util.Base64.getEncoder()` in `PayloadBuilder.kt` and `WebSocketTransport.kt` with `android.util.Base64` or Kotlin standard library compatibility methods compatible with `minSdk 24`. Add permission check annotations to manifest for foreground service type.
2. **Step 1B.2 — Telemetry Completion Barrier:** Refactor `TunnelOrchestrator.stopTunnelInternal()` to use `telemetryJob?.cancelAndJoin()` ensuring coroutine cancellation completes before invoking native bridge `stop()`.
3. **Step 1B.3 — Extended Gateway Unit Tests:** Expand unit test coverage for `HttpConnectSocksGateway` using local mock HTTP proxy servers to verify header evaluation, Basic Auth encoding, and SOCKS5 reply codes without remote network access.
4. **Step 1B.4 — Controlled HTTP Tweak Verification:** Verify HTTP CONNECT tunnel handshake end-to-end on local loopback before Phase 1C device deployment.
