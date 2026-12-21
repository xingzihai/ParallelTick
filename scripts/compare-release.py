#!/usr/bin/env python3
"""Run one independently staged Forge version, or verify a three-process comparison."""
from argparse import ArgumentParser, Namespace
from pathlib import Path
import re
import shutil
import statistics
import tempfile

import roaming
import release_costs
import scale
from verify import normalize, parse, require, stats, write

VERSIONS = {'1.1.1':'1.1.0', '1.2.0':'1.1.1', '1.3.0':'1.2.0'}


def version(root):
    found = re.findall('^modVersion=(.+)$', (root/'gradle.properties').read_text(), re.M)
    require(len(found) == 1 and re.fullmatch(r'1\.\d+\.\d+', found[0]), 'Expected a release checkout')
    return found[0]


def stage(root, output, offline, moving):
    name = version(root)
    def prepare(base):
        if root != scale.ROOT:
            # Only the runtime sources come from the reference. All arms use the
            # same current benchmark fixtures, Gradle test flags and schedule.
            for module in ('core','forge-1.20.1'):
                src = Path(module)/'src/main'
                shutil.rmtree(base/src)
                shutil.copytree(root/src,base/src)
            shutil.copyfile(root/'gradle.properties',base/'gradle.properties')
        if moving:
            roaming.prepare(base, False, name)
    scale.run(Namespace(out=output, offline=offline), 'current', prepare)


def fixed(path, name):
    vanilla = name == "vanilla"
    text = normalize(path, scale.SCENES)
    label = 'vanilla' if vanilla else 'current'
    rows = parse(label, text, scale=label, scenarios=scale.SCENES, hook_count=0 if vanilla else 5 if name.startswith("1.1.") else 6)
    require(len(rows) == (28 if vanilla else 56), 'Missing windows')
    if name == '1.2.0':
        require('brainHits=' not in text and 'pushDirect=' in text,'Wrong 1.2.0 reference')
    if name == '1.3.0':
        starts = [stats(x) for x in text.splitlines() if x.startswith('PTBEFORE,')]
        ends = [stats(x) for x in text.splitlines() if x.startswith('PTAFTER,')]
        require(len(starts)==len(ends)==len(rows),'Missing behavior counters')
        for first,last,row in zip(starts,ends,rows):
            if row['scene']=='villagers':
                check_brain(first,last,48*len(row['ticks']))
    return text, rows


