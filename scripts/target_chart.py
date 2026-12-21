#!/usr/bin/env python3
"""Make an offline workload selector. The primary score never incorporates stress-only rows."""
import argparse
from paired import generation, current_arm
import csv
import json
from pathlib import Path
from target import density_groups, measurements, LABELS, SCENES, ROOT, SIZES, require


def table(path):
    with path.open(newline='') as f:
        return list(csv.DictReader(f))


def render(folder):
    version=generation(folder.name)
    ms = measurements(folder)
    main = []
    for label,scene in zip(('七场景合计',*LABELS),(None,*SCENES)):
        main.append([label]+[float(ms(arm,scene)) for arm in ('single','vanilla',f'alpha{version-1}','serial',current_arm(version))])
    stress=density_groups(folder)
    single=table(folder/'density-single/summary.csv')
    require(len(single)==len(SIZES) and len(stress)==3*len(SIZES),'Density coverage')
    density=[]
    for i,n in enumerate(SIZES):
        group=stress[3*i:3*i+3]
        require([r['mode'] for r in group]==['vanilla',f'alpha{version-1}',current_arm(version)] and
                all(int(r['count'])==n for r in group),'Order mismatch')
        require(single[i]['mode']=='vanilla' and int(single[i]['count'])==n,'Pinned stress group')
        density.append([n,float(single[i]['mean_ms']),*[float(r['mean_ms']) for r in group],float(group[-1]['p99_ms'])])
    workers=table(folder/'workers/summary.csv')
    require(len(workers)==18,'Worker coverage')
    series=dict(main=main,density=density,workers=workers)
    if version>=17:
        from sense_report import report
        series['sense']=report(folder)
    if version==18:
        from release_metrics import allocations
        series['alloc']=allocations(folder)
        series['roaming']=table(folder/'roaming/summary.csv')
        require([r['mode'] for r in series['roaming']]==['vanilla','alpha17','serial','release'],'Missing roaming modes')
    data=json.dumps(series,ensure_ascii=False,
                    separators=(',',':'),allow_nan=False).replace('<',r'\u003c')
    template=(ROOT/'scripts/target_dashboard.html').read_text()
    template=template.replace('@PREVIOUS@',str(version-1)).replace('@CURRENT@',str(version))
    if version>=17:
        template=template.replace('四个对照组各档分别计时 288 刻','原版各档分别计时 288 刻，Forge 两次交换位置，每版每档 576 刻')
    panel=(ROOT/'scripts/sense_panel.js').read_text() if version>=17 else ''
    if version==18:
        panel=panel.replace('α16 默认','α17 默认').replace('α17 串行','1.1.0 串行').replace(",'α17 默认']",",'1.1.0 默认']")
    template=template.replace('/*SENSE_JS*/',panel)
    template=template.replace('<!--SENSE_TAB-->','<button id="sense">感知复用</button>' if panel else '')
    template=template.replace('/*SENSE_DRAW*/',"if(tab==='sense')return senseChart(i);" if panel else '')
    template=template.replace('/*SENSE_LIST*/',"sense:['感知复用 · 整刻毫秒',data.main.slice(1).map(r=>r[0])]," if panel else '')
    if version==18:
        template=template.replace('1.1.0-ALPHA.18','1.1.0').replace('α18','1.1.0')
        template=template.replace('<button id="sense">','<button id="roam">自由移动</button><button id="alloc">内存分配</button><button id="sense">')
        template=template.replace('function draw(){',(ROOT/'scripts/release_panel.js').read_text()+'function draw(){')
        template=template.replace("if(tab==='sense')","if(tab==='roam'||tab==='alloc')return releaseChart(i);if(tab==='sense')")
        template=template.replace("{sense:['感知复用","{roam:['移动村民 · 毫秒',['平均耗时','中位耗时','P99 耗时']],alloc:['每刻分配量 · KiB',data.alloc.map(x=>x[0])],sense:['感知复用")
        template=template.replace("key==='main'?0:", "['main','alloc','roam'].includes(key)?0:")
        template=template.replace('条形越短，平均每刻耗时越低。','条形越短，所选指标的测量值越低。')
        template=template.replace('</style>','@media(max-width:850px){nav{display:grid;grid-template-columns:repeat(3,1fr);gap:6px}nav button{padding-inline:2px}}\n</style>')
    return template.replace('/*DATA*/',data)


if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('folder',type=Path)
    output=ap.add_mutually_exclusive_group()
    output.add_argument('--check',action='store_true')
    output.add_argument('--output',type=Path)
    args=ap.parse_args()
    require(args.folder.name in ('1.1.0-alpha.16','1.1.0-alpha.17','1.1.0'),'Unsupported performance archive')
    file=args.output or ROOT/f'docs/ParallelTick-{args.folder.name}-Target.html'
    result=render(args.folder)
    if args.check:
        require(file.read_text()==result,'Stale target chart')
    else:
        file.write_text(result)
