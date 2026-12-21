#!/usr/bin/env python3
"""Run the same seven in-world scenes on Mojang, Alpha 3 and Alpha 4 (two JVMs)."""
import argparse
import hashlib
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
LABELS = ('vanilla','alpha3','alpha4','reverse')
SCENES = ('villagers','fixed','churn','crowd','turn256','turn384','turn512')


def replace(file, old, new):
    s = file.read_text(encoding='utf-8')
    if s.count(old) != 1:
        raise ValueError(f'Fixture changed: {old!r}')
    file.write_text(s.replace(old,new),encoding='utf-8')


def restore4(base):
    """Restore the pre-instrumentation entry point and algorithms for historical replays."""
    frozen=ROOT/'bench/prior/a4'
    forge=base/'forge-1.20.1/src/main/java/dev/paralleltick/forge'
    live=base/'core/src/main/java/dev/paralleltick/core/live'
    for line in (frozen/'SHA256SUMS').read_text().splitlines():
        sha, name = line.split()
        f=frozen/name
        if hashlib.sha256(f.read_bytes()).hexdigest()!=sha:
            raise ValueError(name)
        shutil.copyfile(f,(forge if name in ['LiveSort.java','ParallelTick.java'] else live)/name)
    # Post-Alpha-4 surveys call the new LiveSort API. Keep SharedWorkers
    # because L4Session and DistanceProbe still need it even in a replay.
    for name in ('BoxSurvey.java','RouteSurvey.java','NearbyBoxes.java'):
        (forge/name).unlink(missing_ok=True)
    for name in ('SortCosts.java','DispatchPolicy.java'):
        (live/name).unlink(missing_ok=True)
    version=next(v for v in (base/'gradle.properties').read_text().splitlines() if v.startswith('modVersion='))
    replace(base/'gradle.properties',version,'modVersion=1.1.0-alpha.4')


def restore3(base):
    restore4(base)
    forge = base/'forge-1.20.1'
    frozen = ROOT/'bench/prior/a3'
    for line in (frozen/'SHA256SUMS').read_text().splitlines():
        sha, name = line.split()
        f = frozen/name
        if hashlib.sha256(f.read_bytes()).hexdigest()!=sha:
            raise ValueError(name)
        dest = (forge/'src/main/java/dev/paralleltick/forge' if name=='LiveSort.java' else
                base/'core/src/main/java/dev/paralleltick/core/live')
        shutil.copyfile(f,dest/name)
    replace(base/'gradle.properties','1.1.0-alpha.4','1.1.0-alpha.3')


def stage(base, label):
    for part in ('gradle','forge-1.20.1','core','bench','vanilla-bench'):
        shutil.copytree(ROOT/part,base/part,ignore=shutil.ignore_patterns('build','run','.gradle','__pycache__'))
    for file in ('settings.gradle','build.gradle','gradle.properties','gradlew'):
        shutil.copy2(ROOT/file,base/file)
    forge = base/'forge-1.20.1'
    if label=='alpha3':
        restore3(base)
    elif label in ('alpha4','reverse','cross'):
        restore4(base)
    bench = forge/'src/benchmark/java/dev/paralleltick/benchmark'
    for fixture in (bench/'ForgeFixture.java',base/'vanilla-bench/VanillaBench.java'):
        replace(fixture,'case "fixed", "moving", "churn", "crowd"', 'case "fixed", "churn", "crowd", "turn256", "turn384", "turn512"')
    p = bench/'TickSeries.java'
    replace(p,'{"villagers", "fixed", "moving", "churn", "crowd"}','{'+', '.join('"'+s+'"' for s in SCENES)+'}')
    replace(p,'private final int STANDS, SIZE, interval;', 'private final int STANDS, SIZE, interval;\n        private final boolean turning;')
    replace(p,'STANDS = scene.equals("crowd") ? 448 : 128;',
            '''turning = scene.startsWith("turn");
            STANDS = turning ? Integer.parseInt(scene.substring(4)) - OBSERVERS + 1 :
                    scene.equals("crowd") ? 448 : 128;''')
    replace(p,'1 + 2 * (j % 8) + dx','turning ? 1 + 2 * ((j + frame * 3) & 7) : 1 + 2 * (j % 8) + dx')
    replace(p,'(i - STANDS) % 4 == 0)', '(turning || (i - STANDS) % 4 == 0))')
    replace(p,'private final long[] times = new long[N];','private final long[] times = new long[N], steps = new long[N];')
    replace(p,'if (replay) fixture.replay().step(age);','''if (replay) {
                boolean sample = block >= pre && i >= 0;
                long start = sample ? System.nanoTime() : 0;
                fixture.replay().step(age);
                if (sample) steps[i] = System.nanoTime() - start;
            }''')
    replace(p,'System.out.println("PTNS," + Arrays.toString(times));','''System.out.println("PTNS," + Arrays.toString(times));
                if (replay) System.out.println("PTSTEPS," + Arrays.toString(steps));''')
    replace(p,'fixture = f;',f'fixture = f;\n        System.out.println("PTSCALE,{label}");')
    if label=='reverse':
        replace(p,'{"serial","parallel","serial","parallel","parallel","serial","parallel","serial","serial","parallel"}',
                '{"parallel","serial","parallel","serial","serial","parallel","serial","parallel","parallel","serial"}')


def run(args,label,adapt=None):
    args.out.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.out) as temp:
        base=Path(temp)
        stage(base,label)
        if adapt:
            adapt(base)
        if label=='vanilla':
            if not args.server:
                raise ValueError('Supply --server for the Mojang control')
            cmd=['bash','vanilla-bench/run.sh',str(args.server.resolve()),'raw']
        else:
            cmd=['bash','gradlew','--no-daemon','--console=plain','-PsensorBench=current']
            if args.offline:
                cmd+=['--offline','-x','downloadAssets','-x','extractNatives']
            cmd+=[':forge-1.20.1:runGameTestServer']
        print('Starting',label,flush=True)
        with (args.out/(label+'.log')).open('x') as f:
            subprocess.run(cmd,cwd=base,stdout=f,stderr=subprocess.STDOUT,check=True)


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('out',type=Path)
    parser.add_argument('--server',type=Path)
    parser.add_argument('--offline',action='store_true')
    parser.add_argument('--variants',nargs='+',choices=LABELS,default=LABELS)
    args=parser.parse_args()
    for label in args.variants:
        run(args,label)
