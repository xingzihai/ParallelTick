#!/usr/bin/env python3
"""Recompute elapsed time, throughput and CPU totals from the phase-two tick arrays."""
import argparse
import json
from collections import defaultdict
from phase_summary import comp, table, samples, change, ROOT, SCENES, require
from phase_report import LABELS

OPEN, CLOSE = '<!-- stage2 -->', '<!-- end stage2 -->'


def raw_ns(path, modes, count):
    totals = defaultdict(int)
    sizes = defaultdict(int)
    pending = None
    for row in path.read_text(encoding='utf-8').splitlines():
        if row.startswith('PTCOST,'):
            require(pending is None, 'Missing tick array')
            _, scene, _, mode, size, *_ = row.split(',')
            require(scene in SCENES and mode in modes, 'Unexpected arm')
            pending = (mode, scene)
        if row.startswith('PTNS,'):
            times = json.loads(row[5:])
            require(pending is not None and len(times) == int(size) and min(times) > 0, 'Tick array mismatch')
            totals[pending] += sum(times)
            sizes[pending] += len(times)
            pending = None
    require(pending is None and all(sizes[m,s] == count for m in modes for s in SCENES), 'Incomplete arms')
    return {m: sum(totals[m,s] for s in SCENES) / (count * len(SCENES) * 1e6) for m in modes}


def render(last):
    control = comp(10)/'vanilla'
    base = raw_ns(control/'vanilla.log', ['vanilla'], 1536)['vanilla']
    ticks = 1536 * len(SCENES)
    calls = samples(control/'vanilla.log')
    aggregate, detail = [], []
    for n in range(10, last + 1):
        d = comp(n)
        for file in ('vanilla.log','summary.csv','windows.csv'):
            require((d/'vanilla'/file).read_bytes() == (control/file).read_bytes(), 'Control changed')
        old, new, serial = f'alpha{n-1}', f'alpha{n}', 'serial'
        data = d/'paired'
        elapsed = raw_ns(data/'paired.log', [old,new,serial], 768)
        rows = table(data/'summary.csv')
        require(len(rows) == 21 and all(int(r['n']) == 768 for r in rows), 'Missing Forge samples')
        ticks += sum(int(r['n']) for r in rows)
        calls += samples(data/'paired.log')
        now = elapsed[new]
        def cpu(mode, key):
            return sum(float(r[key]) for r in rows if r['mode']==mode) / len(SCENES)
        worker = cpu(new,'workers_us')
        saved = cpu(serial,'main_us') - cpu(new,'main_us')
        ratio = f'{saved/worker:.2f}' if worker else '—'
        aggregate.append(f'| [α{n}](Alpha{n}.md) | {now:.3f} | {base/now:.3f}× | {change(now,base)} | '
                         f'{change(now,elapsed[old])} | {change(now,elapsed[serial])} | '
                         f'{change(cpu(new,"combined_us"),cpu(serial,"combined_us"))} | '
                         f'{worker:.1f} | {saved:.1f} | {ratio} |')
        if n == last:
            controls = table(control/'summary.csv')
            for i, name in enumerate(LABELS):
                a,b,c = rows[3*i:3*i+3]
                require([r['mode'] for r in (a,b,c)] == [old,new,serial], 'Unexpected control order')
                x = float(b['p50_ms'])
                detail.append(f'| {name} | {x:.3f} | {change(x,controls[i]["p50_ms"])} | '
                              f'{change(x,a["p50_ms"])} | {change(x,c["p50_ms"])} | '
                              f'{float(b["p99_ms"]):.3f} | {int(b["parallelUsed"]):,} |')
    trial = raw_ns(comp(10)/'pilot'/'paired'/'paired.log', ['alpha9','alpha10','serial'],768)
    t = trial['alpha10']
    return '\n'.join([
        OPEN, '', f'## 截至 Alpha {last} 的复测', '',
        f'主表累计测量 **{ticks:,} 个游戏刻**，含预热逐项核对 **{calls:,} 份候选顺序**。'
        '七个场景等权。独立 Mojang 原版每场景 1,536 刻，本阶段共用一次测量。'
        '每个版本重新启动 Forge，同一世界轮换上版排序、本版默认、本版串行六种顺序，每组每场景 768 刻。', '',
        f'原版平均每刻 {base:.3f} 毫秒。下表从逐刻纳秒记录求平均，包含慢刻。'
        '倍率为原版均值除以本版均值。带正负号的列为耗时或 CPU 的变化，负值表示减少。', '',
        '| 默认 | 均值 ms | 较原版倍率 | 较原版 | 较上版 | 较串行 | 合计 CPU 较串行 | 后台 µs | 主线程节省 µs | 节省 / 投入 |',
        '| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |', *aggregate, '',
        '主线程节省按同版串行减默认计算，后台为排序线程每刻 CPU 时间之和。两项可能受调度、编译和 GC 影响。'
        '上版是本次进程内的历史源码复测，不用相邻两行相除。原版比较包含 Forge 运行环境差异。', '',
        f'### Alpha {last} 分场景结果', '',
        '| 场景 | 中位 ms | 较原版 | 较上版 | 较串行 | P99 ms | 后台采用次数 |',
        '| --- | ---: | ---: | ---: | ---: | ---: | ---: |', *detail, '',
        f'另一次未发布的 Alpha 10 [预试验](measurements/1.1.0-alpha.10/pilot/paired)有 16,128 个计时刻。'
        f'七场景平均 {t:.3f} 毫秒，较原版 {change(t,base)}，较同轮 Alpha 9 {change(t,trial["alpha9"])}，'
        f'较串行 {change(t,trial["serial"])}。修复诊断中断后重跑了整套对照，预试验不计入上表。', '',
        '只有第一项运行自主 AI，其余为受控的候选重放。仅运行两个排序工作线程。'
        '这套实验不能换算为整服人数、实际玩家存档的倍率或十核扩展效率。', '', CLOSE])


if __name__ == '__main__':
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--check', action='store_true')
    args = ap.parse_args()
    version = next(line.split('=')[1] for line in (ROOT/'gradle.properties').read_text().splitlines()
                   if line.startswith('modVersion='))
    n = int(version.rsplit('.',1)[1])
    require(n >= 10, 'Expected at least Alpha 10')
    n = min(n, 14)  # Historical phase-two results stay frozen.
    notes = ROOT/'docs'/'Phase2.md'
    text = notes.read_text(encoding='utf-8')
    require(text.count(OPEN) == text.count(CLOSE) == 1 and text.index(OPEN)<text.index(CLOSE), 'Markers')
    expected = text.split(OPEN)[0] + render(n) + text.split(CLOSE)[1]
    if args.check:
        require(text == expected, 'Phase two summary mismatch')
    else:
        notes.write_text(expected, encoding='utf-8')
