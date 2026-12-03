/*
 * ============================================================
 *  SafeStep — ESP32 BLE Vibration Controller  (Phase 1)
 * ============================================================
 *  Replaces the old Wi-Fi/HTTP sketch. Same wiring:
 *
 *    GPIO 26  -> 1k -> 2N2222 base   (LEFT motor, 10k pull-down)
 *    GPIO 27  -> 1k -> 2N2222 base   (RIGHT motor, 10k pull-down)
 *    GND common, motors + to 3.3V/5V, 1N4007 across each motor
 *
 *  What this sketch does
 *  ---------------------
 *  1. Advertises as a BLE device named "SafeStep".
 *  2. Uses the Nordic UART Service (NUS) so any phone app can talk to it:
 *       Service  6E400001-B5A3-F393-E0A9-E50E24DCCA9E
 *       RX (write, phone -> ESP32)  6E400002-B5A3-F393-E0A9-E50E24DCCA9E
 *       TX (notify, ESP32 -> phone) 6E400003-B5A3-F393-E0A9-E50E24DCCA9E
 *  3. Plays vibration patterns with a NON-BLOCKING state machine
 *     (no delay()), so a new command is handled instantly.
 *  4. Honors command priority, so DANGER always preempts navigation.
 *  5. Honors per-command TTL (a stale command can never keep buzzing).
 *  6. Sends a heartbeat "HB:<ms>" every 500 ms while connected.
 *  7. Fail-safe: if the link drops, motors go off; after 5 s of being
 *     disconnected it plays the "glasses not connected" fault pattern.
 *  8. Boot self-test: both motors buzz once, then "BOOT:OK" is sent.
 *
 *  Wiring the phone side
 *  ---------------------
 *  Install the NimBLE-Arduino library (Library Manager -> search
 *  "NimBLE" by h2zero). Board: "ESP32 Dev Module".
 *
 *  Protocol from the phone:   CMD:<code>:<seq>:<ttl_ms>\n
 *    e.g.  CMD:D:42:2000
 *  ESP32 answers on TX:       ACK:<code>:<seq>   /   BOOT:OK   /   HB:<ms>
 *  Extra:  PING  ->  PONG
 *
 *  Codes (priority 1 = highest)
 *    Each kind of thing has its OWN rhythm, so the wearer can tell what is
 *    ahead by feel alone:
 *    V    vehicle ahead, both, 5 fast double taps          prio 1
 *    W    wall ahead, both, 2 long presses                 prio 1
 *    S    stairs / step, both, 4 quick taps                prio 1
 *    H    pothole / hole, both, tap then a long hold        prio 1
 *    O    plain obstacle, both, 3 medium pulses            prio 1
 *    P    person ahead, both, 3 quick then 1 long          prio 2
 *    A    animal, left/right alternating, 4 taps           prio 2
 *    C    soft caution, about two metres ahead, one quiet
 *         double tap                                      prio 2
 *    Q    the AI is not sure: two taps, then left, then right
 *         (no direction is claimed)                        prio 2
 *    D    danger, both motors, rapid pulses                prio 1
 *    X    red or yellow light, both, 3 medium pulses    prio 2
 *    K    phone battery low, both, 4 slow long pulses   prio 3
 *    G    green / safe to cross, both, 1 long pulse     prio 3
 *    S    stop, both, 3 short pulses                    prio 5
 *    U    uncertain, alternating left/right             prio 6
 *    Y    route recalculating, both, 3 short + gaps     prio 7
 *    Z    destination reached, both, long-short-long    prio 8
 *    N    navigation started, both, 2 long pulses       prio 9
 *    LH   hazard on the left, left, 3 fast pulses       prio 10
 *    RH   hazard on the right, right, 3 fast pulses     prio 10
 *    L    navigation turn left, left, 2 long pulses     prio 11
 *    R    navigation turn right, right, 2 long pulses   prio 11
 *    AL   left turn coming up, left, 1 short pulse      prio 12
 *    AR   right turn coming up, right, 1 short pulse    prio 12
 * ============================================================
 */

#include <NimBLEDevice.h>

// ---------- Motor pins (do not change: wiring is fixed) ----------
static const uint8_t LEFT_MOTOR_PIN  = 26;
static const uint8_t RIGHT_MOTOR_PIN = 27;

