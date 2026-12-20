#!/usr/bin/env bash
# 1.1 qualification. Run measured controls sequentially in independent JVMs.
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
mkdir -p "$(dirname "$out")"
mkdir "$out"
cd "$root"
(cd bench/prior && sha256sum -c SHA256SUMS)
(cd bench/frozen && sha256sum -c SHA256SUMS)
flags=(--no-daemon --console=plain)
if [[ ${3:-} == --offline ]];then flags+=(--offline -x downloadAssets -x extractNatives);fi
./gradlew "${flags[@]}" clean build |& tee "$out/build.log"
cp forge-1.20.1/build/libs/paralleltick-forge-*.jar "$out/"
python3 -B scripts/scale.py "$out/scale" --server "$server" "${@:3}"
python3 -B scripts/scale_report.py "$out/scale" --create "$out/results"
cp -r forge-1.20.1/build/reports/benchmark "$out/results/core"
python3 -B scripts/scale_report.py "$out/results" --jar "$out"/paralleltick-forge-*.jar
python3 -B scripts/crossover.py "$out/comparison" "${@:3}"
python3 -B scripts/crossover.py "$out/comparison" --create "$out/results/cross"
bash scripts/rank-check.sh > "$out/results/rank.csv"
for mode in live off;do
    extra=()
    if [[ $mode == off ]];then extra+=(-PdisableLive); fi
    ./gradlew "${flags[@]}" -PgameTests "${extra[@]}" :forge-1.20.1:runGameTestServer > "$out/$mode-qa.log" 2>&1
    grep -q '^PT_WAVE checks=640 replacements=8 .*faults=0' "$out/$mode-qa.log"
    dispatch=true
    if [[ $mode == off ]];then dispatch=false;fi
    grep -q "^PT_GATE checks=256 easyBatches=0 hardDispatch=$dispatch" "$out/$mode-qa.log"
    grep -q '^PT_BATCH workers=2 batches=6 accepted=2 stale=4 queries=768 mismatches=0' "$out/$mode-qa.log"
    grep -q "^PT_CADENCE interval=20 checks=96 dispatch=$dispatch" "$out/$mode-qa.log"
    grep -q '^PT_QUIET isolatedBatches=0 settledBatches=0' "$out/$mode-qa.log"
    grep -q 'All 11 required tests passed' "$out/$mode-qa.log"
done
