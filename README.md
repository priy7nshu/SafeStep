<div align="center">

<img src="docs/screenshots/home.jpg" alt="SafeStep home screen: master switch, glasses card, say-a-command button and language choice" width="220" />

# SafeStep

**Protecting two-wheeler riders and pedestrians.**

One small pair of glasses. Two buzz patterns you learn in a minute.
A road you can read by touch, and a turn you can feel before the corner.

<p>
<a href="#the-phone-app"><img src="docs/badges/android.png" alt="Android 8.0 or newer" height="26" /></a>
<a href="#the-web-app"><img src="docs/badges/web.png" alt="Web: Chrome or Edge" height="26" /></a>
<a href="docs/HARDWARE.md"><img src="docs/badges/hardware.png" alt="Hardware: ESP32" height="26" /></a>
<a href="#footpilot-turn-left-by-touch"><img src="docs/badges/footpilot.png" alt="FootPilot: turn by touch" height="26" /></a>
<a href="#deploy-the-web-app"><img src="docs/badges/vercel.png" alt="Deploy: Vercel" height="26" /></a>
<a href="#privacy-and-safety-of-this-repository"><img src="docs/badges/signin.png" alt="Sign-in: none" height="26" /></a>
</p>

<sub><b>Android 8.0+</b> · <b>Chrome / Edge</b> · <b>ESP32 glasses</b> · English · हिन्दी · বাংলা · <b>No account, ever</b></sub>

<sub>Every picture on this page is a file in this repository. The page opens with no internet.</sub>

</div>

---

<p align="center">
<a href="#footpilot-turn-left-by-touch"><b>FootPilot</b></a> ·
<a href="#safestep-what-is-on-the-road"><b>SafeStep</b></a> ·
<a href="#what-is-new-on-the-exhibition-branch"><b>What is new</b></a> ·
<a href="#the-web-app"><b>Web app</b></a> ·
<a href="#the-phone-app"><b>Phone app</b></a> ·
<a href="#the-glasses"><b>Glasses</b></a> ·
<a href="#a-note-on-real-world-safety"><b>Safety</b></a>
</p>

<details>
<summary><b>Contents</b></summary>

