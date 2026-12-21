#!/usr/bin/env bash
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
repo=$(realpath "$here/../..")
dev=$repo/forge-1.20.1
suite=$repo/compat-srg
cpfile=${PT_CPFILE:-"$dev/build/classpath/forge-1.20.1_runGameTestServer_minecraftClasspath.txt"}
mappings=${PT_MAP:-"$dev/build/createMcpToSrg/output.tsrg"}
mapped=$(head -1 "$cpfile")
cache=${mapped%/minecraft_user_repo/*}
srg="$cache/minecraft_user_repo/net/minecraftforge/forge/1.20.1-47.4.10/forge-1.20.1-47.4.10-srg.jar"
ud="$cache/maven_downloader/net/minecraftforge/forge/1.20.1-47.4.10/forge-1.20.1-47.4.10-userdev.jar"
fart="$cache/maven_downloader/net/minecraftforge/ForgeAutoRenamingTool/1.0.6/ForgeAutoRenamingTool-1.0.6-all.jar"
mkdir "$1"
cd "$1"
python3 "$suite/prep.py" "$cpfile" "$srg" "$ud" "$PWD"
mkdir -p assay/classes/{META-INF,data/paralleltick/structures} mods
cp "$dev"/src/gameTest/resources/data/paralleltick/structures/test_room.nbt assay/classes/data/paralleltick/structures/
cat >assay/classes/META-INF/mods.toml <<'END'
modLoader="javafml"
loaderVersion="[47,48)"
license="All rights reserved"
[[mods]]
modId="ptlab"
version="1.0.0"
displayName="R1 Test Fixture"
END
echo '{"pack":{"description":"Private tests","pack_format":15}}' >assay/classes/pack.mcmeta
cp=$(paste -sd: "$cpfile")
javac -proc:none --release 17 -cp "$cp" -d assay/classes "$here"/{LiveLab,FixtureMod,Arena}.java
java -cp "$cp" "$suite/src/FixTestNames.java"
jar --create --file assay/test-named.jar -C assay/classes .
java -Xmx512m -jar "$fart" --input assay/test-named.jar --output assay/ptlab.jar \
    --map "$mappings" --lib "$mapped" --threads 2 >assay/remap.log 2>&1
bare=false
case "$2" in
    forge) cp assay/ptlab.jar mods/; bare=true ;;
    1.2.0|1.3.0)
        python3 - "$repo"/artifacts/"$2"/*.jar <<'PY'
import hashlib,pathlib,sys,zipfile,shutil
p=pathlib.Path(sys.argv[1])
out=shutil.copyfile(p,'mods/'+p.name)
with zipfile.ZipFile(out,'a') as z,zipfile.ZipFile('assay/ptlab.jar') as f:
    for n in f.namelist():
        if n.startswith(('data/','dev/ptlab/Arena','dev/ptlab/LiveLab')) and not n.endswith('/'):
            assert n not in z.namelist()
            z.writestr(n,f.read(n))
with zipfile.ZipFile(p) as a,zipfile.ZipFile(out) as z:
    assert all(z.read(n)==a.read(n) for n in a.namelist())
print(p.name,hashlib.sha256(p.read_bytes()).hexdigest())
PY
        ;;
    *) exit 2 ;;
esac
cat > server.properties <<'END'
level-seed=0
level-type=minecraft:flat
generate-structures=false
generator-settings={"biome":"minecraft:plains","layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:dirt","height":2},{"block":"minecraft:grass_block","height":1}]}
END
timeout 240 java -Dr1.reverse="$3" -Dr1.forge="$bare" @args.txt >server.log 2>&1 || { tail -35 server.log; exit 1; }
test "$(wc -l <ticks.csv)" = 1261
grep -E 'R1_OK|live=' server.log
