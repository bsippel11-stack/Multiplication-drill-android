# Network Scanner

Android app (Android 10+) that finds the devices on your home Wi-Fi and writes a
report to share with Claude for recommendations on apps, routines and tools.

1. Open the app on your home Wi-Fi and tap **Scan my network** (about 20–30 s).
2. Tap any device whose guess is wrong and name it ("Ring doorbell"). Names are remembered.
3. Tap **Share with Claude**, pick the Claude app, and send.

Nothing leaves the phone until you tap Share. Tick **Hide personal device
names** to replace names like "Emma's iPad" with "Apple iPad #3".

## How it finds devices

| Method | Finds |
|---|---|
| mDNS / Bonjour | Chromecast & Google TV, Nest speakers, Apple devices, HomeKit & Matter gear, printers, Hue, Sonos, Home Assistant… with model names |
| SSDP / UPnP | TVs, Roku, Sonos, game consoles, routers, media servers, with make and model |
| Address sweep | everything else that answers on the network, plus which common ports are open |
| Router DNS | device hostnames such as `Galaxy-S23.lan` |

Android doesn't let apps read other devices' hardware (MAC) addresses, so a
device that never talks on the local network (some cloud-only cameras, plugs
and Zigbee/Bluetooth sensors) can be missed. Phones that are asleep may be too.

## Build

```sh
./gradlew assembleDebug testDebugUnitTest
```
