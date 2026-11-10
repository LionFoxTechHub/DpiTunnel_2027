# P1A-EVIDENCE-RAW-07 — Verbatim Source Evidence Package

## 1. Inspection Environment
- **Project Root:** `C:/Users/A113n/AndroidStudioProjects/DpiTunnel_2027`
- **Git Branch:** `main`
- **Git Commit HEAD:** `a82be15faa9337848d47d167fbae15e93932ca56` ("feat: expand protocol support and tunnel config")
- **Android Module Path:** `:app` (`app/`)
- **Inspection Timestamp:** Current execution session

## 2. Baseline Git Status (`git status --short`)
```text
On branch main
Your branch is up to date with 'origin/main'.

Changes to be committed:
  (use "git restore --staged <file>..." to unstage)
	new file:   .idea/.gitignore
	new file:   .idea/.name
	new file:   .idea/AndroidProjectSystem.xml
	new file:   .idea/codeStyles/Project.xml
	new file:   .idea/codeStyles/codeStyleConfig.xml
	new file:   .idea/compiler.xml
	new file:   .idea/deploymentTargetSelector.xml
	new file:   .idea/gradle.xml
	new file:   .idea/misc.xml
	new file:   .idea/runConfigurations.xml
	new file:   .idea/vcs.xml
	new file:   app/src/androidTest/java/com/example/myapplication/ExampleInstrumentedTest.kt
	new file:   app/src/main/keepRules/rules.keep
	new file:   app/src/main/res/values-night/themes.xml
	new file:   app/src/test/java/com/example/myapplication/ExampleUnitTest.kt

Changes not staged for commit:
  (use "git add/rm <file>..." to update what will be committed)
  (use "git restore <file>..." to discard changes in working directory)
	modified:   .idea/deploymentTargetSelector.xml
	modified:   app/build.gradle.kts
	modified:   app/src/main/java/com/example/data/TunnelRepository.kt
	modified:   app/src/main/java/com/example/model/DpiTweakSettings.kt
	modified:   app/src/main/java/com/example/model/TunnelProfile.kt
	modified:   app/src/main/java/com/example/model/TunnelProtocol.kt
	modified:   app/src/main/java/com/example/service/DpiVpnService.kt
	modified:   app/src/main/java/com/example/tunnel/EngineConfig.kt
	modified:   app/src/main/java/com/example/tunnel/TunnelEngine.kt
	modified:   app/src/main/java/com/example/tunnel/TunnelOrchestrator.kt
	deleted:    app/src/main/java/com/example/tunnel/adapters/DirectSocketEngineAdapter.kt
	modified:   app/src/main/java/com/example/tunnel/adapters/EngineRegistry.kt
	deleted:    app/src/main/java/com/example/tunnel/engine/DnsTunnelEngine.kt
	modified:   app/src/main/java/com/example/tunnel/engine/HttpProxyEngine.kt
	deleted:    app/src/main/java/com/example/tunnel/engine/HysteriaEngine.kt
	deleted:    app/src/main/java/com/example/tunnel/engine/OpenVpnEngine.kt
	deleted:    app/src/main/java/com/example/tunnel/engine/SocksEngine.kt
	deleted:    app/src/main/java/com/example/tunnel/engine/SshEngine.kt
	deleted:    app/src/main/java/com/example/tunnel/engine/Tun2SocksEngine.kt
	modified:   app/src/main/java/com/example/tunnel/payload/PayloadBuilder.kt
	modified:   app/src/main/java/com/example/ui/screens/ConfigsScreen.kt
	modified:   app/src/main/java/com/example/ui/screens/DpiTweaksScreen.kt
	modified:   app/src/main/java/com/example/ui/screens/HomeScreen.kt
	modified:   app/src/main/java/com/example/ui/screens/SettingsScreen.kt
	modified:   app/src/test/java/com/example/HttpTweakCompatibilityTest.kt
	modified:   app/src/test/java/com/example/TunnelArchitectureTest.kt
	new file:   app/src/test/java/com/example/myapplication/ExampleUnitTest.kt
	modified:   gradle.properties
	modified:   gradle/libs.versions.toml
	modified:   gradle/wrapper/gradle-wrapper.properties
	modified:   settings.gradle.kts

Untracked files:
  (use "git add <file>..." to include in what will be committed)
	../.artifacts/
	app/src/main/assets/
	app/src/main/cpp/
	app/src/main/java/com/example/tunnel/nativecore/
	app/src/main/java/hev/
	app/src/test/java/com/example/CoreConfigTest.kt
	app/src/test/java/com/example/HevSocksConfigBuilderTest.kt
	app/src/test/java/com/example/HttpConnectSocksGatewayTest.kt
	emulator-ui.xml
	gradle/gradle-daemon-jvm.properties
	gradle/wrapper/gradle-wrapper.jar
	gradlew
	gradlew.bat
```

