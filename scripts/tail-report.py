#!/usr/bin/env python3
"""Reconstruct pooled per-tick quantiles and per-window results, without mixing protocols."""
import argparse
from pathlib import Path
import tempfile
from verify import baseline, normalize, parse, require, summarize, write


def calculate(source, dest, pilot):
    summary, windows = [], []
    for label in ('alpha2','alpha3'):
        name = label+'.log'
        text = normalize(source/name)
        rows = parse('current', text, tail=label)
        (dest/name).write_text(text, encoding='utf-8')

        def aggregate(group):
            result = summarize(group)
            # No repair counters existed in Alpha 2.
            return dict(version=label, **result) | {k:result.get(k,'') for k in ('directRepairs','parallelRepairs')}

        windows.extend(dict(window=r['window'],**aggregate([r])) for r in rows)
        for scene in ('churn','crowd'):
            for mode in ('serial','parallel'):
                data = aggregate([r for r in rows if r['scene']==scene and r['mode']==mode])
                require(data['n']==6144, 'Unpaired windows')
                if mode=='parallel':
                    if label=='alpha3' and scene=='churn' and not pilot:
                        require(data['submitted']==data['parallelUsed']==data['contributors']==0,
                                'Cheap repairs triggered unwanted speculation')
                        require(data['directRepairs']==data['direct']>0,'Expected local repairs')
                    else:
                        require(data['parallelUsed']>0 and data['contributors']==2, 'No two-worker sample')
                summary.append(data)
                print(label, scene, mode, *(data[k] for k in ('p50_ms','p95_ms','p99_ms','combined_us','allocated_B','parallelUsed')))
    pairs = []
    for i in range(0,len(windows),2):
        a,b = windows[i:i+2]
        require(a['version']==b['version'] and a['scene']==b['scene'] and
                {a['mode'],b['mode']}=={'serial','parallel'},'Unpaired windows')
        direct,adaptive = (a,b) if a['mode']=='serial' else (b,a)
        change = lambda k: round(100*(adaptive[k]/direct[k]-1),4)
        pairs.append(dict(version=a['version'],scene=a['scene'],pair=a['window']//2+1,
                          serialWindow=direct['window'],adaptiveWindow=adaptive['window'],
                          p50_pct=change('p50_ms'),p95_pct=change('p95_ms'),p99_pct=change('p99_ms'),
                          mainSaved_us=round(direct['main_us']-adaptive['main_us'],4),
                          workers_us=adaptive['workers_us'],combined_pct=change('combined_us'),
                          process_pct=change('process_us'),allocated_pct=change('allocated_B'),
                          used=adaptive['parallelUsed']))
    write(dest/'pairs.csv',pairs)
    write(dest/'summary.csv',summary)
    write(dest/'windows.csv',windows)


if __name__=='__main__':
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('folder', type=Path)
    ap.add_argument('--create', type=Path)
    ap.add_argument('--pilot', action='store_true',help='Check the archived trial before the medium-list gate')
    args = ap.parse_args()
    baseline()
    if args.create:
        args.create.mkdir(parents=True,exist_ok=False)
        calculate(args.folder,args.create,args.pilot)
    else:
        with tempfile.TemporaryDirectory() as t:
            calculate(args.folder,Path(t),args.pilot)
            for f in Path(t).iterdir():
                require(f.read_bytes()==(args.folder/f.name).read_bytes(),'Inconsistent long run '+f.name)
    print('OK')
