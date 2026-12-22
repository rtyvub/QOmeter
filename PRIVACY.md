# Privacy Policy for QOmeter

**QOmeter is designed to stay 100% offline on your phone.**

## 1. Zero Internet Access and Zero Tracking
- **No network permission:** `AndroidManifest.xml` does not request `android.permission.INTERNET` or `ACCESS_NETWORK_STATE`. The Android operating system blocks the app from opening network connections.
- **No accounts, analytics, or telemetry:** QOmeter does not include ad SDKs, crash-reporting trackers, or cloud sync servers.

## 2. How Permissions Are Used
- **Bluetooth (`BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, or Location on Android 8-11):** Used strictly to find nearby compatible smart plugs (`QBO_P_` / `QUBO_P_`) and read or toggle them directly over local BLE. On Android 12+, `BLUETOOTH_SCAN` sets `neverForLocation`.
- **Notifications (`POST_NOTIFICATIONS`) & Connected Device Service:** Optional permissions requested only if you enable **Continuous Home Monitoring** or safety alerts (Overload, Idle Cutoff, Cycle Done, Countdown Timer). Declining notifications never blocks Bluetooth plug control or live readings.
- **On-Demand Wi-Fi Detection (`ACCESS_FINE_LOCATION` + `ACCESS_WIFI_STATE`):** Requested on Android 12+ **only** when you manually tap **Detect** next to the `2.4 GHz Wi-Fi Name` input during plug setup, solely so Android can show nearby 2.4 GHz SSIDs without manual typing. Never requested at app startup and never stored or transmitted.
- **Vibration (`VIBRATE`):** Used for physical tap and relay confirmation haptics.

## 3. Wi-Fi Credentials and Local Security Keys
- During first-time setup (`Pair New Plug`), your **2.4 GHz Wi-Fi SSID and password** are transmitted **only once over local Bluetooth (`ee01`) directly to your smart plug** so the plug stays connected to your router without disconnecting every 30 seconds.
- **QOmeter never saves your Wi-Fi password** to disk, DataStore, or SQLite.
- Your 16-character local pairing key (`securityKey`) and plug MAC address are stored encrypted on your phone using **Jetpack DataStore + Google Tink (`AES256_GCM`)** backed by the **Android Keystore**.

## 4. Usage Logs and Deletion
- Live wattage, voltage, current, and daily billing summaries are stored locally inside `qometer.db` (SQLite) on your device. Raw samples older than 14 days are pruned automatically.
- Nothing leaves your device unless you manually tap **Export CSV** (streamed in bounded 2,000-row pages) in the History tab and choose a destination.
- You can erase your saved pairing key and local history anytime via **Setup -> Device Diagnostics -> Forget Saved Plug & Clear Logs**, or uninstall QOmeter to remove everything permanently.
