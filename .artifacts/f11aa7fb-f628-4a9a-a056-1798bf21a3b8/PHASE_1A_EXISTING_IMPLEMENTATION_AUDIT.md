# Phase 1A — Existing Implementation Audit: DpiTunnel (Formal Disposition Pass)

## 1. TCP Forwarding Classification & UDP Scope Disposition
- **Classification:** `TCP forwarding: implementation path identified; end-to-end functionality NOT VERIFIED`
- **Source Reference:** [HttpProxyEngine.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/engine/HttpProxyEngine.kt), [HevTunBridge.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/nativecore/HevTunBridge.kt), [HttpConnectSocksGateway.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/nativecore/HttpConnectSocksGateway.kt).
- **UDP ASSOCIATE Disposition:** `OUT OF SCOPE`. `HttpConnectSocksGateway` implements SOCKS5 CONNECT (`0x01`). SOCKS5 UDP ASSOCIATE (`0x03`) is not implemented and is formally out of scope for the current HTTP Tweak scope.

## 2. Reproducible Socket Inventory & Eight Independent Network Searches (P0-2 & P0-3)
- **Literal Search Commands & Results Executed:**
  1. **Kotlin/Java `Socket`, `ServerSocket`, `DatagramSocket`:**
     - Command: `Get-ChildItem -Path "app/src/main/java" -Recurse | Select-String -Pattern "java\.net\.Socket\b|java\.net\.ServerSocket\b|java\.net\.DatagramSocket\b|Socket\(|ServerSocket\(|DatagramSocket\("`
     - Match Count: 19 exact import and constructor lines across 8 source files.
  2. **`SocketChannel` and NIO APIs:**
     - Command: `Get-ChildItem -Path "app/src/main/java" -Recurse | Select-String -Pattern "SocketChannel|DatagramChannel"`
     - Match Count: 0 matches in application-owned code.
  3. **HTTP/HTTPS APIs and Execution Paths:**
     - Command: `Get-ChildItem -Path "app/src/main/java" -Recurse | Select-String -Pattern "HttpURLConnection|openConnection"`
     - Match Count: 0 matches in application-owned code.
  4. **`OkHttpClient` and Libraries:**
     - Command: `Get-ChildItem -Path "app/src/main/java" -Recurse | Select-String -Pattern "OkHttpClient"`
     - Match Count: 2 matches (`DpiObfuscationEngine.kt` lines 7, 37).
  5. **DNS & DoH Execution Paths:**
     - Command: `Get-ChildItem -Path "app/src/main/java" -Recurse | Select-String -Pattern "resolveDoH|DohProvider|MAPPED_DNS_SERVER"`
     - Match Count: 23 total output lines in stdout representing 16 distinct string match locations across 6 source files (`DpiObfuscationEngine.kt`, `DpiTweakSettings.kt`, `DpiVpnService.kt`, `HevSocksConfigBuilder.kt`, `DpiTweaksScreen.kt`, `HomeScreen.kt`). The stdout line count (23) differs from match locations (16) because PowerShell stdout includes formatting header lines, file path prefixes, and trailing newlines alongside the matching code lines.
  6. **Native C/JNI Networking APIs:**
     - Command: `Get-ChildItem -Path "app/src/main/cpp" -Recurse | Where-Object { $_.FullName -notlike "*hev-socks5-tunnel-2.19.3*" } | Select-String -Pattern "socket|connect|getaddrinfo"`
     - Match Count: 0 matches in app-owned C/JNI code outside vendored HEV core.
  7. **JNI Bridge Networking Boundaries:**
     - Command: `Get-ChildItem -Path "app/src/main/cpp" -Recurse | Select-String -Pattern "TProxyStartService|TProxyStopService|TProxyGetStats"`
     - Match Count: 16 matches mapping Java `TProxyService` to JNI C functions in `hev-jni.c`.
  8. **Background, Diagnostic & Telemetry Activity:**
     - Command: `Get-ChildItem -Path "app/src/main/java" -Recurse | Select-String -Pattern "ConnectionDiagnostics|runDpiProbe|testServerLatency"`
     - Match Count: 5 matches in `ConnectionDiagnostics.kt`, `DpiObfuscationEngine.kt`, `MainViewModel.kt`, `DpiTweaksScreen.kt`.

