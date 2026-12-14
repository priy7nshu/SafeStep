<div align="center">

<img src="docs/screenshots/home.jpg" alt="SafeStep web app home screen: master switch, glasses card, say-a-command button and language choice" width="260" />

# SafeStep

**A walking assistant for blind and low-vision people.**
Two vibration motors on a pair of glasses. One camera in a pocket. No looking, no listening required.

[![Android](https://img.shields.io/badge/Android-8.0%2B-3E8B5C?logo=android&logoColor=white)](#the-phone-app)
[![Web](https://img.shields.io/badge/Web-Chrome%20%2F%20Edge-2F7D4F?logo=googlechrome&logoColor=white)](#the-web-app)
[![Hardware](https://img.shields.io/badge/Hardware-ESP32-7B57E8?logo=espressif&logoColor=white)](docs/HARDWARE.md)
[![Vercel ready](https://img.shields.io/badge/Deploy-Vercel-000000?logo=vercel&logoColor=white)](#deploy-the-web-app)
[![No account](https://img.shields.io/badge/Sign--in-none-E09B2B)](#privacy-and-safety-of-this-repository)
[![Never says green](https://img.shields.io/badge/Rule-never%20says%20%E2%80%9Ccross%E2%80%9D%20on%20red-C8322C)](#a-note-on-real-world-safety)

</div>

---

## Why it feels different

The wearer does not look at a screen and does not listen to a voice all day. A small
pair of glasses buzzes against the temples, and each hazard has its **own rhythm**,
so the road can be read by feel alone.

| What is ahead | Both motors do | You feel |
|---|---|---|
| A car | 5 fast double taps | *car, stop* |
| A wall | 2 long presses | *wall, slow down* |
| A person | 3 quick taps, then one long | *person, give way* |
| Stairs | 4 quick taps | *step* |
| Red or yellow light | 3 long pulses | *do not cross* |
| Green light (high confidence only) | 1 long pulse | *green, cross* |

Green is announced only after several agreeing frames at about 85% confidence. A red,
yellow or flashing light is **never** called safe. That is the one failure this project
refuses to make.

---

## Two halves, plus a browser

| Part | Folder | What it does |
|---|---|---|
| **Glasses** (hardware + firmware) | [`firmware/`](firmware/) | ESP32 + two motors. Short text commands over Bluetooth. No Wi-Fi, no camera. |
| **Phone app** | [`android/`](android/) | Kotlin app. Camera + on-phone AI, voice, walking navigation, settings. |
| **Web app** | [`web/`](web/) | The same four screens in a browser. Camera warnings, spoken places, FootPilot, Web Bluetooth glasses. |

They talk over Bluetooth Low Energy with the standard Nordic UART Service, so any
phone **or laptop** can drive the glasses. The message format and the full buzz table
are in [`docs/PROTOCOL.md`](docs/PROTOCOL.md).

---

## The web app

<table>
<tr>
<td align="center"><img src="docs/screenshots/home.jpg" alt="Home: master switch, connect glasses, voice commands, language" width="200" /><br /><sub><b>Home</b></sub></td>
<td align="center"><img src="docs/screenshots/camera.jpg" alt="SafeStep camera screen with detection boxes" width="200" /><br /><sub><b>SafeStep camera</b></sub></td>
<td align="center"><img src="docs/screenshots/footpilot.jpg" alt="FootPilot map with search and destination card" width="200" /><br /><sub><b>FootPilot</b></sub></td>
<td align="center"><img src="docs/screenshots/settings.jpg" alt="Settings with Gemini key, language and switches" width="200" /><br /><sub><b>Settings</b></sub></td>
</tr>
</table>

The browser version is a full second front end: same palette, same round cards,
same four tabs, same spoken words.

| Works in the browser | How |
|---|---|
| Talk to it | Web Speech API. English, Hindi and Bangla, one switch for screen + voice + microphone. |
| Read the road | `getUserMedia` camera + **TensorFlow.js COCO-SSD** on the device. Green / amber / red boxes with rough metres. |
| Buzz the glasses | **Web Bluetooth**, same `CMD:<code>:<seq>:<ttl>` lines as the phone. |
| Walk somewhere | Leaflet + OpenStreetMap, Nominatim search, **OSRM walking route**, spoken turns, left/right buzz. |
| Ask in your own words | Optional Gemini. Server key in Vercel, or your own key saved only in this browser. |

> **Weekend-honest limits.** The browser cannot read traffic-light colours: it says so
> on screen and never claims a crossing is safe. The model is COCO-SSD, not the phone's
> EfficientDet, so distances are rough. Web Bluetooth needs Chrome or Edge; on Android
> Chrome it needs a secure page. That is all written into the UI, not hidden.

### Run it locally

```bash
cd web
python3 -m http.server 4173
# open http://127.0.0.1:4173
```

No build step, no bundler, no dependencies. Files are plain HTML, CSS and ES modules.

### Deploy the web app

```bash
# one time
npm i -g vercel

# from the repository root
vercel            # preview
vercel --prod     # live
```

`vercel.json` is already set: the site is served from `web/`, and `api/assistant.js`
becomes a serverless function. Nothing to configure.

### Environment variables

Copy [`.env.example`](.env.example) to `.env.local` for local work, or paste the same
names into **Vercel → Settings → Environment Variables**. Real values are gitignored;
only the example file is tracked.

| Name | Where | What it does |
|---|---|---|
| `GEMINI_API_KEY` | server | Lets `api/assistant.js` understand free-form sentences. Never sent to the browser. |
| `GEMINI_MODEL` | server | Defaults to `gemini-2.0-flash`. |
| `SAFESTEP_DEBUG` | server | Reserved for function logs. |

Without a key the app still works: every fixed phrase ("where am I", "start walking",
"take me to the market", "help") is matched locally. The key only adds free speech.

---

## The phone app

1. Open the `android/` folder in **Android Studio**.
2. Let Gradle sync, then *Run* on a phone with Android 8.0 or newer.
3. Grant camera, location, Bluetooth and microphone permissions (asked once, together).
4. Switch the glasses on, then tap **Connect glasses**.

**No API key, no account and no sign-in are needed.** Vehicles, people, animals, walls
and FootPilot all run on the phone. Only reading traffic-light colours uses an optional
free Google key, folded away under *Advanced setup* so the wearer never meets it.

### Talking to it

| Say | It does |
|---|---|
| "Where am I" | the street and area from OpenStreetMap, and the GPS accuracy |
| "What is in front of me" | every object the camera sees, with rough metres |
| "Where should I go" | the chosen place, how far, the next turn |
| "Start walking" / "Stop walking" | FootPilot on and off |
| "Take me to the market" | finds the place and sets it as the destination |
| "Camera on" / "Camera off" | the camera on the road |
| "Flashlight on" / "Flashlight off" | the phone torch |
| "Battery" | the phone battery, spoken |
| "Safe step off" / "Safe step on" | silence or warning, in one step, with no second question |
| "Connect the glasses" | looks for the glasses again |
| "Help" | the whole list again |

Those are all the phrases it listens for; nothing else is guessed at.

---

## The glasses

You need: ESP32 Dev Module, two vibration motors, two 2N2222 transistors, two 1k
resistors, two 10k resistors, two 1N4007 diodes. Wiring, the reason for each part and
mounting are in [`docs/HARDWARE.md`](docs/HARDWARE.md).

1. Arduino IDE → *Tools → Manage Libraries* → install **NimBLE-Arduino** (h2zero).
2. Open `firmware/SafeStep_BLE/SafeStep_BLE.ino`.
3. Board: **ESP32 Dev Module**. Upload.
4. Serial Monitor at 115200 baud: `[ble] advertising as "SafeStep"`, and both motors
   buzz once at power-up.

---

## Build an APK by hand (no Android Studio)

```bash
./apk-secrets/build-apk.sh
```

JDK 21 and Gradle 8.9 are what the shipped APK was built with. Or, directly:

```bash
cd android/SafeStep
JAVA_HOME=/path/to/jdk-21 ./gradlew assembleDebug
JAVA_HOME=/path/to/jdk-21 ./gradlew assembleRelease
```

`-Pmini=true` builds a smaller release (arm64 only, code stripped).

---

## Map of the repository

```
SafeStep/
├─ README.md                    ← you are here
├─ AGENTS.md                    ← build, signing and accessibility rules
├─ apk-secrets/                 ← tracked toolchain + shared signing key
├─ api/
│  └─ assistant.js              ← optional Gemini proxy for the web app
├─ web/                         ← the browser app: no build step
│  ├─ index.html
│  ├─ styles.css
│  └─ js/                       ← app, ble, buzz, i18n, map, store, vision, voice
├─ vercel.json                  ← static site from web/ + serverless api/
├─ .env.example                 ← environment variable names (no values)
├─ .nvmrc                       ← Node 20
├─ dist/
│  └─ SafeStep-debug.apk        ← ready-to-install app
├─ docs/
│  ├─ HARDWARE.md               ← parts, wiring, mounting, flashing
│  ├─ SOFTWARE.md               ← every app file, what it does, the numbers
│  ├─ PROTOCOL.md               ← Bluetooth messages and the buzz-code table
│  ├─ CONTINUE_HERE.md          ← honest status + what to build next
│  ├─ PUBLISH_TO_GITHUB.md      ← how to host this privately and add a friend
│  ├─ screenshots/              ← the four screens in this README
│  └─ guides/                   ← the original setup notes
├─ firmware/SafeStep_BLE/       ← the whole ESP32 controller (one file)
└─ android/SafeStep/            ← the Kotlin app
```

Start with `docs/SOFTWARE.md` to change behaviour, `docs/PROTOCOL.md` to change what
the motors do, and `web/js/` to change the browser version.

---

## Privacy and safety of this repository

This repository is meant to be shared with **one trusted person**, not published
publicly. That is why:

- **The signing key is included, on purpose.** The repository is private, and
  `apk-secrets/safestep-release.jks` with its `keystore.properties` signs both debug and
  release builds, so an APK built on any desktop installs over the one on the phone.
  Do not reuse this key for a public Play Store release.
- **There are no API keys in git.** The web app reads `GEMINI_API_KEY` from the
  environment; a key typed into Settings stays in that browser's `localStorage`.
  `.env`, `.env.*` and `.vercel/` are gitignored, and only `.env.example` with empty
  values is tracked.
- **There is no personal information.** No names, emails, phone numbers, home addresses
  or screenshots of anybody's phone.
- **One ready-to-install APK is included**: [`dist/SafeStep-debug.apk`](dist/SafeStep-debug.apk).
- **The app has no accounts and no server of its own.** Camera frames are processed on
  the device. The optional cloud check sends a single downscaled JPEG to Google only
  when the user turned it on with their own key.

Please keep the repository **private** on GitHub and add your friend as a collaborator
([steps](docs/PUBLISH_TO_GITHUB.md)). There is no open-source licence on this code, so
by default all rights are reserved by the project owner.

---

## A note on real-world safety

This is a student project, not a certified mobility aid. It should be used alongside a
white cane or a guide dog, never instead of one. The one rule the code takes seriously:
**never say or buzz "safe to cross" on a red, yellow or flashing light.** Misses are
acceptable; a false "green light, cross" is not.

If you change the warning logic, keep that rule.

<div align="center"><sub>Built for a school exhibition. Worn by a person, not a demo.</sub></div>
