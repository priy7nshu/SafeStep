# SafeStep — Build 5: the quiet, clear version

Build 5 takes build 4 and fixes everything you found on the phone.

What changed:

- **Nothing vibrates or speaks while disconnected.** The phone is calm until
  "Glasses connected" is heard.
- **The camera message is gone.** Allow the camera once and the live picture
  appears; before that the card says "Tap here to allow the camera".
- **FootPilot shows a real street map straight away**, opened on your position.
  No searching needed to see roads.
- **Volume Up + Volume Down and four shakes now work**, with an on-screen line
  telling you whether the Android permission is in place.
- **"Where am I?" really answers**: street or area, GPS accuracy, and the next
  turn and distance left if you are walking.
- **Traffic lights are explained in plain words**, with a "Get the free key"
  button. Vehicles, people and animals never needed a key.
- **Distance rules per hazard**: wall, steps and people at about half a metre;
  potholes and animals at about a metre; vehicles at a normal walking distance.
- **A voice switch for every kind of warning**: vehicles, people, animals,
  walls/steps/potholes, traffic lights.

---

## Part 1 — Re-flash the glasses (only if you never flashed build 2)

The firmware did not change. If the glasses already buzz once when switched on,
skip to Part 2.

1. Arduino IDE → open `firmware/SafeStep_BLE/SafeStep_BLE.ino`.
2. Tools → Board → **ESP32 Dev Module**, Port → **COM3**.
3. Press the **→ Upload** arrow.
4. Wait for **"Hash of data verified"** and **"Hard resetting via RTS pin"**.

---

## Part 2 — Install the app

Copy `SafeStep_v5_Clear_debug.apk` to the phone and tap it. Allow "install
unknown apps" for the Files app when asked, then **Install**. See
`INSTALL_THE_APP.md` for the slow version with every step.

To build it yourself: open `SafeStep_v5_Clear.zip` (or `android/SafeStep`) in
Android Studio, wait for Gradle sync, plug the phone in, press ▶.

---

## Part 3 — First open

The screen opens **blurred**, with one big Connect card.

1. Glasses on → both motors buzz once.
2. **CONNECT GLASSES** → allow Nearby devices, Location, "Allow all the time",
   Notifications, Camera.
3. You hear **"Glasses connected. SafeStep is ready."**

**Before connecting, the app does not speak and does not vibrate at all.** That
includes camera detections: the camera can still watch and show its picture, but
no warning is played until the glasses are connected.

### Opening it without looking

Home tab → **OPEN WITHOUT LOOKING**:

- **Volume Up + Volume Down** — needs the Accessibility permission once. The
  line above the button tells you the truth: "Ready…" or "Not active yet…".
  Tap **Open Accessibility settings**, find SafeStep, turn it on.
- **Shake the phone four times** — on by default, no permission.
- If the app is already open, the volume combo connects the glasses, or says
  where you are when already connected.

---

## Part 4 — The three tabs

### Home

Glasses, Connect/Disconnect, and the main switches:

- Talk to me (voice) — everything on or off at once
- Buzz my glasses
- Voice warnings for danger
- Phone battery warning

Plus the two opening shortcuts and the Accessibility link.

### SafeStep — the camera

- A live picture of the road, with **LIVE** in the corner.
- A chip at the bottom: **🚗 Vehicle**, **⚠️ Obstacle**, or "Nothing in the way".
- **Watch the road** — camera on/off. Off means off.
- **Traffic lights and potholes (needs internet)** — the optional Google AI.
- **WHAT SHOULD SPEAK** — one switch for vehicles, people, animals,
  walls/steps/potholes, and traffic lights.

The camera keeps watching when the app is closed or the screen is locked. It
cannot restart by itself after a phone reboot (Android forbids that) — open the
app once.

### FootPilot — the map

- A normal OpenStreetMap street map that opens **on your position**, so roads
  are visible immediately. The round **◎** button re-centres on you.
