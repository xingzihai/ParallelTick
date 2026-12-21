#!/usr/bin/env bash
# Offline, isolated research harness. Does not install a mod or start a game/server.
set -euo pipefail
if [[ $# != 1 ]]; then echo 'usage: bash run.sh NEW_RESULTS_DIRECTORY' >&2; exit 2; fi
: "${SERVER:?official Minecraft 1.20.1 server jar}"
: "${ASM:?absolute ASM 9.8 and asm-tree 9.8 classpath}"
: "${MC:?official-mapped Forge 47.4.10 dev jar}"
: "${MODS:?directory with the four compatibility test jars}"
root=$(cd "$(dirname "$0")/../.." && pwd)
base=${BASE:-"$root"}
old="$base/artifacts/1.2.0/paralleltick-forge-1.20.1-1.2.0.jar"
current="$base/artifacts/1.3.0/paralleltick-forge-1.20.1-1.3.0.jar"
dest=$(realpath -m "$1")
mkdir "$dest"
work=$(mktemp -d "${TMPDIR:-/tmp}/pte.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
verify() { printf '%s  %s\n' "$1" "$2" | sha256sum -c --quiet -; }
verify 3af73a9dc5a102e38147946360dd27d4d70bae7055bf91cf2151cd5d121b79e0 "$SERVER"
verify 4bacf0b86aa7357e1aa6a744e2a86b8a4bda223d3796e772b5a727a7a87d119b "$old"
verify cd299c042286450c357d4c4484212966951ecd360604599848e037b44e202e0c "$current"
unzip -p "$SERVER" META-INF/versions/1.20.1/server-1.20.1.jar > "$work/server.jar"
verify 80db52b203ac5de6e5fc1c5082259df440fb2b5390b4c61d474e8fbc63cc41f5 "$work/server.jar"
mods=("$MODS/create-1.20.1-6.0.8.jar" "$MODS/ferritecore-6.0.1-forge.jar"
      "$MODS/modernfix-forge-5.28.14+mc1.20.1.jar" "$MODS/twilightforest-1.20.1-4.3.2508-universal.jar")
sha256sum "$SERVER" "$MC" "$old" "$current" "${mods[@]}" | sed -E 's|  .*/|  |' > "$dest/inputs.txt"
cd "$root/research/ordered-lab"
mkdir "$work/classes" "$dest/kernel"
javac --release 17 -Xlint:all -Werror -proc:none -cp "$ASM" -d "$work/classes" src/*.java
cp="$work/classes:$ASM"
java -Xmx512m -cp "$cp" lab.Effects "vanilla=$work/server.jar" "forge=$MC" "pt120=$old" "pt130=$current" \
    "create=${mods[0]}" "ferritecore=${mods[1]}" "modernfix=${mods[2]}" "twilightforest=${mods[3]}" > "$dest/coverage.csv"
java -cp "$cp" lab.Focus "$MC" > "$dest/focus.csv"
java -ea -cp "$cp" lab.TraceTest > "$dest/checks.txt"
bash "$root/scripts/check-core.sh" > "$dest/core.txt"
javac -proc:none --release 17 -d "$work/classes" "$root/bench/KernelBench.java"
java -Xbatch -Xms512m -Xmx512m -cp "$work/classes" KernelBench "$old" "$current" "$dest/kernel"
for phase in forward reverse; do
    java -ea -Xbatch -Xms512m -Xmx512m -cp "$cp:$work/server.jar" lab.Geometry "$phase" \
       > "$dest/$phase.csv" 2>> "$dest/checks.txt"
done
python3 -B report.py "$dest" > "$dest/summary.csv"
(cd "$dest"; find . -type f ! -name SHA256SUMS | LC_ALL=C sort | xargs sha256sum > SHA256SUMS)
