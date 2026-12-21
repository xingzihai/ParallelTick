#!/usr/bin/env python3
"""Recompute the synthetic terrain tables. Optionally summarize the independent Forge control."""
import argparse
import csv
import re
from pathlib import Path

ROUNDS = 120
BATCH = 16
READS = {'STABLE': 1024, 'SAME_MASK': 1, 'SHORTCUT': 546, 'LAST': 1024}
RAW = 'case,mode,round,count,reads,accepted,capture_ns,verify_ns,capture_bytes,verify_bytes'
SUMMARY = ('case,mode,count,reads_each,capture_mean_ns,verify_mean_ns,total_mean_ns,'
           'verify_p50_ns,verify_p95_ns,capture_mean_bytes,verify_mean_bytes')


def require(ok, message):
    if not ok:
        raise ValueError(message)


def read(path, header):
    with path.open(newline='', encoding='utf-8') as f:
        rows = csv.reader(f)
        require(next(rows) == header.split(','), f'Invalid columns in {path}')
        return list(rows)


def mean(total, count):
    return (total + count // 2) // count


def rank(samples, p):
    return sorted(samples)[(len(samples) * p + 99) // 100 - 1]


def verify(folder):
    rows = read(folder / 'samples.csv', RAW)
    require(len(rows) == ROUNDS * 2 * len(READS), 'Missing or duplicate terrain samples')
    expected = []
    n = 0
    for case, count in READS.items():
        for mode in ('rebuild', 'reuse'):
            reads = 1024 if mode == 'rebuild' else count
            accepted = BATCH if case == 'STABLE' else 0
            capture = capture_bytes = verify_bytes = 0
            timings = []
            for i in range(ROUNDS):
                row = rows[n]
                n += 1
                key = [case, mode, str(i), str(BATCH), str(BATCH * reads), str(accepted)]
                require(row[:6] == key, f'Invalid verification sample {n}')
                prep, check, before, after = map(int, row[6:])
                require(prep > 0 and check > 0 and before >= 0 and after >= 0, f'Invalid cost {n}')
                timings.append(check)
                capture += prep
                capture_bytes += before
                verify_bytes += after
            total = ROUNDS * BATCH
            values = [total, reads, mean(capture, total), mean(sum(timings), total),
                      mean(capture + sum(timings), total), mean(rank(timings, 50), BATCH),
                      mean(rank(timings, 95), BATCH), mean(capture_bytes, total), mean(verify_bytes, total)]
            expected.append([case, mode] + list(map(str, values)))
    require(read(folder / 'summary.csv', SUMMARY) == expected, 'Terrain summary differs from samples')
    print(f'Verified {n} synthetic terrain samples and {n * BATCH} checks')


def game(path):
    log = path.read_text(encoding='utf-8')
    costs = re.findall(r'PT_TERRAIN_COST pairs=32 rebuildNs=\[([\d, ]+)\] verifyNs=\[([\d, ]+)\]', log)
    require(len(costs) == 1 and re.search(r'PT_TERRAIN sameMask=true rollback=true sections=2 '
                                        r'shortcut=true command=(true|false)\b', log), f'Invalid Forge log {path}')
    for mode, text in zip(('rebuild', 'reuse'), costs[0]):
        values = list(map(int, text.split(',')))
        require(len(values) == 32 and min(values) > 0, 'Invalid Forge costs')
        print(f'Forge {mode} | n=32 mean={mean(sum(values),32)} ns '
              f'P50={rank(values,50)} ns P95={rank(values,95)} ns')


if __name__ == '__main__':
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('folder', type=Path)
    ap.add_argument('--game', type=Path, help='one Forge GameTest log or marker extract')
    args = ap.parse_args()
    verify(args.folder)
    if args.game:
        game(args.game)
