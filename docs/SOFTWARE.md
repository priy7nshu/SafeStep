# Software

The app is one Android module, written in Kotlin, with no dependencies beyond
CameraX, TensorFlow Lite and AndroidX. Everything the wearer needs is in
`android/SafeStep/app/src/main/java/com/safestep/app/`.

## The screen (`MainActivity.kt`)

Three soft tabs:

- **Home** — the big Connect card, the essential switches, and the shortcuts to
  the other tabs. On first open the whole screen is blurred and only Connect can
  be pressed, so the wearer does not have to understand anything before the
  glasses work.
- **SafeStep** — the live camera view, what the camera sees right now, and the
  "what should speak" switches (vehicles, people, animals, obstacles, lights).
- **FootPilot** — a map you tap to choose a walking destination.

Other things on this screen:

- **Talk to me (voice)** and **Buzz my glasses** — the two test buttons.
- **Phone battery warning** — turn the low-battery buzz on or off.
- **Open without looking** — tells the wearer to enable the volume-button
  shortcut (see `KeyTriggerService`).
- A small dialog for the optional Google AI key, with a link to where to get one.
  The key is stored only on this phone, in `Prefs`.

## The warning brain (`SafetyBrain.kt`, ~1400 lines)

The heart of the app. It takes each camera frame, runs the on-phone model, and
decides whether to speak, buzz, both or nothing.

**The four spoken categories are the whole contract:**

| What it sees | Spoken |
|---|---|
| any vehicle (car, bus, truck, bike, motorcycle) | "Car" |
| anything else (person, pole, chair, dog, wall…) | "Obstacle" |
| pedestrian light green | "Green light. Cross." |
| red, flashing red, or a car's red/yellow | "Red light. Stop." |

**The numbers that matter** (top of the file):

| Constant | Value | Meaning |
|---|---|---|
| `ALERT` | 0.5 m | hard alert distance: anything closer buzzes now |
| `PERSON_ALERT` | 1.0 m | people get more room than objects |
| `CAUTION_METRES` | 1.3 m | soft first stage ("C" quiet double tap) |
| `PERSON_SOFT` | 1.6 m | soft stage for a person |
| `AI_GATE` | 0.80 | minimum confidence before a label is believed |
| `MIN_WARN_SCORE` | 0.45 | combined score needed to warn |
| `UNCERTAIN_FLOOR` | 0.30 | below this, stay silent |
| `CAMERA_HEIGHT` | 1.30 m | phone height at the chest, used for distance |
| `VERTICAL_HALF_FOV` | 0.43 | half the camera's vertical field of view, radians |
| `WALL_FLAT_MIN` | 0.62 | how flat a shape must be to read as a wall |
| `WALL_VERY_FLAT` | 0.85 | clearly a wall |
| `SMOOTH_STEP` | 7 | frames of smoothing on distances |
| `LIGHT_WINDOW_MS` | 4500 | the light must be seen this long before it counts |
| `LIGHT_VOTE_FLOOR` | 0.55 | per-frame vote needed for the light |
| `LIGHT_VOTES_NEEDED` | 3 | agreeing frames before a light decision |
| `LIGHT_GO_CONFIDENCE` | 0.85 | green needs this much confidence |
| `LIGHT_STOP_CONFIDENCE` | 0.75 | red needs this much |
| `CALIBRATION` | 0.45 | distance correction factor |
| `SIDE_ALERT` | 0.8 | side warnings are shorter range |
| `MAX_PITCH` | 0.95 | ignore wildly tilted frames |

**The rules that must not be broken when you change this file:**

1. **Never green on anything but a pedestrian light.** A green lamp for cars
   is not "cross". `CloudEye` keeps `pedestrianLight` and `vehicleLight`
   separate for exactly this reason.
2. **Green needs `LIGHT_VOTES_NEEDED` agreeing frames above
   `LIGHT_VOTES_FLOOR`**, and a final confidence of `LIGHT_GO_CONFIDENCE`
   (0.85). One bright frame is not a crossing.
3. **Red, yellow and flashing always win.** If the vote says red, the app says
   "Red light. Stop." even while green votes are arriving.
4. **Uncertain means quiet, not guessing.** Below `UNCERTAIN_FLOOR` it says
   nothing rather than something wrong.
5. **Voice is not repeated too fast.** `SafetyBrain` tracks the last time each
   phrase was said and keeps a gap (the stop phrase has a ~5 s gap) so the
   wearer is not talked over.
6. **Off means off.** `Prefs.SAFESTEP_ON` silences speech and buzzes at once;
   separate switches silence voice and vibration separately.

## Camera (`CameraSafetyService.kt`, `ObstacleDetector.kt`, `DetectionOverlay.kt`)