- Tap anywhere, or type in the search box.
- **START WALKING** draws the route and starts the buzz guidance.
- **🎤 Say it instead** for a spoken place name.
- **Where am I?** — street/area, accuracy, next turn and distance left.
- Switches: say the directions, buzz at turns, tell me the distance left.

No Google Maps key exists. Nothing to sign up for, no card.

---

## Part 5 — What it says, and from how far

**On the phone, no internet:**

| What it sees | Distance | What happens |
|---|---|---|
| Vehicle in your path | from ~8 m | danger buzz + "Vehicle ahead. Slow down." |
| Vehicle in your path | ~3 m | danger buzz + "Vehicle close. Stop." |
| Vehicle passing on one side | ~6 m | short buzz on that side, no words |
| Person directly in front | ~0.5 m | danger buzz + "Obstacle close. Stop." |
| Animal in your path | ~1 m | danger buzz + "Obstacle ahead. Slow down." |

**With the free Google key and internet on:**

| What it sees | Distance | What happens |
|---|---|---|
| Wall | ~0.5 m | danger buzz + "Obstacle close. Stop." |
| Steps | ~0.5 m | danger buzz + "Obstacle close. Stop." |
| Pothole | ~1 m | danger buzz + "Obstacle ahead. Slow down." |
| Red light | — | danger buzz + "Red light. Do not cross." |
| Yellow light | — | exactly the same as red (your choice) |
| Green light, only when sure | — | one long buzz + "Green light. It is safe to cross." |
| Light visible but unclear | — | left-right buzz + "Traffic light not clear" |

The distances on the on-phone camera are estimates from how large the object
looks. They are set to the limits you asked for; if a wall warns too late or a
car too early, tell me and the numbers can be moved.

**Never spoken:** animal names, people, "I see a…". The voice only warns.

### The silence rule

While the road is clear it says nothing. If you stand in front of something
unsafe for more than five seconds and then start moving, it escalates: danger
buzz, the phone vibrates, and "Stop. Do not move. The danger is still ahead."

### Every warning has its own voice switch

Under **WHAT SHOULD SPEAK**: Vehicles, People, Animals, Walls/steps/potholes,
Traffic lights. Turning one off stops that voice only; the buzz still happens.
The master switch on Home silences everything.

---

## Part 6 — The free key (only for lights, potholes, walls and steps)

Vehicles, people and animals work with **no key and no internet**.

For the rest, SafeStep needs a free key from Google. It costs nothing, there is
no card, and it is optional.

1. SafeStep tab → **How do I get the free key?** → **Get the free key**.
2. Sign in with any Google account.
3. Tap **Create API key**.
4. Copy the long text.
5. Paste it in the box → **Save key**.
6. The lights start within a minute; the camera card tells you if the key is not
   accepted.

If you never add it, the app still sees vehicles, people and animals — only the
light colours and ground hazards stay off.

---

## Part 7 — Desk test (10 minutes)

1. Car photo on the laptop screen → "Vehicle close. Stop."
2. Red circle (key saved) → red-light buzz.
3. Hand over the lens → silence.
4. Traffic-light voice off, repeat 2 → buzz, no words.
5. Map: streets visible without searching; tap a place → route drawn → Start.
6. **Where am I?** → street name spoken.
7. Chair in front of you: stop, wait 5 s, step forward → "Stop. Do not move."
8. Disconnect the glasses and point at the car photo → total silence (correct).

---

## Honest limits

- The camera must point forward; it cannot see through a pocket.
- Bright sun, rain on the lens and night reduce what it can see.
- Lights, potholes, walls and steps need internet and the free key; vehicles,
  people and animals do not.
- The map needs internet for tiles, search and the route. The turn-by-turn
  buzzing then works from GPS alone.
- Object distance is estimated from the picture, not measured. Half a metre is
  very close for a chest camera; a person may fill the frame before the warning
  fires.
- Accuracy of the small on-phone model is good, not perfect. Tell me what it
  misses or over-warns about.
- It is an assistant, never a replacement for a cane, a dog, or your own care at
  a crossing.
