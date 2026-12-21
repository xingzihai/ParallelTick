#!/usr/bin/env python3
"""Collect or verify portable build, GameTest, SRG and integrated-client markers."""
import argparse
from pathlib import Path
import re
from zipfile import ZipFile

from paired import generation
from verify import check_extras, check_jar, digest, require

FILES = ('build', 'qa', 'off', 'active', 'pack', 'client', 'client-off')
EXTRA_SRG = ('off','deep','separate','baseline','create','twilightforest','modernfix','ferritecore')
CLOSED = 'ParallelTick L4 session closed'
SAVED = 'All dimensions are saved'
REDSTONE = ('PT_REDSTONE ticks=40 hopper=0 barrel=4 transferTicks=9,17,25,37 '
            'pistonExtendedAt8=true pistonRetractedAt16=true')


def read(path):
    text = path.read_text(encoding='utf-8')
    require(not re.search(r'BUILD FAILED|GAME TESTS FAILED|[1-9]\d* required tests? failed', text),
            f'Failed run: {path}')
    return text.splitlines()


def extract(raw, clients, number):
    """Do not copy machine paths, Java options, launcher output or chat into the archive."""
    results = {}
    modes=('build','qa','off') + (('detailed',) if number>=6 else ()) + (('no-sense',) if number>=17 else ())
    for key in modes:
        lines = []
        for row in read(raw / (key + '.log')):
            line = row.split('[STDOUT]: ', 1)[-1]
            if line.startswith(('PT_', 'BUILD SUCCESSFUL')) or re.match(
                    r'\w+Test passed\b|> Task :forge-1\.20\.1:\w*[Pp]erformanceCheck\b', line):
                lines.append(line)
            elif ' required tests passed' in row or CLOSED in row:
                lines.append(row.rsplit(']: ', 1)[-1])
        results[key] = lines
    for key in ('active', 'pack'):
        results[key] = read(raw / 'srg' / key / 'measurements.txt')
    if number>=18:
        for key in EXTRA_SRG:
            results['srg-'+key] = read(raw / 'srg' / key / 'measurements.txt')
    for arm, key in [('on', 'client'), ('off', 'client-off')]:
        results[key] = client_markers(clients / f'a{number}-{arm}' / 'summary.txt')
    return results


def client_markers(path):
    lines = []
    for row in read(path):
        for marker in ('PTCLIENT ', 'ParallelTick | done frames=', CLOSED, SAVED):
            if marker in row:
                line = row[row.index(marker):]
                # The game echoes the same completed frame report to chat twice.
                if not (marker.startswith('ParallelTick |') and line in lines):
                    lines.append(line)
                break
    return lines


def has_policy_counters(version):
    return version == '1.3.0' or generation(version) >= 6


def one(lines, prefix):
    found = [line for line in lines if line == prefix or line.startswith(prefix + ' ')]
    require(len(found) == 1, f'Expected one {prefix}, got {len(found)}')
    return found[0]


def exact(lines, *expected):
    for marker in expected:
        require(lines.count(marker) == 1, 'Missing or duplicate ' + marker)


def fields(line):
    return dict(token.split('=', 1) for token in line.split() if '=' in token)


def status(line, enabled, version, reason='jvm-off', detailed=False):
    data = fields(line)
    require(data['live'] == str(enabled).lower() and data['reason'] == ('verified' if enabled else reason)
            and data['faults'] == '0', 'Unexpected status in ' + line)
    require(0 <= int(data['parallelUsed']) <= int(data['submitted']), 'Unexpected adoption count')
    require(int(data['applied']) == sum(int(data[k]) for k in ('direct', 'reused', 'parallelUsed')),
            'Inconsistent call breakdown')
    sampling = enabled and (version.endswith('.5') or detailed)
    if has_policy_counters(version):
        require(int(data['policyWaves'])<=int(data['batches'])<=int(data['policyWaves'])+1, 'Wave accounting')
        require(0<=int(data['policyFullUsed'])<=int(data['parallelUsed']), 'Full sort accounting')
        require(0<=int(data['policySamples'])<=int(data['batches']), 'Timing accounting')
        if not detailed:
            require(all(int(data[key])==0 for key in ['costSamples','waveSamples','workSamples','keysNs']),
                    'Detailed timing enabled by default')
    require(data['costSampling'] == str(sampling).lower() and min(int(data['costSamples']),
            int(data['waveSamples'])) >= 0, 'Unexpected sampling state')
    if not enabled:
        require(all(data[k] == '0' for k in ('applied', 'submitted', 'orderThreads', 'parallelUsed',
                'costSamples', 'waveSamples')),
                'Unexpected optimized work after veto')
    return data


