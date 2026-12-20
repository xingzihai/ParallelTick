#!/usr/bin/env python3
"""Build an offline report solely from the checked Alpha 4 tables."""
import argparse
import csv
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DIR = ROOT/'docs/measurements/1.1.0-alpha.4'
OUTPUT = ROOT/'docs/ParallelTick-1.1.0-alpha.4-Performance.html'


def table(name, count):
    with (DIR/(name+'.csv')).open(encoding='utf-8',newline='') as f:
        rows = list(csv.DictReader(f))
    if len(rows)!=count:
        raise ValueError('Incorrect number of rows in '+name)
    return rows


def render():
    src = (ROOT/'scripts/scale_dashboard.html').read_text(encoding='utf-8')
    data = {'summary':table('summary',63),'pairs':table('pairs',84),
            'cross':table('cross/summary',14),'matched':table('cross/pairs',84)}
    raw = json.dumps(data,separators=(',',':')).replace('<',r'\u003c')
    return src.replace('/* INSERT_DATA */',raw).encode('utf-8')


if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--check',action='store_true')
    if ap.parse_args().check:
        if OUTPUT.read_bytes()!=render():
            raise ValueError('Dashboard is out of date')
        print('Alpha 4 report verified')
    else:
        OUTPUT.write_bytes(render())