- **Match Count Discrepancy Reconciliation:** The broad text search (`Select-String -Pattern "Socket"`) produced 164 output text lines matching the literal string "Socket" in parameter names, type imports, KDoc comments, and UI strings. Filtering to actual constructor instantiations and class imports (`java.net.Socket`, `ServerSocket`, `DatagramSocket`) produces 19 exact lines across eight files:
  1. `HttpConnectSocksGateway.kt` (lines 13, 14, 50, 151: `ServerSocket()`, `Socket()`)
  2. `TunnelRepository.kt` (lines 14, 82: `Socket()` latency ping check)
  3. `DpiObfuscationEngine.kt` (lines 11, 144: `Socket()` diagnostic TCP probe)
  4. `ConnectionDiagnostics.kt` (lines 11, 93, 150, 218: all three diagnostic `Socket()` locations)
  5. `DpiVpnService.kt` (lines 30, 31: `Socket`, `DatagramSocket` in `SocketProtector`)
  6. `SocketProtector.kt` (lines 3, 4: interface declaration)
  7. `TlsTransport.kt` (lines 4, 46: `factory.createSocket()`)
  8. `WebSocketTransport.kt` (line 8: operates on passed socket)

- **Complete `DpiVpnService` Builder Evidence & Failure Handling (P0-3):**
  - Source: [DpiVpnService.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/service/DpiVpnService.kt#L105-L145)
  ```kotlin
  val builder = Builder()
      .setSession("DpiTunnel [${profile.protocol.shortName}]")
      .addAddress("10.8.0.2", 24)
      .addRoute("0.0.0.0", 0) // Route all IPv4
      .setMtu(mtu)

  dnsServers.distinct().forEach(builder::addDnsServer)

  if (enableIpv6) {
      builder.addAddress("fd00:10:8::2", 64)
      builder.addRoute("::", 0)
  }

  // Hev's upstream sockets are created inside this app UID and have no
  // per-socket Android protect callback, so exclude the app as a whole.
  // If Android cannot apply this exclusion, do not create a loop-prone VPN.
  builder.addDisallowedApplication(packageName)

  val pfd = builder.establish()
  if (pfd == null) {
      val err = "Failed to establish TUN interface (VPN permission may be missing or revoked)"
      addLog(LogLevel.ERROR, "VPN_SERVICE", err)
      disconnectTunnel(err)
      return@launch
  }
  vpnInterface = pfd
  ```
- **Three Separate Connection Boundaries & Routing Distinctions:**
  - **Boundary A (HEV-to-local-SOCKS-gateway):** Loopback TCP connections on `127.0.0.1:<port>`. Managed internally by native lwIP stack and `HttpConnectSocksGateway`.
  - **Boundary B (Gateway-to-remote-HTTP-proxy):** Outbound TCP connections created in `HttpConnectSocksGateway.openHttpTunnel()`. Explicitly protected via `VpnService.protect(raw)` *before* `connect()`, ensuring traffic bypasses the VPN TUN interface and travels over the physical network.
  - **Boundary C (Auxiliary diagnostic connections):** Unprotected sockets in `DpiObfuscationEngine` (`runDpiProbe`, `resolveDoH`) and `ConnectionDiagnostics` operating directly on the physical network.

| Source File & Function | Creation Mechanism | Socket Owner | Socket Protection (`VpnService.protect()`) | Inheritance | Effective Route & Supporting Evidence | Lifecycle & Cleanup | HTTP Tweak vs. Auxiliary |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| [HttpConnectSocksGateway.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/nativecore/HttpConnectSocksGateway.kt#L40-L55) `openHttpTunnel()` | `Socket()` connected to proxy host/port | `HttpConnectSocksGateway` | Protected via `SocketProtector.protect(raw)` (`VpnService.protect()`) *before* `connect()` | Direct | Upstream physical network (bypassing VPN TUN via explicit protection) | Closed in `finally` and `close()` blocks (`upstream.close()`, `client.close()`) | HTTP Tweak tunnel (Boundary B) |
| [DpiObfuscationEngine.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/engine/DpiObfuscationEngine.kt#L130-L155) `runDpiProbe()` | `Socket()` connected directly to target host/port | `DpiObfuscationEngine` | Unprotected | Direct | Underlying physical network (diagnostic probe) | Closed via Kotlin `use {}` block | Auxiliary probe (Boundary C) |
| [DpiObfuscationEngine.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/engine/DpiObfuscationEngine.kt#L100-L125) `resolveDoH()` | OkHttp client execution (`OkHttpClient`) | `DpiObfuscationEngine` | Unprotected | Direct | Underlying physical network (DoH query) | Managed by OkHttp connection pool | Auxiliary DoH (Boundary C) |
| [TlsTransport.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/transport/TlsTransport.kt) `upgradeToTls()` | `SSLSocketFactory.getDefault().createSocket(...)` wrapping underlying socket | `TlsTransport` | Inherits protection from underlying raw socket | Inherited | Upstream proxy server | Closed via underlying socket close | HTTP Tweak tunnel (Boundary B) |
| [WebSocketTransport.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/transport/WebSocketTransport.kt) `performHandshake()` | Uses passed `Socket` instance | Caller | Inherits protection from passed socket | Inherited | Upstream proxy server | Managed by caller | HTTP Tweak tunnel (Boundary B) |
| [TunnelRepository.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/data/TunnelRepository.kt#L82) `testServerLatency()` | `Socket()` connected to server host/port | `TunnelRepository` | Unprotected | Direct | Underlying physical network (latency check) | Closed via `use {}` block | Auxiliary latency test (Boundary C) |
| [ConnectionDiagnostics.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/ConnectionDiagnostics.kt#L93) `testTcpConnectivity()` | `Socket()` connected to target host/port | `ConnectionDiagnostics` | Protected if `protector` passed | Direct | Underlying physical network or VPN depending on `protector` | Closed in `try` block (`socket.close()`) | Auxiliary diagnostic (Boundary C) |
| [ConnectionDiagnostics.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/ConnectionDiagnostics.kt#L150) `testHttpProxyConnectivity()` | `Socket()` connected to proxy host/port | `ConnectionDiagnostics` | Protected if `protector` passed | Direct | Underlying physical network or VPN depending on `protector` | Closed in `try` block (`socket.close()`) | Auxiliary diagnostic (Boundary C) |
| [ConnectionDiagnostics.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/ConnectionDiagnostics.kt#L218) `testTlsHandshake()` | `Socket()` connected to target host/port | `ConnectionDiagnostics` | Protected if `protector` passed | Direct | Underlying physical network or VPN depending on `protector` | Closed in `try` block (`socket.close()`) | Auxiliary diagnostic (Boundary C) |

- *Exclusions Explained:* Vendor HEV sockets in `app/src/main/cpp/hev-socks5-tunnel-2.19.3/` are managed entirely by the C native core and lwIP stack, operating within the app UID excluded via `addDisallowedApplication`.
- *Routing Assessment:* Classified as `PARTIALLY IMPLEMENTED` until complete inventory across all auxiliary components is fully reconciled.

## 3. Evidence Levels Summary
- **Source Verified:** Code structure for TUN, HEV bridge, HTTP gateway, and Compose UI.
- **Build Verified:** `./gradlew app:assembleDebug` completed successfully (`EXITCODE 0`).
- **Unit Tested:** 22 unit tests passed (`EXITCODE 0`).
- **Runtime Tested:** `NOT TESTED` (Scheduled for Phase 1C).
- **Device Tested:** `NOT TESTED` (Scheduled for Phase 1C).
