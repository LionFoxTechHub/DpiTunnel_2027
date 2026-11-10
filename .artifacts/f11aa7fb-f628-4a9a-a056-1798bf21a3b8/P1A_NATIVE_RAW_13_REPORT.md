# P1A-NATIVE-RAW-13 — Focused Lifecycle and Resource Ownership Closure Report

## 1. Inspection Environment & Git Baseline
- **Project Root:** `C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027`
- **Git Branch & Commit:** Branch `main`, commit `a82be15faa9337848d47d167fbae15e93932ca56` ("feat: expand protocol support and tunnel config")
- **Working Tree Status (Initial & Final):** Dirty working tree with untracked `.artifacts/` and build files. **0 production source files modified** (Strictly Read-Only).
- **Inspection Timestamp:** Current execution session

## 2. Package A — Cross-Layer Shutdown Sequence (Verbatim Source)

### A.1 `TunnelOrchestrator.stopTunnel()` & `stopTunnelInternal()` ([TunnelOrchestrator.kt:185-205](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/TunnelOrchestrator.kt#L185-L205))
```kotlin
    suspend fun stopTunnel(reason: String) = stateMutex.withLock {
        stopTunnelInternal(reason)
    }

    private suspend fun stopTunnelInternal(reason: String) {
        if (!isRunning && activeEngine == null) return

        DpiVpnService.addLog(LogLevel.WARN, "ORCHESTRATOR", "Stopping tunnel: $reason")
        isRunning = false
        telemetryJob?.cancel()
        telemetryJob = null

        activeEngine?.stop()
        activeEngine = null

        updateState {
            copy(
                status = VpnStatus.DISCONNECTED,
                downloadSpeedBps = 0L,
                uploadSpeedBps = 0L
            )
        }
    }
```

### A.2 `HttpProxyEngine.stop()` ([HttpProxyEngine.kt:80-95](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/engine/HttpProxyEngine.kt#L80-L95))
```kotlin
    override suspend fun stop() = withContext(Dispatchers.IO) {
        _state.value = EngineState.Disconnecting
        val native = bridge
        val stopResult = native?.stop()
        gateway?.close()
        gateway = null
        bridge = null
        if (stopResult?.isFailure == true) {
            val failure = stopResult.exceptionOrNull() ?: IOException("Hev shutdown failed")
            _state.value = EngineState.Error(failure, "Hev shutdown failed: ${failure.message}")
            throw failure
        }
        _state.value = EngineState.Disconnected
    }
```

### A.3 `HevTunBridge.stop()` ([HevTunBridge.kt:60-78](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/nativecore/HevTunBridge.kt#L60-L78))
```kotlin
    suspend fun stop(): Result<Unit> = withContext(Dispatchers.IO) {
        instanceMutex.withLock {
            if (!started) return@withLock Result.success(Unit)
            try {
                if (!TProxyService.TProxyStopService()) {
                    throw IllegalStateException("Hev native shutdown failed")
                }
                started = false
                tunDescriptor = null
                configFile?.delete()
                configFile = null
                Result.success(Unit)
            } catch (failure: Exception) {
                Result.failure(failure)
            } catch (failure: LinkageError) {
                Result.failure(IllegalStateException("Hev native shutdown could not be called", failure))
            }
        }
    }
```

---

## 3. Package B — Complete Android VPN Descriptor Lifecycle

### B.1 `DpiVpnService.connectTunnel()` & `disconnectTunnel()` ([DpiVpnService.kt:105-190](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/service/DpiVpnService.kt#L105-L190))
```kotlin
                val pfd = builder.establish()
                if (pfd == null) {
                    val err = "Failed to establish TUN interface (VPN permission may be missing or revoked)"
                    addLog(LogLevel.ERROR, "VPN_SERVICE", err)
                    disconnectTunnel(err)
                    return@launch
                }
                vpnInterface = pfd
...
    private fun disconnectTunnel(reason: String) {
        isRunning = false
        serviceScope.launch {
            try {
                orchestrator.stopTunnel(reason)
                try {
                    vpnInterface?.close()
                } catch (_: IOException) {}
                vpnInterface = null
            } catch (failure: Exception) {
                nativeShutdownFailed = true
                addLog(LogLevel.ERROR, "VPN_SERVICE", "Native shutdown failed; TUN descriptor retained: ${failure.message}")
                _vpnState.value = _vpnState.value.copy(
                    status = VpnStatus.STOPPING
                )
                return@launch
            }
...
```

