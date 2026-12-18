#!/bin/sh
# Checks that the app's SPAKE2 (spake2-c) agrees with BoringSSL's, which Android's
# Wireless debugging pairing uses. Needs git, cmake, ninja, g++, python3.
set -eu
HERE="$(cd "$(dirname "$0")" && pwd)"
C="$HERE/../../src/main/cpp/spake2-c"
W="${TMPDIR:-/tmp}/spake2-interop"
mkdir -p "$W"
[ -d "$W/boringssl" ] || git clone -q --depth 1 https://github.com/google/boringssl "$W/boringssl"
[ -f "$W/boringssl/build/libcrypto.a" ] || {
    cmake -S "$W/boringssl" -B "$W/boringssl/build" -GNinja -DCMAKE_BUILD_TYPE=Release -DBUILD_TESTING=OFF >/dev/null
    ninja -C "$W/boringssl/build" crypto >/dev/null
}
g++ -O1 -I"$W/boringssl/include" "$HERE/peer.cc" "$W/boringssl/build/libcrypto.a" -lpthread -o "$W/bssl"
gcc -O1 -c -I"$C/include" "$C/spake2.c" -o "$W/spake2.o"
gcc -O1 -c -I"$C/include" "$C/sha512.c" -o "$W/sha512.o"
g++ -O1 -DUSE_SPAKE2C -I"$C/include" "$HERE/peer.cc" "$W/spake2.o" "$W/sha512.o" -o "$W/app"
python3 -I "$HERE/compare.py" "$W/app" "$W/bssl"
