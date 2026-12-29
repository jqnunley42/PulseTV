# PulseTV Project State

| Milestone | Status | Notes |
| --- | --- | --- |
| M0: Project scaffold, static analysis & hardened CI | VERIFIED | Multi-module Gradle Kotlin DSL (8.11.1), ktlint 1.5.0, Detekt 1.23.8, Android Lint, SHA-pinned GitHub Actions CI/CD |
| M1: Core protocol & pairing (`:core:protocol`) | VERIFIED | Android TV Remote v2 protobufs, Pairing v2 TOFU, TLS pinning, fake TLS server tests (32/32 tests) |
| M2: Core data & network (`:core:data`, `:core:network`) | VERIFIED | Tink AES-256-GCM vault, DataStore repos, Wi-Fi socket binding, 3-tier discovery, smart WoL (25/25 tests) |
| M3: Core ADB (`:core:adb`) | VERIFIED | Opt-in hardened allowlist-only ADB-over-TCP client, RSA binary pubkey, fake adbd tests (23/23 tests) |
| M4: App UI & Coordinator (`:app`) | VERIFIED | Adaptive Compose M3 UI (Compact + Fold two-pane), warm-socket coordinator, ViewModel UDF tests (12/12 `:app` tests) |
| M5: Glance Widget, Hardening, Docs & Release Build | VERIFIED | Responsive Glance widget, least-privilege manifest, R8 + 16 KB APK (`8,019,399` bytes, `LOG_VDI=0`), full README |
| M6: End-to-end audit, refactors & release readiness | VERIFIED | Phase 2 staff-engineer audit (`AUDIT_REPORT.md`): 11 bugs/edge cases fixed, 98/98 tests, 0 lint errors, stale `latest` APK cleanup |

## M0 Details

- **Files created:**
  - `.gitignore`, `.editorconfig`, `config/detekt/detekt.yml`
  - `gradle/libs.versions.toml`, `gradle.properties`, `settings.gradle.kts`, `build.gradle.kts`
  - `gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.jar`, `gradle/wrapper/gradle-wrapper.properties` (Gradle `8.11.1`)
  - `core/protocol/build.gradle.kts`, `core/adb/build.gradle.kts`, `core/data/build.gradle.kts`, `core/network/build.gradle.kts`
  - `app/build.gradle.kts`, `app/proguard-rules.pro`, `core/data/consumer-rules.pro`, `core/network/consumer-rules.pro`
  - `app/src/main/AndroidManifest.xml`, `app/src/main/res/xml/{backup_rules,data_extraction_rules,network_security_config}.xml`
  - `app/src/main/res/values/{strings,themes}.xml`, `app/src/main/res/mipmap-anydpi/{ic_launcher,ic_launcher_round}.xml`, `app/src/main/res/drawable/{ic_launcher_background,ic_launcher_foreground}.xml`
  - Placeholder source and unit test classes for `:core:protocol`, `:core:adb`, `:core:data`, `:core:network`, and `:app` (`MainActivity.kt`)
  - `.github/workflows/build-apk.yml`, `README.md`, `PROJECT_STATE.md`
- **Verification command:** `./gradlew ktlintCheck detekt :core:protocol:test :core:adb:test testDebugUnitTest lintDebug --stacktrace`
- **Verification result:** Exit code `0` (`BUILD SUCCESSFUL in 26s`, `176 actionable tasks: 19 executed, 157 up-to-date`):
  - `ktlintCheck`: PASS across all 5 modules
  - `detekt`: PASS (`maxIssues: 0`) across all 5 modules
  - Unit tests: `5/5` passed, `0` failed, `0` skipped
  - Android Lint: `:core:data:lintDebug` `No issues found.`, `:core:network:lintDebug` `No issues found.`, `:app:lintDebug` `0 errors, 44 warnings`

## Wave 2 Details (M1, M2, M3)

