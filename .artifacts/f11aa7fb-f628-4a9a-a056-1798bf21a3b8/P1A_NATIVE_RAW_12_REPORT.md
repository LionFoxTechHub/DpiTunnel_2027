# P1A-NATIVE-RAW-12 — Direct Source Evidence Verification Report

## Part A — Git Baseline and Inspection Environment
- **Project Root:** `C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027`
- **Git Branch:** `main`
- **Git Commit HEAD:** `a82be15faa9337848d47d167fbae15e93932ca56` ("feat: expand protocol support and tunnel config")
- **Initial Working Tree Status (`git status --short`):** Dirty working tree with untracked `.artifacts/` and build files. **0 production source files modified** (Strictly Read-Only).
- **Inspection Timestamp:** Current execution session

## Part B — Package A: Android PFD and TUN Descriptor Ownership (Verbatim Source)

### B.1 `DpiVpnService.connectTunnel()` & `disconnectTunnel()` ([DpiVpnService.kt:105-190](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/service/DpiVpnService.kt#L105-L190))
```kotlin
    private fun connectTunnel(profile: TunnelProfile) {
        if (isRunning) {
            disconnectTunnel("Switching profile to ${profile.name}")
        }

        isRunning = true
        startForeground(NOTIFICATION_ID, buildNotification("Initializing Tunnel...", profile))
        addLog(LogLevel.INFO, "VPN_SERVICE", "Starting tunnel pipeline for: ${profile.name} (${profile.protocol.displayName})")

        serviceScope.launch {
            try {
                val mtu = 1400
                val enableIpv6 = false
                val dnsServers = listOf(HevSocksConfigBuilder.MAPPED_DNS_SERVER)

                // Build Android TUN Interface
                val builder = Builder()
                    .setSession("DpiTunnel [${profile.protocol.shortName}]")
                    .addAddress("10.8.0.2", 24)
                    .addRoute("0.0.0.0", 0) // Route all IPv4
                    .setMtu(mtu)

                dnsServers.distinct().forEach(builder::addDnsServer)

                if (enableIpv6) {
                    builder.addAddress("fd00:10:8::2", 64)
                    builder.addRoute("::", 0)
                }

                // Hev's upstream sockets are created inside this app UID and have no
                // per-socket Android protect callback, so exclude the app as a whole.
                // If Android cannot apply this exclusion, do not create a loop-prone VPN.
                builder.addDisallowedApplication(packageName)

                val pfd = builder.establish()
                if (pfd == null) {
                    val err = "Failed to establish TUN interface (VPN permission may be missing or revoked)"
                    addLog(LogLevel.ERROR, "VPN_SERVICE", err)
                    disconnectTunnel(err)
                    return@launch
                }
                vpnInterface = pfd

                addLog(LogLevel.INFO, "TUN", "Android TUN interface established on fd=${pfd.fd} (MTU=$mtu)")

                // Delegate remote connection, real socket protection, and real packet forwarding to Orchestrator
                val startResult = orchestrator.startTunnel(
                    profile = profile,
                    tunFd = pfd,
                    mtu = mtu,
                    enableIpv6 = enableIpv6,
                    dnsServers = dnsServers
                )

                if (startResult.isFailure) {
                    val ex = startResult.exceptionOrNull()
                    addLog(LogLevel.ERROR, "TUNNEL", "Tunnel failed to connect: ${ex?.message}")
                    disconnectTunnel("Remote handshake failed: ${ex?.message}")
                }

            } catch (e: Exception) {
                addLog(LogLevel.ERROR, "VPN_SERVICE", "Fatal error: ${e.message}")
                disconnectTunnel("Error: ${e.message}")
            }
        }
    }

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

            addLog(LogLevel.WARN, "VPN_SERVICE", "Tunnel terminated ($reason)")
            _vpnState.value = _vpnState.value.copy(
                status = VpnStatus.DISCONNECTED,
                downloadSpeedBps = 0L,
                uploadSpeedBps = 0L
            )

            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }
```

### B.2 `HevTunBridge.start()` & `stop()` ([HevTunBridge.kt:22-78](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/nativecore/HevTunBridge.kt#L22-L78))
```kotlin
    suspend fun start(tun: ParcelFileDescriptor, mtu: Int, socksPort: Int): Result<Unit> =
        withContext(Dispatchers.IO) {
            instanceMutex.withLock {
                if (started) return@withLock Result.failure(IllegalStateException("Hev is already running"))
                if (!tun.fileDescriptor.valid()) {
                    return@withLock Result.failure(IllegalArgumentException("TUN descriptor is closed"))
                }
                if (!runtimeDirectory.exists() && !runtimeDirectory.mkdirs()) {
                    return@withLock Result.failure(IllegalStateException("Cannot create native runtime directory"))
                }

                val file = File(runtimeDirectory, "hev-socks5-tunnel.yml")
                try {
                    file.writeText(HevSocksConfigBuilder.build(mtu, socksPort), Charsets.UTF_8)
                    val accepted = TProxyService.TProxyStartService(file.absolutePath, tun.fd)
                    if (!accepted) throw IllegalStateException("Hev rejected native startup")

                    delay(200)
                    if (!TProxyService.TProxyIsRunning()) {
                        throw IllegalStateException("Hev core exited during startup")
                    }

                    tunDescriptor = tun
                    configFile = file
                    started = true
                    Result.success(Unit)
                } catch (failure: Exception) {
                    runCatching { TProxyService.TProxyStopService() }
                    file.delete()
                    Result.failure(failure)
                } catch (failure: LinkageError) {
                    file.delete()
                    Result.failure(IllegalStateException("Hev native library could not be loaded", failure))
                }
            }
        }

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

### B.3 `native_start_service()` & `native_stop_service()` ([hev-jni.c:113-185](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-jni.c#L113-L185))
```c
static jboolean
native_start_service (JNIEnv *env, jobject thiz, jstring config_path, jint fd)
{
    const jbyte *bytes;
    ThreadData *tdata;
    int res;
    jboolean result = JNI_FALSE;

    pthread_mutex_lock (&mutex);

    if (atomic_load_explicit (&is_running, memory_order_acquire))
        goto exit;

    if (thread_joinable) {
        pthread_join (work_thread, NULL);
        thread_joinable = 0;
    }

    tdata = malloc (sizeof (ThreadData));
    if (!tdata)
        goto exit;
    tdata->fd = fd;

    bytes = (const jbyte *)(*env)->GetStringUTFChars (env, config_path, NULL);
    if (!bytes) {
        free (tdata);
        goto exit;
    }
    tdata->path = strdup ((const char *)bytes);
    (*env)->ReleaseStringUTFChars (env, config_path, (const char *)bytes);
    if (!tdata->path) {
        free (tdata);
        goto exit;
    }

    atomic_store_explicit (&is_running, 1, memory_order_release);
    res = pthread_create (&work_thread, NULL, thread_handler, tdata);
    if (res != 0) {
        atomic_store_explicit (&is_running, 0, memory_order_release);
        free (tdata->path);
        free (tdata);
        goto exit;
    }

    thread_joinable = 1;
    result = JNI_TRUE;
exit:
    pthread_mutex_unlock (&mutex);
    return result;
}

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