1. [How it works](#how-it-works)
2. [A product for every road user](#a-product-for-every-road-user)
3. [The two core features](#the-two-core-features)
4. [What is new on the exhibition branch](#what-is-new-on-the-exhibition-branch)
5. [FootPilot: turn left, by touch](#footpilot-turn-left-by-touch)
6. [SafeStep: what is on the road](#safestep-what-is-on-the-road)
7. [Who it is for](#who-it-is-for)
8. [An advanced helper for blind and low-vision users](#an-advanced-helper-for-blind-and-low-vision-users)
9. [Two halves, plus a browser](#two-halves-plus-a-browser)
10. [The web app](#the-web-app)
11. [The phone app](#the-phone-app)
12. [The glasses](#the-glasses)
13. [Build an APK by hand](#build-an-apk-by-hand-no-android-studio)
14. [Map of the repository](#map-of-the-repository)
15. [Privacy and safety of this repository](#privacy-and-safety-of-this-repository)
16. [A note on real-world safety](#a-note-on-real-world-safety)

</details>

---

## How it works

<table>
<tr>
<td align="center" width="30%">
<b>1. The phone sees</b><br />
<sub>Camera and on-phone AI find vehicles, people, animals, walls and lights.</sub>
</td>
<td align="center" width="5%"><h3>→</h3></td>
<td align="center" width="30%">
<b>2. The app decides</b><br />
<sub>One short Bluetooth line, like <code>CMD:L:7:900</code>, for the thing it found.</sub>
</td>
<td align="center" width="5%"><h3>→</h3></td>
<td align="center" width="30%">
<b>3. The glasses buzz</b><br />
<sub>Left motor, right motor or both. One pattern for each meaning.</sub>
</td>
</tr>
</table>

<table>
<tr>
<td align="center"><h3>2</h3><sub>core features</sub></td>
<td align="center"><h3>3</h3><sub>languages</sub></td>
<td align="center"><h3>0</h3><sub>accounts</sub></td>
<td align="center"><h3>1</h3><sub>APK to install</sub></td>
</tr>
</table>

## A product for every road user

A rider and a walker share the same small space, and the two sides often do not
see each other. A helmet blocks the side view and some of the sound. A cycle or an
electric scooter can be almost silent. A turn at a junction is the one second when
nobody knows who is where.

SafeStep is built for that second. It gives the person on the move two things by
touch alone: **what is on the road**, and **which way the route turns next**. No
screen to watch, no voice in the ear all the time, no account, no sign-in. It runs
on an Android phone and in a browser, and it drives a small pair of glasses with
two vibration motors.

It is not only a helper for one group. A walker on the way to work, a rider at a
junction, a student in a new city and a blind person all get the same buzz, and
each one can use it in daily life.

---

## The two core features

| Feature | What it does | What you feel |
|---|---|---|
| **SafeStep** | Reads the camera. Finds vehicles, people, animals and walls. Warns before you meet them. | A rhythm for each hazard: *vehicle, stop*; *person, give way* |
| **FootPilot** | Finds a route to the place you set, follows it, and watches every corner. | Left motor for a left turn, right motor for a right turn, a different rhythm before the turn and at the turn |

Both work together. SafeStep keeps the way clear; FootPilot keeps the way correct.
The same glasses carry both.

---

## What is new on the exhibition branch

> **Where these changes live.** The `Branch_For_Exhibition` branch has the newer
> work. It is **not merged into `main` yet**. This list is in the README on `main`
> so the work is visible before the merge.

| New work | What the user gets |
|---|---|
| **The ears stay open** | The microphone opens once and stays open at the next launch. A wake lock keeps it alive with the screen off. The app restarts the recogniser by itself after a result, a silence or an error. |
| **It never hears itself** | While the app talks, it stops its own listening. The ears open again when the words end. Its own voice cannot become a command. |
| **One command, many words** | Each phrase matches many forms: *"where am I"*, *"where are we"*, *"my location"*; *"safe step off"*, *"switch off safestep"*, *"disable safety"*. Partial words and five candidates make a misheard word still match. |
| **A silence that always works** | *"Stop"* or *"quiet"* closes the room at once, even after an earlier stop or while paused. *"Start"*, *"wake up"* or *"listen again"* brings the ears back. There is no button to find. |
| **Sharper turns** | FootPilot gives one short pulse on the turn side at about **20 m**, a longer pulse at about **10 m**, and two long pulses at the corner. The spoken turn keeps the same three steps. |
| **A hint when you face the wrong way** | Near a corner, if the phone points away from the route, the app buzzes that side and says *"Turn left to stay on the route."* On a long straight it says *"Go straight for 200 metres."* |
| **A missed turn is not a loop** | Walk past the corner and the app moves to the next step: *"Missed the turn. Next, turn right."* It no longer asks for the same corner for ever. |
| **Fewer false words** | Furniture is named only when the user asks. The *"help"* command is gone, so the app never guesses a command. The cloud AI check is off until the user turns it on. |
| **One menu for every switch** | A dock button opens SafeStep on/off, camera, voice warnings, read aloud, navigation voice and navigation buzz in one tap. |
| **No crash on launch** | The dock menu is found at start, and the missing import is fixed. `dist/SafeStep-debug.apk` is rebuilt with these changes. |

These new phrases are on the branch:

| Say | It does |
|---|---|
| "Stop" / "quiet" | silence the app, but keep the ears open for "start" |
| "Start" / "wake up" / "listen again" | open the ears again after a silence |
| "Read aloud on" / "read aloud off" | switch the spoken names of what the camera sees |
| "Navigate to the market" | find the place and set it as the destination |
| "Turn safe step off" / "enable safety mode" | the same on/off switch, in the user's own words |

Merge the branch into `main` to use these changes in the app. Till then, `main`
keeps the older voice code, so a few of the lines above do not answer yet.

---

## FootPilot: turn left, by touch

This is the part that makes the phone optional to hold.

| Step | What you do |
|---|---|
| **1. Set the place** | Search a place, tap the map, or say *"take me to the market"*. |
| **2. Put the phone away** | Pocket, bag or mount. The screen is not needed. |
| **3. Move, and feel the turns** | The motors tell you what is coming and when to do it. |

FootPilot knows the route, the next corner and the distance to it. It sends that
information to the **left** motor for a left turn and to the **right** motor for a
right turn, with a different rhythm for each stage. You do not need to look at the
phone, and you do not need to count the metres yourself.

### What the left motor says

The right motor does the exact same thing, on the other side.

| When a left turn is ahead | Left motor does | You feel |
|---|---|---|
| 40 m to 16 m before the corner | **one short pulse** | *a left turn is coming up* |
| again at about 10 m | **one short pulse**, said again | *left, get ready* |
| under 12 m, at the corner | **two long pulses** | *turn left now, this moment* |
| you walked past it | both motors, route recalculating | *you missed it, a new way is found* |

So the pattern before the turn is **one short pulse** and the pattern at the turn is
**two long pulses**. One is a warning, two is an order. The same side is used both
times, so there is no doubt about which way to go.

If a person or a vehicle is on your left or your right while you move, that motor
gives **three fast pulses** instead: a hazard on that side, not a turn.

### One trip, start to finish

| Moment | What you feel | What is said |
|---|---|---|
| Navigation starts | both motors, two long pulses | "Navigation started" |
| A turn is 40 m away | one short pulse on that side | "Turn left in 30 metres" |
| The turn is about 10 m away | one short pulse on that side again | "Turn left in 10 metres" |
| At the corner | two long pulses on that side | "Turn left now" |
| You stay still, not sure | one short pulse on that side, every 5 s | "Still here. Turn left after 20 metres" |
| You step off the route | both motors, three short pulses | "You are off the route. Finding a new way" |
| You reach the place | both motors, long, short, long | "You have arrived" |

### Why this helps a rider

A rider at a junction needs the eyes on the road, both hands on the bar and the
attention on the traffic. A phone on the bar asks for a look, and a look at a screen
is a moment without a look at the road.

FootPilot asks for no look. The rider sets the destination before the ride, keeps the
phone in a pocket, and gets one short pulse for *a turn is coming* and two long
pulses for *turn now*. The turn is made at the right corner, with the eyes still on
the road. The spoken words are there too, for anyone who prefers them.

> **Honest limit.** The route today is a **walking** route (the OSRM foot profile).
> A rider can use the buzz as a prompt, but must follow the road and its rules, not
> the footpath line on the map.

### Set it once, keep the phone anywhere

- The route is made when you set the place, and it is rebuilt if you leave it.
- The screen is not needed while you move. A pocket or a bag is fine.
- Keep the phone safe, charged and with you. That is the only rule.
- The buzz stops the moment the glasses lose the link, so nothing runs on its own.

---

## SafeStep: what is on the road

The wearer does not look at a screen and does not listen to a voice all day. A small
pair of glasses buzzes against the temples, and each hazard has its **own rhythm**,
so the road can be read by feel alone.

| What is ahead | Both motors do | You feel |
|---|---|---|
| A car, a motorcycle or a bicycle | 5 fast double taps | *vehicle, stop* |
| A wall | 2 long presses | *wall, slow down* |
| A person | 3 quick taps, then one long | *person, give way* |
| Stairs | 4 quick taps | *step* |
| Red or yellow light | 3 long pulses | *do not cross* |
| Green light (high confidence only) | 1 long pulse | *green, cross* |

Two-wheelers count as vehicles in both apps: the camera model puts bicycles and
motorcycles in the same class as cars and buses, so they give the same warning.

| Protection on the walking side | How it helps on a shared road |
|---|---|
| **A warning by touch** | The user does not need to look up or take out a phone. A rider seen late is still a rider there is time to avoid. |
| **Who is ahead** | Person, vehicle, animal and wall each have a different rhythm. The user knows if the shape is a rider on a scooter or someone on foot. |
| **A walking route, not a driving route** | FootPilot uses OpenStreetMap footpaths, so the route keeps the walker off fast roads where riders pass close. |
| **Spoken turns and a left/right buzz** | The walker keeps the line of the footpath and does not step into the road to check the way. |
| **A rule for red lights** | Red, yellow or flashing is never called safe. The user is never sent across a junction on a guess. |

Green is announced only after several agreeing frames at about 85% confidence.

> **What this project does not do.** It does not brake a bike, it does not warn a
> rider from the other side, and it does not replace a helmet, a light or a mirror.
> A rider still has to slow down at a junction and look.

---

## Who it is for

| User | Daily use |
|---|---|
| **A rider on a two-wheeler** | Set the place, put the phone away, feel the turn before the corner and at the corner. |
| **A pedestrian** | Warnings on the way to work, to school, or home after dark. |
| **A cyclist** | The same turn buzz on a cycle path, with both hands on the bar. |
| **A delivery worker** | The last 100 m to a door, a gate or a block, with the phone in a pocket. |
| **A visitor in a new city** | Places searched by name, in English, Hindi or Bangla. |
| **A blind or low-vision person** | An advanced helper: the road and the route by touch alone. See below. |

No account, no subscription and no sign-in. The app needs an Android phone; the web
version needs Chrome or Edge and a secure page.

---

## An advanced helper for blind and low-vision users

**This is an additional feature, not the main attraction.** SafeStep was made to be
useful to every road user first. For a blind or low-vision person the same hardware
becomes an advanced helper, because the output is already touch and speech, and no
part of it needs the eyes.

| What the helper adds | Why it matters |
|---|---|
| The road ahead, by rhythm | *Vehicle*, *person*, *wall* and *stairs* each feel different. A white cane finds what is low and near; the buzz finds what is far and moving. |
| The route, by left and right | One short pulse for the turn that is coming, two long pulses for the turn now. The corner is not counted by hand. |
| Words on request | *"Where am I"*, *"What is in front of me"*, *"Where should I go"* — spoken, in three languages. |
| A quiet stop | *"Safe step off"* silences the warnings in one step, with no second question. |

It is designed to be used **with** a white cane or a guide dog, never instead of one.
Misses are acceptable; a false "green light, cross" is not.

---

## Two halves, plus a browser

| Part | Folder | What it does |
|---|---|---|
| **Glasses** (hardware + firmware) | [`firmware/`](firmware/) | ESP32 + two motors. Short text commands over Bluetooth. No Wi-Fi, no camera. |
| **Phone app** | [`android/`](android/) | Kotlin app. Camera + on-phone AI, voice, FootPilot, settings. |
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
> EfficientDet, so distances are rough. The browser sends the turn buzz when the next
> corner changes, not on the 40 m / 10 m / now steps that the phone uses. Web Bluetooth
> needs Chrome or Edge; on Android Chrome it needs a secure page.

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
free Google key, folded away under *Advanced setup* so the user never meets it.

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
├─ report/
│  ├─ SafeStep-README.pptx      ← the deck: 14 slides, fade and push
│  └─ SafeStep-README.pdf       ← the same report on 8 A4 pages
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
│  ├─ badges/                   ← the badge images, made locally
│  └─ guides/                   ← the original setup notes
├─ firmware/SafeStep_BLE/       ← the whole ESP32 controller (one file)
└─ android/SafeStep/            ← the Kotlin app
```

Start with `docs/SOFTWARE.md` to change behaviour, `docs/PROTOCOL.md` to change what
the motors do, and `web/js/` to change the browser version.

The branch `Branch_For_Exhibition` holds the newer app work listed above.

### Send the report as a zip

Every image is a local file, so nothing needs the internet. Keep this folder
together when you make the zip:

| Keep | Why |
|---|---|
| `README.md` | the report itself |
| `docs/screenshots/` | the four app screens |
| `docs/badges/` | the six badges under the title |
| `report/` | the deck and the PDF |
| `docs/` and `firmware/` | the pages and files the README links to |

Open `README.md` in the **VS Code Markdown preview**, in GitHub, or in any Markdown
viewer. Do not open it as a plain text file, or you will see the raw text.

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

This is a student project, not a certified mobility aid. For a blind or low-vision
user it should be used alongside a white cane or a guide dog, never instead of one. It
does not make a road safe for a rider or a walker, and no buzz pattern is a substitute
for a rider slowing down.

The one rule the code takes seriously: **never say or buzz "safe to cross" on a red,
yellow or flashing light.** Misses are acceptable; a false "green light, cross" is not.

If you change the warning logic, keep that rule. If you ride a two-wheeler, slow down
near a crossing and a footpath, and give a pedestrian time to stop.

---

<div align="center">

<sub><b>SafeStep</b> · built for a school exhibition · worn by a person, not a demo</sub>

<sub><a href="#safestep">Back to top ↑</a></sub>

</div>