def check_build(lines, number):
    suites = ('Compatibility', 'FrameWindow', 'Prediction', 'Probe', 'Session',
              'ShadowVerifier', 'SnapshotCheck', 'StableOrder', 'Timings')
    if number >= 8:
        suites += ('OverlapBatch',)
    if number >= 9:
        suites += ('RoutePredictions',)
    if number >= 10:
        suites += ('SharedWorkers',)
        exact(lines, 'PT_PROBE interrupted=true assertion=true recovered=true')
    if number >= 11:
        exact(lines, 'PT_SHARED_TEST views=64 checks=256 detached=true missing=true')
    if number >= 12:
        suites += ('OverlapIndex',)
    if number >= 13:
        suites += ('TerrainRevision',)
    if number >= 14:
        suites += ('WorkBudget',)
    if number >= 15:
        suites += ('DistancePartition',)
        exact(lines,'PT_PARTITIONS checks=5790 used=1925 skew=true ieee=true ties=true')
    if number>=18:
        exact(lines,'StaleWaveTest passed cases=4218 cadence=1,20 wrap=true resume=true')
    for name in suites:
        one(lines, name + 'Test passed')
    for task in ('performanceCheck', 'orderPerformanceCheck', 'probePerformanceCheck'):
        one(lines, '> Task :forge-1.20.1:' + task)
    one(lines, 'BUILD SUCCESSFUL')
    exact(lines, 'PT_COST_TEST phases=512 lanes=2 disabled=true')
    if number >= 7:
        exact(lines,'PT_WORKLOAD_TEST windows=2 identity=true cadence=true saturation=true')
    if number >= 6:
        result = fields(one(lines,'PT_POLICY_TEST'))
        require(int(result['cases'])==4620 and int(result['proofs'])>=385 and
                all(result[k]=='true' for k in ['wrap','isolation','recovery']), 'Policy or inversion proof')
    require(one(lines, 'PT_INCREMENTAL').startswith(
        'PT_INCREMENTAL exhaustive=59049 sizes=511 reverse=true ties=true '), 'Incremental order coverage')
    exact(lines, 'PT_RUNS cases=6132 lengths=511 run=8', 'PT_BUDGET cases=960 exactCutoff=true')


def check_natural(lines, enabled):
    require(sum(line.startswith('PT_NATURAL ') for line in lines) == 3, 'Natural AI scenes')
    for scene, villagers, animals, counter in [('village', 12, 0, 'bypass'),
                                              ('trading', 144, 0, 'applied'),
                                              ('farm', 8, 96, 'fallback')]:
        row = fields(one(lines, 'PT_NATURAL scene=' + scene))
        require((int(row['ticks']), int(row['villagers']), int(row['animals']), int(row['candidates']))
                == (60, villagers, animals, villagers + animals - 1), scene + ' population or duration')
        require(row['live'] == str(enabled).lower() and row['faults'] == row['mismatches'] == '0'
                and int(row['checks']) >= villagers and int(row['peak']) > 0, scene + ' AI results')
        counts = [int(row[k]) for k in ('applied', 'bypass', 'fallback', 'submitted', 'parallelUsed')]
        require(min(counts) >= 0 and int(row['parallelUsed']) <= int(row['submitted']), scene + ' counters')
        require(int(row[counter]) > 0 if enabled else not any(counts), scene + ' unexpected execution path')


