#!/usr/bin/env bash
# Build the debug APK with the toolchain recorded in this folder.
# Usage: ./apk-secrets/build-apk.sh
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
project="$root/android/SafeStep"

# JDK 21: Gradle 8.9 refuses Java 25 (Android Studio's bundled JBR here).
if [[ -z "${JAVA_HOME:-}" ]]; then
  for candidate in /tmp/jdk21 "$HOME/.jdks/temurin-21" "$HOME/.jdks/jdk-21"; do
    if [[ -x "$candidate/bin/java" ]]; then
      JAVA_HOME="$candidate"
      break
    fi
  done
fi
if [[ -z "${JAVA_HOME:-}" || ! -x "$JAVA_HOME/bin/java" ]]; then
  echo "JDK 21 not found. Set JAVA_HOME, or install Temurin 21 (see apk-secrets/README.md)." >&2
  exit 1
fi
export JAVA_HOME

# Prefer the wrapper committed in the repository: it downloads Gradle 8.9
# itself, so a fresh clone needs only a JDK.
if [[ -x "$project/gradlew" ]]; then
  gradle_cmd=("$project/gradlew")
elif [[ -n "${GRADLE_BIN:-}" ]]; then
  gradle_cmd=("$GRADLE_BIN")
elif [[ -x /tmp/gradle-8.9/bin/gradle ]]; then
  gradle_cmd=(/tmp/gradle-8.9/bin/gradle)
elif command -v gradle >/dev/null 2>&1; then
  gradle_cmd=("$(command -v gradle)")
else
  echo "No Gradle found. The repository wrapper needs network access; see apk-secrets/README.md." >&2
  exit 1
fi

# The tracked SDK path lives in apk-secrets/local.properties.
if [[ ! -f "$project/local.properties" ]]; then
  cp "$root/apk-secrets/local.properties" "$project/local.properties"
fi

"${gradle_cmd[@]}" -p "$project" assembleDebug --console=plain
echo
echo "APK: $project/app/build/outputs/apk/debug/app-debug.apk"
