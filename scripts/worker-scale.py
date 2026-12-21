#!/usr/bin/env python3
"""In-world worker budget curve. Vary only the pool limit within one Forge JVM."""
import argparse
import json
import os
from pathlib import Path
import statistics
from tempfile import TemporaryDirectory

from scale import replace, run
from paired import generation
from verify import normalize, require, stats, write

# Six-position balanced crossover. Every pair of limits occurs once as immediate
# neighbours within the six rows, in each direction.
LIMITS = (0,1,2,4,6,8)
ORDER = [LIMITS[(i+j)%6] for i in range(6) for j in (0,1,5,2,4,3)]
SCENES = ('turn256','turn384','turn512')
N,WARM = 128,32


def stage(base):
    forge=base/'forge-1.20.1'
    bench=forge/'src/benchmark/java/dev/paralleltick'
    cpus=len(os.sched_getaffinity(0)) if hasattr(os,'sched_getaffinity') else (os.cpu_count() or 1)
    replace(forge/'benchmark.gradle','-XX:ActiveProcessorCount=4',f'-XX:ActiveProcessorCount={cpus}')
    replace(bench/'forge/BenchControl.java','mode.equals("serial") ? 0 : 2', 'Integer.parseInt(mode)')
    series=bench/'benchmark/TickSeries.java'
    replace(series,'PTSCALE,workers"', 'PTSCALE,workers18,"+Runtime.getRuntime().availableProcessors()')
    replace(series,'{"villagers", "fixed", "churn", "crowd", "turn256", "turn384", "turn512"}',
            '{"turn256","turn384","turn512"}')
    replace(series,'{"serial","parallel","serial","parallel","parallel","serial","parallel","serial","serial","parallel"}',
            '{'+','.join(f'"{i}"' for i in [*LIMITS,*ORDER])+'}')
    replace(series,'pre = 2;', 'pre = 6;')
    replace(series,'N = 384, W = 128',f'N = {N}, W = {WARM}')


def compute(folder,dest):
    text=normalize(folder/'workers.log',SCENES)
    rows=iter(text.splitlines())
    def take(prefix):
        line=next(rows)
        require(line.startswith(prefix),'Missing '+prefix)
        return line
    loader=take('PTMODE,')
    require(take('PTWORLD,')=='PTWORLD,0,0,0','Wrong runtime')
    marker=take('PTSCALE,').split(',')
    require(marker[:2] in (['PTSCALE','workers16'],['PTSCALE','workers17'],['PTSCALE','workers18']) and len(marker)==3 and int(marker[2])>0,'Processor count')
    require(loader==('PTMODE,current,5' if marker[1] in ('workers17','workers18') else 'PTMODE,current,1'),'Worker hook inventory')
    if folder.parent.name.startswith('1.1.0'):
        require(marker[1]=='workers'+str(generation(folder.parent.name)), 'Wrong worker version')
    samples=[]
    for scene in SCENES:
        width=int(scene[4:])
        for w,limit in enumerate(ORDER):
            before=stats(take('PTBEFORE,'))
            cost=take('PTCOST,').split(',')
            require(cost[1:5]==[scene,str(w),str(limit),str(N)],'Crossover order')
            threads,main,pool,process,heap,extra,duration=map(int,cost[5:])
            require(0<=threads<=limit and min(main,process,heap,duration)>0 and min(pool,extra)>=0,
                    'Cost counters')
            jvm=take('PTJVM,').split(',')
            require(jvm[1:4]==[scene,'0',str(N)] and min(map(int,jvm[4:]))>=0,'JVM sample')
            after=stats(take('PTAFTER,'))
            for state in (before,after):
                require(state['live']=='true' and state['reason']=='verified' and state['faults']==state['fallback']=='0'
                        and state['costSampling']=='false' and int(state['workerLimit'])==limit
                        and state['policy']==('adaptive' if limit else 'serial'), 'Worker budget')
            def diff(k):
                return int(after[k])-int(before[k])
            if marker[1] in ('workers17','workers18'):
                require(diff('senseQueries')==N*32 and diff('senseReads')==N*(width+1) and
                        diff('senseHits')+diff('senseReads')==N*width*32 and diff('senseOther')==0,
                        'Worker query coverage')
            if marker[1]=='workers18':
                require(diff('sizedQueries')==N*32 and diff('changedSizes')==0,'Worker query hints')
            used,sent,contributors=diff('parallelUsed'),diff('submitted'),int(after['maxContributors'])
            require(0<=used<=sent and 0<=contributors<=threads and
                    diff('cartQueries')==N*(width-31) and diff('applied')==N*32 and
                    diff('direct')+diff('reused')+used==N*32, 'Work changed')
            require((not used or contributors*pool>0) and (limit or used==sent==pool==extra==0),'Worker accounting')
            ns=json.loads(take('PTNS,')[5:])
            steps=json.loads(take('PTSTEPS,')[8:])
            require(len(ns)==len(steps)==N and min(ns)>0 and min(steps)>0,'Timing windows')
            samples.append(dict(width=width,limit=limit,main=main,pool=pool,process=process,times=ns,
                                used=used,sent=sent,contributors=contributors,steps=steps))
        calls=(6*640+len(ORDER)*(N+WARM))*32
        require(take('PTREPLAY,')==f'PTREPLAY,{scene},{width-31},32,{width},{calls}','Replay coverage')
    take('All 1 required tests passed')
    take('BUILD SUCCESSFUL')
    require(not list(rows),'Duplicate results')
    summary=[]
    for scene in SCENES:
        for limit in LIMITS:
            group=[r for r in samples if r['width']==int(scene[4:]) and r['limit']==limit]
            ns=sorted(x for r in group for x in r['times'])
            n=len(ns)
            require(n==6*N, 'Unbalanced window count')
            total=sum(ns)
            cpu=sum(r['main']+r['pool'] for r in group)
            windows=[sum(r['times']) for r in group]
            if limit==0:
                reference,baseline=total,cpu
                control=windows
            # Each consecutive block of six limits contains one window of every arm.
            # Compare full windows inside that block, including all slower ticks.
            wins=sum(x<y for x,y in zip(windows,control,strict=True))
            summary.append(dict(scene=scene,limit=limit,cpus=marker[2],n=n,mean_ms=round(total/n/1e6,6),
                                p50_ms=statistics.median(ns)/1e6,p99_ms=ns[(99*n-1)//100]/1e6,
                                speed=round(reference/total,5),wins=wins,cpu_ratio=round(cpu/baseline,5),
                                step_ms=round(sum(sum(r['steps']) for r in group)/n/1e6,6),
                                **{k+'_us':round(sum(r[k] for r in group)/n/1000,3) for k in ('main','pool','process')},
                                used=sum(r['used'] for r in group),sent=sum(r['sent'] for r in group),
                                max_contributors=max(r['contributors'] for r in group)))
    dest.mkdir(parents=True,exist_ok=True)
    (dest/'workers.log').write_text(text)
    write(dest/'summary.csv',summary)


if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('out',type=Path)
    ap.add_argument('--offline',action='store_true')
    action=ap.add_mutually_exclusive_group()
    action.add_argument('--create',type=Path)
    action.add_argument('--check',action='store_true')
    args=ap.parse_args()
    if args.check:
        with TemporaryDirectory() as t:
            compute(args.out,Path(t))
            for file in Path(t).iterdir():
                require(file.read_bytes()==(args.out/file.name).read_bytes(),file.name+' differs')
    elif args.create:
        compute(args.out,args.create)
    else:
        run(args,'workers',stage)
