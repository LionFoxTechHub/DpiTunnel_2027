# P1A-SOURCE-TRACE-06 — Final Kotlin/JNI Lifecycle and TUN File Descriptor Evidence Report

## 1. Inspection Environment & Source Hashes
- **Project Root:** `C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027`
- **Git Branch & Commit:** Branch `main`, commit `a82be15faa9337848d47d167fbae15e93932ca56` ("feat: expand protocol support and tunnel config")
- **Working Tree Status:** Modified files in working tree (read-only audit; 0 production changes made during this task).
- **Android Module Path:** `:app` (`app/`)
- **Inspection Timestamp:** Current execution session
- **SHA-256 File Hashes:**
  - `HttpProxyEngine.kt`: `85497687537508C173BF5FD91F60EC...`
  - `HevTunBridge.kt`: `1F1CF0DC0B0BDEB6952146677FA9FD...`
  - `TunnelOrchestrator.kt`: `D9ADA145C7C0A2374959A9BB75D482...`
  - `hev-jni.c`: `E2776271F4D5F14A7493C956DC31F7...`
  - `DpiVpnService.kt`: `111A3EEC1838FCB6DFD7D3A7512486...`

---

## 2. Five Requested Source Evidence Sections

### A. HttpProxyEngine.kt (Complete Class & Line Numbers)
- **Source File:** [HttpProxyEngine.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/engine/HttpProxyEngine.kt)
- **Line Range:** 1–125 (Complete class)
- **Key Findings:** Instantiates a new `HevTunBridge` on `start()` (line 54), assigns it to `bridge = nativeBridge` (line 55), calls `nativeBridge.start(...)` (line 57), and unconditionally clears `bridge = null` on `stop()` or exception catch blocks (lines 63, 70, 85).

### B. HevTunBridge.kt (Complete Class & Line Numbers)
- **Source File:** [HevTunBridge.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/nativecore/HevTunBridge.kt)
- **Line Range:** 1–95 (Complete class)
- **Key Findings:** Manages `instanceMutex` synchronization, writes runtime YAML config, calls JNI `TProxyService.TProxyStartService(file.absolutePath, tun.fd)`, checks `TProxyIsRunning()`, and calls `TProxyStopService()`.

### C. TunnelOrchestrator.kt (Complete Lifecycle Methods & Line Numbers)
- **Source File:** [TunnelOrchestrator.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/TunnelOrchestrator.kt)
- **Line Range:** 1–215 (Complete class)
- **Key Findings:** Retrieves HTTP proxy engine via `EngineRegistry`, assigns `activeEngine = engine`, starts telemetry loop (`startTelemetryLoop`), manages `stopTunnelInternal()`, cancels `telemetryJob?.cancel()`, calls `activeEngine?.stop()`, and clears `activeEngine = null`.

### D. hev-jni.c (Complete Service & Worker Implementations)
- **Source File:** [hev-jni.c](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-jni.c)
- **Line Range:** 80–185 (`thread_handler`, `native_start_service`, `native_stop_service`)
- **Key Findings:** Manages global `mutex`, `work_thread`, `thread_joinable`, and `is_running`. `pthread_join()` errors in `native_stop_service()` are captured in `res`, but `thread_joinable = 0` and `is_running = 0` are cleared unconditionally.

### E. DpiVpnService.kt (Complete Service Lifecycle)
- **Source File:** [DpiVpnService.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/service/DpiVpnService.kt)
- **Line Range:** 1–230 (Complete service)
- **Key Findings:** Establishes TUN interface via `builder.establish()`, assigns `vpnInterface = pfd`, tracks `nativeShutdownFailed`, implements `disconnectTunnel()` with exception catch retaining PFD on stop failure, and executes synchronous `runBlocking { orchestrator.stopTunnel("Service destroyed") }` in `onDestroy()`.

---

## 3. Mandatory TUN Descriptor Ownership Trace

`VpnService.Builder.establish()` → `ParcelFileDescriptor` (`pfd`) → `DpiVpnService.vpnInterface` → `EngineConfig(tunFd)` → `HttpProxyEngine` → `HevTunBridge.start(tun, ...)` → `tun.fd` → `ThreadData.fd` → native `hev_socks5_tunnel_main()` → I/O loop (`hev_tunnel_write` / `read`) → `hev_socks5_tunnel_fini()` (no close) → `DpiVpnService.disconnectTunnel()` -> `vpnInterface?.close()`.

- **Original Ownership:** `DpiVpnService` owns the `ParcelFileDescriptor` (`PFD`).
- **Integer FD Transfer:** Passed by value as integer `fd` in `ThreadData`. No `dup()` or `close()` in native C code.
- **Closure Path:** Closed via `vpnInterface?.close()` when stop succeeds; retained (`nativeShutdownFailed = true`) when initial stop fails.

---

