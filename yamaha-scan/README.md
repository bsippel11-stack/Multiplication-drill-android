# Yamaha Scan

A small Android app that finds a Yamaha receiver on the Wi-Fi and reports every setting it can
reach over the network, by every known method:

| Method | What it checks |
|---|---|
| MusicCast API (`/YamahaExtendedControl/v1`) | Every read-only query; what `getFeatures` says each zone can change, with ranges, inputs and sound programs |
| XML API (`/YamahaRemoteControl`) | Every command the receiver's `desc.xml` lists, marked readable (GET) or changeable (PUT) with its allowed values, then the current value of each |
| Speaker levels | Stereo Remote's check: known paths, each proved by writing a level back unchanged |
| YNCA (TCP 50000) | Read-only `=?` questions, including guesses at speaker-level names |
| UPnP | The services, and RenderingControl volume per channel |
| Web page | The receiver's own page and scripts, and the addresses they use |

Apart from that one unchanged write-back, it only reads. **Share report** sends a summary as
text with the full report attached as a file.

It shares the receiver code in `../yamaha-remote/app/src/main/java/com/bsippel/yamaha/core`
(and that app's fake receiver for its tests).

```sh
./gradlew assembleDebug testDebugUnitTest
```
