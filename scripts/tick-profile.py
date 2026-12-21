#!/usr/bin/env python3
"""Collect a local JFR trace or reduce an existing trace to a portable server-thread histogram."""
import argparse
from pathlib import Path
import subprocess
from scale import ROOT, replace, run
from verify import normalize, require


def profile(base, path):
    forge = base/'forge-1.20.1'
    series = forge/'src/benchmark/java/dev/paralleltick/benchmark/TickSeries.java'
    replace(series,'{"villagers", "fixed", "churn", "crowd", "turn256", "turn384", "turn512"}',
            '{"villagers","crowd","turn512"}')
    replace(series,'{"serial","parallel","serial","parallel","parallel","serial","parallel","serial","serial","parallel"}',
            '{"parallel","parallel","parallel","parallel","parallel","parallel"}')
    replace(series,'pre = 2;', 'pre = 1;')
    configure(forge,path)


def configure(forge,path):
    settings = path/'trace.jfc'
    subprocess.run(['jfr','configure','--input','profile.jfc','jdk.ExecutionSample#period=2ms',
                    '--output',settings],check=True)
    option = f'-XX:StartFlightRecording=settings={settings},filename={path}/run.jfr,maxsize=60m,dumponexit=true'
    require(not any(c in str(path) for c in ("'",'\\',',','\n','\r')), 'Use a simple path for JFR')
    replace(forge/'benchmark.gradle',"jvmArgs '-Xms512m'",f"jvmArgs '{option}', '-Xms512m'")


def export(path):
    markers=normalize(path/'trace.log',('villagers','crowd','turn512'))
    require('All 1 required tests passed' in markers and markers.count('PTCOST,')==15 and
            markers.count('PTREPLAY,')==2 and 'BUILD SUCCESSFUL' in markers, 'Incomplete profile')
    counts=subprocess.check_output(['java',ROOT/'bench/TickSamples.java',path/'run.jfr'],text=True)
    (path/'samples.csv').write_text(counts)
    print(counts,end='')


if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('out',type=Path)
    ap.add_argument('--offline',action='store_true')
    ap.add_argument('--roaming',action='store_true',help='Profile the autonomous two-chunk trial separately')
    ap.add_argument('--reduce',action='store_true')
    args=ap.parse_args()
    if args.roaming:
        import roaming
        def prepare(base):
            roaming.prepare_soak(base)
            configure(base/'forge-1.20.1',args.out.resolve())
        if not args.reduce:
            run(args,'paired',prepare)
        text=roaming.endurance(args.out/'paired.log')
        (args.out/'continuous.log').write_text(text)
        counts=subprocess.check_output(['java',ROOT/'bench/TickSamples.java',args.out/'run.jfr','--roaming'],text=True)
        (args.out/'samples.csv').write_text(counts)
        print(counts,end='')
    else:
        if not args.reduce:
            run(args,'trace',lambda b:profile(b,args.out.resolve()))
        export(args.out)
