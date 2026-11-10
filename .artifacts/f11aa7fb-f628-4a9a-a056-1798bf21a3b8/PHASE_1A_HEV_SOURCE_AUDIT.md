# Phase 1A — HEV SOCKS5 Tunnel Source Audit (Formal Disposition Pass)

## 1. Upstream Metadata
- **Component:** `hev-socks5-tunnel` v2.19.3 (`app/src/main/cpp/hev-socks5-tunnel-2.19.3`)
- **License:** MIT

## 2. Complete HEV Source Evidence & Concurrency Analysis (P0-1)
- **Source Files Inspected:** 
  - [hev-jni.c](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-jni.c)
  - [hev-main.c](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-main.c)
  - [hev-socks5-tunnel.c](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-socks5-tunnel.c)

- **Exact Source Excerpts & Line Numbers:**
  1. **`hev_socks5_tunnel_main_inner()` (`hev-main.c:30-75`):**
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

  2. **`TProxyStartService()` (`hev-jni.c:90-145`):**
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
     ```

  3. **`TProxyStopService()` (`hev-jni.c:160-175`):**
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

  4. **`hev_socks5_tunnel_stats()` (`hev-socks5-tunnel.c:856-873`):**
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

  5. **`hev_socks5_tunnel_fini()` (`hev-socks5-tunnel.c:782-805`):**
     ```c
     void
     hev_socks5_tunnel_fini (void)
     {
         LOG_D ("socks5 tunnel fini");
     retry:
         if (atomic_fetch_and (&tsync, ~(SYNC_SEND | SYNC_SENT)) & SYNC_WAIT) {
             usleep (500);
             goto retry;
         }
         mapped_dns_fini ();
         lwip_timer_task_fini ();
         lwip_io_task_fini ();
         event_task_fini ();
         gateway_fini ();
         tunnel_fini ();
         stat_tx_packets = 0;
         stat_rx_packets = 0;
         stat_tx_bytes = 0;
         stat_rx_bytes = 0;
     }
     ```

  6. **`TProxyGetStats()` (`hev-jni.c:195-210`):**
     ```c
     static jlongArray
     native_get_stats (JNIEnv *env, jobject thiz)
     {
         size_t tx_packets, rx_packets, tx_bytes, rx_bytes;
         jlongArray res;
         jlong array[4];
         hev_socks5_tunnel_stats (&tx_packets, &tx_bytes, &rx_packets, &rx_bytes);
         array[0] = tx_packets;
         array[1] = tx_bytes;
         array[2] = rx_packets;
         array[3] = rx_bytes;
         res = (*env)->NewLongArray (env, 4);
         (*env)->SetLongArrayRegion (env, res, 0, 4, array);
         return res;
     }
     ```

- **Execution Paths & Counter Enumeration:**
  - **Counters Declared:** `stat_tx_packets`, `stat_rx_packets`, `stat_tx_bytes`, `stat_rx_bytes` (`hev-socks5-tunnel.c:63-66`).
  - **RX Updates:** Executed in TUN output/write handler (`netif_output_handler` at `hev-socks5-tunnel.c:102-103`).
  - **TX Updates:** Executed in lwIP IO task read loop (`hev_socks5_tunnel_lwip_task_entry` at `hev-socks5-tunnel.c:379-380`).
  - **Resets:** Executed in `hev_socks5_tunnel_fini()` (`hev-socks5-tunnel.c:799-802`).
  - **Reads:** Executed via `hev_socks5_tunnel_stats()` (`hev-socks5-tunnel.c:856-873`) called from JNI `native_get_stats()` (`hev-jni.c:201`).
  - **Kotlin Call Chain:** `TunnelOrchestrator.startTelemetryLoop()` coroutine → `TrafficMonitor.tick()` → `HevTunBridge.stats()` → `TProxyService.TProxyGetStats()` → JNI `native_get_stats()` → `hev_socks5_tunnel_stats()`.
  - **Telemetry Cancellation & Native Shutdown Ordering:**
    1. Stopping the tunnel in `TunnelOrchestrator.stopTunnelInternal()` cancels `telemetryJob?.cancel()`.
    2. `activeEngine?.stop()` is invoked, calling `HevTunBridge.stop()`, which calls JNI `TProxyStopService()`.
    3. `TProxyStopService()` locks `pthread_mutex_t mutex`, invokes `hev_socks5_tunnel_quit()`, and performs `pthread_join(work_thread, NULL)`.
    4. The native worker thread exits `hev_socks5_tunnel_run()` and proceeds to `hev_socks5_tunnel_fini()`, resetting static counters (`stat_tx_packets = 0; stat_rx_packets = 0; stat_tx_bytes = 0; stat_rx_bytes = 0;`) before returning.
    *Concurrency Note:* Because telemetry coroutine cancellation happens on the Kotlin Dispatcher asynchronously without acquiring the C worker thread `pthread_mutex_t mutex`, a pending JNI `TProxyGetStats()` call executing simultaneously with worker shutdown could potentially read static counters while `hev_socks5_tunnel_fini()` resets them.

- **Synchronization Primitives & Concurrency Classification:**
  - Primitives: `pthread_mutex_t mutex` in `hev-jni.c` protects worker thread creation and termination (`native_start_service` and `native_stop_service`).
  - Concurrency Classification: `Potential unsynchronized HEV statistics counter access — NOT VERIFIED`.
  - Required Description: "The inspected excerpts do not establish that counter reads, updates and resets are protected by a common synchronization mechanism. Concurrent access remains unverified; no confirmed data race is claimed."

## 3. Forwarding Status
- **TCP Forwarding:** `TCP forwarding: implementation path identified; end-to-end functionality NOT VERIFIED`.
- **UDP Forwarding:** `OUT OF SCOPE`. `HttpConnectSocksGateway` implements SOCKS5 CONNECT only (`0x01`); UDP ASSOCIATE (`0x03`) is not implemented.
