# Phase 1A — VPN Routing, Socket Protection & UID Exclusion Report

## 1. Executive Summary
This report analyzes the Android VPN routing configuration, per-socket protection mechanisms (`VpnService.protect()`), and application process UID exclusion (`addDisallowedApplication(packageName)`).

## 2. VPN Builder Configuration & Call-Site Evidence
- **Source Reference:** [DpiVpnService.kt:105-145](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/service/DpiVpnService.kt#L105-L145)
- **Builder Calls:**
  ```kotlin
  val builder = Builder()
      .setSession("DpiTunnel [${profile.protocol.shortName}]")
      .addAddress("10.8.0.2", 24)
      .addRoute("0.0.0.0", 0) // Route all IPv4 traffic into TUN
      .setMtu(mtu)

  dnsServers.distinct().forEach(builder::addDnsServer)

  if (enableIpv6) {
      builder.addAddress("fd00:10:8::2", 64)
      builder.addRoute("::", 0)
  }

  builder.addDisallowedApplication(packageName)
  val pfd = builder.establish()
  ```

## 3. Distinction Between App UID Exclusion and Per-Socket Protection
1. **Application UID Exclusion (`builder.addDisallowedApplication(packageName)`):**
   - **Mechanism:** Asks the Android Linux kernel netfilter system to exclude all network sockets created by process UID `com.lionfoxtech.DpiTunnel` from the VPN TUN routing table rules.
   - **Purpose:** Prevents native C sockets created by HEV (which run within the app process) from having their outbound packets routed back into the TUN interface, which would create a circular VPN routing loop.
   - **Scope:** Applies process-wide to all sockets spawned by `DpiTunnel` unless overridden.

2. **Per-Socket Protection (`VpnService.protect(socket)`):**
   - **Mechanism:** Explicitly calls native Android OS `VpnService.protect(fd)` on a specific Java/Kotlin `Socket` or file descriptor. This binds the socket descriptor directly to the underlying physical network interface (e.g. `wlan0` or `rmnet0`), bypassing the VPN routing policy.
   - **Purpose:** Ensures upstream proxy connections created by `HttpConnectSocksGateway.openHttpTunnel()` bypass the TUN interface regardless of process UID exclusion policies.
   - **Call Site Evidence:** [HttpConnectSocksGateway.kt:151-155](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/nativecore/HttpConnectSocksGateway.kt#L151-L155):
     ```kotlin
     val raw = Socket()
     if (!protector.protect(raw)) {
         raw.close()
         throw IOException("Could not protect outbound proxy socket")
     }
     raw.connect(InetSocketAddress(profile.serverHost, profile.serverPort), 8_000)
     ```

## 4. Reconciled Routing Across Three Connection Boundaries
- **Boundary A (HEV-to-Local-SOCKS-Gateway):** Operates on loopback `127.0.0.1:<port>`. Traffic stays local to the device network stack.
- **Boundary B (Gateway-to-Remote-Proxy):** Operates on physical cellular/Wi-Fi interface via explicit `VpnService.protect(raw)` AND process UID exclusion. Bypasses VPN TUN interface.
- **Boundary C (Auxiliary Diagnostic Connections):** Operates on physical network via process UID exclusion (and conditional `protect()` when `protector` argument is provided).
