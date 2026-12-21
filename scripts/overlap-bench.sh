#!/usr/bin/env bash
set -euo pipefail
if (( $# > 1 )); then echo 'Usage: bash scripts/overlap-bench.sh [new-raw-file.csv]' >&2; exit 2; fi
args=()
if (( $# == 1 )); then args=("$(realpath -m "$1")"); fi
cd "$(dirname "$0")/.."
out=$(mktemp -d "${TMPDIR:-/tmp}/pt-overlap.XXXXXXXX")
trap 'rm -rf "$out"' EXIT
javac -encoding UTF-8 --release 17 -Xlint:all -Werror -d "$out" \
  core/src/main/java/dev/paralleltick/core/live/SharedWorkers.java \
  forge-1.20.1/src/gameTest/java/dev/paralleltick/gametest/BoxBatch.java \
  core/src/main/java/dev/paralleltick/core/collision/OverlapBatch.java core/src/main/java/dev/paralleltick/core/collision/OverlapIndex.java bench/OverlapBench.java
java -Xms256m -Xmx256m -Xbatch -XX:ActiveProcessorCount=4 -cp "$out" \
  dev.paralleltick.gametest.OverlapBench "${args[@]}"
