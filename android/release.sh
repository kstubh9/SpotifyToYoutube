#!/bin/bash
# Builds the signed release and checks it. Needs CRATEHOP_KEYSTORE and CRATEHOP_KEY_PASSWORD. The key is never in this repo.
set -euo pipefail
cd "$(dirname "$0")"; . ./env.sh
: "${CRATEHOP_KEYSTORE:?path of the signing key}" "${CRATEHOP_KEY_PASSWORD:?its password}"
./gradlew -q :app:assembleRelease 2>&1 | grep -v JAVA_ || true
APK=app/build/outputs/apk/release/app-release.apk; BT=$ANDROID_HOME/build-tools/36.0.0
$BT/apksigner verify --print-certs "$APK" | grep SHA-256
$BT/aapt2 dump badging "$APK" | grep -E '^package|uses-permission|application-debuggable' 
! $BT/aapt2 dump badging "$APK" | grep -q application-debuggable || { echo "release must not be debuggable"; exit 1; }
# Nothing from the tests may be inside.
[ "$(unzip -p "$APK" 'classes*.dex' 'assets/js/*' | grep -acE '10\.0\.2\.2|sample\.invalid|FakeCratehop|alex@example')" = 0 ] || { echo "test parts in the release"; exit 1; }
ls -l "$APK"
