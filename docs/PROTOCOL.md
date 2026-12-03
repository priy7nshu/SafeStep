# Bluetooth protocol and buzz codes

Everything between the phone and the glasses is short plain-text messages over
Bluetooth Low Energy. There is no JSON, no encryption and no pairing secret: the
glasses only accept a command while a phone is connected, and they stop buzzing
the moment the link drops.

## Service and characteristics

The glasses use the standard **Nordic UART Service (NUS)**, so almost any BLE
tool can drive them:

| Role | UUID | Direction |
|---|---|---|
| Service | `6E400001-B5A3-F393-E0A9-E50E24DCCA9E` | — |
| RX (phone writes here) | `6E400002-B5A3-F393-E0A9-E50E24DCCA9E` | phone → ESP32 |
| TX (glasses notify here) | `6E400003-B5A3-F393-E0A9-E50E24DCCA9E` | ESP32 → phone |

The glasses advertise as **`SafeStep`**. The phone subscribes to TX notifications
(CCCD `00002902-…`) and writes to RX with write-with-response.

## Messages the phone sends

```
CMD:<code>:<seq>:<ttl_ms>\n
```

- `<code>` — one of the codes in the table below (`D`, `V`, `W`, `G`, `X`, `L`…).
- `<seq>` — a counter, 0–65535, wrapping. The glasses echo it in the ACK; the app
  uses it to match a write to its acknowledgement.
- `<ttl_ms>` — how long this command may keep buzzing, in milliseconds.
  The firmware clamps it: **minimum 200 ms, maximum 5000 ms**. A stale command
  can therefore never keep a motor running.
- The line ends with `\n`. The firmware reads the RX value each loop and handles
  every complete line in it.

Two extra messages:

```
PING
```

The glasses answer `PONG`. Used to check the link without buzzing anything.

## Messages the glasses send

| Message | Meaning |
|---|---|
| `HELLO:SafeStep` | Sent once when a phone connects |
| `CAP:2` | Capability: this firmware knows the full pattern set (each hazard has its own rhythm). Absent on older firmware. |
| `ACK:<code>:<seq>` | The command was accepted and is playing |
| `BOOT:OK` | Sent after the power-on self-test |
| `HB:<ms>` | Heartbeat every **500 ms** while connected (`<ms>` is the ESP32's uptime) |
| `FAULT:<text>` | The glasses hit a problem; the app shows it in the status line |

## How the firmware decides what to play

1. **Priority.** Every code has a priority, 1 = most important. If a pattern is
   already playing and the new command has a *lower* priority (a bigger number),
   it is ignored. Equal priority restarts the pattern, which is what makes a
   repeated danger warning keep buzzing. A finished pattern leaves the motors
   free for the next command.
2. **TTL.** A pattern stops at the end of its own steps, or when its TTL runs
   out, whichever comes first. TTL is clamped to 200–5000 ms.
3. **Non-blocking.** Patterns are a state machine stepped from `loop()`, with no
   `delay()`. A new command is handled immediately, not after the old pattern
   finishes.
4. **Fail-safe on disconnect.** The link drops → motors off at once. If a phone
   has connected at least once before, the glasses buzz the "not connected"
   pattern after 5 s and repeat every 5 s until a phone returns. If no phone has
   ever connected, they stay silent (so they do not buzz in a drawer).
5. **Boot.** Both motors buzz once for 200 ms, then `BOOT:OK` and advertising.

## The buzz codes

Each kind of hazard has its **own rhythm**, so the wearer can tell what is ahead
by feel alone. "both" means both motors together; the others are left or right
only.

Priority 1 — hazards ahead:

| Code | Meaning | Motors | Rhythm |
|---|---|---|---|
| `D` | Danger (generic, highest) | both | 6 × 80 ms on / 80 ms off (rapid) |
| `V` | Vehicle ahead | both | 5 fast double taps (110 on / 90 off) |
| `W` | Wall ahead | both | 2 long presses (600 on / 250 off) |
| `S` | Stairs / step ahead | both | 4 quick taps (140 on / 90 off) |
| `H` | Pothole / hole ahead | both | tap, then a long hold (200 / 120 / 750) |
| `O` | Plain obstacle ahead | both | 3 medium pulses (320 on / 160 off) |

Priority 2 — softer or uncertain:

| Code | Meaning | Motors | Rhythm |
|---|---|---|---|
| `P` | Person ahead | both | 3 quick taps then one long press |
| `A` | Animal ahead | alternating | left / right / left / right, equal taps |
| `C` | Soft caution, about 2 m ahead | both | one quiet double tap (130 / 160 / 130) |
| `Q` | "The AI is not sure" | both | 2 taps, then left, then right — no direction claimed |
| `X` | Red or yellow light | both | 3 × 400 ms pulses |

Priority 3:

| Code | Meaning | Motors | Rhythm |
|---|---|---|---|
| `K` | Phone battery low | both | 4 slow long pulses (400 on / 400 off) |
| `G` | Green light, safe to cross | both | 1 long pulse (800 ms) |

Priority 5–12 — navigation (FootPilot):

| Code | Meaning | Motors | Rhythm |
|---|---|---|---|
| `S` | Stop | both | 3 × 150 ms |
| `U` | Uncertain / recalculating lead-in | alternating | left / right / left / right |
| `Y` | Route recalculating | both | 3 short pulses with big gaps |
| `Z` | Destination reached | both | long, short, long |
| `N` | Navigation started | both | 2 long pulses |
| `LH` | Hazard on the left | left | 3 fast pulses |
| `RH` | Hazard on the right | right | 3 fast pulses |
| `L` | Turn left | left | 2 long pulses |
| `R` | Turn right | right | 2 long pulses |
| `AL` | Left turn coming up | left | 1 short pulse |
| `AR` | Right turn coming up | right | 1 short pulse |

Local patterns (not sent by the phone):

| Code | Meaning | Motors | Rhythm |
|---|---|---|---|
| `FAULT` | Glasses not connected | both | 2 groups of 2 short pulses, repeats every 5 s |
| `BOOT` | Power-on self-test | both | one 200 ms buzz |

## The app's fallbacks for old firmware

Old glasses only know the single `D` danger pattern, so sending them `G` or `V`
would be silence. `GlassesService.safetyBuzz()` handles this:

- No `CAP:2` → the glasses are treated as old.
- A code the old firmware does not know is sent as `D` instead, so the wearer
  still feels *something*.
- `C` (soft caution) is **dropped** instead, because a full danger buzz at two
  metres would be worse than silence.
- `Q` (uncertain) is sent as `U`, which old firmware does know.

## Known issues in the code as it stands

- **`S` is used twice.** `CMDS[]` has both `{"S", P_STAIRS, …, prio 1}` and
  `{"S", P_STOP, …, prio 5}`. The first match wins, so the navigation "stop"
  code can never play; the wearer gets the stairs rhythm. Pick one: rename the
  stop code (for example `T`), or rename stairs (for example `ST`), and update the
  app and the table above. `GlassesService.NEW_PATTERNS` also needs checking
  after the change.
- **`ACK` is sent after `startPattern()`**, so an ignored low-priority command
  still gets an ACK. The app does not rely on that today, but do not build logic
  on "ACK means it played".
- **Heartbeat timeout is 2.5 s on the phone** (`HEARTBEAT_TIMEOUT_MS` in
  `SafeStepBle.kt`) while the glasses send a heartbeat every 500 ms. It is
  generous on purpose: a few dropped notifications must not look like a
  disconnected headset.
