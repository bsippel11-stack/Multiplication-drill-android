"""The three units. Change names/labels here, then run tools/make_qr.py and
housing/build.sh. UNIT_NAME must match firmware/walkie/config.h."""

UNITS = [
    # id         firmware UNIT_NAME  top labels (one per button, engraved by the button)
    {"id": "home",    "name": "Home",    "labels": ["PARENTS", "IN-LAWS"]},
    {"id": "parents", "name": "Parents", "labels": ["HOLD TO TALK"]},
    {"id": "inlaws",  "name": "InLaws",  "labels": ["HOLD TO TALK"]},
]


def setup_ssid(unit):
    return "Walkie-" + unit["name"]


def wifi_qr_payload(unit):
    # Standard "join this Wi-Fi" QR format understood by Android and iPhone
    # cameras. The setup hotspot is open, so there is no password.
    return "WIFI:T:nopass;S:%s;;" % setup_ssid(unit)