// ---------- BLE UUIDs (Nordic UART Service) ----------
static const char* DEVICE_NAME  = "SafeStep";
static const char* SERVICE_UUID = "6E400001-B5A3-F393-E0A9-E50E24DCCA9E";
static const char* TX_UUID      = "6E400003-B5A3-F393-E0A9-E50E24DCCA9E"; // ESP32 -> phone
static const char* RX_UUID      = "6E400002-B5A3-F393-E0A9-E50E24DCCA9E"; // phone -> ESP32

// ------------------------------------------------------------
//  Pattern engine
// ------------------------------------------------------------
struct Step {
  uint8_t  left;   // 1 = left motor on
  uint8_t  right;  // 1 = right motor on
  uint16_t ms;     // how long this step lasts
};

// Danger: rapid 80 ms pulses for ~1 s
static const Step P_DANGER[] = {
  {1,1,80}, {0,0,80}, {1,1,80}, {0,0,80}, {1,1,80}, {0,0,80},
  {1,1,80}, {0,0,80}, {1,1,80}, {0,0,80}, {1,1,80}, {0,0,80}
};

// Something about two metres ahead: one quiet double tap on both.
// This is the soft first stage; the full patterns above take over at
// half a metre.
static const Step P_CAUTION[] = {
  {1,1,130}, {0,0,160}, {1,1,130}
};

// The AI is not sure what it is looking at: two short taps, then left, then
// right. Deliberately unlike every hazard rhythm: no direction is claimed.
static const Step P_UNSURE[] = {
  {1,1,100}, {0,0,100}, {1,1,100}, {0,0,150},
  {1,0,200}, {0,0,100}, {0,1,200}
};

// Vehicle ahead: 5 fast double taps on both
static const Step P_VEHICLE[] = {
  {1,1,110}, {0,0,90}, {1,1,110}, {0,0,90}, {1,1,110}, {0,0,90},
  {1,1,110}, {0,0,90}, {1,1,110}
};

// Wall ahead: 2 long presses on both
static const Step P_WALL[] = {
  {1,1,600}, {0,0,250}, {1,1,600}
};

// Stairs ahead: 4 quick taps on both
static const Step P_STAIRS[] = {
  {1,1,140}, {0,0,90}, {1,1,140}, {0,0,90},
  {1,1,140}, {0,0,90}, {1,1,140}
};

// Pothole ahead: a tap and then a long hold (feels like a hole)
static const Step P_POTHOLE[] = {
  {1,1,200}, {0,0,120}, {1,1,750}
};

// Plain obstacle ahead: 3 medium pulses on both
static const Step P_OBSTACLE[] = {
  {1,1,320}, {0,0,160}, {1,1,320}, {0,0,160}, {1,1,320}
};

// Person ahead: 3 quick taps then one long press on both
static const Step P_PERSON[] = {
  {1,1,150}, {0,0,120}, {1,1,150}, {0,0,120},
  {1,1,150}, {0,0,120}, {1,1,600}
};

// Animal ahead: left / right / left / right, equal taps
static const Step P_ANIMAL[] = {
  {1,0,200}, {0,0,120}, {0,1,200}, {0,0,120},
  {1,0,200}, {0,0,120}, {0,1,200}
};

// Red light: 3 x 400 ms
static const Step P_RED[] = {
  {1,1,400}, {0,0,200}, {1,1,400}, {0,0,200}, {1,1,400}, {0,0,200}
};

// Stop: 3 x 150 ms
static const Step P_STOP[] = {
  {1,1,150}, {0,0,150}, {1,1,150}, {0,0,150}, {1,1,150}, {0,0,150}
};

// Uncertain: alternating left / right
static const Step P_UNCERTAIN[] = {
  {1,0,250}, {0,1,250}, {1,0,250}, {0,1,250}
};

// Turn left: 2 long pulses on the left
static const Step P_LEFT[] = {
  {1,0,400}, {0,0,200}, {1,0,400}
};

// Turn right: 2 long pulses on the right
static const Step P_RIGHT[] = {
  {0,1,400}, {0,0,200}, {0,1,400}
};

// GO / walk signal: one long pulse on both
static const Step P_GO[] = {
  {1,1,800}
};

// Hazard left: 3 fast pulses on the left
static const Step P_HAZ_LEFT[] = {
  {1,0,100}, {0,0,100}, {1,0,100}, {0,0,100}, {1,0,100}
};

// Hazard right: 3 fast pulses on the right
static const Step P_HAZ_RIGHT[] = {
  {0,1,100}, {0,0,100}, {0,1,100}, {0,0,100}, {0,1,100}
};

