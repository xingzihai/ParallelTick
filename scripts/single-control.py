#!/usr/bin/env python3
"""Replicate the seven vanilla scenes or the density stress test under a single logical CPU mask on Linux."""
import argparse
import os
from pathlib import Path
import re
from tempfile import TemporaryDirectory

from scale import replace, run
from vanilla_report import compute as scenes
import density
from verify import require


def restrict(base,stress=False):
    # This process owns only the test subprocess. The calling shell's mask stays unchanged.
    cpu = min(os.sched_getaffinity(0))
    os.sched_setaffinity(0,{cpu})
    require(os.sched_getaffinity(0)=={cpu},'Affinity unavailable')
    launcher = base/'vanilla-bench/run.sh'
    replace(launcher,'-XX:ActiveProcessorCount=4','-XX:ActiveProcessorCount=1')
    if stress:
        density.fixture(base,True)
    else:
        replace(launcher,'timeout 300 java','timeout 900 java')
    source = base/'vanilla-bench/VanillaBench.java'
    replace(source,'            run(level, x, z);','''            var mask = Files.readAllLines(Path.of("/proc/self/status")).stream()
                    .filter(line -> line.startsWith("Cpus_allowed_list:")).findFirst().orElseThrow()
                    .split(":")[1].trim();
            if (!mask.equals("@CPU@") || Runtime.getRuntime().availableProcessors()!=1)
                throw new AssertionError("Wrong CPU mask");
            System.out.println("PTSCALE,affinity,"+mask);
            run(level, x, z);'''.replace('@CPU@',str(cpu)))


def validate(folder):
    log = (folder/'vanilla.log').read_text()
    masks = [line for line in log.splitlines() if line.startswith('PTSCALE,affinity')]
    require(len(masks)==1 and re.fullmatch('PTSCALE,affinity,[0-9]+',masks[0]), 'Missing single CPU mask')


if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('out',type=Path)
    ap.add_argument('--density',action='store_true')
    action=ap.add_mutually_exclusive_group(required=True)
    action.add_argument('--server',type=Path)
    action.add_argument('--create',type=Path)
    action.add_argument('--check',action='store_true')
    args=ap.parse_args()
    compute = density.single if args.density else scenes
    if args.server:
        run(args,'vanilla',lambda base:restrict(base,args.density))
    elif args.create:
        args.create.mkdir(parents=True,exist_ok=False)
        compute(args.out,args.create)
        validate(args.create)
    else:
        with TemporaryDirectory() as temp:
            compute(args.out,Path(temp))
            validate(args.out)
            for file in Path(temp).iterdir():
                require(file.read_bytes()==(args.out/file.name).read_bytes(),file.name+' differs')
