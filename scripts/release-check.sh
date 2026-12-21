#!/usr/bin/env bash
# Run independent official and Forge controls sequentially. Keep the 1.1.0 replay below.
set -euo pipefail
if (( $# < 2 || $# > 3 )) || [[ $# == 3 && $3 != --offline ]]; then
    echo 'Usage: bash scripts/release-check.sh SERVER_JAR NEW_DIRECTORY [--offline]' >&2
    exit 2
fi
server=$(realpath "$1")
root=$(cd "$(dirname "$0")/.." && pwd)
out=$(realpath -m "$2")
test -f "$server"
for path in "$server" "$out"; do
    case "$path/" in "$root/build/"*|"$root/core/build/"*|"$root/forge-1.20.1/build/"*) echo 'Use a location outside build directories' >&2; exit 2;; esac
done
version=$(sed -n 's/^modVersion=//p' "$root/gradle.properties")
if [[ $version != 1.1.0 ]];then
    ref=$(realpath "${PT_REFERENCE:?Set PT_REFERENCE to the previous source checkout}")
    case "$version" in
        1.1.1) prior=1.1.0 ;;
        1.2.0) prior=1.1.1 ;;
        1.3.0) prior=1.2.0 ;;
        *) echo "Missing previous-version mapping" >&2; exit 2 ;;
    esac
    grep -qx "modVersion=$prior" "$ref/gradle.properties" || { echo "Expected $prior" >&2;exit 2; }
fi
mkdir -p "$(dirname "$out")"
mkdir "$out"
cd "$root"
(cd bench/prior && sha256sum -c SHA256SUMS)
(cd bench/frozen && sha256sum -c SHA256SUMS)
flags=(--no-daemon --console=plain)
if [[ ${3:-} == --offline ]];then flags+=(--offline -x downloadAssets -x extractNatives);fi
./gradlew "${flags[@]}" clean build |& tee "$out/build.log"
cp forge-1.20.1/build/libs/paralleltick-forge-*.jar "$out/"
version=$(sed -n 's/^modVersion=//p' gradle.properties)
archive="$out/results/$version"
if [[ $version != 1.1.0 ]];then
    mkdir "$out/raw"
    python3 -B scripts/scale.py "$out/control" --variants vanilla --server "$server" "${@:3}"
    python3 -B scripts/roaming.py "$out/roam" --server "$server"
    cp "$out/control/vanilla.log" "$out/raw/vanilla.log"
    cp "$out/roam/vanilla.log" "$out/raw/vanilla-roam.log"
    for name in "$prior" "$version";do
        source_root=$ref
        if [[ $name == "$version" ]];then source_root=$root;fi
        python3 -B scripts/compare-release.py "$out/$name" --forge "$source_root" "${@:3}"
        python3 -B scripts/compare-release.py "$out/$name-roam" --moving --forge "$source_root" "${@:3}"
        cp "$out/$name/current.log" "$out/raw/$name.log"
        cp "$out/$name-roam/current.log" "$out/raw/$name-roam.log"
    done
    python3 -B scripts/compare-release.py "$archive" --collect "$out/raw"
    python3 -B scripts/compare-release.py "$archive" --check
    if [[ $version == 1.3.0 ]];then
        mkdir "$out/reverse-raw"
        for name in "$version" "$prior";do
            source_root=$ref
            if [[ $name == "$version" ]];then source_root=$root;fi
            python3 -B scripts/compare-release.py "$out/reverse-$name" --forge "$source_root" "${@:3}"
            cp "$out/reverse-$name/current.log" "$out/reverse-raw/$name.log"
        done
        python3 -B scripts/compare-release.py "$archive/reverse" --collect "$out/reverse-raw" --fixed-only
        python3 -B scripts/compare-release.py "$archive/reverse" --check --fixed-only
    fi
    modes=(qa deep)
    if [[ $version != 1.1.1 ]];then modes+=(off);fi
    for mode in "${modes[@]}";do
        opts=()
        if [[ $mode == deep ]];then opts+=(-PdeepProfile);fi
        if [[ $mode == off && $version == 1.2.0 ]];then opts+=(-PdisableSpatial);fi
        if [[ $mode == off && $version == 1.3.0 ]];then opts+=(-PdisableBrain);fi
        ./gradlew "${flags[@]}" -PgameTests "${opts[@]}" :forge-1.20.1:runGameTestServer |& tee "$out/$mode.log"
        grep -q '^PT_ANALYZE .*analysis=done samples=20 ' "$out/$mode.log"
    done
    exit 0