- `CameraSafetyService` is a `LifecycleService` with a CameraX `ImageAnalysis`
  pipeline. Android only lets a camera foreground service start while the app is
  on screen, so the user starts it once from the SafeStep tab; it then keeps
  looking while the screen is off or another app is open.
- `ObstacleDetector` wraps the TensorFlow Lite object detector,
  `assets/efficientdet_lite0.tflite` (~4 MB, runs on the phone, no internet).
  The model file must not be compressed in the APK — see `noCompress += "tflite"`
  in `app/build.gradle.kts`.
- `DetectionOverlay` draws the boxes on the preview, with colours cached so the
  preview does not allocate on every frame.

## The optional internet eye (`CloudEye.kt`)

Off by default. Only works when the wearer has pasted their own Google AI Studio
key. It sends **one downscaled JPEG** of a frame to Google's Generative Language
API and reads back a tiny block of JSON: what it is, which side, how close, and
the two light signals (pedestrian and vehicle) separately.

If there is no key, no internet, or a slow answer, the app carries on with the
on-phone model alone. Nothing else is ever uploaded.

## Talking to the glasses (`SafeStepBle.kt`, `GlassesService.kt`)

- `SafeStepBle` is a plain BLE GATT client: scan (20 s timeout), connect,
  discover services, subscribe to TX, write commands to RX, reconnect up to 5
  times, and a 1-second watchdog that calls the link stale after
  `HEARTBEAT_TIMEOUT_MS` (2.5 s) with no heartbeat.
- `GlassesService` is the glue everything else talks to. It owns `Prefs`,
  `Voice`, `FootPilot` and `SafeStepBle`, and every sound or buzz passes
  through it so the switches are honoured in one place:
  - `safetyBuzz(code, ttl)` — camera warnings. Checks SafeStep on, glasses
    connected, vibration on, then falls back for old firmware.
  - `safetySay(text, urgent)` — camera speech.
  - `testPattern(code, ttl)` — the test button, bypasses the switches on purpose.
  - `speak()` — only while a session is active and the glasses are connected.

## Walking navigation (`FootPilot.kt` + `assets/map.html`)

- The map is a WebView with a bundled Leaflet (`assets/leaflet/`) and
  OpenStreetMap tiles. Tapping the map gives a destination; the page talks back
  through a JavaScript interface.
- Search and reverse-lookup use **Nominatim**; the walking route comes from the
  public **OSRM** foot router. No account and no API key.
- As agreed:
  - straight ahead → no vibration;
  - a turn coming up (under ~40 m) → one short buzz on that side, plus voice;
  - turn now (under ~12 m) → long buzzes on that side, plus voice;
  - off route → recalculating pattern and voice;
  - arrived → long-short-long on both, plus voice.

## Everything else

| File | Job |
|---|---|
| `Prefs.kt` | Every switch and the destination, in `SharedPreferences("safestep")` |
| `Voice.kt` | Android TextToSpeech; `say(text, urgent)` |
| `PhoneAlert.kt` | Phone battery warning buzz (`K`) |
| `KeyTriggerService.kt` | Accessibility service: Volume Up + Volume Down together opens the app, for a wearer who cannot see the icon |
| `BootReceiver.kt` | Starts the service again after a reboot |

## What leaves the phone

No accounts, no analytics, no ads and no SafeStep server. But be honest with
anyone using it — a few things do go over the internet:

| When | What is sent | Where |
|---|---|---|
| Map open | map tile requests (the area you are looking at) | OpenStreetMap tile servers |
| Search a place | the typed place name | Nominatim (OpenStreetMap) |
| Start navigation | walking start and end coordinates | OSRM public router |
| "Where am I" | your approximate coordinates | Nominatim reverse lookup |
| Internet eye **on** + key set | one downscaled JPEG | Google Generative Language API |
| Glasses | short buzz commands | Bluetooth to your own glasses only |

The camera itself is only ever read by the app, and frames are processed on the
phone. Say this plainly if the project is shown in public.

## Permissions (`AndroidManifest.xml`)

Camera, fine/coarse location, background location, Bluetooth connect, internet,
network state, vibrate, foreground service (camera, location, connected device),
notifications and receive-boot-completed, plus the accessibility service entry
for the volume-button shortcut.

## Known gaps in the software

- **No unit tests.** Everything was checked by building and by running the app on
  a phone by hand. The logic in `SafetyBrain` is the part that most deserves
  tests.
- **Distances are estimates.** They come from the bounding box height, the
  camera height and a calibration factor; real errors are a metre or more at
  range. Field-testing matters more than tuning constants in a chair.
- **The on-phone model knows 80 everyday objects,** not traffic lights. Traffic
  lights come from the optional cloud eye (and a small on-phone colour pass).
  That is why the light logic is so conservative.
- **`assets/map.html` needs internet** for tiles and routing.
- **Old firmware fallback** is handled, but there is no version negotiation
  beyond `CAP:`.
