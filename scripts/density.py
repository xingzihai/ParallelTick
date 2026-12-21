#!/usr/bin/env python3
"""Same-chunk entity density ladder, separate from the seven-scene regression suite."""
import argparse
import json
from pathlib import Path
import shutil
import statistics
from tempfile import TemporaryDirectory

from paired import adapt, current_arm, generation
from scale import ROOT, replace, run
from verify import normalize, require, stats, write

SIZES = (128,512,1024,2048,4096)
SCENES = ['stands'+str(n) for n in SIZES]
SAMPLES = 48


def fixture(base, vanilla, reverse=False):
    """Keep the same Density driver in both loaders. Substitute only mapped entity access."""
    bench = base/'forge-1.20.1/src/benchmark/java/dev/paralleltick/benchmark'
    shutil.copyfile(ROOT/'bench/Density.java', bench/'Density.java')
    if vanilla:
        root = base/'vanilla-bench'
        replace(root/'run.sh','"$benchmark/java/dev/paralleltick/benchmark/Cost.java"',
                '"$benchmark/java/dev/paralleltick/benchmark/Cost.java" "$benchmark/java/dev/paralleltick/benchmark/Density.java"')
        replace(root/'run.sh','timeout 300 java','timeout 900 java')
        path = root/'VanillaBench.java'
        replace(path,'import dev.paralleltick.benchmark.TickSeries;', 'import dev.paralleltick.benchmark.*;')
        replace(path,'new TickSeries(new Fixture(level, x, z))','new Density(new Fixture(level, x, z),true)')
        replace(path,'pq helper, TickSeries series','pq helper, Density series')
    else:
        if reverse:
            replace(bench/'Density.java','"AB" + "ABBAABBAABBA"','"BA" + "BAABBAABBAAB"')
        adapt(base)
        path = bench/'ForgeFixture.java'
        replace(bench/'SensorBenchmark.java','new TickSeries(new ForgeFixture(level, x, z))',
                'new Density(new ForgeFixture(level, x, z),false)')
        replace(bench/'SensorBenchmark.java','GameTestHelper test, TickSeries series','GameTestHelper test, Density series')
    replace(path,'implements TickSeries.Fixture','implements Density.World')
    template = '''private final ArrayList<ArmorStand> stands = new ArrayList<>();
    private int startAge;
    @Override public void checkStands(int count, int elapsed) {
        if (stands.size()!=count) throw new AssertionError("Missing stands");
        if (elapsed==0) startAge=stands.get(0).tickCount;
        for (int i=0;i<count;i++) {
            var a=stands.get(i);
            if (!a.isAlive() || a.tickCount!=startAge+elapsed ||
                    a.getX()!=x+.5+i%16 || a.getY()!=208+i/256 || a.getZ()!=z+.5+(i/16)%16)
                throw new AssertionError("Tick or position mismatch "+i);
        }
    }
    @Override public void setup(String scene) {
        int count = Integer.parseInt(scene.substring(6));
        for (int i=0;i<count;i++) {
            var a = new ArmorStand(EntityType.ARMOR_STAND,level);
            a.setNoGravity(true);
            a.setPos(x+.5+i%16,208+i/256,z+.5+(i/16)%16);
            if (!level.addFreshEntity(a)) throw new AssertionError("Failed to spawn");
            stands.add(a);
        }
    }
    @Override public void clear() {
        for (var a:stands) a.discard();
        stands.clear();
    }
    @Override public void verify(String scene) {}
'''
    if vanilla:
        for word,symbol in [('ArmorStand','bux'),('tickCount','ag'),('EntityType.ARMOR_STAND','bfn.d'),
                            ('isAlive','bs'),('getX','dn'),('getY','dp'),('getZ','dt'),('setNoGravity','e'),
                            ('setPos','e'),('addFreshEntity','b'),('discard','ai')]:
            template = template.replace(word,symbol)
    source = path.read_text()
    start = source.index('@Override public void setup(String scene)')
    end = source.index('\n    }\n\n    private static void run(',start) if vanilla else source.rindex('\n}')
    path.write_text(source[:start]+template+source[end:])


