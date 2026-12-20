#!/usr/bin/env bash
# Keep both algorithms in one JVM. Only the old package declaration is changed.
set -euo pipefail
cd "$(dirname "$0")/.."
out=$(mktemp -d "${TMPDIR:-/tmp}/rank.XXXXXXXX")
trap 'rm -rf "$out"' EXIT
(cd bench/prior/a3 && sha256sum --quiet -c SHA256SUMS)
sed 's/^package dev.paralleltick.core.live;/package old;/' bench/prior/a3/Prediction.java > "$out/Prediction.java"
javac --release 17 -encoding UTF-8 -d "$out" "$out/Prediction.java" \
    core/src/main/java/dev/paralleltick/core/live/Prediction.java bench/RankBench.java
java -Xbatch -XX:ActiveProcessorCount=4 -Xms256m -Xmx256m -cp "$out" RankBench