- **Verification command:** `./gradlew ktlintCheck detekt :core:protocol:test :core:adb:test :core:data:testDebugUnitTest :core:network:testDebugUnitTest lintDebug --stacktrace`
- **Verification result:** Exit code `0` (`BUILD SUCCESSFUL in 47s`, `173 actionable tasks: 36 executed, 137 up-to-date`):
  - `ktlintCheck` (1.5.0): PASS across all 5 modules
  - `detekt` (1.23.8, `maxIssues: 0`): PASS across all 5 modules
  - Unit tests: `80/80` passed, `0` failed, `0` skipped:
    - `:core:protocol:test`: `32/32` (`PairingAndTlsTest`: 8, `ProtocolModuleTest`: 1, `ReconnectBackoffTest`: 4, `TvRemoteSessionTest`: 7, `VarintFrameCodecTest`: 12)
    - `:core:adb:test`: `23/23` (`AdbModuleTest`: 1, `AdbProtocolCodecTest`: 8, `AdbTvClientTest`: 8, `AdbValidatorTest`: 6)
    - `:core:data:testDebugUnitTest`: `10/10` (`DataModuleTest`: 1, `PreferencesRepositoryTest`: 4, `TinkAndVaultRepositoriesTest`: 5)
    - `:core:network:testDebugUnitTest`: `15/15` (`NetworkModuleTest`: 1, `RoamingEventCoalescerTest`: 3, `SmartWakeCoordinatorTest`: 5, `SubnetScannerTest`: 3, `WakeOnLanPacketTest`: 3)
  - Android Lint: `:core:data:lintDebug` `0 fatal, 0 errors, 0 warnings`, `:core:network:lintDebug` `0 fatal, 0 errors, 0 warnings`, `:app:lintDebug` `0 fatal, 0 errors, 44 warnings`
- **Atomic commits:** M1 `0dac400`, M2 `26b545a`, M3 `da37bd3`

## Wave 3 Details (M4, M5)

- **Verification command:** `./gradlew ktlintCheck detekt :core:protocol:test :core:adb:test testDebugUnitTest lintDebug assembleRelease --stacktrace`
- **Verification result:** Exit code `0` (`BUILD SUCCESSFUL in 3m 41s`, `300 actionable tasks: 27 executed, 273 up-to-date`):
  - `ktlintCheck` (1.5.0): PASS across all 5 modules
  - `detekt` (1.23.8, `maxIssues: 0`): PASS across all 5 modules
  - Unit tests: `92/92` passed, `0` failed, `0` skipped (`:core:protocol:test` 32/32, `:core:adb:test` 23/23, `:core:data:testDebugUnitTest` 10/10, `:core:network:testDebugUnitTest` 15/15, `:app:testDebugUnitTest` 12/12 [`PulseTvAppTest`: 1, `RemoteViewModelTest`: 11])
  - Android Lint: `:core:data:lintDebug` `No issues found.`, `:core:network:lintDebug` `No issues found.`, `:app:lintDebug` `0 errors, 46 warnings` (36 `GradleDependency`, 6 `AndroidGradlePluginVersion`, 1 `NestedWeights`, 1 `TrustAllX509TrustManager` in upstream `bcpkix-jdk18on-1.80.jar`, 1 `UnusedAttribute`, 1 `UnusedResources`)
- **Release APK & R8 Audit:**
  - Artifact: `app/build/outputs/apk/release/app-release-unsigned.apk` (`8,019,399` bytes / `7.7M`, local unsigned SHA-256 `074584c89bbc41c3ef681f1f8874f8dbcd8229972753cb5de252ac0f17e91151`)
  - Native ABIs: 64-bit only (`arm64-v8a`, `x86_64`; `libandroidx.graphics.path.so`, `libdatastore_shared_counter.so`); zero 32-bit `.so`
  - Alignment: `zipalign -c -P 16 4` OK (16 KB page-size aligned)
  - DEX count: `1`
  - R8 kept classes verified via `dexdump`: `AeadConfig`, `AesGcmKeyManager`, `WidgetSnapshot$$serializer`, `AppShortcut$$serializer`, `PairedTvProfile$$serializer`, `UserPreferences$$serializer`, `PulseTvWidgetActionCallback`, `PulseTvWidgetReceiver`, `PairingProto$OuterMessage`, `RemoteProto$RemoteMessage`
  - Log stripping verified: `0` `android.util.Log.v/d/i` call sites in release DEX
- **M4 (`app/src/main/kotlin/com/pulsetv/app/{PulseTvApplication.kt,MainActivity.kt,coordinator/**,ui/**}`, `RemoteViewModelTest.kt`):**
  - Warm-socket pool (no foreground service, 90 s idle timer, debounced roaming reconnect, 2.5 s cold widget connect w/ cellular fallback, 2-step Smart WoL, opt-in ADB panel)
  - Adaptive Compose M3 UI (Compact cover + Fold two-pane, 4 themes incl. AMOLED, Basic + 10-section searchable Advanced mode, Pairing & Settings sheets w/ ADB warning gate, hardware volume intercept)
