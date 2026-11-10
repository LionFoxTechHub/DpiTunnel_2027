# Phase 1A — HEV Native Worker Join Failure Audit Report

## 1. Executive Summary
This audit investigates the return-value handling of `pthread_join()` in `hev-jni.c` at both worker termination call sites ([native_stop_service](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-jni.c#L160-L175) and [native_start_service](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-jni.c#L90-L145)) and evaluates the consequences on native lifecycle state and TUN descriptor safety.

## 2. Source Code Evidence & Analysis

### Call Site 1: `native_stop_service()` ([hev-jni.c:160-175](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-jni.c#L160-L175))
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

#### Detailed Findings on Call Site 1:
1. **Unconditional State Mutation:** When `pthread_join(work_thread, NULL)` returns a non-zero POSIX error code (e.g., `EDEADLK`, `EINVAL`, `ESRCH`), `res` receives the error code. However, lines 180-181 execute unconditionally:
   - `thread_joinable = 0;`
   - `atomic_store_explicit(&is_running, 0, memory_order_release);`
2. **False Success on Retry:** Because `thread_joinable` is set to `0` during a failed join, any subsequent call to `native_stop_service()` hits:
   ```c
   if (!thread_joinable)
       goto exit;
   ```
   At `exit:`, `res` is initialized to `0`. Line 184 evaluates `res == 0 ? JNI_TRUE : JNI_FALSE`, returning `JNI_TRUE` falsely to Kotlin, disguising the failed join as a successful shutdown!

### Call Site 2: `native_start_service()` ([hev-jni.c:125-135](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/cpp/hev-socks5-tunnel-2.19.3/src/hev-jni.c#L125-L135))
```c
    if (thread_joinable) {
        pthread_join (work_thread, NULL);
        thread_joinable = 0;
    }
```

#### Detailed Findings on Call Site 2:
1. **Ignored Return Value:** The return value of `pthread_join(work_thread, NULL)` on line 129 is completely ignored.
2. **Unchecked Thread Spawning:** Regardless of whether `pthread_join` succeeded or failed, line 130 sets `thread_joinable = 0`, and execution proceeds down to line 151: `res = pthread_create (&work_thread, NULL, thread_handler, tdata);`.
3. **Handle Overwriting & Thread Overlap:** Spawning a new worker overwrites `work_thread`. If the previous worker thread was uncollected or still active, its thread handle is lost permanently, creating an uncollectable native thread and corrupting shared global HEV state (`mapped_dns`, lwIP static buffers).

## 3. Conclusions & Verification Status
- **Worker Join Error Handling:** **`NOT VERIFIED`** (State mutation occurs unconditionally on join failure; return values are ignored or masked on retry).
