# Phase 1A — Network Execution Path & API Inventory Report

## 1. Executive Summary
This document provides a reproducible, literal inventory of all networking APIs, execution paths, dependencies, background diagnostics, and socket operations across the Kotlin application layer and vendored C native core.

## 2. Eight Independent PowerShell Search Execution Records & Results

| Search # & Category | Literal Command Executed | Exit Code | Match Count | Raw Output Reconciliation & Notes |
| :--- | :--- | :--- | :--- | :--- |
| **Search 1: Kotlin/Java Sockets** | `Get-ChildItem -Path "app/src/main/java" -Recurse \| Select-String -Pattern "java\.net\.Socket\b\|java\.net\.ServerSocket\b\|java\.net\.DatagramSocket\b\|Socket\(\|ServerSocket\(\|DatagramSocket\("` | `0` | 19 lines | Filtered imports & constructors across 8 files (`HttpConnectSocksGateway.kt`, `TunnelRepository.kt`, `DpiObfuscationEngine.kt`, `ConnectionDiagnostics.kt`, `DpiVpnService.kt`, `SocketProtector.kt`, `TlsTransport.kt`, `WebSocketTransport.kt`). |
| **Search 2: NIO Channels** | `Get-ChildItem -Path "app/src/main/java" -Recurse \| Select-String -Pattern "SocketChannel\|DatagramChannel"` | `0` | 0 lines | No Java NIO SocketChannel or DatagramChannel usage in app code. |
| **Search 3: HTTP/HTTPS APIs** | `Get-ChildItem -Path "app/src/main/java" -Recurse \| Select-String -Pattern "HttpURLConnection\|openConnection"` | `0` | 0 lines | No standard `HttpURLConnection` or `openConnection` usage in app code. |
| **Search 4: OkHttp Library** | `Get-ChildItem -Path "app/src/main/java" -Recurse \| Select-String -Pattern "OkHttpClient"` | `0` | 2 lines | `DpiObfuscationEngine.kt` lines 7, 37. Used exclusively for DoH resolution (`resolveDoH`). |
| **Search 5: DNS & DoH** | `Get-ChildItem -Path "app/src/main/java" -Recurse \| Select-String -Pattern "resolveDoH\|DohProvider\|MAPPED_DNS_SERVER"` | `0` | 23 raw lines / 16 match locations | 23 raw stdout lines represent 16 distinct code locations across 6 files (`DpiObfuscationEngine.kt`, `DpiTweakSettings.kt`, `DpiVpnService.kt`, `HevSocksConfigBuilder.kt`, `DpiTweaksScreen.kt`, `HomeScreen.kt`). |
| **Search 6: App C Native Sockets** | `Get-ChildItem -Path "app/src/main/cpp" -Recurse \| Where-Object { $_.FullName -notlike "*hev-socks5-tunnel-2.19.3*" } \| Select-String -Pattern "socket\|connect\|getaddrinfo"` | `0` | 0 lines | 0 socket/connect calls in app C code outside vendored HEV core. |
| **Search 7: JNI Bridge Boundaries** | `Get-ChildItem -Path "app/src/main/cpp" -Recurse \| Select-String -Pattern "TProxyStartService\|TProxyStopService\|TProxyGetStats"` | `0` | 16 lines | Maps `TProxyService.java` native methods to `hev-jni.c` functions (`native_start_service`, `native_stop_service`, `native_get_stats`). |
| **Search 8: Background & Diagnostics** | `Get-ChildItem -Path "app/src/main/java" -Recurse \| Select-String -Pattern "ConnectionDiagnostics\|runDpiProbe\|testServerLatency"` | `0` | 5 lines | Active in `ConnectionDiagnostics.kt`, `DpiObfuscationEngine.kt`, `MainViewModel.kt`, `DpiTweaksScreen.kt`. |

## 3. Discrepancy Reconciliation (164 Raw Text Lines vs. 19 Exact Socket Imports/Instantiations)
- **Broad Search:** `Select-String -Pattern "Socket"` across `app/src/main/java` returned 164 raw stdout lines. These 164 lines include parameter names (e.g. `socketProtector`), type imports, interface declarations (`SocketProtector`), KDoc comments, and UI strings (e.g. "Inject custom HTTP headers before tunnel socket negotiation").
- **Narrow Search:** Restricting to actual constructors and class imports (`java.net.Socket`, `ServerSocket`, `DatagramSocket`) produces exactly 19 lines across 8 files.

## 4. Complete Application Socket Inventory & Boundary Mapping

| Location / File | Function / Context | Socket API / Type | Protection Applied? | Network Boundary | Effective Route |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `HttpConnectSocksGateway.kt:50` | `start()` local listener | `ServerSocket()` | None (Local Loopback) | Boundary A (HEV-to-Gateway) | Bound to `127.0.0.1:<dynamic_port>` on loopback interface. |
| `HttpConnectSocksGateway.kt:151` | `openHttpTunnel()` upstream | `Socket()` | `protector.protect(raw)` *before* `connect()` | Boundary B (Gateway-to-Proxy) | Protected; routes over physical cellular/Wi-Fi network bypassing VPN. |
| `TlsTransport.kt:46` | `upgradeToTls()` | `SSLSocketFactory.createSocket()` wrapping raw socket | Inherited from raw socket | Boundary B (Gateway-to-Proxy) | Routes over physical network via wrapped protected socket. |
| `WebSocketTransport.kt:32` | `performHandshake()` | Uses passed `Socket` | Inherited from passed socket | Boundary B (Gateway-to-Proxy) | Routes over physical network via passed protected socket. |
| `DpiObfuscationEngine.kt:144` | `runDpiProbe()` | `Socket()` | Unprotected | Boundary C (Auxiliary Probe) | Routes over physical network (app UID excluded via `addDisallowedApplication`). |
| `DpiObfuscationEngine.kt:37` | `resolveDoH()` | `OkHttpClient` | Unprotected | Boundary C (Auxiliary DoH) | Routes over physical network (app UID excluded via `addDisallowedApplication`). |
| `TunnelRepository.kt:82` | `testServerLatency()` | `Socket()` | Unprotected | Boundary C (Auxiliary Latency) | Routes over physical network (app UID excluded via `addDisallowedApplication`). |
| `ConnectionDiagnostics.kt:93` | `testTcpConnectivity()` | `Socket()` | Protected if `protector` passed | Boundary C (Auxiliary Diagnostic) | Physical network if protected; VPN TUN if unprotected. |
| `ConnectionDiagnostics.kt:150` | `testHttpProxyConnectivity()` | `Socket()` | Protected if `protector` passed | Boundary C (Auxiliary Diagnostic) | Physical network if protected; VPN TUN if unprotected. |
| `ConnectionDiagnostics.kt:218` | `testTlsHandshake()` | `Socket()` | Protected if `protector` passed | Boundary C (Auxiliary Diagnostic) | Physical network if protected; VPN TUN if unprotected. |
