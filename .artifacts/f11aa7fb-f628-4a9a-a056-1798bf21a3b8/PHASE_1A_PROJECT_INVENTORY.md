# Phase 1A — Project Inventory: DpiTunnel (Formal Disposition Pass)

## 1. Project & Application Identity
- **Project Name:** DpiTunnel (LionFoxTechHub DpiTunnel)
- **Root Directory:** `C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027`
- **Module:** `:app` (`ANDROID_APP`)
- **Application ID:** `com.lionfoxtech.DpiTunnel` (`app/build.gradle.kts` `defaultConfig.applicationId`)
- **Namespace:** `com.example` (`app/build.gradle.kts` `android.namespace`)
- **UI Preservation Baseline:** `Current UI/configuration inventoried; preservation relative to original baseline not independently verified.`
- **Compile SDK:** 37
- **Target SDK:** 36
- **Minimum SDK:** 24
- **NDK Version:** `30.0.16248370`
- **Configured ABIs:** `armeabi-v7a`, `arm64-v8a`, `x86_64` (3 ABIs)

## 2. Version Reporting & Tooling (`libs.versions.toml`)
- **AGP Version:** `9.5.1` (`gradle/libs.versions.toml`)
- **Kotlin Gradle Plugin Version:** `2.2.10` (`gradle/libs.versions.toml`)
- **Gradle Version:** Gradle 9.9.0 (`gradlew --version`)
- **Compose BOM:** `2024.09.00`

## 3. Core Source Files Inventory & References
- **Host Activity:** [MainActivity.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/MainActivity.kt)
- **VPN Service:** [DpiVpnService.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/service/DpiVpnService.kt)
- **Orchestration:** [TunnelOrchestrator.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/TunnelOrchestrator.kt)
- **Engines & Native Bridge:** [HttpProxyEngine.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/engine/HttpProxyEngine.kt), [HevTunBridge.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/nativecore/HevTunBridge.kt), [HttpConnectSocksGateway.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/nativecore/HttpConnectSocksGateway.kt), [hev-jni.c](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-jni.c), [hev-main.c](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-main.c), [hev-socks5-tunnel.c](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-socks5-tunnel.c)
- **Payload & Obfuscation:** [PayloadBuilder.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/payload/PayloadBuilder.kt), [DpiObfuscationEngine.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/engine/DpiObfuscationEngine.kt)
- **Transport & Telemetry:** [TlsTransport.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/transport/TlsTransport.kt), [WebSocketTransport.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/transport/WebSocketTransport.kt), [TrafficMonitor.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/TrafficMonitor.kt)

## 4. Formal Project Dispositions
1. **Lint Defect:** `DEFERRED`. Recorded as known defect for a later approved correction phase. No production code modified in Phase 1A.
2. **UDP ASSOCIATE:** `OUT OF SCOPE`. Current implementation scope is HTTP Tweak functionality. SOCKS5 CONNECT (`0x01`) supported; UDP ASSOCIATE (`0x03`) is not implemented.
3. **ByeDPI Upstream Source:** `DEFERRED — NOT A CURRENT IMPLEMENTATION DEPENDENCY`. Upstream audit is recorded as NOT VERIFIED / DEFERRED due to workspace archive accessibility limitations.
4. **Runtime & Physical-Device Testing:** `DEFERRED TO PHASE 1C`. Phase 1A is a read-only source audit. Runtime integration tests scheduled for Phase 1C.

## 5. Evidence Levels Breakdown
- **Source Verified:** Code structure for TUN, HEV bridge, HTTP gateway, and Compose UI.
- **Build Verified:** `./gradlew app:assembleDebug` completed successfully (`EXITCODE 0`).
- **Unit Tested:** 22 unit tests passed (`EXITCODE 0`).
- **Runtime Tested:** `NOT TESTED` (Scheduled for Phase 1C).
- **Device Tested:** `NOT TESTED` (Scheduled for Phase 1C).
