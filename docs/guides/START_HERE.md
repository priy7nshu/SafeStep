# SafeStep — Phase 1: get the glasses talking to the phone

You are here: **hardware wired ✔, Android Studio installed ✔**.
This folder gets you to the next milestone: **the phone commandeers the two motors over Bluetooth**.

Phase 1 = BLE firmware + app shell + all vibration patterns. Nothing else.
Camera + AI come in Phase 2, navigation in Phase 3.

---

## Part A — Flash the new firmware (15 minutes)

1. **Install the Bluetooth library in Arduino IDE**
   - Open Arduino IDE → *Sketch → Include Library → Manage Libraries…*
   - Search for **NimBLE** → install **NimBLE-Arduino** (by h2zero).
   - Do **not** use the old "ESP32 BLE Arduino" library.

2. **Open the sketch**
   - `firmware/SafeStep_BLE/SafeStep_BLE.ino`
   - Keep the folder name `SafeStep_BLE` — Arduino requires the folder name to match the file name.

3. **Board settings**
   - Board: **ESP32 Dev Module**
   - Upload speed: 921600 (or 115200 if it fails)
   - Port: the COM port that appears when you plug the ESP32 in.

4. **Upload.** You should see in the Serial Monitor (115200 baud):

   ```
   ==========================================
    SafeStep BLE controller starting...
   ==========================================
   [ble] advertising as "SafeStep"
   [ble] waiting for the phone app to connect...
   ```

   Both motors buzz once for 0.2 s right after reset — that is the self-test.

5. **Nothing to change in the code.** The Wi-Fi name and password from the old sketch are gone; the ESP32 no longer needs Wi-Fi at all.

> There is no Wi-Fi in this firmware. Wi-Fi and Bluetooth share the ESP32's radio and Wi-Fi adds latency, so the whole link is BLE now, as the spec requires.

---

## Part B — Quick test without the app (5 minutes, optional)

1. Install **nRF Connect for Mobile** from the Play Store.
2. Scan → connect to **SafeStep**.
3. Open the service `6E400001-…`, tap the characteristic `6E400002-…` → *Write* (UTF-8) and send:

   ```
   CMD:G:1:1000
   ```

   Both motors buzz once for 0.8 s.

   Try `CMD:D:2:2000` (rapid), `CMD:L:3:1000` (left only), `CMD:R:4:1000` (right only).

4. Watch the `6E400003-…` characteristic: it notifies `HB:<ms>` every 500 ms, plus `ACK:` after each command. That heartbeat is how the app knows the glasses are alive.

---

## Part C — Build and run the app (20 minutes)

1. In Android Studio: **File → Open** → choose the `android/SafeStep` folder → *Trust Project*.
2. Wait for *Gradle sync* to finish (first time downloads Gradle, a few minutes).
   - If it asks to use a local Gradle distribution or to generate the Gradle wrapper, accept the default it offers and sync again.
3. Plug the Motorola in with USB debugging on: **Settings → About phone → tap Build number 7× → Developer options → USB debugging**.
4. The phone should appear in the device dropdown at the top. Press **Run ▶**.

What you should see:

- A big dark screen with **Connect glasses**.
- Tap it → allow Bluetooth → status turns to *Glasses connected. SafeStep is ready.* and it is spoken aloud.
- The test buttons fire each pattern on the real motors, so you can check both motors and every rhythm.
- Switch the glasses off while connected → the app says *Glasses disconnected* and the glasses play the 2-groups-of-2 fault buzz once they have been disconnected for 5 s.

If the phone cannot find the glasses, check that the ESP32 is powered, the Serial Monitor says "advertising", and Bluetooth + Location are on.

---

## What the code sends (the contract for Phase 2)

Phone → glasses, one ASCII line per command:

```
CMD:<code>:<sequence>:<ttl_ms>\n
```

| code | meaning | motors | pattern | priority |
|------|---------|--------|---------|----------|
| `D`  | danger | both | rapid 80 ms pulses ~1 s | 1 (highest) |
| `X`  | red light | both | 3 × 400 ms | 2 |
| `S`  | stop | both | 3 × 150 ms | 3 |
| `U`  | uncertain | alternating | L/R 250 ms each | 4 |
| `LH` | hazard on the left | left | 3 × 100 ms | 5 |
| `RH` | hazard on the right | right | 3 × 100 ms | 5 |
| `L`  | navigation turn left | left | 2 × 400 ms (send ttl 1400) | 6 |
| `R`  | navigation turn right | right | 2 × 400 ms (send ttl 1400) | 6 |
| `G`  | walk signal / GO | both | 1 × 800 ms | 7 (lowest) |

Rules the firmware enforces (you do not have to handle these in the app):

- **Priority:** a higher-priority command cancels the running pattern instantly. Danger always wins over navigation.
- **TTL:** if the pattern has not finished within `ttl_ms`, the motors stop. A stale command can never keep buzzing.
- **Non-blocking:** new commands are handled during a pattern — the old sketch's `delay()` problem is gone.
- **Link loss:** motors off immediately; after 5 s disconnected the fault pattern repeats every 5 s.
- **Self-test:** boot buzz + `BOOT:OK`.
- **Heartbeat:** `HB:<ms>` every 500 ms; the app declares the glasses lost after 2.5 s of silence.

Glasses → phone: `HB:<ms>`, `ACK:<code>:<seq>`, `BOOT:OK`, `HELLO:SafeStep`, `FAULT:<reason>`, and `PONG` in reply to `PING`.

---

## Where Phase 2 plugs in

`SafeStepBle.send(code, ttlMs)` is the only interface the rest of the app needs.
In Phase 2 the camera + TFLite detector calls `send("D", 2000)` / `send("LH", 1000)` and so on through the rule engine, and `MainActivity` starts a foreground service so it keeps running with the screen off.

Nothing in Phase 1 decides *when* to buzz — that is deliberate. The safety rule engine (strict GO gating) is a Phase 2 job and it only ever talks to the glasses through `send()`.
