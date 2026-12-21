#!/usr/bin/env bash
# Recompute all shipped tables from their archived source logs without starting Minecraft.
set -euo pipefail
if (( $# > 1 )); then echo 'Usage: bash scripts/check-archive.sh [DELIVERED_JAR]' >&2; exit 2;fi
extra=()
if (( $# == 1 ));then extra=("$(realpath "$1")");fi
cd "$(dirname "$0")/.."
# Check the actual files used to compile the controls as well as their timing logs.
current=1.1.0  # Frozen historical evidence, independent of the development version.
release=17  # Last historical Alpha. The shipping JAR is checked separately below.
for control in bench/frozen bench/prior; do
    (cd "$control" && sha256sum -c SHA256SUMS)
done
for (( n=3; n<=release; n++ )); do
    control="bench/prior/a$n"
    (cd "$control" && sha256sum -c SHA256SUMS)
done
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
python3 -B scripts/scale_report.py docs/measurements/1.1.0-alpha.4 --check-qa --jar artifacts/1.1.0-alpha.4/*.jar
python3 -B scripts/crossover.py docs/measurements/1.1.0-alpha.4/cross --check
python3 -B scripts/scale_chart.py --check
sha256sum -c artifacts/1.1.0-alpha.{3,4}/SHA256SUMS
for (( n=5; n<=release; n++ )); do
    version="1.1.0-alpha.$n"
    folder="docs/measurements/$version"
    jar="artifacts/$version/paralleltick-forge-1.20.1-$version.jar"
    grep -qx "PTSCALE,paired$n" "$folder/paired/paired.log"
    python3 -B scripts/vanilla_report.py "$folder/vanilla"
    python3 -B scripts/paired.py "$folder/paired" --check
    python3 -B scripts/qualify.py "$folder" --jar "$jar"
    python3 -B scripts/paired_chart.py "$folder" --check
    if (( n >= 7 )); then python3 -B scripts/phase_report.py "$n" --check;fi
    if (( n >= 9 )); then python3 -B scripts/check-route.py "$folder/routes";fi
    if (( n >= 8 )); then python3 -B scripts/check-overlap.py "$folder/overlap";fi
    if (( n >= 12 )); then python3 -B scripts/check-index.py "$folder/index";fi
    if (( n >= 13 )); then
        for arm in qa off detailed; do
            python3 -B scripts/check-terrain.py "$folder/terrain" --game "$folder/checks/$arm.txt"
        done
    fi
    if (( n >= 8 )); then python3 -B scripts/experiment_chart.py "$n" --check; fi
    sha256sum -c "artifacts/$version/SHA256SUMS"
done
if [[ -d docs/measurements/1.1.0-alpha.6/pilot ]]; then
    python3 -B scripts/paired.py docs/measurements/1.1.0-alpha.6/pilot/paired --check
fi
if (( release >= 9 )); then
    python3 -B scripts/phase_summary.py --check
fi
if (( release >= 10 )); then
    python3 -B scripts/paired.py docs/measurements/1.1.0-alpha.10/pilot/paired --check
    python3 -B scripts/phase_two.py --check
fi
if (( release >= 14 )); then
    data=docs/measurements/1.1.0-alpha.14
    bash scripts/budget-matrix.sh | cmp - "$data/budget.csv"
    python3 -B scripts/paired.py "$data/repeat" --check
    python3 -B scripts/repeat_report.py --check
    for r in 1 2; do
        python3 -B scripts/paired.py "$data/r$r" --rotation "$r" --check
    done
    python3 -B scripts/balanced.py --check
fi
if (( release >= 15 )); then
    data=docs/measurements/1.1.0-alpha.15
    bash scripts/budget-matrix.sh | cmp - "$data/budget.csv"
    for r in 1 2; do
        python3 -B scripts/paired.py "$data/r$r" --rotation "$r" --check
    done
    python3 -B scripts/balanced.py --version 15 --check
    for trial in sweep sweep2 sweep3; do
        python3 -B scripts/core-sweep.py "$data/$trial" --check
    done
    python3 -B scripts/piglin.py "$data/piglins" --check
fi
if (( release >= 16 )); then
    data=docs/measurements/1.1.0-alpha.16
    bash scripts/budget-matrix.sh | cmp - "$data/budget.csv"
    for r in 1 2; do
        python3 -B scripts/paired.py "$data/r$r" --rotation "$r" --check
    done
    python3 -B scripts/balanced.py --version 16 --check
    for trial in sweep sweep2 sweep3; do
        python3 -B scripts/core-sweep.py "$data/$trial" --check
    done
    python3 -B scripts/piglin.py "$data/piglins" --check
    python3 -B scripts/density.py "$data/density" --check
    python3 -B scripts/worker-scale.py "$data/workers" --check
    python3 -B scripts/single-control.py "$data/single" --check
    python3 -B scripts/single-control.py "$data/density-single" --density --check
    python3 -B scripts/target.py "$data" --check
    python3 -B scripts/target_chart.py "$data" --check
    python3 -B scripts/check-target-controls.py "$data"
fi
if (( release >= 17 )); then
    data=docs/measurements/1.1.0-alpha.17
    bash scripts/budget-matrix.sh | cmp - "$data/budget.csv"
    for r in 1 2; do
        python3 -B scripts/paired.py "$data/r$r" --rotation "$r" --check
    done
    python3 -B scripts/balanced.py --version 17 --check
    python3 -B scripts/sense_report.py "$data" --check
    python3 -B scripts/core-mask.py --selftest
    python3 -B scripts/core-mask.py --check "$data"
    python3 -B scripts/sense_audit.py "$data/sense-audit.log" --check
    python3 -B scripts/density.py "$data/reverse" --check --reverse
    for trial in sweep sweep2 sweep3; do
        python3 -B scripts/core-sweep.py "$data/$trial" --check
    done
    python3 -B scripts/piglin.py "$data/piglins" --check
    python3 -B scripts/density.py "$data/density" --check
    python3 -B scripts/worker-scale.py "$data/workers" --check
    python3 -B scripts/single-control.py "$data/single" --check
    python3 -B scripts/single-control.py "$data/density-single" --density --check
    python3 -B scripts/target.py "$data" --check
    python3 -B scripts/target_chart.py "$data" --check
    python3 -B scripts/check-target-controls.py "$data"
fi

data="docs/measurements/$current"
jar="artifacts/$current/paralleltick-forge-1.20.1-$current.jar"
if (( ${#extra[@]} == 1 ));then
    if [[ ${extra[0]} == *-1.1.0.jar ]];then jar="${extra[0]}"
    else
        release_version=$(sed -n 's/^modVersion=//p' gradle.properties)
        cmp "${extra[0]}" "artifacts/$release_version/paralleltick-forge-1.20.1-$release_version.jar"
    fi
fi
python3 -B scripts/qualify.py "$data" --jar "$jar"
python3 -B scripts/vanilla_report.py "$data/vanilla"
python3 -B scripts/paired.py "$data/paired" --check
for r in 1 2; do
    python3 -B scripts/paired.py "$data/r$r" --rotation "$r" --check
done
python3 -B scripts/balanced.py --version 18 --check
python3 -B scripts/single-control.py "$data/single" --check
python3 -B scripts/single-control.py "$data/density-single" --density --check
python3 -B scripts/density.py "$data/density" --check
python3 -B scripts/density.py "$data/reverse" --reverse --check
python3 -B scripts/roaming.py "$data/roaming" --check
python3 -B scripts/roaming.py "$data/profile/continuous.log" --endurance
python3 -B scripts/piglin.py "$data/piglins" --check
python3 -B scripts/sense_report.py "$data" --check
python3 -B scripts/sense_audit.py "$data/sense-audit.log" --check
python3 -B scripts/worker-scale.py "$data/workers" --check
python3 -B scripts/core-mask.py --check "$data"
for trial in sweep sweep2 sweep3;do python3 -B scripts/core-sweep.py "$data/$trial" --check;done
bash scripts/budget-matrix.sh | cmp - "$data/budget.csv"
python3 -B scripts/check-overlap.py "$data/overlap"
python3 -B scripts/check-route.py "$data/routes"
python3 -B scripts/check-index.py "$data/index"
for arm in qa off detailed no-sense;do
    python3 -B scripts/check-terrain.py "$data/terrain" --game "$data/checks/$arm.txt"
done
python3 -B scripts/target.py "$data" --check
python3 -B scripts/target_chart.py "$data" --check
python3 -B scripts/check-target-controls.py "$data"
python3 -B scripts/release_metrics.py --check
python3 -B scripts/delivery.py --check
sha256sum -c "artifacts/$current/SHA256SUMS"
python3 -B scripts/verify-release.py 1.1.1
python3 -B scripts/verify-release.py 1.2.0
python3 -B scripts/verify-release.py 1.3.0