// Navigation started: 2 long pulses on both
static const Step P_NAV_START[] = {
  {1,1,350}, {0,0,200}, {1,1,350}
};

// Destination reached: long, short, long
static const Step P_ARRIVED[] = {
  {1,1,500}, {0,0,150}, {1,1,150}, {0,0,150}, {1,1,500}
};

// Route recalculating: 3 short pulses with gaps
static const Step P_RECALC[] = {
  {1,1,120}, {0,0,300}, {1,1,120}, {0,0,300}, {1,1,120}
};

// Turn coming up, left: one short pulse on the left
static const Step P_APPROACH_LEFT[] = {
  {1,0,150}
};

// Turn coming up, right: one short pulse on the right
static const Step P_APPROACH_RIGHT[] = {
  {0,1,150}
};

// Phone battery low: 4 slow long pulses on both (hard to miss, still
// clearly different from the rapid danger pattern)
static const Step P_LOW_BATTERY[] = {
  {1,1,400}, {0,0,400}, {1,1,400}, {0,0,400},
  {1,1,400}, {0,0,400}, {1,1,400}
};

// Glasses not connected: 2 groups of 2 short pulses
static const Step P_FAULT[] = {
  {1,1,150}, {0,0,150}, {1,1,150}, {0,0,350},
  {1,1,150}, {0,0,150}, {1,1,150}
};

struct CmdDef {
  const char*  code;
  const Step*  steps;
  uint8_t      count;
  uint8_t      prio;     // 1 = highest
};

static const CmdDef CMDS[] = {
  { "D",  P_DANGER,         12,  1 },
  { "V",  P_VEHICLE,         9,  1 },
  { "W",  P_WALL,            3,  1 },
  { "S",  P_STAIRS,          7,  1 },
  { "H",  P_POTHOLE,         3,  1 },
  { "O",  P_OBSTACLE,        5,  1 },
  { "P",  P_PERSON,          7,  2 },
  { "A",  P_ANIMAL,          7,  2 },
  { "C",  P_CAUTION,         3,  2 },
  { "Q",  P_UNSURE,          7,  2 },
  { "X",  P_RED,             6,  2 },
  { "K",  P_LOW_BATTERY,     7,  3 },
  { "G",  P_GO,              1,  3 },
  { "S",  P_STOP,            6,  5 },
  { "U",  P_UNCERTAIN,       4,  6 },
  { "Y",  P_RECALC,          5,  7 },
  { "Z",  P_ARRIVED,         5,  8 },
  { "N",  P_NAV_START,       3,  9 },
  { "LH", P_HAZ_LEFT,        5, 10 },
  { "RH", P_HAZ_RIGHT,       5, 10 },
  { "L",  P_LEFT,            3, 11 },
  { "R",  P_RIGHT,           3, 11 },
  { "AL", P_APPROACH_LEFT,   1, 12 },
  { "AR", P_APPROACH_RIGHT,  1, 12 },
};
static const uint8_t CMD_COUNT = sizeof(CMDS) / sizeof(CMDS[0]);

// ------------------------------------------------------------
//  Runtime state
// ------------------------------------------------------------
static const uint32_t HEARTBEAT_MS       = 500;
static const uint32_t LINK_FAULT_DELAY   = 5000;   // buzz after 5 s disconnected
static const uint32_t LINK_FAULT_REPEAT  = 5000;   // repeat every 5 s

NimBLECharacteristic* txChar = nullptr;
NimBLEService*        bleService = nullptr;
NimBLEServer*         bleServer = nullptr;

const Step* playSteps   = nullptr;
uint8_t     playCount   = 0;
uint8_t     playIndex   = 0;
uint8_t     playPrio    = 255;
uint32_t    stepStart   = 0;
uint32_t    cmdStart    = 0;
uint32_t    cmdTtl      = 0;
bool        playing     = false;

bool     wasConnected      = false;   // has a phone ever connected
bool     hasEverConnected  = false;
uint32_t lastLinkDropAt    = 0;
uint32_t lastFaultAt       = 0;
uint32_t lastHeartbeatAt   = 0;
uint32_t lastAckAt         = 0;

String lastRxValue = "";
String rxBuffer    = "";              // serial/log helper only

// ------------------------------------------------------------
//  Motor helpers
// ------------------------------------------------------------
void motorsOff() {
  digitalWrite(LEFT_MOTOR_PIN, LOW);
  digitalWrite(RIGHT_MOTOR_PIN, LOW);
}

