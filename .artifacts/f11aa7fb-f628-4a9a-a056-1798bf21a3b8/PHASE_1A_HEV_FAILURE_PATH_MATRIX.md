# Phase 1A — HEV Native Failure Path & Rollback Matrix (AC-LC-03 & AC-LC-06)

## 1. Executive Summary & AC-LC Acceptance
This report inventories all 12 failure scenarios across the Android TUN and native HEV pipeline, mapping triggers, acquired resources, executed cleanup actions, final lifecycle states, and resource safety.

## 2. Detailed Task 2 Investigation: Initialization Rollback in `hev_socks5_tunnel_main_inner`
Inspect `hev-main.c:30-80`:
```c
static int
hev_socks5_tunnel_main_inner (int tun_fd)
{
    log_file = hev_config_get_misc_log_file ();
    log_level = hev_config_get_misc_log_level ();

    res = hev_logger_init (log_level, log_file);
    if (res < 0) goto exit;

    res = hev_socks5_logger_init (log_level, log_file);
    if (res < 0) goto free_logger;

    res = hev_task_system_init ();
    if (res < 0) goto free_socks5_logger;

    lwip_init ();

    res = hev_socks5_tunnel_init (tun_fd);
    if (res < 0) goto free_task_sys;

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
- **Finding:** If `hev_socks5_tunnel_init(tun_fd)` fails (`res < 0`), execution jumps directly to `free_task_sys`, bypassing `hev_socks5_tunnel_fini()` AND `lwip_fini()`.
- **Impact:** While `hev_task_system_fini()`, `hev_socks5_logger_fini()`, and `hev_logger_fini()` properly free heap-allocated tasks and loggers, `lwip_fini()` is NOT called on the `hev_socks5_tunnel_init()` failure path. In the lwIP TCP/IP stack, `lwip_init()` sets up static global memory pools and protocol control blocks. While this does not cause dynamic OS heap leaks (since pools are static arrays), `lwip_fini()` is bypassed on that specific failure branch.
- **AC-LC-03 Verification Classification:** **PARTIALLY VERIFIED**.

## 3. Comprehensive Failure Path Matrix

| Scenario ID & Trigger | Stage / Call Site | Resources Acquired Prior to Failure | Executed Cleanup Operations | Cleanup Success Condition | Remaining Resource Ownership | Final Application State | Verification Classification |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **FAIL-01:** TUN Creation Failure | `builder.establish()` returns `null` | VPN Service foreground notification, `serviceScope` | Logs error, calls `disconnectTunnel()`, stops foreground service, stops self. | Guaranteed | None (`pfd` was null). | `VpnStatus.DISCONNECTED` | **VERIFIED** |
| **FAIL-02:** Invalid TUN Descriptor | `HevTunBridge.start()` validates `!tun.fileDescriptor.valid()` | Foreground service, `pfd` | `HevTunBridge` returns `Result.failure`, Orchestrator logs error, calls `disconnectTunnel()`, closes `pfd`. | Guaranteed | None. `pfd` closed by `DpiVpnService`. | `VpnStatus.DISCONNECTED` | **VERIFIED** |
| **FAIL-03:** Runtime Dir Failure | `HevTunBridge.start()` runtime dir `mkdirs()` fails | Foreground service, `pfd` | `HevTunBridge` returns `Result.failure`, `pfd` closed by `DpiVpnService`. | Guaranteed | None. | `VpnStatus.DISCONNECTED` | **VERIFIED** |
| **FAIL-04:** Gateway Bind Failure | `HttpConnectSocksGateway.start()` `server.bind()` throws `IOException` | Foreground service, `pfd` | `HttpProxyEngine.start()` catches exception, calls `gateway?.close()`, `pfd` closed by `DpiVpnService`. | Guaranteed | None. Gateway `ServerSocket` closed. | `VpnStatus.DISCONNECTED` | **VERIFIED** |
| **FAIL-05:** Config Write Failure | `HevTunBridge.start()` YAML write fails | `pfd`, local SOCKS gateway `ServerSocket` | `HevTunBridge` catches exception, deletes config file, engine closes gateway, `pfd` closed by `DpiVpnService`. | Guaranteed | None. File deleted. | `VpnStatus.DISCONNECTED` | **VERIFIED** |
| **FAIL-06:** Native Load Failure (`LinkageError`) | `HevTunBridge.start()` calling JNI `TProxyStartService` | `pfd`, gateway, config file | `HevTunBridge` catches `LinkageError`, deletes config file, engine closes gateway, `pfd` closed by `DpiVpnService`. | Guaranteed | None. | `VpnStatus.DISCONNECTED` | **VERIFIED** |
| **FAIL-07:** Native Start Rejection | `TProxyStartService()` returns `JNI_FALSE` | `pfd`, gateway, config file, thread allocation | `hev-jni.c` frees `ThreadData`, `HevTunBridge` deletes config file, engine closes gateway, `pfd` closed. | Guaranteed | None. | `VpnStatus.DISCONNECTED` | **VERIFIED** |
| **FAIL-08:** Native Core Exits on Startup | `TProxyIsRunning()` check fails after 200ms delay in `HevTunBridge` | `pfd`, gateway, config file, native thread | `HevTunBridge` calls `TProxyStopService()`, deletes config file, engine closes gateway, `pfd` closed by `DpiVpnService`. | Partial | `lwip_init()` allocations remain initialized; task and loggers freed. | `VpnStatus.DISCONNECTED` | **PARTIALLY VERIFIED** |
| **FAIL-09:** Worker Creation Failure | `pthread_create()` returns non-zero in `hev-jni.c:130` | `pfd`, `ThreadData`, mutex lock | `hev-jni.c` resets `is_running = 0`, frees `tdata->path`, frees `tdata`, unlocks mutex, returns `JNI_FALSE`. | Guaranteed | None. Mutex unlocked, memory freed. | `VpnStatus.DISCONNECTED` | **VERIFIED** |
| **FAIL-10:** Health Check Failure | `engine.checkHealth()` returns `isHealthy = false` | `pfd`, gateway, running HEV native core | Orchestrator logs error, calls `engine.stop()`, `TProxyStopService()` joins thread, engine closes gateway, `pfd` closed. | Guaranteed | None. All native systems torn down. | `VpnStatus.DISCONNECTED` | **VERIFIED** |
| **FAIL-11:** Native Stop Failure | `TProxyStopService()` returns `JNI_FALSE` during shutdown | `pfd`, running native thread | Orchestrator catches failure, `DpiVpnService` sets `nativeShutdownFailed = true`, retains `vpnInterface` (`pfd`). | Partial | `pfd` retained to prevent native thread crash on closed descriptor. | `VpnStatus.STOPPING` | **PARTIALLY VERIFIED** |
| **FAIL-12:** Synchronous Destroy | `DpiVpnService.onDestroy()` invoked synchronously | Active coroutines, `pfd`, native core | `onDestroy()` executes `runBlocking(Dispatchers.IO) { orchestrator.stopTunnel("Service destroyed") }`, joins thread, closes `pfd`, cancels job scope. | Guaranteed | None. Synchronous `runBlocking` guarantees native completion. | `VpnStatus.DISCONNECTED` | **VERIFIED** |