- **M5 (`app/src/main/kotlin/com/pulsetv/app/widget/**`, `app/src/main/res/**`, `app/src/main/AndroidManifest.xml`, `app/proguard-rules.pro`, `README.md`):**
  - Responsive Glance widget (`SizeMode.Responsive`, Material You opacity `30..100%`, persisted JSON snapshot, `updatePeriodMillis="0"`, `PulseTvWidgetSynchronizer.register(this)` wired in `PulseTvApplication.onCreate()`)
  - Hardened manifest (4 minimal permissions, `allowBackup="false"`, `usesCleartextTraffic="false"`, only `MainActivity` and `PulseTvWidgetReceiver` exported)
  - ProGuard rules expanded for `kotlinx.serialization` generated serializers
  - `README.md` updated for TCL 55QM751G + Pixel 11 Pro Fold setup, Quick Start/Network Standby/WoL, VPN, opt-in ADB warning, signing secrets, and GitHub Releases verification
- **Next atomic task:** Proceed to M6 Phase 2 staff-engineer audit.

## M6 Details (Phase 2 Staff-Engineer Audit & Hardening)

- **Audit report:** `AUDIT_REPORT.md` (11 bugs/edge cases fixed, 3 refactors/cleanups, 6 new regression unit tests, full Security Verification Checklist PASS).
- **Verification command:** `./gradlew ktlintCheck detekt :core:protocol:test :core:adb:test testDebugUnitTest lintDebug assembleRelease --stacktrace`
- **Verification result:** Exit code `0` (`BUILD SUCCESSFUL in 4m 3s`, `300 actionable tasks: 73 executed, 227 up-to-date`):
  - `ktlintCheck` (`1.5.0`): PASS across all 5 modules
  - `detekt` (`1.23.8`, `maxIssues: 0`): PASS across all 5 modules
  - Unit tests: `98/98` passed, `0` failed, `0` errors, `0` skipped (`:core:protocol` `33/33`, `:core:adb` `25/25`, `:core:data` `10/10`, `:core:network` `15/15`, `:app` `15/15`)
  - Android Lint: `:core:data` `0` issues, `:core:network` `0` issues, `:app` `0` errors, `44` warnings (`NestedWeights` and `UnusedResources` eliminated)
- **Release APK & R8 Audit:**
  - Artifact: `app/build/outputs/apk/release/app-release-unsigned.apk` (`8,019,047` bytes, local unsigned SHA-256 `9907dd16f3d7360e4fa072d394076d2847b27d8b5bfd4a2eabc0d8a9121c65a8`)
  - Native ABIs: 64-bit only (`arm64-v8a`, `x86_64`)
  - Alignment: `zipalign -c -P 16 4` OK (16 KB page-size aligned)
  - DEX count: `1` (`5,999,936` bytes), `LOG_VDI_COUNT=0`, all 10 critical R8-kept classes verified
- **Key fixes landed:** Atomic `uiObserverCount.updateAndGet`, cold-start widget profile/network hydration, `ClientIdentityProvider` `Mutex` + epoch, immediate cancel abort for `PairingController` & `AdbSessionCoordinator`/`AdbTvClient`, `TvRemoteSession.connectOnce()` failure state reset & `activeConnection` cancellation guard, ADB `MAX_STREAM_PACKETS = 4_096` DoS cap, `TvDiscoveryManager` `MulticastLock` `finally` guard & fast NSD failure wake, `PulseTvApp` double inset fix, `RemoteSessionPool` `@Volatile`/`AtomicReference`, `PulseTvWidgetSynchronizer` `Mutex`, `NonCancellable` raw long-press `END_LONG`, `MainActivity` `onPause()`/`FLAG_CANCELED`/conflicting volume key release, `TinkKeysetVault` `resetMutex`, `build-apk.yml` stale `latest` APK cleanup.
- **Next step:** Commit & push to `origin/main`, confirm green GitHub Actions CI run and clean `latest` release assets (`PulseTV-v1.0.0-<short-sha>.apk` + `SHA256SUMS.txt` only).

## Post-Field-Test Hotfix (R8 `BouncyCastleProvider` Crash, Android Conscrypt mTLS & `proto3` `SecretAck`)

