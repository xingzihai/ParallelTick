#!/usr/bin/env bash
set -euo pipefail
if (( $# > 1 )); then echo 'Usage: bash scripts/route-check.sh [new-raw-file.csv]' >&2; exit 2; fi
args=()
if (( $# == 1 )); then args=("$(realpath -m "$1")"); fi
cd "$(dirname "$0")/.."
out=$(mktemp -d "${TMPDIR:-/tmp}/pt-route.XXXXXXXX")
trap 'rm -rf "$out"' EXIT
javac -encoding UTF-8 --release 17 -Xlint:all -Werror -d "$out" \
    core/src/main/java/dev/paralleltick/core/live/SharedWorkers.java \
    core/src/main/java/dev/paralleltick/core/navigation/*.java bench/RouteBench.java
java -Xms192m -Xmx192m -Xbatch -XX:ActiveProcessorCount=4 -cp "$out" \
    dev.paralleltick.bench.RouteBench "${args[@]}"
