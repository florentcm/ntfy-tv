# ntfy TV

Receive live [ntfy.sh](https://ntfy.sh) (or self-hosted ntfy) push notifications as floating overlay cards on **Android TV** (Android 8.0 / API 26+).

## Features

- **Floating TV Overlays**: Displays non-intrusive, priority color-coded notification cards in any screen corner over video apps without stealing remote focus.
- **Public & Self-Hosted ntfy**: Defaults to `https://ntfy.sh` and supports custom self-hosted servers (HTTPS or LAN HTTP) with optional **Access Token (Bearer)** or **Username/Password (Basic)** authentication.
- **Easy Phone / PC Setup (QR Code)**: Open the app on your TV and scan the on-screen QR code (or visit `http://<TV-IP>:8765`) from your phone or laptop to add topics, paste tokens, adjust overlay settings, and trigger test alerts—no painful remote typing required.
- **Native Android TV D-pad UI**: Appears directly in the Android TV Apps row (`LEANBACK_LAUNCHER`) and is fully navigable with a standard TV remote.
- **Background Listener & Auto-Start**: Runs as a foreground service with automatic exponential-backoff reconnection and restarts automatically on TV boot.

---

## Building the APK

Requirements: JDK 17+ and Android SDK (API 35).

```bash
./gradlew assembleRelease
```

The sideloadable APK is generated at:

```text
app/build/outputs/apk/release/app-release.apk
```

> Release builds are signed with the Android debug keystore by default so you can sideload the APK immediately without setting up a custom keystore.

You can also download the built APK directly from the **Actions** tab on GitHub whenever a commit is pushed to `main`.

---

## Sideloading onto Android TV

### Option A: ADB over Wi-Fi (Recommended)

1. On your Android TV, enable Developer Options:
   - Go to **Settings → Device Preferences → About → Build** and press **Select** 7 times.
2. Enable ADB debugging:
   - Go to **Settings → Device Preferences → Developer options → USB debugging** → **On**.
3. Find your TV's IP address:
   - **Settings → Network & Internet → (your Wi-Fi/Ethernet network)**.
4. From your computer (with `adb` installed):

```bash
adb connect <TV-IP>:5555
adb install -r app/build/outputs/apk/release/app-release.apk
```

5. Grant the overlay permission immediately via ADB (helpful on Android TV builds that hide the "Display over other apps" toggle):

```bash
adb shell appops set com.florentcm.ntfytv SYSTEM_ALERT_WINDOW allow
```

### Option B: USB Flash Drive

1. Copy `app-release.apk` to a FAT32 USB flash drive and plug it into your Android TV.
2. Install a file manager (such as *FX File Explorer* or *X-plore*) from the Play Store on your TV.
3. Open the APK from the USB drive and allow installing unknown apps when prompted.
4. Open **ntfy TV** from the Apps row and select **Grant Permission** (or go to **Settings → Apps → Special app access → Display over other apps → ntfy TV → Allow**).

---

## Quick Test

Once you've subscribed to a topic (e.g. `my-tv-alerts`), send a test message from any computer or phone:

```bash
curl \
  -H "Title: Front Door" \
  -H "Priority: high" \
  -H "Tags: warning,camera" \
  -d "Motion detected on the porch" \
  https://ntfy.sh/my-tv-alerts
```

A priority-colored floating notification card will slide in over whatever you're watching on your TV and auto-dismiss after the configured duration.