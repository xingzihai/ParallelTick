#!/usr/bin/env python3
"""Freely moving villagers with normal gravity, movement speed and Brain scheduling in two adjacent chunks."""
import argparse
import re
from pathlib import Path
from tempfile import TemporaryDirectory
import shutil
import statistics
import json
from paired import adapt, sequence
from scale import ROOT, replace, run
from verify import normalize, require, stats, write

N = 160
COUNT = 80
SCENE = 'villagers'


def prepare(base, vanilla, solo=None):
    benchmark=base/'forge-1.20.1/src/benchmark/java/dev/paralleltick/benchmark'
    shutil.copyfile(ROOT/'bench/Roaming.java',benchmark/'Roaming.java')
    series=benchmark/'TickSeries.java'
    if solo:
        require(not vanilla and re.fullmatch(r'1\.\d+\.\d+',solo),'Bad solo version')
        replace(series,'PTSCALE,current','PTSCALE,roam-'+solo)
        replace(series,'pre = 2;', 'pre = 1;')
        replace(series,'{"serial","parallel","serial","parallel","parallel","serial","parallel","serial","serial","parallel"}',
                '{'+','.join(['"parallel"']*7)+'}')
    elif not vanilla:
        adapt(base)
        replace(series,'PTSCALE,paired18','PTSCALE,roam18')
    else:
        replace(series,'PTSCALE,vanilla','PTSCALE,roam-vanilla')
        replace(series,'variant,variant,variant,variant,variant','variant,variant,variant,variant,variant,variant,variant')
    replace(series,'{"villagers", "fixed", "churn", "crowd", "turn256", "turn384", "turn512"}','{"villagers"}')
    replace(series,'N = 384, W = 128' if vanilla or solo else 'N = 128, W = 32',f'N = {N}, W = 40')
    replace(series,'640 : 1920','640 : 640')
    replace(series,'void verify(String scene);','void verify(String scene);\n        void inspect(boolean begin,int n);')
    replace(series,'fixture.counters(name,true);','fixture.inspect(true,N); fixture.counters(name,true);')
    replace(series,'fixture.counters(name,false);','fixture.counters(name,false); fixture.inspect(false,N);')
    if vanilla:
        path=base/'vanilla-bench/VanillaBench.java'
        replace(path,'import dev.paralleltick.benchmark.TickSeries;', 'import dev.paralleltick.benchmark.*;')
        replace(path.parent/'run.sh','"$benchmark/java/dev/paralleltick/benchmark/Cost.java"',
                '"$benchmark/java/dev/paralleltick/benchmark/Cost.java" "$benchmark/java/dev/paralleltick/benchmark/Roaming.java"')
    else:
        path=benchmark/'ForgeFixture.java'

    # One symbol-neutral layout. Actors start two blocks apart along X. The outer
    # three-block wall contains normal pathfinding without teleporting the actors.
    layout='''case "villagers" -> {
                    FORCE
                    for (int a=0;a<24;a++) for (int b=0;b<16;b++) {
                        int height=(a==0 || a==23 || b==0 || b==15) ? 3 : 0;
                        for (int h=0;h<=height;h++) {
                            var at=new POS(x+a,219+h,z+b);
                            FLOOR
                        }
                    }
                    for (int i=0;i<Roaming.COUNT;i++) {
                        var v=NEW_MOB;
                        v.MOVE(x+2.5+2*(i%10),220,z+2.5+(i/10)+(i/10)/2);
                        if (!ADD) throw new AssertionError("Actor not spawned");
                        villagers.add(v);
                    }
                }
                '''
    inspector='''private final Roaming roaming=new Roaming();
        @Override public void inspect(boolean first,int n) {
            roaming.begin();
            for (int i=0;i<villagers.size();i++) {
                var v=villagers.get(i);
                roaming.inspect(first,i,v.AGE,v.X()-x,v.Y(),v.Z()-z,v.ALIVE(),n);
            }
            roaming.finish(first,n);
        }

        '''
    symbols={
        'FORCE':('if (!level.u().contains(clt.c(1,0))) level.a(1,0,true);',
                 'level.setChunkForced(1,0,true);'),
        'POS':('gu','BlockPos'),
        'FLOOR':('place(at,cpo.b);','level.setBlockAndUpdate(at,Blocks.STONE.defaultBlockState()); floors.add(at);'),
        'NEW_MOB':('new byb(bfn.bf,level)','new Villager(EntityType.VILLAGER,level)'),
        'MOVE':('e','setPos'),'ADD':('level.b(v)','level.addFreshEntity(v)'),
        'AGE':('ag','tickCount'), 'X()':('dn()','getX()'), 'Y()':('dp()','getY()'),
        'Z()':('dt()','getZ()'),'ALIVE':('bs','isAlive')}
    for k,pair in symbols.items():
        value = pair[0 if vanilla else 1]
        pattern=r'(?<!\w)'+re.escape(k)+r'(?!\w)'
        layout=re.sub(pattern,value,layout)
        inspector=re.sub(pattern,value,inspector)
    code=path.read_text()
    start=code.index('case "villagers" -> {')
    end=code.index('case "hoppers"',start)
    code=code[:start]+layout+code[end:]
    start=code.index('@Override public void verify(String scene)')
    end=code.index('@Override public void clear()',start)
    code=code[:start]+inspector+'''@Override public void verify(String scene) {
            if (villagers.size()!=Roaming.COUNT) throw new AssertionError();
            System.out.println("PTVILLAGERS,"+villagers.size());
        }

        '''+code[end:]
    path.write_text(code)


