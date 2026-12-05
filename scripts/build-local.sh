#!/usr/bin/env bash
# Build and sign a local APK using cached Gradle dependencies.
set -euo pipefail
cd "$(dirname "$0")/.."

sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Set ANDROID_HOME}}"
tools="$sdk/build-tools/36.0.0"
work="$(mktemp -d "${TMPDIR:?Set TMPDIR to a writable directory on disk}/depot-apk.XXXXXXXX")"
trap 'rm -rf -- "$work"' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
trap 'exit 129' HUP

./gradlew :app:assembleDebug --offline --no-daemon

input="app/build/outputs/apk/debug/app-debug.apk"
metadata="$("$tools/aapt2" dump badging "$input")"
version="$(sed -n "s/^package:.* versionName='\([^']*\)'.*/\1/p" <<< "$metadata")"
[[ "$version" =~ ^[A-Za-z0-9][A-Za-z0-9._+-]*$ ]]

output_dir="app/build/outputs/apk/local"
keystore=".gradle-local/depot-debug.p12"
mkdir -p "$output_dir" "$(dirname "$keystore")"
if [[ ! -f "$keystore" ]]; then
    keytool -genkeypair -keystore "$keystore" -storepass android -keypass android -alias androiddebugkey \
        -dname 'CN=Depot Debug' -keyalg RSA -keysize 2048 -validity 10000
fi

"$tools/zipalign" -P 16 -f 4 "$input" "$work/aligned.apk"
DEPOT_LOCAL_SIGNING_PASS=android "$tools/apksigner" sign --ks "$keystore" \
    --ks-pass env:DEPOT_LOCAL_SIGNING_PASS --out "$work/depot.apk" "$work/aligned.apk"
"$tools/apksigner" verify "$work/depot.apk"
output="$output_dir/depot_$(date +%F)_$version.apk"
mv "$work/depot.apk" "$output"
printf 'Verified APK: %s\n' "$output"
