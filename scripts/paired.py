#!/usr/bin/env python3
"""Interleave the previous release, current release and one control in one Forge world."""
import argparse
import re
import tempfile
from pathlib import Path

from scale import ROOT, SCENES, replace, run
from scale_report import summarize_group
from verify import FIELDS, check_snapshot, normalize, require, stats, write

# Every mode occurs twice in each position. No adjacent modes are identical.
ORDERS = ('ABC', 'BCA', 'CAB', 'ACB', 'CBA', 'BAC')
N, WARM = 128, 32
RELEASE = r'([5-9]|1[0-8])'
CONTROL = """
    private static boolean previous;

    public static void reset(MinecraftServer server, String mode) {
        LiveSort.stop(server);
        EarlierSort.stop(server);
        if (mode.equals("unsampled")) System.setProperty("paralleltick.costSampling", "false");
        else System.clearProperty("paralleltick.costSampling");
        previous = mode.equals("@OLD@");
        if (previous) EarlierSort.start(server, 2, null);
        else LiveSort.start(server, mode.equals("serial") ? 0 : 2, null);
    }

    public static boolean cartIndex(net.minecraft.world.level.Level level) {
        return previous ? EarlierSort.cartIndex(level) : LiveSort.cartIndex(level);
    }

    public static java.util.List<net.minecraft.world.entity.LivingEntity> nearby(
            net.minecraft.server.level.ServerLevel level, net.minecraft.world.entity.LivingEntity observer,
            net.minecraft.world.phys.AABB bounds, java.util.function.Predicate<? super net.minecraft.world.entity.LivingEntity> original,
            int lastSize) {
        if (previous) return level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class, bounds,
                EarlierSort.senseFilter(level, observer, original));
        return LiveSort.nearby(level, observer, bounds, original, lastSize);
    }

    public static String stats() {
        return previous ? EarlierSort.stats() : LiveSort.stats();
    }

    public static boolean apply(net.minecraft.server.level.ServerLevel level,
            net.minecraft.world.entity.LivingEntity observer,
            java.util.List<net.minecraft.world.entity.LivingEntity> candidates) {
        return previous ? EarlierSort.apply(level,observer,candidates) : LiveSort.apply(level,observer,candidates);
    }
}
"""


# Archive schema 18 is the 1.1.0 release, not another Alpha.
def generation(name):
    if name=='1.1.0':
        return 18
    match=re.fullmatch(r'1\.1\.0-alpha\.([4-9]|1[0-7])',name)
    require(match is not None, 'Unknown archive '+name)
    return int(match[1])


def current_arm(version):
    return 'release' if version==18 else 'alpha'+str(version)


def arms(version):
    return ('alpha'+str(version-1), current_arm(version), 'unsampled' if version==5 else 'serial')


def sequence(version, rotation=0):
    # Keep the six orders. Rotate their mode labels between fresh JVMs so
    # periodic stalls at a fixed global tick are not charged to one mode.
    require(rotation in (0,1,2), 'Bad rotation')
    names = arms(version)
    modes = dict(zip('ABC', names[rotation:]+names[:rotation]))
    return [modes[letter] for order in ORDERS for letter in order]


def ranking_sources(alpha):
    names = ['LiveSort.java','Prediction.java','PredictionPool.java']
    if alpha >= 5:
        names.append('SortCosts.java')
    if alpha >= 6:
        # The previous arm must run its own feedback logic, even when both
        # versions implement the same public scheduling interface.
        names.append('DispatchPolicy.java')
    if alpha >= 10:
        # A worker pool belongs to its own arm, including thread lifetime and feedback.
        names.append('SharedWorkers.java')
    if alpha >= 14:
        names.append('WorkBudget.java')
    return names


def previous(version):
    frozen = ROOT/'bench/prior'/('a'+str(version-1))
    names = ranking_sources(version-1)
    manifest = names + (['ParallelTick.java'] if version==5 else [])
    require(set(manifest)=={s.split()[1] for s in (frozen/'SHA256SUMS').read_text().splitlines()},
            'Unexpected prior source manifest')
    check_snapshot(frozen,len(manifest))
    return {name:(frozen/name).read_text(encoding='utf-8') for name in names}


