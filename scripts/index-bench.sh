#!/usr/bin/env bash
set -euo pipefail
if (( $# > 1 )); then echo 'Usage: bash scripts/index-bench.sh [new-raw-file.csv]' >&2; exit 2; fi
args=()
if (( $# == 1 )); then args=("$(realpath -m "$1")"); fi
cd "$(dirname "$0")/.."
out=$(mktemp -d "${TMPDIR:-/tmp}/pt-index.XXXXXXXX")
trap 'rm -rf "$out"' EXIT
javac -encoding UTF-8 --release 17 -Xlint:all -Werror -d "$out" \
  -sourcepath core/src/main/java bench/IndexBench.java
java -Xms256m -Xmx256m -Xbatch -XX:ActiveProcessorCount=4 -cp "$out" \
  -Dindex.warm="${INDEX_WARM:-72}" -Dindex.samples="${INDEX_SAMPLES:-240}" \
  dev.paralleltick.benchmark.IndexBench "${args[@]}"
