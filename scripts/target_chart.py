#!/usr/bin/env python3
"""Make an offline workload selector. The primary score never incorporates stress-only rows."""
import argparse
import csv
import json
from pathlib import Path
from target import measurements, LABELS, SCENES, ROOT, SIZES, require


def table(path):
    with path.open(newline='') as f:
        return list(csv.DictReader(f))


def render(folder):
    ms = measurements(folder)
    main = []
    for label,scene in zip(('七场景合计',*LABELS),(None,*SCENES)):
        main.append([label]+[float(ms(arm,scene)) for arm in ('single','vanilla','alpha15','serial','alpha16')])
    stress=table(folder/'density/summary.csv')
    single=table(folder/'density-single/summary.csv')
    require(len(single)==len(SIZES) and len(stress)==3*len(SIZES),'Density coverage')
    density=[]
    for i,n in enumerate(SIZES):
        group=stress[3*i:3*i+3]
        require([r['mode'] for r in group]==['vanilla','alpha15','alpha16'] and
                all(int(r['count'])==n for r in group),'Order mismatch')
        require(single[i]['mode']=='vanilla' and int(single[i]['count'])==n,'Pinned stress group')
        density.append([n,float(single[i]['mean_ms']),*[float(r['mean_ms']) for r in group],float(group[-1]['p99_ms'])])
    workers=table(folder/'workers/summary.csv')
    require(len(workers)==18,'Worker coverage')
    data=json.dumps(dict(main=main,density=density,workers=workers),ensure_ascii=False,
                    separators=(',',':'),allow_nan=False).replace('<',r'\u003c')
    template=(ROOT/'scripts/target_dashboard.html').read_text()
    return template.replace('/*DATA*/',data)


if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('folder',type=Path)
    output=ap.add_mutually_exclusive_group()
    output.add_argument('--check',action='store_true')
    output.add_argument('--output',type=Path)
    args=ap.parse_args()
    require(args.folder.name=='1.1.0-alpha.16','Expected Alpha 16')
    file=args.output or ROOT/'docs/ParallelTick-1.1.0-alpha.16-Target.html'
    result=render(args.folder)
    if args.check:
        require(file.read_text()==result,'Stale target chart')
    else:
        file.write_text(result)
