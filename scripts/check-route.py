#!/usr/bin/env python3
"""Recompute the portable navigation summary from its complete offline sample series."""
import argparse
import csv
from pathlib import Path

ROUNDS = 120
FIXTURES = (
    (16, 2, 'false', 29),
    (16, 8, 'false', 110),
    (16, 8, 'true', 253),
    (32, 32, 'true', 3925),
    (64, 32, 'false', 1986),
    (64, 32, 'true', 15987),
)
HEADER = 'side,queries,detour,mode,round,nodes,capture_ns,submit_ns,search_ns,verify_ns,ns'
SUMMARY = 'side,queries,detour,mode,rounds,nodes,p50_us,p95_us,p99_us,capture_mean_us,submit_mean_us,verify_mean_us'


def require(ok, message):
    if not ok:
        raise ValueError(message)


def read(path, header):
    with path.open(newline='', encoding='utf-8') as stream:
        rows = csv.reader(stream)
        require(next(rows) == header.split(','), f'Wrong columns in {path}')
        return list(rows)


def micros(ns):
    return f'{ns // 1000}.{ns % 1000:03d}'


def verify(folder):
    samples = read(folder/'samples.csv', HEADER)
    require(len(samples) == ROUNDS*3*len(FIXTURES), 'Missing route sample')
    expected = []
    cursor = 0
    for side, queries, detour, nodes in FIXTURES:
        for mode in ('serial', 'worker1', 'worker2'):
            key = [str(side), str(queries), detour, mode]
            times = []
            capture = submit = verify_time = 0
            for n in range(ROUNDS):
                row = samples[cursor]
                cursor += 1
                require(row[:6] == key + [str(n), str(nodes)], f'Route order or node count at sample {cursor}')
                prep, launch, search, check, total = map(int, row[6:])
                require(min(prep, launch, search, check) >= 0 and total > 0
                        and (mode != 'serial' or launch == 0)
                        and total == prep + launch + search + check, f'Route clock at sample {cursor}')
                capture += prep
                submit += launch
                verify_time += check
                times.append(total)
            times.sort()
            quantiles = [micros(times[(ROUNDS*p+99)//100-1]) for p in (50, 95, 99)]
            means = [micros((value + ROUNDS//2)//ROUNDS) for value in (capture, submit, verify_time)]
            expected.append(key + [str(ROUNDS), str(nodes)] + quantiles + means)
    require(read(folder/'summary.csv', SUMMARY) == expected, 'Route summary differs from samples')
    print(f'Verified {len(samples)} synthetic route batches and {len(expected)} route summary rows')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('folder', type=Path)
    verify(parser.parse_args().folder)
