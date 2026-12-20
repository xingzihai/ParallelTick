#!/usr/bin/env bash
# Run a GameTest with the original 1.20.1 server classes, without a mod loader.
set -euo pipefail
if (( $# != 2 )); then
    echo "Usage: $0 /path/to/1.20.1/server.jar NEW_RESULT_DIR" >&2
    exit 2
fi
src="$(cd "$(dirname "$0")" && pwd)"
mkdir -- "$2"
out="$(cd "$2" && pwd)"
work="$(mktemp -d "$out/temp.XXXXXXXX")"
trap 'rm -rf -- "$work"' EXIT
trap 'exit 130' INT TERM
mkdir "$work/lib" "$work/classes" "$work/test-classes" "$work/temp"
python3 - "$1" "$work/lib" <<'PYTHON'
from hashlib import sha256
from pathlib import Path
from sys import argv
from zipfile import ZipFile

bundle, target = map(Path, argv[1:])
if sha256(bundle.read_bytes()).hexdigest() != '3af73a9dc5a102e38147946360dd27d4d70bae7055bf91cf2151cd5d121b79e0':
    raise SystemExit("Expected an unmodified Mojang 1.20.1 server bundle")
with ZipFile(bundle) as server:
    for group in ('versions', 'libraries'):
        for row in server.read(f'META-INF/{group}.list').decode().splitlines():
            digest, _, name = row.split('\t')
            content = server.read(f'META-INF/{group}/{name}')
            if sha256(content).hexdigest() != digest:
                raise SystemExit(f"Unexpected checksum for {name}")
            with (target / Path(name).name).open('xb') as dest:
                dest.write(content)
PYTHON
# The project's own test template. No loader code or mods on the classpath.
benchmark="$src/../forge-1.20.1/src/benchmark"
mkdir -p "$work/world/generated/minecraft/structures"
cp "$benchmark/resources/data/ptbenchmark/structures/test_room.nbt" "$work/world/generated/minecraft/structures/test_room.nbt"
cd "$work"
javac --release 17 -encoding UTF-8 -d classes "$src/Launcher.java"
javac --release 17 -proc:none -encoding UTF-8 -cp 'lib/*' -d test-classes \
  "$src/VanillaBench.java" "$benchmark/java/dev/paralleltick/benchmark/TickSeries.java" "$benchmark/java/dev/paralleltick/benchmark/Cost.java"
timeout 300 java -Xms512m -Xmx1G -XX:ActiveProcessorCount=4 -Xbatch -Djava.io.tmpdir="$work/temp" \
  -cp 'classes:lib/*' bench.Launcher |& tee "$out/server.log"
test -s vanilla.csv
test -s samples.csv
test "$(wc -l < samples.csv)" -eq 607
mv vanilla.csv samples.csv "$out/"
