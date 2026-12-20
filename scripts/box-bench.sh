#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
out=$(mktemp -d "${TMPDIR:-/tmp}/ptbox.XXXXXXXX")
trap 'rm -rf "$out"' EXIT
javac -encoding UTF-8 --release 17 -Xlint:all -Werror -d "$out" \
  forge-1.20.1/src/gameTest/java/dev/paralleltick/gametest/BoxBatch.java bench/BoxBench.java
java -Xms512m -Xmx512m -Xbatch -XX:ActiveProcessorCount=4 -cp "$out" dev.paralleltick.gametest.BoxBench
