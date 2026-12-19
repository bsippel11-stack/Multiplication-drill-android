# Stereo Remote

A simple Android app (Android 8+) for a Yamaha receiver, made for the RX-V681. It has two
big buttons:

- **Stereo**: for music and YouTube.
- **Surround**: for movies and TV.

Each button remembers its own **sound mode, input and level for every speaker** (Front L/R,
Center, Surround L/R, Subwoofer…). Tapping a button puts all of them back on the receiver.
Under each button, **Adjust stereo speakers** / **Adjust surround speakers** opens that mode's settings. The receiver plays the
mode while it's open, so every change is heard straight away. Changes save by themselves.

The home screen also has volume −/+, Mute and Power. It shows what the receiver is doing,
including changes made with the normal remote.

## Setup checks every way and picks the best

Yamaha receivers have two network APIs, and which features each one reaches varies by model
and firmware. Setup tries them all and shows the result as a ✓/✗ list that can be shared:

| Job | Tried, best first |
|---|---|
| Find the receiver | UPnP/SSDP search (as the MusicCast app does), then every address on the Wi-Fi, or type the address |
| Power, volume, input, sound mode | MusicCast API (`/YamahaExtendedControl/v1/…`, JSON), then the XML API (`/YamahaRemoteControl/ctrl`) |
| Level of each speaker | XML API: first the paths the receiver's own `desc.xml` lists, then the known paths (`System,Speaker_Preout,Pattern_1,Lvl` and others). Each path counts only if a level can be read **and** written back |
| If per-speaker levels aren't reachable | MusicCast subwoofer trim and dialogue level, when offered |
| Tone | MusicCast bass and treble |

Both buttons start from the levels the receiver already has (its YPAO calibration).
**Reset speakers to the receiver's calibration** goes back to them. Switching modes
turns off Pure Direct, which would otherwise bypass sound modes and levels, and only
rewrites the speaker levels that differ.

Default sound modes: Stereo = 2ch Stereo. For a big room, "Stereo on all speakers" is in the
menu. Surround = Surround Decoder, which also turns stereo sources into surround, or Straight
if the receiver lacks it.

## Build

```sh
./gradlew assembleDebug testDebugUnitTest
```

APK: `app/build/outputs/apk/debug/app-debug.apk`. It's signed with `../signing/private-dns.keystore`,
so new versions install over old ones.

The tests run a fake receiver on localhost. It can act as MusicCast-only, XML-only, both
APIs, levels at an unlisted path, read-only levels, or not answering at all. The tests check
that setup chooses the right method each time and that switching modes sets everything.
They haven't been run against a real RX-V681.
