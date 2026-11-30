#!/usr/bin/env bash
# Offline Android build using SDK tools and AndroidX artifacts already in the Gradle cache.
set -euo pipefail
cd "$(dirname "$0")/.."
root="$PWD"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Set ANDROID_HOME}}"
tools="$sdk/build-tools/36.0.0"
android="$sdk/platforms/android-35/android.jar"
cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
source scripts/kotlin-local.sh
composePlugin="$(dependency "org.jetbrains.kotlin:kotlin-compose-compiler-plugin-embeddable:$kotlinVersion")"
work="$(mktemp -d "${TMPDIR:?Set TMPDIR to a writable directory on disk}/depot-apk.XXXXXXXX")"
trap 'rm -rf -- "$work"' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
trap 'exit 129' HUP
export _JAVA_OPTIONS="${_JAVA_OPTIONS:-} -Djava.io.tmpdir=$work"
mkdir -p "$work/aar" "$work/java" "$work/classes" "$work/dex" "$work/native/lib" "$root/.gradle-local" "$root/app/build/outputs/apk/debug"

libraries=("$stdlib")
assets=()
packages=()
add() {
    local coordinate="$1" spec path name
    IFS=: read -r group artifact version <<< "$coordinate"
    spec="$cache/$group/$artifact/$version"
    path="$(find "$spec" -type f \( -name '*.aar' -o -name '*.jar' \) ! -name '*-sources.jar' ! -name '*-javadoc.jar' -print -quit)"
    if [[ -z "$path" ]]; then
        printf 'Missing cached Android dependency %s\n' "$coordinate" >&2
        exit 1
    fi
    if [[ "$path" == *.jar ]]; then
        libraries+=("$path")
        return
    fi
    name="$work/aar/$group.$artifact"
    mkdir -p "$name"
    unzip -q "$path" -d "$name"
    if [[ -f "$name/classes.jar" ]]; then libraries+=("$name/classes.jar"); fi
    if [[ -d "$name/jni" ]]; then cp -R "$name/jni/." "$work/native/lib"; fi
    if [[ -d "$name/res" ]]; then
        "$tools/aapt2" compile --dir "$name/res" -o "$name/res.zip"
        assets+=(-R "$name/res.zip")
        packages+=("$(python3 -c 'import sys, xml.etree.ElementTree as E; print(E.parse(sys.argv[1]).getroot().get("package"))' "$name/AndroidManifest.xml")")
    fi
}

for module in runtime runtime-saveable; do add "androidx.compose.runtime:$module-android:1.7.6"; done
for module in ui ui-geometry ui-graphics ui-text ui-unit ui-util; do add "androidx.compose.ui:$module-android:1.7.6"; done
for module in foundation foundation-layout; do add "androidx.compose.foundation:$module-android:1.7.6"; done
for module in animation animation-core; do add "androidx.compose.animation:$module-android:1.7.6"; done
for module in activity activity-ktx activity-compose; do add "androidx.activity:$module:1.8.2"; done
for module in core core-ktx; do add "androidx.core:$module:1.13.1"; done
for module in lifecycle-runtime-android lifecycle-runtime-ktx-android lifecycle-runtime-compose-android lifecycle-common-jvm lifecycle-viewmodel-android lifecycle-viewmodel-savedstate lifecycle-livedata-core lifecycle-viewmodel-ktx; do
    add "androidx.lifecycle:$module:2.8.3"
done
for module in savedstate savedstate-ktx; do add "androidx.savedstate:$module:1.2.1"; done
for module in core-common core-runtime; do add "androidx.arch.core:$module:2.2.0"; done
for module in kotlinx-coroutines-core-jvm kotlinx-coroutines-android; do add "org.jetbrains.kotlinx:$module:1.8.1"; done
add "org.jetbrains.kotlinx:kotlinx-serialization-core-jvm:1.6.3"
add "com.google.code.gson:gson:2.11.0"
add "androidx.collection:collection-jvm:1.4.4"
add "androidx.annotation:annotation-jvm:1.8.1"
add "androidx.annotation:annotation-experimental:1.4.0"
add "androidx.customview:customview-poolingcontainer:1.0.0"
add "androidx.emoji2:emoji2:1.4.0"
add "androidx.lifecycle:lifecycle-process:2.8.3"
add "androidx.startup:startup-runtime:1.1.1"
add "androidx.tracing:tracing:1.2.0"
add "androidx.profileinstaller:profileinstaller:1.3.1"
add "androidx.concurrent:concurrent-futures:1.1.0"
add "com.google.guava:listenablefuture:1.0"
add "androidx.graphics:graphics-path:1.0.1"

