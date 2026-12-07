# SafeStep

A wearable walking assistant for blind and low-vision people.

Two small vibration motors sit on the arms of a pair of glasses. An Android phone
in the wearer's pocket watches the path ahead through its camera, and tells the
glasses what to buzz. Different rhythms mean different things, so the wearer can
feel "car coming", "wall ahead", "green light, cross" — without looking at
anything and without hearing anything.

The phone also speaks the important things out loud, and can navigate on foot.

> **Status:** working prototype, built for a school exhibition. The hardware is
> hand-wired, the app is a single Android app, and the firmware is one Arduino
> sketch. It has been built and the APK installed on a real phone, but the
> vibration distances and the light detection still need field testing. See
> [`docs/CONTINUE_HERE.md`](docs/CONTINUE_HERE.md) for what is done, what is not,
> and where to pick up.

---

## The two halves

| Part | Folder | What it does |
|---|---|---|
| **Glasses (hardware + firmware)** | [`firmware/`](firmware/) | ESP32 + two motors. Receives short text commands over Bluetooth and plays vibration patterns. No Wi-Fi, no internet, no camera. |
| **Phone (software)** | [`android/`](android/) | Android app. Camera + on-phone AI for obstacles, traffic-light detection, voice, walking navigation, settings. Talks to the glasses over Bluetooth. |

They talk over Bluetooth Low Energy using the standard Nordic UART Service, so any
phone app can drive the glasses. The full message format and the table of buzz
codes are in [`docs/PROTOCOL.md`](docs/PROTOCOL.md).

---

## What the wearer hears and feels

The app keeps exactly four spoken categories. This is deliberate: too many
phrases and the wearer stops trusting them.

