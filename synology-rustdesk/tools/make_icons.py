"""Draws the package icon (a monitor with a "connect" arrow) at every size DSM asks for."""
import sys
from pathlib import Path
from PIL import Image, ImageDraw

def icon(size):
    s = 4 * size  # draw big, shrink for smooth edges
    im = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    u = s / 100
    d.rounded_rectangle([4*u, 4*u, 96*u, 96*u], radius=20*u, fill=(2, 77, 168, 255))
    # monitor
    d.rounded_rectangle([18*u, 24*u, 82*u, 66*u], radius=5*u, fill=(255, 255, 255, 255))
    d.rectangle([24*u, 30*u, 76*u, 60*u], fill=(36, 145, 235, 255))
    d.rectangle([45*u, 66*u, 55*u, 75*u], fill=(255, 255, 255, 255))
    d.rounded_rectangle([34*u, 74*u, 66*u, 80*u], radius=3*u, fill=(255, 255, 255, 255))
    # two arrows: remote connection
    d.polygon([(32*u, 42*u), (52*u, 42*u), (52*u, 36*u), (62*u, 45*u), (52*u, 54*u), (52*u, 48*u), (32*u, 48*u)],
              fill=(255, 255, 255, 255))
    return im.resize((size, size), Image.LANCZOS)

out = Path(sys.argv[1])
for n in (16, 24, 32, 48, 64, 72, 256):
    icon(n).save(out / "app" / "images" / f"rustdesk-{n}.png")
icon(72).save(out / "PACKAGE_ICON.PNG")
icon(256).save(out / "PACKAGE_ICON_256.PNG")
