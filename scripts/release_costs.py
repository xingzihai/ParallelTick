"""CPU trade-offs and slow-window diagnostics from the same untrimmed replay logs."""
from verify import require


def report(rows, mobile, current, previous):
    groups = {(r['version'], r['mode'], r['scene']): r for r in rows}
    scenes = [r['scene'] for r in rows if r['version'] == current and r['mode'] == 'serial']
    require(len(scenes) == 8 and scenes[-1] == 'all', 'Missing matched cost controls')
    lines = [
        f'# ParallelTick {current} 的并行成本与慢刻',
        '',
        '## 排序线程带来了多少收益',
        '',
        '每行比较同版串行和默认设置。串行保留主线程上的算法优化。耗时与 CPU 时间的单位都是微秒/刻。耗时差为串行减默认，正数表示节省时间。CPU 增量是默认的主线程与排序线程合计减去串行主线程。其他线程未纳入。真实运行中的派发和复核成本已包含在测量中。',
        '',
        '| 场景 | 串行耗时 | 默认耗时 | 耗时差 | 默认主线程 CPU | 排序 CPU | CPU 增量 | 采用次数 |',
        '|---|---:|---:|---:|---:|---:|---:|---:|',
    ]
    for scene in scenes:
        s = groups[current, 'serial', scene]
        d = groups[current, 'parallel', scene]
        require(s['worker_us'] == 0 and s['adopted'] == 0 and s['n'] == d['n'], 'Bad serial arm')
        a, b = s['mean_ms'] * 1000, d['mean_ms'] * 1000
        delta = d['main_us'] + d['worker_us'] - s['main_us']
        lines.append(f"| {scene} | {a:.1f} | {b:.1f} | {a-b:+.1f} | {d['main_us']:.1f} | "
                     f"{d['worker_us']:.1f} | {delta:+.1f} | {d['adopted']:,} |")
    lines += [
        '',
        'all 为七项等权汇总。前四项即使没有采用排序结果，也会受到运行顺序、编译和调度波动影响。不能将该差值全部归因于工作线程。',
        '',
        '## 80 名移动村民的六个窗口',
        '',
        '每个窗口 160 刻，时间单位为毫秒。超时总额是每个超过 50 毫秒的刻超出预算的部分之和。GC 和即时编译均为同一窗口内的 JVM 计数器增量，可能与主线程重叠，不能相加或直接解释某一刻。实际移动路径会变化。',
        '',
        '| 版本 | 窗口 | 平均每刻 | 最慢刻 | 超时刻数 | 超时总额 | GC 次数 | GC 耗时 | 编译耗时 |',
        '|---|---:|---:|---:|---:|---:|---:|---:|---:|',
    ]
    for version in ('vanilla', previous, current):
        text, windows = mobile[version]
        jvm = [line.split(',')[4:] for line in text.splitlines() if line.startswith('PTJVM,')]
        require(len(windows) == len(jvm) == 6, 'Missing JVM counters')
        for i, (window, counters) in enumerate(zip(windows, jvm), start=1):
            jit, collections, gc = map(int, counters)
            ticks = window['ns']
            excess = [t - 50_000_000 for t in ticks if t > 50_000_000]
            lines.append(f'| {version} | {i} | {sum(ticks)/len(ticks)/1e6:.3f} | {max(ticks)/1e6:.3f} | '
                         f'{len(excess)} | {sum(excess)/1e6:.3f} | {collections} | {gc} | {jit} |')
    return '\n'.join(lines) + '\n'
