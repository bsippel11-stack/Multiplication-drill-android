# Private DNS widget

A tiny Android app (Android 9+) that puts a **Private DNS widget** on your home
screen. It shows whether Private DNS is on (and which provider), and **one tap
switches it on or off**.

**No computer needed.** Switching Private DNS needs a permission
(`WRITE_SECURE_SETTINGS`) that normally has to be granted from a computer with adb.
The app's one-time setup (Android 11+) grants it to itself instead, through the
phone's own Wireless debugging:

1. Turn on Developer options (tap *Build number* 7 times).
2. In the app, tap **Start**. It opens Developer options.
3. Turn on **Wireless debugging**, open it, tap **Pair device with pairing code**.
4. A notification pops up: tap **Enter code**, type the 6-digit code.
5. Done. The app runs `pm grant`, then switches Wireless debugging off again.

The permission stays after restarts and app updates. Until setup is done (or on
Android 9–10), the widget opens the Private DNS setting instead, as before.

- 1×1 widget: green with a lock shield and *On*/*Auto* when Private DNS is on,
  grey with a crossed-out shield and *Off* when it's off.
- It updates by itself as soon as you change the setting.
- Tapping the widget or the optional Quick Settings tile switches between *On*
  (your DNS server) and *Off*. The app screen has the same switch and a box for
  the DNS server name.
- Before setup, a tap opens the screen with the Private DNS row instead:
  **Connections → More connection settings** on Samsung, **Network & internet**
  on Pixel and others.

With a computer you can skip the setup: `adb shell pm grant com.bsippel.privatedns
android.permission.WRITE_SECURE_SETTINGS`.

## Build & install

```sh
./gradlew assembleDebug
```

Needs the Android NDK (for the pairing code's SPAKE2, see `adb/README.md`).
Copy `app/build/outputs/apk/debug/app-debug.apk` to the phone and open it
(allow "install unknown apps"). Then long-press the home screen → Widgets →
**Private DNS**.

Every build is signed with `signing/private-dns.keystore`, so updates install over
the previous version.

The Wireless debugging client is in `adb/`: libadb-android and BoringSSL-compatible
SPAKE2, copied from their GitHub sources (details and licenses in `adb/README.md`).

Icons: [Material Symbols](https://github.com/google/material-design-icons)
(`vpn_lock`, `shield_lock`, `remove_moderator`), Apache License 2.0.
