# Pinned native dependencies

`hev-socks5-tunnel-2.19.3/` is the official upstream source release for tag `2.19.3`, commit `c5584fe`.

- Upstream: https://github.com/heiher/hev-socks5-tunnel
- Source release SHA-256: `8aaa33b344cab03a5cfc3675b9aaae55c6ee6088d78678ad1fbb44855b5ba570`
- Native build: Android NDK `30.0.16248370`, `APP_PLATFORM=android-24`
- Packaged ABIs: `armeabi-v7a`, `arm64-v8a`, `x86_64`
- JNI API: upstream `android/hev/htproxy/TProxyService.java`; do not rename or relocate it without rebuilding JNI registration.

The upstream `Application.mk` defaults to Android API 29 and also lists `x86`.
Gradle overrides the platform to API 24 and filters ABIs to the three supported
package targets above so the app retains its existing minimum Android version.
The native library is compiled from the pinned source tree, including its pinned
release submodules; no upstream AAR or opaque native binary is used.

The app's `externalNativeBuild.ndkBuild` points directly to the pinned release's
`Android.mk`, and `ndkVersion` is pinned to `30.0.16248370`. The debug/release
ABI filters are `armeabi-v7a`, `arm64-v8a`, and `x86_64`. `Android.mk` defines
`ANDROID` for the shared-library target because `src/hev-jni.c` guards JNI code
with `#ifdef ANDROID`; the NDK compiler itself defines `__ANDROID__`.

`assembleDebug` is finalized by `verifyDebugHevNativeLibraries`. That task
inspects the produced APK and fails unless each filtered ABI contains a
non-empty ELF `libhev-socks5-tunnel.so` with the matching ELF machine type.

The Phase 1 datapath handles TCP CONNECT flows only. The SOCKS5 gateway rejects
UDP ASSOCIATE, and this implementation does not verify UDP, IPv6, or DNS
tunnelling; none of those are implied by a successful TCP data-path check.
