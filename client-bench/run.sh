#!/usr/bin/env bash
# Create a fresh project, client directory and single-player world for each run.
set -euo pipefail
if [[ $# -lt 2 || $# -gt 3 || ( $1 != on && $1 != off ) || ( $# == 3 && $3 != --offline ) ]]; then
    echo 'Usage: bash client-bench/run.sh on|off NEW_DIRECTORY [--offline]' >&2
    exit 2
fi
root="$(cd "$(dirname "$0")/.." && pwd)"
out="$(realpath -m "$2")"
case "$out/" in
    "$root/core/"*|"$root/gradle/"*|"$root/forge-1.20.1/"*|"$root/bench/"*)
        echo "Use an output directory outside source and build directories." >&2
        exit 2 ;;
esac
mkdir -p "$(dirname "$out")"
mkdir "$out"
stage="$out/project"
forge="$stage/forge-1.20.1"
client="$forge/run/client"
src="$forge/src/clientTest"
mkdir -p "$src/java/dev/paralleltick/clienttest" "$client/config" "$stage/core"
cd "$root"
cp -R gradle gradle.properties gradlew settings.gradle build.gradle bench "$stage/"
cp -R core/build.gradle core/src "$stage/core/"
cp forge-1.20.1/*.gradle "$forge/"
cp -R forge-1.20.1/src/main "$forge/src/"
cp client-bench/Smoke.java "$src/java/dev/paralleltick/clienttest/"
cp client-bench/test.gradle "$forge/client-test.gradle"
printf "\napply from: 'client-test.gradle'\n" >> "$forge/build.gradle"
printf 'onboardAccessibility:false\nrenderDistance:3\nsimulationDistance:5\nmaxFps:30\nenableVsync:false\nclouds:false\nparticles:2\ngraphicsMode:0\n' > "$client/options.txt"
if [[ -n ${PT_GLFW:-} || -n ${PT_OSMESA:-} ]]; then
    : "${PT_GLFW:?Set both PT_GLFW and PT_OSMESA for offscreen testing}"
    : "${PT_OSMESA:?Set both PT_GLFW and PT_OSMESA for offscreen testing}"
    export PT_GLFW="$(realpath "$PT_GLFW")" PT_OSMESA="$(realpath "$PT_OSMESA")"
    test -f "$PT_GLFW" && test -f "$PT_OSMESA" || exit 2
    cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1/net.java.dev.jna/jna/5.12.1"
    jna="${PT_JNA:-$(find "$cache" -name 'jna-5.12.1.jar' -print -quit)}"
    test -f "$jna" || { echo 'Set PT_JNA to the JNA 5.12.1 dependency JAR' >&2; exit 2; }
    javac --release 17 -cp "$jna" -d "$out/bootstrap" client-bench/Launch.java
    mkdir -p "$src/java/dev/paralleltick/offscreen" "$src/resources"
    cp client-bench/NullWindow.java "$src/java/dev/paralleltick/offscreen/"
    cp client-bench/offscreen.json "$src/resources/"
    printf 'earlyWindowControl=false\n' > "$client/config/fml.toml"
    export LD_LIBRARY_PATH="$(dirname "$PT_OSMESA"):$(dirname "$PT_GLFW")${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
    export LP_NUM_THREADS=2 LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
fi
if [[ ${3:-} == --offline ]];then printf "versionCheck=false\n" >> "$client/config/fml.toml"; fi
cd "$stage"
flags=()
if [[ $1 == off ]]; then flags+=(-PdisableLive); fi
if [[ ${3:-} == --offline ]]; then flags+=(--offline -x downloadAssets -x extractNatives); fi
timeout 420s ./gradlew --no-daemon --console=plain "${flags[@]}" :forge-1.20.1:runClient > "$out/client.log" 2>&1 || {
    tail -40 "$out/client.log" >&2
    exit 1
}
grep -E '^PTCLIENT |ParallelTick L4 session closed|ParallelTick [|] done frames=600/600|ThreadedAnvilChunkStorage: All dimensions are saved' "$out/client.log" > "$out/summary.txt"
for event in 'PTCLIENT ready' 'PTCLIENT paused frames=30 stable=true' 'frames=600/600 gaps=[1-9]' 'PTCLIENT sensors=64 verified=' 'PTCLIENT easy=279 checks=3072 submitted=0' 'PTCLIENT dense=279 checks=6144 adopted=' 'ParallelTick L4 session closed' 'All dimensions are saved' 'PTCLIENT done'; do
    grep -qE "$event" "$out/summary.txt" || { echo "Missing $event in $out/client.log" >&2; exit 1; }
done
cat "$out/summary.txt"
