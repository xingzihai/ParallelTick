"""Use Forge's headless userdev GameTest launcher with its SRG runtime."""
import json
from pathlib import Path
import sys
import zipfile

cp_file, srg, userdev, out = map(Path, sys.argv[1:])
paths = [Path(f) for f in cp_file.read_text().splitlines()]
if not paths or not paths[0].name.startswith("forge-1.20.1-47.4.10_mapped_official_"):
    raise SystemExit("Run the standard 1.20.1 Forge GameTest task before this suite")
paths[0] = srg
for path in paths:
    if not path.is_file() or not path.is_absolute():
        raise SystemExit(f"GameTest dependency unavailable: {path}")
with zipfile.ZipFile(userdev) as archive:
    data = json.loads(archive.read("config.json"))
modules = []
for coordinate in data["modules"]:
    group, artifact, version = coordinate.split(":")
    jar = next(path for path in paths if path.name == artifact + "-" + version + ".jar")
    modules.append(str(jar))
run = data["runs"]["gameTestServer"]
if run["args"][:2] != ["--launchTarget", "forgegametestserveruserdev"]:
    raise SystemExit("Unexpected launch target")
args = ["-Dforge.enabledGameTestNamespaces=paralleltick", "-Dforge.logging.console.level=info",
        "-Xmx1700m", "-Xms256m", "-XX:ActiveProcessorCount=4", "-Djava.awt.headless=true"]
for prop, value in run["props"].items():
    if prop == "legacyClassPath.file":
        args.append("-DlegacyClassPath=" + ":".join(map(str, paths)))
    else:
        args.append("-D" + prop + "=" + value)
args.extend(":".join(modules) if arg == "{modules}" else arg for arg in run["jvmArgs"])
args.append(run["main"])
args.extend(run["args"])
# Quote argument boundaries, including reference paths containing spaces.
(out / "args.txt").write_text("".join(json.dumps(item, ensure_ascii=False) + "\n" for item in args))
