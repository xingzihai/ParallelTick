#!/usr/bin/env python3
"""Verify replay identities, exact measurement windows, policy and dispatch before aggregating."""
import argparse
import csv
import math
from pathlib import Path
import tempfile
from scale import LABELS, ROOT, SCENES
from verify import baseline, check_extras, check_jar, check_snapshot, normalize, parse, require, summarize, write


def verify_rank(file):
    with file.open(encoding='utf-8',newline='') as f:
        rows=list(csv.DictReader(f))
    require(len(rows)==60,'rank sample count')
    for i,scene in enumerate(SCENES[2:]):
        group=rows[12*i:12*(i+1)]
        for j,row in enumerate(group):
            require((row['scene'],int(row['pair']),int(row['calls']))==(scene,j,4096),'rank window')
            require(min(int(row[k]) for k in ['a3_ns','a4_ns','checksum'])>0,'rank counters')
            require(row['checksum']==group[0]['checksum'],'rank checksum')


def read_run(folder, label):
    text = normalize(folder/(label+'.log'), SCENES)
    mode = 'vanilla' if label=='vanilla' else 'current'
    rows = parse(mode,text,scale=label,scenarios=SCENES)
    for row in rows:
        row['run'] = label
    return text, rows


def summarize_group(group):
    stats = summarize(group)
    steps = sorted(x for row in group for x in row.get('steps',[]))
    for k in ['fullChanges','smallGroups','localOnly']:
        if k in group[0]:
            stats[k] = sum(row[k] for row in group)
    for p in [50,95,99]:
        stats[f'step_p{p}_ms'] = round(steps[math.ceil(p*len(steps)/100)-1]/1e6,6) if steps else ''
    return stats


def pair(a, b):
    require(a['scene']==b['scene'] and a['run']==b['run'] and
            {a['mode'],b['mode']}=={'serial','parallel'},'Unpaired')
    s,p = (a,b) if a['mode']=='serial' else (b,a)
    change = lambda k: round(100*(p[k]/s[k]-1),5) if s[k] else ''
    return dict(run=a['run'],scene=a['scene'],pair=a['window']//2+1,
                serialWindow=s['window'],parallelWindow=p['window'],p50=change('p50_ms'),
                p95=change('p95_ms'),p99=change('p99_ms'),step=change('step_p50_ms'),
                cpu=change('combined_us'),process=change('process_us'),allocation=change('allocated_B'),
                saved_us=round(s['main_us']-p['main_us'],4),workers_us=p['workers_us'],adopted=p['parallelUsed'])


def compute(folder,dest):
    baseline()
    check_snapshot(ROOT/'bench/prior/a3',3)
    samples, windows, pairs, totals = [], [], [], []
    for label in LABELS:
        text,rows = read_run(folder,label)
        (dest/(label+'.log')).write_text(text,encoding='utf-8')
        samples.extend(rows)
        block = [dict(run=label,window=row['window'],**summarize_group([row])) for row in rows]
        windows.extend(block)
        if label != 'vanilla':
            pairs.extend(pair(a,b) for a,b in zip(block[::2],block[1::2]))
    for scene in SCENES:
        for label in (*LABELS,'pooled'):
            runs = ('alpha4','reverse') if label=='pooled' else (label,)
            for mode in (['vanilla'] if label=='vanilla' else ['serial','parallel']):
                g = [r for r in samples if r['scene']==scene and r['run'] in runs and r['mode']==mode]
                row = dict(run=label,**summarize_group(g))
                require(row['n']==1536*len(runs),'Incorrect sample count')
                if scene.startswith('turn') and mode=='parallel':
                    require(row['parallelUsed']>0 and row['contributors']==2,'Missing two-worker adoption')
                totals.append(row)
        print(scene, 'P50 ms (vanilla, A3 S/P, A4 S/P, reverse S/P, pooled S/P)',
              *(round(r['p50_ms'],3) for r in totals[-9:]))
    write(dest/'summary.csv',totals)
    write(dest/'windows.csv',windows)
    write(dest/'pairs.csv',pairs)


if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('folder',type=Path)
    ap.add_argument('--create',type=Path)
    ap.add_argument('--jar',type=Path)
    ap.add_argument('--check-qa',action='store_true')
    args=ap.parse_args()
    if args.create:
        args.create.mkdir(parents=True,exist_ok=False)
        compute(args.folder,args.create)
    else:
        with tempfile.TemporaryDirectory() as tmp:
            dest=Path(tmp)
            compute(args.folder,dest)
            for f in dest.iterdir():
                require(f.read_bytes()==(args.folder/f.name).read_bytes(),'Archive mismatch: '+f.name)
    folder=args.create or args.folder
    if args.jar:
        check_jar(args.jar,folder/'core','1.1.0-alpha.4')
    if args.check_qa or (folder/'rank.csv').exists():
        verify_rank(folder/'rank.csv')
    if args.check_qa or (folder/'checks').is_dir():
        check_extras(folder,args.jar,True)
    print('Scale checks passed')
