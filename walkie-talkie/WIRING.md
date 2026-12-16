# Wiring

Everything plugs into the ESP32-S3 DevKitC with female–female jumper wires; the
only soldering is the small transistor for each button light (see below).

## Microphone: INMP441

| INMP441 | ESP32-S3 |
|---|---|
| VDD | 3V3 |
| GND | GND |
| L/R | GND |
| WS  | GPIO 6 |
| SCK | GPIO 5 |
| SD  | GPIO 7 |

## Amplifier: MAX98357A

| MAX98357A | ESP32-S3 |
|---|---|
| VIN  | 5V |
| GND  | GND |
| BCLK | GPIO 15 |
| LRC  | GPIO 16 |
| DIN  | GPIO 17 |
| GAIN, SD | leave unconnected |

Speaker wires go to the amplifier's **+** and **−** screw terminals.

## Push-to-talk button(s)

The arcade button has two parts: a **microswitch** (the button) and a **lamp**.

**Switch:** COM to GND, NO to the button pin.

| Button | Switch pin | Lamp pin |
|---|---|---|
| 1 (relatives' unit, or *Parents* on yours) | GPIO 1 | GPIO 10 |
| 2 (*In-laws*, your unit only) | GPIO 2 | GPIO 11 |

**Lamp (one NPN transistor each, e.g. 2N2222 or S8050):**

```
5V ───── lamp + (marked + or red)
         lamp − ───── collector (C)
                      emitter (E) ───── GND
GPIO 10 ── 1 kΩ ───── base (B)
```

The "5V" lamps in these buttons already contain their resistor. If the lamp
doesn't light, it's probably the wrong way round: swap its two wires.

## Power

Any USB-C phone charger into the ESP32's USB port (the one labelled **USB**
or **COM**; either works for power).