# AGP normally fills application id, version, and SDK declarations from its DSL.
version="$(python3 - "$work/AndroidManifest.xml" <<'PY'
import sys
import re
from pathlib import Path
import xml.etree.ElementTree as ET
android = "{http://schemas.android.com/apk/res/android}"
ET.register_namespace("android", android[1:-1])
manifest = ET.parse("app/src/main/AndroidManifest.xml")
root = manifest.getroot()
root.set("package", "ru.depot")
build = Path("app/build.gradle.kts").read_text(encoding="utf-8")
root.set(android + "versionCode", re.search(r'^\s*versionCode\s*=\s*(\d+)', build, re.M).group(1))
version = re.search(r'^\s*versionName\s*=\s*"([A-Za-z0-9][A-Za-z0-9._+-]*)"', build, re.M).group(1)
root.set(android + "versionName", version)
root.find("application").set(android + "debuggable", "true")
manifest.write(sys.argv[1], encoding="utf-8", xml_declaration=True)
print(version)
PY
)"

"$tools/aapt2" compile --dir app/src/main/res -o "$work/app-res.zip"
extra="$(printf '%s\n' "${packages[@]}" | sort -u | paste -sd: -)"
"$tools/aapt2" link -I "$android" --manifest "$work/AndroidManifest.xml" \
    --min-sdk-version 28 --target-sdk-version 35 --auto-add-overlay --java "$work/java" --extra-packages "$extra" \
    "${assets[@]}" -R "$work/app-res.zip" -o "$work/resources.apk"
mapfile -t resources < <(find "$work/java" -name '*.java' | sort)
javac --release 17 -d "$work/classes" "${resources[@]}"
mapfile -t kotlinSources < <(find app/src/main/java -name '*.kt' | sort)
classpath="$(IFS=:; echo "${libraries[*]}")"
compile_kotlin -Xplugin="$composePlugin" \
    -classpath "$android:$work/classes:$classpath" "${kotlinSources[@]}" -d "$work/classes"
jar cf "$work/app.jar" -C "$work/classes" .
"$tools/d8" --debug --min-api 28 --lib "$android" --output "$work/dex" "$work/app.jar" "${libraries[@]}"
cp "$work/resources.apk" "$work/unsigned.apk"
(cd "$work/dex" && zip -q -0 "$work/unsigned.apk" classes*.dex)
if [[ -n "$(find "$work/native/lib" -name '*.so' -print -quit)" ]]; then
    (cd "$work/native" && zip -qr -0 "$work/unsigned.apk" lib)
fi
python3 - "$work/unsigned.apk" "${libraries[@]}" <<'PYTHON'
from collections import defaultdict
import sys
import zipfile

services = defaultdict(set)
for library in sys.argv[2:]:
    with zipfile.ZipFile(library) as jar:
        for name in jar.namelist():
            if name.startswith("META-INF/services/") and not name.endswith("/"):
                lines = jar.read(name).decode().splitlines()
                services[name].update(line.split("#", 1)[0].strip() for line in lines)
with zipfile.ZipFile(sys.argv[1], "a", compression=zipfile.ZIP_DEFLATED) as apk:
    for name, entries in sorted(services.items()):
        apk.writestr(name, "\n".join(sorted(entries - {""})) + "\n")
PYTHON
"$tools/zipalign" -P 16 -f 4 "$work/unsigned.apk" "$work/aligned.apk"
keystore="$root/.gradle-local/depot-debug.p12"
if [[ ! -f "$keystore" ]]; then
    keytool -genkeypair -keystore "$keystore" -storepass android -keypass android -alias androiddebugkey \
        -dname 'CN=Depot Debug' -keyalg RSA -keysize 2048 -validity 10000
fi
output="$root/app/build/outputs/apk/debug/depot_$(date +%F)_$version.apk"
"$tools/apksigner" sign --ks "$keystore" --ks-pass pass:android --out "$work/depot.apk" "$work/aligned.apk"
"$tools/apksigner" verify "$work/depot.apk"
mv "$work/depot.apk" "$output"
printf 'Verified APK: %s\n' "$output"
