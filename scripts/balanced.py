#!/usr/bin/env python3
"""Validate all three label rotations and aggregate every measured game tick."""
from pathlib import Path
import argparse
from paired import parse, summarize, arms
from phase_two import comp, table, raw_ns, change, SCENES, LABELS, samples, require, ROOT

OPEN, CLOSE = '<!-- rotated -->','<!-- end rotated -->'
NAMES = arms(14)
SHORT = dict(zip(NAMES, ('α13','α14','串行')))


def arm(rows, mode, scene=None):
    group = [r for r in rows if r['mode']==mode and (not scene or r['scene']==scene)]
    values = [n for r in group for n in r['ticks']]
    stats = summarize(group)
    stats['mean'] = sum(values)/len(values)/1e6
    stats['max'] = max(values)/1e6
    return stats


def render(root, prefix):
    all_rows,diagnostics = [],[]
    for r,folder in enumerate(('paired','r1','r2')):
        log = root/folder/'paired.log'
        version, rows = parse(log.read_text(encoding='utf-8'), r)
        require(version==14 and len(rows)==126 and samples(log)==921600, 'Incomplete rotated run')
        all_rows.extend(rows)
        cells=[]
        for scene,w,i in (('villagers',1,42),('fixed',8,94)):
            row, = (t for t in rows if t['scene']==scene and t['window']==w)
            cells.append(f'{SHORT[row["mode"]]} · {row["ticks"][i]/1e6:.2f}')
        ms=[f"{arm(rows,m)['mean']:.3f}" for m in NAMES]
        diagnostics.append(f'| [R{r}]({prefix}{folder}) | '+' | '.join(cells+ms)+' |')
    for scene in SCENES:
        for w in range(18):
            labels = [q['mode'] for q in all_rows if q['scene']==scene and q['window']==w]
            require(sorted(labels)==sorted(NAMES),f'Unbalanced {scene}/{w}')
    vanilla = raw_ns(root/'vanilla/vanilla.log',['vanilla'],1536)['vanilla']
    controls = table(root/'vanilla/summary.csv')
    a,b,c = (arm(all_rows,m) for m in NAMES)
    require(a['n']==b['n']==c['n']==16128, 'Unbalanced counts')
    saved=c['main_us']-b['main_us']
    context = ('首轮和同顺序复测的两个指定位置都有明显停顿，原协议里均由新版承担。'
               '同顺序复测只用于验证现象，单列以保持各位置的计数相等。'
               'R0 也是阶段主表的 Alpha 14 行。' if prefix else '')
    lines=[OPEN,'','## 按窗口位置轮换后的对照','',
           '表内指定位置为自主 AI 的第 2 个窗口第 43 刻和静止场景第 9 个窗口第 95 刻。'+context,'',
           '保留首轮 R0，再用两个新进程循环交换三种模式的标签。预热顺序、游戏输入和每个窗口长度不变。'
           '每个场景的每个窗口位置都分别由三种模式运行一次。','',
           '| 轮次 | 自主 AI 指定刻 ms | 静止指定刻 ms | α13 均值 ms | α14 均值 ms | 串行均值 ms |',
           '| --- | ---: | ---: | ---: | ---: | ---: |',*diagnostics,'',
           f'合计 48,384 个计时刻，保留全部慢刻。Alpha 14 平均 **{b["mean"]:.3f} 毫秒**，'
           f'较原版 {change(b["mean"],vanilla)}（{vanilla/b["mean"]:.3f}×），'
           f'较同轮 Alpha 13 {change(b["mean"],a["mean"])}，较本版串行 {change(b["mean"],c["mean"])}。'
           f'平均每刻排序工作线程消耗 {b["workers_us"]:.1f} 微秒 CPU，主线程较本版串行节省 {saved:.1f} 微秒 CPU。'
           f'合计 CPU 较串行 {change(b["combined_us"],c["combined_us"])}，进程 CPU {change(b["process_us"],c["process_us"])}。','',
           '以下中位数和 P99 用每组 2,304 个原始样本合并求分位数。CPU 列比较主线程和排序工作线程之和。','',
           '| 场景 | α14 中位 ms | 较原版 | 较 α13 | 较串行 | P99 ms | 合计 CPU 较串行 | 采用 / 提交 |',
           '| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |']
    for i,scene in enumerate(SCENES):
        old,new,serial = [arm(all_rows,m,scene) for m in NAMES]
        require(controls[i]['scene']==scene and new['n']==2304,'Scene mismatch')
        ms=new['p50_ms']
        lines.append(f'| {LABELS[i]} | {ms:.3f} | {change(ms,controls[i]["p50_ms"])} | '
                     f'{change(ms,old["p50_ms"])} | {change(ms,serial["p50_ms"])} | {new["p99_ms"]:.3f} | '
                     f'{change(new["combined_us"],serial["combined_us"])} | '
                     f'{new["parallelUsed"]:,} / {new["submitted"]:,} |')
    lines.extend(['','原版仍是单独进程，测试用例与 Forge 的窗口安排不同。跨进程差异不能完全消除。'
                  '轮换主要改善上版与同版串行对照的公平性。','',CLOSE])
    return '\n'.join(lines)


if __name__ == '__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    action=ap.add_mutually_exclusive_group()
    action.add_argument('--check',action='store_true')
    action.add_argument('--data',type=Path,help='Print a standalone report from a fresh Alpha 14 results directory')
    args=ap.parse_args()
    if args.data:
        print(render(args.data,''))
        raise SystemExit(0)
    notes=ROOT/'docs/Phase2.md'
    text=notes.read_text(encoding='utf-8')
    require(text.count(OPEN)==text.count(CLOSE)==1 and text.index(OPEN)<text.index(CLOSE),'Missing markers')
    expected=text.split(OPEN)[0]+render(comp(14),'measurements/1.1.0-alpha.14/')+text.split(CLOSE)[1]
    if args.check:
        require(text==expected,'Rotated benchmark differs')
    else:
        notes.write_text(expected,encoding='utf-8')
