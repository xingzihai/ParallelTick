"""Validate one isolated SRG compatibility run. Emit only the portable markers."""
from hashlib import sha256
from pathlib import Path
import re
import sys

case, jar = sys.argv[1:]
text = Path("run.log").read_text(encoding="utf8", errors="replace")
markers = re.findall(r"\bPT_[A-Z]+ [^\n\r]+", text)
overlay = case in ("active", "off")
base = case == "baseline"
group = case in ("pack", "baseline", "previous")
count = 6 if overlay else 3 if base else 6


def require(ok, note):
    if not ok:
        raise SystemExit(f"{case} did not pass {note}. Inspect run.log.")


def one(key):
    values = [row for row in markers if row.startswith(key + " ")]
    require(len(values) == 1, key)
    return values[0]


require(text.count(f"All {count} required tests passed") == 1, "test count")
require("Mixin apply failed paralleltick." not in text, "ParallelTick mixin failure")
require(not re.search(r"Failed to start the minecraft server|GAME TESTS FAILED|[1-9]\d* required tests? failed", text), "process completion")
require(one("PT_TRACE") == "PT_TRACE ticks=100 count=64 move=30 replace=60 overlap=80 orderHash=526cf3e05aaa1785", "candidate trace")
require(one("PT_REDSTONE") == "PT_REDSTONE ticks=40 hopper=0 barrel=4 transferTicks=9,17,25,37 pistonExtendedAt8=true pistonRetractedAt16=true", "redstone")
if overlay:
    enabled = str(case == "active").lower()
    require(one("PT_SECTIONS")=="PT_SECTIONS checks=14739 wide=true mismatches=0","section traversal")
    for key in ("PT_PUSH","PT_POI","PT_BRAIN"):
        require("live="+enabled+" " in one(key) and one(key).endswith("mismatches=0"),key)
if not base:
    status = one("PT_LABSTATUS")
    require("live=" + str(case == "active").lower() in status, "live policy")
    require("ParallelTick L4 session closed" in text, "shutdown")
    if case != "previous":
        reason = {"active": "verified", "off": "jvm-off", "deep": "deep-profile"}.get(case, "unverified-mods")
        require("reason=" + reason in status and "faults=0" in status, "compatibility reason")
        if case != "active":
            require("applied=0 submitted=0" in status and "orderThreads=0" in status, "worker shutdown")
    if case == "active":
        require(re.search(r"\bapplied=[1-9]\d*\b", status) and re.search(r"\brejected=[1-9]\d*\b", status)
                and "faults=0" in status, "accepted and rejected work")
    if not overlay:
        require("profile=done" in one("PT_PROFILE") and "profile=done" in one("PT_EXPIRY")
                and "profile=done" in one("PT_DENSE"), "bounded profiling")
        if case == "deep":
            require("detail=deep" in status and "matched=20 " in one("PT_DENSE"), "deep sampling")
if not overlay:
    mods = one("PT_COMPAT").split("mods=", 1)[1].split(",")
    require(("ptlab@1.0.0" in mods) and ("minecraft@1.20.1" in mods) and ("forge@47.4.10" in mods), "mod inventory")
    require(any(m.startswith("paralleltick@") for m in mods) == (not base), "ParallelTick presence")
    expected = dict(twilightforest="4.3.2508", create="6.0.8", ferritecore="6.0.1", modernfix="5.28.14+mc1.20.1")
    for name, version in expected.items():
        if group or case == name:
            require(f"{name}@{version}" in mods, name)
    animal = "twilightforest:deer" if group or case == "twilightforest" else "minecraft:cow"
    require(one("PT_ANIMAL") == f"PT_ANIMAL entity={animal} tick=20 found=true", "animal memory")
    if group or case == "create":
        require(one("PT_SELECTION") == "PT_SELECTION excluded=create:generateTests namespace=paralleltick", "suite selection")
        require([m for m in markers if m.startswith("PT_CREATE ")] == [
            "PT_CREATE motor=16.0 shaft=16.0 tick=20", "PT_CREATE shaft=0.0 tick=40"], "kinetics")

print("variant", case, "checks", count)
if not base:
    print("artifact", Path(jar).name, sha256(Path(jar).read_bytes()).hexdigest())
if overlay:
    print(Path("sources.txt").read_text().strip())
for line in markers:
    print(line)
print("verified")
