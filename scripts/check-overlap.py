#!/usr/bin/env python3
"""Recompute the six AABB fixtures, all three arms and all order statistics."""
import argparse
from pathlib import Path
import csv

GROUPS=((128,16,'false'),(256,128,'false'),(512,128,'false'),(2048,256,'false'),
        (512,128,'true'),(128,16,'true'))
COUNT=240


def check(folder):
    with (folder/'samples.csv').open(newline='',encoding='utf-8') as f:
        samples=iter(csv.reader(f))
        if next(samples)!=['bodies','queries','overlap','mode','round','ns']:
            raise ValueError('Unexpected AABB raw columns')
        expected=[['bodies','queries','overlap','mode','samples','p50_us','p95_us','p99_us']]
        for n,m,overlap in GROUPS:
            for arm in ('direct','alpha7','alpha8'):
                key=[str(n),str(m),overlap,arm]
                timings=[]
                for i in range(COUNT):
                    row=next(samples,[])
                    if len(row)!=6 or row[:-1]!=key+[str(i)] or int(row[-1])<=0:
                        raise ValueError(f'Invalid sample {key}/{i}')
                    timings.append(int(row[-1]))
                timings.sort()
                expected.append(key+[str(COUNT)]+[f'{timings[(COUNT*q+99)//100-1]/1000:.3f}' for q in (50,95,99)])
        if next(samples,None) is not None:
            raise ValueError('Unexpected extra AABB rows')
    with (folder/'summary.csv').open(newline='',encoding='utf-8') as f:
        if expected!=list(csv.reader(f)):
            raise ValueError('AABB quantiles or sample groups differ')
    print('Verified 4,320 AABB samples')


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('folder',type=Path)
    check(parser.parse_args().folder)