- **Root cause:** Release APK R8 stripped `BouncyCastleProvider` reflection-loaded algorithm mappings (`RSA$Mappings`, `X509$Mappings`, `SHA256$Mappings`), causing `NoSuchAlgorithmException` inside an uncaught `Dispatchers.IO` coroutine immediately when tapping **Start Pairing** (regardless of TV or MAC address).
- **Fixes applied:**
  - `ClientIdentityGenerator.kt`: Removed `BouncyCastleProvider` completely; uses platform JCA `KeyPairGenerator`/`Signature`/`CertificateFactory` + direct BouncyCastle ASN.1 `X509v3CertificateBuilder` and `JcaSha256RsaContentSigner` (0 `BouncyCastleProvider` references in DEX).
  - `TvTlsContextFactory.kt`: Replaced `PKCS12` `KeyManagerFactory` with `ClientIdentityKeyManager` (`X509ExtendedKeyManager`) ignoring TV `CertificateRequest` issuers, switched to `SSLContext.getInstance("TLS")`, and preserved TLS 1.2 fallback suites sorted with AEAD first.
  - `pairingmessage.proto` & `TvPairingSession.kt`: Switched to `proto3` wire format, stopped requiring `SecretAck.secret == challengeHash` (accepts server-perspective or empty `SecretAck {}`), allowed empty `Options` encodings, and added safe boundary exception guards.
  - `RemoteModels.kt`, `TvRemoteSession.kt`, `RemoteSessionPool.kt`: Populated `RemoteDeviceInfo.model`/`vendor` from `Build.MODEL`/`Build.MANUFACTURER` and normalized bare package names in `launchAppLink` to `market://launch?id=<pkg>`.
  - `PulseTvApplication.kt`, `TvRemoteCoordinator.kt`, `ClientIdentityProvider.kt`, `DiscoveryAndPairingControllers.kt`, `proguard-rules.pro`: Added `CoroutineExceptionHandler` on app/coordinator scopes, guarded identity resolution and PIN verification, and added BouncyCastle ASN.1/cert/operator R8 keep rules.
- **Regression tests added (`98 -> 104` total passing):**
  - `PairingAndTlsTest`: no-BC-provider cert generation + unrelated CA `CertificateRequest`, server-perspective `SecretAck`, empty `proto3` `SecretAck`.
  - `TvRemoteSessionTest`: `RemoteConfigure` `deviceModel`/`deviceVendor` assertions and `market://launch?id=` bare-package normalization.
  - `PairingControllerTest`: `GeneralSecurityException` and `IllegalStateException` in `clientIdentityProvider` transition cleanly to `PairingUiState.Failed` without uncaught coroutine exceptions.
- **Verification result:** `./gradlew ktlintCheck detekt :core:protocol:test :core:adb:test testDebugUnitTest lintDebug assembleRelease --stacktrace` exited `0` (`BUILD SUCCESSFUL in 4m 59s`, `104/104` unit tests passing, `zipalign -c -P 16 4` OK, `BouncyCastleProvider` count `0`, `Log.v/d/i` count `0`, unsigned APK `8.7M`, SHA-256 `eaba3e7dff05a4128ae471ad36f2250b6c31c922503e84dbac68c0ac0e6671ef`).

## Post-Field-Test Hotfix #2 (Control-Tap `NetworkOnMainThreadException` Crash)

- **Root cause:** After pairing succeeded, tapping any remote control or widget button dispatched `TvRemoteCoordinator` -> `TvRemoteSession.sendKey/launchAppLink/sendText` -> `writeMessage` from `viewModelScope` (`Dispatchers.Main.immediate`) or Glance `onAction` (`Dispatchers.Main`), writing directly to `SSLSocket.outputStream` on the Android Main Thread and throwing `android.os.NetworkOnMainThreadException` (`RuntimeException`, bypassing `catch (IOException)`). Synchronous `SSLSocket.close()` from UI threads could also trigger Conscrypt TLS `close_notify` on Main.
- **Fixes applied:**
  - `TvRemoteSession.kt` & `TvTlsContextFactory.kt`: Wrapped `writeMessage` in `withContext(ioDispatcher)`, offloaded all `close()` calls to `scope.launch(ioDispatcher + NonCancellable)`, and added boundary `RuntimeException` guards in `sendCommandIfReady` and `closeQuietly`.
  - `TvRemoteCoordinator.kt`, `DiscoveryAndPairingControllers.kt`, `AdbSessionCoordinator.kt`: Added `ioDispatcher: CoroutineDispatcher = Dispatchers.IO`, wrapped all `suspend` coordinator/ADB operations in `withContext(ioDispatcher)`, and offloaded pairing/ADB socket closes to `ioDispatcher + NonCancellable`.
  - `RemoteViewModel.kt` & `PulseTvWidgetActionCallback.kt`: Added a `CoroutineExceptionHandler` on `RemoteViewModel` action launches and wrapped Glance `onAction` in `withContext(Dispatchers.IO)` with sanitized `IOException`/`RuntimeException` guards.