fi
mkdir -p "$archive"
if [[ $(uname -s) == Linux ]]; then python3 -B scripts/core-mask.py --record "$archive/topology.json"; fi
cp -r forge-1.20.1/build/reports/benchmark "$archive/core"
python3 -B scripts/scale.py "$out/control" --variants vanilla --server "$server" "${@:3}"
python3 -B scripts/vanilla_report.py "$out/control" --create "$archive/vanilla"
python3 -B scripts/paired.py "$out/paired" "${@:3}"
python3 -B scripts/paired.py "$out/paired" --create "$archive/paired"
bash scripts/rotate.sh "$out/rotations" "$archive" "${@:3}"
python3 -B scripts/balanced.py --data "$archive" | tee "$archive/Comparison.md"
python3 -B scripts/sense_report.py "$archive"
python3 -B scripts/sense_report.py "$archive" --check
python3 -B scripts/sense_audit.py "$out/audit" "${@:3}"
python3 -B scripts/sense_audit.py "$out/audit" --create "$archive/sense-audit.log"
python3 -B scripts/sense_audit.py "$archive/sense-audit.log" --check
python3 -B scripts/density.py "$out/density" --server "$server" "${@:3}"
python3 -B scripts/density.py "$out/density" --forge "${@:3}"
python3 -B scripts/density.py "$out/density" --create "$archive/density"
python3 -B scripts/density.py "$archive/density" --check
python3 -B scripts/density.py "$out/reverse" --forge --reverse "${@:3}"
python3 -B scripts/density.py "$out/reverse" --create "$archive/reverse" --reverse
python3 -B scripts/density.py "$archive/reverse" --check --reverse
if [[ $(uname -s) == Linux ]]; then
    python3 -B scripts/single-control.py "$out/single" --server "$server"
    python3 -B scripts/single-control.py "$out/single" --create "$archive/single"
    python3 -B scripts/single-control.py "$archive/single" --check
    python3 -B scripts/single-control.py "$out/density-single" --density --server "$server"
    python3 -B scripts/single-control.py "$out/density-single" --density --create "$archive/density-single"
    python3 -B scripts/single-control.py "$archive/density-single" --density --check
    python3 -B scripts/target.py "$archive" > "$archive/Target.md"
fi
python3 -B scripts/roaming.py "$out/roaming" --server "$server"
python3 -B scripts/roaming.py "$out/roaming" --forge "${@:3}"
python3 -B scripts/roaming.py "$out/roaming" --create "$archive/roaming"
python3 -B scripts/roaming.py "$archive/roaming" --check
python3 -B scripts/piglin.py "$out/piglins" "${@:3}"
python3 -B scripts/piglin.py "$out/piglins" --create "$archive/piglins"
python3 -B scripts/piglin.py "$archive/piglins" --check
python3 -B scripts/worker-scale.py "$out/workers" "${@:3}"
python3 -B scripts/worker-scale.py "$out/workers" --create "$archive/workers"
python3 -B scripts/worker-scale.py "$archive/workers" --check
if [[ -d "$archive/single" ]]; then python3 -B scripts/target_chart.py "$archive" --output "$archive/Target.html"; fi
mkdir -p "$archive/overlap"
bash scripts/overlap-bench.sh "$archive/overlap/samples.csv" > "$archive/overlap/summary.csv"
python3 -B scripts/check-overlap.py "$archive/overlap"
mkdir -p "$archive/routes"
bash scripts/route-check.sh "$archive/routes/samples.csv" > "$archive/routes/summary.csv"
python3 -B scripts/check-route.py "$archive/routes"
mkdir -p "$archive/index"
bash scripts/index-bench.sh "$archive/index/samples.csv" > "$archive/index/summary.csv"
python3 -B scripts/check-index.py "$archive/index"
mkdir -p "$archive/terrain"
bash scripts/terrain-bench.sh "$archive/terrain/samples.csv" > "$archive/terrain/summary.csv"
python3 -B scripts/check-terrain.py "$archive/terrain"
bash scripts/budget-matrix.sh > "$archive/budget.csv"
if [[ $(uname -s) == Linux ]] && command -v taskset >/dev/null; then
    for trial in sweep sweep2 sweep3; do
        python3 -B scripts/core-sweep.py "$archive/$trial"
        python3 -B scripts/core-sweep.py "$archive/$trial" --check
    done
