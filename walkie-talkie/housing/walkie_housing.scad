// Wi-Fi walkie-talkie base station housing.
//
// Parts (choose with -D part="..."; housing/build.sh exports all of them):
//   shell    main body, exported upside down (top face on the bed, no supports)
//   plate    bottom plate that carries the ESP32, screws into the shell
//   qr_base  QR tile base (light colour)
//   qr_code  QR tile modules + text (dark colour). Single-colour printer:
//            print "qr_tile" instead and change filament at qr_base_t (1.2 mm).
//   qr_tile  qr_base + qr_code in one STL, for a colour change at 1.2 mm
//   preview  everything assembled, for looking at
//
// Units are millimetres. Measure your parts and adjust the "Parts" values if
// your speaker, buttons or board differ.

/* [Unit] */
buttons = 1;                       // 1 = relatives' units, 2 = your unit
labels = ["HOLD TO TALK"];         // engraved under each button
part = "preview";

/* [Parts] */
button_hole = 28.4;                // "30 mm" arcade buttons: 28-30 mm hole, test-fit first
button_nut_d = 37;                 // keep-out for the nut inside the top
speaker_d = 40.5;                  // 40 mm speaker
speaker_depth = 22;                // front-to-back depth of the speaker incl. magnet
mic_pcb_d = 15;                    // INMP441 module fits in this round pocket
board_l = 69;                      // ESP32-S3 DevKitC length
board_w = 26;                      // ESP32-S3 DevKitC width
pedestal_h = 20;                   // room under the board for the jumper plugs
screw_hole = 2.6;                  // M3 self-tapping screws into the shell
screw_clear = 3.4;

/* [Shell] */
width  = buttons == 2 ? 132 : 100;
depth  = 100;
height = 64;
wall   = 2.4;
top_t  = 3.0;                      // thin enough for the button nuts
corner_r = 9;
chamfer = 2.5;                     // top edge
recess = 3.0;                      // plate sits this far up inside the rim (feet)
plate_t = 3.0;

/* [QR tile] */
qr_module = 1.5;
qr_quiet = 2;                      // modules of light border
qr_base_t = 1.2;
qr_ink_t = 0.6;

$fn = 64;
eps = 0.01;

include_qr = is_undef(qr_matrix) ? false : true;

// ---------------------------------------------------------------- helpers

module rrect(w, d, r) {
  offset(r) offset(-r) square([w, d]);
}

module rbox(w, d, h, r) {
  linear_extrude(h) rrect(w, d, r);
}

// Outer body: rounded box with a chamfered top edge.
module body_outline(w, d, h) {
  hull() {
    rbox(w, d, h - chamfer, corner_r);
    translate([chamfer, chamfer, 0]) rbox(w - 2 * chamfer, d - 2 * chamfer, h, corner_r - chamfer);
  }
}

// Layout --------------------------------------------------------------------

plate_top = recess + plate_t;                    // z of the plate's upper face
inner_w = width - 2 * wall;
inner_d = depth - 2 * wall;
speaker_z = plate_top + (height - top_t - plate_top) / 2;
button_y = wall + speaker_depth + button_nut_d / 2 + 1;
function button_x(i) = buttons == 1 ? width / 2 : width / 2 + (i == 0 ? -1 : 1) * (width / 4 + 1);
mic_pos = [buttons == 1 ? width / 2 - 26 : width / 2, depth - wall - 12];

board_x0 = width - wall - board_l;               // USB end touches the right wall
board_z = plate_top + pedestal_h;
usb_z = board_z + 1.6 + 1.7;                     // centre of the USB-C socket above the PCB

boss_d = 9;
boss_inset = wall + 4.5;
board_y0 = depth - boss_inset - boss_d / 2 - board_w - 1;   // clear of the back screw posts
boss_pts = [[boss_inset, boss_inset], [width - boss_inset, boss_inset],
            [boss_inset, depth - boss_inset], [width - boss_inset, depth - boss_inset]];

// ---------------------------------------------------------------- shell

module speaker_grille() {
  // Hex pattern of 3 mm holes inside the speaker's cone area.
  pitch = 4.6;
  for (row = [-5 : 5], col = [-5 : 5]) {
    x = col * pitch + (row % 2) * pitch / 2;
    z = row * pitch * 0.866;
    if (sqrt(x * x + z * z) <= speaker_d / 2 - 5)
      translate([width / 2 + x, -eps, speaker_z + z]) rotate([-90, 0, 0]) cylinder(d = 3, h = wall + 2 * eps, $fn = 16);
  }
}