- **Regression test added (`104 -> 105` total passing):**
  - `TvRemoteSessionTest.executesAllOutboundWritesAndDisconnectOffMainCallerThread`: Uses a `BlockGuard`-style `SocketFactory` throwing on any main-thread `connect`, `OutputStream.write/flush/close`, or `Socket.close`, verifying `connectOnce`, `sendKey` (`SHORT`/`START_LONG`/`END_LONG`), `launchAppLink`, `sendText`, and `disconnect` execute with `0` main-thread violations.
- **Verification result:** `./gradlew ktlintCheck detekt :core:protocol:test :core:adb:test testDebugUnitTest lintDebug assembleRelease --stacktrace` exited `0` (`105/105` unit tests passing, `zipalign -c -P 16 4` OK, `BouncyCastleProvider` count `0`, `Log.v/d/i` count `0`).

## Polish, Bug Fixes & Power Features Pass

- **Visual & functional bugs fixed:**
  - Glance widget: fixed `"Prime Video"` -> `"Prime Vide"` clipping via `formatWidgetShortcutLabel`, replaced duplicate Open App button in `ExpandedUtilityRow` with `Rewind | Play/Pause | Fast Forward | Input`, upgraded `ic_widget_volume_up` / `ic_widget_volume_down` to crisp speaker `+`/`−` silhouettes, and elevated Power/Mute Material You container accents.
  - Connection Diagnostics: fixed `"Clear Cache"` truncation in 3-button row and added collapsible mode on the Unfolded Quick Deck so logs are never clipped off-screen.
  - eARC/CEC Volume: suppressed misleading `Vol 0` badge when external audio reports `volumeMax == 0 && level == 0 && !muted`.
  - Dynamic Theming: derived `keyCapPressed` dynamically from `colorScheme.primaryContainer` and preserved dynamic accents over pure `#000000` surfaces in `AMOLED_BLACK`.
  - Protocol/Catalog: mapped `Audio Track` to `KEYCODE_MEDIA_AUDIO_TRACK (222)` and added `Skip ±10s`, `App Switcher`, `All Apps`, `Last Channel`, and `RemoteImeShowRequest` nonce tracking.
- **One-handed ergonomics & screen real estate:**
  - Compact Cover Screen: full-height `BoxWithConstraints` layout with horizontal Quick Apps strip at top and bottom-anchored thumb zone (sculpted full-quadrant precision D-Pad wheel with zero dead gaps, micro-dot interactive Touchpad with directional pulse glow & long-press, quick `±10s / CC / TCL Gear` strip, spring-scale tactile buttons, and live-progress Volume Rocker with tap-to-Mute center pill).
  - Unfolded Pixel Fold: 1-tap Left/Right pane swap for one-handed unfolded reach, plus upgraded `Quick Deck` (Live Status + Sleep Timer, Quick Apps with Pin-to-Top widget ordering, Direct HDMI/TCL Quick Controls, Smart Routines, and collapsible Diagnostics).
- **New power features:**
  - Multi-TV encrypted profiles (`TvProfileRepository` with automatic legacy migration + My TVs Switcher in `PairingSheet` + TV rename in `SettingsSheet`).
  - TV Auto-Sleep Timer (`15m`–`90m`) with live header countdown badge and discrete `KEYCODE_SLEEP`.
  - State-aware Smart Routines (`Pause & Mute`, `Unmute & Play`, `Skip Intro +30s`).
  - Smart TV Keyboard (`QuickKeyboardSheet` with auto-focus, Gboard `ImeAction.Send`, `Send ↵`, Live Type streaming mode, and TV text-input active prompt/auto-open).
  - Settings toggles for Keep Screen Awake, Tactile Haptics, Right-Side Unfolded Remote, and Auto-Open Keyboard.
