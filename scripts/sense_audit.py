#!/usr/bin/env python3
"""Multi-species membership and stable order check using actual GameTest sensors."""
import argparse
import shutil
from pathlib import Path
from scale import ROOT,run
from verify import normalize,require,stats


def stage(base):
    bench=base/'forge-1.20.1/src/benchmark/java/dev/paralleltick/benchmark'
    shutil.copyfile(ROOT/'bench/SenseAudit.java',bench/'SenseAudit.java')
    source=bench/'SensorBenchmark.java'
    prelude,sep,_=source.read_text().partition('        double y = 220;')
    require(sep,'Benchmark entry changed')
    source.write_text(prelude+'''        var audit = new SenseAudit(test,x,z);
        test.runAfterDelay(40,audit::advance);
    }
}
''')


def verify(path):
    text=normalize(path)
    rows=text.splitlines()
    require(len(rows)==7 and rows[:2]==['PTMODE,current,5','PTWORLD,0,0,0']
            and rows[2].startswith('PTBEFORE,') and rows[3].startswith('PTAFTER,')
            and rows[5]=='All 1 required tests passed' and rows[6].startswith('BUILD SUCCESSFUL'),
            'Incomplete sensor audit')
    before,after=map(stats,rows[2:4])
    for state in (before,after):
        require(state['live']=='true' and state['reason']=='verified' and state['faults']==state['fallback']=='0',
                'Incorrect audit session')
    def delta(key):
        return int(after[key])-int(before[key])
    fields=rows[4].split(',')
    require(fields[:4]==['PTREPLAY','sense','128','4096'] and fields[5:]==['512']*3, 'Missing audit scenarios')
    compared=int(fields[4])
    require(4096*158-512<=compared<=4096*159-512 and delta('senseQueries')==delta('applied')==4096
            and delta('senseOther')==0 and delta('senseHits')>0 and delta('senseReads')>=128*160
            and delta('senseReads')+delta('senseHits')==compared+512
            and delta('netherOrders')==128*21,'Missing candidates or invalidation')
    require(delta('direct')+delta('parallelUsed')+delta('reused')==4096
            and 0<=delta('parallelUsed')<=delta('submitted'), 'Invalid audit order counters')
    print(rows[4], 'hits',delta('senseHits'),'reads',delta('senseReads'))
    return text


if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('out',type=Path)
    ap.add_argument('--offline',action='store_true')
    action=ap.add_mutually_exclusive_group()
    action.add_argument('--create',type=Path)
    action.add_argument('--check',action='store_true')
    args=ap.parse_args()
    if args.create:
        text=verify(args.out/'audit.log')
        args.create.write_text(text)
    elif args.check:
        require(verify(args.out)==args.out.read_text(),'Non-portable audit output')
    else:
        run(args,'audit',stage)