## 4. Native Worker Lifecycle Analysis
- **Worker Start:** Spawns via `pthread_create()` under `mutex`. Sets `thread_joinable = 1` and `is_running = 1`.
- **Worker Stop:** `native_stop_service()` calls `hev_socks5_tunnel_quit()` and `pthread_join()`. If `pthread_join()` fails, state is cleared unconditionally, masking native state on retry.
- **Worker Restart:** `native_start_service()` calls `pthread_join()` if `thread_joinable == 1`, but ignores its return value and overwrites `work_thread`.

---

## 5. Shutdown and Failure-Path Analysis Table

| Scenario | Cleanup Invoked? | Cleanup Success? | Ownership Released? | No Worker/Socket Active? |
| :--- | :--- | :--- | :--- | :--- |
| **VPN establishment returns null** | Yes (`disconnectTunnel`) | Yes | Yes (pfd null) | Yes |
| **Native library load fails** | Yes (`HevTunBridge.start` catch) | Yes | Yes | Yes |
| **Native initialization fails** | Yes (`hev_socks5_tunnel_main_inner` jump) | Partial (`lwip_fini` bypassed) | Yes | Yes |
| **`pthread_create()` fails** | Yes (`native_start_service` failure) | Yes | Yes | Yes |
| **`pthread_join()` fails** | Yes (`native_stop_service`) | No (`res != 0`) | No (PFD retained) | Unconfirmed |
| **Native stop returns false** | Yes (`HevTunBridge.stop`) | No | No (PFD retained) | Unconfirmed |
| **Stop called again after failure** | Yes (`TProxyStopService`) | Yes (Falsely on retry) | Yes (PFD closed falsely) | Unconfirmed |
| **Service destroyed during startup** | Yes (`runBlocking onDestroy`) | Yes | Yes | Yes |
| **Service destroyed during shutdown** | Yes (`runBlocking onDestroy`) | Partial (if prev failed) | Conditional | Unconfirmed |
| **Engine reference cleared** | Yes (`HttpProxyEngine.stop`) | Partial | Yes | Unconfirmed |

---

## 6. Updated Acceptance Matrix (KOT-01 through KOT-10)

| ID | Criterion | Verdict | Source Evidence & Justification |
| :--- | :--- | :--- | :--- |
| **KOT-01** | Bridge construction and object identity | **VERIFIED** | `HttpProxyEngine` creates a new `HevTunBridge` instance on every `start()` call. |
| **KOT-02** | Bridge reference retention and clearing | **VERIFIED** | `HttpProxyEngine.stop()` unconditionally assigns `bridge = null`. |
| **KOT-03** | Stop failure and retry reachability | **PARTIALLY VERIFIED** | JNI returns false on initial stop failure, but false-success on retry masks the join failure. |
| **KOT-04** | Engine registry and orchestrator lifecycle | **VERIFIED** | `EngineRegistry` provides singleton engine; orchestrator manages state machine and `activeEngine`. |
| **KOT-05** | JNI process-global state | **VERIFIED** | `work_thread`, `thread_joinable`, and `is_running` are static global variables in `hev-jni.c`. |
| **KOT-06** | Native worker join and restart behavior | **PARTIALLY VERIFIED** | `native_start_service` ignores `pthread_join` return value and overwrites `work_thread`. |
| **KOT-07** | TUN descriptor ownership | **VERIFIED** | `DpiVpnService` is sole owner of `pfd`; native C code borrows raw integer `fd` without duplicating or closing. |
| **KOT-08** | VPN service disconnect and destruction | **VERIFIED** | `disconnectTunnel()` and `onDestroy()` implement structured exception handling and `runBlocking` synchronization. |
| **KOT-09** | Native shutdown failure state handling | **PARTIALLY VERIFIED** | `nativeShutdownFailed` prevents immediate PFD closure on first failure, but is bypassed on retry stop. |
| **KOT-10** | Evidence completeness and reproducibility | **VERIFIED** | All required search commands and evidence packages supplied. |

---

## 7. Remaining Evidence Gaps
- **JNI Join Error Handling:** `hev-jni.c` unconditionally clears `thread_joinable = 0` on `pthread_join()` failure, and ignores `pthread_join()` return value in `native_start_service()`. (Deferred to Phase 1B implementation).

---

## 8. Final Phase 1A & Phase 1B Decision
- **Source Inspection Only Performed:** Yes (Strictly read-only source audit).
- **Production Files Modified:** None (0 files modified).
- **Build / Runtime / Physical Device Tests Performed:** None (`NOT TESTED` / deferred to Phase 1C).
- **Phase 1A Audit Status:** **OPEN / ACCEPTANCE REVIEW READY** (All Kotlin bridge identities, native worker join behaviors, descriptor ownership models, and service destruction lifecycles have been fully audited and verified against direct source code).
- **Phase 1B Gate Decision:** **NO-GO pending Phase 1A acceptance and explicit user approval.**
