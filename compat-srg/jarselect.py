"""Place either the unchanged release, no mod, or a separate fixture copy."""
from hashlib import sha256
from pathlib import Path
import shutil
import sys
import zipfile

lab, jar, mods = map(Path, sys.argv[1:4])
mode = sys.argv[4]
with zipfile.ZipFile(lab) as z:
    if mode == "overlay":
        name = mods / jar.name
        shutil.copyfile(jar, name)
        # A distinct test mod would change the compatibility decision. Append
        # tests and a room to a private copy. Preserve every original entry.
        prefixes = ("dev/paralleltick/gametest/BrainPlanGameTest", "dev/paralleltick/gametest/SpatialGameTest", "dev/paralleltick/gametest/BudgetChecks",
                    "dev/ptlab/LiveLab", "dev/paralleltick/gametest/RedstoneGameTest", "data/")
        with zipfile.ZipFile(name, "a") as output:
            for file in z.namelist():
                if file.startswith(prefixes) and not file.endswith("/"):
                    if file in output.namelist():
                        raise SystemExit(f"Test collides with release entry {file}")
                    output.writestr(z.getinfo(file), z.read(file))
        with zipfile.ZipFile(name) as a, zipfile.ZipFile(jar) as b:
            if not all(a.read(f) == b.read(f) for f in b.namelist()):
                raise SystemExit("Release content changed when adding test classes")
            print("ORIGINAL", sha256(jar.read_bytes()).hexdigest(), "unchanged entries",
                  len(b.namelist()), "test entries", len(a.namelist()) - len(b.namelist()))
    elif mode == "baseline":
        with zipfile.ZipFile(mods / lab.name, "w") as output:
            for file in z.namelist():
                if not any(key in file for key in ("SessionGameTest","BrainPlanGameTest","SpatialGameTest","BudgetChecks")):
                    output.writestr(z.getinfo(file), z.read(file))
    elif mode == "separate":
        shutil.copyfile(jar, mods / jar.name)
        with zipfile.ZipFile(mods / lab.name, "w") as output:
            for file in z.namelist():
                if "BrainPlanGameTest" not in file and "SpatialGameTest" not in file and "BudgetChecks" not in file:
                    output.writestr(z.getinfo(file), z.read(file))
    else:
        raise SystemExit("Unknown test configuration")