# A second process runs only the shipping mode. The server and worker pool must
# survive the complete run, including the gaps between measured windows.
SOAK_WINDOWS = 75


def prepare_soak(base):
    prepare(base,False)
    series=base/'forge-1.20.1/src/benchmark/java/dev/paralleltick/benchmark/TickSeries.java'
    replace(series,'PTSCALE,roam18','PTSCALE,continuous18')
    replace(series,'pre = 3;', 'pre = 1;')
    old=['alpha17','release','serial']+sequence(18)
    original='new String[]{'+','.join('"'+label+'"' for label in old)+'}'
    replace(series,original,'new String['+str(SOAK_WINDOWS+1)+']')
    replace(series,'fixture.reset(mode);','if (block == 0) fixture.reset(mode);')
    replace(series,'mode = modes[block];','mode = "release";')


def read(file, vanilla, continuous=False, solo=None):
    raw=normalize(file,(SCENE,))
    rows=iter(raw.splitlines())
    def take(prefix):
        s=next(rows,'')
        require(s.startswith(prefix),f'Expected {prefix}, got {s[:70]}')
        return s
    hooks = 6 if solo and not solo.startswith('1.1.') else 5
    require(take('PTMODE,')==('PTMODE,vanilla,0' if vanilla else f'PTMODE,current,{hooks}'),'Wrong hooks')
    require(take('PTWORLD,')=='PTWORLD,0,0,0','Wrong world')
    require(take('PTSCALE,')==('PTSCALE,roam-'+solo if solo else 'PTSCALE,continuous18' if continuous else 'PTSCALE,roam-vanilla' if vanilla else 'PTSCALE,roam18'),'Wrong fixture')
    groups=[]
    schedule=['parallel']*6 if solo else ['release']*SOAK_WINDOWS if continuous else ['vanilla']*6 if vanilla else sequence(18)
    previous=None
    for index,mode in enumerate(schedule):
        if not vanilla:
            before=stats(take('PTBEFORE,'))
        cost=take('PTCOST,').split(',')
        require(cost[1:5]==[SCENE,str(index),mode,str(N)],'Crossover order')
        threads,main,pool,process,heap,extra,wall=map(int,cost[5:])
        require(min(main,process,heap,wall)>0 and min(threads,pool,extra)>=0 and threads<=2,'Bad counters')
        require(mode not in ('vanilla','serial') or threads==pool==extra==0,'Unexpected background sorting')
        jvm=take('PTJVM,').split(',')
        require(jvm[1:4]==[SCENE,'0',str(N)] and min(map(int,jvm[4:]))>=0,'Bad JVM report')
        if not vanilla:
            after=stats(take('PTAFTER,'))
            for state in (before,after):
                require(state['live']=='true' and state['faults']==state['fallback']=='0' and
                        state['policy']==('serial' if mode=='serial' else 'adaptive') and
                        ('sizedQueries' in state)==(mode!='alpha17'),'Wrong roaming session')
            if continuous and previous is not None:
                require(int(before['senseQueries'])>int(previous['senseQueries']) and
                        int(before['sizedQueries'])>=int(previous['sizedQueries']), 'Session reset during endurance run')
            previous=after
            def delta(k):
                return int(after[k])-int(before[k])
            require(delta('senseQueries')==delta('applied')+delta('bypass')==COUNT*N//20,
                    'Unexpected autonomous sensor count')
            require(delta('applied')==sum(map(delta,['parallelUsed','reused','direct'])),'Lost query')
        pop=take('PTREPLAY,roam,').split(',')
        require(pop[2:4]==[str(COUNT),str(N*COUNT)] and len(pop)==6,'Entity tick coverage')
        moved,crossed=map(int,pop[4:])
        require(0<=moved<=COUNT and 0<=crossed<=COUNT,'Motion counters')
        times=json.loads(take('PTNS,')[5:])
        require(len(times)==N and min(times)>0,'Missing ticks')
        groups.append(dict(mode=mode,ns=times,moved=moved,crossed=crossed,main=main,pool=pool,
                           heap=heap+extra,used=0 if vanilla else delta('parallelUsed')))
    require(take('PTVILLAGERS,')=='PTVILLAGERS,80','Population changed')
    take('All 1 required tests passed')
    if not vanilla:
        take('BUILD SUCCESSFUL')
    require(not list(rows),'Unexpected rows')
    return raw,groups