void applyStep(const Step& s) {
  digitalWrite(LEFT_MOTOR_PIN, s.left ? HIGH : LOW);
  digitalWrite(RIGHT_MOTOR_PIN, s.right ? HIGH : LOW);
}

void stopPattern(const char* reason) {
  playing   = false;
  playSteps = nullptr;
  playCount = 0;
  playIndex = 0;
  playPrio  = 255;
  motorsOff();
  if (reason) {
    Serial.printf("[pattern] stopped (%s)\n", reason);
  }
}

// ------------------------------------------------------------
//  BLE send helpers
// ------------------------------------------------------------
void sendLine(const String& s) {
  if (txChar == nullptr) return;
  txChar->setValue((std::string)s.c_str());
  txChar->notify();
}

void sendAck(const String& code, long seq) {
  sendLine("ACK:" + code + ":" + String(seq));
}

// ------------------------------------------------------------
//  Start a pattern (respecting priority)
// ------------------------------------------------------------
void startPattern(const CmdDef& def, uint32_t ttl) {
  // Lower number = higher priority. Equal priority restarts the pattern,
  // which is what we want for repeated danger warnings.
  if (playing && def.prio > playPrio) {
    Serial.printf("[pattern] %s ignored (prio %u > %u)\n", def.code, def.prio, playPrio);
    return;
  }

  playSteps = def.steps;
  playCount = def.count;
  playIndex = 0;
  playPrio  = def.prio;
  cmdStart  = millis();
  cmdTtl    = ttl;
  playing   = true;

  applyStep(playSteps[0]);
  stepStart = millis();

  Serial.printf("[pattern] start %s (prio %u, ttl %lu ms, %u steps)\n",
                def.code, playPrio, (unsigned long)ttl, playCount);
}

// ------------------------------------------------------------
//  Pattern step machine — called every loop(), never blocks
// ------------------------------------------------------------
void servicePattern() {
  if (!playing) return;

  uint32_t now = millis();

  // TTL: a command that has expired may not keep buzzing
  if (cmdTtl > 0 && (now - cmdStart) > cmdTtl) {
    stopPattern("ttl expired");
    return;
  }

  if ((now - stepStart) < playSteps[playIndex].ms) return;

  playIndex++;
  if (playIndex >= playCount) {
    stopPattern("finished");
    return;
  }
  applyStep(playSteps[playIndex]);
  stepStart = now;
}

// ------------------------------------------------------------
//  Command parsing
// ------------------------------------------------------------
bool parseLong(const String& s, long& out) {
  if (s.length() == 0) return false;
  for (unsigned int i = 0; i < s.length(); i++) {
    if (!isDigit(s[i])) return false;
  }
  out = s.toInt();
  return true;
}

void handleCommand(String line) {
  line.trim();
  if (line.length() == 0) return;

  if (line == "PING") {
    sendLine("PONG");
    return;
  }

  if (!line.startsWith("CMD:")) {
    Serial.printf("[cmd] unknown message: %s\n", line.c_str());
    return;
  }

  // CMD:<code>:<seq>:<ttl>
  int p1 = line.indexOf(':', 4);
  if (p1 < 0) { Serial.println("[cmd] bad format"); return; }
  String code = line.substring(4, p1);
  code.trim();

  int p2 = line.indexOf(':', p1 + 1);
  String seqStr = (p2 < 0) ? line.substring(p1 + 1) : line.substring(p1 + 1, p2);
  String ttlStr = (p2 < 0) ? String("") : line.substring(p2 + 1);
  seqStr.trim();
  ttlStr.trim();

  long seq = 0;
  long ttl = 2000;
  if (!parseLong(seqStr, seq)) seq = 0;
  if (!parseLong(ttlStr, ttl) || ttl <= 0) ttl = 2000;
  if (ttl < 200)  ttl = 200;      // never shorter than one short pulse
  if (ttl > 5000) ttl = 5000;     // never longer than 5 s

  for (uint8_t i = 0; i < CMD_COUNT; i++) {
    if (code.equalsIgnoreCase(CMDS[i].code)) {
      startPattern(CMDS[i], (uint32_t)ttl);
      sendAck(code, seq);
      return;
    }
  }

  Serial.printf("[cmd] unknown code: %s\n", code.c_str());
}