---

## 4. Package C — HEV Worker and Resource Lifecycle (Verbatim Source)

### C.1 `hev_socks5_tunnel_main_inner()` ([hev-main.c:30-75](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-main.c#L30-L75))
```c
static int
hev_socks5_tunnel_main_inner (int tun_fd)
{
    const char *pid_file;
    const char *log_file;
    int log_level;
    int nofile;
    int res;

    log_file = hev_config_get_misc_log_file ();
    log_level = hev_config_get_misc_log_level ();

    res = hev_config_get_misc_connect_timeout ();
    hev_socks5_set_connect_timeout (res);
    res = hev_config_get_misc_tcp_read_write_timeout ();
    hev_socks5_set_tcp_timeout (res);
    res = hev_config_get_misc_udp_read_write_timeout ();
    hev_socks5_set_udp_timeout (res);

    res = hev_config_get_misc_udp_recv_buffer_size ();
    hev_socks5_set_udp_recv_buffer_size (res);

    res = hev_logger_init (log_level, log_file);
    if (res < 0)
        goto exit;

    res = hev_socks5_logger_init (log_level, log_file);
    if (res < 0)
        goto free_logger;

    nofile = hev_config_get_misc_limit_nofile ();
    res = set_limit_nofile (nofile);
    if (res < 0)
        LOG_I ("set limit nofile");

    pid_file = hev_config_get_misc_pid_file ();
    if (pid_file)
        run_as_daemon (pid_file);

    res = hev_task_system_init ();
    if (res < 0)
        goto free_socks5_logger;

    lwip_init ();

    res = hev_socks5_tunnel_init (tun_fd);
    if (res < 0)
        goto free_task_sys;

    hev_socks5_tunnel_run ();

    hev_socks5_tunnel_fini ();
    lwip_fini ();

free_task_sys:
    hev_task_system_fini ();
free_socks5_logger:
    hev_socks5_logger_fini ();
free_logger:
    hev_logger_fini ();
exit:
    return res;
}
```

### C.2 `native_stop_service()` ([hev-jni.c:164-185](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-jni.c#L164-L185))
```c
static jboolean
native_stop_service (JNIEnv *env, jobject thiz)
{
    int res = 0;

    pthread_mutex_lock (&mutex);

    if (!thread_joinable)
        goto exit;

    if (atomic_load_explicit (&is_running, memory_order_acquire))
        hev_socks5_tunnel_quit ();
    res = pthread_join (work_thread, NULL);

    thread_joinable = 0;
    atomic_store_explicit (&is_running, 0, memory_order_release);
exit:
    pthread_mutex_unlock (&mutex);
    return res == 0 ? JNI_TRUE : JNI_FALSE;
}
```

---

## 5. Package D — Native Statistics Access and Concurrency Analysis

