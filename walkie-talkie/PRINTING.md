# Printing the housing

Ready-made STLs are in `housing/stl/`, three files per unit
(`home_…`, `parents_…`, `inlaws_…`):

| File | What | Orientation | Notes |
|---|---|---|---|
| `*_shell.stl` | main body | already upside down (top on the bed) | **no supports needed** |
| `*_plate.stl` | bottom plate with the ESP32 stand | as exported | no supports |
| `*_qr_tile.stl` | setup QR code tile | as exported | **colour change at 1.2 mm**, see below |

PLA or PETG, 0.2 mm layers, 3 walls, 15–20 % infill.

## The QR tile (two colours)

The QR code is raised 0.6 mm on a 1.2 mm tile, so any single-colour printer can
do it:

1. Load **white** (or any light colour) and slice `*_qr_tile.stl`.
2. In the slicer, add a **colour change / pause at 1.2 mm** (the layer that
   starts at 1.2 mm). PrusaSlicer/OrcaSlicer/Bambu Studio: right-click the
   layer slider → *Add color change*. Cura: *Pause at height* post-processing.
3. When it pauses, swap to **black** and resume.

Multi-colour printers (AMS/MMU) can instead load `*_qr_base.stl` and
`*_qr_code.stl` together as one object with two parts.

Stick the tile on the bottom plate with double-sided tape. The plate sits
3 mm up inside the rim, so the tile never touches the table. Keep the
printed **module size at 1.5 mm or bigger** if you change anything, or phones
struggle to read it.

## Hardware

- 4 × **M3 × 8 mm** self-tapping (or plastic-thread) screws per unit
- **Speaker:** drops into the ring behind the grille; run a bead of hot glue
  around its rim so it can't rattle.
- **Microphone:** press the INMP441 into the round pocket under the small
  hole in the top, **sound hole facing up** (the side without the chip), and
  tack it with a dot of hot glue at the edge. Don't cover the sound hole.
- **ESP32:** pins down on the plate's stand, USB port against the right-hand
  wall's opening; a strip of double-sided foam tape holds it.
- **Amplifier:** foam tape on the plate near the speaker.
- **Buttons:** push through from the top, tighten the plastic nut from inside.

Test-print one button hole first: "30 mm" arcade buttons vary between 28 and
30 mm. Change `button_hole` in `housing/walkie_housing.scad` if needed.

## Changing the design

Edit `tools/units.py` (names, labels) or the measurements at the top of
`housing/walkie_housing.scad`, then run `housing/build.sh` (needs OpenSCAD and
`pip install qrcode`).