| Situation | Spoken words |
|---|---|
| A car, bike or other vehicle | "Car" |
| A person, pole, wall or anything else | "Obstacle" |
| Pedestrian light is green | "Green light. Cross." |
| Red or flashing light (or a car's red/yellow) | "Red light. Stop." |

Green is only ever announced at high confidence (about 85% over several agreeing
frames). A red or yellow light is **never** called safe — that is the one failure
the project refuses to make. The full rules and numbers are in
[`docs/SOFTWARE.md`](docs/SOFTWARE.md).

---

## Quick start

### 1. The glasses

You need: ESP32 Dev Module, two vibration motors, two 2N2222 transistors, two 1k
resistors, two 10k resistors, two 1N4007 diodes. The wiring, the reason for each
part and the mounting are in [`docs/HARDWARE.md`](docs/HARDWARE.md).

1. Arduino IDE → *Tools → Manage Libraries* → install **NimBLE-Arduino** (h2zero).
2. Open `firmware/SafeStep_BLE/SafeStep_BLE.ino`.
3. Board: **ESP32 Dev Module**. Upload.
4. Open Serial Monitor at 115200 baud. You should see
   `[ble] advertising as "SafeStep"`, and both motors buzz once at power-up.

### 2. The phone app

1. Open the `android/` folder in **Android Studio** (it sets up Gradle itself).
2. Let it sync, then *Run* on a phone running Android 8.0 or newer.
3. Grant camera, location, Bluetooth and microphone permissions (they are all
   asked for once, together).
4. Turn the glasses on, then in the app tap **Connect glasses**.

That is the whole setup. **No API key, no account and no sign-in are needed.**
Vehicles, people, animals, walls and FootPilot all run on the phone. Only
reading traffic-light colours uses an optional free Google key, and adding it
is a helper's job: it is folded away under *Advanced setup* on the SafeStep
page, so the wearer never meets it.

### Talking to the app

Everything important can be done by voice while the screen is open:

| Say | It does |
|---|---|
| "Where am I" | the street and area from OpenStreetMap, and the GPS accuracy |
| "What is in front of me" | every object the camera sees, with rough metres |
| "Where should I go" | the chosen place, how far it is, and the next turn |
| "Start walking" / "Stop walking" | FootPilot on and off |
| "Take me to the market" | finds the place and sets it as the destination |
| "Camera on" / "Camera off" | the camera on the road |
| "Flashlight on" / "Flashlight off" | the phone torch |
| "Battery" | the phone battery, spoken |
| "Safe step off" / "Safe step on" | silence or warning, in one step, with one tap and no second question |
| "Connect the glasses" | looks for the glasses again |
| "Help" | the whole list again |

Those are all the phrases it listens for; nothing else is guessed at. The
same list is read out by "Help".

### 3. Build an APK by hand (no Android Studio)

From the repository root:

```bash
./apk-secrets/build-apk.sh
```

The script uses JDK 21 and Gradle 8.9, the versions the shipped APK was built
with. Full setup notes are in [`apk-secrets/README.md`](apk-secrets/README.md)
and [`AGENTS.md`](AGENTS.md).

Or, with Gradle 8.9 and JDK 21 already installed:

```bash
JAVA_HOME=/path/to/jdk-21 /path/to/gradle-8.9/bin/gradle -p android/SafeStep assembleDebug
JAVA_HOME=/path/to/jdk-21 /path/to/gradle-8.9/bin/gradle -p android/SafeStep assembleRelease
```

`-Pmini=true` builds a smaller release (arm64 only, code stripped).

---

## Map of the repository

```
safestep-repo/
├─ README.md                    ← you are here
├─ AGENTS.md                    ← build, signing and accessibility rules
├─ apk-secrets/                 ← tracked toolchain + shared signing key
├─ dist/
│  └─ SafeStep-debug.apk        ← ready-to-install app
├─ docs/
│  ├─ HARDWARE.md               ← parts, wiring, mounting, flashing
│  ├─ SOFTWARE.md               ← every app file, what it does, the numbers
│  ├─ PROTOCOL.md               ← Bluetooth messages and the buzz-code table
│  ├─ CONTINUE_HERE.md          ← honest status + what to build next
│  ├─ PUBLISH_TO_GITHUB.md      ← how to host this privately and add a friend
│  └─ guides/
│     ├─ START_HERE.md          ← the original "get the glasses talking" guide
│     └─ FootPilot_Setup.md     ← the original walking-navigation notes
├─ firmware/
│  └─ SafeStep_BLE/
│     └─ SafeStep_BLE.ino       ← the whole ESP32 controller (one file)
└─ android/
   └─ SafeStep/
      ├─ build.gradle.kts
      ├─ settings.gradle.kts
      ├─ gradle.properties
      ├─ gradle/wrapper/gradle-wrapper.properties
      └─ app/
         ├─ build.gradle.kts
         ├─ proguard-rules.pro
         └─ src/main/
            ├─ AndroidManifest.xml
            ├─ java/com/safestep/app/*.kt     ← 15 Kotlin files
            ├─ res/                            ← layouts, colours, strings
            └─ assets/                         ← TFLite model + Leaflet map
```

Start with `docs/SOFTWARE.md` if you want to change behaviour, and
`docs/PROTOCOL.md` if you want to change what the motors do.

---

## Privacy and safety of this repository

This repository is meant to be shared with **one trusted person**, not published
publicly. That is why:

- **The signing key is included, on purpose.** The repository is private, and
  `apk-secrets/safestep-release.jks` with its `keystore.properties` signs both
  debug and release builds. One shared signature means an APK built on any
  desktop installs over the one already on the phone. Do not reuse this key for
  a public Play Store release; make a fresh key for that.
- **There are no API keys.** The optional Google AI key is typed into the app by
  the person using it and stored only on that phone.
- **There is no personal information.** No names, emails, phone numbers, home
  addresses or screenshots of anybody's phone.
- **One ready-to-install APK is included**: [`dist/SafeStep-debug.apk`](dist/SafeStep-debug.apk).
  It is signed with the shared key above, so copy it to a phone and tap it
  (allow "install unknown apps" for the file manager first), and later builds
  install over it without uninstalling.
  Everything Gradle builds (`android/SafeStep/**/build/`) stays out of the
  repository.
- **The app has no accounts and no server of its own.** It stores settings on the
  phone. Camera frames are processed on the phone; the optional cloud check sends
  a single downscaled JPEG to Google only when the user has turned it on with
  their own key. Nothing is uploaded anywhere else.

Please keep the repository **private** on GitHub and add your friend as a
collaborator (steps in [`docs/PUBLISH_TO_GITHUB.md`](docs/PUBLISH_TO_GITHUB.md)).
There is no open-source licence on this code, so by default all rights are
reserved by the project owner.

---

## A note on real-world safety

This is a student project, not a certified mobility aid. It should be used
alongside a white cane or a guide dog, never instead of one. The one rule the
code takes seriously: **never say or buzz "safe to cross" on a red, yellow or
flashing light.** Misses are acceptable; a false "green light, cross" is not.

If you change the warning logic, keep that rule.
