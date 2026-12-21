#!/usr/bin/env python3
"""Keep both Alpha 14 runs, including pauses, and check the complete per-scene ledger."""
import argparse
import json
import re
from phase_two import comp, raw_ns, change, table, SCENES, LABELS, samples, require, ROOT

START = '<!-- repeat -->'
END = '<!-- end repeat -->'
ARMS = ('alpha13','alpha14','serial')


def maxima(path):
    peak = {m: (0,'') for m in ARMS}
    for row in path.read_text().splitlines():
        if row.startswith('PTCOST,'):
            _, scene, _, mode, *_ = row.split(',')
        if row.startswith('PTNS,'):
            peak[mode] = max(peak[mode], (max(json.loads(row[5:])),scene))
    return peak


def clients():
    lines=[]
    for n in range(10,15):
        folder=comp(n)/'checks'
        def record(file):
            hits=re.findall(r'^PTCLIENT dense=279 checks=6144 adopted=(\d+) contributors=(\d+) faults=0$',
                            (folder/file).read_text(),re.M)
            require(len(hits)==1,'Missing integrated validation')
            return tuple(map(int,hits[0]))
        used,workers=record('client.txt')
        off,_=record('client-off.txt')
        lines.append(f'| α{n} | [{used:,}](measurements/1.1.0-alpha.{n}/checks/client.txt) | {workers} | '
                     f'[{off}](measurements/1.1.0-alpha.{n}/checks/client-off.txt) | '
                     f'[服务端与成品](measurements/1.1.0-alpha.{n}/checks) |')
    return '\n'.join(lines)


def render():
    d = comp(14)
    base = raw_ns(d/'vanilla/vanilla.log',['vanilla'],1536)['vanilla']
    history = []
    out = [START,'','## Alpha 14 独立复测','',
           '首轮有明显慢刻。为检查回退能否重复，使用同一份代码和相同脚本重启 Forge，'
           '不删除任何极端样本。两个进程各 16,128 个计时刻，各自重测 Alpha 13。'
           '原版沿用前述独立对照。首轮已计入阶段主表，第二轮另列。','',
           '| 场次 | α13 均值 ms | α14 均值 ms | α14 串行 ms | 较原版 | 较 α13 | 较串行 | 合计 CPU 较串行 | α14 最长单刻 ms |',
           '| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |']
    for label,folder in [('首轮','paired'),('复测','repeat')]:
        data=d/folder
        log=data/'paired.log'
        elapsed=raw_ns(log,ARMS,768)
        peak=maxima(log)
        rows=table(data/'summary.csv')
        require(len(rows)==21 and samples(log)==921600, 'Bad repeat sample count')
        cpu={m: sum(float(r['combined_us']) for r in rows if r['mode']==m) for m in ARMS}
        history.append((elapsed,cpu,rows))
        worst,scene=peak['alpha14']
        old,now,serial=[elapsed[m] for m in ARMS]
        out.append(f'| [{label}](measurements/1.1.0-alpha.14/{folder}) | {old:.3f} | {now:.3f} | {serial:.3f} | '
                   f'{change(now,base)} | {change(now,old)} | {change(now,serial)} | {change(cpu["alpha14"],cpu["serial"])} | '
                   f'{worst/1e6:.2f}（{LABELS[SCENES.index(scene)]}） |')
    old,now,serial=[sum(x[0][m] for x in history)/2 for m in ARMS]
    out.extend(['',f'两次等权平均每刻 {now:.3f} 毫秒，较原版 {change(now,base)}（{base/now:.3f}×），'
                f'较 Alpha 13 {change(now,old)}，较本版串行 {change(now,serial)}。'
                '合并均值使用相同数量的逐刻记录。分场景按两次各自的中位数比较。','',
                '| 场景 | 首轮较 α13 | 复测较 α13 | 首轮较串行 | 复测较串行 | 复测中位 ms | 复测 P99 ms |',
                '| --- | ---: | ---: | ---: | ---: | ---: | ---: |'])
    for i,label in enumerate(LABELS):
        a,b,c=history[0][2][3*i:3*i+3]
        x,y,z=history[1][2][3*i:3*i+3]
        require([r['mode'] for r in (a,b,c,x,y,z)]==list(ARMS)*2,'Repeat mode order')
        def diff(q,r):
            return change(q['p50_ms'],r['p50_ms'])
        out.append(f'| {label} | {diff(b,a)} | {diff(y,x)} | {diff(b,c)} | {diff(y,z)} | '
                   f'{float(y["p50_ms"]):.3f} | {float(y["p99_ms"]):.3f} |')
    return '\n'.join(out+['',END])


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check',action='store_true')
    args=parser.parse_args()
    file=ROOT/'docs/Phase2.md'
    text=file.read_text()
    require(text.count(START)==text.count(END)==1 and text.index(START)<text.index(END),'Markers')
    result=text.split(START)[0]+render()+text.split(END)[1]
    require(clients() in text,'Integrated client table mismatch')
    if args.check:
        require(text==result,'Independent rerun mismatch')
    else:
        file.write_text(result)
