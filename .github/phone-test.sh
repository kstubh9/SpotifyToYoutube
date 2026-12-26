#!/bin/bash
# Boots a virtual phone that can only reach test/phone/fake-services.js, then runs the app on it.
# usage: phone-test.sh <api, such as 34 or 37.0> [parts: tests, basic, hard, release] [minutes with the screen off, per phase]   needs app-debug.apk, rig.apk and, for the update check, old.apk
set -uo pipefail
API=$1; PARTS=${2:-tests basic}; MINUTES=${3:-1}
export ANDROID_AVD_HOME=$HOME/.android/avd ANDROID_USER_HOME=$HOME/.android; mkdir -p "$ANDROID_AVD_HOME" shots
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
sudo chmod 666 /dev/kvm; BAD=0
fail() { echo "::error title=Android $API::$*"; BAD=1; }
stop() { fail "$*"; tail -30 /tmp/emu.log; exit 1; }
# Pictures of Android 8 and 10 come with a browser from 2017 and 2019. Real phones have updated it since, so the one from the Android 16 picture is put in.
OLD=; case $API in 26|28|29) OLD=1;; esac; KIND=google_apis; [ -n "$OLD" ] && KIND=default
image() { IMG="system-images;android-$1;$2;x86_64"
  (yes 2>/dev/null || true) | sdkmanager --install "$IMG" emulator platform-tools 2>&1 | tail -1
  echo no | avdmanager create avd -f -n "p$1" -k "$IMG" -d pixel_6 2>&1 | tail -1; }
[ -n "$OLD" ] && image 36 default; image "$API" $KIND

