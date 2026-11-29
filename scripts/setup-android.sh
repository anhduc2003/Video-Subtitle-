#!/usr/bin/env bash
# Reproducible Android SDK bootstrap for this repository.
# Installs the SDK outside the checkout and writes local.properties, so a fresh
# machine (or a later work thread) can build without guessing versions.
set -euo pipefail

SDK_ROOT="${ANDROID_SDK_ROOT:-/opt/android-sdk}"
CMDLINE_TOOLS_VERSION="${CMDLINE_TOOLS_VERSION:-13114758}"
GRADLE_VERSION="${GRADLE_VERSION:-8.14.8}"
PLATFORM="${PLATFORM:-android-35}"
BUILD_TOOLS="${BUILD_TOOLS:-35.0.0}"

if [ ! -x "$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager" ]; then
  echo "==> Installing Android command-line tools into $SDK_ROOT"
  sudo mkdir -p "$SDK_ROOT/cmdline-tools"
  sudo chown -R "$(id -u):$(id -g)" "$SDK_ROOT"
  tmp_zip="$(mktemp /tmp/cmdline-tools-XXXXXX.zip)"
  curl -fsSL -o "$tmp_zip" \
    "https://dl.google.com/android/repository/commandlinetools-linux-${CMDLINE_TOOLS_VERSION}_latest.zip"
  unzip -q -o "$tmp_zip" -d "$SDK_ROOT/cmdline-tools"
  mv "$SDK_ROOT/cmdline-tools/cmdline-tools" "$SDK_ROOT/cmdline-tools/latest"
  rm -f "$tmp_zip"
fi

export ANDROID_HOME="$SDK_ROOT"
export ANDROID_SDK_ROOT="$SDK_ROOT"

echo "==> Accepting SDK licences"
yes | "$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager" --licenses >/dev/null || true

echo "==> Installing platform-tools, $PLATFORM, build-tools $BUILD_TOOLS"
"$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager" --install \
  "platform-tools" "platforms;$PLATFORM" "build-tools;$BUILD_TOOLS" >/dev/null

if [ ! -x "/opt/gradle/gradle-${GRADLE_VERSION}/bin/gradle" ]; then
  echo "==> Installing Gradle ${GRADLE_VERSION} (only needed once, to generate the wrapper)"
  tmp_zip="$(mktemp /tmp/gradle-XXXXXX.zip)"
  curl -fsSL -o "$tmp_zip" "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip"
  sudo mkdir -p /opt/gradle
  sudo chown -R "$(id -u):$(id -g)" /opt/gradle
  unzip -q -o "$tmp_zip" -d /opt/gradle
  rm -f "$tmp_zip"
fi

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
printf 'sdk.dir=%s\n' "$SDK_ROOT" > "$repo_root/local.properties"

echo "==> Android SDK ready at $SDK_ROOT"
echo "    ANDROID_HOME=$ANDROID_HOME"
echo "    ./gradlew assembleDebug"
