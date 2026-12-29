# PulseTV

Modern, privacy-first Android TV and Google TV remote control app built with Kotlin, Jetpack Compose, Material 3, and Jetpack Glance.

Designed and tested against the **TCL 55QM751G (2024 QM7 Google TV, Android TV 14)** and **Google Pixel 11 Pro Fold** (cover screen one-handed layout + unfolded two-pane deck, dynamic Material You, Light, Dark, and AMOLED Pure Black themes, plus responsive Glance home-screen widgets).

## Features

- **Native Android TV Remote v2 (`:core:protocol`)**: Full protobuf-lite Pairing v2 (port `6467`) and mTLS Remote v2 (port `6466`) with TOFU SHA-256 certificate pinning (fails closed on mismatch), varint framing, heartbeat ping/pong, watchdog reconnect with exponential backoff + jitter, and sanitized diagnostics.
- **No Foreground Service & Ultra-Low Battery Footprint**: App-scoped warm socket pool with tiered background idle timers (`90s` UI minimize, `25s` widget burst, `2s` widget power-off), automatic background `NetworkCallback` suspension, deduplicated Glance DataStore snapshots, 8-attempt `StandbyOffline` 1 Hz LTPO display idle, and fast cold widget dispatch (`<= 2.5 s` direct connect).
- **Adaptive Foldable UI (`:app`)**:
  - **Basic Mode**: Power (2-step Smart Wake-on-LAN), Mute, Input, Smart TV Keyboard (auto-focus + Live Type + TV text-field prompt), sculpted 5-way D-Pad / velocity-accelerated Touchpad with cancellation-safe long-press, Back, Home, Play/Pause, live-progress Volume rocker, multi-TV switcher, and hardware Volume Up/Down intercept.
  - **Advanced Mode & Unfolded Quick Deck**: Instant search across TCL/System controls (incl. TCL Gear Menu `83`), direct HDMI 1–4 / Tuner inputs, full media transport, numpad + color keys + Ch+/Ch-, Auto-Sleep Timer, Smart Routines (`Pause+Mute`, `Resume`, `Skip Intro +30s`), editable/pinnable Quick App deep links, Raw Keycode Lab (`0–999`), opt-in ADB Power Panel, and Connection Diagnostics with TOFU-verified DHCP IP-drift auto-recovery.
- **4-Tier Responsive Home-Screen Widget (`PulseTvGlanceWidget`)**: `SizeMode.Responsive` supporting **Compact D-Pad (`2x2`)** (full 5-way Directional/OK cross + Power + Mute/Back/Home), **Tall Compact (`2x3`)** (adds `Vol- / Play / Vol+`), **Standard (`4x2`)**, and **Expanded (`4x3/4x4+`)** with Material You dynamic theming, configurable opacity (`30%–100%`), up to 4 pinned app shortcuts, and zero background polling (`updatePeriodMillis="0"`).
- **Seamless Updates & Encrypted Pairing Portability (`v1.1+`)**:
  - **Persistent Release Signing + 1-Tap Update Checker**: Signed with a persistent 4096-bit RSA release key and monotonic `versionCode` so future APKs install directly over PulseTV in ~2 seconds **without uninstalling or unpairing your TVs** (`Settings -> App Updates -> Check for Update`).
  - **Encrypted `.pulsetv` Pairing Backup / Restore**: Export and restore your client X.509 pairing certificate, pinned TOFU TV profiles, shortcuts, and settings via zero-permission Android SAF encrypted with **PBKDF2-HMAC-SHA256 (210,000 iterations) + AES-256-GCM**.
- **Hardened Storage & Transport (`:core:data`, `:core:network`)**: Tink AES-256-GCM encrypted DataStore Preferences vault (no deprecated `security-crypto`), Wi-Fi-bound TCP & WoL UDP sockets, 3-tier discovery (direct probe -> mDNS -> user-triggered `/24` scan excluding port `5555`), and Smart Wake-on-LAN.

## First-Time TV Setup (TCL 55QM751G / Google TV)

1. Confirm your phone and TV are on the same local Wi-Fi network (or configured VPN route — see below).
2. On the TV, verify **Android TV Remote Service** (`com.google.android.tv.remote.service`) is enabled and up to date:
   - `Settings -> Apps -> See all apps -> Show system apps -> Android TV Remote Service` (ensure it is **Enabled**).
3. Open **PulseTV**, tap **Pair**, run **Scan Wi-Fi** (mDNS `_androidtvremote2._tcp.`) or enter the TV's IPv4 address manually, and tap **Start Pairing**.
4. Enter the 6-character hexadecimal PIN displayed on the TV screen. Checksum validation runs locally before transmitting so typos can be retried immediately without restarting pairing.

## Smart Wake-on-LAN Setup (TCL 55QM751G)

For reliable 2-step wake-from-standby (**Wake-on-LAN magic packet -> wait for port `6466` -> mTLS `WAKEUP` + `POWER`**):

1. On the TCL 55QM751G, open **Settings -> System -> Power & Energy** and enable:
   - **Quick Start** (keeps network interface responsive in standby)
   - **Network Standby** (allows Wake-on-LAN over Ethernet or Wi-Fi where supported)
2. In **PulseTV -> Settings**, enter the TV's **Static IP** (recommended via a DHCP reservation on your router) and **MAC address** (`AA:BB:CC:DD:EE:FF`).

