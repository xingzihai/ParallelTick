#!/usr/bin/env python3
"""Make an offline workload selector. The primary score never incorporates stress-only rows."""
import argparse
import csv
import json
from pathlib import Path
from target import density_groups, measurements, LABELS, SCENES, ROOT, SIZES, require


def table(path):
    with path.open(newline='') as f:
        return list(csv.DictReader(f))


def render(folder):
    version=int(folder.name.rsplit('.',1)[1])
    ms = measurements(folder)
    main = []
    for label,scene in zip(('七场景合计',*LABELS),(None,*SCENES)):
        main.append([label]+[float(ms(arm,scene)) for arm in ('single','vanilla',f'alpha{version-1}','serial',f'alpha{version}')])
    stress=density_groups(folder)
    single=table(folder/'density-single/summary.csv')
    require(len(single)==len(SIZES) and len(stress)==3*len(SIZES),'Density coverage')
    density=[]
    for i,n in enumerate(SIZES):
        group=stress[3*i:3*i+3]
        require([r['mode'] for r in group]==['vanilla',f'alpha{version-1}',f'alpha{version}'] and
                all(int(r['count'])==n for r in group),'Order mismatch')
        require(single[i]['mode']=='vanilla' and int(single[i]['count'])==n,'Pinned stress group')
        density.append([n,float(single[i]['mean_ms']),*[float(r['mean_ms']) for r in group],float(group[-1]['p99_ms'])])
    workers=table(folder/'workers/summary.csv')
    require(len(workers)==18,'Worker coverage')
    series=dict(main=main,density=density,workers=workers)
    if version>=17:
        from sense_report import report
        series['sense']=report(folder)
    data=json.dumps(series,ensure_ascii=False,
                    separators=(',',':'),allow_nan=False).replace('<',r'\u003c')
    template=(ROOT/'scripts/target_dashboard.html').read_text()
    template=template.replace('@PREVIOUS@',str(version-1)).replace('@CURRENT@',str(version))
    if version>=17:
        template=template.replace('四个对照组各档分别计时 288 刻','原版各档分别计时 288 刻，Forge 两次交换位置，每版每档 576 刻')
    panel=(ROOT/'scripts/sense_panel.js').read_text() if version>=17 else ''
    template=template.replace('/*SENSE_JS*/',panel)
    template=template.replace('<!--SENSE_TAB-->','<button id="sense">感知复用</button>' if panel else '')
    template=template.replace('/*SENSE_DRAW*/',"if(tab==='sense')return senseChart(i);" if panel else '')
    template=template.replace('/*SENSE_LIST*/',"sense:['感知复用 · 整刻毫秒',data.main.slice(1).map(r=>r[0])]," if panel else '')
    return template.replace('/*DATA*/',data)


if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('folder',type=Path)
    output=ap.add_mutually_exclusive_group()
    output.add_argument('--check',action='store_true')
    output.add_argument('--output',type=Path)
    args=ap.parse_args()
    require(args.folder.name in ('1.1.0-alpha.16','1.1.0-alpha.17'),'Expected Alpha 16 or 17')
    file=args.output or ROOT/f'docs/ParallelTick-{args.folder.name}-Target.html'
    result=render(args.folder)
    if args.check:
        require(file.read_text()==result,'Stale target chart')
    else:
        file.write_text(result)