- **Verification result:** `./gradlew ktlintCheck detekt :core:protocol:test :core:adb:test testDebugUnitTest lintDebug assembleRelease --stacktrace` exited `0` (`111/111` unit tests passing, `zipalign -c -P 16 4` OK, `BouncyCastleProvider` count `0`, `Log.v/d/i` count `0`).

## v1.1.0 Release — Seamless In-Place Updates, Battery Efficiency, 2x2 D-Pad Widget & Audit Fixes

- **Seamless In-Place Updates & Pairing Portability:**
  - Generated persistent 4096-bit RSA PKCS#12 release signing keystore in `/dev/shm` and configured `SIGNING_KEYSTORE_BASE64`, `SIGNING_KEYSTORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD` on `jqnunley42/PulseTV` (zero keystore files committed).
  - Bumped `versionName = "1.1.0"`, added monotonic `versionCode = 11000 + GITHUB_RUN_NUMBER`, and exposed `BuildConfig.GIT_SHA`.
  - Built zero-permission 1-tap HTTPS GitHub Release Update Checker (`ReleaseUpdateChecker.kt`, `SettingsUpdateAndBackupSection.kt`) opening verified `https://github.com/jqnunley42/PulseTV/releases/download/...` APK URLs via `Intent.ACTION_VIEW`.
  - Built passphrase-encrypted `.pulsetv` Pairing & Settings Backup/Restore (`PortableBackupCodec.kt`, `PortableBackupCoordinator.kt`) using `PBKDF2WithHmacSHA256` (`210,000` iterations) + `AES-256-GCM` over zero-permission Android SAF so clean installs and new phones restore live TV pairing without re-pairing on the TV.
- **6 Zero-Tradeoff Battery & 1 Hz LTPO Optimizations:**
  - `WifiTransportMonitor.kt`: dynamic `suspendMonitoring()` / `resumeMonitoring()` unregistering background `NetworkCallback`s when idle (plus audit hardening clearing stale handles & guarding late callbacks).
  - `PulseTvWidgetSynchronizer.kt`: `WidgetSnapshot` JSON deduplication skipping unchanged DataStore writes and AppWidgetManager IPC.
  - `TvRemoteCoordinator.kt`: tiered idle timeouts (`90s` UI minimize, `25s` widget burst, `2s` widget power-off when TV awake).
  - `TvRemoteSession.kt` & `RemoteModels.kt`: 8-attempt cap into `RemoteSessionState.StandbyOffline` (halting offline SYN bursts and enabling 1 Hz LTPO OLED idle, waking in `0 ms` on tap) + deadline-based `runWatchdogLoop` + `15s` `SO_TIMEOUT`.
  - `ExtraControlsController.kt`: minute-boundary sleep timer ticks (1s only in final 60s while UI active).
- **Widget, Network & UX Improvements:**
  - `PulseTvGlanceWidget.kt` & `pulse_tv_widget_info.xml`: lowered minimum resize footprint to `96dp x 96dp` and added **Compact D-Pad (`2x2`)** (full 5-way Directional/OK cross + Power + Mute/Back/Home) and **Tall Compact (`2x3`)** (+ `Vol- / Play / Vol+`) modes.
  - `WakeOnLanSender.kt` & `PulseTvApplication.kt`: explicit Wi-Fi `Network.bindSocket(DatagramSocket)` for WoL UDP packets.
  - `TvRemoteCoordinator.kt` & `DhcpDriftRecoveryHelper.kt`: transparent cold fast-connect for `START_LONG` holds (with finger-release guard) & `sendText`, plus TOFU-verified DHCP IP-drift auto-recovery.
  - `DPadAndTouchpad.kt`, `AdvancedControlsScreen.kt`, `QuickDeckCards.kt`, `shortcuts.xml`, `MainActivity.kt`: velocity-accelerated touchpad flicks, universal Advanced/Quick Deck haptics, and static launcher icon shortcuts (Power, Touchpad, TV Keyboard).
  - `.github/workflows/build-apk.yml`: refreshed all 6 SHA-pinned Actions to live-verified Node 24 commit SHAs.
- **Verification result:** `./gradlew ktlintCheck detekt :core:protocol:test :core:adb:test testDebugUnitTest lintDebug assembleRelease --stacktrace` exited `0` (`124/124` unit tests passing, `0` failed, `0` skipped; `ktlintCheck` PASS; `detekt` `0` issues; `lintDebug` `0` errors; `zipalign -c -P 16 4` OK; `BC_PROVIDER_REFS=0`; `LOG_VDI_CALLS=0`).



