#!/usr/bin/env sh
# Only a JDK 17+ is required. No Gradle, network or Minecraft files are used.
set -eu
cd "$(dirname "$0")/.."
out=$(mktemp -d "${TMPDIR:-/tmp}/paralleltick.XXXXXXXX")
trap 'rm -rf "$out"' EXIT
find core/src/main/java core/src/test/java -name '*.java' -print > "$out/sources.txt"
javac -encoding UTF-8 --release 17 -Xlint:all -Werror -d "$out" @"$out/sources.txt"
for suite in profile.TickAnalysisTest live.StaleWaveTest live.DistancePartitionTest live.WorkBudgetTest collision.OverlapIndexTest live.SharedWorkersTest navigation.TerrainRevisionTest navigation.RoutePredictionsTest collision.OverlapBatchTest live.PredictionTest client.FrameWindowTest compat.CompatibilityTest probe.ProbeTest probe.StableOrderTest runtime.SessionTest profile.TimingsTest profile.ShadowVerifierTest profile.SnapshotCheckTest; do
    java -ea -cp "$out" "dev.paralleltick.core.$suite"
done