// ------------------------------------------------------------
//  Loop helpers: BLE connection, heartbeat, link fault
// ------------------------------------------------------------
bool linkUp() {
  return bleServer != nullptr && bleServer->getConnectedCount() > 0;
}

void serviceHeartbeat() {
  uint32_t now = millis();
  if (now - lastHeartbeatAt < HEARTBEAT_MS) return;
  lastHeartbeatAt = now;
  if (linkUp()) {
    sendLine("HB:" + String(now));
  }
}

void serviceLink() {
  uint32_t now = millis();
  bool up = linkUp();

  if (up) {
    if (!wasConnected) {
      wasConnected = true;
      hasEverConnected = true;
      Serial.println("[ble] phone connected");
      sendLine("HELLO:SafeStep");
      // Capability 2: a separate rhythm for each kind of hazard. The app
      // falls back to the old D pattern on older firmware.
      sendLine("CAP:2");
    }
    return;
  }

  // Link is down
  if (wasConnected) {
    wasConnected = false;
    lastLinkDropAt = now;
    stopPattern("link lost");
    Serial.println("[ble] phone disconnected");
    return;
  }

  // Only buzz "not connected" if a phone has actually been paired before
  // (otherwise the glasses would buzz on the desk with no phone around).
  if (!hasEverConnected) return;

  if (lastLinkDropAt == 0) lastLinkDropAt = now;
  if ((now - lastLinkDropAt) < LINK_FAULT_DELAY) return;

  if (!playing && (now - lastFaultAt) >= LINK_FAULT_REPEAT) {
    lastFaultAt = now;
    // Bypass the priority table: this is a local fault pattern.
    playSteps = P_FAULT;
    playCount = sizeof(P_FAULT) / sizeof(P_FAULT[0]);
    playIndex = 0;
    playPrio  = 0;      // highest: nothing may preempt a fault while offline
    cmdStart  = now;
    cmdTtl    = 3000;
    playing   = true;
    applyStep(playSteps[0]);
    stepStart = now;
  }
}

// ------------------------------------------------------------
//  Setup
// ------------------------------------------------------------
void setup() {
  Serial.begin(115200);
  delay(200);

  pinMode(LEFT_MOTOR_PIN, OUTPUT);
  pinMode(RIGHT_MOTOR_PIN, OUTPUT);
  motorsOff();

  Serial.println();
  Serial.println("==========================================");
  Serial.println(" SafeStep BLE controller starting...");
  Serial.println("==========================================");

  // Boot self-test: both motors buzz once, so the wearer knows it is alive
  digitalWrite(LEFT_MOTOR_PIN, HIGH);
  digitalWrite(RIGHT_MOTOR_PIN, HIGH);
  delay(200);
  motorsOff();

  NimBLEDevice::init(DEVICE_NAME);

  bleServer = NimBLEDevice::createServer();
  bleService = bleServer->createService(SERVICE_UUID);

  txChar = bleService->createCharacteristic(TX_UUID, NIMBLE_PROPERTY::NOTIFY);
  bleService->createCharacteristic(RX_UUID, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR);

  bleService->start();

  NimBLEAdvertising* adv = NimBLEDevice::getAdvertising();
  adv->addServiceUUID(SERVICE_UUID);
  adv->setName(DEVICE_NAME);
  adv->start();

  lastHeartbeatAt = millis();
  lastLinkDropAt  = millis();

  Serial.println("[ble] advertising as \"SafeStep\"");
  Serial.println("[ble] waiting for the phone app to connect...");
}

// ------------------------------------------------------------
//  Main loop — never blocks
// ------------------------------------------------------------
void loop() {
  // 1. Read whatever the phone wrote.
  //    Polling avoids version differences in the NimBLE write callback.
  if (bleService != nullptr) {
    {
      NimBLECharacteristic* rxChar = bleService->getCharacteristic(RX_UUID);
      if (rxChar != nullptr) {
        std::string raw(rxChar->getValue().c_str());
        if (raw.length() > 0) {
          String value(raw.c_str());
          if (value != lastRxValue) {
            lastRxValue = value;
            // Handle every complete line in the payload
            int startPos = 0;
            while (startPos < (int)value.length()) {
              int nl = value.indexOf('\n', startPos);
              String line = (nl < 0) ? value.substring(startPos)
                                     : value.substring(startPos, nl);
              handleCommand(line);
              if (nl < 0) break;
              startPos = nl + 1;
            }
          }
        }
      }
    }
  }

  servicePattern();
  serviceHeartbeat();
  serviceLink();
}
