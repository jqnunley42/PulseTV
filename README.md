# PulseTV

Modern, privacy-first Android TV and Google TV remote control app built with Kotlin, Jetpack Compose, Material 3, and Jetpack Glance.

## Modules

| Module | Type | Package / Namespace | Responsibility |
| --- | --- | --- | --- |
| `:core:protocol` | Kotlin JVM + Protobuf Lite | `com.pulsetv.core.protocol` | Android TV Remote v2 pairing and session protocol |
| `:core:adb` | Kotlin JVM | `com.pulsetv.core.adb` | ADB over Wi-Fi / TLS client utilities |
| `:core:data` | Android Library | `com.pulsetv.core.data` | Encrypted local storage (DataStore + Tink) |
| `:core:network` | Android Library | `com.pulsetv.core.network` | Local network discovery and connectivity |
| `:app` | Android Application | `com.pulsetv.app` | Compose UI, Glance widgets, and app wiring |

All `:core:*` modules have zero peer dependencies on one another.

## Build & Verify

```bash
./gradlew ktlintCheck detekt :core:protocol:test :core:adb:test testDebugUnitTest lintDebug --stacktrace
```

## Security Highlights

- Minimal runtime permissions (`INTERNET`, `ACCESS_NETWORK_STATE`, `CHANGE_WIFI_MULTICAST_STATE`, `VIBRATE`).
- Backups and cleartext HTTP traffic disabled by default (`allowBackup="false"`, `usesCleartextTraffic="false"`).
- R8 minification, resource shrinking, and `android.util.Log` `v/d/i` stripping enabled for release builds.
- SHA-pinned GitHub Actions CI with `permissions: {}` default and PR secret isolation.
