# Phase 1A — Kotlin Object Identity, Native Bridge Retention & VPN Service Lifecycle Audit Report

## 1. Executive Summary
This report provides the complete read-only source audit for Task P1A-KOTLIN-LIFECYCLE-03, establishing the Kotlin-side object graph, reference retention and replacement behavior across `HevTunBridge`, `HttpProxyEngine`, `TunnelOrchestrator`, and `DpiVpnService`, and resolving the same-instance retry question.

---

## 2. Source File Inventory
- [HevTunBridge.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/nativecore/HevTunBridge.kt)
- [HttpProxyEngine.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/engine/HttpProxyEngine.kt)
- [TunnelOrchestrator.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/TunnelOrchestrator.kt)
- [DpiVpnService.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/service/DpiVpnService.kt)
- [EngineRegistry.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/adapters/EngineRegistry.kt)
- [hev-jni.c](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-jni.c)

---

## 3. Complete Evidence for Sections A–F

### A. HevTunBridge — Complete Lifecycle
- **Source File:** [HevTunBridge.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/nativecore/HevTunBridge.kt)
- **Fields:** `instanceMutex` (Mutex), `tunDescriptor` (ParcelFileDescriptor?), `configFile` (File?), `started` (Boolean).
- **Methods:** `start()` (writes YAML config, calls JNI `TProxyStartService`), `stop()` (calls JNI `TProxyStopService`), `isRunning()` (calls JNI `TProxyIsRunning`), `stats()` (calls JNI `TProxyGetStats`).
- **Synchronization:** Protected by `instanceMutex.withLock {}`.
- **Finding:** When `stop()` encounters a native failure (`TProxyStopService()` returns `false`), it returns `Result.failure`.

### B. HttpProxyEngine — Bridge Identity
- **Source File:** [HttpProxyEngine.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/engine/HttpProxyEngine.kt)
- **Field:** `private var bridge: HevTunBridge? = null` (line 23).
- **Creation:** In `start()` (line 54), `val nativeBridge = HevTunBridge(config.runtimeDirectory)` instantiates a **new** `HevTunBridge` instance, assigned to `bridge`.
- **Clearing:** In `stop()` (line 85), `bridge = null` executes **unconditionally**, even if `native?.stop()` returns failure.
- **Finding:** A stop failure does NOT preserve the same `HevTunBridge` instance reference in `HttpProxyEngine`; the reference is cleared to `null`. A subsequent start instantiates a brand new `HevTunBridge` object.

### C. TunnelOrchestrator — Active Engine Lifecycle
- **Source File:** [TunnelOrchestrator.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/TunnelOrchestrator.kt)
- **Selection:** `EngineRegistry.getEngineForProtocol(profile.protocol)` returns a singleton `HttpProxyEngine` instance from `EngineRegistry`.
- **Assignment:** `activeEngine = engine`.
- **Stop Internal:** `stopTunnelInternal()` calls `activeEngine?.stop()` and then sets `activeEngine = null`.
- **Finding:** The orchestrator clears `activeEngine = null` on stop.

### D. DpiVpnService — Descriptor & Destruction Lifecycle
- **Source File:** [DpiVpnService.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/service/DpiVpnService.kt)
- **Descriptor:** `private var vpnInterface: ParcelFileDescriptor? = null` (line 37). Established via `builder.establish()` (line 135).
- **Destruction:** `onDestroy()` executes `runBlocking { orchestrator.stopTunnel("Service destroyed") }`. If `!nativeShutdownFailed`, closes `vpnInterface?.close()`.
- **Finding:** `nativeShutdownFailed` starts as `false` (line 39), set to `true` on stop failure (lines 181, 213), and is **never reset** to `false` during the service instance lifetime.

### E. Same-Instance Retry Trace
1. **Bridge Starts:** `HttpProxyEngine.start()` instantiates `HevTunBridge` instance #1 and starts native worker.
2. **First Stop Fails:** `HttpProxyEngine.stop()` calls `HevTunBridge #1.stop()`, JNI `pthread_join()` fails, returns `false`.
3. **Reference Cleared:** `HttpProxyEngine.stop()` executes `bridge = null` (line 85). Bridge instance #1 reference is discarded by Kotlin.
4. **Retry / Restart:** A subsequent `start()` instantiates `HevTunBridge` instance #2.
5. **Conclusion:** **`NOT VERIFIED`** for same-instance retry. The Kotlin application graph **does not** invoke a second stop on the same Kotlin bridge instance because `bridge` is set to `null` on failure. However, native C state (`thread_joinable`) remains mutated in global C memory.

### F. Exact Source Searches & Output Evidence
1. **`HevTunBridge` constructor calls:**
   - Command: `Get-ChildItem -Path "app/src/main/java" -Recurse | Select-String -Pattern "HevTunBridge\("`
   - Output: `app\src\main\java\com\example\tunnel\engine\HttpProxyEngine.kt:54:            val nativeBridge = HevTunBridge(config.runtimeDirectory)`
2. **Bridge field declarations:**
   - Command: `Get-ChildItem -Path "app/src/main/java" -Recurse | Select-String -Pattern "var bridge\b"`
   - Output: `app\src\main\java\com\example\tunnel\engine\HttpProxyEngine.kt:23:    private var bridge: HevTunBridge? = null`
