#!/usr/bin/env python3
"""Build a reproducible offline installation bundle from the verified release artifacts."""
import argparse
from hashlib import sha256
from io import BytesIO
from zipfile import ZipFile, ZipInfo

from scale import ROOT
from verify import check_jar, require

VERSION='1.1.0'
OUT=ROOT/'artifacts'/VERSION
JAR=OUT/f'paralleltick-forge-1.20.1-{VERSION}.jar'
DOCS=ROOT/'docs'
DATA=DOCS/'measurements'/VERSION
GUIDE=DOCS/f'Install-{VERSION}.md'
CHART=DOCS/f'ParallelTick-{VERSION}-Target.html'
ZIP=OUT/f'ParallelTick-{VERSION}-Forge-1.20.1.zip'


def sums(entries):
    return ''.join(f'{sha256(data).hexdigest()}  {name}\n' for name,data in entries.items()).encode()


def make():
    check_jar(JAR,DATA/'core',VERSION)
    with ZipFile(JAR) as z:
        require(b'Implementation-Version: 1.1.0\r\n' in z.read('META-INF/MANIFEST.MF'),'Unexpected version')
        require(all(x.startswith(('META-INF/','dev/','paralleltick.','pack.mcmeta','assets/','data/'))
                    for x in z.namelist()),'Unexpected package root')
    entries={'mods/'+JAR.name:JAR.read_bytes(),GUIDE.name:GUIDE.read_bytes(),CHART.name:CHART.read_bytes()}
    entries['SHA256SUMS']=sums(entries)
    out=BytesIO()
    with ZipFile(out,'w') as archive:
        for path,content in entries.items():
            item=ZipInfo(path,date_time=(2026,12,21,0,0,0))
            item.create_system=3
            item.external_attr=0o100644<<16
            archive.writestr(item,content)
    payload=out.getvalue()
    with ZipFile(BytesIO(payload)) as archive:
        require(archive.testzip() is None and archive.namelist()==list(entries) and
                all(archive.read(name)==data for name,data in entries.items()),'Repacked content differs')
    published={p.relative_to(ROOT).as_posix():p.read_bytes() for p in (JAR,GUIDE,CHART)}
    published[ZIP.relative_to(ROOT).as_posix()]=payload
    return payload,sums(published)


if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--check',action='store_true')
    args=ap.parse_args()
    payload,manifest=make()
    for path,expected in ((ZIP,payload),(OUT/'SHA256SUMS',manifest)):
        if args.check:
            require(path.read_bytes()==expected,'Mismatch: '+path.name)
        else:
            path.write_bytes(expected)
    print('Verified installation bundle',sha256(payload).hexdigest())
