#!/usr/bin/env python3
"""Long, independent paired tick runs against the frozen Alpha 2 and Alpha 3."""
from pathlib import Path
from scale import restore3
from zipfile import ZipFile
import argparse,hashlib,shutil,subprocess,tempfile
ROOT=Path(__file__).resolve().parents[1]
def patch(path, old, new):
    text=path.read_text(encoding='utf-8')
    if text.count(old)!=1: raise ValueError(f'Unexpected replay fixture: {old}')
    path.write_text(text.replace(old,new),encoding='utf-8')
def run(label, dest, offline):
    dest.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(dir=dest) as tmp:
        base=Path(tmp)
        if label=='alpha2':
            src=ROOT/'bench/prior/ParallelTick-1.1.0-alpha.2-source.zip'
            if hashlib.sha256(src.read_bytes()).hexdigest()!='8fa5e6a16c23a58c6001405e1d7d9b2b12d770b178d20a3b434f13dc73721623':
                raise ValueError('Alpha 2 source mismatch')
            with ZipFile(src) as z:z.extractall(base)
            base=base/'ParallelTick-1.1.0-alpha.2'
        else:
            for part in ['gradle','forge-1.20.1','core','bench']:
                shutil.copytree(ROOT/part,base/part,ignore=shutil.ignore_patterns('build','run','.gradle','__pycache__'))
            for name in ['settings.gradle','build.gradle','gradle.properties','gradlew']:
                shutil.copy2(ROOT/name,base/name)
            restore3(base)
        p=base/'forge-1.20.1/src/benchmark/java/dev/paralleltick/benchmark/TickSeries.java'
        patch(p,'{"villagers", "fixed", "moving", "churn", "crowd"}','{"churn", "crowd"}')
        patch(p,'N = 384, W = 128','N = 1024, W = 256')
        patch(p,'replay ? 640 : 1920','replay ? 1024 : 1920')
        patch(p,'"serial","serial","parallel"};','"serial","serial","parallel","serial","parallel","parallel","serial"};')
        patch(p,'String variant = System.getProperty',f'System.out.println("PTTAIL,{label}");\n        String variant = System.getProperty')
        cmd=['bash','gradlew','--no-daemon','--console=plain','-PsensorBench=current']
        if offline: cmd+=['--offline','-x','downloadAssets','-x','extractNatives']
        with (dest/(label+'.log')).open('x') as f:
            subprocess.run(cmd+[':forge-1.20.1:runGameTestServer'],cwd=base,stdout=f,stderr=subprocess.STDOUT,check=True)
if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output',type=Path)
    parser.add_argument('--variant',choices=['alpha2','alpha3','both'],default='both')
    parser.add_argument('--offline',action='store_true')
    args=parser.parse_args()
    for label in (['alpha2','alpha3'] if args.variant=='both' else [args.variant]):
        run(label,args.output.resolve(),args.offline)
