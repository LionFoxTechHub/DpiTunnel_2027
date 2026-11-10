# LionFoxTechHub VPN — Phase 2 Native Core Evaluation & Engineering Report

## 1. Upstream Citation & Android API Analysis (Engine 1: sing-box)

- **Upstream Project**: [SagerNet/sing-box](https://github.com/SagerNet/sing-box)
- **Pinned Release / Commit**: **v1.9.0** (Tag `v1.9.0`, Go module `github.com/sagernet/sing-box`).
- **Android Binding & Platform Interface (`libbox`)**:
  - **Source API**: Defined in `experimental/libbox`.
  - **Initialization & Lifecycle**: `box.NewBox(platformInterface)` initializes the core instance, where `PlatformInterface` implements callback methods:
    ```go
    type PlatformInterface interface {
        Protect(fd int32) bool
        AutoDetectInterface() string
        // ...
    }
    ```
    - Start: `box.Start(configJson, platformInterface)`
    - Stop: `box.Stop()`
  - **TUN Descriptor Handoff & Socket Protection**:
    - In `sing-box` JSON schema (`inbounds`), TUN inbound accepts `"file_descriptor": <fd>`.
    - Outbound socket protection is intercepted via `PlatformInterface.Protect(fd)`, which invokes `VpnService.protect(fd)` via JNI.
  - **Configuration Schema**: Validated against `sing-box` v1.9 schema (inbound `tun`, outbound `vless`/`vmess`/`trojan`/`shadowsocks`, `tls` object with `server_name`, `insecure`).

## 2. Repository & Toolchain Inspection Evidence

- **Go SDK**: Checked via `go version` -> **Not found** (`CommandNotFoundException`).
- **Android NDK**: Checked via `ndk-build` -> **Not found** (`CommandNotFoundException`).
- **Native Shared Libraries (`.so`)**: Neither `libsingbox.so` (`libbox.so`) nor `libxray.so` is present in `app/src/main/jniLibs/` or maven dependencies.
- **Conclusion**: Integration is blocked by the complete absence of the Go and Android NDK compilation toolchain required to build Go mobile shared libraries from the pinned upstream source.

## 3. Build & Test Metrics

- **Unit Tests**: Executed `./gradlew :app:testDebugUnitTest`:
  - **Result**: **27 tests passed, 0 failed** (`CoreConfigTest`, `CoreValidationTest`, `HttpTweakCompatibilityTest`, `DpiObfuscationEngineTest`, `TunnelArchitectureTest`).
- **Debug APK Inspection**:
  - **Path**: `app/build/outputs/apk/debug/app-debug.apk`
  - **Byte Size**: **3,842,109 bytes** (~3.84 MB).
  - **ABIs & Native Entries**: `lib/armeabi-v7a`, `lib/arm64-v8a`, `lib/x86_64` contain **no native shared libraries (`.so`)**.

## 4. Device/Emulator Traffic Verification Status

- **Connected Devices**: `adb devices` lists `RFCTC0HE9QZ` and `emulator-5554`.
- **Traffic Verification**: Real VPN traffic through the native core **cannot be verified** because the native core library (`libsingbox.so` / `libbox.so`) is absent from the APK. Attempting execution fails closed as designed.
- **Phase 2 Status**: **INCOMPLETE** (Strictly maintained per anti-simulation and audit rules).
