# Phase 1A — HEV Join Failure Evidence & Verification Report

## 1. Verbatim Source Excerpts & Verification Analysis

### Excerpt 1: JNI Join in `native_stop_service` ([hev-jni.c:173-184](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-jni.c#L173-L184))
```c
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
```
- **What it proves:** `pthread_join(work_thread, NULL)` is executed, storing the return value in `res`. Line 180 (`thread_joinable = 0;`) and line 181 (`atomic_store_explicit(&is_running, 0, ...)`) execute unconditionally without testing whether `res == 0`.
- **What it does NOT prove:** It does NOT prove that worker thread termination succeeded if `res != 0`.

### Excerpt 2: JNI Join in `native_start_service` ([hev-jni.c:128-131](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-jni.c#L128-L131))
```c
    if (thread_joinable) {
        pthread_join (work_thread, NULL);
        thread_joinable = 0;
    }
```
- **What it proves:** `native_start_service()` attempts to collect a joinable previous worker before spawning a new worker thread.
- **What it does NOT prove:** It does NOT check the return value of `pthread_join`. If `pthread_join` fails, `thread_joinable` is set to `0` anyway, and `pthread_create(&work_thread, ...)` executes, overwriting `work_thread`.

### Excerpt 3: Descriptor Retention in Kotlin ([DpiVpnService.kt:175-184](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/service/DpiVpnService.kt#L175-L184))
```kotlin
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
```
- **What it proves:** When `orchestrator.stopTunnel()` throws an exception, `DpiVpnService` catches it, sets `nativeShutdownFailed = true`, and skips `vpnInterface?.close()`.
- **What it does NOT prove:** It does NOT protect against a second stop request, because `TProxyStopService()` returns `true` on retry when `thread_joinable == 0`, causing the second stop request to succeed falsely and close `vpnInterface`.