def adapt(base, rotation=0):
    prop = (base/'gradle.properties').read_text()
    version = re.findall(r'^modVersion=(.+)$',prop,re.M)
    require(len(version)==1, 'Expected one modVersion')
    v = generation(version[0])
    require(v==18,'Current benchmark fixture is for 1.1.0')
    src = base/'forge-1.20.1/src'
    main = src/'main/java/dev/paralleltick/forge'
    bench = src/'benchmark/java/dev/paralleltick'
    old = bench/'earlier'
    old.mkdir()
    for name,source in previous(v).items():
        source = source.replace('dev.paralleltick.core.live','dev.paralleltick.earlier')
        if name=='LiveSort.java':
            # Keep the common mixin's marker. Only the previous ranking and
            # scheduling classes belong to the separate benchmark namespace.
            require(source.count('!Installed.class') == 1, 'Missing sensor installation check')
            source = source.replace('LiveSort','EarlierSort').replace('!Installed.class','!LiveSort.Installed.class')
            (bench/'forge/EarlierSort.java').write_text(source,encoding='utf-8')
        else:
            (old/name).write_text(source,encoding='utf-8')
    ctrl = bench/'forge/BenchControl.java'
    ctrl.write_text(ctrl.read_text().split('    public static void reset(')[0]+CONTROL.replace('@OLD@',arms(v)[0]))
    replace(main/'mixin/LiveCartMixin.java','LiveSort.cartIndex(',
            'dev.paralleltick.forge.BenchControl.cartIndex(')
    replace(main/'mixin/LiveSensorMixin.java','LiveSort.nearby(','dev.paralleltick.forge.BenchControl.nearby(')
    replace(main/'mixin/LiveSensorMixin.java','LiveSort.apply(','dev.paralleltick.forge.BenchControl.apply(')
    replace(bench/'benchmark/ForgeFixture.java','LiveSort.stats()','BenchControl.stats()')
    p = bench/'benchmark/TickSeries.java'
    suffix = f',r{rotation}' if rotation else ''
    replace(p,'PTSCALE,paired',f'PTSCALE,paired{v}{suffix}')
    replace(p,'N = 384, W = 128',f'N = {N}, W = {WARM}')
    replace(p,'pre = 2;', 'pre = 3;')
    modes = list(arms(v)) + sequence(v, rotation)
    replace(p,'{"serial","parallel","serial","parallel","parallel","serial","parallel","serial","serial","parallel"}',
            '{'+','.join('"'+mode+'"' for mode in modes)+'}')


COUNTERS = FIELDS + ['directRepairs', 'parallelRepairs', 'fullChanges', 'smallGroups', 'localOnly']
SAMPLED = ('costSamples','waveSamples','rankSamples','retrySamples','laneSamples','workSamples','adoptedSamples',
           'keysNs','verifyNs','rankNs','retryNs','snapshotNs','submitNs','queueNs','workNs','adoptedNs')

POLICY = ('policySkip','policyProbe','policyBackoff','policyResume','policySamples','policyDispatchNs',
          'policyRankNs','policyWaves','policyFullUsed')


def extra_counter(key):
    return (key=='localLeads' or key.endswith(('Ns','Samples')) or key.startswith(('cost','wave','policy','budget'))) and key not in (
        'costSampling','policy')


