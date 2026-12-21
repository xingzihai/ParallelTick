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


def check_sense(folder):
    from paired import parse as parse_paired
    from sense_audit import verify as audit
    text = (folder/'paired/paired.log').read_text()
    reject('Missing or unexpected hooks',parse_paired,change(text,'PTMODE,current,5','PTMODE,current,1'))
    reject('villagers/0/alpha16 old arm contamination',parse_paired,
           change(text,'PTBEFORE,live=', 'PTBEFORE,senseQueries=0 live='))
    # Change a hit to a read without changing the total number of candidates.
    # The fixed replay must still refresh every entity exactly once per tick.
    wrong = change(text,'senseHits=788480 senseReads=25600','senseHits=788479 senseReads=25601')
    reject('fixed/1/alpha17 missed refresh or duplicate reads',parse_paired,wrong)
    with TemporaryDirectory() as tmp:
        file=Path(tmp)/'audit.log'
        audit_text=(folder/'sense-audit.log').read_text()
        file.write_text(change(audit_text,'PTREPLAY,sense,128,4096,','PTREPLAY,sense,128,4095,'))
        reject('Missing audit scenarios',audit,file)
    print('Rejected four invalid sensor controls')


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
    if folder.name=='1.1.0':
        from paired import parse as paired_parse
        from roaming import read as read_roaming
        from sense_audit import verify as audit
        text=(folder/'paired/paired.log').read_text()
        reject('Missing or unexpected hooks',paired_parse,change(text,'PTMODE,current,5','PTMODE,current,1'))
        reject('villagers/0/alpha17 release leaked',paired_parse,
                change(text,'PTAFTER,live=true', 'PTAFTER,live=true sizedQueries=0'))
        reject('fixed/0/alpha17 missed refresh or duplicate reads',paired_parse,
                change(text,'senseHits=788480 senseReads=25600','senseHits=788479 senseReads=25601'))
        reject('fixed/1/release missing capacity hints',paired_parse,
                change(text,'sizedQueries=5120 ','sizedQueries=5119 '))
        with TemporaryDirectory() as tmp:
            file=Path(tmp)/'trial.log'
            file.write_text(change((folder/'sense-audit.log').read_text(),'PTREPLAY,sense,128,4096,','PTREPLAY,sense,128,4095,'))
            reject('Missing audit scenarios',audit,file)
            file.write_text(change((folder/'roaming/paired.log').read_text(),'PTREPLAY,roam,80,12800,','PTREPLAY,roam,80,12799,'))
            reject('Entity tick coverage',read_roaming,file,False)
            soak=(folder/'profile/continuous.log').read_text()
            # Reset a session at the second window while keeping the window's own deltas.
            pieces=soak.split('PTBEFORE,')
            pieces[2]=pieces[1]
            # Keep the correct window number so the counter continuity check has to reject it.
            pieces[2]=pieces[2].replace('PTCOST,villagers,0,','PTCOST,villagers,1,')
            file.write_text('PTBEFORE,'.join(pieces))
            reject('Session reset during endurance run',read_roaming,file,False,True)
        print('Rejected seven invalid release controls')
    if folder.name=='1.1.0-alpha.17':
        check_sense(folder)


if __name__ == '__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('folder',type=Path)
    check(parser.parse_args().folder)
