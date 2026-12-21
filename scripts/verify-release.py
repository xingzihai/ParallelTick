#!/usr/bin/env python3
"""Check an installable binary, offline test markers and the raw per-tick measurements."""
from argparse import ArgumentParser
import json
import re
import subprocess
from pathlib import Path
import sys
from zipfile import ZipFile
from verify import digest, require
import roaming
from scale import ROOT
from qualify import check_client, client_markers

ap = ArgumentParser(description=__doc__)
ap.add_argument('version')
ap.add_argument('--collect',type=Path,help='Collect markers from raw logs once')
args = ap.parse_args()
version = args.version
brain = version == '1.3.0'
spatial = brain or version == '1.2.0'
require(version in ('1.1.1','1.2.0','1.3.0'),'Unknown build')
data = ROOT/'docs/measurements'/version
jar = ROOT/'artifacts'/version/f'paralleltick-forge-1.20.1-{version}.jar'
checksum = digest(jar)
with ZipFile(jar) as z:
    require(z.testzip() is None and f'version="{version}"' in z.read('META-INF/mods.toml').decode(), 'Version')
    for name in ('core/profile/TickAnalysis','forge/ServerMetrics','forge/mixin/BrainMixin'):
        require(f'dev/paralleltick/{name}.class' in z.namelist(),name)
    require(('dev/paralleltick/forge/PushSections.class' in z.namelist())==spatial,'Spatial module')
    require(('dev/paralleltick/forge/mixin/LiveBrainMixin.class' in z.namelist())==brain,'AI module')
    if brain:
        mappings = json.loads(z.read('paralleltick.refmap.json'))['mappings']
        table = mappings['dev/paralleltick/forge/mixin/LiveBrainMixin']
        require(table.get('availableBehaviorsByPriority') == 'f_21845_:Ljava/util/Map;',
                'Missing production Brain behavior table accessor')
    require(not any('/gametest/' in k or '/benchmark/' in k for k in z.namelist()),'Test classes leaked')
checks = data/'checks'
modes = ('build','qa','deep') + (('off',) if spatial else ())
variants = ('active','deep','off','pack')
records = {}
for mode in modes:
    path = args.collect/(mode+'.log') if args.collect else checks/(mode+'.txt')
    lines = []
    raw_text = path.read_text(errors='replace')
    require('Mixin apply failed paralleltick.' not in raw_text, 'Mixin failed '+mode)
    for raw in raw_text.splitlines():
        row = raw.split('[STDOUT]: ',1)[-1]
        if row.startswith(('PT_', 'BUILD SUCCESSFUL','All ')) or re.match(r'\w+Test passed\b',row):
            lines.append(row)
        elif ' required tests passed' in raw:
            lines.append(raw.rsplit(']: ',1)[-1])
    text = '\n'.join(lines)+'\n'
    require(text.count('BUILD SUCCESSFUL')==1,mode)
    if mode=='build':
        require(text.count('Test passed')==18 and 'TickAnalysisTest passed' in text,'Core suites')
    else:
        require(f'All {26 if brain else 25 if spatial else 22} required tests passed' in text,'GameTests '+mode)
        for marker in ('PT_ANALYZE','PT_EFFICIENCY','PT_SLOW'):
            require(text.count(marker+' ParallelTick | analysis=done samples=20 ')==1, marker)
        require('PT_REDSTONE ticks=40 hopper=0 barrel=4 transferTicks=9,17,25,37' in text and
                'PT_GROWTH checks=9 max=514' in text, 'Redstone or growth')
        if mode=='deep':
            require(all(key in text for key in ('discarded=0','START_TASKS=', 'COLLIDE=', 'POI_READ=', 'orders=off')),
                    'Missing detailed timing')
        else:
            require('scopes=off' in text and 'submitted=' in text,'Expected ordinary counters')
        if spatial:
            on = str(mode=='qa' or (brain and mode=='off')).lower()
            require('PT_SECTIONS checks=14739 wide=true mismatches=0' in text and
                    'PT_PUSH live='+on in text and 'PT_POI live='+on in text, 'Spatial gate')
        if brain:
            enabled = 'true builds=6 hits=14' if mode=='qa' else 'false builds=0 hits=0'
            require('PT_BRAIN live='+enabled+' checked=37 mismatches=0' in text, 'Behavior checks '+mode)
    records[mode] = text
for name in variants:
    key='srg-'+name
    path=args.collect/'srg'/name/'measurements.txt' if args.collect else checks/(key+'.txt')
    text=path.read_text()
    count=(6 if brain else 5 if spatial else 2) if name in ('active','off') else 6
    reason={'active':'verified','off':'jvm-off','deep':'deep-profile','pack':'unverified-mods'}[name]
    require(text.startswith(f'variant {name} checks {count}\nartifact {jar.name} {checksum}\n')
            and text.endswith('verified\n') and 'PT_TRACE ticks=100 count=64' in text and
            'PT_REDSTONE ticks=40 hopper=0 barrel=4 transferTicks=9,17,25,37' in text
            and ('live='+str(name=='active').lower()+' reason='+reason) in text, 'SRG '+name)
    if spatial and name in ('active','off'):
        require('PT_SECTIONS checks=14739' in text and 'PT_PUSH live=' in text and 'PT_POI live=' in text,
                'Production section tests')
    if brain and name != 'active':
        status, = (row for row in text.splitlines() if row.startswith('PT_LABSTATUS '))
        counters = dict(token.split('=',1) for token in status.split() if '=' in token)
        require(all(counters[key]=='0' for key in ('brainBuilds','brainHits','pushDirect','pushWide',
                                                  'poiEmpty','poiOriginal','submitted','parallelUsed')),
                'Optimized work despite veto in '+name)
    if brain and name in ('active','off'):
        enabled = 'true builds=6 hits=14' if name=='active' else 'false builds=0 hits=0'
        require('PT_BRAIN live='+enabled+' checked=37 mismatches=0' in text,'Production behavior checks')
    records[key]=text
if brain:
    # Keep the extra launch separate from the prespecified independent sample.
    if not args.collect:
        startup = data/'roaming-startup.log'
        raw, windows = roaming.read(startup, False, solo=version)
        require(startup.read_text()==raw and len(windows)==6, 'Supplemental roaming log')
    for arm in ('on','off'):
        key='client-'+arm
        path=args.collect/('summary-'+arm+'.txt') if args.collect else checks/(key+'.txt')
        lines=client_markers(path)
        check_client(lines,arm=='on',version)
        records[key]='\n'.join(lines)+'\n'
if args.collect:
    checks.mkdir(parents=True,exist_ok=False)
    for name,text in records.items():
        (checks/(name+'.txt')).write_text(text)
else:
    for name,text in records.items():
        require((checks/(name+'.txt')).read_text()==text, 'Unexpected log content '+name)
    subprocess.run([sys.executable,'-B',ROOT/'scripts/compare-release.py',data,'--version',version,'--check'],check=True)
    if brain:
        subprocess.run([sys.executable,'-B',ROOT/'scripts/compare-release.py',data/'reverse',
                        '--version',version,'--check','--fixed-only'],check=True)
    subprocess.run(['sha256sum','-c',ROOT/'artifacts'/version/'SHA256SUMS'],cwd=ROOT,check=True,
                   stdout=subprocess.DEVNULL)
print('Verified',version,checksum)
