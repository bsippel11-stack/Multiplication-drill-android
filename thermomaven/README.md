# Probity

A simple Android app (Android 10+) that runs a cook from one screen, no scrolling:

- **Top:** ThermoMaven G2 probes 1 and 2 side by side: live temperature, state, and each one's
  target with − / + (tap the number to type one).
- **Middle:** the GE oven (SmartHQ Wi-Fi, e.g. GGF600AVSS): its temperature, Bake / Convection /
  Air fry / Warm, and the target.
- **Bottom:** **pick a food** (chicken thighs, salmon, brisket…). Each food shows its
  **recommended** setup and the **last** one you started; picking one sets both probes and the
  oven. Then one button, **Start cooking** (or **Update cook**), starts the oven and sets up both
  probes. **Stop everything** turns the oven off and finishes the probe cooks.

At the bottom of the food list, **+ Add a food** looks up a food in a built-in guide of about
70 foods (poultry, beef, pork, lamb, game, fish, bakes, breads; works offline). Typing fills in
the best match's probe and oven temperatures; tap another match or adjust, then Save. Your foods
show with a ★ and can be removed by holding them.

Probes in the dock are skipped, and the oven is only started when Remote Enable is on; the app
says what it skipped.

## Setup

1. Install `Probity.apk` (allow installs from your browser or files app when asked).
2. **ThermoMaven:** sign in with the same email and password as the ThermoMaven app, and pick
   your country. The base station must be on Wi-Fi (the app talks to ThermoMaven's cloud).
3. **GE oven:** enter your SmartHQ email and password once and tap **Connect oven**. The app fills
   in GE's own sign-in page by itself; it only shows the page if GE asks for a verification
   code. After that it stays signed in.
4. To start the oven from the phone, press **Remote Enable** on the range first. GE requires
   this; the card tells you when it's off.

°F / °C, changing either sign-in, signing out and removing the oven are in the **⋮** menu. A wrong password takes you back to the sign-in form, with the email already filled in.

## When something doesn't work

**⋮ → Diagnostics** shows a log of every sign-in and connection step, and **Share** sends it
(by email, message, or pasted into Claude). It never contains passwords or tokens; emails and
long ids are masked. If a step stalls the app says so after about 30 seconds instead of
spinning, and the GE sign-in screen has a **Show the page** button.

## How it works

| | Talks to | How |
|---|---|---|
| Probes | `api.iot.thermomaven.com` + ThermoMaven's AWS IoT broker | Signed HTTP for sign-in and commands; MQTT for live readings |
| Oven | `accounts.brillion.geappliances.com` / `api.brillion.geappliances.com` | OAuth sign-in in a WebView; a websocket that reads and sets the oven's cook mode (ERD `0x5100`) |

Neither company publishes these APIs. The protocols come from community projects that read
them out of the official apps: [djiesr/ThermoMaven-ha](https://github.com/djiesr/ThermoMaven-ha),
[kingchddg901/ha-thermomaven](https://github.com/kingchddg901/ha-thermomaven),
[awgneo/thermomaven-control](https://github.com/awgneo/thermomaven-control) and
[simbaja/gehome](https://github.com/simbaja/gehome). If ThermoMaven or GE change their servers,
the app may stop working until it is updated.

**Your passwords.** ThermoMaven only ever receives an MD5 of your password, and that's all
the app keeps. The GE password is kept so the app can sign in again by itself if GE's long-lived
token expires. Both are encrypted with a key in the Android Keystore that can't leave the phone,
and app backups are off.

## Known limits

- Not yet tested on a real G2 or GE range: the code follows the community projects and is unit
  tested against their formats, but this build hasn't talked to the real servers yet.
- The G2 ignores **Finish cook** while the probe is still in the meat; docking the probe ends it.
- Starting a cook with the probe in the dock is refused by the thermometer; take it out first.
- GE sign-in assumes a US SmartHQ account.

## Build

```sh
./gradlew assembleDebug testDebugUnitTest
```

`ScreenshotTest` draws the main screen at two phone sizes into `app/build/screenshots/` and
fails if it would need scrolling or if the bottom button sits under the navigation bar.
`IconTest` and `AddFoodScreenshotTest` draw the icon and the Add a food window there too.

Signed with the repo's shared key in `../signing`, so new builds install over old ones.