def parse(text,vanilla,reverse=False):
    rows = iter(text.splitlines())
    def take(prefix):
        line=next(rows)
        require(line.startswith(prefix), 'Expected '+prefix+', got '+line[:60])
        return line
    loader=take('PTMODE,')
    require(take('PTWORLD,')=='PTWORLD,0,0,0','Unexpected world')
    sequence = 'V'*6 if vanilla else 'ABBAABBAABBA'
    if reverse:
        sequence='BAABBAABBAAB'
    marker=take('PTSCALE,')
    version=18 if not vanilla and marker.startswith('PTSCALE,density18,') else 17 if not vanilla and marker.startswith('PTSCALE,density17,') else 16
    require(loader==('PTMODE,vanilla,0' if vanilla else f'PTMODE,current,{5 if version>=17 else 1}'), 'Wrong loader')
    require(marker==f'PTSCALE,density{version},'+('V' if vanilla else 'BA' if reverse else 'AB')+sequence,'Wrong schedule')
    data=[]
    for name,count in zip(SCENES,SIZES):
        for w,arm in enumerate(sequence):
            mode = {'V':'vanilla','A':f'alpha{version-1}','B':current_arm(version)}[arm]
            if not vanilla:
                before = stats(take('PTBEFORE,'))
            cost = take('PTCOST,').split(',')
            require(cost[1:5]==[name,str(w),mode,str(SAMPLES)], 'Wrong measurement')
            threads,main,pool,process,heap,extra,elapsed = map(int,cost[5:])
            require(threads==pool==extra==0 and min(main,process,heap,elapsed)>0,'Missing costs')
            jvm=take('PTJVM,').split(',')
            require(jvm[1:4]==[name,'0',str(SAMPLES)] and min(map(int,jvm[4:]))>=0,'JVM')
            if not vanilla:
                after=stats(take('PTAFTER,'))
                for state in (before,after):
                    require(state['live']=='true' and state['reason']=='verified' and state['faults']=='0' and
                            state['submitted']=='0' and state['applied']=='0', 'Unexpected session')
                if version>=17:
                    require(('senseQueries' in after)==(version==18 or arm=='B') and after.get('senseQueries','0')=='0',
                            'Incorrect sense arm in stand-only test')
                if arm=='B' or version>=17:
                    require(int(after['cartQueries'])-int(before['cartQueries'])==count*SAMPLES, 'Index count')
                else:
                    require('cartQueries' not in after,'Wrong control')
            times = json.loads(take('PTNS,')[5:])
            require(len(times)==SAMPLES and min(times)>0, 'Missing ticks')
            require(take('PTREPLAY,')==f'PTREPLAY,{name},{count},{count*SAMPLES}', 'Wrong actor ages')
            data.append(dict(count=count,mode=mode,times=times,main=main,process=process,heap=heap,
                             gc=int(jvm[6]),jit=int(jvm[4])))
    take('All 1 required tests passed')
    if not vanilla:
        take('BUILD SUCCESSFUL')
    require(not list(rows),'Unexpected output')
    return data


def single(folder,dest):
    text = normalize(folder/'vanilla.log',SCENES)
    markers = [line for line in text.splitlines() if line.startswith('PTSCALE,affinity,')]
    require(len(markers)==1 and text.splitlines()[1]==markers[0] and markers[0].split(',')[2].isdigit(),
            'Invalid density CPU affinity')
    data = parse(text.replace(markers[0]+'\n','',1),True)
    summarize(dest,data,{'vanilla':text},('vanilla',))


def compute(folder,dest,reverse=False):
    if reverse:
        text=normalize(folder/'paired.log',SCENES)
        version=18 if 'PTSCALE,density18,BA' in text else 17
        require(f'PTSCALE,density{version},BA' in text,'Unexpected reverse control')
        if folder.parent.name.startswith('1.1.0'):
            require(generation(folder.parent.name)==version,'Wrong reverse archive')
        return summarize(dest,parse(text,False,True),{'paired':text},(f'alpha{version-1}',current_arm(version)))
    data=[]
    logs={}
    for mode in ('vanilla','paired'):
        text = normalize(folder/(mode+'.log'),SCENES)
        data.extend(parse(text,mode=='vanilla'))
        logs[mode]=text
    version=18 if 'PTSCALE,density18,' in logs['paired'] else 17 if 'PTSCALE,density17,' in logs['paired'] else 16
    if folder.parent.name.startswith('1.1.0'):
        require(generation(folder.parent.name)==version, 'Wrong density control')
    summarize(dest,data,logs,('vanilla',f'alpha{version-1}',current_arm(version)))


def summarize(dest,data,logs,modes):
    summary=[]
    for count in SIZES:
        for mode in modes:
            group=[r for r in data if r['count']==count and r['mode']==mode]
            times=sorted(t for r in group for t in r['times'])
            n=len(times)
            require(n==SAMPLES*6,'Unbalanced groups')
            summary.append(dict(count=count,mode=mode,n=n,total_ns=sum(times),
                                mean_ms=round(statistics.mean(times)/1e6,6),median_ms=statistics.median(times)/1e6,
                                p99_ms=times[(99*n-1)//100]/1e6,
                                **{k+'_us':round(sum(r[k] for r in group)/n/1000,3) for k in ('main','process')},
                                bytes_per_tick=round(sum(r['heap'] for r in group)/n),
                                **{k+'_ms':sum(r[k] for r in group) for k in ('jit','gc')}))
    dest.mkdir(parents=True,exist_ok=True)
    for mode,text in logs.items():
        (dest/(mode+'.log')).write_text(text)
    write(dest/'summary.csv',summary)


if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('out',type=Path)
    ap.add_argument('--offline',action='store_true')
    ap.add_argument('--reverse',action='store_true',help='Forge only, invert the two arms at every window position')
    action=ap.add_mutually_exclusive_group(required=True)
    action.add_argument('--server',type=Path)
    action.add_argument('--forge',action='store_true')
    action.add_argument('--create',type=Path)
    action.add_argument('--check',action='store_true')
    args=ap.parse_args()
    require(not (args.server and args.reverse),'Reverse crossover is Forge only')
    if args.check:
        with TemporaryDirectory() as t:
            compute(args.out,Path(t),args.reverse)
            for f in Path(t).iterdir():
                require(f.read_bytes()==(args.out/f.name).read_bytes(),'Density data mismatch')
    elif args.create:
        compute(args.out,args.create,args.reverse)
    else:
        run(args,'paired' if args.forge else 'vanilla',lambda b:fixture(b,not args.forge,args.reverse))
