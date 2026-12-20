#!/usr/bin/env python3
"""Render the three alpha trials, preserving the paired window order."""
import argparse
import csv
import json
from pathlib import Path
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--check', action='store_true',help='Compare the shipped dashboard without overwriting it')
args=parser.parse_args()
ROOT=Path(__file__).resolve().parents[1]
DOCS=ROOT/'docs'
data={}
for version in ['1','2','3']:
    folder=DOCS/'measurements'/('1.1.0-alpha.'+version)
    tables={}
    for file in ['summary','windows']:
        with (folder/(file+'.csv')).open() as f:
            tables[file]=[{k:(v if k in ('mode','scene') else float(v or 0)) for k,v in r.items()} for r in csv.DictReader(f)]
    if len(tables['summary'])!=20 or len(tables['windows'])!=80:
        raise ValueError('Missing observations')
    data[version]=tables
with (folder/'tail/summary.csv').open() as f:
    data['tail']=[{k:(v if k in ('mode','scene','version') else float(v or 0))
                    for k,v in row.items()} for row in csv.DictReader(f)]
if len(data['tail'])!=8: raise ValueError('Missing long-run rows')
with (folder/'tail/pairs.csv').open() as f:
    data['pairs']=[{k:(v if k in ('scene','version') else float(v)) for k,v in row.items()}
                   for row in csv.DictReader(f)]
if len(data['pairs'])!=24: raise ValueError('Missing pairs')
with (folder/'collision.csv').open() as f:
    data['boxes']=list(csv.DictReader(f))
configs=[(128,16,False),(256,128,False),(512,128,False),(2048,256,False),(512,128,True),(128,16,True)]
keys=[(n,q,str(overlap).lower(),method) for n,q,overlap in configs
      for method in ('direct','serial_copy','two_workers')]
if len(data['boxes'])!=len(keys): raise ValueError('Missing numeric workloads')
for key,row in zip(keys,data['boxes']):
    if key!=(int(row['bodies']),int(row['queries']),row['overlap'],row['mode']):
        raise ValueError('Wrong numeric workload')
    if int(row['samples'])!=240 or not 0<float(row['p50_us'])<=float(row['p95_us'])<=float(row['p99_us']):
        raise ValueError('Invalid collision results')
text=Path(__file__).with_name('dashboard.html').read_text(encoding='utf-8')
blob=json.dumps(data,ensure_ascii=True,allow_nan=False,separators=(',',':')).replace('<',r'\u003c')
output=DOCS/'ParallelTick-1.1.0-alpha.3-Performance.html'
rendered=text.replace('/*DATA*/{}',blob)
if args.check:
    if output.read_text(encoding='utf-8')!=rendered:
        raise ValueError('Dashboard does not match measurement tables')
    print('Dashboard OK')
else:
    output.write_text(rendered,encoding='utf-8')
