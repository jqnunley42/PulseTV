# PulseTV Project State

| Milestone | Status | Notes |
| --- | --- | --- |
| M0: Project scaffold, static analysis & hardened CI | VERIFIED | Multi-module Gradle Kotlin DSL (8.11.1), ktlint 1.5.0, Detekt 1.23.8, Android Lint, SHA-pinned GitHub Actions CI/CD |
| M1: Core protocol & pairing (`:core:protocol`) | VERIFIED | Android TV Remote v2 protobufs, Pairing v2 TOFU, TLS pinning, fake TLS server tests (32/32 tests) |
| M2: Core data & network (`:core:data`, `:core:network`) | VERIFIED | Tink AES-256-GCM vault, DataStore repos, Wi-Fi socket binding, 3-tier discovery, smart WoL (25/25 tests) |
| M3: Core ADB (`:core:adb`) | VERIFIED | Opt-in hardened allowlist-only ADB-over-TCP client, RSA binary pubkey, fake adbd tests (23/23 tests) |
| M4: App UI & Glance widgets (`:app`) | TODO | Jetpack Compose Material 3 remote UI, adaptive layouts, widgets |
| M5: Polish, documentation & release hardening | TODO | README enrichment, accessibility, final verification |
| M6: End-to-end verification & release readiness | TODO | Full CI, APK verification, release audit |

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
  - Unit tests: `5/5` passed, `0` failed, `0` skipped (`:core:protocol:test` 1/1, `:core:adb:test` 1/1, `:core:data:testDebugUnitTest` 1/1, `:core:network:testDebugUnitTest` 1/1, `:app:testDebugUnitTest` 1/1)
  - Android Lint: `:core:data:lintDebug` `No issues found.`, `:core:network:lintDebug` `No issues found.`, `:app:lintDebug` `0 errors, 44 warnings` (36 `GradleDependency`, 6 `AndroidGradlePluginVersion`, 1 `UnusedAttribute` on `enableOnBackInvokedCallback` for API 33+, and 1 upstream `TrustAllX509TrustManager` in `bcpkix-jdk18on-1.80.jar`)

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
  - Android Lint: `:core:data:lintDebug` `0 fatal, 0 errors, 0 warnings`, `:core:network:lintDebug` `0 fatal, 0 errors, 0 warnings`, `:app:lintDebug` `0 fatal, 0 errors, 44 warnings` (same M0 baseline)
- **Compatibility note:** Placeholder `*Module.kt` markers and their 1-line tests remain in each `:core:*` module because `app/src/test/kotlin/com/pulsetv/app/PulseTvAppTest.kt` references `<Module>.NAME`.

### M1: `:core:protocol` (`com.pulsetv.core.protocol`)
- `core/protocol/src/main/proto/{pairingmessage,remotemessage}.proto` (lite Java+Kotlin codegen)
- `VarintFrameCodec.kt`, `ClientIdentityGenerator.kt`, `TvTlsContextFactory.kt`, `TvPairingSession.kt`, `RemoteModels.kt`, `ReconnectBackoff.kt`, `TvRemoteSession.kt`
- Tests: `FakeAndroidTvServer.kt`, `VarintFrameCodecTest.kt`, `PairingAndTlsTest.kt`, `TvRemoteSessionTest.kt`, `ReconnectBackoffTest.kt`

### M2: `:core:data` (`com.pulsetv.core.data`) & `:core:network` (`com.pulsetv.core.network`)
- `:core:data`: `CipherEngine.kt`, `TinkKeysetVault.kt`, `DataModels.kt`, `EncryptedKeyValueStore.kt`, `TvProfileRepository.kt`, `IdentityVaultRepository.kt`, `PreferencesRepository.kt`, `PulseTvDataContainer.kt`
- `:core:data` tests: `TinkAndVaultRepositoriesTest.kt`, `PreferencesRepositoryTest.kt`
- `:core:network`: `AndroidManifest.xml` (`ACCESS_NETWORK_STATE`), `NetworkModels.kt`, `WifiTransportMonitor.kt`, `TvDiscoveryManager.kt`, `WakeOnLanSender.kt`, `SmartWakeCoordinator.kt`
- `:core:network` tests: `WakeOnLanPacketTest.kt`, `SmartWakeCoordinatorTest.kt`, `RoamingEventCoalescerTest.kt`, `SubnetScannerTest.kt`

### M3: `:core:adb` (`com.pulsetv.core.adb`)
- `AdbValidator.kt`, `AdbProtocolCodec.kt`, `AdbIdentity.kt`, `AdbTvClient.kt` (allowlist-only; zero arbitrary shell API)
- Tests: `FakeAdbServer.kt`, `AdbValidatorTest.kt`, `AdbProtocolCodecTest.kt`, `AdbTvClientTest.kt`

- **Next atomic task:** Implement Wave 3 / M4 (`:app` Jetpack Compose Material 3 remote UI, adaptive layouts, pairing flow, settings, and Glance widgets).

