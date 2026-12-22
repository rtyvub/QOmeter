<div align="center">

<img src="docs/hero-banner.png" width="100%" alt="QOmeter Banner" />

<br/>
<br/>

![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-10B981?style=flat-square&logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.2_%2B_Compose-38BDF8?style=flat-square&logo=kotlin&logoColor=white)
![Android CI](https://img.shields.io/github/actions/workflow/status/rtyvub/QOmeter/android-ci.yml?branch=main&style=flat-square&label=CI)
![APK Size](https://img.shields.io/badge/Release_APK-1.6_MB-0F172A?style=flat-square)
![License: MIT](https://img.shields.io/badge/License-MIT-64748B?style=flat-square)

[**Download APK**](https://github.com/rtyvub/QOmeter/releases) &nbsp;·&nbsp; [**Why I Built This**](#why-i-built-this) &nbsp;·&nbsp; [**How It Works**](#how-it-works) &nbsp;·&nbsp; [**Problems Solved**](#problems-i-hit-on-real-hardware) &nbsp;·&nbsp; [**Setup**](#plug-setup)

</div>

<br/>

> [!NOTE]
> Unofficial local Bluetooth controller for the **Qubo 10A Smart Plug (`HSP02`)**. Not affiliated with or endorsed by Qubo or Hero Electronix.

## Why I Built This

I picked up a Qubo 10A smart plug (HSP02) to track power on my desk setup. The hardware metering inside is surprisingly accurate, but the official app drove me crazy: it crashes, takes ages to connect, refuses to open when the internet drops, and routes every button tap through vendor cloud servers.

Most DIY smart-plug guides tell you to pry open the glued casing, solder wires, and flash custom firmware. I did not want to ruin the plug or lose the option to go back to the official app later. Since the stock ESP32 firmware leaves its local Bluetooth interface open once configured, I tested the wire behavior from a Python script ([`probe_hsp02.py`](step0_probe/probe_hsp02.py)) first and built a small offline Android app around it.

---

## How It Works

The catch with the stock firmware is that it drops Bluetooth every ~30 seconds if Wi-Fi is not configured. Sending your real 2.4 GHz Wi-Fi during setup without any Qubo cloud account tokens (`atok=""`) lets the plug stay connected to local Wi-Fi while rejecting cloud auth (`E_05`), keeping Bluetooth rock-steady for offline control.

```mermaid
sequenceDiagram
    participant Phone as QOmeter (Offline Android)
    participant BLE as Plug BLE (dd01-dd04 / ee01)
    participant Plug as HSP02 Plug & Wi-Fi

    Note over Phone,Plug: 1. First-time pairing (after 10s plug reset)
    Phone->>BLE: Write local 2.4 GHz Wi-Fi + random 16-char AES key (ee01)
    Plug-->>Plug: Joins local Wi-Fi, skips Qubo cloud (E_05)

    Note over Phone,Plug: 2. Live polling (no INTERNET permission in Android)
    loop Every 1.5s while in Bluetooth range
        Phone->>BLE: Single-queued GATT read (dd04 / dd02)
        BLE-->>Phone: Volts, Amps, Watts & Relay state
        Phone-->>Phone: Filter glitches, log Room SQLite & check cutoffs
    end

    Note over Phone,Plug: 3. Manual toggle or Overload / Idle shutoff
    Phone->>BLE: AES-128-ECB encrypted ON/OFF frame (dd02)
    BLE->>Plug: Flip relay (with brief post-switch reconnect grace)
```

---

## Problems I Hit on Real Hardware

| Issue Observed | Root Cause | Fix Implemented |
| :--- | :--- | :--- |
| Plug drops BLE every ~30s offline | ESP32 radio resets if Wi-Fi join fails | Provision local 2.4 GHz Wi-Fi with empty `atok` so it sits idle at `E_05` |
| Android `status=133` disconnects | Overlapping GATT ops & stale OS bonds | Single serialized GATT queue (`4000 ms` timeout), no `createBond()`, stale-callback checks |
| False disconnect alerts on toggle | `dd02` writes cause a ~1-2s BLE drop | Post-toggle switching grace window & `15s` event-log debounce |
| Random `0.57 V` spike frames | Metering chip occasionally emits bad voltage | `VoltageCarryFilter` (`80-300 V`, 60s carry); bare `"0"` frames parse cleanly as OFF |
| Phantom usage over long absences | Integrating Watts across 8h away fakes kWh | Gaps over `3x` poll time log `0.0 Wh`, record `GAP_START`/`GAP_END`, and badge logged hours |
| `21.7 MB` initial Compose APK | `material-icons-extended` added 23k+ methods | Replaced with 14 custom vector icons, cached Canvas charts (`drawWithCache`), and R8 -> **1.6 MB** |

---

## Plug Setup

<div align="center">
  <img src="docs/how-it-works.png" width="100%" alt="QOmeter 3-Step Setup" />
</div>

<br/>

1. **Download:** Install **`QOmeter-v0.4.0.apk` (~1.7 MB)** from [**Releases**](https://github.com/rtyvub/QOmeter/releases) (universal APK for Android 8.0+).
2. **Pair:** Hold the plug button **~10 seconds** until the LED flashes fast (`QUBO_P_`). Open **Setup -> Scan BLE**, pick your plug, enter your 2.4 GHz Wi-Fi, and tap **Pair Plug & Save Key** (the 16-char key is generated and encrypted via Android Keystore automatically).
3. **Revert Anytime:** Stock firmware stays untouched. Holding the plug button 10 seconds resets it back for the official Qubo app.

*(Moving to another phone later? Reveal your saved key in **Setup -> Use Saved Key**, or simply reset the plug with a 10-second hold.)*

---

## Highlights

- **Live metering:** `1.5s` `W`/`V`/`A`/`PF` telemetry, touch-to-scrub rolling graph (`2m`/`10m`/`30m`), optional **1.5s Hold-to-OFF lock**, two-stage relay haptics, and standalone **Session Benchmarks**.
- **Billing & logs:** Supports tiered domestic electricity slabs (`₹`) or flat rates with cycle reset day, household offset units, duty %, daily min/max voltage, streaks, and streaming CSV export.
- **Safety & Quick Tile:** Overload shutoff (with startup inrush grace), one-tap Idle Cutoff presets (*Phone*, *Laptop*, *PC*) with optional **Notify Only** mode, countdown dial, daily caps, and an Android Quick Settings tile.
- **Offline privacy:** Zero `INTERNET` permission, zero saved Wi-Fi passwords, local SQLite & Keystore-encrypted keys ([Privacy Policy](PRIVACY.md)).

---

## Technical Reference

<details>
<summary><strong>GATT characteristics, storage schema, and Gradle build</strong></summary>

### Stack Summary
- **GATT (`000000dd` / `0000ee01`):** `dd01` model string, `dd02` encrypted relay ON/OFF, `dd03` vendor state (`S_01`/`S_06`/`E_05`), `dd04` live CSV or `"0"`, `ee01` Wi-Fi + AES key provisioning.
- **Encryption:** AES-128-ECB (`AES/ECB/NoPadding`, space-padded 16-byte blocks); credentials saved via Jetpack DataStore `1.3.0` + Google Tink `AeadSerializer` (`AES256_GCM`).
- **Database:** Room SQLite (`WAL` mode, 5-sample transactional batches retained until DB commit, keyset-paginated 2,000-row CSV export, exported schema + `MIGRATION_1_2`, 14-day raw sample pruning).

### Build From Source
```bash
git clone https://github.com/rtyvub/QOmeter.git
cd QOmeter/android

./gradlew testDebugUnitTest   # Regression & protocol unit test suite
./gradlew lintDebug
./gradlew assembleDebug
./gradlew assembleRelease     # Requires android/keystore.properties or QOMETER_KEYSTORE_* env vars
```

</details>

---

**Clean-Room Note:** All Android Kotlin/Compose code, BLE state handling, UI, and Python diagnostic scripts were written independently from scratch. Protocol UUIDs and packet framing reference public research documented by [**scharanruka/qubo10a-plug-local-control**](https://github.com/scharanruka/qubo10a-plug-local-control).

**Safety Disclaimer:** Software cutoffs run over Bluetooth from your phone and stop monitoring when out of range or closed by Android. Do not treat mobile software as a substitute for certified electrical breakers or surge protection. Licensed under the [MIT License](LICENSE).
