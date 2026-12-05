#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
studio="${ANDROID_STUDIO_HOME:-/opt/android-studio}"
cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
source scripts/kotlin-local.sh
json="$(dependency "org.json:json:20180813")"
gson="$(dependency "com.google.code.gson:gson:2.11.0")"
junit="$studio/lib/junit4.jar"
work="$(mktemp -d "${TMPDIR:?Set TMPDIR to a writable directory on disk}/depot-tests.XXXXXXXX")"
trap 'rm -rf -- "$work"' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
trap 'exit 129' HUP
mapfile -t core < <(find app/src/main/java/ru/depot/core -name '*.kt' | sort)
mapfile -t tests < <(find app/src/test -name '*Test.kt' | sort)
compile_kotlin -classpath "$stdlib:$json:$gson:$junit" "${core[@]}" app/src/main/java/ru/depot/ui/AmountFit.kt \
    "${tests[@]}" scripts/LocalTests.kt -d "$work/tests.jar"
suites=()
for source in "${tests[@]}"; do
    suites+=("ru.depot.$(basename "$source" .kt)")
done
java -Djava.io.tmpdir="$work" -cp "$work/tests.jar:app/src/test/resources:$json:$gson:$junit:$stdlib" LocalTestsKt "${suites[@]}"
