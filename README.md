# Private DNS widget

A tiny Android app (Android 9+) that puts a **Private DNS widget** on your home
screen. It shows whether Private DNS is on (and which provider), and one tap takes
you straight to the Private DNS setting to switch it.

**No special permissions, no computer, no debugging needed.**

- Widget is green with a lock shield when Private DNS is on (showing your provider
  hostname or *Automatic*), grey with a crossed-out shield when it's off.
- It updates by itself as soon as you change the setting.
- Tapping the widget, the app icon or the optional Quick Settings tile opens
  **Settings → Network & internet**, with the Private DNS row highlighted on phones
  that support it (e.g. Pixel). On Samsung, Private DNS is under
  *Connections → More connection settings*.

Why not a one-tap switch? Android only lets apps change Private DNS with a
permission (`WRITE_SECURE_SETTINGS`) that must be granted from a computer over adb,
so this version opens the setting for you instead.

## Build & install

```sh
./gradlew assembleDebug
```

Copy `app/build/outputs/apk/debug/app-debug.apk` to the phone and open it
(allow "install unknown apps"). Then long-press the home screen → Widgets →
**Private DNS**.

Icons: [Material Symbols](https://github.com/google/material-design-icons)
(`vpn_lock`, `shield_lock`, `remove_moderator`), Apache License 2.0.