module engraved_label(txt, x, y) {
  // Cut 0.6 mm into the top. The shell prints top-down, so this is just a
  // gap in the first layers: crisp and support-free.
  translate([x, y, height - 0.6]) linear_extrude(1)
    text(txt, size = 5, font = "DejaVu Sans:style=Bold", halign = "center", valign = "center");
}

module shell() {
  difference() {
    union() {
      difference() {
        body_outline(width, depth, height);
        translate([wall, wall, -eps]) rbox(inner_w, inner_d, height - top_t + eps, corner_r - wall);
      }
      // Screw bosses, from the top down to the plate.
      for (p = boss_pts) translate([p[0], p[1], plate_top]) cylinder(d = boss_d, h = height - plate_top - top_t + eps);
      // Speaker seat ring behind the grille.
      translate([width / 2, wall - eps, speaker_z]) rotate([-90, 0, 0])
        difference() { cylinder(d = speaker_d + 5, h = 3); translate([0, 0, -1]) cylinder(d = speaker_d, h = 5); }
      // Mic cup hanging from the top: keeps speaker sound away from the mic.
      translate([mic_pos[0], mic_pos[1], height - top_t - 7]) cylinder(d = mic_pcb_d + 3.2, h = 7 + eps);
    }
    // Screw holes.
    for (p = boss_pts) translate([p[0], p[1], plate_top - eps]) cylinder(d = screw_hole, h = 14, $fn = 24);
    // Buttons.
    for (i = [0 : buttons - 1]) translate([button_x(i), button_y, height - top_t - 1]) cylinder(d = button_hole, h = top_t + 2);
    // Speaker grille.
    speaker_grille();
    // Mic pocket and sound hole.
    translate([mic_pos[0], mic_pos[1], height - top_t - 7 - eps]) cylinder(d = mic_pcb_d, h = 7 + eps);
    translate([mic_pos[0], mic_pos[1], height - top_t - 1]) cylinder(d = 2.2, h = top_t + 2, $fn = 20);
    // USB-C opening in the right wall.
    translate([width - wall - 1, board_y0 + board_w / 2, usb_z]) rotate([0, 90, 0])
      hull() for (dy = [-3, 3]) translate([0, dy, 0]) cylinder(d = 9, h = wall + 2, $fn = 32);
    // Labels.
    for (i = [0 : buttons - 1]) engraved_label(labels[i], button_x(i), button_y - button_hole / 2 - 8);
    // Small mark over the mic hole.
    translate([mic_pos[0], mic_pos[1], height - 0.6]) linear_extrude(1)
      difference() { circle(d = 7.5); circle(d = 6); }
  }
}

// ---------------------------------------------------------------- plate

module plate() {
  gap = 0.3;
  difference() {
    union() {
      translate([wall + gap, wall + gap, 0]) rbox(inner_w - 2 * gap, inner_d - 2 * gap, plate_t, corner_r - wall);
      // Pedestal the ESP32 sits on (pins down), between its two header rows.
      translate([board_x0 + 12, board_y0 + (board_w - 12) / 2, 0]) cube([board_l - 24, 12, pedestal_h + plate_t]);
    }
    // Countersunk screw holes (cone opens towards the bottom face).
    for (p = boss_pts) translate([p[0], p[1], 0]) {
      translate([0, 0, -eps]) cylinder(d = screw_clear, h = plate_t + 2 * eps, $fn = 24);
      translate([0, 0, -eps]) cylinder(d1 = 6.4, d2 = screw_clear, h = 1.6, $fn = 24);
    }
    // Arrow pointing at the speaker side, so the plate goes on the right way round.
    translate([width / 2, wall + 12, plate_t - 0.6]) linear_extrude(1)
      text("FRONT", size = 5, font = "DejaVu Sans:style=Bold", halign = "center", valign = "center");
  }
}

// ---------------------------------------------------------------- QR tile

qr_n = include_qr ? len(qr_matrix) : 29;
qr_size = (qr_n + 2 * qr_quiet) * qr_module;
tile_w = qr_size + 8;
tile_h = qr_size + 15;

