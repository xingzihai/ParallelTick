#!/usr/bin/env python3
"""Interleave the two adaptive implementations in one Forge world (test-only source copy)."""
import argparse
from pathlib import Path
import tempfile
from scale import ROOT, SCENES, replace, run
from verify import check_snapshot, normalize, parse, require, write
from scale_report import summarize_group

CONTROL = """
    private static boolean previous;
    public static void reset(MinecraftServer server, String mode) {
        LiveSort.stop(server);
        EarlierSort.stop(server);
        previous = mode.equals("alpha3");
        if (previous) EarlierSort.start(server, 2, null);
        else LiveSort.start(server, 2, null);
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


def adapt(base):
    frozen=ROOT/'bench/prior/a3'
    check_snapshot(frozen,3)
    src=base/'forge-1.20.1/src'
    main=src/'main/java/dev/paralleltick/forge'
    bench=src/'benchmark/java/dev/paralleltick'
    old=bench/'earlier'
    old.mkdir()
    for name in ['Prediction.java','PredictionPool.java']:
        (old/name).write_text((frozen/name).read_text().replace('dev.paralleltick.core.live','dev.paralleltick.earlier'))
    earlier=(frozen/'LiveSort.java').read_text().replace('LiveSort','EarlierSort')
    earlier=earlier.replace('dev.paralleltick.core.live','dev.paralleltick.earlier')
    earlier=earlier.replace('!Installed.class','!LiveSort.Installed.class')
    (bench/'forge/EarlierSort.java').write_text(earlier)
    ctrl=bench/'forge/BenchControl.java'
    ctrl.write_text(ctrl.read_text().split('    public static void reset(')[0]+CONTROL)
    replace(main/'mixin/LiveSensorMixin.java','LiveSort.apply(','dev.paralleltick.forge.BenchControl.apply(')
    replace(bench/'benchmark/ForgeFixture.java','LiveSort.stats()','BenchControl.stats()')
    p=bench/'benchmark/TickSeries.java'
    replace(p,'N = 384, W = 128','N = 128, W = 32')
    seq=['alpha3','alpha4']+['alpha3','alpha4','alpha4','alpha3','alpha4','alpha3','alpha3','alpha4']*3
    replace(p,'{"serial","parallel","serial","parallel","parallel","serial","parallel","serial","serial","parallel"}',
            '{'+','.join('"'+mode+'"' for mode in seq)+'}')


def compute(folder, dest):
    text=normalize(folder/'cross.log',SCENES)
    rows=parse('current',text,scale='cross',scenarios=SCENES)
    (dest/'cross.log').write_text(text,encoding='utf-8')
    windows=[dict(window=r['window'],**summarize_group([r])) for r in rows]
    summary, pairs=[], []
    for s in SCENES:
        group=[w for w in windows if w['scene']==s]
        for mode in ['alpha3','alpha4']:
            stats=summarize_group([r for r in rows if r['scene']==s and r['mode']==mode])
            require(stats['n']==1536,'wrong sample count')
            if s.startswith('turn') or (s=='crowd' and mode=='alpha3'):
                require(stats['parallelUsed']>0 and stats['contributors']==2,s+' missing adoption')
            summary.append(stats)
        for i in range(0,len(group),2):
            a,b=sorted(group[i:i+2],key=lambda w:w['mode'])
            require((a['mode'],b['mode'])==('alpha3','alpha4'),'bad pair')
            change=lambda k:round(100*(b[k]/a[k]-1),5) if a[k] else ''
            pairs.append(dict(scene=s,pair=i//2+1,alpha3Window=a['window'],alpha4Window=b['window'],
                              p50=change('p50_ms'),p95=change('p95_ms'),p99=change('p99_ms'),
                              step=change('step_p50_ms'),cpu=change('combined_us'),process=change('process_us'),
                              allocation=change('allocated_B')))
        print(s,'P50 in ms',*(x['p50_ms'] for x in summary[-2:]))
    write(dest/'summary.csv',summary)
    write(dest/'windows.csv',windows)
    write(dest/'pairs.csv',pairs)


if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('out',type=Path)
    ap.add_argument('--offline',action='store_true')
    action=ap.add_mutually_exclusive_group()
    action.add_argument('--create',type=Path)
    action.add_argument('--check',action='store_true')
    args=ap.parse_args()
    if args.create:
        args.create.mkdir(parents=True,exist_ok=False)
        compute(args.out,args.create)
    elif args.check:
        with tempfile.TemporaryDirectory() as t:
            compute(args.out,Path(t))
            for f in Path(t).iterdir():
                require(f.read_bytes()==(args.out/f.name).read_bytes(),f.name+' inconsistent')
    else:
        run(args,'cross',adapt)
