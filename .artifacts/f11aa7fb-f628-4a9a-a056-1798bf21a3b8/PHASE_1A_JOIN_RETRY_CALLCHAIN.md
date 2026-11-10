# Phase 1A — HEV Failed-Join Retry & Call-Chain Audit Report (Revision 3)

## 1. Executive Summary & Revision History
- **Revision History:**
  - Rev 1: Initial call-chain tracing of JNI stop return values and bridge exception handling.
  - Rev 2: Added caller inventory across `DpiVpnService`, `TunnelOrchestrator`, and `HttpProxyEngine`.
  - Rev 3 (Current): Added complete verbatim native C function implementations for `TProxyStartService()`, `TProxyStopService()`, `hev_socks5_tunnel_run()`, `hev_socks5_tunnel_quit()`, `hev_socks5_tunnel_init()`, and `hev_socks5_tunnel_fini()`.

## 2. Verbatim Native C Function Implementations

### A. `TProxyStartService()` ([hev-jni.c:113-162](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-jni.c#L113-L162))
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

### B. `TProxyStopService()` ([hev-jni.c:164-185](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-jni.c#L164-L185))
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

### C. `hev_socks5_tunnel_run()` ([hev-socks5-tunnel.c:810-825](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-socks5-tunnel.c#L810-L825))
```c
int
hev_socks5_tunnel_run (void)
{
    LOG_D ("socks5 tunnel run");

    if (atomic_fetch_and (&tsync, ~SYNC_STOP) & SYNC_STOP)
        return 0;

    task_event = hev_task_ref (task_event);
    hev_task_run (task_event, event_task_entry, NULL);

    task_lwip_io = hev_task_ref (task_lwip_io);
    hev_task_run (task_lwip_io, lwip_io_task_entry, NULL);

    task_lwip_timer = hev_task_ref (task_lwip_timer);
    hev_task_run (task_lwip_timer, lwip_timer_task_entry, NULL);

    WRITE_ONCE (run, 1);
    hev_task_system_run ();

    return 0;
}
```

### D. `hev_socks5_tunnel_quit()` ([hev-main.c:121-125](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-main.c#L121-L125))
```c
void
hev_socks5_tunnel_quit (void)
{
    hev_socks5_tunnel_stop ();
}
```

### E. `hev_socks5_tunnel_init()` ([hev-socks5-tunnel.c:735-775](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-socks5-tunnel.c#L735-L775))
```c
int
hev_socks5_tunnel_init (int tun_fd)
{
    int res;

    LOG_D ("socks5 tunnel init");

    res = tunnel_init (tun_fd);
    if (res < 0)
        goto exit;

    res = gateway_init ();
    if (res < 0)
        goto exit;

    res = event_task_init ();
    if (res < 0)
        goto exit;

    res = lwip_io_task_init ();
    if (res < 0)
        goto exit;

    res = lwip_timer_task_init ();
    if (res < 0)
        goto exit;

    res = mapped_dns_init ();
    if (res < 0)
        goto exit;

    signal (SIGPIPE, SIG_IGN);

    hev_task_mutex_init (&mutex);

    atomic_fetch_or (&tsync, SYNC_SEND);

    return 0;

exit:
    hev_socks5_tunnel_fini ();
    return -1;
}
```

### F. `hev_socks5_tunnel_fini()` ([hev-socks5-tunnel.c:780-805](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-socks5-tunnel.c#L780-L805))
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

## 3. Variable Inventory & Declarations in `hev-jni.c`
- `work_thread`: Declared as `static pthread_t work_thread;` (`hev-jni.c:49`). Assigned in `native_start_service` (`hev-jni.c:151`). Read in `pthread_join(work_thread, NULL)` (`hev-jni.c:129, 178`).
- `thread_joinable`: Declared as `static int thread_joinable;` (`hev-jni.c:47`). Assigned `1` on successful `pthread_create` (`hev-jni.c:159`). Cleared to `0` in `native_start_service` (`hev-jni.c:130`) and `native_stop_service` (`hev-jni.c:180`).
- `is_running`: Declared as `static atomic_int is_running;` (`hev-jni.c:46`). Stored `1` in `native_start_service` (`hev-jni.c:150`). Stored `0` in `thread_handler` (`hev-jni.c:107`), `native_start_service` failure (`hev-jni.c:153`), and `native_stop_service` (`hev-jni.c:181`).
- `tdata->fd`: Field `int fd;` in `struct _ThreadData` (`hev-jni.c:43`). Assigned `tdata->fd = fd;` in `native_start_service` (`hev-jni.c:135`). Passed to `hev_socks5_tunnel_main(..., tdata->fd)` in `thread_handler` (`hev-jni.c:105`).
- `res`: In `native_stop_service`, initialized as `int res = 0;` (`hev-jni.c:165`). Assigned result of `pthread_join(work_thread, NULL)` (`hev-jni.c:178`).

## 4. Analysis of Failed-Join Consequences
1. **Unconditional Clearing:** In `native_stop_service()`, when `pthread_join()` fails and returns non-zero, `thread_joinable` is cleared to `0` regardless.
2. **False Success Masking on Retry:** A second call to `native_stop_service()` evaluates `if (!thread_joinable) goto exit;`. Since `res` is initialized to `0` at line 165, `exit:` evaluates `res == 0 ? JNI_TRUE : JNI_FALSE` and returns `JNI_TRUE` **falsely**, masking the native join error and allowing Kotlin to close `vpnInterface` (`PFD`).
3. **Unchecked Handle Overwrite on Restart:** In `native_start_service()`, if `thread_joinable == 1`, `pthread_join()` is called but its return value is ignored. `thread_joinable` is set to `0`, and line 151 spawns a new thread, overwriting `work_thread`.