def endurance(file):
    text,rows=read(file,False,True)
    require(len(rows)==SOAK_WINDOWS and sum(r['moved'] for r in rows)>0 and
            sum(r['crossed'] for r in rows)>0,'Insufficient autonomous movement')
    return text


def compute(folder,dest):
    groups=[]
    for mode in ['vanilla','paired']:
        text,data=read(folder/(mode+'.log'),mode=='vanilla')
        (dest/(mode+'.log')).write_text(text)
        groups.extend(data)
    result=[]
    for arm in ('vanilla','alpha17','serial','release'):
        records=[r for r in groups if r['mode']==arm]
        ticks=sorted(t for r in records for t in r['ns'])
        def total(field):
            return sum(r[field] for r in records)
        require(len(ticks)==6*N and total('moved')>0 and total('crossed')>0, 'No motion or chunk crossing')
        result.append(dict(mode=arm,n=len(ticks),mean_ms=round(statistics.mean(ticks)/1e6,6),
                           median_ms=statistics.median(ticks)/1e6,p99_ms=ticks[(len(ticks)*99-1)//100]/1e6,
                           actor_ticks=COUNT*len(ticks),moved=total('moved'),crossed=total('crossed'),
                           cpu_us=round((total('main')+total('pool'))/len(ticks)/1000,4),
                           bytes_per_tick=round(total('heap')/len(ticks)),parallel_used=total('used')))
    write(dest/'summary.csv',result)


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('out',type=Path)
    parser.add_argument('--offline',action='store_true')
    group=parser.add_mutually_exclusive_group(required=True)
    group.add_argument('--server',type=Path)
    group.add_argument('--endurance',action='store_true',help='Validate a normalized continuous.log')
    group.add_argument('--forge',action='store_true')
    group.add_argument('--check',action='store_true')
    group.add_argument('--create',type=Path)
    args=parser.parse_args()
    if args.endurance:
        require(endurance(args.out)==args.out.read_text(), 'Non-portable continuous log')
    elif args.check:
        with TemporaryDirectory() as tmp:
            compute(args.out,Path(tmp))
            for file in Path(tmp).iterdir():
                require(file.read_bytes()==(args.out/file.name).read_bytes(),'Roaming archive mismatch')
    elif args.create:
        args.create.mkdir(exist_ok=False,parents=True)
        compute(args.out,args.create)
    else:
        run(args,'vanilla' if args.server else 'paired',lambda base:prepare(base,bool(args.server)))
