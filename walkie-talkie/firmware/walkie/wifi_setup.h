#pragma once
// Wi-Fi setup for people who aren't technical.
//
// - On power-up the unit joins the strongest Wi-Fi it already knows
//   (it remembers up to 5, so home and a vacation house both "just work").
// - If none is in range, it opens an open hotspot named SETUP_SSID.
//   Scanning the QR code on the bottom of the unit joins that hotspot and
//   the phone pops up the setup page by itself: tap your Wi-Fi, type the
//   password, done.
// - While waiting in setup mode it keeps looking for known networks, so a
//   power cut where the router boots slower than the unit fixes itself.
#include <Arduino.h>

namespace WifiSetup {

enum class State {
  Connecting,  // trying a remembered network
  Connected,   // online
  SetupMode,   // hotspot + setup page open, waiting for the user
};

// forceSetup: skip remembered networks and open the setup page right away.
void begin(const char* setupSsid, bool forceSetup = false);
void loop();                  // call often from loop()
State state();
void startSetupMode();        // e.g. button held at power-up
bool justConnected();         // true once after each new connection

}  // namespace WifiSetup
