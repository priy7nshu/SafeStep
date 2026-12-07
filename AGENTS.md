# SafeStep — instructions for coding agents

SafeStep is an Android app for blind and disabled walkers. It pairs with
ESP32 glasses over Bluetooth, watches the road through the phone camera, speaks
directions, and buzzes left/right motors. **A mistake can hurt someone in real
life**: prefer a small, honest change over a clever one, and never claim
something works on a phone when only the compiler was run.

## Repository layout

```
android/SafeStep/          Android app (Kotlin, package com.safestep.app)
  app/src/main/            source, resources, assets — always tracked
  app/build.gradle.kts     module build + signing
  gradlew, gradle/wrapper/  committed Gradle 8.9 wrapper
apk-secrets/               tracked build inputs and the shared signing key
dist/SafeStep-debug.apk    the APK people install; refresh after a real build
firmware/SafeStep_BLE/     ESP32 controller
docs/                      hardware, protocol and status notes
```

**The code must stay visible in the repository.** `.gitignore` may ignore build
output (`build/`, `.gradle/`) and editor noise only. Never add `src/`, `res/`,
`assets/`, `apk-secrets/`, `dist/` or Gradle files to `.gitignore`.

## Build (exact toolchain)

| Thing | Value |
| --- | --- |
| AGP | 8.7.3 |
| Kotlin | 2.0.21 |
| Gradle | 8.9 (committed wrapper) |
| JDK | 21 (Gradle 8.9 does **not** run on Java 25) |
| compileSdk / targetSdk | 34 |
| minSdk | 26 |

```bash
# from the repository root
cp apk-secrets/local.properties android/SafeStep/local.properties   # if missing
./apk-secrets/build-apk.sh
```

The script uses JDK 21 and the committed `gradlew`, which downloads Gradle 8.9
on first run. Android Studio's bundled JBR is Java 25 on the development
machine; point `JAVA_HOME` at JDK 21 for command-line builds. Direct command:

```bash
cd android/SafeStep
JAVA_HOME=/path/to/jdk-21 ./gradlew assembleDebug
```

After any change that will ship:

```bash
cp android/SafeStep/app/build/outputs/apk/debug/app-debug.apk dist/SafeStep-debug.apk
```

## Install / update rules (no "App not installed")

- Both debug and release builds are signed with the **same committed key** in
  `apk-secrets/safestep-release.jks` through
  `apk-secrets/keystore.properties`. Do not rotate or regenerate it casually:
  a different signature makes Android refuse to install over the existing app.
- Bump `versionCode` in `android/SafeStep/app/build.gradle.kts` for every APK
  that people will install. Android rejects an update with an equal or lower
  `versionCode`.
- If the signing key ever changes, the old app must be uninstalled once before
  the new APK will install. Say this plainly in the release notes.
- Keep `applicationId` (`com.safestep.app`) stable. Changing it creates a second
  app instead of an update.
- Use `adb install -r dist/SafeStep-debug.apk` to check an update, or tap the
  APK on the phone. Report a real install result if a device is available.

## Verification contract

Run at minimum:

```bash
./apk-secrets/build-apk.sh            # must print BUILD SUCCESSFUL
cd android/SafeStep
JAVA_HOME=/path/to/jdk-21 ./gradlew lintDebug   # zero errors
```

For behaviour changes, say what was actually checked on hardware and what was
not. A build is not a test of voice, GPS, Bluetooth, camera or installation.

## Settings page contract

Every user-facing switch and choice belongs on the **Settings** tab, grouped in
this order so a blind user can learn one route and keep it:

1. Gemini AI — brain API key, save/paste/remove (the key also switches AI on)
2. Language — screen, voice and microphone together
3. Manual — voice & vibration, and the fixed shake/volume wake path
4. SafeStep — camera & warnings
5. SafeStep — what should speak
6. Commands & AI
7. FootPilot — navigation & turns (including "Read turn instructions aloud")
8. Power — two-step "Turn off SafeStep"

Rules:

- There is one key entry only, in the first Settings section. Do not add another
  key box or helper key page.
- Turning the app off (button, voice, or AI) always asks **two** yes/no
  questions through `confirmThen`; both are answered by voice or by tapping.
- The app sleeps at midnight unless a walk is active; while navigating it says
  so and checks again in ten minutes.
- Sleep stops camera, microphone, navigation and speech, keeps the glasses
  service alive for four-shake wake, and relies on `KeyTriggerService` for the
  volume pair. Wake must not be behind a switch.
- The old wake switches were removed on purpose; do not re-add them.

- Add a new preference in three places: `Prefs.kt`, `loadSwitches()`, and
  `bindSwitch()`/its listener in `MainActivity.kt`. A switch that saves nothing
  is a bug.
- Do **not** add a flashlight/torch switch. The torch is automatic: on in
  darkness, off in light, through `CameraSafetyService`.
- Keep the top jump buttons (`settingsJumpManual`, `settingsJumpSafe`,
  `settingsJumpFoot`, `settingsJumpCommands`, `settingsJumpLanguage`) working
  when sections move.
- Labels must say what happens, not the technical name ("Read turn instructions
  aloud", not "TTS nav"). No switch may silently disable a safety warning.

## Accessibility rules

- Touch targets at least 48 dp; body text at least 14 sp, primary controls 16 sp.
- Every icon-only control needs a `contentDescription`.
- A deliberate tap or voice command must answer out loud even when automatic
  warnings are silenced; only an active phone call keeps the app quiet.
- Voice must not answer its own speech: the microphone is paused while TTS
  speaks and reopens after the 900 ms tail.
- English, Hindi and Bangla share one switch: screen, TTS and recognition change
  together. Place-name search must fall back to English when the chosen
  language finds nothing.
- Never remove the shake/volume launch path or the accessibility service.

## Do not

- Commit `build/`, `.gradle/`, `local.properties` at the Gradle root (the
  tracked copy lives in `apk-secrets/`), or IDE caches.
- Change the version catalog, AGP, Kotlin or Gradle versions without rebuilding
  and reinstalling; dependency conflicts show up as duplicate-class or manifest
  merger failures, not as compile errors.
- Promise that the phone can launch the app while it is fully powered off, or
  that Android allows an app to start itself silently in the background.
