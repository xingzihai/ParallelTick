#!/usr/bin/env python3
"""Reproduce the 1.1.0-alpha.3 results, or normalize fresh GameTest logs."""
import argparse
import csv
import hashlib
import math
from pathlib import Path
import re
import tempfile
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
SNAPSHOT = ROOT / 'bench/frozen'
VERSION = '1.1.0-alpha.3'
ARMS = ['vanilla','previous','serial','parallel']
SCENES = ['villagers','fixed','moving','churn','crowd']
AB = ['serial','parallel','parallel','serial','parallel','serial','serial','parallel']
FIELDS = 'applied submitted fallback rejected bypass reused direct parallelUsed batches late invalid cooldowns'.split()


def require(b, msg):
    if not b:
        raise ValueError(msg)


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def baseline():
    check_snapshot(SNAPSHOT, 3)
    check_snapshot(ROOT/'bench/prior', 2)


def check_snapshot(base, count):
    records = (base/'SHA256SUMS').read_text().splitlines()
    require(len(records)==count, 'Incomplete baseline')
    for line in records:
        sha, filename = line.split()
        require(digest(base/filename)==sha, 'Baseline changed: '+filename)


def normalize(file):
    text = file.read_text(encoding='utf-8', errors='replace')
    require('BUILD FAILED' not in text and 'failed!' not in text and 'GAME TESTS FAILED' not in text, file.name)
    rows = []
    for line in text.splitlines():
        s = line.split('[STDOUT]: ',1)[-1]
        if s.startswith(('PTMODE,','PTTAIL,','PTWORLD,','PTCOST,','PTBEFORE,','PTAFTER,','PTNS,','PTREPLAY,','PTVILLAGERS,','BUILD SUCCESSFUL')):
            rows.append(s)
        elif s.startswith('PTJVM,') and s.split(',')[1] in SCENES:
            rows.append(s)
        elif 'All 1 required tests passed' in line:
            rows.append('All 1 required tests passed')
    return '\n'.join(rows)+'\n'


def stats(row):
    return dict(item.split('=',1) for item in row.split(',',1)[1].split())


def parse(variant, text, tail=None):
    count = 1024 if tail else 384
    scenes = SCENES[3:] if tail else SCENES
    new = variant == 'current'
    vanilla = variant == 'vanilla'
    sequence = AB + AB[:4] if tail else AB if new else [variant]*4
    markers = ['All 1 required tests passed', 'PTWORLD,0,0,0', f'PTMODE,{variant},{int(not vanilla)}',
               f'PTTAIL,{tail}' if tail else f'PTVILLAGERS,48,{7945 if new else 3972}']
    if not vanilla:
        markers.append('BUILD SUCCESSFUL')
    for scene in (scenes if tail else scenes[1:]):
        n = 448 if scene=='crowd' else 128
        markers.append(f'PTREPLAY,{scene},{n},32,{n+31},{557056 if tail else 172032 if new else 86016}')
    for m in markers:
        require(text.count(m)==1,variant+' missing or duplicated '+m)
    rows = [r for r in text.splitlines() if r.startswith(('PTBEFORE,','PTCOST,','PTJVM,','PTAFTER,','PTNS,'))]
    result = []
    for scene in scenes:
        for ix, arm in enumerate(sequence):
            where = f'{arm}/{scene}/{ix}'
            def take(prefix):
                require(rows and rows[0].startswith(prefix+','),where+' missing '+prefix)
                return rows.pop(0)
            if not vanilla:
                before = stats(take('PTBEFORE'))
            info = take('PTCOST').split(',')
            require(info[1:5]==[scene,str(ix),arm,str(count)],where+' wrong arm, index or count')
            threads,main,workers,process,heap,extra,elapsed = map(int,info[5:])
            require(min(main,process,heap,elapsed)>0 and min(threads,workers,extra)>=0,where+' bad metrics')
            jvm = take('PTJVM').split(',')
            require(jvm[1:4]==[scene,'0',str(count)],where+' JVM totals')
            counters = {k:0 for k in FIELDS}
            contributors = 0
            if not vanilla:
                after = stats(take('PTAFTER'))
                require(after['live']==before['live']=='true' and after['faults']=='0',where+' failed ordering')
                counters = {k:int(after.get(k,0))-int(before.get(k,0)) for k in FIELDS}
                require(min(counters.values())>=0,where+' non-monotone counters')
                if scene!='villagers':
                    require(counters['applied']+counters['fallback']==count*32,where+' missing sensor calls')
                if new:
                    if tail=='alpha3' or 'directRepairs' in after:
                        for k,limit in [('directRepairs','direct'),('parallelRepairs','parallelUsed')]:
                            delta = int(after[k])-int(before[k])
                            require(0<=delta<=counters[limit],where+' repair count')
                            counters[k] = delta
                    contributors = int(after['maxContributors'])
                    require(after['policy']==('adaptive' if arm=='parallel' else 'serial'),where+' wrong policy')
                    require(counters['applied']==sum(counters[k] for k in ['reused','direct','parallelUsed']),
                            where+' call breakdown')
                    require(counters['parallelUsed']<=counters['submitted'] and counters['submitted']<=64*counters['batches'],
                            where+' invalid dispatch counts')
                    if scene=='villagers':
                        require(counters['bypass']>0 and not counters['applied'],where+' sparse path')
            if arm in ['vanilla','serial'] or (new and scene in ['villagers','fixed']):
                require(not any([threads,workers,extra,counters['submitted'],contributors]),where+' unexpected workers')
            samples = [int(n) for n in take('PTNS').removeprefix('PTNS,[').removesuffix(']').split(',')]
            require(len(samples)==count and min(samples)>0,where+' invalid timing samples')
            result.append(dict(scene=scene,mode=arm,window=ix,ticks=samples,cpu=main,pool=workers,process=process,
                               bytes=heap+extra,threads=threads,contributors=contributors,
                               jit=int(jvm[4]),gc=int(jvm[6]),**counters))
    require(not rows,variant+' extra samples')
    return result


