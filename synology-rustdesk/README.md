# RustDesk Server for Synology

Your own remote-help server. Family and friends run the free RustDesk app on their PC or phone.
You see them in your RustDesk app on your phone and can connect to help.
The Synology only keeps track of who is online and introduces the two devices to each other.
When a direct connection isn't possible (some home routers block it), the Synology passes the
picture through instead. Everything stays on your own equipment and costs nothing.

**Needs:** a Synology with DSM 7 (any model, Intel/AMD or ARM).

## Install (about 10 minutes)

1. **Get a free address for your home** (skip if you have one).
   DSM → **Control Panel → External Access → DDNS → Add**. Provider **Synology**,
   pick a name (e.g. `smithfamily`), tick **Get a certificate from Let's Encrypt**, click **OK**.
   Your address is now `smithfamily.synology.me`.
2. **Install the package.** Save `RustDeskServer-1.1.16-1.spk` to your computer or phone.
   DSM → **Package Center → Manual Install** (top right) → **Browse** → pick the file → **Next**.
   DSM warns that the package isn't from Synology: click **Yes / Agree**. That warning appears
   for every package that doesn't come from Synology's own store.
3. **Type your address** when the installer asks (e.g. `smithfamily.synology.me`) and finish.
4. **Open "RustDesk Server"** from the DSM main menu (the grid icon at the top left), or go to
   `http://<your NAS's IP>:21120` from a device at home. The page walks you through the rest:
   - open ports **21115–21117 (TCP)** and **21116 (UDP)** on your router, pointing at the NAS;
   - set up your phone by scanning two QR codes;
   - download a Windows installer that already knows your server, for family PCs;
   - set up family Android phones.

   A green bar at the top means everything on the NAS side works.

## Good to know

- **Synology firewall:** if it's turned on (Control Panel → Security → Firewall), allow the same
  ports there: TCP 21115–21117 and UDP 21116.
- **Don't forward port 21120** (the setup page). It's meant for your home network only, and it
  refuses changes from outside it anyway.
- **Uninstalling deletes your server's key.** If you reinstall, all devices need to be set up
  again (rescan the QR code, download the Windows file again). Upgrades and restarts keep it.
- **Stop / start:** Package Center → RustDesk Server → Stop or Run. It starts by itself when the
  NAS restarts, and restarts hbbs/hbbr if either ever stops.
- **Something wrong?** The **logs** link at the bottom of the page shows what the server programs
  say.

## What's inside

| Part | What it is |
|---|---|
| `hbbs`, `hbbr` | The official RustDesk server programs (ID server and relay), version 1.1.16, for Intel/AMD (amd64), 64-bit ARM (arm64) and 32-bit ARM (armv7). Downloaded unchanged from RustDesk's GitHub releases. |
| `panel/` | A small Go program: keeps hbbs/hbbr running and serves the setup page on port 21120, with QR codes and the ready-made Windows installer. |
| `spk/` | Synology package files: install wizard, start/stop script, DSM main-menu icon. |

The server is started with `-k _`, so only devices that have your server's key can use it.

### Building it yourself

```sh
./build.sh      # needs go, curl, unzip, python3 with Pillow
# -> dist/RustDeskServer-1.1.16-1.spk
```
