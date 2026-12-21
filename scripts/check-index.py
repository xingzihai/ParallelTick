#!/usr/bin/env python3
"""Verify Alpha 12 raw rounds, quantiles and counts of reused bodies."""
import argparse
import csv
from pathlib import Path

SCENES = (
    ('survey', 192, 64, 3),
    ('static', 2048, 256, 0),
    ('sparse', 2048, 256, 64),
    ('busy', 2048, 256, 512),
    ('all', 2048, 256, 2048),
    ('dense', 2048, 256, 16),
)
MODES = ('direct', 'alpha11', 'alpha12')
PREFIX = ['scene', 'bodies', 'queries', 'moved', 'mode']


def check(folder, count=240):
    if count < 6 or count % 6:
        raise ValueError('Sample count must be a positive multiple of six')
    expected = [PREFIX + ['samples', 'p50_us', 'p95_us', 'p99_us', 'reused_total']]
    with (folder / 'samples.csv').open(newline='', encoding='utf-8') as source:
        raw = csv.reader(source)
        if next(raw, None) != PREFIX + ['round', 'ns', 'reused']:
            raise ValueError('Missing index columns')
        for scene, n, m, moved in SCENES:
            for mode in MODES:
                key = [scene, str(n), str(m), str(moved), mode]
                timings, total = [], 0
                for i in range(count):
                    row = next(raw, [])
                    if len(row) != 8 or row[:6] != key + [str(i)] or int(row[6]) <= 0:
                        raise ValueError(f'Invalid sample {key}/{i}')
                    timings.append(int(row[6]))
                    reused = int(row[7])
                    if not 0 <= reused <= n - moved or (mode != 'alpha12' and reused != 0):
                        raise ValueError(f'Bad reuse count {key}/{i}')
                    if mode == 'alpha12' and scene in ('static', 'survey', 'sparse', 'dense') and reused != n - moved:
                        raise ValueError(f'Unexpected full scan {key}/{i}')
                    total += reused
                timings.sort()
                quantiles = [f'{timings[(count*p+99)//100-1]/1000:.3f}' for p in (50, 95, 99)]
                expected.append(key + [str(count)] + quantiles + [str(total)])
        if next(raw, None) is not None:
            raise ValueError('Unexpected index rows')
    with (folder / 'summary.csv').open(newline='', encoding='utf-8') as source:
        if list(csv.reader(source)) != expected:
            raise ValueError('Index statistics disagree with raw data')
    print(f'Verified {len(SCENES)*len(MODES)*count:,} index samples')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('folder', type=Path)
    parser.add_argument('--samples', type=int, default=240)
    args = parser.parse_args()
    check(args.folder, args.samples)
