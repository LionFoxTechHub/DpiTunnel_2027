# Phase 1A — Service Destruction & Lifecycle Audit Report (Revision 3)

## 1. Executive Summary & Revision History
- **Revision History:**
  - Rev 1: Analysis of `DpiVpnService.onDestroy()` control flow and `runBlocking` execution.
  - Rev 2: Added reference tracking during `orchestrator.release()`.
  - Rev 3 (Current): Detailed lifecycle trace of `onDestroy()`, `orchestrator.release()`, engine stop, and GC finalizer.

## 2. Complete Destruction Sequence Code Excerpt ([DpiVpnService.kt:200-225](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/service/DpiVpnService.kt#L200-L225))
```kotlin
    override fun onDestroy() {
        networkCallback?.let { connectivityManager?.unregisterNetworkCallback(it) }
        // Service destruction is synchronous; finish native stop before closing the
        // borrowed PFD or cancelling the scope that owns disconnect work.
        runBlocking(Dispatchers.IO) {
            runCatching { orchestrator.stopTunnel("Service destroyed") }
                .onFailure {
                    nativeShutdownFailed = true
                    addLog(LogLevel.ERROR, "VPN_SERVICE", "Native shutdown failed during service destroy; TUN descriptor retained: ${it.message}")
                }
        }
        if (!nativeShutdownFailed) {
            runCatching { vpnInterface?.close() }
            vpnInterface = null
        }
        orchestrator.release()
        serviceJob.cancel()
        super.onDestroy()
    }
```

## 3. Detailed Sequence Trace during Service Destruction

1. **Unregister Network Callback:** `connectivityManager?.unregisterNetworkCallback(it)` cleans up connectivity listeners.
2. **Synchronous Stop Execution:** `runBlocking(Dispatchers.IO) { orchestrator.stopTunnel("Service destroyed") }` executes on the IO dispatcher, waiting synchronously for native stop and thread join.
3. **Engine & Native Bridge Cleanup:**
   - `orchestrator.stopTunnel()` calls `stopTunnelInternal("Service destroyed")`.
   - `telemetryJob?.cancel()` cancels the telemetry coroutine loop.
   - `activeEngine?.stop()` calls `HttpProxyEngine.stop()`.
   - `HttpProxyEngine.stop()` calls `bridge.stop()`, invoking `TProxyStopService()`.
   - `gateway?.close()` closes the local SOCKS gateway `ServerSocket` and active sockets.
4. **Conditional PFD Release:**
   - If `runCatching` succeeds and `nativeShutdownFailed` is `false`: `vpnInterface?.close()` closes the TUN descriptor and sets `vpnInterface = null`.
   - If `runCatching` fails or `nativeShutdownFailed` is `true`: `vpnInterface?.close()` is skipped, retaining the `PFD` reference until service garbage collection.
5. **Orchestrator Release:**
   - `orchestrator.release()` executes `orchestratorScope.cancel()`, cancelling all background jobs owned by the orchestrator scope.
6. **Service Job Cancellation & Termination:**
   - `serviceJob.cancel()` cancels the main service scope.
   - `super.onDestroy()` completes Android service destruction.
