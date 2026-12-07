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

# Gradle 8.9: the repository has no gradlew script.
gradle_bin="${GRADLE_BIN:-}"
if [[ -z "$gradle_bin" ]]; then
  if [[ -x /tmp/gradle-8.9/bin/gradle ]]; then
    gradle_bin=/tmp/gradle-8.9/bin/gradle
  elif command -v gradle >/dev/null 2>&1; then
    gradle_bin="$(command -v gradle)"
  fi
fi
if [[ -z "$gradle_bin" ]]; then
  echo "Gradle 8.9 not found. Set GRADLE_BIN, or follow apk-secrets/README.md." >&2
  exit 1
fi

# The tracked SDK path lives in apk-secrets/local.properties.
if [[ ! -f "$project/local.properties" ]]; then
  cp "$root/apk-secrets/local.properties" "$project/local.properties"
fi

"$gradle_bin" -p "$project" assembleDebug --console=plain
echo
echo "APK: $project/app/build/outputs/apk/debug/app-debug.apk"