def check_server(lines, enabled, version, detailed=False, sense_off=False):
    live = str(enabled).lower()
    one(lines, 'BUILD SUCCESSFUL')
    if generation(version) >= 6:
        n = generation(version)
        one(lines, f'All {8 + min(n, 9) + int(n >= 15) + int(n >= 16) + int(n >= 17) + int(n >= 18)} required tests passed')
        if n >= 7:
            workload = fields(one(lines, f'PT_WORKLOAD live={live} checks=320'))
            require(workload['workload']=='done' and workload['ticks']=='24/24'
                    and workload['missingTimes']=='0', 'Missing tick samples')
            if enabled:
                require(workload['sensors']=='on' and int(workload['calls']) >= 320
                        and int(workload['peakGroup']) >= 9 and int(workload['groupTicks'])>0
                        and workload['cadence']=='1' and workload['candidates']=='143',
                        'Unexpected workload groups')
            else:
                require(workload['sensors']=='off' and 'calls' not in workload, 'Workload after veto')
        if n >= 8:
            exact(lines, 'PT_BOXES workers=2 accepted=2 stale=5 busy=1 queries=512 mismatches=0 command='+live)
            retries = fields(one(lines,'PT_BOX_RETRIES'))
            cost = fields(one(lines,'PT_BOX_COST accepted=2'))
            require(int(retries['count'])>=0 and all(int(cost[k])>0 for k in ('captureNs','resolveNs','directNs')),
                    'AABB timing samples missing')
        if n >= 9:
            exact(lines, 'PT_ROUTES workers=2 batches=2 paths=4 stale=4 shortcut=true mismatches=0 command='+live)
            cost = fields(one(lines,'PT_ROUTE_COST batches=2 paths=4'))
            require(all(int(cost[k])>0 for k in ('captureNs','dispatchNs','verifyNs','longestNs','vanillaNs')),
                    'Missing path cost measurements')
        if n >= 11:
            shared = fields(one(lines,'PT_SHARED'))
            require(shared['checked']=='256' and (int(shared['frames']) > 0 if enabled else shared['frames']=='0'),
                    'Shared ID frames omitted or reported after veto')
        if n >= 12:
            index = fields(one(lines,'PT_INDEX'))
            require(0 < int(index['reused']) < int(index['bodies']) and index['mismatches']=='0',
                    'No verified partial AABB reuse')
        if n >= 13:
            exact(lines,'PT_TERRAIN sameMask=true rollback=true sections=2 shortcut=true command='+live)
            one(lines, 'PT_TERRAIN_COST pairs=32')
        if n >= 17:
            sensing = enabled and not sense_off
            sense = fields(one(lines,'PT_SENSE live='+str(sensing).lower()))
            require(sense['checks']=='15' and sense['replaced']=='1' and sense['mismatches']=='0'
                    and ((int(sense['hits'])>800 and int(sense['reads'])>=140 and sense['fresh']=='70'
                          and sense['other']=='2') if sensing else
                         all(sense[k]=='0' for k in ('hits','reads','fresh','other'))),'Stale sense result')
        if n>=18:
            exact(lines,'PT_GROWTH checks=9 max=514 riding=true crossed=true empty=true '
                  +('sized=5 changed=2' if sensing else 'sized=0 changed=0')+' mismatches=0')
            lists=fields(one(lines,'PT_LISTS checks=15'))
            require(lists['retained']=='true' and (int(lists['sized'])==14 and int(lists['changed'])>0
                    if sensing else lists['sized']==lists['changed']=='0'),'List capacity or memory retention')
        if n >= 16:
            carts = fields(one(lines,'PT_CART live='+live))
            require(carts['checks']=='32' and int(carts['indexed'])==32*int(enabled)
                    and carts['pushed']=='116' and carts['mismatches']=='0', 'Armor stand query mismatch')
        if n >= 15:
            nether = fields(one(lines,'PT_NETHER live='+live))
            require(nether['checks']=='320' and nether['replaced']=='1' and nether['mismatches']=='0'
                    and int(nether['applied'])==319*int(enabled) and int(nether['fallback'])==int(enabled)
                    and (int(nether['waves'])>0 if enabled else nether['waves']=='0'), 'Piglin sensor mismatch')
        if n >= 14:
            order = fields(one(lines,'PT_BUDGET_ORDER live='+live))
            require(order['mismatches']=='0' and (0 < int(order['orders']) <= int(order['lanes'])
                    if enabled else order['orders']==order['lanes']=='0'), 'Order budget mismatch')
            for kind in ('BOXES','ROUTES'):
                budget = fields(one(lines,'PT_BUDGET_'+kind+' live='+live))
                require(budget['mismatches']=='0' and int(budget['batches'])==int(enabled)
                        and (1 <= int(budget['lanes']) <= 2 if enabled else budget['lanes']=='0'),
                        'Invalid diagnostic budget')
            exact(lines,'PT_BUDGET_DIRECT live='+live+' boxes='+str(int(enabled))+' lanes=0 mismatches=0')
        for label in ('PT_ISOLATION checks=3072','PT_ADAPT checks=1024'):
            rec = fields(one(lines,label))
            require(rec['live']==live and rec['faults']==rec['mismatches']=='0',label)
            if label.startswith('PT_ISOLATION'):
                sizes=(8,12) if n>=18 and rec['staleProbe']=='true' else (12,)
                require(int(rec['probeJobs']) in (sizes if enabled else (0,)), 'Probe size')
                keys=['abBackoff','cWhileSkipped']
            else:
                keys=['policyBackoff','policySkip','policyProbe','policyResume']
                require((int(rec['invalid'])+int(rec['late'])>0)==enabled,'Stale controls')
            for k in keys:
                require(int(rec[k])>0 if enabled else int(rec[k])==0, label+' '+k)
    else:
        one(lines, 'All 12 required tests passed')
    exact(lines, CLOSED, REDSTONE, 'PT_CADENCE interval=20 checks=96 dispatch=' + live,
          'PT_GATE checks=256 easyBatches=0 hardDispatch=' + live,
          'PT_NAVIGATION searches=3 wallAvoided=true offRouteShortcut=true',
          'PT_COLLISION frames=3 queries=9 staleRejected=2 orderMismatches=0',
          'PT_QUIET isolatedBatches=0 settledBatches=0',
          'PT_BATCH workers=2 batches=6 accepted=2 stale=4 queries=768 mismatches=0')
    status(one(lines, 'PT_LIVE calls=73'), enabled, version, detailed=detailed)
    wave = status(one(lines, 'PT_WAVE checks=640 replacements=8'), enabled, version, detailed=detailed)
    if generation(version)>=17:
        require((int(wave['senseHits'])>0) if enabled and not sense_off else
                all(wave[k]=='0' for k in ('senseQueries','senseHits','senseReads','senseOther')),
                'Unexpected sensor reuse in wave')
    if detailed:
        require(min(int(wave[k]) for k in ['waveSamples','costSamples'])>0, 'Detailed diagnostics')
    require((int(wave['batches']) > 0) == enabled, 'Unexpected cohort dispatch')
    for marker in ('PT_PROFILE', 'PT_EXPIRY', 'PT_DENSE'):
        require('profile=done ticks=20/20' in one(lines, marker), marker)
    check_natural(lines, enabled)