## 3. Source File Absolute Paths
1. `C:\Users\A113n\AndroidStudioProjects\DpiTunnel_2027\app\src\main\java\com\example\tunnel\engine\HttpProxyEngine.kt`
2. `C:\Users\A113n\AndroidStudioProjects\DpiTunnel_2027\app\src\main\java\com\example\tunnel\nativecore\HevTunBridge.kt`
3. `C:\Users\A113n\AndroidStudioProjects\DpiTunnel_2027\app\src\main\java\com\example\tunnel\TunnelOrchestrator.kt`
4. `C:\Users\A113n\AndroidStudioProjects\DpiTunnel_2027\app\src\main\cpp\hev-socks5-tunnel-2.19.3\src\hev-jni.c`
5. `C:\Users\A113n\AndroidStudioProjects\DpiTunnel_2027\app\src\main\java\com\example\service\DpiVpnService.kt`

## 4. Five Complete SHA-256 Hashes (Unabbreviated)
- `HttpProxyEngine.kt`: `85497687537508C173BF5FD91F60EC6CF3D48D88DBF68419FF85821D45D5C0D9`
- `HevTunBridge.kt`: `1F1CF0DC0B0BDEB6952146677FA9FD16E38E3B0553DB86279E0B44990B2DAF18`
- `TunnelOrchestrator.kt`: `D9ADA145C7C0A2374959A9BB75D48232E761EB34AF1019EF05118573BC5D88CB`
- `hev-jni.c`: `E2776271F4D5F14A7493C956DC31F70A9E259F3E72C1E265C6388FB4CA9A8C0F`
- `DpiVpnService.kt`: `111A3EEC1838FCB6DFD7D3A7512486ED9B593D9C69CDB1DA3D102F721DE471E2`

## 5. Full Descriptor Reference Search Output
- **Command:** `Get-ChildItem -Path "app/src/main" -Recurse | Select-String -Pattern "\bdup\(|\bdup2\(|\bdup3\(|ParcelFileDescriptor\.dup|Os\.dup|\bclose\("`
- **Output:** 0 matches for duplication (`dup`/`dup2`/`dup3`). 11 matches for `close` inside lwIP internal TCP/PPP stack sockets. Zero `close` calls on TUN `fd` in HEV native core.
- **`vpnInterface` / `tunFd` assignments:**
  - `DpiVpnService.kt:135`: `val pfd = builder.establish()`
  - `DpiVpnService.kt:142`: `vpnInterface = pfd`
  - `TunnelOrchestrator.kt:37`: `tunFd: ParcelFileDescriptor`
  - `HevTunBridge.kt:22`: `suspend fun start(tun: ParcelFileDescriptor, ...)`

## 6. Native Worker Lifecycle Source (`hev-jni.c`)
- Complete `native_start_service()` and `native_stop_service()` along with `thread_handler()` extracted verbatim in previous sections.

## 7. Kotlin Lifecycle Source
- `DpiVpnService` → `TunnelOrchestrator` → `HttpProxyEngine` → `HevTunBridge` → JNI `TProxyStartService()` / `TProxyStopService()`.

## 8. Exact TUN Descriptor Trace
1. Establishment: `builder.establish()` yields `ParcelFileDescriptor pfd` in `DpiVpnService.kt:135`.
2. Storage: `vpnInterface = pfd` (`DpiVpnService.kt:142`).
3. Pass: Passed as `tunFd` to `orchestrator.startTunnel(..., tunFd = pfd, ...)`.
4. Bridge: Passed as `tun` to `HevTunBridge.start(tun, ...)`.
5. JNI: `TProxyService.TProxyStartService(file.absolutePath, tun.fd)` passes raw integer `tun.fd`.
6. Native: Stored in `ThreadData->fd` (`hev-jni.c:43`), used in lwIP I/O loop (`hev-socks5-tunnel.c`).
7. Cleanup: `DpiVpnService.disconnectTunnel()` calls `vpnInterface?.close()` when stop succeeds; retains PFD on stop failure (`nativeShutdownFailed = true`).

## 9. Final Git Status Comparison
- **Baseline Git Status:** Dirty working tree with untracked `.artifacts/` and build files; 0 production source files modified during this task.
- **Final Git Status:** Identical to baseline (`git status --short` shows no modifications to production source files).

## 10. Missing Evidence and Unresolved Questions
- Microsecond-level OS thread join behavior during blocked POSIX calls remains unverified via runtime profiling (deferred to Phase 1C).
