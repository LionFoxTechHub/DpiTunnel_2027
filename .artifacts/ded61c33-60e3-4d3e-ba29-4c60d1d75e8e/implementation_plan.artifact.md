# LionFoxTechHub VPN — Phase 2 P0 Engineering Correction Plan

## Audit Objective
Address all P0 and P1 audit findings: eliminate fake TCP socket connectivity checks, enforce strict native core integration (`libsingbox.so` / `libxray.so` or fail closed), implement rigorous TUN lifecycle management without descriptor leaks, enforce strict schema validation without silent credential fallbacks, implement the 9-state connection lifecycle, and maintain Phase 2 as **INCOMPLETE** until genuine native core execution is verified.

## P0 & P1 Requirements Addressed

1. **Native Integration & Binary Verification**:
   - Explicitly define integration contracts for `sing-box` (v1.9.x, `libsingbox.so`, JNI entrypoints `Java_io_nekohasekai_sagernet_box_Box_*` or Go mobile binding `io.nekohasekai.sagernet.box.Box`) and `Xray-core` (v1.8.x, `libxray.so`, JNI/Go binding `com.xtls.xray.Xray`).
   - Implement fail-closed loading: if native `.so` libraries are not present in the APK/runtime, throw an explicit `UnsatisfiedLinkError` / initialization failure rather than simulating success via raw TCP sockets.
2. **TUN Lifecycle & Descriptor Ownership**:
   - Maintain `ParcelFileDescriptor` ownership safely until native core initialization consumes the file descriptor via native API (e.g. `file_descriptor` or `fd`).
   - Prevent leaks, ensure proper cleanup on stop, and prevent concurrent engine execution on the same TUN interface.
3. **Configuration Builders & Strict Validation**:
   - `XrayConfigBuilder` and `SingBoxConfigBuilder` updated to validate all required parameters (serverHost, serverPort, uuidOrPassword).
   - Removed all hardcoded fallback credentials (`d342d11e-...`).
   - If credentials or required parameters are missing/blank, throw `IllegalArgumentException` (fail closed).
   - Validate protocol-specific authentication (VLESS UUID, VMess UUID/alterId, Trojan password, Shadowsocks method/password).
4. **Explicit Engine Selection & Capability Matrices**:
   - Separate capability matrices for `XrayCoreEngine` and `SingBoxEngine`.
   - Explicit engine selection via `EngineRegistry` with protocol compatibility checking.
5. **9-State Connection Lifecycle**:
   - Implement explicit states:
     1. `CONFIG_VALIDATION`
     2. `CORE_INITIALIZING`
     3. `CORE_RUNNING`
     4. `TUN_ESTABLISHING`
     5. `CONNECTIVITY_VERIFYING`
     6. `CONNECTED`
     7. `DISCONNECTING`
     8. `DISCONNECTED`
     9. `ERROR`
6. **Security & Credential Protection**:
   - Ensure credentials (UUIDs, passwords) are never logged.
   - Fail closed when `SocketProtector.protect()` fails.
7. **Testing**:
   - Unit and integration tests verifying strict configuration rejection of incomplete profiles, state machine transitions, and native loading failure handling.

## Proposed Changes

### [NEW / MODIFY] Core Integration & Builders
- **[XrayConfigBuilder.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/core/XrayConfigBuilder.kt)**: Strict validation, no fallback credentials, schema adherence for Xray-core v1.8.x.
- **[SingBoxConfigBuilder.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/core/SingBoxConfigBuilder.kt)**: Strict validation, no fallback credentials, schema adherence for sing-box v1.9.x.
- **[XrayCoreEngine.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/engine/XrayCoreEngine.kt)**: Native JNI loading check (`libxray.so`), fail-closed on missing binary, strict state machine (`CONFIG_VALIDATION` -> `CONNECTED`), proper TUN fd handover.
- **[SingBoxEngine.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/engine/SingBoxEngine.kt)**: Native JNI loading check (`libsingbox.so`), fail-closed on missing binary, strict state machine, proper TUN fd handover.
- **[EngineState.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/main/java/com/example/tunnel/TunnelEngine.kt)** (or `EngineState` definition): Update states to include the 9 mandatory connection states.

### [NEW] Tests
- **[CoreValidationTest.kt](file:///C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027/app/src/test/java/com/example/CoreValidationTest.kt)**: Tests strict validation, missing credential rejection, fail-closed native loading, and state machine transitions.
