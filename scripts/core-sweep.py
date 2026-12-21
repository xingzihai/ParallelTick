#!/usr/bin/env python3
"""Run an isolated numerical replay on real Linux CPU masks, or verify the saved data on any host."""
import argparse
import csv
import json
import os
from pathlib import Path
import statistics
import subprocess
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parents[1]
LIVE = ROOT/'core/src/main/java/dev/paralleltick/core/live'
def modes(version):
    return tuple(f'a{v}{kind}' for kind in ('serial','pool') for v in (version-1,version))

HEADER = 'cpus,scene,round,mode,elapsed_ns,main_ns,workers_ns,verified'
ROUNDS = 16


def require(condition, message):
    if not condition:
        raise ValueError(message)


def mask(ids):
    ranges = []
    for cpu in ids:
        if not ranges or cpu != ranges[-1][1]+1:
            ranges.append([cpu,cpu])
        else:
            ranges[-1][1] = cpu
    return ','.join(str(a) if a == b else f'{a}-{b}' for a,b in ranges)


def sizes(ids):
    n = min(len(ids),10)
    return sorted({v for v in (1,2,4,6,8,10,n) if 0 < v <= n})


def java_version():
    # JVMs also echo environment options to stderr. Retain only the public version banner.
    lines = subprocess.check_output(['java','-version'], stderr=subprocess.STDOUT,text=True).splitlines()
    return next(line for line in lines if line.startswith(('openjdk version "', 'java version "')))


def run(folder):
    allowed = sorted(os.sched_getaffinity(0))
    model = next((s.split(':',1)[1].strip() for s in Path('/proc/cpuinfo').read_text().splitlines()
                  if s.startswith('model name')), 'unknown')
    jdk = java_version()
    meta = dict(version=18,model=model, java=jdk, allowed=allowed, masks=[mask(allowed[:n]) for n in sizes(allowed)])
    folder.mkdir(parents=True)
    (folder/'host.json').write_text(json.dumps(meta,indent=2)+'\n')
    with TemporaryDirectory() as tmp, (folder/'samples.csv').open('w') as out:
        old = ROOT/'bench/prior/a17'
        subprocess.run(['sha256sum','-c','SHA256SUMS'],cwd=old,check=True)
        source = (old/'Prediction.java').read_text().replace('package dev.paralleltick.core.live;', 'package old;')
        previous = Path(tmp)/'Prediction.java'
        previous.write_text(source)
        subprocess.run(['javac','--release','17','-Xlint:all','-Werror','-d',tmp,previous,LIVE/'Prediction.java',
                        LIVE/'SharedWorkers.java',ROOT/'bench/CoreSweep.java'],check=True)
        print(HEADER,file=out,flush=True)
        for n,cpus in zip(sizes(allowed),meta['masks']):
            print(f'Running with CPUs {cpus}',flush=True)
            subprocess.run(['taskset','-c',cpus,'java','-Xms192m','-Xmx192m','-Xbatch','-XX:+UseSerialGC',
                            f'-XX:ActiveProcessorCount={n}','-cp',tmp,'CoreSweep',str(n),cpus],stdout=out,check=True)


def compute(folder):
    meta = json.loads((folder/'host.json').read_text())
    require(meta['java'].startswith(('openjdk version "', 'java version "')), 'Version banner')
    version = meta.get('version',15)
    require(version in (15,16,17,18), 'Unknown sorting control')
    if folder.parent.name.startswith('1.1.0-alpha.'):
        require(folder.parent.name==f'1.1.0-alpha.{version}', 'Wrong sweep archive')
    if folder.parent.name=='1.1.0':
        require(version==18,'Wrong sweep archive')
    labels = modes(version)
    ids = meta['allowed']
    require(ids and ids==sorted(set(ids)) and min(ids)>=0 and meta['model'] and meta['java'], 'Host metadata')
    counts = sizes(ids)
    require(meta['masks']==[mask(ids[:n]) for n in counts], 'Invalid masks')
    with (folder/'samples.csv').open() as source:
        rows = csv.reader(source)
        require(next(rows)==HEADER.split(','), 'CSV header')
        results = ['cpus,scene,mode,median_ms,mean_ms,mean_main_ms,mean_workers_ms,serial_speedup,cpu_ratio']
        for n in counts:
            for scene in ('drift','turn'):
                data = {mode:[] for mode in labels}
                for r in range(ROUNDS):
                    for pos in range(4):
                        mode = labels[(r+pos)%4]
                        row = next(rows)
                        require(row[:4]==[str(n),scene,str(r),mode], 'Missing or reordered sample')
                        elapsed, main, workers, verified = map(int,row[4:])
                        require(elapsed>0 and main>0 and workers>=0 and verified==384*512, 'Incomplete sample')
                        require((workers>0)==(n>1 and mode.endswith('pool')), 'Unexpected worker CPU')
                        data[mode].append((elapsed,main,workers))
                for mode,values in data.items():
                    wall,main,workers = zip(*values)
                    base = data[mode[:3]+'serial']
                    speed = sum(q[0] for q in base)/sum(wall)
                    cost = (sum(main)+sum(workers))/sum(q[1] for q in base)
                    ms = [statistics.median(wall),statistics.mean(wall),statistics.mean(main),statistics.mean(workers)]
                    results.append(','.join([str(n),scene,mode]+[f'{v/1e6:.6f}' for v in ms]+[f'{speed:.4f}',f'{cost:.4f}']))
        require(next(rows,None) is None, 'Extra samples')
    return '\n'.join(results)+'\n'


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=Path)
    parser.add_argument('--check',action='store_true')
    args = parser.parse_args()
    summary = args.directory/'summary.csv'
    if args.check:
        require(summary.read_text()==compute(args.directory),'Summary differs')
    else:
        run(args.directory)
        summary.write_text(compute(args.directory))
