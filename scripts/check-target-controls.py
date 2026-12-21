#!/usr/bin/env python3
"""Check that the measurement readers reject plausible false speedups. No live world is needed."""
import argparse
from pathlib import Path
import re
import runpy
from tempfile import TemporaryDirectory

from density import parse
from verify import require

HERE = Path(__file__).resolve().parent


def reject(reason, fn, *args):
    try:
        fn(*args)
    except ValueError as exc:
        require(str(exc)==reason, 'Unexpected validation failure: '+str(exc))
    else:
        raise AssertionError('Accepted invalid input: '+reason)


def change(text, pattern, replacement):
    result, n = re.subn(pattern, replacement, text, count=1)
    require(n==1 and result!=text, 'Missing control marker '+pattern)
    return result


def check(folder):
    validate = runpy.run_path(str(HERE/'single-control.py'))['validate']
    workers = runpy.run_path(str(HERE/'worker-scale.py'))['compute']
    paired = (folder/'density/paired.log').read_text()
    reject('Wrong actor ages',parse,change(paired,'PTREPLAY,stands4096,4096,196608',
                                          'PTREPLAY,stands4096,4096,196607'),False)
    reject('Index count',parse,change(paired,r'cartQueries=\d+', 'cartQueries=999999999'),False)
    with TemporaryDirectory() as tmp:
        root=Path(tmp)
        single=(folder/'single/vanilla.log').read_text()
        (root/'vanilla.log').write_text(change(single,r'PTSCALE,affinity,\d+', 'PTSCALE,affinity,0-1'))
        reject('Missing single CPU mask',validate,root)
        log=(folder/'workers/workers.log').read_text()
        for before,after,reason in [
                ('PTCOST,turn256,0,0,128','PTCOST,turn256,0,8,128','Crossover order'),
                ('workerLimit=0','workerLimit=1','Worker budget')]:
            (root/'workers.log').write_text(change(log,before,after))
            reject(reason,workers,root,root/'candidate')
    print('Rejected five invalid performance controls')


if __name__ == '__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('folder',type=Path)
    check(parser.parse_args().folder)
