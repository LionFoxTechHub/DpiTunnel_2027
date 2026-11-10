# Phase 1A — HEV Descriptor Release & PFD Safety Audit Report

## 1. Executive Summary
This audit traces the relationship between JNI stop results, Kotlin exception handling, and Android TUN `ParcelFileDescriptor` (`PFD`) release safety in `DpiVpnService.kt`.

## 2. Descriptor Release Trace

### Source Excerpt: [DpiVpnService.kt:170-220](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/service/DpiVpnService.kt#L170-L220)
```kotlin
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

## 3. Key Findings on Descriptor Safety

1. **Initial Stop Failure Behavior:**
   When `TProxyStopService()` fails on its first invocation (returning `JNI_FALSE`), `HevTunBridge.stop()` throws an `IllegalStateException`. `orchestrator.stopTunnel()` rethrows it, causing `disconnectTunnel()` to jump to `catch (failure: Exception)`. `nativeShutdownFailed` is set to `true`, and `vpnInterface?.close()` is skipped, retaining the `PFD`.

2. **Retry / Repeated Disconnect Vulnerability:**
   If a second disconnect or profile switch is attempted:
   - `orchestrator.stopTunnel()` calls `HevTunBridge.stop()`.
   - `HevTunBridge.stop()` calls `TProxyStopService()`.
   - In `hev-jni.c:173`, `if (!thread_joinable) goto exit;` executes because `thread_joinable` was set to `0` during the first failed join. `exit:` returns `res = 0` (`JNI_TRUE`).
   - `TProxyStopService()` returns `true` on the second call!
   - `HevTunBridge.stop()` succeeds without error!
   - `disconnectTunnel()` completes its `try` block and executes `vpnInterface?.close()`, closing the `PFD` while the unjoined native worker thread (which failed its join on the first attempt) may still be running and accessing the underlying numeric file descriptor!

3. **Descriptor Safety Verdict:**
   - On initial stop failure: `PFD` retention works as intended (**`VERIFIED`**).
   - On repeated stop / retry: `PFD` is closed prematurely due to native state masking (**`NOT VERIFIED`**).
