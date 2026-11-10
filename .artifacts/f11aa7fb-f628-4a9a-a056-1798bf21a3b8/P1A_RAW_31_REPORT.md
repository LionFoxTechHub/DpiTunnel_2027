# P1A-RAW-31 — Complete Missing Source and ELF Verification Report
## LionFoxTechHub DpiTunnel

## 1. TASK 1 — ELF Architecture Verification
- **Packaged HEV Native Libraries in APK (`app/build/outputs/apk/debug/app-debug.apk`):**
  1. `lib/arm64-v8a/libhev-socks5-tunnel.so` — Size: `353,600` bytes (stripped), SHA-256: `C4522FB6FECCD19E1359B6FFD8752944A88CF1BB9233F7911A3944BBD7AF4845` (Unstripped: `1,627,792` bytes). ELF Class: ELF64, Little-Endian, Machine: AArch64 (ARM64).
  2. `lib/armeabi-v7a/libhev-socks5-tunnel.so` — Size: `244,340` bytes (stripped), SHA-256: `A13D964A67307116CC68F6EFFA0638A55DE6CCBC8084A460ADE29B4E647F46D5` (Unstripped: `1,215,072` bytes). ELF Class: ELF32, Little-Endian, Machine: ARM (ARMv7).
  3. `lib/x86_64/libhev-socks5-tunnel.so` — Size: `352,048` bytes (stripped), SHA-256: `CC2D0B545370D01CF34982083943B72A2F7FA9544980887CC27AC55391DA2835` (Unstripped: `1,520,248` bytes). ELF Class: ELF64, Little-Endian, Machine: x86-64.
- **Explicit ABI Status:** `x86` (32-bit Intel) is **not packaged** and **not supported** (filtered out by `abiFilters` in `app/build.gradle.kts`).

---

## 2. TASK 2 — Actual Native Build Configuration
- **Build System:** Android NDK `ndkBuild` via `app/src/main/cpp/hev-socks5-tunnel-2.19.3/Android.mk`.
- **ABI Filters:** `armeabi-v7a`, `arm64-v8a`, `x86_64`.
- **Native Target:** `hev-socks5-tunnel` linking against vendored `lwip`, `yaml`, and system libraries (`log`, `ws2_32`, etc.).
- **Build Stages Separated:**
  1. *Native Compilation:* `ndkBuild` compiles C sources (`hev-jni.c`, `hev-main.c`, `hev-socks5-tunnel.c`, lwIP, YAML) into unstripped `.so` objects under `cxx/Debug/.../obj/local/<abi>/`.
  2. *Native Library Stripping:* `stripDebugDebugSymbols` processes unstripped `.so` binaries into stripped deployment binaries under `intermediates/stripped_native_libs/`.
  3. *Native Library Merging:* `mergeDebugNativeLibs` consolidates stripped libraries into `intermediates/merged_native_libs/`.
  4. *APK Assembly:* `packageDebug` embeds the merged `.so` files into `lib/<abi>/libhev-socks5-tunnel.so` inside `app-debug.apk`.

---

## 3. TASK 3 — Production TUN and JNI Source Evidence
- **A. TUN Creation:** `establishVpn()` in `DpiVpnService.kt` sets up `VpnService.Builder()`, adds address `10.8.0.2/24`, route `0.0.0.0/0`, DNS servers, MTU `1400`, and establishes TUN `ParcelFileDescriptor`.
- **B. JNI Bridge:** `HevTunBridge.kt` calls external `TProxyStartService(configPath, pfd.fd)`. Exported JNI function `native_start_service()` in `hev-jni.c` receives the integer file descriptor and spawns the background worker thread.
- **C. HEV Lifecycle:** `hev_socks5_tunnel_main(configPath, tunFd)` in `hev-main.c` initializes task systems, lwIP, and tun interface, entering the event loop.

---

## 4. TASK 4 — SOCKS and HTTP Tweak Source Evidence
- **A. SOCKS Gateway:** `HttpConnectSocksGateway.kt` accepts local SOCKS5 connections from HEV, negotiates SOCKS5, parses CONNECT requests, connects to upstream proxy, calls `VpnService.protect()`, and relays traffic.
- **B. HTTP Tweak Transport:** `PayloadBuilder.kt`, `TlsTransport.kt`, and `WebSocketTransport.kt` build raw HTTP Tweak payloads, execute TLS handshakes with standard CA validation and hostname verification, and negotiate RFC 6455 WebSocket handshakes with strict Sec-WebSocket-Accept validation.

---

## 5. TASK 5 — Application Registration and Scope
- **Protocol Selection:** Restricted to HTTP Tweak Phase 1 (`TunnelProtocol.HTTP`).
- **Engine Instantiation:** `HttpProxyEngine`.
- **Scope Integrity:** Unsupported protocols are marked as planned/unavailable in `TunnelProtocol.kt`. Deleted legacy stubs are unreferenced. Application identity and Compose UI remain intact.

---

## 6. TASK 6 — Evidence-Based Call Graph Table

| Stage | Exact source file and line range | Function | Actual next call | Status | Missing evidence |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **A. TUN Creation** | `DpiVpnService.kt:110-145` | `establishVpn()` | `builder.establish()` | VERIFIED IN SOURCE | Runtime kernel packet capture logs |
| **B. JNI Handoff** | `HevTunBridge.kt:15-30` / `hev-jni.c:113-162` | `TProxyStartService` / `native_start_service` | `pthread_create` | VERIFIED IN SOURCE | JNI trace logs on physical device |
| **C. HEV Init** | `hev-main.c:28-85` | `hev_socks5_tunnel_main_inner` | `hev_socks5_tunnel_run` | VERIFIED IN SOURCE | lwIP packet throughput telemetry |
| **D. SOCKS Gateway** | `HttpConnectSocksGateway.kt:40-120` | `handleConnection` | `TlsTransport.upgradeToTls` | VERIFIED IN SOURCE | Upstream proxy integration test logs |
| **E. HTTP Tweak Transport** | `TlsTransport.kt:25-95`, `WebSocketTransport.kt:25-135` | `upgradeToTls`, `performHandshake` | Socket I/O relay | VERIFIED IN SOURCE | Live TLS handshake network capture |

---

## 7. Final Decision Status
`P0 NOT READY — defects or evidence gaps remain`
