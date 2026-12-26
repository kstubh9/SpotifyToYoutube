#!/bin/bash
# Boots a virtual phone with the given API level, installs app-debug.apk and checks that it opens and stays open.
set -uo pipefail
API=$1; export ANDROID_AVD_HOME=$HOME/.android/avd ANDROID_USER_HOME=$HOME/.android; mkdir -p "$ANDROID_AVD_HOME"
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
sudo chmod 666 /dev/kvm
IMG="system-images;android-$API;google_apis;x86_64"
(yes 2>/dev/null || true) | sdkmanager --install "$IMG" emulator platform-tools 2>&1 | tail -2
echo no | avdmanager create avd -f -n p -k "$IMG" -d pixel_6 2>&1 | tail -2; ls "$ANDROID_AVD_HOME"
emulator -avd p -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot -memory 3072 >/tmp/emu.log 2>&1 & EMU=$!
for i in $(seq 1 150); do
  [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break
  kill -0 $EMU 2>/dev/null || { echo "::error::API $API: emulator quit"; tail -30 /tmp/emu.log; exit 1; }
  sleep 2
done
[ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] || { echo "::error::API $API: did not boot"; tail -30 /tmp/emu.log; exit 1; }
echo "booted after ~$((i*2))s"; P=app.cratehop.debug
adb install -r app-debug.apk || { echo "::error::API $API: install failed"; exit 1; }
adb logcat -c; adb shell am start -W -n $P/app.cratehop.MainActivity; sleep 8
PID=$(adb shell pidof $P | tr -d '\r'); adb logcat -d -s AndroidRuntime:E | tail -30
[ -n "$PID" ] || { echo "::error::API $API: the app closed"; exit 1; }
echo "::notice title=API $API::opens and stays open"
