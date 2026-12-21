#!/usr/bin/env bash
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
src="$here/../../vanilla-bench"
out=$(realpath -m "$1")
mkdir "$out"
cd "$out"
mkdir lib classes test-classes world -p world/generated/minecraft/structures
python3 - "$SERVER" lib <<'PY'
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
PY
cp "$src"/../forge-1.20.1/src/benchmark/resources/data/ptbenchmark/structures/test_room.nbt world/generated/minecraft/structures/
javac --release 17 -d classes "$src/Launcher.java"
javac --release 17 -proc:none -cp 'lib/*' -d test-classes "$here"/{Arena,VanillaBench}.java
opts=()
if [[ $2 != plain ]];then
    javac --release 17 -cp "$ASM" -d classes "$here"/{Probe,Meter}.java
    echo 'Premain-Class: profile.Probe' >manifest
    jar cfm probe.jar manifest -C classes profile
    opts+=("-javaagent:probe.jar=$2")
fi
timeout 240 java -Xms512m -Xmx1600m -XX:ActiveProcessorCount=4 -Dr1.reverse="$3" "${opts[@]}" \
  -cp "classes:lib/*:$ASM" bench.Launcher >server.log 2>&1 || { tail -40 server.log; exit 1; }
test "$(wc -l < ticks.csv)" = 1261
grep R1_OK server.log