fi
for mode in qa off detailed no-sense;do
    extra=()
    if [[ $mode == off ]];then extra+=(-PdisableLive); fi
    if [[ $mode == no-sense ]];then extra+=(-PdisableSense); fi
    if [[ $mode == detailed ]];then extra+=(-PcostSampling); fi
    ./gradlew "${flags[@]}" -PgameTests "${extra[@]}" :forge-1.20.1:runGameTestServer > "$out/$mode.log" 2>&1
    grep -q '^PT_WAVE checks=640 replacements=8 .*faults=0' "$out/$mode.log"
    test "$(grep -c '^PT_NATURAL .*faults=0 mismatches=0' "$out/$mode.log")" -eq 3
    dispatch=true
    if [[ $mode == off ]];then dispatch=false;fi
    grep -q "^PT_GATE checks=256 easyBatches=0 hardDispatch=$dispatch" "$out/$mode.log"
    grep -q '^PT_BATCH workers=2 batches=6 accepted=2 stale=4 queries=768 mismatches=0' "$out/$mode.log"
    grep -q "^PT_CADENCE interval=20 checks=96 dispatch=$dispatch" "$out/$mode.log"
    grep -q '^PT_QUIET isolatedBatches=0 settledBatches=0' "$out/$mode.log"
    grep -q "^PT_ADAPT checks=1024 live=$dispatch .*faults=0 mismatches=0" "$out/$mode.log"
    grep -q "^PT_ISOLATION checks=3072 live=$dispatch .*faults=0 mismatches=0" "$out/$mode.log"
    grep -q "^PT_WORKLOAD live=$dispatch checks=320 .*workload=done ticks=24/24" "$out/$mode.log"
    grep -q "^PT_BOXES .*mismatches=0 command=$dispatch" "$out/$mode.log"
    grep -q "^PT_ROUTES .*mismatches=0 command=$dispatch" "$out/$mode.log"
    grep -q '^PT_SHARED frames=[0-9]* checked=256' "$out/$mode.log"
    grep -q '^PT_INDEX reused=.* mismatches=0' "$out/$mode.log"
    python3 -B scripts/check-terrain.py "$archive/terrain" --game "$out/$mode.log"
    for kind in ORDER BOXES ROUTES DIRECT;do
        grep -q "^PT_BUDGET_${kind} live=$dispatch .*mismatches=0" "$out/$mode.log"
    done
    grep -q "^PT_NETHER live=$dispatch checks=320 .*replaced=1 mismatches=0" "$out/$mode.log"
    indexed=0
    if [[ $dispatch == true ]]; then indexed=32; fi
    grep -qx "PT_CART live=$dispatch checks=32 indexed=$indexed pushed=116 mismatches=0" "$out/$mode.log"
    sensing=$dispatch
    if [[ $mode == no-sense ]];then sensing=false; fi
    grep -q "^PT_SENSE live=$sensing checks=15 .*replaced=1 mismatches=0" "$out/$mode.log"
    grep -q "^PT_GROWTH checks=9 max=514 riding=true crossed=true empty=true .*mismatches=0" "$out/$mode.log"
    grep -q "^PT_LISTS checks=15 .*retained=true" "$out/$mode.log"
    grep -q "All 21 required tests passed" "$out/$mode.log"
done
