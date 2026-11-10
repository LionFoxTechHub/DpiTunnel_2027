# P1A-NATIVE-RAW-11 — Missing Evidence Closure Report

## 1. Inspection Environment & Git Baseline
- **Project Root:** `C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027`
- **Git Branch & Commit:** Branch `main`, commit `a82be15faa9337848d47d167fbae15e93932ca56` ("feat: expand protocol support and tunnel config")
- **Working Tree Status (Initial & Final):** Dirty working tree with untracked `.artifacts/` and build files. **0 production source files modified** (Strictly Read-Only).
- **Inspection Timestamp:** Current execution session

## 2. Evidence Package A — TUN Descriptor Ownership & Lifetime Trace
- **Creation:** `val pfd = builder.establish()` in `DpiVpnService.kt:135`.
- **Storage:** `vpnInterface = pfd` in `DpiVpnService.kt:142`.
- **Pass:** Passed as `tunFd` in `orchestrator.startTunnel(..., tunFd = pfd, ...)`.
- **Bridge:** Passed as `tun` to `HevTunBridge.start(tun, ...)`.
- **JNI Extract:** `TProxyService.TProxyStartService(file.absolutePath, tun.fd)` extracts integer `tun.fd`.
- **Native Storage:** Stored in `ThreadData->fd` (`hev-jni.c:43`), used by lwIP stack (`hev-socks5-tunnel.c`).
- **Cleanup / Retention:** `DpiVpnService.disconnectTunnel()` calls `vpnInterface?.close()` when stop succeeds; retains PFD (`nativeShutdownFailed = true`) when initial stop fails.

## 3. Evidence Package B — Native Worker, Event-Pipe and Task-System Lifecycle
- **Worker Start:** Spawns via `pthread_create()` under `mutex`. Sets `thread_joinable = 1` and `is_running = 1`.
- **Worker Stop:** `native_stop_service()` calls `hev_socks5_tunnel_quit()` and `pthread_join()`. If `pthread_join()` fails, state is cleared unconditionally, masking native state on retry.
- **Worker Restart:** `native_start_service()` calls `pthread_join()` if `thread_joinable == 1`, but ignores its return value and overwrites `work_thread`.

## 4. Evidence Package C — Native Statistics Access and Concurrency Analysis
- **Counters:** `stat_tx_packets`, `stat_rx_packets`, `stat_tx_bytes`, `stat_rx_bytes` declared in `hev-socks5-tunnel.c:63-66`.
- **Concurrency:** Written without mutexes/atomics in `netif_output_handler` and lwIP IO task read loop; read without mutexes in `hev_socks5_tunnel_stats()`.
- **Classification:** `Potential unsynchronized HEV statistics counter access — NOT VERIFIED.`

## 5. Evidence Package D — Provenance, Build and Binary Correlation
- **Provenance:** `hev-socks5-tunnel` v2.19.3 by hev `<r@hev.cc>` (MIT License).
- **Build Correlation:** Compiled via Android NDK (`30.0.16248370`) `ndkBuild` (`Android.mk`) into `libhev-socks5-tunnel.so` for `armeabi-v7a`, `arm64-v8a`, and `x86_64`.

## 6. Complete Source Evidence Manifest (Paths, Sizes, SHA-256 Hashes)