def checks(mode, scene, before, after, threads, pool, extra, where):
    """Check identities, mode and non-overlapping main-thread counters before aggregation."""
    expected = 'serial' if mode=='serial' else 'adaptive'
    for state in (before,after):
        require(state['live']=='true' and state['reason']=='verified' and state['faults']=='0',where+' failed ordering')
        require(state['policy']==expected,where+' policy')
        if mode=='alpha4':
            require('costSampling' not in state,where+' expected uninstrumented Alpha 4')
        else:
            require(state['costSampling']==str(mode=='alpha5').lower(),where+' sampling switched')
            require(all(int(state[k])>=0 for k in SAMPLED),where+' missing cost counters')
            if mode=='alpha5':
                # Only verify exact cadence on the owner thread. Worker totals may cross a window edge.
                require(int(state['costSamples'])==(int(state['applied'])+126)//127,where+' call sampling')
                require(int(state['waveSamples'])==(int(state['batches'])+16)//17,where+' wave sampling')
            else:
                require(all(int(state[k])==0 for k in SAMPLED),where+' unexpected detailed samples')
        if mode not in ('alpha4','alpha5','unsampled'):
            require(all(int(state[k])>=0 for k in POLICY),where+' missing scheduling counters')
            batches = int(state['batches'])
            require(int(state['policySamples'])==(batches+7)//8,where+' scheduling cadence')
            # An open wave is counted on submission and settled on the next tick.
            require(0<=batches-int(state['policyWaves'])<=1,where+' unsettled batches')
            require(int(state['policyFullUsed'])<=int(state['parallelUsed']),where+' settled orders')
        else:
            require(not any(k in state for k in POLICY),where+' unexpected scheduling counters')
    extra_keys = [k for k in after if extra_counter(k)]
    require(set(extra_keys)=={k for k in before if extra_counter(k)},where+' counters changed')
    keys = COUNTERS + extra_keys
    counters = {k:int(after[k])-int(before[k]) for k in keys}
    require(min(counters.values())>=0 and counters['fallback']==0,where+' regression or fallback')
    require(counters['applied']==sum(counters[k] for k in ('reused','direct','parallelUsed')),
            where+' call breakdown')
    require(counters['parallelUsed']<=counters['submitted']<=64*counters['batches'],where+' dispatch counts')
    for k in ('direct','parallel'):
        require(counters[k+'Repairs']<=counters[k if k=='direct' else 'parallelUsed'],where+' repair count')
    if 'sharedFrames' in before or 'sharedFrames' in after or mode in ('alpha11','alpha12','alpha13','alpha14','alpha15'):
        shared = int(after['sharedFrames']) - int(before['sharedFrames'])
        require(0 <= shared <= counters['batches'],where+' invalid shared frames')
    if mode in ('alpha15','alpha16') or 'partitionRanks' in before or 'partitionRanks' in after:
        ranked = int(after['partitionRanks']) - int(before['partitionRanks'])
        require(0 <= ranked <= counters['direct']-counters['directRepairs'],where+' invalid partition count')
        require(before['netherOrders']==after['netherOrders']=='0',where+' unexpected nether sensor')
    if scene=='villagers':
        require(counters['bypass']>0 and not counters['applied'],where+' sparse path')
    else:
        require(int(before['applied'])==WARM*32 and counters['applied']==N*32,where+' sensor count')
        full = counters['direct']+counters['parallelUsed']-counters['directRepairs']-counters['parallelRepairs']
        require(full==counters['fullChanges'],where+' full change count')
    if mode=='alpha5':
        require(counters['retrySamples']<=counters['rankSamples']<=counters['costSamples'],where+' repair sampling')
        require(counters['retryNs']<=counters['rankNs'],where+' repair durations')
        require(counters['adoptedSamples']<=counters['parallelUsed'],where+' adopted samples')
    contributors = int(after['maxContributors'])
    require(0<=contributors<=threads<=2,where+' worker accounting')
    if mode=='serial' or not scene.startswith('turn'):
        require(not any([threads,pool,extra,counters['submitted'],contributors]),where+' unexpected workers')
    if counters['parallelUsed']:
        require(threads==2 and pool>0 and contributors>0,where+' worker cost')
    return dict(threads=threads,contributors=contributors,costSampling=after.get('costSampling',''),**counters)


def counters_sense(before,after,where):
    counts={k:int(after[k])-int(before[k]) for k in ('senseQueries','senseReads','senseHits','senseOther')}
    require(min(counts.values())>=0,where+' decreasing query counter')
    return counts


def parse(text, rotation=0):
    rows = iter(text.splitlines())

    def take(tag):
        row = next(rows,'')
        require(row.split(',',1)[0]==tag,'Expected '+tag+', got '+row[:80])
        return row

    def timings(tag):
        row = take(tag)
        require(row.startswith(tag+',[') and row.endswith(']'),'Malformed '+tag)
        ns = [int(n) for n in row[len(tag)+2:-1].split(',')]
        require(len(ns)==N and min(ns)>0,'Missing '+tag+' samples')
        return ns

    loader=take('PTMODE')
    require(take('PTWORLD')=='PTWORLD,0,0,0','Wrong world')
    suffix = f',r{rotation}' if rotation else ''
    marker = re.fullmatch('PTSCALE,paired'+RELEASE+suffix,take('PTSCALE'))
    require(marker is not None,'Unknown release')
    version = int(marker[1])
    require(loader==f'PTMODE,current,{5 if version>=17 else 1}', 'Missing or unexpected hooks')
    previous(version)
    schedule = sequence(version, rotation)
    results = []
    for scene in SCENES:
        for ix, mode in enumerate(schedule):
            where = f'{scene}/{ix}/{mode}'
            before = stats(take('PTBEFORE'))
            cost = take('PTCOST').split(',')
            require(cost[1:5]==[scene,str(ix),mode,str(N)],where+' wrong window')
            threads,main,pool,process,heap,extra,elapsed = map(int,cost[5:])
            require(min(main,process,heap,elapsed)>0 and min(pool,extra)>=0,where+' CPU/allocation')
            jvm = take('PTJVM').split(',')
            require(jvm[1:4]==[scene,'0',str(N)] and min(map(int,jvm[4:]))>=0,where+' JVM')
            after = stats(take('PTAFTER'))
            metrics = checks(mode,scene,before,after,threads,pool,extra,where)
            if version >= 16:
                if mode == 'alpha15':
                    require('cartQueries' not in after,where+' previous arm contaminated')
                else:
                    stands = (0 if scene=='villagers' else int(scene[4:])-31 if scene.startswith('turn')
                              else 448 if scene=='crowd' else 128)
                    require(int(after['cartQueries'])-int(before['cartQueries'])==N*stands,
                            where+' cart index inactive or missing ticks')
            if version >= 17:
                if mode=='alpha16':
                    require('senseQueries' not in before and 'senseQueries' not in after,where+' old arm contamination')
                else:
                    count=counters_sense(before,after,where)
                    metrics.update(count)
                    calls=metrics['bypass'] if scene=='villagers' else N*32
                    width=47 if scene=='villagers' else stands+31
                    require(count['senseQueries']==calls and count['senseOther']==0 and
                            count['senseReads']+count['senseHits']==calls*width,where+' query coverage')
                    if scene!='villagers':
                        require(count['senseReads']==(width+1)*N,where+' missed refresh or duplicate reads')
            if version==18:
                if mode=='alpha17':
                    require('sizedQueries' not in after and 'stalePauses' not in after,where+' release leaked')
                else:
                    sized,changed,stale=[int(after[k])-int(before[k]) for k in
                                           ('sizedQueries','changedSizes','stalePauses')]
                    require(0<=changed<=sized<=calls and stale>=0,where+' bad query hints')
                    if scene!='villagers':
                        require(sized==calls and changed==0,where+' missing capacity hints')
            ticks = timings('PTNS')
            if scene!='villagers':
                metrics['steps'] = timings('PTSTEPS')
            results.append(dict(scene=scene,mode=mode,window=ix,ticks=ticks,cpu=main,pool=pool,
                                process=process,bytes=heap+extra,jit=int(jvm[4]),gc=int(jvm[6]),**metrics))
        measured = len(schedule)*(N+WARM)
        if scene=='villagers':
            entity_age = 3*1920+measured+len(schedule)+3-1
            require(take('PTVILLAGERS')==f'PTVILLAGERS,48,{entity_age}','Villager age')
        else:
            stands = int(scene[4:])-31 if scene.startswith('turn') else 448 if scene=='crowd' else 128
            calls = (3*640+measured)*32
            require(take('PTREPLAY')==f'PTREPLAY,{scene},{stands},32,{stands+31},{calls}',scene+' incomplete replay')
    take('All 1 required tests passed')
    require(next(rows,'').startswith('BUILD SUCCESSFUL') and not list(rows),'Failed or duplicate build')
    return version,results


def summarize(group):
    row = summarize_group(group)
    row['costSampling'] = group[0]['costSampling']
    for k in group[0]:
        if extra_counter(k):
            row[k] = sum(r[k] for r in group)
    return row


def comparison(base,current,group):
    def change(key):
        return round(100*(current[key]/base[key]-1),5) if base[key] else ''
    return dict(scene=base['scene'],pair=group,baseline=base['mode'],current=current['mode'],
                baselineWindow=base['window'],currentWindow=current['window'],
                p50=change('p50_ms'),p95=change('p95_ms'),p99=change('p99_ms'),
                step=change('step_p50_ms'),cpu=change('combined_us'),process=change('process_us'),
                allocation=change('allocated_B'),saved_us=round(base['main_us']-current['main_us'],4),
                workers_us=current['workers_us'],adopted=current['parallelUsed'])


def compute(folder,dest,rotation=0):
    text = normalize(folder/'paired.log',SCENES)
    version,rows = parse(text,rotation)
    if version >= 7:
        for r in rows:
            if r['mode'] == 'alpha6':
                r['localLeads'] = 0
            require(0 <= r['localLeads'] <= 2*r['batches'], 'Local prefix accounting')
            if r['scene']!='turn256' or r['mode']=='serial':
                require(r['localLeads']==0, 'Local prefix outside eligible group')
    for directory in (folder, dest):
        release = re.fullmatch(r'1\.1\.0-alpha\.(\d+)', directory.parent.name)
        if release or directory.parent.name=='1.1.0':
            require(generation(directory.parent.name) == version, 'Archive directory and benchmark version differ')
    old,current,control = arms(version)
    windows = [dict(window=r['window'],**summarize([r])) for r in rows]
    totals,pairs = [],[]
    for scene in SCENES:
        for mode in (old,current,control):
            row = summarize([r for r in rows if r['scene']==scene and r['mode']==mode])
            require(row['n']==N*len(ORDERS),scene+' incomplete samples')
            if scene.startswith('turn') and mode!='serial':
                require(row['parallelUsed']>0 and row['contributors']==2,scene+' missing two-worker adoption')
            if scene.startswith('turn') and mode=='alpha5':
                require(min(row['waveSamples'],row['costSamples'])>0,scene+' missing samples')
            totals.append(row)
        group = [w for w in windows if w['scene']==scene]
        for start in range(0,len(group),3):
            triplet = {w['mode']:w for w in group[start:start+3]}
            for baseline in (old,control):
                pairs.append(comparison(triplet[baseline],triplet[current],start//3+1))
        print(scene,'P50 in ms',*(f"{t['mode']}={t['p50_ms']}" for t in totals[-3:]))
    (dest/'paired.log').write_text(text,encoding='utf-8')
    write(dest/'summary.csv',totals)
    write(dest/'windows.csv',windows)
    write(dest/'pairs.csv',pairs)


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('out',type=Path)
    ap.add_argument('--offline',action='store_true')
    ap.add_argument('--rotation',type=int,choices=(0,1,2), default=0, help='Rotate measured arm labels, keeping warm-up order fixed')
    action = ap.add_mutually_exclusive_group()
    action.add_argument('--create',type=Path)
    action.add_argument('--check',action='store_true')
    args = ap.parse_args()
    if args.create:
        args.create.mkdir(parents=True,exist_ok=False)
        compute(args.out,args.create,args.rotation)
    elif args.check:
        with tempfile.TemporaryDirectory() as t:
            compute(args.out,Path(t),args.rotation)
            for f in Path(t).iterdir():
                require(f.read_bytes()==(args.out/f.name).read_bytes(),f.name+' inconsistent')
    else:
        run(args,'paired',lambda base: adapt(base,args.rotation))


if __name__=='__main__':
    main()
