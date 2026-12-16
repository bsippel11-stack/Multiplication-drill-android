# Wi-Fi walkie-talkies

Three push-to-talk base stations on ESP32-S3 boards:

- **Home** (yours): two lit buttons, *Parents* and *In-laws*. A button lights
  up when that house is talking; hold it to answer.
- **Parents** and **In-laws**: one lit button, *hold to talk*.

They talk over the internet, so the houses can be anywhere.

| Folder | What's in it |
|---|---|
| `firmware/walkie/` | Arduino sketch (Wi-Fi setup done, audio next) |
| `housing/` | 3D-printable housing, `stl/` has ready-to-print files |
| `tools/` | unit names and the QR code generator |
| [PARTS.md](PARTS.md) | order list with links |
| [WIRING.md](WIRING.md) | what connects where |
| [PRINTING.md](PRINTING.md) | print settings, QR tile colour change, assembly |

## Wi-Fi setup: the no-tech way

Each unit has a QR code on the bottom. Setting it up in a new house (or the
vacation home) is:

1. **Plug it in.** If it can't find a Wi-Fi it knows, its button light
   **breathes slowly** after about 20 seconds.
2. **Scan the QR code** on the bottom with the phone's camera and tap
   *Join*/*Connect*.
3. The setup page **opens by itself**. Tap the house's Wi-Fi network.
4. **Type the Wi-Fi password** and tap *Connect*. The page says *All set!*
   and the button light **flashes 3 times**.

That's all. Details that make it hands-off:

- **It remembers 5 networks.** Back home after the vacation it rejoins the
  home Wi-Fi on its own, and next time at the vacation house it rejoins that.
- **Power cuts fix themselves:** if the router comes back slower than the
  walkie-talkie, it keeps checking every minute and reconnects when the
  router is back, even if it already opened the setup hotspot.
- **Moving to a new place:** if it's offline for 2 minutes it opens the setup
  hotspot again, so the QR code always works when it's needed.
- **Force setup** (e.g. new router password): hold the button while plugging
  it in until the light breathes.
- No QR scanner? Open the phone's Wi-Fi settings and join the network named
  on the tile (e.g. **Walkie-Parents**, no password).

The setup hotspot only lets someone choose which Wi-Fi the unit joins. Which
houses it talks to is fixed in the firmware and can't be changed from the
setup page.

**Won't work with:** Wi-Fi that needs a sign-in web page (hotels, some
rentals' guest networks, `xfinitywifi`). A phone hotspot works fine.

### Button light at a glance

| Light | Meaning |
|---|---|
| slow breathing | setup mode: scan the QR code |
| fast blink | connecting to Wi-Fi |
| 3 quick flashes | connected |
| off | ready |

## Flashing the firmware

1. Arduino IDE → *Boards Manager* → install **esp32** by Espressif (3.x).
2. Open `firmware/walkie/walkie.ino`. In `config.h` set `UNIT` to
   `UNIT_HOME`, `UNIT_PARENTS` or `UNIT_INLAWS` for the board you're flashing.
3. *Tools*: Board **ESP32S3 Dev Module**, PSRAM **OPI PSRAM**, Flash Size
   **16MB**. Upload.
4. Repeat for the other two boards with the other `UNIT` values.

Tested to compile with esp32 core 3.3.4 for all three units.