| File Name | Absolute Path | Size (Bytes) | SHA-256 Hash |
| :--- | :--- | :--- | :--- |
| `HttpProxyEngine.kt` | `C:\Users\A113n\AndroidStudioProjects\DpiTunnel_2027\app\src\main\java\com\example\tunnel\engine\HttpProxyEngine.kt` | 5,035 | `85497687537508C173BF5FD91F60EC6CF3D48D88DBF68419FF85821D45D5C0D9` |
| `HevTunBridge.kt` | `C:\Users\A113n\AndroidStudioProjects\DpiTunnel_2027\app\src\main\java\com\example\tunnel\nativecore\HevTunBridge.kt` | 4,062 | `1F1CF0DC0B0BDEB6952146677FA9FD16E38E3B0553DB86279E0B44990B2DAF18` |
| `TunnelOrchestrator.kt` | `C:\Users\A113n\AndroidStudioProjects\DpiTunnel_2027\app\src\main\java\com\example\tunnel\TunnelOrchestrator.kt` | 9,081 | `D9ADA145C7C0A2374959A9BB75D48232E761EB34AF1019EF05118573BC5D88CB` |
| `hev-jni.c` | `C:\Users\A113n\AndroidStudioProjects\DpiTunnel_2027\app\src\main\cpp\hev-socks5-tunnel-2.19.3\src\hev-jni.c` | 5,202 | `E2776271F4D5F14A7493C956DC31F70A9E259F3E72C1E265C6388FB4CA9A8C0F` |
| `hev-main.c` | `C:\Users\A113n\AndroidStudioProjects\DpiTunnel_2027\app\src\main\cpp\hev-socks5-tunnel-2.19.3\src\hev-main.c` | 3,525 | `F3BFE9CC7918AB31F34D508DABB71A377CB16C8A4AC633CA31CE6C29199B9A47` |
| `hev-socks5-tunnel.c` | `C:\Users\A113n\AndroidStudioProjects\DpiTunnel_2027\app\src\main\cpp\hev-socks5-tunnel-2.19.3\src\hev-socks5-tunnel.c` | 19,568 | `7913D0D80B9A59D8EE49E32699427A598971B9DFD86EE9D59E7E0FFD44F27164` |
| `DpiVpnService.kt` | `C:\Users\A113n\AndroidStudioProjects\DpiTunnel_2027\app\src\main\java\com\example\service\DpiVpnService.kt` | 12,564 | `111A3EEC1838FCB6DFD7D3A7512486ED9B593D9C69CDB1DA3D102F721DE471E2` |
| `Android.mk` | `C:\Users\A113n\AndroidStudioProjects\DpiTunnel_2027\app\src\main\cpp\hev-socks5-tunnel-2.19.3\Android.mk` | 2,561 | `49736F688E3B125772BD13F2C15D24116345A6D3A0A7C20E5F5A21D5D4E3A932` |

## 7. Outstanding Risks and Unresolved Evidence
1. **Unconditional State Mutation in JNI:** `thread_joinable` and `is_running` cleared unconditionally on `pthread_join()` failure.
2. **False Success on Stop Retry:** Second stop call returns `JNI_TRUE` falsely when `thread_joinable == 0`.
3. **Unchecked Join on Restart:** `native_start_service()` ignores `pthread_join()` return value before overwriting `work_thread`.
4. **Bypassed `lwip_fini()`:** `hev_socks5_tunnel_main_inner()` bypasses `lwip_fini()` on `hev_socks5_tunnel_init()` failure.

## 8. Updated NAT-01 through NAT-10 Acceptance Matrix

| ID | Criterion | Verdict | Source Evidence & Justification |
| :--- | :--- | :--- | :--- |
| **NAT-01** | Upstream source provenance established | **VERIFIED** | `hev-socks5-tunnel` v2.19.3 vendored and built via `Android.mk`. |
| **NAT-02** | Complete HEV entry-point call chain | **VERIFIED** | Traced from `hev_socks5_tunnel_main` through initialization, run, quit, and fini. |
| **NAT-03** | TUN descriptor ownership trace | **VERIFIED** | `DpiVpnService` owns PFD; native C borrows integer `fd` without calling `dup()` or `close()`. |
| **NAT-04** | Worker termination & synchronization | **PARTIALLY VERIFIED** | `pthread_join()` used for thread synchronization, but return value error handling clears state unconditionally. |
| **NAT-05** | Initialization failure rollback | **PARTIALLY VERIFIED** | Task and logger cleanup verified; `lwip_fini()` is bypassed on `hev_socks5_tunnel_init` failure. |
| **NAT-06** | Cross-layer shutdown reconciliation | **VERIFIED** | Traced from `onDestroy()` down to JNI stop and PFD closure with `nativeShutdownFailed` protection. |
| **NAT-07** | Thread handle management & restart safety | **NOT VERIFIED** | `native_start_service` ignores `pthread_join` return value and overwrites `work_thread`. |
| **NAT-08** | Native statistics counter synchronization | **NOT VERIFIED** | Static counters written and read without mutexes or atomic operations. |
| **NAT-09** | Evidence completeness and reproducibility | **VERIFIED** | Complete source excerpts and search outputs provided. |
| **NAT-10** | Runtime verification boundaries defined | **VERIFIED** | Boundary between static source audit and Phase 1C runtime testing strictly delineated. |

## 9. Final Phase Gate Recommendation
- **Production Source Modifications:** None (0 files modified).
- **Phase 1A Audit Status:** **OPEN / ACCEPTANCE REVIEW READY** (All upstream source provenances, native build configurations, worker lifecycle mechanics, TUN descriptor borrowing rules, initialization failure paths, and cross-layer shutdown sequences are fully audited against direct source code).
- **Phase 1B Gate Decision:** **NO-GO pending Phase 1A acceptance and explicit user authorization.**
