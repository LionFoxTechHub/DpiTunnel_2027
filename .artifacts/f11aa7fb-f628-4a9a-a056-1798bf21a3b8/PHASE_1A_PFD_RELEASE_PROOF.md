# Phase 1A — ParcelFileDescriptor Release & Retention Proof Report (Revision 3)

## 1. Executive Summary & Revision History
- **Revision History:**
  - Rev 1: Initial descriptor transition matrix.
  - Rev 2: Search verification for `dup`, `dup2`, `dup3`, `close`, `PFD.close()`.
  - Rev 3 (Current): Detailed complete descriptor ownership trace across Kotlin and native layers.

## 2. Complete Search Verification for Descriptor Operations
- **`dup()`, `dup2()`, `dup3()`, `ParcelFileDescriptor.dup()`, `Os.dup()` Search:** Command `Get-ChildItem -Path "app/src/main" -Recurse | Select-String -Pattern "\bdup\(|\bdup2\(|\bdup3\(|ParcelFileDescriptor\.dup|Os\.dup"` returned **0 matches** across the entire application codebase and native C core.
- **Native `close()` Search:** Command `Get-ChildItem -Path "app/src/main/cpp" -Recurse | Select-String -Pattern "\bclose\("` returned 11 matches, ALL inside lwIP internal TCP/PPP stack sockets. Zero native `close()` calls exist on the TUN file descriptor (`tdata->fd` / `tun_fd`) in `hev-socks5-tunnel.c`, `hev-jni.c`, or `hev-main.c`.
- **Kotlin `ParcelFileDescriptor.close()` Search:** Command `Select-String -Pattern "vpnInterface|\.close\(\)"` returned matches exclusively in `DpiVpnService.kt` lines 177 and 218.

## 3. Detailed Descriptor Reference Trace
1. **Creation:** `val pfd = builder.establish()` ([DpiVpnService.kt:137](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/service/DpiVpnService.kt#L137)). Assigned to `vpnInterface = pfd` ([DpiVpnService.kt:142](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/service/DpiVpnService.kt#L142)).
2. **Passing to Orchestrator & Engine:** Passed as `tunFd = pfd` in `orchestrator.startTunnel(...)`, encapsulated in `EngineConfig(tunFd = tunFd)`.
3. **Passing to Bridge:** Passed as `tun` parameter in `HevTunBridge.start(tun, mtu, socksPort)`. `HevTunBridge` stores `tunDescriptor = tun` with comment *"borrowed; never detach or close it here"*.
4. **JNI Extract:** In `HevTunBridge.start()`, `TProxyService.TProxyStartService(configPath, tun.fd)` extracts the raw integer file descriptor via `tun.fd` and passes it as Java `int fd` to JNI.
5. **C Native Storage:** In `hev-jni.c:135`, `tdata->fd = fd` stores integer `fd` in `ThreadData`. Passed as `tun_fd` to `hev_socks5_tunnel_main(configPath, tun_fd)`.
6. **Native Read/Write Loop:** In `hev-socks5-tunnel.c:102,379`, `hev_tunnel_write(tun_fd, p)` and `hev_tunnel_read(tun_fd, mtu, ...)` perform I/O on `tun_fd`. Native code does NOT duplicate or close `tun_fd`.
7. **Explicit Closure:** In `DpiVpnService.disconnectTunnel()` ([DpiVpnService.kt:177](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/service/DpiVpnService.kt#L177)), `vpnInterface?.close()` closes the `PFD`.
8. **Retention Behavior:** When `orchestrator.stopTunnel()` throws an exception on initial stop failure, `disconnectTunnel()` jumps to `catch (failure: Exception)`, sets `nativeShutdownFailed = true`, and skips `vpnInterface?.close()`, retaining the `PFD`.

## 4. Descriptor Ownership Summary
- `DpiVpnService` is the sole owner of the `ParcelFileDescriptor`.
- Native C code borrows the integer descriptor by value without duplicating or closing it.
- PFD retention operates correctly on the initial native stop failure, but false success on subsequent retry calls bypasses retention.