def summarize(rows):
    n = sum(len(r['ticks']) for r in rows)
    times = sorted(t for r in rows for t in r['ticks'])
    total = lambda k:sum(r[k] for r in rows)
    q = lambda p:round(times[math.ceil(len(times)*p/100)-1]/1e6,6)
    return dict(scene=rows[0]['scene'],mode=rows[0]['mode'],n=n,
                p50_ms=q(50),p95_ms=q(95),p99_ms=q(99),
                main_us=round(total('cpu')/n/1000,4),workers_us=round(total('pool')/n/1000,4),
                combined_us=round((total('cpu')+total('pool'))/n/1000,4),
                process_us=round(total('process')/n/1000,4),allocated_B=round(total('bytes')/n,1),
                contributors=max(r['contributors'] for r in rows),jit_ms=total('jit'),gc_ms=total('gc'),
                **{k:total(k) for k in FIELDS+['directRepairs','parallelRepairs'] if k in rows[0]})


def write(path, rows):
    with path.open('w',newline='',encoding='utf-8') as stream:
        w = csv.DictWriter(stream,fieldnames=list(dict.fromkeys(k for row in rows for k in row)))
        w.writeheader()
        w.writerows(rows)


def calculate(folder, dest):
    records = []
    for label in ['vanilla','previous','current']:
        data = normalize(folder/(label+'.log'))
        records.extend(parse(label,data))
        (dest/(label+'.log')).write_text(data,encoding='utf-8')
    summary = []
    for s in SCENES:
        group = [summarize([r for r in records if r['scene']==s and r['mode']==m]) for m in ARMS]
        summary.extend(group)
        print(s,'P50 ms',*(round(g['p50_ms'],3) for g in group),'parallel used',group[-1]['parallelUsed'],
              'workers',group[-1]['contributors'])
    write(dest/'summary.csv',summary)
    write(dest/'windows.csv',[dict(window=r['window'],**summarize([r])) for r in records])


def check_jar(jar, core):
    metadata = dict(line.split('=',1) for line in (core/'metadata.properties').read_text().splitlines())
    require(digest(jar)==metadata['current_artifact_sha256'],'JAR mismatch')
    require(digest(SNAPSHOT/metadata['previous'])==metadata['previous_artifact_sha256'],'Previous mismatch')
    with ZipFile(jar) as z:
        require(z.testzip() is None and len(z.namelist())==len(set(z.namelist())), 'Damaged JAR')
        require(('version="'+VERSION+'"').encode() in z.read('META-INF/mods.toml'),'version')
        require(not any('/benchmark/' in k or '/gametest/' in k or 'BenchControl' in k for k in z.namelist()),'Test leak')
        require('dev/paralleltick/core/live/PredictionPool$Frame.class' in z.namelist(),'missing frame')


