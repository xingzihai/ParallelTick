"""Check a fresh R1 series or recompute the published evidence without Minecraft."""
import argparse
import csv
import hashlib
import io
import math
import re
from pathlib import Path
from statistics import mean, median

SCENES = dict(empty=0, grid64=64, pile256=256, pile512=512, pen256=256, village96=96, brain192=192)
CONTROLS = ['vanilla', 'forge', '1.2.0', '1.3.0']
MODES = CONTROLS + ['timing', 'audit', 'sample']
ORDERS = ['forward', 'reverse']
KEYS = 'other entity push query typed move ai brain sensor nearest path chunks blocks pushQuery'.split()
EXTRA = 'scans hits revisits changed pushScans pushHits pushResults maxPush widePush order distinct'.split()
JFR = 'total entity push pushQuery pushData pushSelector pushBox pushSection move ai brain sensor path nearest chunks'.split()
STATUS = 'applied submitted parallelUsed faults pushDirect pushWide brainBuilds brainHits'.split()
LENGTH = 180


def check(ok, what):
    if not ok:
        raise ValueError(what)


def read(path):
    with path.open(newline='') as f:
        return list(csv.DictReader(f))


def write(path, rows, verify=False):
    buf = io.StringIO()
    writer = csv.DictWriter(buf, fieldnames=rows[0].keys(), lineterminator='\n')
    writer.writeheader()
    writer.writerows(rows)
    raw = buf.getvalue().encode()
    if verify:
        check(path.read_bytes() == raw, 'Inconsistent summary '+path.name)
    else:
        path.write_bytes(raw)


def collect(root, dest):
    dest.mkdir()
    status = []
    for order in ORDERS:
        for mode in MODES:
            name = order+'-'+mode
            run = root/('controls' if mode in CONTROLS else 'profiles')/name
            log = (run/'server.log').read_text()
            scenes = list(SCENES) if order == 'forward' else list(reversed(SCENES))
            markers = re.findall(r'R1_OK (\w+) (\d+) (\d+)', log)
            check([(s, int(n)) for s, n, _ in markers] == [(s, SCENES[s]) for s in scenes], name)
            starts = {s: int(t) for s, _, t in markers}
            hooks = sorted(map(int, re.findall(r'R1_HOOK (\d+)', log)))
            check(hooks == (list(range(13)) if mode in ('timing', 'audit') else
                            [0] if mode == 'sample' else []), name+' hooks')
            check(log.count('R1_BOX') == (2 if mode == 'audit' else 0), name+' boxes')
            if mode.startswith('1.'):
                line = [l for l in log.splitlines() if 'ParallelTick L4 |' in l][-1]
                check('live=true reason=verified' in line, name+' inactive')
                vals = dict(re.findall(r'(\w+)=(\d+)', line))
                status.append(dict(run=name, **{k: vals.get(k, '') for k in STATUS}))
            extra = {}
            fields = []
            if mode not in CONTROLS:
                more = read(run/('samples.csv' if mode == 'sample' else 'profile.csv'))
                extra = {int(r['server_tick']): r for r in more}
                check(len(more) == len(extra), 'Duplicate probe tick')
                if mode == 'sample':
                    fields = JFR
                elif mode == 'timing':
                    fields = [k+s for s in ['_ns', '_calls'] for k in KEYS]
                else:
                    fields = [k+'_calls' for k in KEYS]+EXTRA
            rows = read(run/'ticks.csv')
            for i, r in enumerate(rows):
                t = int(r['server_tick'])
                check(t == starts[r['scene']]+i % LENGTH, name+' tick mismatch')
                r.update({k: extra[t][k] for k in fields})
            write(dest/(name+'.csv'), rows)
    write(dest/'status.csv', status)


