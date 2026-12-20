#!/usr/bin/env bash
# Recompute all shipped tables from their archived source logs without starting Minecraft.
set -euo pipefail
if (( $# > 1 )); then echo 'Usage: bash scripts/check-archive.sh [DELIVERED_JAR]' >&2; exit 2;fi
extra=(--jar artifacts/1.1.0-alpha.4/paralleltick-forge-1.20.1-1.1.0-alpha.4.jar)
if (( $# == 1 ));then extra=(--jar "$(realpath "$1")");fi
cd "$(dirname "$0")/.."
m=docs/measurements/1.1.0-alpha.3
for n in 1 2; do
    python3 -B scripts/verify.py "docs/measurements/1.1.0-alpha.$n"
done
python3 -B scripts/verify.py "$m" --jar artifacts/1.1.0-alpha.3/*.jar
python3 -B scripts/verify.py "$m/pilot/short"
python3 -B scripts/tail-report.py "$m/tail"
python3 -B scripts/tail-report.py "$m/pilot/tail" --pilot
cmp "$m/pilot/tail/alpha2.log" "$m/tail/alpha2.log"
for group in vanilla previous; do
    for version in 1 2; do
        cmp "$m/$group.log" "docs/measurements/1.1.0-alpha.$version/$group.log"
    done
    cmp "$m/$group.log" "$m/pilot/short/$group.log"
done
python3 -B scripts/report.py --check
python3 -B scripts/scale_report.py docs/measurements/1.1.0-alpha.4 --check-qa "${extra[@]}"
python3 -B scripts/crossover.py docs/measurements/1.1.0-alpha.4/cross --check
python3 -B scripts/scale_chart.py --check
sha256sum -c artifacts/1.1.0-alpha.{3,4}/SHA256SUMS
