// Wi-Fi walkie-talkie base station (ESP32-S3).
//
// This sketch currently contains the Wi-Fi setup and the button-light status
// patterns. The push-to-talk audio streaming is added in the next step.
//
// Button light, at a glance:
//   slow "breathing" pulse ... setup mode: scan the QR code under the unit
//   fast blink ............... connecting to Wi-Fi
//   3 quick flashes .......... just connected
//   off ...................... ready
//
// To force setup mode (e.g. to switch networks): hold the button while
// plugging the unit in, until the light starts breathing.

#include "config.h"
#include "wifi_setup.h"

static int flashesLeft = 0;
static uint32_t flashNext = 0;

// Lamps always use PWM (analogWrite), never digitalWrite, so the pin never
// switches between the two drivers.
static void lampsPwm(uint8_t level) {
  for (int i = 0; i < BUTTON_COUNT; i++) analogWrite(PIN_LAMP[i], level);
}

static void lamps(bool on) { lampsPwm(on ? 255 : 0); }

static bool anyButtonDown() {
  for (int i = 0; i < BUTTON_COUNT; i++)
    if (digitalRead(PIN_BUTTON[i]) == LOW) return true;
  return false;
}

// Held for 2 s at power-up -> go straight to setup mode.
static bool buttonHeldAtBoot() {
  uint32_t start = millis();
  while (anyButtonDown()) {
    lamps((millis() / 100) % 2);
    if (millis() - start > 2000) return true;
    delay(10);
  }
  return false;
}

static void showStatus() {
  uint32_t now = millis();

  if (WifiSetup::justConnected()) { flashesLeft = 6; flashNext = now; }
  if (flashesLeft > 0) {
    if ((int32_t)(now - flashNext) >= 0) {
      lamps(flashesLeft % 2 == 0);
      flashesLeft--;
      flashNext = now + 150;
    }
    return;
  }

  switch (WifiSetup::state()) {
    case WifiSetup::State::SetupMode: {
      // Breathing: triangle wave over 2 s.
      uint32_t t = now % 2000;
      uint32_t v = t < 1000 ? t : 2000 - t;
      lampsPwm(v * 255 / 1000);
      break;
    }
    case WifiSetup::State::Connecting:
      lamps((now / 150) % 2);
      break;
    case WifiSetup::State::Connected:
      lamps(false);
      break;
  }
}

void setup() {
  Serial.begin(115200);
  for (int i = 0; i < BUTTON_COUNT; i++) {
    pinMode(PIN_BUTTON[i], INPUT_PULLUP);
  }
  lamps(true);
  delay(50);
  bool forceSetup = buttonHeldAtBoot();
  lamps(false);

  WifiSetup::begin(SETUP_SSID, forceSetup);
  Serial.printf("[%s] Wi-Fi state: %d\n", UNIT_NAME, (int)WifiSetup::state());
}

void loop() {
  WifiSetup::loop();
  showStatus();
  delay(2);
}
