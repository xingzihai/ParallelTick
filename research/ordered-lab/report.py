"""Validate every trial key and recompute results from paired, untrimmed data."""
import csv, statistics, sys
from pathlib import Path

def need(condition, message):
    if not condition:
        raise ValueError(message)

MODES = [('serial',0), ('grid',0), ('tile',8)] + [('patch',x) for x in (1,2,4,8)]
CASES = [('spread',n,k) for n in (80,256,512,1024,2048) for k in (0,16,1)]
CASES += [('stacked',n,k) for n in (80,512,2048) for k in (0,1)]

def read(path):
    records = {}
    with path.open() as stream:
        for r in csv.DictReader(stream):
            n, k, i, lanes, frames, wall, cpu, checks, tested = map(int, (r[field] for field in
                'n editInterval trial lanes frames wallNs processCpuNs checks tested'.split()))
            case=(r['layout'],n,k)
            mode=(r['mode'],lanes)
            key=case,mode,i
            need(case in CASES and mode in MODES and 0<=i<21 and key not in records, str(key))
            need(wall>0 and cpu>=0 and frames==max(1,240000//(n*n)), 'bad counters')
            need(checks==n*(n-1)*frames, 'wrong coverage')
            if mode[0]=='grid':
                need(0<=tested<=checks and (case[0]!='stacked' or tested==checks), 'grid')
            elif mode[0]=='serial' or not k:
                need(tested==checks, 'serial or unchanged')
            else:
                need(checks<tested<=2*checks, 'repair count')
            records[key]=wall/frames/1e6, cpu/frames/1e6, tested/checks, checks
    need(len(records)==len(CASES)*len(MODES)*21,'missing trial')
    return records

def main(root, output):
    runs=[read(root/(name+'.csv')) for name in ('forward','reverse')]
    w=csv.writer(output,lineterminator='\n')
    w.writerow('layout n editInterval mode lanes samples medianMs meanMs p95Ms medianSpeedup meanSpeedup testedRatio processMs'.split())
    for case in CASES:
        for i in range(21):
            for key in ['patch','tile','serial','grid']:
                counts={r[case,m,i][2] for r in runs for m in MODES if m[0]==key}
                need(len(counts)==1,'different geometric work for identical input')
        for mode in MODES:
            vals=[r[case,mode,i] for r in runs for i in range(21)]
            dt,cpu,ratio,_=zip(*vals)
            med,avg=statistics.median(dt),statistics.mean(dt)
            if mode[0]=='serial':
                ref_med,ref_avg=med,avg
            metrics=[med,avg,sorted(dt)[39],ref_med/med,ref_avg/avg,statistics.mean(ratio),statistics.mean(cpu)]
            w.writerow([*case,*mode,len(dt),*(f'{x:.6f}' for x in metrics)])
    print(f'{len(runs[0])*2} recorded samples, {sum(v[3] for r in runs for v in r.values()):,} logical pair checks',file=sys.stderr)

if __name__=='__main__':
    main(Path(sys.argv[1]),sys.stdout)
