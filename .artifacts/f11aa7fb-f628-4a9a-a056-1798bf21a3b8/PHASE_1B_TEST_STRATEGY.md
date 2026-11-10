# Phase 1B — Test Strategy & Verification Matrix

## 1. Executive Summary
This report specifies the comprehensive test matrix for verifying DpiTunnel across unit, integration, loopback, and physical device test environments.

## 2. Comprehensive Test Execution Matrix

| Test Suite / ID | Target Component | Test Description | Test Environment | Execution Status |
| :--- | :--- | :--- | :--- | :--- |
| **TEST-01:** `CoreConfigTest` | `HevSocksConfigBuilder` | Validates YAML generation for MTU 1400 and local SOCKS port. | Unit Test (JVM) | `EXECUTED` (Passed) |
| **TEST-02:** `DpiObfuscationEngineTest` | `PayloadBuilder`, `DpiTweakSettings` | Tests HTTP payload template parsing, token replacement, and validation. | Unit Test (JVM) | `EXECUTED` (Passed) |
| **TEST-03:** `TunnelArchitectureTest` | `EngineRegistry`, `TunnelProfile` | Tests engine lookup for `TunnelProtocol.HTTP` and profile validation. | Unit Test (JVM) | `EXECUTED` (Passed) |
| **TEST-04:** `PayloadBuilderTest` | `PayloadBuilder` | Tests Basic Auth encoding, custom User-Agent, and multi-segment pacing splits. | Unit Test (JVM) | `NOT EXECUTED` (Planned Phase 1B) |
| **TEST-05:** `GatewayLoopbackTest` | `HttpConnectSocksGateway` | Tests local SOCKS5 CONNECT request translation to HTTP CONNECT over `127.0.0.1` mock proxy. | Loopback Test | `NOT EXECUTED` (Planned Phase 1B) |
| **TEST-06:** `DescriptorCleanupTest` | `DpiVpnService`, `HevTunBridge` | Verifies TUN `PFD` remains open during native execution and closes only after native join. | Mock Service Test | `NOT EXECUTED` (Planned Phase 1B) |
| **TEST-07:** `StateTransitionTest` | `TunnelOrchestrator` | Verifies `DISCONNECTED` -> `CONNECTING` -> `TUNNELING` -> `CONNECTED` transitions on non-zero stats. | Unit Test (JVM) | `NOT EXECUTED` (Planned Phase 1B) |
| **TEST-08:** `PhysicalDeviceIntegrationTest` | Full Application Pipeline | Real HTTP Tweak VPN traffic forwarding on physical Android device with cellular/Wi-Fi connection. | Physical Android Device | `DEFERRED TO PHASE 1C` |
| **TEST-09:** `CensorshipBypassTest` | Obfuscation Engine | Testing HTTP Custom payload evasion against real Middlebox DPI hardware. | Staging / Remote Network | `DEFERRED TO PHASE 1C` |
| **TEST-10:** `ByeDPIEngineTest` | ByeDPI Engine | Native ByeDPI C library execution tests. | N/A | `BLOCKED / DEFERRED` |

## 3. Dispositions Summary
- **Unit Tests:** 22 JVM unit tests currently `EXECUTED` and passing.
- **Phase 1B Tests:** 4 additional JVM / loopback test suites planned for Phase 1B.
- **Phase 1C Tests:** Physical device and remote network integration tests formally `DEFERRED TO PHASE 1C`.