def split(path, order):
    rows = read(path)
    check(len(rows) == LENGTH*len(SCENES), path)
    scenes = list(SCENES)
    if order == 'reverse':
        scenes.reverse()
    first = int(rows[0]['server_tick'])
    groups = {}
    for i, r in enumerate(rows):
        name = r.pop('scene')
        n = {k: int(v) for k, v in r.items()}
        check(name == scenes[i//LENGTH] and n['ns'] > 0, path)
        check(n['server_tick'] == first+(i//LENGTH)*301+i % LENGTH, path)
        groups.setdefault(name, []).append(n)
    return groups


def summarize(dest, verify):
    data = {(o, m): split(dest/(o+'-'+m+'.csv'), o) for o in ORDERS for m in MODES}
    versions, timing, audit, jfr, overhead = [], [], [], [], []
    status = read(dest/'status.csv')
    check([r['run'] for r in status] == [o+'-'+m for o in ORDERS for m in CONTROLS[2:]], 'status')
    for r in status:
        check(int(r['faults']) == 0 and int(r['applied']) > 0 and int(r['pushDirect']) > 0, r)
    for s, count in SCENES.items():
        for o in ORDERS:
            base = dict(scene=s, run=o)
            def series(mode):
                return data[o, mode][s]
            med = {}
            for m in MODES:
                a = sorted(r['ns'] for r in series(m))
                med[m] = median(a)
                if m in CONTROLS:
                    versions.append(dict(**base, variant=m, n=len(a),
                        median_ms=round(med[m]/1e6, 5), p95_ms=round(a[math.ceil(.95*len(a))-1]/1e6, 5),
                        mean_ms=round(mean(a)/1e6, 5), over50=sum(t > 50_000_000 for t in a),
                        vs_vanilla=round(med['vanilla']/med[m], 4),
                        vs_previous=round(med['1.2.0']/med[m], 4) if m=='1.3.0' else ''))
            overhead.append(dict(**base, **{m+'_ratio': round(med[m]/med['vanilla'], 4)
                                           for m in MODES if m not in CONTROLS}))
            for m in ('timing','audit'):
                for r in series(m):
                    check(r['other_calls']==1 and r['entity_calls']==r['push_calls']==r['pushQuery_calls']==count,
                          (o, m, s, r))
                    if s in ('brain192','village96'):
                        check(r['brain_calls']==count, (o, s, r))
            timed = series('timing')
            total = sum(r['ns'] for r in timed)
            for r in timed:
                check(sum(r[k+'_ns'] for k in KEYS) <= r['ns'], ('timing scope', s, r))
            shares = {k: sum(r[k+'_ns'] for r in timed)/total for k in KEYS}
            shares['outside'] = 1-sum(shares.values())
            push = shares['pushQuery']+shares['push']
            ai = sum(shares[k] for k in ('ai','brain','sensor','nearest','path'))
            timing.append(dict(**base, **{k+'_pct': round(100*v, 3) for k,v in shares.items()},
                push_combined_pct=round(100*push, 3), ai_combined_pct=round(100*ai, 3),
                push_10x_model=round(1/(1-.9*push), 3),
                query_10x_model=round(1/(1-.9*shares['pushQuery']), 3)))
            tracked = series('audit')
            for r in tracked:
                check(0 <= r['changed'] <= r['revisits'] == r['scans']-r['distinct'], (s, r))
                check(0 <= r['pushResults'] <= r['pushHits'] <= r['pushScans'] <= r['scans'], (s,r))
                check(r['pushHits'] <= r['hits'] <= r['scans'], (s,r))
                if s in ('grid64','pile256','pile512','brain192'):
                    check(r['pushScans'] == count**2, (s,r))
                    check(r['pushResults'] == (0 if s=='grid64' else count*(count-1)), (s,r))
            def total_for(k):
                return sum(r[k] for r in tracked)
            def pct(key,den):
                return round(100*total_for(key)/total_for(den),4) if total_for(den) else ''
            audit.append(dict(**base, scans_per_tick=round(total_for('pushScans')/LENGTH, 2),
                returned_per_tick=round(total_for('pushResults')/LENGTH, 2),
                intersect_pct=pct('pushHits','pushScans'), retained_pct=pct('pushResults','pushScans'),
                changed_revisit_pct=pct('changed','revisits'), wide_pct=pct('widePush','pushQuery_calls'),
                order_signatures=len({r['order'] for r in tracked})))
            samples = {k:sum(r[k] for r in series('sample')) for k in JFR}
            check(0 <= samples['pushData'] <= samples['pushQuery'] <= samples['push'] <= samples['total'], s)
            if s in ('pile256','pile512'):
                check(samples['total']>=100 and samples['pushQuery']>0, (s,samples))
            jfr.append(dict(**base, **samples))
    for name, values in [('controls',versions),('timing',timing),('audit',audit),('jfr',jfr),('overhead',overhead)]:
        write(dest/(name+'.csv'), values, verify)
    print('Validated', len(data)*len(SCENES)*LENGTH, 'measured server ticks,',
          sum(x['total'] for x in jfr), 'in-window JFR execution samples')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('results', type=Path)
    parser.add_argument('--collect',type=Path,help='Root with controls/ and profiles/ folders')
    args = parser.parse_args()
    dest = args.results
    if args.collect:
        collect(args.collect,dest)
    summarize(dest,not args.collect)
    sums = ''.join(hashlib.sha256(p.read_bytes()).hexdigest()+'  '+p.name+'\n'
                   for p in sorted(dest.glob('*.csv')))
    path = dest/'SHA256SUMS'
    if args.collect:
        path.write_text(sums)
    else:
        check(path.read_text()==sums, 'Result checksums')


if __name__ == '__main__':
    main()
