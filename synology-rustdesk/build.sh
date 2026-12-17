#!/bin/sh
# Builds RustDeskServer-<version>.spk, a Synology DSM 7 package.
# Needs: go, curl, unzip, tar, md5sum, python3 with Pillow.
set -eu

SERVER_VERSION=1.1.16
PKG_REV=1
VERSION="${SERVER_VERSION}-${PKG_REV}"
HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="$HERE/build"
OUT="$HERE/dist/RustDeskServer-${VERSION}.spk"

rm -rf "$WORK"
mkdir -p "$WORK/dl" "$WORK/pkg/bin" "$WORK/spk" "$HERE/dist"

# 1. Official RustDesk server programs (hbbs = ID server, hbbr = relay) for each NAS processor.
for arch in amd64 arm64v8 armv7; do
    zip="$WORK/dl/$arch.zip"
    curl -fL --retry 4 -o "$zip" \
        "https://github.com/rustdesk/rustdesk-server/releases/download/${SERVER_VERSION}/rustdesk-server-linux-${arch}.zip"
    mkdir -p "$WORK/dl/$arch"
    unzip -q -o "$zip" -d "$WORK/dl/$arch"
    mkdir -p "$WORK/pkg/bin/$arch"
    cp "$WORK/dl/$arch/$arch/hbbs" "$WORK/dl/$arch/$arch/hbbr" "$WORK/pkg/bin/$arch/"
done

# 2. The panel: the setup page plus the supervisor that keeps hbbs/hbbr running.
(cd "$HERE/panel" && go test ./...)
for goarch in amd64 arm64 arm; do
    (cd "$HERE/panel" && CGO_ENABLED=0 GOOS=linux GOARCH=$goarch GOARM=7 \
        go build -trimpath -ldflags "-s -w" -o "$WORK/pkg/bin/rdpanel-$goarch" .)
done
chmod 755 "$WORK"/pkg/bin/rdpanel-* "$WORK"/pkg/bin/*/hbb*

# 3. Icons, then the DSM main-menu entry.
python3 -I "$HERE/tools/make_icons.py" "$HERE/spk"
cp -r "$HERE/spk/app" "$WORK/pkg/app"

# 4. package.tgz (installed into the package's own folder on the NAS).
tar -C "$WORK/pkg" --owner=0 --group=0 -czf "$WORK/spk/package.tgz" app bin

# 5. The .spk itself: an uncompressed tar.
cp -r "$HERE/spk/scripts" "$HERE/spk/conf" "$HERE/spk/WIZARD_UIFILES" \
      "$HERE/spk/PACKAGE_ICON.PNG" "$HERE/spk/PACKAGE_ICON_256.PNG" "$WORK/spk/"
chmod 755 "$WORK"/spk/scripts/*
cat > "$WORK/spk/INFO" <<INFO
package="RustDeskServer"
version="${VERSION}"
os_min_ver="7.0-40000"
displayname="RustDesk Server"
description="Your own RustDesk ID and relay server, for remote help with family and friends. Includes a step-by-step setup page."
maintainer="RustDesk (server programs); packaged for home use"
maintainer_url="https://github.com/rustdesk/rustdesk-server"
arch="noarch"
dsmuidir="app"
dsmappname="SYNO.SDS._ThirdParty.App.rustdeskserver"
thirdparty="yes"
startable="yes"
ctl_stop="yes"
checksum="$(md5sum "$WORK/spk/package.tgz" | cut -d' ' -f1)"
INFO

tar -C "$WORK/spk" --owner=0 --group=0 --format=ustar -cf "$OUT" \
    INFO package.tgz scripts conf WIZARD_UIFILES PACKAGE_ICON.PNG PACKAGE_ICON_256.PNG
echo "Built $OUT ($(du -h "$OUT" | cut -f1))"
