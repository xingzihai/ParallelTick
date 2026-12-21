#!/usr/bin/env bash
# In the project root, with JDK 17, after standard Forge GameTests have run.
set -euo pipefail
if (( $# < 3 ));then
  echo 'verify.sh RELEASE_JAR MODS_DIRECTORY EMPTY_NEW_DIRECTORY [active|off|deep|separate|baseline|previous|pack|create|twilightforest|ferritecore|modernfix ...]' >&2
  exit 2
fi
suite=$(cd "$(dirname "$0")" && pwd)
jarfile=$(realpath "$1")
repo="$PWD"
dev="$repo/forge-1.20.1"
previous="$repo/bench/frozen/paralleltick-forge-1.20.1-1.0.0.jar"
sources=$(realpath "$2")
out=$(realpath -m "$3")
shift 3
if (( $# == 0 ));then
  set -- active off deep separate baseline previous pack
fi
test -r "$jarfile"
[[ -f "$dev/build.gradle" ]]
cpfile=${PT_CPFILE:-"$dev/build/classpath/forge-1.20.1_runGameTestServer_minecraftClasspath.txt"}
mappings=${PT_MAP:-"$dev/build/createMcpToSrg/output.tsrg"}
[[ -s "$cpfile" && -s "$mappings" ]]
cpfile=$(realpath "$cpfile")
mappings=$(realpath "$mappings")
mapped=$(head -1 "$cpfile")
cache=${mapped%/minecraft_user_repo/*}
[[ -d "$cache/minecraft_user_repo" && -s "$mapped" ]]
srg="$cache/minecraft_user_repo/net/minecraftforge/forge/1.20.1-47.4.10/forge-1.20.1-47.4.10-srg.jar"
ud="$cache/maven_downloader/net/minecraftforge/forge/1.20.1-47.4.10/forge-1.20.1-47.4.10-userdev.jar"
fart="$cache/maven_downloader/net/minecraftforge/ForgeAutoRenamingTool/1.0.6/ForgeAutoRenamingTool-1.0.6-all.jar"
[[ -s "$srg" && -s "$ud" && -s "$fart" ]]
[[ -z "${MOD_CLASSES:-}" && -z "${MCP_MAPPINGS:-}" ]] || { echo 'Expected standalone terminal environment' >&2; exit 1; }
mkdir -p "$(dirname "$out")"
mkdir "$out"
cd "$out"
python3 "$suite/prep.py" "$cpfile" "$srg" "$ud" "$out"
mkdir -p assay/classes/META-INF assay/classes/data/paralleltick/structures
src="$dev/src/gameTest/java/dev/paralleltick/gametest"
cp "$dev/src/gameTest/resources/data/paralleltick/structures/test_room.nbt" assay/classes/data/paralleltick/structures/
cp "$suite/src/ptlab.mixins.json" assay/classes/
cat > assay/classes/META-INF/mods.toml <<'END'
modLoader="javafml"
loaderVersion="[47,48)"
license="All rights reserved"
[[mods]]
modId="ptlab"
version="1.0.0"
displayName="ParallelTick Compatibility Lab"
END
echo '{"pack":{"description":"Private compatibility tests","pack_format":15}}' >assay/classes/pack.mcmeta
cp=$(paste -sd: "$cpfile")
javac -proc:none --release 17 -cp "$cp:$jarfile" -d assay/classes "$src/SessionGameTest.java" \
      "$src/BrainPlanGameTest.java" "$src/SpatialGameTest.java" "$src/BudgetChecks.java" "$src/RedstoneGameTest.java" "$suite"/src/{LiveLab,Compat,LimitGenerated}.java
java -cp "$cp" "$suite/src/FixTestNames.java"
jar --create --file assay/test-named.jar -C assay/classes .
java -Xmx512m -jar "$fart" --input assay/test-named.jar --output assay/ptlab.jar \
      --map "$mappings" --lib "$mapped" --threads 2 >assay/remap.log 2>&1
for variant in "$@";do
  echo "Launching $variant"
  mode=separate
  baseline=false
  deep=false
  active=false
  off=false
  plugins=()
  candidate="$jarfile"
  case "$variant" in
    active) mode=overlay; active=true ;;
    off) mode=overlay; off=true ;;
    deep) deep=true ;;
    separate) ;;
    baseline|pack|previous)
      plugins=(modernfix ferritecore create twilightforest)
      if [[ $variant == baseline ]]; then mode=baseline; baseline=true; fi
      if [[ $variant == previous ]]; then candidate="$previous"; fi
      ;;
    create|twilightforest|ferritecore|modernfix) plugins=("$variant") ;;
    *) echo "Unsupported variant $variant" >&2; exit 2 ;;
  esac
  mkdir "$variant" "$variant/mods"
  python3 "$suite/jarselect.py" assay/ptlab.jar "$candidate" "$variant/mods" "$mode" | tee "$variant/sources.txt"
  mods=ptlab
  if [[ $mode == overlay ]]; then mods=paralleltick; fi
  if [[ $mode == separate ]]; then mods=paralleltick,ptlab; fi
  for id in "${plugins[@]}"; do
     file=$(awk -v id="$id-" 'index($2,id) == 1 {print $2}' "$suite/mods.sha256")
     [[ -n "$file" && "$file" != *'/'* ]]
     cp "$sources/$file" "$variant/mods/$file"
     (cd "$variant/mods"; awk -v file="$file" '$2==file' "$suite/mods.sha256" | sha256sum -c -)
     mods="$mods,$id"
  done
  (
    cd "$variant"
    mkdir config
    echo "versionCheck = false" > config/fml.toml
    cat > server.properties <<'END'
level-seed=0
level-type=minecraft:flat
generate-structures=false
generator-settings={"biome":"minecraft:plains","layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:dirt","height":2},{"block":"minecraft:grass_block","height":1}]}
END
    sha256sum mods/* > checksums.txt
    args=()
    if [[ $mods == *,create* ]];then args=(--mixin.config ptlab.mixins.json); fi
    timeout 240s java "-Dptlab.active=$active" "-Dptlab.baseline=$baseline" "-Dptlab.mods=$mods" \
        "-Dparalleltick.disableLive=$off" "-Dparalleltick.deepProfile=$deep" \
        "@$out/args.txt" "${args[@]}" > run.log 2>&1 || { tail -25 run.log; exit 1; }
    python3 "$suite/check.py" "$variant" "$candidate" | tee measurements.txt
  )
done