## Static IP, MAC & VPN / Custom Route

- **Static IP**: Lets cold widget taps and app launches connect directly to `<IP>:6466` without waiting for mDNS discovery. When left blank, PulseTV automatically recovers from router DHCP IP changes by verifying discovered mDNS endpoints against your TV's pinned TLS certificate.
- **Allow VPN / Custom Route** (`Settings -> Allow VPN / Custom Route`, default **OFF**): PulseTV binds sockets to the active Wi-Fi transport by default to prevent cellular leaks. Enable this toggle only if you reach your home LAN over a private overlay VPN such as **Tailscale** or **WireGuard** with subnet routing enabled.

## Optional ADB-over-TCP Controls (Default: OFF)

Advanced app management (foreground package inspection, launch/force-stop 3rd-party packages, and reboot TV) uses an allowlist-only ADB-over-TCP client on port `5555` (`:core:adb`) with **no arbitrary shell execution**.

> **Security Warning:** ADB over TCP (`port 5555`) grants privileged control to any trusted host on your LAN. Leave it **disabled** unless you actively need it, require Developer Options authorization on the TV, and never expose port `5555` to the public internet.

To enable: **Settings -> Enable Advanced ADB Controls** -> review and accept the LAN port `5555` security warning -> authorize PulseTV's RSA key prompt on the TV screen when connecting from the ADB Power Panel.

## Installing & Updating Seamlessly (`v1.1.0+`)

1. **Initial `v1.1.0` Install**: Download `PulseTV-v1.1.0-<sha>.apk` from the **`latest` GitHub Release** and install on your Pixel. *(Note: if upgrading from an earlier ephemeral-signed `v1.0.0` build, uninstall `v1.0.0` once before installing `v1.1.0`.)*
2. **Future In-Place Updates (Zero Unpairing)**: From `v1.1.0` onward, open **Settings -> App Updates -> Check for Update** and tap **Download & Install APK** (or download from GitHub Releases). Android Package Installer upgrades directly in-place while keeping all paired TVs, certificates, and widgets intact.
3. **Encrypted Pairing Backup (`.pulsetv`)**: In **Settings -> Encrypted Pairing Backup**, tap **Export Backup** to save a passphrase-encrypted `.pulsetv` file. Importing that file on a new phone or clean install restores all paired TVs immediately without re-pairing on the TV screen.

## Fork / Custom Keystore Signing Secrets (2-Minute Setup)

`jqnunley42/PulseTV` is configured with persistent release signing secrets on GitHub Actions. If you fork the repository, add these four repository secrets (**Settings -> Secrets and variables -> Actions**) for persistent signing across commits:

1. Generate an offline PKCS12 keystore (never commit `.p12` / `.jks` files):
   ```bash
   keytool -genkeypair -storetype PKCS12 -keystore pulsetv-release.p12 \
     -alias pulsetv-release -keyalg RSA -keysize 4096 -validity 9125
   base64 -w0 pulsetv-release.p12 > pulsetv-release.b64
   ```
2. Configure `SIGNING_KEYSTORE_BASE64`, `SIGNING_KEYSTORE_PASSWORD`, `SIGNING_KEY_ALIAS`, and `SIGNING_KEY_PASSWORD`, then delete `pulsetv-release.b64` locally and back up `pulsetv-release.p12` in your password manager.

## Modules

| Module | Type | Package / Namespace | Responsibility |
| --- | --- | --- | --- |
| `:core:protocol` | Kotlin JVM + Protobuf Lite | `com.pulsetv.core.protocol` | Android TV Remote v2 pairing and session protocol |
| `:core:adb` | Kotlin JVM | `com.pulsetv.core.adb` | Opt-in allowlist-only ADB-over-TCP client |
| `:core:data` | Android Library | `com.pulsetv.core.data` | Encrypted local storage (DataStore + Tink AES-256-GCM) |
| `:core:network` | Android Library | `com.pulsetv.core.network` | Wi-Fi socket binding, 3-tier discovery, Smart WoL |
| `:app` | Android Application | `com.pulsetv.app` | Adaptive Compose UI, coordinator, Glance widget |

All `:core:*` modules have zero peer dependencies on one another.

## Build & Verify

```bash
./gradlew ktlintCheck detekt :core:protocol:test :core:adb:test testDebugUnitTest lintDebug assembleRelease --stacktrace
```

## Security Highlights

- **Least-privilege permissions only:** `INTERNET`, `ACCESS_NETWORK_STATE`, `CHANGE_WIFI_MULTICAST_STATE`, `VIBRATE`.
- **Hardened manifest & storage:** `allowBackup="false"`, all backup/transfer domains excluded, `usesCleartextTraffic="false"`, `network_security_config.xml` denies cleartext HTTP.
- **No sensitive logging:** Release builds strip `android.util.Log` `v/d/i`; PINs, private keys, certificates, IME text, clipboard contents, deep-link URLs, and raw ADB payloads are never logged.
- **Release packaging:** R8 minification + resource shrinking, 16 KB page-size aligned packaging (`useLegacyPackaging = false`), 64-bit ABIs only (`arm64-v8a`, `x86_64`).
- **Hardened CI/CD:** SHA-pinned GitHub Actions, top-level `permissions: {}`, PR secret isolation (`assembleDebug` only), keystore scrubbing in `if: always()`.
