#include "wifi_setup.h"

#include <DNSServer.h>
#include <Preferences.h>
#include <WebServer.h>
#include <WiFi.h>

#include "setup_page.h"

namespace WifiSetup {
namespace {

constexpr int kMaxSaved = 5;                        // remembered networks
constexpr uint32_t kConnectTimeoutMs = 15000;       // per join attempt
constexpr uint32_t kLostBeforeSetupMs = 120000;     // offline this long -> setup mode
constexpr uint32_t kRescanEveryMs = 60000;          // look for known nets while in setup mode
constexpr uint32_t kApLingerMs = 30000;             // keep hotspot up after success so the phone sees "All set"

struct Saved {
  String ssid[kMaxSaved];
  String pass[kMaxSaved];
  int count = 0;
};

Saved saved;
Preferences prefs;
DNSServer dns;
WebServer server(80);
String apName;

State current = State::Connecting;
bool apOn = false;
bool newConnection = false;

// A join attempt in progress (started from the page or from a rescan).
enum class Attempt { None, Running, Ok, Failed };
Attempt attempt = Attempt::None;
String attemptSsid, attemptPass;
bool attemptFromPage = false;
uint32_t attemptStart = 0;

uint32_t lostSince = 0;
uint32_t lastRescan = 0;
uint32_t apOffAt = 0;
bool pageScanRequested = false;
bool scanChecked = false;  // latest scan already checked for remembered networks

// ---------- remembered networks (NVS) ----------

void loadSaved() {
  prefs.begin("wifi", true);
  saved.count = min<int>(prefs.getInt("n", 0), kMaxSaved);
  for (int i = 0; i < saved.count; i++) {
    saved.ssid[i] = prefs.getString(("s" + String(i)).c_str(), "");
    saved.pass[i] = prefs.getString(("p" + String(i)).c_str(), "");
  }
  prefs.end();
}

void writeSaved() {
  prefs.begin("wifi", false);
  prefs.clear();
  prefs.putInt("n", saved.count);
  for (int i = 0; i < saved.count; i++) {
    prefs.putString(("s" + String(i)).c_str(), saved.ssid[i]);
    prefs.putString(("p" + String(i)).c_str(), saved.pass[i]);
  }
  prefs.end();
}

// Most recently used network goes first; oldest is forgotten when full.
void remember(const String& ssid, const String& pass) {
  Saved next;
  next.ssid[0] = ssid;
  next.pass[0] = pass;
  next.count = 1;
  for (int i = 0; i < saved.count && next.count < kMaxSaved; i++) {
    if (saved.ssid[i] == ssid) continue;
    next.ssid[next.count] = saved.ssid[i];
    next.pass[next.count] = saved.pass[i];
    next.count++;
  }
  saved = next;
  writeSaved();
}

int savedIndex(const String& ssid) {
  for (int i = 0; i < saved.count; i++)
    if (saved.ssid[i] == ssid) return i;
  return -1;
}

// ---------- joining ----------

void startAttempt(const String& ssid, const String& pass, bool fromPage) {
  attemptSsid = ssid;
  attemptPass = pass;
  attemptFromPage = fromPage;
  attemptStart = millis();
  attempt = Attempt::Running;
  WiFi.disconnect(false, false);
  WiFi.begin(ssid.c_str(), pass.length() ? pass.c_str() : nullptr);
}

// Strongest remembered network in the last scan results, or -1.
int bestKnownInScan(int found) {
  int best = -1, bestRssi = -1000;
  for (int i = 0; i < found; i++) {
    int k = savedIndex(WiFi.SSID(i));
    if (k >= 0 && WiFi.RSSI(i) > bestRssi) {
      best = k;
      bestRssi = WiFi.RSSI(i);
    }
  }
  return best;
}

void onConnected() {
  remember(attemptSsid, attemptPass);
  current = State::Connected;
  newConnection = true;
  lostSince = 0;
  attempt = Attempt::Ok;
  if (apOn) apOffAt = millis() + (attemptFromPage ? kApLingerMs : 0);
}

// ---------- setup page ----------

String jsonEscape(const String& s) {
  String out;
  out.reserve(s.length() + 8);
  for (size_t i = 0; i < s.length(); i++) {
    char c = s[i];
    if (c == '"' || c == '\\') { out += '\\'; out += c; }
    else if ((uint8_t)c < 0x20) { char b[8]; snprintf(b, sizeof b, "\\u%04x", c); out += b; }
    else out += c;
  }
  return out;
}

void handleNetworks() {
  if (server.hasArg("rescan")) pageScanRequested = true;
  int16_t n = WiFi.scanComplete();
  bool scanning = (n == WIFI_SCAN_RUNNING) || pageScanRequested;
  String json = "{\"scanning\":";
  json += scanning ? "true" : "false";
  json += ",\"networks\":[";
  bool first = true;
  for (int i = 0; i < n; i++) {
    String ssid = WiFi.SSID(i);
    if (ssid.isEmpty()) continue;
    bool dup = false;  // same name on several access points: list once
    for (int j = 0; j < i; j++) if (WiFi.SSID(j) == ssid) { dup = true; break; }
    if (dup) continue;
    if (!first) json += ',';
    first = false;
    json += "{\"ssid\":\"" + jsonEscape(ssid) + "\",\"rssi\":" + String(WiFi.RSSI(i)) +
            ",\"open\":" + (WiFi.encryptionType(i) == WIFI_AUTH_OPEN ? "true" : "false") + "}";
  }
  json += "]}";
  server.send(200, "application/json", json);
}

void handleConnect() {
  String ssid = server.arg("ssid");
  if (ssid.isEmpty()) { server.send(400, "text/plain", "missing ssid"); return; }
  server.send(200, "application/json", "{\"ok\":true}");
  startAttempt(ssid, server.arg("pass"), true);
}

void handleStatus() {
  const char* s = "idle";
  if (attempt == Attempt::Running) s = "connecting";
  else if (attempt == Attempt::Ok) s = "connected";
  else if (attempt == Attempt::Failed) s = "failed";
  server.send(200, "application/json", String("{\"state\":\"") + s + "\"}");
}

void handleRoot() {
  server.sendHeader("Cache-Control", "no-store");
  server.send_P(200, "text/html", SETUP_PAGE);
}

// Phones probe a known URL to detect a "sign in" page (Android /generate_204,
// Apple /hotspot-detect.html, Windows /connecttest.txt). Answering every
// unknown request with a redirect to our page makes the phone open it itself.
void handleAnything() {
  server.sendHeader("Location", "http://192.168.4.1/", true);
  server.send(302, "text/plain", "");
}

void startPortal() {
  WiFi.mode(WIFI_AP_STA);
  WiFi.softAP(apName.c_str());  // open network: the QR code just joins it
  delay(100);
  dns.setErrorReplyCode(DNSReplyCode::NoError);
  dns.start(53, "*", WiFi.softAPIP());
  server.on("/", HTTP_GET, handleRoot);
  server.on("/networks", HTTP_GET, handleNetworks);
  server.on("/connect", HTTP_POST, handleConnect);
  server.on("/status", HTTP_GET, handleStatus);
  server.onNotFound(handleAnything);
  server.begin();
  apOn = true;
  WiFi.scanNetworks(true);  // async: first list ready in ~2 s
  scanChecked = false;
}

void stopPortal() {
  server.stop();
  dns.stop();
  WiFi.softAPdisconnect(true);
  WiFi.mode(WIFI_STA);
  apOn = false;
  apOffAt = 0;
}

// Blocking scan + join of the best remembered network. Used at power-up only.
bool joinKnownNow() {
  if (saved.count == 0) return false;
  int found = WiFi.scanNetworks();
  int k = bestKnownInScan(found);
  WiFi.scanDelete();
  if (k < 0) return false;
  startAttempt(saved.ssid[k], saved.pass[k], false);
  while (WiFi.status() != WL_CONNECTED && millis() - attemptStart < kConnectTimeoutMs) delay(100);
  if (WiFi.status() == WL_CONNECTED) { onConnected(); return true; }
  attempt = Attempt::None;
  return false;
}

}  // namespace

void begin(const char* setupSsid, bool forceSetup) {
  apName = setupSsid;
  loadSaved();
  WiFi.persistent(false);  // we keep our own list in NVS
  WiFi.setAutoReconnect(true);
  WiFi.mode(WIFI_STA);
  current = State::Connecting;
  if (forceSetup || !joinKnownNow()) startSetupMode();
}

void startSetupMode() {
  current = State::SetupMode;
  attempt = Attempt::None;
  lastRescan = millis();
  if (!apOn) startPortal();
}

State state() { return current; }

bool justConnected() {
  bool r = newConnection;
  newConnection = false;
  return r;
}

void loop() {
  uint32_t now = millis();

  if (apOn) {
    dns.processNextRequest();
    server.handleClient();
    if (apOffAt && (int32_t)(now - apOffAt) >= 0) stopPortal();
  }

  // Finish a join attempt.
  if (attempt == Attempt::Running) {
    if (WiFi.status() == WL_CONNECTED) {
      onConnected();
    } else if (now - attemptStart > kConnectTimeoutMs) {
      attempt = attemptFromPage ? Attempt::Failed : Attempt::None;
      WiFi.disconnect(false, false);
    }
    return;
  }

  switch (current) {
    case State::Connected:
      if (WiFi.status() == WL_CONNECTED) {
        lostSince = 0;
      } else {
        // Auto-reconnect is on; only fall back to the hotspot after a while.
        if (!lostSince) lostSince = now;
        if (now - lostSince > kLostBeforeSetupMs) startSetupMode();
      }
      break;

    case State::Connecting:
      break;

    case State::SetupMode: {
      if (pageScanRequested && WiFi.scanComplete() != WIFI_SCAN_RUNNING) {
        pageScanRequested = false;
        WiFi.scanDelete();
        WiFi.scanNetworks(true);
        scanChecked = false;
        lastRescan = now;
        break;
      }
      // A remembered network may come back (router rebooted, back from holiday).
      // Don't scan while someone is on the setup page: it briefly drops the hotspot.
      int16_t n = WiFi.scanComplete();
      if (n >= 0 && !scanChecked && saved.count && WiFi.softAPgetStationNum() == 0) {
        scanChecked = true;
        int k = bestKnownInScan(n);
        if (k >= 0) { startAttempt(saved.ssid[k], saved.pass[k], false); break; }
      }
      if (now - lastRescan > kRescanEveryMs && WiFi.softAPgetStationNum() == 0 &&
          n != WIFI_SCAN_RUNNING) {
        WiFi.scanDelete();
        WiFi.scanNetworks(true);
        scanChecked = false;
        lastRescan = now;
      }
      break;
    }
  }
}

}  // namespace WifiSetup