def measure(name, mode, scene, rows):
    times = sorted(t for row in rows for t in row['ticks'])
    n = len(times)
    require(n == (960 if scene == 'roaming' else 10752 if scene == 'all' else 1536), 'Sample count')
    def total(k):
        return sum(row[k] for row in rows)
    return dict(version=name,mode=mode,scene=scene,n=n,mean_ms=round(statistics.mean(times)/1e6,6),
                p50_ms=statistics.median(times)/1e6,p99_ms=times[(n*99-1)//100]/1e6,
                worst_ms=times[-1]/1e6,over50=sum(t > 50_000_000 for t in times),
                main_us=round(total('cpu')/n/1e3,4),worker_us=round(total('pool')/n/1e3,4),
                allocated_B=round(total('bytes')/n),adopted=total('parallelUsed'))


def check_brain(first,last,expected):
    builds = int(last['brainBuilds'])-int(first['brainBuilds'])
    hits = int(last['brainHits'])-int(first['brainHits'])
    require(builds>=0 and hits>0 and builds+hits==expected, 'Missing behavior traversals')


def check_queries(name, text):
    """Count only measured deltas, excluding the warm-up and setup ticks."""
    if name == 'vanilla':
        return
    before = [stats(x) for x in text.splitlines() if x.startswith('PTBEFORE,')]
    after = [stats(x) for x in text.splitlines() if x.startswith('PTAFTER,')]
    require(len(before) == len(after) == 6, 'Missing query windows')
    spatial = not name.startswith('1.1.')
    for first,last in zip(before,after):
        require(('pushDirect' in first)==spatial and ('pushDirect' in last)==spatial, 'Wrong spatial arm')
        brain = name=='1.3.0'
        for key in ('brainHits','brainBuilds'):
            require((key in first)==brain and (key in last)==brain, 'Wrong AI arm')
        if brain:
            check_brain(first,last,80*160)
        if spatial:
            for k in ('pushDirect','pushWide','poiEmpty','poiOriginal'):
                require(int(last[k])>=int(first[k]),'Non-monotone '+k)
            require(int(last['pushDirect'])-int(first['pushDirect']) == 80*160, 'Missing autonomous push calls')
            require(int(last['poiEmpty'])>int(first['poiEmpty']), 'Missing POI path')


def compute(src, dest, current, fixed_only=False):
    report = []
    mobile = {}
    previous = VERSIONS[current]
    arms = (current,previous) if fixed_only else ('vanilla',previous,current)
    for name in arms:
        vanilla = name == 'vanilla'
        text, rows = fixed(src/(name+'.log'),name)
        (dest/(name+'.log')).write_text(text)
        for mode in (['vanilla'] if vanilla else ['serial','parallel']):
            group = [r for r in rows if r['mode']==mode]
            for scene in (*scale.SCENES,'all'):
                report.append(measure(name,mode,scene,[r for r in group if scene=='all' or r['scene']==scene]))
        if fixed_only:
            continue
        text, rows = roaming.read(src/(name+'-roam.log'),vanilla,solo=None if vanilla else name)
        check_queries(name, text)
        mobile[name] = text, rows
        (dest/(name+'-roam.log')).write_text(text)
        require(sum(r['moved'] for r in rows)>0 and sum(r['crossed'] for r in rows)>0,
                'No independent movement or chunk crossings')
        converted = [dict(ticks=r['ns'],cpu=r['main'],pool=r['pool'],bytes=r['heap'],parallelUsed=r['used'])
                     for r in rows]
        report.append(measure(name,'vanilla' if vanilla else 'parallel','roaming',converted))
    write(dest/'comparison.csv',report)
    if current == '1.3.0' and not fixed_only:
        (dest/'Costs.md').write_text(release_costs.report(report, mobile, current, previous))


def main():
    ap = ArgumentParser(description=__doc__)
    ap.add_argument('out',type=Path)
    action = ap.add_mutually_exclusive_group(required=True)
    action.add_argument('--forge',type=Path,metavar='SOURCE_ROOT')
    action.add_argument('--collect',type=Path,metavar='RAW_LOGS')
    action.add_argument('--check',action='store_true')
    ap.add_argument('--fixed-only',action='store_true',help='Collect or verify a separate reverse-order pair of Forge runs')
    ap.add_argument('--moving',action='store_true')
    ap.add_argument('--offline',action='store_true')
    ap.add_argument('--version',choices=VERSIONS)
    args = ap.parse_args()
    if args.fixed_only and (args.moving or args.forge):
        ap.error('--fixed-only requires --collect or --check and no --moving')
    if args.forge:
        stage(args.forge.resolve(),args.out.resolve(),args.offline,args.moving)
        return
    name = args.version or version(scale.ROOT)
    if args.collect:
        args.out.mkdir(parents=True, exist_ok=False)
        compute(args.collect, args.out, name, args.fixed_only)
    else:
        with tempfile.TemporaryDirectory() as tmp:
            dest = Path(tmp)
            compute(args.out, dest, name, args.fixed_only)
            for p in dest.iterdir():
                require(p.read_bytes()==(args.out/p.name).read_bytes(),'Data mismatch '+p.name)
    if args.fixed_only:
        print('Verified seven fixed scenarios in the reverse-order run for',name)
    else:
        print('Verified seven fixed scenarios and 230,400 mobile villager ticks for',name)


if __name__ == '__main__':
    main()
