#!/usr/bin/env bash
# Pinned official SDK manager. Run only after accepting the Android SDK terms.
set -euo pipefail
export ANDROID_HOME="${RUNNER_TEMP:-/tmp}/pocketbotwin-android-sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
archive="${RUNNER_TEMP:-/tmp}/pocketbotwin-commandlinetools.zip"
mkdir -p "$ANDROID_HOME/cmdline-tools"
if [[ ! -x "$ANDROID_HOME/cmdline-tools/19.0/bin/sdkmanager" ]]; then
  curl --fail --location --retry 3 'https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip' -o "$archive"
  echo "7ec965280a073311c339e571cd5de778b9975026cfcbe79f2b1cdcb1e15317ee  $archive" | sha256sum -c -
  unpack="$(mktemp -d)"
  unzip -q "$archive" -d "$unpack"
  mv "$unpack/cmdline-tools" "$ANDROID_HOME/cmdline-tools/19.0"
  rmdir "$unpack"
fi
# These exact packages share android-sdk-license. Do not indiscriminately accept other licenses.
"$ANDROID_HOME/cmdline-tools/19.0/bin/sdkmanager" --sdk_root="$ANDROID_HOME" 'platforms;android-37.0' 'build-tools;36.0.0' 'platform-tools'
if [[ -n "${GITHUB_ENV:-}" ]]; then
  printf 'ANDROID_HOME=%s\nANDROID_SDK_ROOT=%s\n' "$ANDROID_HOME" "$ANDROID_HOME" >> "$GITHUB_ENV"
  printf '%s\n' "$ANDROID_HOME/platform-tools" "$ANDROID_HOME/cmdline-tools/19.0/bin" >> "$GITHUB_PATH"
fi