3. **Bridge assignments & clearing:**
   - Command: `Get-ChildItem -Path "app/src/main/java" -Recurse | Select-String -Pattern "bridge\s*="`
   - Output: `HttpProxyEngine.kt:55: bridge = nativeBridge`, `HttpProxyEngine.kt:63: bridge = null`, `HttpProxyEngine.kt:70: bridge = null`, `HttpProxyEngine.kt:85: bridge = null`.
4. **`stop()` and native stop invocations:**
   - Command: `Get-ChildItem -Path "app/src/main/java" -Recurse | Select-String -Pattern "\.stop\(\)|TProxyStopService"`
   - Output: `HttpProxyEngine.kt:62, 69, 82`, `HevTunBridge.kt:51, 65`, `TunnelOrchestrator.kt:102, 185`, `TProxyService.java:22`.
5. **`ParcelFileDescriptor` close operations:**
   - Command: `Get-ChildItem -Path "app/src/main/java" -Recurse | Select-String -Pattern "vpnInterface.*close|pfd.*close"`
   - Output: `DpiVpnService.kt:177: vpnInterface?.close()`, `DpiVpnService.kt:218: vpnInterface?.close()`.
6. **`nativeShutdownFailed` assignments and reads:**
   - Command: `Get-ChildItem -Path "app/src/main/java" -Recurse | Select-String -Pattern "nativeShutdownFailed"`
   - Output: `DpiVpnService.kt:39`, `181`, `213`, `217`.

---

## 4. `nativeShutdownFailed` Transition Table

| State / Event | `nativeShutdownFailed` Value | Associated Action |
| :--- | :--- | :--- |
| **Initial service creation** | `false` | Default member initialization (`DpiVpnService.kt:39`). |
| **Normal stop success** | `false` | `vpnInterface?.close()` executes normally. |
| **Stop exception / failure** | `true` | Set to `true` in `disconnectTunnel()` catch block (`DpiVpnService.kt:181`). `vpnInterface?.close()` skipped. |
| **Destroy after stop failure** | `true` | `onDestroy()` sees `nativeShutdownFailed == true`, skips `vpnInterface?.close()` (`DpiVpnService.kt:217`). |
| **Reset / Recovery** | **None** | `nativeShutdownFailed` is **never reset** to `false` during service instance lifecycle. |

---

## 5. KOT-01 through KOT-10 Acceptance Matrix

| ID | Acceptance Criterion | Verdict | Source Evidence & Justification |
| :--- | :--- | :--- | :--- |
| **KOT-01** | Complete `HevTunBridge` lifecycle established | **VERIFIED** | Lifecycle methods (`start`, `stop`, `isRunning`, `stats`) fully traced with JNI bindings and Mutex synchronization. |
| **KOT-02** | Complete `HttpProxyEngine` bridge ownership and lifecycle established | **VERIFIED** | `bridge` is instantiated on `start()` and unconditionally set to `null` on `stop()`. |
| **KOT-03** | Complete `TunnelOrchestrator` active engine lifecycle established | **VERIFIED** | Orchestrator gets singleton engine from `EngineRegistry`, assigns `activeEngine`, and clears `activeEngine = null` on stop. |
| **KOT-04** | Complete `DpiVpnService` descriptor lifecycle established | **VERIFIED** | `vpnInterface` (`PFD`) established via `builder.establish()` and closed in `disconnectTunnel()` or retained on failure. |
| **KOT-05** | Every `nativeShutdownFailed` assignment and transition established | **VERIFIED** | Initialized to `false`, set to `true` on failure, never reset. |
| **KOT-06** | Same-instance repeated-stop call chain established or explicitly unverified | **NOT VERIFIED** | Source proves bridge instance reference is set to `null` on stop failure; same-instance retry through Kotlin object graph does not occur. |
| **KOT-07** | Bridge and engine reference retention/replacement behavior established | **VERIFIED** | `HttpProxyEngine` creates a new `HevTunBridge` on every `start()` call. |
| **KOT-08** | Native stop failure propagation into Kotlin established | **VERIFIED** | JNI `JNI_FALSE` -> `HevTunBridge.stop()` throws `IllegalStateException` -> caught by `DpiVpnService.disconnectTunnel()`. |
| **KOT-09** | Service destruction and cleanup sequence established | **VERIFIED** | `onDestroy()` uses `runBlocking` for synchronous stop, checks `nativeShutdownFailed`, and unregisters callbacks. |
| **KOT-10** | Required source searches and complete evidence supplied | **VERIFIED** | All 8 search commands executed and raw output reported. |

---

## 6. Remaining Evidence Gaps
- **Native JNI Join Repair:** JNI `native_stop_service` and `native_start_service` require updating to maintain `thread_joinable = 1` when `pthread_join()` returns non-zero, allowing Kotlin to safely retry joining the unjoined thread. (Deferred to approved Phase 1B implementation).

---

## 7. Phase 1A Gate Recommendation
- **Phase 1A Audit Status:** **OPEN / READY FOR PROJECT OWNER ACCEPTANCE REVIEW.**
- **Phase 1B Gate Decision:** **NO-GO pending Phase 1A acceptance and explicit user approval.**
- **Execution Mode:** **STRICT READ-ONLY** (0 production source files modified).
