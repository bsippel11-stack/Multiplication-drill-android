# adb module

A small ADB client that lets the Private DNS app pair with **this phone's own** Wireless
debugging and run one command (`pm grant ... WRITE_SECURE_SETTINGS`).

| Source | Version / commit | License used |
|---|---|---|
| [libadb-android](https://github.com/MuntashirAkon/libadb-android) (`io.github.muntashirakon.adb`) | 3.1.1 / c849886 | Apache-2.0 (dual-licensed GPL-3.0-or-later OR Apache-2.0) |
| [spake2-java](https://github.com/MuntashirAkon/spake2-java), `android/` part: JNI wrapper (`io.github.muntashirakon.crypto.spake2`) and `src/main/cpp` | 2.2.1 / 7615ddd | LGPL-3.0 |
| [spake2-c](https://github.com/MuntashirAkon/spake2-c) (`src/main/cpp/spake2-c`), BoringSSL's SPAKE2 as plain C | 0d15933 | LGPL-3.0 (BoringSSL parts ISC) |

Copied because these projects are published only on JitPack. Changes from upstream: dropped
`package.html` javadoc files; dropped the `CURRENT_PLATFORM` desktop-build branch from
`CMakeLists.txt`. License texts are in `licenses/` and `src/main/cpp/spake2-c/LICENSE`.

**Why the C SPAKE2 and not spake2-java's pure-Java one:** tested against BoringSSL (the code
Android's Wireless debugging uses), the pure-Java version at 2.2.1 didn't produce matching keys,
not even with itself, while spake2-c matched BoringSSL in 40 of 40 exchanges in both roles and
rejected wrong codes. That test is in `test/spake2-interop/`.
