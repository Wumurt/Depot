# Shared Kotlin 2.1.20 toolchain for offline tests and APK builds.
dependency() {
    local group artifact version extension path
    IFS=: read -r group artifact version extension <<< "$1"
    path="$(find "$cache/$group/$artifact/$version" -type f -name "*.${extension:-jar}" \
        ! -name '*-sources.jar' ! -name '*-javadoc.jar' -print -quit)"
    if [[ -z "$path" ]]; then
        printf 'Missing cached dependency %s\n' "$1" >&2
        return 1
    fi
    printf '%s\n' "$path"
}

kotlinVersion=2.1.20
stdlib="$(dependency "org.jetbrains.kotlin:kotlin-stdlib:$kotlinVersion")"
compiler="$(dependency "org.jetbrains.kotlin:kotlin-compiler-embeddable:$kotlinVersion")"
scriptRuntime="$(dependency "org.jetbrains.kotlin:kotlin-script-runtime:$kotlinVersion")"
reflect="$(dependency "org.jetbrains.kotlin:kotlin-reflect:$kotlinVersion")"
coroutines="$(dependency 'org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.8.1')"
annotations="$(dependency 'org.jetbrains:annotations:13.0')"
trove="$(dependency 'org.jetbrains.intellij.deps:trove4j:1.0.20200330')"

compile_kotlin() {
    java -Xmx1200m -Djava.io.tmpdir="$work" \
        -cp "$compiler:$stdlib:$scriptRuntime:$reflect:$coroutines:$annotations:$trove" \
        org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 "$@"
}
