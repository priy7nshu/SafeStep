# APK build secrets

This folder is tracked on purpose. The repository is private, so everything a
fresh machine needs to rebuild `dist/SafeStep-debug.apk` lives here instead of
being scattered across ignored files.

## Exact versions used for the shipped APK

| Thing | Value |
| --- | --- |
| Android Gradle Plugin | 8.7.3 |
| Kotlin | 2.0.21 |
| Gradle | 8.9 (named by `android/SafeStep/gradle/wrapper/gradle-wrapper.properties`) |
| JDK | 21 (Temurin 21.0.13.1 was used) |
| compileSdk / targetSdk | 34 |
| minSdk | 26 |
| Android SDK | `/home/pixel/Android/Sdk` (`platforms/android-34`, `build-tools/34.0.0`) |
| Signing | shared debug/release key in `apk-secrets/safestep-release.jks` |

Gradle 8.9 does **not** run on Java 25. Android Studio's bundled JDK
(`/opt/android-studio/jbr`) is Java 25 on this machine, so point `JAVA_HOME` at
a JDK 21 instead of using Studio's JBR from the command line.

## One-time setup

1. Install JDK 21 (for example from <https://adoptium.net/temurin/releases/?version=21>).
2. Install the Android SDK for `compileSdk 34`; Android Studio's SDK Manager is enough.
3. Make Gradle find the SDK:

   ```bash
   cp apk-secrets/local.properties android/SafeStep/local.properties
   ```

   Edit `sdk.dir` in that copy if the SDK lives somewhere else.
4. Get Gradle 8.9. The repository has no `gradlew` script, only
   `gradle/wrapper/gradle-wrapper.properties`, so either

   - open `android/SafeStep` in Android Studio (it supplies the wrapper), or
   - download the distribution once:

     ```bash
     curl -fsSL -o /tmp/gradle-8.9-bin.zip https://services.gradle.org/distributions/gradle-8.9-bin.zip
     unzip -q /tmp/gradle-8.9-bin.zip -d /tmp
     ```

## Build

From this repository:

```bash
JAVA_HOME=/path/to/jdk-21 /tmp/gradle-8.9/bin/gradle -p android/SafeStep assembleDebug
```

or use the helper script in this folder:

```bash
./apk-secrets/build-apk.sh
```

Output:

- `android/SafeStep/app/build/outputs/apk/debug/app-debug.apk`
- copy it to `dist/SafeStep-debug.apk` to ship it:

  ```bash
  cp android/SafeStep/app/build/outputs/apk/debug/app-debug.apk dist/SafeStep-debug.apk
  ```

`-Pmini=true` builds a smaller release (arm64 only, code stripped).

## Signing (shared key, committed on purpose)

`apk-secrets/safestep-release.jks` and `apk-secrets/keystore.properties` are
tracked in this private repository. Both debug and release builds use them, so
an APK built on any desktop has the same signature and installs over the one
already on the phone. That is what prevents `App not installed` after cloning
the repo elsewhere.

```properties
storeFile=../../apk-secrets/safestep-release.jks
storePassword=safestep-private-2026
keyAlias=safestep
keyPassword=safestep-private-2026
```

The `storeFile` path is relative to `android/SafeStep`. The same four values
can be supplied as environment variables instead: `SAFESTEP_STORE_FILE`,
`SAFESTEP_STORE_PASSWORD`, `SAFESTEP_KEY_ALIAS`, `SAFESTEP_KEY_PASSWORD`.

**Do not reuse this key for a public Play Store release** — anyone who can read
the repository could sign an update. Generate a fresh key for that. If the key
is ever changed, the old app must be uninstalled once before the new APK will
install, and `versionCode` must be raised for ordinary updates.

## Not needed to compile

The optional Google AI key is entered inside the app by the person using it and
stored only on that phone. It is not part of the build.