module qr_base() {
  rbox(tile_w, tile_h, qr_base_t, 3);
}

module qr_ink() {
  translate([0, 0, qr_base_t - eps]) {
    if (include_qr) {
      off = 4 + qr_quiet * qr_module;
      // Rows are top-to-bottom in the matrix; tile y grows upwards. Modules
      // overlap by 0.02 mm so diagonal neighbours stay manifold.
      for (r = [0 : qr_n - 1], c = [0 : qr_n - 1])
        if (qr_matrix[r][c] == 1)
          translate([off + c * qr_module - 0.01, tile_h - off - (r + 1) * qr_module - 0.01, 0])
            cube([qr_module + 0.02, qr_module + 0.02, qr_ink_t + eps]);
    }
    linear_extrude(qr_ink_t + eps) {
      translate([tile_w / 2, 9.0]) text("SCAN TO SET UP WI-FI", size = 3.2, font = "DejaVu Sans:style=Bold", halign = "center", valign = "center");
      translate([tile_w / 2, 3.6]) text(include_qr ? qr_ssid : "Walkie", size = 2.9, font = "DejaVu Sans", halign = "center", valign = "center");
    }
  }
}

// ---------------------------------------------------------------- output

// Stand-ins for the bought parts, used by the "clash" check.
module spk() translate([width / 2, wall + 3.01, speaker_z]) rotate([-90, 0, 0]) cylinder(d = 40, h = speaker_depth - 3);
module btn() for (i = [0 : buttons - 1]) translate([button_x(i), button_y, height - top_t - 36]) cylinder(d = 26, h = 36 - 0.01);
module nut() for (i = [0 : buttons - 1]) translate([button_x(i), button_y, height - top_t - 4]) cylinder(d = button_nut_d - 1, h = 4 - 0.01);
module brd() translate([board_x0 + 0.01, board_y0, board_z + 0.01]) cube([board_l - 0.02, board_w, 5]);
module pins() translate([board_x0 + 0.01, board_y0, plate_top + 0.01]) cube([board_l - 0.02, board_w, pedestal_h - 0.02]);
module solid() { shell(); translate([0, 0, recess]) plate(); }


module shell_print() { translate([0, depth, height]) rotate([180, 0, 0]) shell(); }

if (part == "shell") shell_print();
else if (part == "plate") plate();
else if (part == "qr_base") qr_base();
else if (part == "qr_code") qr_ink();
else if (part == "qr_tile") { qr_base(); qr_ink(); }
else if (part == "section") {
  // Cut-away with stand-ins for the parts, to check nothing collides.
  difference() {
    union() { color("#e8e4da") shell(); color("#9a958a") translate([0, 0, recess]) plate(); }
    translate([-1, -1, -1]) cube([width / 2 + 1, depth + 2, height + 2]);
  }
  color("#c33") translate([width / 2, wall + 3, speaker_z]) rotate([-90, 0, 0]) cylinder(d = 40, h = speaker_depth - 3);
  for (i = [0 : buttons - 1]) color("#36c") translate([button_x(i), button_y, height - top_t - 33]) cylinder(d = 24, h = 33);
  color("#2a2") translate([board_x0, board_y0, board_z]) cube([board_l, board_w, 1.6]);
  color("#2a2") translate([board_x0, board_y0 + 1, board_z - 16]) cube([board_l, 2.5, 16]);
  color("#2a2") translate([board_x0, board_y0 + board_w - 3.5, board_z - 16]) cube([board_l, 2.5, 16]);
  color("#fa0") translate([mic_pos[0], mic_pos[1], height - top_t - 1.2]) cylinder(d = 14, h = 1.2);
}
else if (part == "clash") {
  // Empty result = no part touches the shell, the plate or another part.
  intersection() { solid(); spk(); }
  intersection() { solid(); btn(); }
  intersection() { solid(); nut(); }
  intersection() { solid(); brd(); }
  intersection() { spk(); btn(); }
  intersection() { btn(); brd(); }
  intersection() { btn(); pins(); }
  intersection() { nut(); brd(); }
}
else if (part == "preview") {
  color("#e8e4da") shell();
  color("#9a958a") translate([0, 0, recess]) plate();
  translate([width + 15, 0, 0]) { color("white") qr_base(); color("#222") qr_ink(); }
}