def check_client(lines, enabled, version):
    exact(lines, 'PTCLIENT creating version=' + version, 'PTCLIENT ready',
          'PTCLIENT paused frames=30 stable=true', 'PTCLIENT easy=279 checks=3072 submitted=0',
          CLOSED, SAVED, 'PTCLIENT done')
    require(re.search(r'\bgaps=[1-9]\d*\b', one(lines, 'ParallelTick | done frames=600/600')),
            'No frame gap recorded')
    dense = fields(one(lines, 'PTCLIENT dense=279 checks=6144'))
    used, contributors = int(dense['adopted']), int(dense['contributors'])
    require(dense['faults'] == '0' and ((0 < used <= 3072 and contributors == 2)
            if enabled else used == contributors == 0), 'Integrated worker adoption')
    sensors = status(one(lines, 'PTCLIENT sensors=64'), enabled, version)
    require(int(sensors['verified']) >= 352 and int(sensors['parallelUsed']) == used,
            'Incomplete client checks')
    if enabled:
        key = 'policySamples' if has_policy_counters(version) else 'costSamples'
        require(int(sensors[key]) > 0, 'Missing integrated cost samples')


def check_srg(lines, active, version, sha, entries):
    exact(lines, 'variant active checks 2' if active else 'variant pack checks 6',
          f'artifact paralleltick-forge-1.20.1-{version}.jar {sha}', REDSTONE, 'verified',
          'PT_TRACE ticks=100 count=64 move=30 replace=60 overlap=80 orderHash=526cf3e05aaa1785')
    lab = status(one(lines, 'PT_LABSTATUS'), active, version, 'unverified-mods')
    if generation(version) >= 16:
        require((int(lab['cartQueries'])>0) if active else lab['cartQueries']=='0','Cart index gate')
    if generation(version)>=17:
        require((int(lab['senseHits'])>=190 and int(lab['senseReads'])>=6402)
                if active else all(lab[k]=='0' for k in ('senseQueries','senseHits','senseReads','senseOther')),
                'Production sensor guard')
    if version=='1.1.0':
        require((lab['sizedQueries'],lab['changedSizes'])==(('102','2') if active else ('0','0')),
                'Production list counters')
    if active:
        overlay = f'ORIGINAL {sha} unchanged entries {entries} test entries'
        require(int(one(lines, overlay).split()[-1]) > 0 and int(lab['applied']) > 0
                and int(lab['rejected']) > 0, 'SRG overlay or active sorting')
    else:
        exact(lines, 'PT_ANIMAL entity=twilightforest:deer tick=20 found=true',
              'PT_CREATE motor=16.0 shaft=16.0 tick=20', 'PT_CREATE shaft=0.0 tick=40')
        mods = set(fields(one(lines, 'PT_COMPAT'))['mods'].split(','))
        require({'minecraft@1.20.1', 'forge@47.4.10', 'paralleltick@' + version, 'create@6.0.8',
                 'twilightforest@4.3.2508', 'modernfix@5.28.14+mc1.20.1', 'ferritecore@6.0.1'} <= mods,
                'Unexpected compatibility pack')


