#!/usr/bin/env python3
"""An autonomous sensor trial with all four controls in the same Forge world."""
import argparse
import json
from pathlib import Path
import shutil
import statistics
from tempfile import TemporaryDirectory

from paired import adapt, current_arm, generation
from scale import ROOT, replace, run
from verify import normalize, require, stats, write

SCHEDULE = 'ABDCBCADCDBADACB'


def stage(base):
    replace(base/'forge-1.20.1/src/benchmark/java/dev/paralleltick/benchmark/TickSeries.java',
            'PTSCALE,piglins','PTSCALE,paired')
    adapt(base)
    src = base/'forge-1.20.1/src'
    bench = src/'benchmark/java/dev/paralleltick/benchmark'
    shutil.copyfile(ROOT/'bench/PiglinTrial.java',bench/'PiglinTrial.java')
    replace(bench.parent/'forge/BenchControl.java','private static boolean previous;',
            'private static boolean previous; public static boolean original;')
    replace(src/'main/java/dev/paralleltick/forge/mixin/LiveCartMixin.java','!dev.paralleltick.forge.BenchControl.cartIndex(level)',
            'dev.paralleltick.forge.BenchControl.original || !dev.paralleltick.forge.BenchControl.cartIndex(level)')
    replace(bench.parent/'forge/BenchControl.java', 'if (previous) return level.getEntitiesOfClass',
            'if (BenchControl.original) return level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class, bounds, original);\n'
            '        if (previous) return level.getEntitiesOfClass')
    sensor = bench/'SensorBenchmark.java'
    start = sensor.read_text().split('        double y = 220;')[0]
    sensor.write_text(start+'''        PiglinTrial trial = new PiglinTrial(test,x,z);
        test.runAfterDelay(40,trial::advance);
    }
}
''')
    replace(src/'main/java/dev/paralleltick/forge/mixin/LiveSensorMixin.java',
            'if (!dev.paralleltick.forge.BenchControl.apply(level, observer, candidates)) candidates.sort(original);',
            'dev.paralleltick.benchmark.PiglinTrial.sort(level, observer, candidates, original);')


def compute(folder,dest):
    data = normalize(folder/'piglins.log', ('piglins',))
    version = 18 if ',release,' in data else 17 if ',alpha17,' in data else 16 if ',alpha16,' in data else 15
    if folder.parent.name.startswith('1.1.0'):
        require(generation(folder.parent.name)==version, 'Wrong piglin archive')
    modes = ('original',f'alpha{version-1}',current_arm(version),'serial')
    rows = iter(data.splitlines())

    def take(prefix):
        row = next(rows)
        require(row.startswith(prefix), 'Expected '+prefix)
        return row

    require(take('PTMODE,')==f'PTMODE,current,{5 if version>=17 else 1}', 'Hook missing')
    seed,x,z = map(int,take('PTWORLD,').split(',')[1:])
    require(seed==x%16==z%16==0, 'World mismatch')
    measured = []
    for w, letter in enumerate(SCHEDULE):
        mode = modes[ord(letter)-65]
        before = stats(take('PTBEFORE,'))
        cost = take('PTCOST,').split(',')
        require(cost[1:5]==['piglins',str(w),mode,'200'], 'Wrong arm')
        threads,main,pool,process,heap,extra,elapsed,calls = map(int,cost[5:])
        require(min(main,process,heap,elapsed)>0 and min(pool,extra)>=0 and calls==800, 'Timing counters')
        require(0<=threads<=2 and (mode in ('alpha15','alpha16','alpha17','release') or threads==pool==extra==0), 'Unexpected workers')
        jvm = take('PTJVM,').split(',')
        require(jvm[1:4]==['piglins','0','200'] and min(map(int,jvm[4:]))>=0,'JVM')
        after = stats(take('PTAFTER,'))
        policy = 'serial' if mode in ('original','serial') else 'adaptive'
        for state in (before,after):
            require(state['live']=='true' and state['policy']==policy and state['reason']=='verified' and
                    state['faults']==state['fallback']=='0' and state['costSampling']=='false', 'Invalid live state')
        def delta(key):
            return int(after[key])-int(before[key])
        if version >= 16 and mode!='alpha15':
            require(delta('cartQueries')==(0 if mode=='original' else 80*200), 'Cart index arm')
        if version>=17:
            if mode=='alpha16':
                require('senseQueries' not in after, 'Previous arm contamination')
            elif mode=='original':
                require(delta('senseQueries')==0,'Original arm contamination')
            else:
                require(delta('senseQueries')==calls and delta('senseReads')+delta('senseHits')==159*calls
                        and delta('senseOther')==0, 'Piglin query coverage')
        if version==18:
            if mode=='alpha17':
                require('sizedQueries' not in after,'Previous mode contamination')
            else:
                require(delta('sizedQueries')==(0 if mode=='original' else calls)
                        and not delta('changedSizes'),'Piglin list hints')
        active = mode in ('alpha15','alpha16','alpha17','release','serial')
        require(delta('applied')==calls*active and delta('bypass')==calls*(mode=='alpha14'), 'Observer count')
        require(delta('applied')==sum(map(delta,('reused','direct','parallelUsed'))),'Adoption count')
        if mode!='alpha14':
            require(delta('netherOrders')==delta('applied'), 'Piglin count')
        require(0<=delta('parallelUsed')<=delta('submitted') and
                (mode in ('alpha15','alpha16','alpha17','release') or delta('submitted')==0), 'Dispatch count')
        ticks = json.loads(take('PTNS,')[5:])
        require(len(ticks)==200 and min(ticks)>0,'Missing ticks')
        measured.append(dict(mode=mode,window=w,main=main,pool=pool,process=process,calls=calls,
                        applied=delta('applied'),reused=delta('reused'),submitted=delta('submitted'),
                        used=delta('parallelUsed'),gc=int(jvm[6]),jit=int(jvm[4]),ticks=ticks))
    require(take('PTREPLAY,')=='PTREPLAY,piglins,80,80,159,4800','Missing order checks')
    take('All 1 required tests passed')
    take('BUILD SUCCESSFUL')
    require(not list(rows),'Unexpected output')
    summary = []
    for mode in modes:
        group = [r for r in measured if r['mode']==mode]
        require(sorted(r['window']%4 for r in group)==[0,1,2,3], 'Position balance')
        times = sorted(n for r in group for n in r['ticks'])
        summary.append(dict(mode=mode,n=len(times),mean_ms=round(statistics.mean(times)/1e6,6),
                            p50_ms=statistics.median(times)/1e6,p99_ms=times[791]/1e6,
                            **{k+'_us': round(sum(r[k] for r in group)/800000,4) for k in ('main','pool','process')},
                            **{k:sum(r[k] for r in group) for k in ('calls','applied','reused','submitted','used','jit','gc')}))
    dest.mkdir(parents=True,exist_ok=True)
    (dest/'piglins.log').write_text(data)
    write(dest/'summary.csv',summary)


if __name__=='__main__':
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('out',type=Path)
    ap.add_argument('--offline',action='store_true')
    action = ap.add_mutually_exclusive_group()
    action.add_argument('--create',type=Path)
    action.add_argument('--check',action='store_true')
    args = ap.parse_args()
    if args.create:
        compute(args.out,args.create)
    elif args.check:
        with TemporaryDirectory() as tmp:
            compute(args.out,Path(tmp))
            for name in ('piglins.log','summary.csv'):
                require((args.out/name).read_bytes()==(Path(tmp)/name).read_bytes(),'Mismatch '+name)
    else:
        run(args,'piglins',stage)