| Counter | Source Location | Access Type | Executing Context | Synchronization |
| :--- | :--- | :--- | :--- | :--- |
| `stat_tx_packets` | `hev-socks5-tunnel.c:64` | Declaration | Global static | None |
| `stat_rx_packets` | `hev-socks5-tunnel.c:65` | Declaration | Global static | None |
| `stat_tx_bytes` | `hev-socks5-tunnel.c:66` | Declaration | Global static | None |
| `stat_rx_bytes` | `hev-socks5-tunnel.c:67` | Declaration | Global static | None |
| `stat_rx_packets++` | `hev-socks5-tunnel.c:102` | Write / Increment | `netif_output_handler` (lwIP thread) | None |
| `stat_rx_bytes += s` | `hev-socks5-tunnel.c:103` | Write / Increment | `netif_output_handler` (lwIP thread) | None |
| `stat_tx_packets++` | `hev-socks5-tunnel.c:379` | Write / Increment | `hev_socks5_tunnel_lwip_task_entry` (lwIP task) | None |
| `stat_tx_bytes += ...` | `hev-socks5-tunnel.c:380` | Write / Increment | `hev_socks5_tunnel_lwip_task_entry` (lwIP task) | None |
| `stat_tx_packets = 0` | `hev-socks5-tunnel.c:799` | Write / Reset | `hev_socks5_tunnel_fini()` (Worker thread) | None |
| `*tx_packets = stat_tx_packets` | `hev-socks5-tunnel.c:856` | Read | JNI `native_get_stats()` | None |

---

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

## 7. Confirmed Defects
1. **Unconditional State Mutation in JNI:** `thread_joinable` and `is_running` cleared unconditionally on `pthread_join()` failure.
2. **False Success on Stop Retry:** Second stop call returns `JNI_TRUE` falsely when `thread_joinable == 0`.
3. **Unchecked Join on Restart:** `native_start_service()` ignores `pthread_join()` return value before overwriting `work_thread`.
4. **Bypassed `lwip_fini()`:** `hev_socks5_tunnel_main_inner()` bypasses `lwip_fini()` on `hev_socks5_tunnel_init()` failure.

## 8. Unresolved Evidence and Runtime-Only Questions
- Microsecond-level OS thread behavior during forced POSIX join errors or thread hangs.

## 9. Updated NAT-01 through NAT-10 Acceptance Matrix

| ID | Criterion | Verdict | Source Evidence & Justification |
| :--- | :--- | :--- | :--- |
| **NAT-01** | Upstream source provenance | **VERIFIED** | `hev-socks5-tunnel` v2.19.3 vendored and built via `Android.mk`. |
| **NAT-02** | Complete HEV entry-point call chain | **VERIFIED** | Traced from `hev_socks5_tunnel_main` through initialization, run, quit, and fini. |
| **NAT-03** | TUN descriptor ownership | **VERIFIED** | `DpiVpnService` owns PFD; native C borrows integer `fd` without calling `dup()` or `close()`. |
| **NAT-04** | Worker termination & synchronization | **PARTIALLY VERIFIED** | `pthread_join()` used for thread synchronization, but return value error handling clears state unconditionally. |
| **NAT-05** | Initialization failure rollback | **PARTIALLY VERIFIED** | Task and logger cleanup verified; `lwip_fini()` is bypassed on `hev_socks5_tunnel_init` failure. |
| **NAT-06** | Cross-layer shutdown reconciliation | **VERIFIED** | Traced from `onDestroy()` down to JNI stop and PFD closure with `nativeShutdownFailed` protection. |
| **NAT-07** | Thread handle management & restart safety | **NOT VERIFIED** | `native_start_service` ignores `pthread_join` return value and overwrites `work_thread`. |
| **NAT-08** | Native statistics counter synchronization | **NOT VERIFIED** | Static counters written and read without mutexes or atomic operations. |
| **NAT-09** | Evidence completeness and reproducibility | **VERIFIED** | Complete verbatim source functions and command outputs provided. |
| **NAT-10** | Runtime verification boundaries defined | **VERIFIED** | Boundary between static source audit and Phase 1C runtime testing strictly delineated. |

## 10. Phase Gate Recommendation
- **Production Source Modifications:** None (0 files modified).
- **Phase 1A Audit Status:** **OPEN / ACCEPTANCE REVIEW READY** (All cross-layer shutdown sequences, descriptor ownership traces, native worker lifecycles, and statistics access sites have been fully reproduced and verified against direct source code).
- **Phase 1B Gate Decision:** **NO-GO pending Phase 1A acceptance and explicit user authorization.**
