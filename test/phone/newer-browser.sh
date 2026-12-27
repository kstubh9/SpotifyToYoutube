#!/bin/bash
# Lays a newer browser (/data/local/tmp/webview.apk) over the one of an old Android picture. Has to be repeated after every restart of the phone.
D() { timeout "${T:-60}" adb "$@"; }
D root >/dev/null; sleep 3; D wait-for-device
APK=$(D shell pm path com.android.webview | tr -d '\r' | sed 's/^package://;q'); DIR=${APK%/*}; [ -n "$APK" ] || exit 1
D shell "setenforce 0; mkdir -p /data/local/empty; chcon u:object_r:system_file:s0 /data/local/tmp/webview.apk; chmod 644 /data/local/tmp/webview.apk
  mount -o bind /data/local/tmp/webview.apk $APK; for d in $DIR/oat $DIR/lib; do [ -d \$d ] && mount -o bind /data/local/empty \$d; done; rm -rf /data/system/package_cache/*; setprop sys.boot_completed 0; stop; start"
for i in $(seq 90); do sleep 2; [ "$(T=10 D shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; done
sleep 8; D shell dumpsys package com.android.webview | grep -m1 versionName