def check_extended(records, jar, version):
    """Check portable SRG proofs even when the launcher and the private test worlds are gone."""
    mods={'create':'6.0.8','twilightforest':'4.3.2508','modernfix':'5.28.14+mc1.20.1','ferritecore':'6.0.1'}
    artifact=f'artifact paralleltick-forge-1.20.1-{version}.jar {digest(jar)}'
    trace='PT_TRACE ticks=100 count=64 move=30 replace=60 overlap=80 orderHash=526cf3e05aaa1785'
    for case in EXTRA_SRG:
        lines=records['srg-'+case]
        count=2 if case=='off' else 3 if case=='baseline' else 6
        exact(lines,f'variant {case} checks {count}',REDSTONE,trace,'verified')
        if case!='baseline':
            exact(lines,artifact)
            reason={'off':'jvm-off','deep':'deep-profile'}.get(case,'unverified-mods')
            lab=status(one(lines,'PT_LABSTATUS'),False,version,reason)
            require(all(lab[k]=='0' for k in ('cartQueries','sizedQueries','changedSizes','senseQueries','senseHits',
                                               'senseReads','senseOther','stalePauses')), 'Optimized work after veto')
            if case!='off':
                for key in ('PT_PROFILE','PT_EXPIRY','PT_DENSE'):
                    require('profile=done' in one(lines,key),'Incomplete profile')
            if case=='deep':
                require(lab['detail']=='deep' and 'matched=20 ' in one(lines,'PT_DENSE'), 'Missing detailed profile')
        else:
            require(not any(s.startswith(('PT_LABSTATUS','artifact ')) for s in lines),'Mod leaked into baseline')
        if case=='off':
            continue
        inventory=set(fields(one(lines,'PT_COMPAT'))['mods'].split(','))
        require({'ptlab@1.0.0','minecraft@1.20.1','forge@47.4.10'}<=inventory, 'Wrong test inventory')
        require(('paralleltick@'+version in inventory)==(case!='baseline'), 'Wrong lab release')
        for name,ver in mods.items():
            require((name+'@'+ver in inventory)==(case in (name,'baseline')), 'Wrong companion mod '+name)
        mob='twilightforest:deer' if case in ('baseline','twilightforest') else 'minecraft:cow'
        exact(lines,f'PT_ANIMAL entity={mob} tick=20 found=true')
        if case in ('baseline','create'):
            exact(lines,'PT_CREATE motor=16.0 shaft=16.0 tick=20','PT_CREATE shaft=0.0 tick=40')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('folder', type=Path, help='Archive directory named 1.1.0 or Alpha 4 through 17')
    parser.add_argument('--jar', type=Path, required=True)
    parser.add_argument('--collect', type=Path, help='Raw build.log, qa.log, off.log and srg/ directory')
    parser.add_argument('--clients', type=Path, help='Parent of aN-on and aN-off directories')
    args = parser.parse_args()
    version = args.folder.name
    if version!='1.1.0' and not re.fullmatch(r'1\.1\.0-alpha\.(?:[4-9]|1[0-7])', version):
        parser.error('Expected a 1.1.0 or Alpha 4 through 17 archive directory')
    if bool(args.collect) != bool(args.clients):
        parser.error('Use --collect and --clients together')
    number = generation(version)
    check_jar(args.jar, args.folder / 'core', version)
    if number == 4:
        require(not args.collect, 'Alpha 4 archive is read-only')
        check_extras(args.folder, args.jar, True)
    else:
        checks = args.folder / 'checks'
        if args.collect:
            records = extract(args.collect, args.clients, number)
        else:
            keys = FILES + (('detailed',) if number>=6 else ()) + (('no-sense',) if number>=17 else ())
            if number>=18:
                keys += tuple('srg-'+case for case in EXTRA_SRG)
            records = {key: read(checks / (key + '.txt')) for key in keys}
        check_build(records['build'], number)
        with ZipFile(args.jar) as jar:
            entries = len(jar.namelist())
            require('dev/paralleltick/core/live/SortCosts.class' in jar.namelist(), 'Missing SortCosts')
            if number >= 7:
                require('dev/paralleltick/core/profile/Workload.class' in jar.namelist(), 'Workload missing')
            if number >= 12:
                require('dev/paralleltick/core/collision/OverlapIndex.class' in jar.namelist(), 'Missing collision/OverlapIndex')
            if number >= 13:
                require('dev/paralleltick/core/navigation/TerrainRevision.class' in jar.namelist(), 'Missing navigation/TerrainRevision')
            if number >= 17:
                check_server(records['no-sense'],True,version,sense_off=True)
                require('dev/paralleltick/forge/mixin/LiveVitalsMixin.class' in jar.namelist(),
                        'Missing synchronized data invalidation')
            if number >= 16:
                require('dev/paralleltick/forge/mixin/LiveCartMixin.class' in jar.namelist(), 'Missing cart hook')
            if number >= 14:
                require('dev/paralleltick/core/live/WorkBudget.class' in jar.namelist(), 'Missing live/WorkBudget')
            if number >= 10:
                require('dev/paralleltick/core/live/SharedWorkers.class' in jar.namelist(), 'Shared pool missing')
            if number >= 9:
                require('dev/paralleltick/forge/RouteSurvey.class' in jar.namelist(), 'RouteSurvey missing')
            if number >= 8:
                require('dev/paralleltick/forge/BoxSurvey.class' in jar.namelist(), 'BoxSurvey missing')
            if number >= 6:
                require('dev/paralleltick/core/live/DispatchPolicy.class' in jar.namelist(), 'Policy missing')
                check_server(records['detailed'], True, version, detailed=True)
        for enabled in (True, False):
            check_server(records['qa' if enabled else 'off'], enabled, version)
            check_client(records['client' if enabled else 'client-off'], enabled, version)
            check_srg(records['active' if enabled else 'pack'], enabled, version, digest(args.jar), entries)
        if number>=18:
            check_extended(records,args.jar,version)
        if args.collect:
            # Publish only fully verified markers; never replace an earlier test run.
            checks.mkdir(exist_ok=False)
            for key, lines in records.items():
                (checks / (key + '.txt')).write_text('\n'.join(lines) + '\n', encoding='utf-8')
    print('Verified', version, digest(args.jar))


if __name__ == '__main__':
    main()
