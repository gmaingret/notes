#!/usr/bin/env bash
# Runs inside eclipse-temurin:21-jdk (see CLAUDE.md > Testing): installs the Android SDK
# into /sdk on first use, then runs the unit tests and builds the debug APK.
set -e
export ANDROID_HOME=/sdk ANDROID_SDK_ROOT=/sdk GRADLE_USER_HOME=/gradle
if [ ! -x /sdk/cmdline-tools/latest/bin/sdkmanager ]; then
  apt-get update -qq && apt-get install -y -qq unzip curl >/dev/null
  curl -sSLo /tmp/ct.zip https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
  mkdir -p /sdk/cmdline-tools && unzip -q /tmp/ct.zip -d /sdk/cmdline-tools && mv /sdk/cmdline-tools/cmdline-tools /sdk/cmdline-tools/latest
fi
yes | /sdk/cmdline-tools/latest/bin/sdkmanager --licenses >/dev/null
cd /src/android
test -f local.properties
./gradlew --no-daemon -q testDebugUnitTest assembleDebug
ls -la app/build/outputs/apk/debug/
