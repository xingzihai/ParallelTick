#!/usr/bin/env python3
"""Reconstruct the campaign ledger without counting a shared Mojang control three times."""
import argparse
import csv
from scale import ROOT, SCENES
from phase_report import LABELS, change
from verify import require

NOTES=ROOT/'docs'/'Phase1.md'
VERSIONS=(7,8,9)
OPEN='<!-- campaign -->'
CLOSE='<!-- end campaign -->'


def table(file):
    with file.open(encoding='utf-8',newline='') as f:
        return list(csv.DictReader(f))


def comp(n):
    return ROOT/'docs'/'measurements'/f'1.1.0-alpha.{n}'


def samples(log):
    return sum(int(line.split(',')[5]) for line in log.read_text(encoding='utf-8').splitlines()
               if line.startswith('PTREPLAY,'))


def summary():
    vanilla=comp(7)/'vanilla'
    control=table(vanilla/'summary.csv')
    ticks=sum(int(r['n']) for r in control)
    calls=samples(vanilla/'vanilla.log')
    counts={}
    for n in VERSIONS:
        d=comp(n)
        for name in ('vanilla.log','summary.csv','windows.csv'):
            require((d/'vanilla'/name).read_bytes()==(vanilla/name).read_bytes(),'Expected shared control')
        counts[n]=table(d/'paired'/'summary.csv')
        ticks+=sum(int(r['n']) for r in counts[n])
        calls+=samples(d/'paired'/'paired.log')
    require((ticks,calls)==(59136,3280896),'Shared baseline or replay count inconsistent')
    rows=[OPEN,'',
          f'原版只计算一次。总计 {ticks:,} 个计时刻，含预热核对了 {calls:,} 份完整候选顺序。'
          '原版每场景 1,536 刻，各版同世界轮换三种排序模式，每场景每模式 768 刻。','',
          '### 相对原版与上一版的整刻变化','',
          '时间均为毫秒，统计量为整刻中位数。每个版本的百分比都相对于同次 Forge 进程重新测量的上一版排序实现。'
          '请勿直接将相邻两列的绝对值相除。最后一列使用独立原版进程作参考，包含加载器差异。','',
          '| 场景 | 原版 | α7 | 较 α6 | α8 | 较 α7 | α9 | 较 α8 | α9 较原版 |',
          '| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |']
    for i,label in enumerate(LABELS):
        base=control[i]['p50_ms']
        fields=[label,f'{float(base):.3f}']
        for n in VERSIONS:
            old,cur,serial=counts[n][3*i:3*i+3]
            require(cur['scene']==SCENES[i] and cur['mode']==f'alpha{n}' and
                    old['mode']==f'alpha{n-1}' and serial['mode']=='serial','Invalid arms')
            fields.extend([f"{float(cur['p50_ms']):.3f}",change(cur['p50_ms'],old['p50_ms'])])
        fields.append(change(cur['p50_ms'],base))
        rows.append('| '+' | '.join(fields)+' |')
    rows.extend(['','### 只比较默认配置和同版串行','',
                 '三版共用同一套实时排序策略，分别启动过三个 Forge 进程。下表列出重排组相对同版串行的中位耗时和主线程加排序线程 CPU 变化。'
                 '降幅为负，升幅为正。窗口波动和调度差异都会影响结果。','',
                 '| 候选数 | α7 耗时 | α7 CPU | α8 耗时 | α8 CPU | α9 耗时 | α9 CPU |',
                 '| ---: | ---: | ---: | ---: | ---: | ---: | ---: |'])
    for i in (4,5,6):
        fields=[SCENES[i][4:]]
        for n in VERSIONS:
            cur,serial=counts[n][3*i+1:3*i+3]
            fields.extend(change(cur[k],serial[k]) for k in ('p50_ms','combined_us'))
        rows.append('| '+' | '.join(fields)+' |')
    rows.extend(['',CLOSE])
    return '\n'.join(rows)


if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--check',action='store_true')
    args=ap.parse_args()
    doc=NOTES.read_text(encoding='utf-8')
    require(doc.count(OPEN)==doc.count(CLOSE)==1 and doc.index(OPEN)<doc.index(CLOSE),'Campaign markers missing')
    content=doc.split(OPEN)[0]+summary()+doc.split(CLOSE)[1]
    if args.check:
        require(doc==content,'Campaign report out of date')
    else:
        NOTES.write_text(content,encoding='utf-8')
