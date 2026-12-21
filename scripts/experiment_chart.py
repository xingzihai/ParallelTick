#!/usr/bin/env python3
"""Render an offline, self-contained comparison from validated per-batch samples."""
import argparse
import csv
import json
from pathlib import Path
from scale import ROOT
from verify import require


def data(path, route=False):
    with (path/'summary.csv').open(encoding='utf-8',newline='') as f:
        rows=list(csv.DictReader(f))
    require(len(rows)==18, 'Six workloads with three strategies required')
    fixtures=[]
    for i in range(0,18,3):
        row=rows[i]
        if route:
            side=row['side']
            label=side+'×'+side+' · '+row['queries']+' 个目标 · '+('绕行' if row['detour']=='true' else '无遮挡')
        else:
            label=row['bodies']+' 个实体 · '+row['queries']+' 次查询 · '+('重叠' if row['overlap']=='true' else '分散')
        fixtures.append(dict(name=label,values=[[float(r[k]) for r in rows[i:i+3]]
                                for k in ('p50_us','p95_us','p99_us')]))
    return fixtures


def render(n):
    directory=ROOT/'docs'/'measurements'/f'1.1.0-alpha.{n}'
    samples=[data(directory/'overlap')]
    if n>=9:
        samples.append(data(directory/'routes',True))
    src=(ROOT/'scripts/experiments.html').read_text(encoding='utf-8')
    raw=json.dumps(samples,ensure_ascii=False,separators=(',',':'),allow_nan=False)
    return src.replace('@VERSION@',str(n)).replace('/*MEASURED*/',raw.replace('<',r'\u003c'))


if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('version',type=int,choices=range(8,17))
    p.add_argument('--check',action='store_true')
    a=p.parse_args()
    target=ROOT/'docs'/f'ParallelTick-1.1.0-alpha.{a.version}-Experiments.html'
    html=render(a.version).encode('utf-8')
    if a.check:
        require(target.read_bytes()==html,'Experiment report differs from measured values')
    else:
        target.write_bytes(html)