def check_extras(folder,jar):
    base = folder/'checks'
    current = (folder/'tail').is_dir() or folder.name==VERSION
    for name in ['qa','off']:
        text = (base/(name+'.txt')).read_text()
        live = str(name=='qa').lower()
        for marker in [f'All {10 if current else 8} required tests passed', 'BUILD SUCCESSFUL', 'PT_REDSTONE ticks=40 hopper=0 barrel=4 transferTicks=9,17,25,37 pistonExtendedAt8=true pistonRetractedAt16=true',
                       'PT_WAVE checks=640 replacements=8 live='+live,'PT_LIVE calls=73 live='+live,'PT_NAVIGATION searches=3','PT_COLLISION frames=3 queries=9 staleRejected=2 orderMismatches=0','session closed']:
            require(marker in text,name+' missing '+marker)
        if current:
            require('PT_GATE checks=256 easyBatches=0 hardDispatch='+live in text, name+' gate')
            require('PT_BATCH workers=2 batches=6 accepted=2 stale=4 queries=768 mismatches=0' in text, name+' batch')
        line = next(s for s in text.splitlines() if s.startswith('PT_WAVE '))
        c = dict(x.split('=',1) for x in line.split()[1:])
        require(c['faults']=='0' and (int(c['batches'])>0)==(name=='qa'),'unexpected dispatch')
    for name in ['active','pack']:
        text = (base/(name+'.txt')).read_text()
        require('orderHash=526cf3e05aaa1785' in text and 'transferTicks=9,17,25,37' in text and 'verified\n' in text, name)
        if jar: require(digest(jar) in text,name+' different JAR')
        if name=='pack':
            for marker in ['live=false reason=unverified-mods','PT_CREATE motor=16.0 shaft=16.0 tick=20',
                           'PT_CREATE shaft=0.0 tick=40','PT_ANIMAL entity=twilightforest:deer tick=20 found=true']:
                require(marker in text,marker)
    client = (base/'client.txt').read_text()
    for marker in ['paused frames=30 stable=true','done frames=600/600','sensors=64 verified=','faults=0','All dimensions are saved','PTCLIENT done']:
        require(marker in client,marker)
    if current:
        for enabled, name in [(True, 'client.txt'),(False, 'client-off.txt')]:
            record = (base/name).read_text()
            for marker in ['version='+VERSION, 'paused frames=30 stable=true','done frames=600/600',
                           'All dimensions are saved','PTCLIENT done','live='+str(enabled).lower()]:
                require(marker in record, name+' missing '+marker)
            dense = re.search(r'PTCLIENT dense=279 checks=3072 adopted=(\d+) contributors=(\d+) faults=0',record)
            require(dense is not None, name+' dense fixture')
            used, threads = map(int,dense.groups())
            require((0 < used <= 3072 and threads==2) if enabled else used==threads==0, name+' integrated workers')
    build = (base/'build.txt').read_text()
    if current: require('PT_INCREMENTAL exhaustive=59049 sizes=511 reverse=true ties=true' in build,'incremental')
    require(build.count('Test passed')==9 and 'BUILD SUCCESSFUL' in build,'core tests')
    for name in ['churn','crowd']:
        with (folder/'summary.csv').open() as f:
            row = next(r for r in csv.DictReader(f) if r['scene']==name and r['mode']=='parallel')
        if current and name=='churn':
            require(int(row['submitted'])==int(row['parallelUsed'])==0,'unexpected medium dispatch')
        else:
            require(int(row['parallelUsed'])>0 and int(row['contributors'])>=2,'multi-worker adoption: '+name)


if __name__=='__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('folder', type=Path)
    p.add_argument('--create',type=Path,help='Write a new archive from the three raw logs')
    p.add_argument('--jar',type=Path)
    a = p.parse_args()
    baseline()
    if a.create:
        a.create.mkdir(parents=True,exist_ok=False)
        calculate(a.folder,a.create)
    else:
        with tempfile.TemporaryDirectory() as t:
            calculate(a.folder,Path(t))
            for f in Path(t).iterdir():
                require(f.read_bytes()==(a.folder/f.name).read_bytes(),'Inconsistent report '+f.name)
    if (a.folder/'checks').is_dir():
        check_extras(a.folder,a.jar)
    if a.jar:
        check_jar(a.jar,a.folder/'core')
    print('OK')
