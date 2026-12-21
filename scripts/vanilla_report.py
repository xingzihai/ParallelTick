#!/usr/bin/env python3
"""Normalize and verify the independent 1.20.1 Mojang control for each delivery."""
import argparse
from pathlib import Path
from tempfile import TemporaryDirectory
from scale import SCENES
from scale_report import read_run, summarize_group
from verify import require, write


def compute(folder, dest):
    text, rows = read_run(folder, 'vanilla')
    (dest/'vanilla.log').write_text(text, encoding='utf-8')
    windows = [dict(window=r['window'], **summarize_group([r])) for r in rows]
    summary = [summarize_group([r for r in rows if r['scene']==s]) for s in SCENES]
    require(len(rows)==28 and all(r['n']==1536 for r in summary), 'Incomplete vanilla run')
    write(dest/'windows.csv',windows)
    write(dest/'summary.csv',summary)


if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('folder',type=Path)
    ap.add_argument('--create',type=Path)
    args=ap.parse_args()
    if args.create:
        args.create.mkdir(parents=True,exist_ok=False)
        compute(args.folder,args.create)
    else:
        with TemporaryDirectory() as tmp:
            dest=Path(tmp)
            compute(args.folder,dest)
            for f in dest.iterdir():
                require(f.read_bytes()==(args.folder/f.name).read_bytes(),'Vanilla archive mismatch: '+f.name)
    print('Verified 10,752 original game ticks')
