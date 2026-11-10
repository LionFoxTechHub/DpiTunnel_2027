# Phase 1A — HEV Descriptor Ownership & Lifecycle Analysis (AC-LC-02)

## 1. TUN File Descriptor Ownership Model
In Android VPN applications, `VpnService.Builder.establish()` returns a `ParcelFileDescriptor` (`PFD`) wrapping the native OS TUN socket descriptor. Improper descriptor management can lead to descriptor leaks, premature closure crashes, or file descriptor recycling race conditions.

## 2. Detailed Task 1 Investigation Findings
1. **Is the TUN descriptor duplicated?** No. In `TProxyStartService()` ([hev-jni.c:90-145](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-jni.c#L90-L145)), `tdata->fd = fd` assigns the raw integer file descriptor directly into `ThreadData`. `dup()` is never called.
2. **Does the native worker retain the original descriptor?** Yes, the native worker operates directly on the numeric `fd` passed from Java.
3. **Does native code close the descriptor?** No. `hev_socks5_tunnel_fini()` ([hev-socks5-tunnel.c:782-805](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-socks5-tunnel.c#L782-L805)) cleans up mapped DNS, lwIP tasks, event tasks, gateway, and tunnel tasks, but does NOT call `close(tun_fd)`.
4. **Does the Android ParcelFileDescriptor remain valid throughout native execution?** Yes, because `DpiVpnService` holds `vpnInterface = pfd` and only calls `vpnInterface?.close()` in `disconnectTunnel()` after `orchestrator.stopTunnel()` has returned.
5. **Can startup failure leave a native worker using the descriptor?** If `pthread_create()` fails in `hev-jni.c:130`, `tdata` is freed and no worker runs. If `hev_socks5_tunnel_init()` fails in `hev-main.c:60`, `hev_socks5_tunnel_main_inner()` immediately jumps to cleanup labels and exits, so no worker thread remains running.
6. **Can failed shutdown leave the descriptor in use?** If `TProxyStopService()` fails or if `pthread_join()` fails, `DpiVpnService` catches the exception and sets `nativeShutdownFailed = true`, explicitly retaining `vpnInterface` (`PFD`) without calling `close()`, preventing a double-free / closed-fd access race condition.

## 3. Descriptor Transition Matrix

| Lifecycle Transition | Component Invoked | Action on Descriptor (`PFD` / `fd`) | Ownership Status | Double-Close & Premature Close Protection |
| :--- | :--- | :--- | :--- | :--- |
| **Creation** | `DpiVpnService.connectTunnel()` | Calls `builder.establish()`, receives `pfd` | `DpiVpnService` owns `pfd` | Assigned to `vpnInterface` member variable. |
| **Delegation** | `DpiVpnService` -> `TunnelOrchestrator` | Passes `pfd` as method parameter `tunFd` | Borrowed by `Orchestrator` | `pfd` is passed by reference; not duplicated or closed. |
| **Engine Pass** | `TunnelOrchestrator` -> `HttpProxyEngine` | Passes `pfd` inside `EngineConfig` | Borrowed by `HttpProxyEngine` | Maintained in immutable `EngineConfig` instance. |
| **Bridge Pass** | `HttpProxyEngine` -> `HevTunBridge` | Passes `pfd` to `bridge.start(tun, ...)` | Borrowed by `HevTunBridge` | `HevTunBridge` explicitly comments: *"borrowed; never detach or close it here"*. |
| **JNI Transfer** | `HevTunBridge` -> `TProxyService.JNI` | Extracts integer `tun.fd` via `tun.fileDescriptor` | Read-only borrow by C JNI | `hev-jni.c` receives integer `fd` in `ThreadData->fd`. |
| **Native Execution** | `hev_socks5_tunnel_main()` | Uses integer `fd` for `hev_tunnel_read` / `write` | Borrowed by C lwIP stack | Native C code operates on numeric `fd` without calling `close(fd)`. |
| **Native Shutdown** | `HevTunBridge.stop()` | Invokes `TProxyStopService()`, joins `work_thread` | Borrowed by C core | Native thread terminates cleanly before Kotlin release. |
| **Kotlin Release** | `DpiVpnService.disconnectTunnel()` | Calls `vpnInterface?.close()`, sets `vpnInterface = null` | `DpiVpnService` closes `pfd` | Closed **only after** `orchestrator.stopTunnel()` completes native join. |
| **Startup Failure** | `connectTunnel()` error catch | Logs error, calls `disconnectTunnel()` | `DpiVpnService` closes `pfd` | Null check and exception handling ensure `pfd.close()` is invoked in `finally`/error block. |
| **Shutdown Failure** | `disconnectTunnel()` native fail | Retains `vpnInterface` descriptor, logs error | `DpiVpnService` retains `pfd` | Prevents closing fd while native thread might still access it. |

- **AC-LC-02 Verification Classification:** **VERIFIED**.
