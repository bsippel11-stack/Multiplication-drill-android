#!/bin/sh
# Shared by the package scripts. DSM sets SYNOPKG_PKGDEST (program files) and
# SYNOPKG_PKGVAR (data that survives upgrades: the key, the address, the logs).

case "$(uname -m)" in
    x86_64|amd64)   SRV_ARCH=amd64;   PANEL_ARCH=amd64 ;;
    aarch64|arm64)  SRV_ARCH=arm64v8; PANEL_ARCH=arm64 ;;
    armv7*|armv8l)  SRV_ARCH=armv7;   PANEL_ARCH=arm ;;
    *)              SRV_ARCH=;        PANEL_ARCH= ;;
esac

DATA_DIR="${SYNOPKG_PKGVAR}"
PID_FILE="${DATA_DIR}/rdpanel.pid"
PANEL_LOG="${DATA_DIR}/rdpanel.log"
PANEL_BIN="${SYNOPKG_PKGDEST}/bin/rdpanel-${PANEL_ARCH}"
SRV_DIR="${SYNOPKG_PKGDEST}/bin/${SRV_ARCH}"
