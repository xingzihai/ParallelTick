#!/usr/bin/env python3
"""Render the Alpha 5 through 14 reports from the independently verified benchmark tables."""
import argparse
import csv
import json
import math
import re
from pathlib import Path

from scale import SCENES
from paired import RELEASE

ROOT = Path(__file__).resolve().parents[1]
METRICS = ('p50_ms', 'p95_ms', 'p99_ms', 'step_p50_ms', 'step_p95_ms',
           'step_p99_ms', 'combined_us', 'main_us', 'process_us', 'allocated_B')
SAMPLES = ('keysNs', 'verifyNs', 'rankNs', 'retryNs', 'snapshotNs', 'submitNs',
           'queueNs', 'workNs', 'adoptedNs', 'costSamples', 'rankSamples',
           'retrySamples', 'waveSamples', 'laneSamples', 'workSamples', 'adoptedSamples')


def table(path, expected):
    with path.open(encoding='utf-8', newline='') as f:
        rows = list(csv.DictReader(f))
    if len(rows) != expected:
        raise ValueError(f'{path.name} expected {expected} rows')
    return rows


def numbers(row, fields):
    result = {}
    for field in fields:
        if field.startswith('step_') and row['scene'] == 'villagers':
            continue
        value = float(row[field])
        if not math.isfinite(value) or value < 0:
            raise ValueError(f'Invalid {field} for {row["scene"]}')
        result[field] = int(value) if value.is_integer() else value
    return result


def collect(folder, version):
    old, current = 'alpha'+str(version-1), 'alpha'+str(version)
    control = 'unsampled' if version == 5 else 'serial'
    modes = (current, old, control, 'vanilla')
    paired = folder/'paired'
    totals = table(paired/'summary.csv', 21) + table(folder/'vanilla/summary.csv', 7)
    values = {scene: {} for scene in SCENES}
    windows = {scene: {} for scene in SCENES}
    pairs = {scene: {old: [], control: []} for scene in SCENES}
    for row in totals:
        scene, mode = row['scene'], row['mode']
        if (mode not in modes or mode in values[scene] or
                int(row['n']) != (1536 if mode == 'vanilla' else 768)):
            raise ValueError(f'Invalid measurement for {scene}/{mode}')
        fields = METRICS if mode != current else METRICS + SAMPLES + (
            'workers_us', 'submitted', 'parallelUsed', 'late', 'invalid', 'contributors')
        if version >= 6 and mode==current:
            fields += ('policyWaves','policyFullUsed','policyBackoff','policySkip','policyProbe',
                       'policyResume','policySamples','policyDispatchNs','policyRankNs')
        if version >= 7 and mode == current:
            fields += ('localLeads',)
        values[scene][mode] = numbers(row, fields)

    for row in table(paired/'windows.csv', 126):
        scene, ix = row['scene'], int(row['window'])
        if ix not in range(18) or ix in windows[scene] or int(row['n']) != 128:
            raise ValueError(f'Invalid window for {scene}/{ix}')
        windows[scene][ix] = dict(mode=row['mode'], **numbers(row, METRICS))

    for row in table(paired/'pairs.csv', 84):
        scene, base, group = row['scene'], row['baseline'], int(row['pair'])
        a, b = int(row['baselineWindow']), int(row['currentWindow'])
        group_rows = pairs[scene][base]
        if (row['current'] != current or group != len(group_rows)+1 or group > 6
                or a//3 != group-1 or b//3 != group-1
                or windows[scene][a]['mode'] != base or windows[scene][b]['mode'] != current):
            raise ValueError(f'Invalid window pairing for {scene}/{base}/{group}')
        group_rows.append([a, b])
    return dict(current=current, old=old, control=control, values=values, windows=windows, pairs=pairs)


def render(folder, version):
    raw = json.dumps(collect(folder, version), separators=(',', ':'), allow_nan=False)
    src = (ROOT/'scripts/paired_dashboard.html').read_text(encoding='utf-8')
    if version >= 6:
        panel = (ROOT/'scripts/policy_panel.js').read_text(encoding='utf-8')
        src = src[:src.index('function samples(')] + panel + src[src.index('function draw()'):]
        src = src.replace('本版自适应模式的分段抽样','α6 调度效果与 CPU 成本')
        src = src.replace('<th>阶段</th><th>采样单位</th><th>样本数</th><th>平均耗时（微秒）</th>',
                          '<th>指标</th><th>单位</th><th>结果</th><th>范围</th>')
        src = src.replace('样本记录实际经过时间，包含被操作系统暂停的时间。重算属于本地排序的一部分，采用的任务也计入后台计算。各项分母不同，工作线程可能跨越窗口边界，请勿直接相加。',
                          'α6 默认关闭详细诊断。调度器在每组的首个成功批次及之后每 8 个批次抽样。抽样为经过时间。线程 CPU 独立测量，节省比例只用于比较投入，不是整刻加速率。')
    if version >= 7:
        # Preserve the exact Alpha 5 and 6 documents (including their hashes).
        src = src.replace("    ['已结算批次'", """    ['前置本地计算','任务',count(row.localLeads),'让工作线程先算较晚到达的观察者'],
    ['已结算批次'""")
        src = src.replace('α6', f'α{version}').replace('Alpha 6', f'Alpha {version}')
        src = src.replace('同世界中每种模式各计时 768 刻。',
                          '本页只测村民感知排序，不能推算碰撞、寻路或全服承载能力。'
                          '同世界中每种模式各计时 768 刻。')
    if version >= 10:
        src = src.replace('同世界中每种模式各计时 768 刻。',
                          '同世界中每种模式各计时 768 刻。零提交表示本场景没有派发排序任务，耗时变化不能归因于后台排序。')
    src = src.replace('/* INSERT_DATA */', raw.replace('<', r'\u003c'))
    return src.replace('@VERSION@', str(version)).encode('utf-8')


if __name__ == '__main__':
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('folder', type=Path)
    ap.add_argument('--check', action='store_true')
    args = ap.parse_args()
    match = re.fullmatch(r'1\.1\.0-alpha\.'+RELEASE, args.folder.name)
    if not match:
        ap.error('Expected a 1.1.0-alpha.5 through 1.1.0-alpha.14 measurement directory')
    output = ROOT/'docs'/f'ParallelTick-{args.folder.name}-Performance.html'
    content = render(args.folder, int(match[1]))
    if args.check:
        if output.read_bytes() != content:
            raise ValueError(f'{output.name} is out of date')
        print(f'{output.name} verified')
    else:
        output.write_bytes(content)
