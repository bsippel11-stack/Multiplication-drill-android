# Private DNS Toggle

A tiny Android app (Android 9+) that adds a **home-screen widget** to turn
Private DNS on and off with one tap. It also adds an optional **Quick Settings tile**
that does the same.

- Widget shows the current state: your provider hostname, *Automatic*, or *Off*
  (green when on, grey when off).
- Tapping it while on switches Private DNS **off**; tapping again restores whatever
  mode you had before (Automatic or your provider hostname).
- The app screen lets you choose what "on" means and set the provider hostname
  (e.g. `dns.adguard-dns.com`, `one.one.one.one`, `dns.google`).

## One-time setup (required)

Android only lets apps change Private DNS with the `WRITE_SECURE_SETTINGS`
permission, which can't be granted from the phone itself. Grant it once from a
computer:

1. On the phone: Settings → About phone → tap *Build number* 7 times, then enable
   **Developer options → USB debugging**.
2. Install the app, connect the phone over USB and run:

   ```sh
   adb shell pm grant com.bsippel.privatedns android.permission.WRITE_SECURE_SETTINGS
   ```

The grant survives reboots and app updates; it's lost only if you uninstall the
app. Until it's granted, tapping the widget opens the setup screen (which shows
the command with a copy button).

## Build & install

```sh
./gradlew assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

Then long-press your home screen → Widgets → **Private DNS Toggle**.

## Notes

- If you change Private DNS from system Settings, the widget catches up the next
  time you open the app, tap the widget, or on its periodic refresh (~30 min).
  The Quick Settings tile always shows the live state.
- No network access, no analytics; the app only reads and writes the two system
  settings `private_dns_mode` and `private_dns_specifier`.
