# Home Control — Native Android App (Kotlin · Classic Bluetooth SPP)

Native Android Studio project implementing all 6 mobile requirements of the **CSE322 Home Appliances Control** specification over **HC-05 Classic Bluetooth Serial Port Profile (SPP)**.

---

## Features Implemented

1. **HC-05 Classic Bluetooth SPP Connection (`BluetoothSppClient.kt`)**
   - Uses standard RFCOMM SPP UUID `00001101-0000-1000-8000-00805F9B34FB` (with automatic fallback to insecure RFCOMM socket for ZS-040 HC-05 clones).
   - Handles runtime permissions seamlessly across **Android 7 – Android 15** (`BLUETOOTH_CONNECT` / `BLUETOOTH_SCAN` on Android 12+, `BLUETOOTH` / `ACCESS_FINE_LOCATION` on older devices).
   - Automatically sends `STATUS?\n` upon connecting so all 5 board states populate immediately.

2. **Lamp & Power Plug Control (`LAMP:1/0`, `PLUG:1/0`)**
   - Material 3 switches send `LAMP:1` / `LAMP:0` and `PLUG:1` / `PLUG:0`.
   - Displays `"Waiting for ACK…"` until `ACK:LAMP:x` or `ACK:PLUG:x` confirms actual relay actuation on the TM4C123GH6PM.

3. **Live Room Temperature & Over-Limit Alert (`TEMP:xx.x`, `LIMIT:n`, `ALARM:1/0`)**
   - Refreshes temperature every second with live `"Just now"` / `"Xs ago"` age indicator.
   - `−` / `+` stepper + direct whole-number input + **Set** button sends `LIMIT:<n>` (e.g., `LIMIT:30`).
   - Displays a pulsing red **Alert Banner** (`⚠ Temperature above limit!`) and haptic vibration whenever `ALARM:1` arrives or temperature exceeds the limit.

4. **Magnetic Door Status & Persistent Timestamped Log (`DOOR:OPEN/CLOSED`)**
   - Color-coded `OPEN` (red) / `CLOSED` (green) live status badge.
   - Stamps every door opening and closing with the phone's clock (`yyyy-MM-dd HH:mm:ss`) and persists the event list across app restarts.

5. **Built-In Live Bluetooth Terminal Tab**
   - Shows color-coded outgoing (`→`) and incoming (`←`) ASCII lines in real time, plus one-tap quick buttons (`LAMP:1`, `LAMP:0`, `PLUG:1`, `PLUG:0`, `LIMIT:30`, `STATUS?`) for easy testing and TA demonstration.

---

## How to Build & Install on Your Phone

1. **Pair HC-05 First:**
   - Power on your prototype's external 5 V supply (HC-05 red LED blinks rapidly).
   - On your Android phone, open **Settings → Bluetooth → Pair new device**, select **`HC-05`**, and enter PIN **`1234`** (or `0000`).
2. **Open in Android Studio:**
   - Launch **Android Studio** → **Open** → select this `android-app` folder.
   - Wait for Android Studio to download Gradle 8.7 and finish syncing.
3. **Run or Build APK:**
   - **Direct USB Run:** Enable *Developer Options → USB Debugging* on your Android phone, plug it in, and click the green **Run (▶)** button.
   - **Shareable APK for Teammates:** Click **Build → Build Bundle(s) / APK(s) → Build APK(s)**. Copy `app/build/outputs/apk/debug/app-debug.apk` to any Android phone and install it!
