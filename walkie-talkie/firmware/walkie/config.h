#pragma once
// ---------------------------------------------------------------------------
// Pick which unit you are flashing. Everything else follows from this.
//   UNIT_HOME    - your house: two buttons (one per family), talks to both
//   UNIT_PARENTS - your parents' house: one button
//   UNIT_INLAWS  - your mother-in-law's house: one button
// ---------------------------------------------------------------------------
#define UNIT_HOME    0
#define UNIT_PARENTS 1
#define UNIT_INLAWS  2

#ifndef UNIT
#define UNIT UNIT_PARENTS
#endif

#if UNIT == UNIT_HOME
  #define UNIT_NAME     "Home"
  #define BUTTON_COUNT  2
#elif UNIT == UNIT_PARENTS
  #define UNIT_NAME     "Parents"
  #define BUTTON_COUNT  1
#elif UNIT == UNIT_INLAWS
  #define UNIT_NAME     "InLaws"
  #define BUTTON_COUNT  1
#else
  #error "Unknown UNIT"
#endif

// Name of the open setup hotspot the unit creates when it has no Wi-Fi.
// Must match the QR code printed on the housing (tools/make_qr.py).
#define SETUP_SSID "Walkie-" UNIT_NAME

// ---------------------------------------------------------------------------
// Pins (ESP32-S3 DevKitC N16R8). Avoids strapping pins (0, 3, 45, 46) and the
// pins used by the octal PSRAM (35-37). See ../../WIRING.md.
// ---------------------------------------------------------------------------
// Push-to-talk buttons: microswitch between pin and GND (internal pull-up).
static const int PIN_BUTTON[2] = {1, 2};
// Button lamps: each drives an NPN transistor base through a 1k resistor.
static const int PIN_LAMP[2]   = {10, 11};

// INMP441 microphone (I2S, L/R pin tied to GND)
#define PIN_MIC_SCK  5
#define PIN_MIC_WS   6
#define PIN_MIC_SD   7

// MAX98357A amplifier (I2S)
#define PIN_AMP_BCLK 15
#define PIN_AMP_LRC  16
#define PIN_AMP_DIN  17
