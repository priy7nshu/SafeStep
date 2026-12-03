# Continue here

An honest handover: what works, what does not, and the best next steps. Read this
before changing anything.

## What is actually done

- **Hardware:** the glasses are wired and working — ESP32, two motors, two
  transistors, base resistors, pull-downs and flyback diodes. The boot self-test
  buzzes both motors.
- **Firmware:** `SafeStep_BLE.ino` is complete and non-blocking. It advertises as
  `SafeStep` over NUS, parses `CMD:code:seq:ttl`, respects priority and TTL,
  sends heartbeats, goes silent on disconnect, and plays the "not connected"
  pattern if a phone was paired before.
- **App:** builds, installs and runs. The three tabs, connect flow, settings,
  voice, camera foreground service, on-phone object detection, the optional cloud
  eye, walking navigation over OpenStreetMap/OSRM, the volume-button shortcut
  and the phone-battery warning all exist in the code.
- **One APK** was built, signed and installed on a real phone.

## What is not done

- **No real-world testing yet.** The distances, the light detection, the
  vibration strength and the rhythm learnability were never measured on a person
  walking outdoors. This is the biggest gap by far.
- **No unit tests.**
- **The firmware was never compiled here.** It is plain Arduino code for NimBLE
  and should compile, but build it once in the Arduino IDE before trusting it.
- **The glasses and the phone were never exercised together by an automated test.**
- **The `S` code bug.** `CMDS[]` has two `S` entries (stairs at prio 1, stop at
  prio 5), so the navigation "stop" buzz can never play. See
  `PROTOCOL.md#known-issues`.
- **No version negotiation** beyond the `CAP:2` flag.
- **No charging or power management on the glasses** beyond a switch and a cell.

## The best next steps, in order

1. **Run the field tests.** Walking drill, four-word test, traffic-light test,
   battery/heat test, blindfolded-with-helper walk. The printable sheet in the
   project (a data-collection sheet, A4, fill by hand) is the right tool; do not
   tune constants from a chair before it.
2. **Fix the `S` code collision** in `CMDS[]`, and update
   `GlassesService.NEW_PATTERNS` and the code table in `PROTOCOL.md` to match.
3. **Add unit tests for `SafetyBrain`.** The green/red gating deserves
   deterministic tests: a single green frame must not cross, a red frame must
   always stop, low confidence must be silent. These are pure functions over
   votes and scores, so they are testable without a camera.
4. **Make the light logic pluggable** so a second source (the cloud eye vs the
   on-phone colour pass) can be tested separately.
5. **Log a session safely.** For debugging, the app could keep the last few
   decisions in memory (not on disk) and show them on the SafeStep tab. Do not
   add a log that records images or locations to storage.
6. **Comfort pass on the glasses:** wire routing behind the ear, a smaller
   case, and a battery that lasts a full day.

## How to work on it

- Firmware: Arduino IDE, board **ESP32 Dev Module**, library **NimBLE-Arduino**.
- App: Android Studio (it sets up Gradle from the wrapper properties), or
  `./gradlew assembleDebug` with a JDK 17 and the Android SDK 34 installed.
- Release builds need your own signing key — see
  `android/SafeStep/app/build.gradle.kts` and `HARDWARE.md`. Never commit it.
- Keep this repository private. There is no licence file, so all rights are
  reserved by the project owner by default.

## The five rules to keep

1. Never say or buzz "cross" on a red, yellow or flashing light.
2. Green only above `LIGHT_GO_CONFIDENCE` and after `LIGHT_VOTES_NEEDED`
   agreeing frames.
3. Keep exactly four spoken categories: Car, Obstacle, Green light. Cross.,
   Red light. Stop.
4. The device supports a white cane, it never replaces it.
5. Nothing private goes in this repository: no signing key, no API key, no
   personal details, no photos of anybody's phone.