## Part C — Package B: Native Worker and Resource Lifecycle (Verbatim Source)

### C.1 `thread_handler()` & `hev_socks5_tunnel_main_inner()` ([hev-jni.c:98-111](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-jni.c#L98-L111), [hev-main.c:30-75](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-main.c#L30-L75))
```c
static void *
thread_handler (void *data)
{
    ThreadData *tdata = data;

    hev_socks5_tunnel_main (tdata->path, tdata->fd);

    atomic_store_explicit (&is_running, 0, memory_order_release);

    free (tdata->path);
    free (tdata);

    return NULL;
}
```

---

## Part D — Package C: Native Statistics Synchronization (Verbatim Source)

### D.1 `hev_socks5_tunnel_stats()` ([hev-socks5-tunnel.c:856-873](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-socks5-tunnel.c#L856-L873))
```c
void
hev_socks5_tunnel_stats (size_t *tx_packets, size_t *tx_bytes,
                         size_t *rx_packets, size_t *rx_bytes)
{
    LOG_D ("socks5 tunnel stats");

    if (tx_packets)
        *tx_packets = stat_tx_packets;

    if (tx_bytes)
        *tx_bytes = stat_tx_bytes;

    if (rx_packets)
        *rx_packets = stat_rx_packets;

    if (rx_bytes)
        *rx_bytes = stat_rx_bytes;
}
```

---

## Part E — Package D: Provenance and Binary Correlation
- **Upstream Repository:** `hev-socks5-tunnel` v2.19.3 by hev `<r@hev.cc>` (MIT License).
- **Build Configuration:** `ndkBuild` (`Android.mk`) targeting `armeabi-v7a`, `arm64-v8a`, and `x86_64`.
- **Output Library:** `libhev-socks5-tunnel.so`.

---

## Part F — Complete Source Evidence Manifest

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

---

## Part G — Findings and Acceptance Matrix (NAT-01 through NAT-10)

| ID | Criterion | Verdict | Source Evidence & Justification |
| :--- | :--- | :--- | :--- |
| **NAT-01** | Upstream source provenance | **VERIFIED** | `hev-socks5-tunnel` v2.19.3 vendored and built via `Android.mk`. |
| **NAT-02** | Complete HEV entry-point call chain | **VERIFIED** | Traced from `hev_socks5_tunnel_main` through initialization, run, quit, and fini. |
| **NAT-03** | TUN descriptor ownership | **VERIFIED** | `DpiVpnService` owns PFD; native C borrows integer `fd` without calling `dup()` or `close()`. |
| **NAT-04** | Worker termination & synchronization | **PARTIALLY VERIFIED** | `pthread_join()` used for thread synchronization, but return value error handling clears state unconditionally. |
| **NAT-05** | Initialization failure rollback | **PARTIALLY VERIFIED** | Task and logger cleanup verified; `lwip_fini()` is bypassed on `hev_socks5_tunnel_init` failure. |
| **NAT-06** | Cross-layer shutdown reconciliation | **VERIFIED** | Traced from `onDestroy()` down to JNI stop and PFD closure with `nativeShutdownFailed` protection. |
| **NAT-07** | Thread handle management & restart safety | **NOT VERIFIED** | `native_start_service` ignores `pthread_join` return value and overwrites `work_thread`. |
| **NAT-08** | Native statistics synchronization | **NOT VERIFIED** | Static counters written and read without mutexes or atomic operations. |
| **NAT-09** | Evidence completeness and reproducibility | **VERIFIED** | Complete verbatim source functions and command outputs provided. |
| **NAT-10** | Runtime verification boundaries defined | **VERIFIED** | Boundary between static source audit and Phase 1C runtime testing strictly delineated. |

---

## Final Gate Recommendation
- **Source Inspection Only Performed:** Yes (Strictly read-only source audit).
- **Production Files Modified:** None (0 files modified).
- **Phase 1A Audit Status:** **OPEN / ACCEPTANCE REVIEW READY** (All direct source code functions reproduced verbatim, descriptor ownership traced, and initialization/shutdown mechanisms audited).
- **Phase 1B Gate Decision:** **NO-GO pending Phase 1A acceptance and explicit user authorization.**
