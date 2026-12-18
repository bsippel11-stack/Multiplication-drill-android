import os, subprocess, sys
APP, BSSL = sys.argv[1], sys.argv[2]
def peer(binary, pw, role):
    return subprocess.Popen([binary, pw, role], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                            stderr=subprocess.DEVNULL, text=True)
def exchange(a, b, same=True):
    pw = os.urandom(70).hex()  # 6-digit code + 64 bytes of TLS keying material, as adb does
    x, y = peer(a, pw, "alice"), peer(b, pw if same else os.urandom(70).hex(), "bob")
    mx, my = x.stdout.readline().strip(), y.stdout.readline().strip()
    x.stdin.write(my + "\n"); x.stdin.flush(); y.stdin.write(mx + "\n"); y.stdin.flush()
    kx, ky = x.stdout.readline().strip(), y.stdout.readline().strip()
    return len(kx) == 128 and kx == ky
ok = True
for a, b, label in [(APP, BSSL, "app as client, BoringSSL as phone"), (BSSL, APP, "BoringSSL as client, app as phone")]:
    n = sum(exchange(a, b) for _ in range(20)); ok &= n == 20
    print(f"{label}: {n}/20 keys match")
n = sum(not exchange(APP, BSSL, same=False) for _ in range(5)); ok &= n == 5
print(f"wrong code rejected: {n}/5")
print("PASS" if ok else "FAIL"); sys.exit(0 if ok else 1)
