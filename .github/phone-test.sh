#!/bin/bash
# Boots a virtual phone that can only reach test/phone/fake-services.js, then runs the app on it.
# usage: phone-test.sh <api, such as 34 or 37.0> [parts: "tests app"] [minutes with the screen off, per phase]   needs app-debug.apk, rig.apk and, for the update check, old.apk
set -uo pipefail
API=$1; PARTS=${2:-tests app}; MINUTES=${3:-1}
export ANDROID_AVD_HOME=$HOME/.android/avd ANDROID_USER_HOME=$HOME/.android; mkdir -p "$ANDROID_AVD_HOME" shots
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
sudo chmod 666 /dev/kvm; BAD=0
fail() { echo "::error title=Android $API::$*"; BAD=1; }
stop() { fail "$*"; tail -30 /tmp/emu.log; exit 1; }
IMG="system-images;android-$API;google_apis;x86_64"
(yes 2>/dev/null || true) | sdkmanager --install "$IMG" emulator platform-tools 2>&1 | tail -2
echo no | avdmanager create avd -f -n p -k "$IMG" -d pixel_6 2>&1 | tail -2

# The phone runs in a group of its own that may only talk to this machine, so no request can reach the real services.
sudo groupadd -f caged; GID=$(getent group caged | cut -d: -f3)
for t in iptables ip6tables; do sudo $t -I OUTPUT ! -o lo -m owner --gid-owner "$GID" -j REJECT || stop "no fence"; done
adb start-server
sudo --preserve-env=HOME,PATH,ANDROID_HOME,ANDROID_AVD_HOME,ANDROID_USER_HOME setpriv --reuid="$(id -u)" --regid="$GID" --init-groups env PATH="$PATH" HOME="$HOME" \
  "$ANDROID_HOME/emulator/emulator" -avd p -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot -memory 3072 >/tmp/emu.log 2>&1 & EMU=$!
booted() { [ "$(timeout 10 adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; }
for i in $(seq 1 150); do booted && break; kill -0 $EMU 2>/dev/null || stop "emulator quit"; sleep 2; done
booted || stop "did not boot"; echo "booted after ~$((i*2))s"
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
[[ $PARTS == *app* ]] && { node test/phone/whole-app.js "$API" || BAD=1; }
echo "== pretend services"; tail -5 /tmp/fake.log; curl -s http://127.0.0.1:8444/state | node -e 'let s="";process.stdin.on("data",d=>s+=d).on("end",()=>{const x=JSON.parse(s);console.log(JSON.stringify({hosts:x.hosts,unknown:x.unknown,removed:x.removed,deleted:x.deleted}))})'
kill $FAKE; exit $BAD