# The phone runs in a group of its own that may only talk to this machine, so no request can reach the real services.
sudo groupadd -f caged; GID=$(getent group caged | cut -d: -f3)
for t in iptables ip6tables; do sudo $t -I OUTPUT ! -o lo -m owner --gid-owner "$GID" -j REJECT || stop "no fence"; done
adb start-server
booted() { [ "$(timeout 10 adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; }
settled() { for i in $(seq 1 150); do booted && return; kill -0 $EMU 2>/dev/null || stop "emulator quit"; sleep 2; done; stop "did not boot"; }
boot() { sudo --preserve-env=HOME,PATH,ANDROID_HOME,ANDROID_AVD_HOME,ANDROID_USER_HOME setpriv --reuid="$(id -u)" --regid="$GID" --init-groups env PATH="$PATH" HOME="$HOME" \
  "$ANDROID_HOME/emulator/emulator" -avd "p$1" -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot -memory 3072 ${OLD:+-writable-system} >/tmp/emu.log 2>&1 & EMU=$!; settled; echo "Android $1 booted after ~$((i*2))s"; }
if [ -n "$OLD" ]; then
  boot 36; adb pull "$(adb shell pm path com.android.webview | tr -d '\r' | sed 's/^package://;q')" /tmp/webview.apk || stop "no newer browser found"; adb emu kill; wait $EMU; sleep 3
  boot "$API"; adb root; sleep 3; adb wait-for-device; adb remount 2>&1 | tail -1; adb reboot; sleep 8; adb wait-for-device; settled; adb root; sleep 3; adb wait-for-device; adb remount 2>&1 | tail -1
  DIR=$(adb shell pm path com.android.webview | tr -d '\r' | sed 's/^package://;s,/[^/]*$,,;q'); adb shell "rm -rf $DIR/oat $DIR/lib $DIR/*.apk"; adb push /tmp/webview.apk "$DIR/webview.apk" || stop "browser not replaced"; adb shell chmod 644 "$DIR/webview.apk"
  adb reboot; sleep 8; adb wait-for-device; settled; sleep 5; adb shell dumpsys package com.android.webview | grep -m2 versionName
else boot "$API"; fi
adb shell settings put global captive_portal_mode 0; adb shell settings put global window_animation_scale 0; adb shell svc power stayon false; adb shell settings put system screen_off_timeout 1800000
for host in 142.250.74.46 35.186.224.25; do adb shell "echo | nc -w 4 $host 443" >/dev/null 2>&1 && adb shell "echo x | nc -w 4 $host 443; echo rc=\$?" | grep -q "rc=0" && stop "the phone can reach the internet"; done
echo "refused on the way out: $(sudo iptables -nvL OUTPUT | awk '/owner GID match/{print $1}')"

# Only the phone's own debug switch changes: every host leads to the pretend services, and only their key is accepted.
node test/phone/fake-services.js /tmp > /tmp/fake.log 2>&1 & FAKE=$!; for i in $(seq 20); do grep -q ready /tmp/fake.log && break; sleep 0.5; done
echo "webview --host-resolver-rules=\"MAP * 10.0.2.2:8443\" --ignore-certificate-errors-spki-list=$(cat /tmp/spki.txt) --disable-quic" > /tmp/webview-command-line
adb push /tmp/webview-command-line /data/local/tmp/webview-command-line; adb shell chmod 644 /data/local/tmp/webview-command-line
P=app.cratehop.debug

if [[ $PARTS == *tests* ]]; then
  adb install -r app-debug.apk && adb install -r -t rig.apk || stop "install failed"
  adb logcat -G 16M; adb logcat -c
  for c in SignInTest ReadingTest WritingTest ScreenOffTest; do
    echo "== $c"; timeout 900 adb shell am instrument -w -e class app.cratehop.$c -e minutes "$MINUTES" $P.test/androidx.test.runner.AndroidJUnitRunner | tee /tmp/$c.txt | grep -vE '^\s+at (org.junit|androidx|java|android|kotlin|sun|dalvik|com.android)|^$' | cut -c1-400
    if grep -q "^OK" /tmp/$c.txt; then echo "::notice title=Android $API $c::$(grep '^OK' /tmp/$c.txt)"; else fail "$c $(grep -E '^Tests run|^[0-9]+\) ' /tmp/$c.txt | tr '\n' ' ' | cut -c1-300)"; adb exec-out screencap -p > "shots/$API-$c.png"; fi
  done
  echo "== measured"; adb logcat -d -s RIG:I | sed -E 's/^.*RIG *: ?//' | tee /tmp/said.txt
  [ $BAD = 0 ] || { echo "== log"; adb logcat -d | grep -E "AndroidRuntime|chromium|cr_|WebView|FATAL" | tail -60 | cut -c1-300; }
  adb uninstall $P >/dev/null; adb uninstall $P.test >/dev/null
fi
for k in basic hard; do [[ $PARTS == *$k* ]] && { echo "== $k"; node test/phone/whole-app.js "$API" $k || BAD=1; }; done
# The minified build as it is shipped, except for the key it is signed with. It has no debug switch of its own: only this phone's browser is told to trust the pretend services.
[[ $PARTS == *release* ]] && { echo "== release build"; APK=release.apk PKG=app.cratehop node test/phone/whole-app.js "$API" basic || BAD=1; }
echo "== pretend services"; tail -5 /tmp/fake.log; curl -s http://127.0.0.1:8444/state | node -e 'let s="";process.stdin.on("data",d=>s+=d).on("end",()=>{const x=JSON.parse(s);console.log(JSON.stringify({hosts:x.hosts,unknown:x.unknown,removed:x.removed,deleted:x.deleted}))})'
kill $FAKE
# Small versions of all pictures, for places where the uploaded ones cannot be fetched: base64 -d between the two marks gives one jpg.
if ls shots/*.png >/dev/null 2>&1; then command -v montage >/dev/null || sudo apt-get install -yq imagemagick >/dev/null 2>&1
  montage -label '%t' shots/*.png -resize 260x -tile 6x -geometry +4+4 -quality 55 /tmp/all.jpg && { echo "== pictures begin"; base64 -w 4000 /tmp/all.jpg; echo "== pictures end"; }; fi
exit $BAD
