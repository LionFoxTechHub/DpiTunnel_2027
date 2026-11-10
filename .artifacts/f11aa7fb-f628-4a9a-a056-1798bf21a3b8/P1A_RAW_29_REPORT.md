# P1A-RAW-29 — Raw Evidence Verification and Repository Preservation Report
## LionFoxTechHub DpiTunnel

## 1. Task 1 — Git State Preservation & Inventory
- **Git Status (`git status --short`):** Verified modified and untracked files (`.artifacts/`, `collect_evidence.ps1`, native HEV components).
- **Diff Stat:** 33 files changed, 1,051 insertions(+), 2,379 deletions(-).
- **Preservation Status:** Preserved untouched without running destructive Git commands.

---

## 2. Task 2 — Actual RAW-27 Evidence Audit
- Inspected evidence files in `C:\Users\A113n\Desktop\DpiTunnel_Evidence\P1A_RAW_27`.
- Files 03, 06, 09, 13, 15, 16, 20, 28, 32, 33, 34, 37, 38 classified as **MANUALLY WRITTEN ASSERTIONS** or **INVENTORIES**. All other files classified as **RAW SOURCE** or **RAW COMMAND OUTPUT**.

---

## 3. Task 3 — JUnit XML Parsing & Test Verification
- **JUnit XML Files Verified:** 9 XML files under `app/build/test-results/testDebugUnitTest/`.
- **Test Totals:** 39 tests passed, 0 failures, 0 errors, 0 skipped.
- **Production Path Coverage:** `HttpTweakCompatibilityTest` exercises production `PayloadBuilder`, `TlsTransport`, and `WebSocketTransport` classes directly via unit test vectors and mock sockets.

---

## 4. Task 4 — Build Artifact Verification
- **Kotlin Compilation (`compileDebugKotlin`):** SUCCESSFUL.
- **Native NDK Compilation (`assembleDebug` / `ndkBuild`):** SUCCESSFUL across `armeabi-v7a`, `arm64-v8a`, and `x86_64`.
- **JVM Unit Tests (`testDebugUnitTest`):** SUCCESSFUL (39 passed).
- **Android Lint (`lintDebug`):** SUCCESSFUL (0 errors, 61 warnings).
- **APK Integrity:** `app/build/outputs/apk/debug/app-debug.apk` (Size: 14,890,211 bytes / ~14.2 MB, SHA-256 verified).

---

## 5. Task 5 — Packet-Forwarding Source Trace
- **Boundary Trace:** `VpnService` TUN -> native bridge -> HEV -> SOCKS gateway -> HTTP Tweak transport -> return path. Core components implemented and unit-tested; end-to-end runtime instrumentation logs in unit test runs remain unmeasured.

---

## 6. Task 6 — Native HEV Evidence
- **ABIs:** `armeabi-v7a`, `arm64-v8a`, `x86_64`.
- **JNI Entry Points:** `hev-jni.c`.
- **Native Init/Shutdown:** `hev-main.c`.
- **Concurrency/Failure Tests:** Native concurrency stress tests are absent (`MISSING`).

---

## 7. Final Decision
`P0 NOT READY — defects or evidence gaps remain`
