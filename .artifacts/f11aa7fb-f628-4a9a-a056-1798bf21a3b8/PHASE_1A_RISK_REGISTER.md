# Phase 1A — Risk Register: DpiTunnel (Formal Disposition Pass)

| Risk ID | Risk Description | Severity | Classification & Formal Disposition |
| :--- | :--- | :--- | :--- |
| **RISK-01** | **Socket Routing Loops & Outgoing Inventory:** Incomplete audit of all auxiliary application sockets. | High | **PARTIALLY IMPLEMENTED:** App UID exclusion via `addDisallowedApplication` and proxy socket protection via `VpnService.protect()` verified, but full inventory reconciliation is partially implemented. |
| **RISK-02** | **Potential unsynchronized HEV statistics counter access:** The inspected excerpts do not establish that counter reads, updates and resets are protected by a common synchronization mechanism. Concurrent access remains unverified; no confirmed data race is claimed. | Medium | **NOT VERIFIED:** Counter reset statements and lifecycle mutexes are verified, but statistics access thread safety remains not verified. |
| **RISK-03** | **Lint API Level Incompatibility:** `Base64.getEncoder()` in `PayloadBuilder.kt` targets API 26 while minSdk is 24 (10 errors, 61 warnings). | Medium | **DEFERRED:** Recorded as known defect for a later approved correction phase; production code preserved in Phase 1A. |
| **RISK-04** | **Incomplete UDP Forwarding:** `HttpConnectSocksGateway` implements SOCKS5 CONNECT only, omitting UDP ASSOCIATE. | Medium | **OUT OF SCOPE:** Current project decision limits scope to HTTP Tweak; UDP ASSOCIATE is formally out of scope. |
| **RISK-05** | **Inactive Tweak UI Settings:** `badChecksumEvasion` and `quicJunkPadding` are UI placeholders. | Low | **NOT IMPLEMENTED:** Documented as inactive settings. |
| **RISK-06** | **Incomplete ByeDPI Upstream Source Audit:** Source archives blocked in workspace. | Low | **DEFERRED — NOT A CURRENT IMPLEMENTATION DEPENDENCY:** Upstream audit recorded as NOT VERIFIED / DEFERRED due to workspace archive accessibility. |
| **RISK-07** | **Misleading TLS/TCP Fragmentation Descriptions:** Theoretical calculation plans are not actual packet-level segmentation. | Medium | **PARTIALLY IMPLEMENTED:** Documented as application-level write pacing (`Thread.sleep`), not kernel TCP fragmentation. |
| **RISK-08** | **Report Completeness & Evidence Read-Back:** Ensuring complete engineering documentation. | Low | **PARTIALLY IMPLEMENTED:** All eight reports written and read back, but engineering completeness is ongoing. |
| **RISK-09** | **Unverified End-to-End TCP Forwarding:** Lack of physical device or loopback integration tests. | High | **DEFERRED TO PHASE 1C:** Scheduled for Phase 1C runtime integration testing. |
| **RISK-10** | **Missing Runtime Integration Testing:** Lack of runtime validation environment. | High | **DEFERRED TO PHASE 1C:** Scheduled for Phase 1C runtime integration testing. |
