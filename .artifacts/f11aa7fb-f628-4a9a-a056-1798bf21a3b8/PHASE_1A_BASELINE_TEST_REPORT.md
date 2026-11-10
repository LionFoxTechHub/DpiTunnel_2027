# Phase 1A — Baseline Test & Build Report: DpiTunnel (Formal Disposition Pass)

## 1. Historical Build & Test Execution Evidence
- **Gradle Version:** Gradle 9.9.0 (`gradlew --version`)
- **AGP Version:** `9.5.1` (`libs.versions.toml`)
- **Kotlin Version:** `2.2.10` (`libs.versions.toml`)
- **Assemble Build (`.\gradlew.bat app:assembleDebug`):** Exit code `0` — **SUCCESS**. Compiled `libhev-socks5-tunnel.so` for all 3 configured ABIs (`armeabi-v7a`, `arm64-v8a`, `x86_64`).
- **Unit Tests (`.\gradlew.bat app:testDebugUnitTest --rerun-tasks --no-build-cache`):** Exit code `0` — **SUCCESS**.
  - **Total Tests:** 22
  - **Passed Tests:** 22
  - **Failed Tests:** 0
  - **Skipped Tests:** 0
  - **Test Suite Names:**
    1. `com.example.CoreConfigTest`
    2. `com.example.DpiObfuscationEngineTest`
    3. `com.example.TunnelArchitectureTest`

## 2. Lint Execution Results & Individual Error Breakdown
- **Lint Check (`.\gradlew.bat app:lintDebug`):** Exit code `1` — **FAILED** (10 errors, 61 warnings).
- **Formal Disposition:** `DOCUMENTED — DEFERRED`. Known defect recorded for a later approved correction phase; production code is preserved in Phase 1A.
- **Enumeration of All 10 Individual Lint Errors:**
  1. `PayloadBuilder.kt:114`: Error: Call requires API level 26, or core library desugaring (current min is 24): `java.util.Base64#getEncoder` [NewApi]
  2. `PayloadBuilder.kt:114`: Error: Call requires API level 26, or core library desugaring (current min is 24): `java.util.Base64.Encoder#encodeToString` [NewApi]
  3. `PayloadBuilder.kt:118`: Error: Call requires API level 26, or core library desugaring (current min is 24): `java.util.Base64#getEncoder` [NewApi]
  4. `PayloadBuilder.kt:118`: Error: Method reference requires API level 26, or core library desugaring (current min is 24): `Base64.getEncoder()::encodeToString` [NewApi]
  5. `TlsTransport.kt:63`: Error: Call requires API level 29 (current min is 24): `javax.net.ssl.SSLParameters#setApplicationProtocols` [NewApi]
  6. `TlsTransport.kt:63`: Error: Call requires API level 29 (current min is 24): `javax.net.ssl.SSLParameters#setApplicationProtocols` [NewApi]
  7. `WebSocketTransport.kt:240`: Error: Call requires API level 26, or core library desugaring (current min is 24): `java.util.Base64#getEncoder` [NewApi]
  8. `WebSocketTransport.kt:240`: Error: Call requires API level 26, or core library desugaring (current min is 24): `java.util.Base64.Encoder#encodeToString` [NewApi]
  9. `WebSocketTransport.kt:240`: Error: Call requires API level 26, or core library desugaring (current min is 24): `java.util.Base64.Encoder#withoutPadding` [NewApi]
  10. `AndroidManifest.xml:36`: Error: `foregroundServiceType:systemExempted` requires permission `[android.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED]` AND any permission in list `[android.permission.SCHEDULE_EXACT_ALARM, android.permission.USE_EXACT_ALARM]` [ForegroundServicePermission]

## 3. Runtime & Physical Device Testing
- **Status:** `NOT TESTED`.
- **Formal Disposition:** `DEFERRED TO PHASE 1C`. Phase 1A is a source audit. Physical device and loopback integration testing are scheduled for Phase 1C.
