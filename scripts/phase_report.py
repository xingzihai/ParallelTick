#!/usr/bin/env python3
"""Rebuild the numerical section of the phase-one release notes from checked CSVs."""
import argparse
import csv
from pathlib import Path
from scale import ROOT, SCENES
from verify import require

LABELS = ('48 名村民，自主 AI','159 静止','159 小幅移动','479 小幅移动',
          '256 大幅重排','384 大幅重排','512 大幅重排')
BEGIN = '<!-- measurements -->'
END = '<!-- end measurements -->'


def read(path):
    with path.open(encoding='utf-8', newline='') as f:
        return list(csv.DictReader(f))


def change(x, y):
    v = 100 * (float(x) / float(y) - 1)
    return ('<0.05%' if abs(v) < .05 else f'{v:+.1f}%'.replace('-', '−'))


def render(version):
    d = ROOT / 'docs' / 'measurements' / f'1.1.0-alpha.{version}'
    rows = read(d / 'paired/summary.csv')
    v = read(d / 'vanilla/summary.csv')
    pairs = read(d / 'paired/pairs.csv')
    old, new = f'α{version-1}', f'α{version}'
    lines = [BEGIN, '', '## 七组游戏内对照', '',
        f'表内时间为每刻耗时中位数，单位为毫秒。变化率都以 {new} 默认配置为实验组，负值表示降低。'
        '原版使用单独的 Mojang 服务端进程。合计 CPU 指主线程和所有排序工作线程每刻消耗的 CPU 时间之和。', '']

    def line(*args):
        lines.append('| ' + ' | '.join(str(x) for x in args) + ' |')

    def header(*cols):
        line(*cols)
        line('---', *(['---:']*(len(cols)-1)))

    def wins(row, base):
        group = [p for p in pairs if p['scene'] == row['scene'] and p['baseline']==base['mode']]
        require(len(group)==6, 'Unpaired samples')
        return str(sum(float(p['p50'])<0 for p in group))+'/6'

    header('场景','原版',old,new+' 串行',new+' 默认','较原版','较 '+old,'较串行','CPU 较 '+old,'CPU 较串行')
    for i, name in enumerate(LABELS):
        a, b, c = rows[3*i:3*i+3]
        require(all(r['scene']==SCENES[i] for r in (a,b,c,v[i])), 'Reordered scene')
        require([r['mode'] for r in (a,b,c)]==[f'alpha{version-1}',f'alpha{version}','serial'],
                'Incorrect control')
        line(name, *(f"{float(r['p50_ms']):.3f}" for r in (v[i],a,c,b)),
             *(change(b['p50_ms'],r['p50_ms']) for r in (v[i],a,c)),
             *(change(b['combined_us'],r['combined_us']) for r in (a,c)))
    lines.extend(['','### 慢刻与窗口间波动','',
        '每个场景在同一个 Forge 世界内交替运行三种模式。胜出窗口指六对交替窗口中本版整刻中位耗时更低的次数。'
        '各窗口共享 JVM，不能视为独立实验。',''])
    header('场景','P95 毫秒','P99 毫秒','P99 较 '+old,'胜 '+old,'胜串行','采用 / 提交','本地前置')
    for i, name in enumerate(LABELS):
        a,b,c = rows[3*i:3*i+3]
        line(name, *(f'{float(b[k]):.3f}' for k in ('p95_ms','p99_ms')),
             change(b['p99_ms'],a['p99_ms']),wins(b,a),wins(b,c),
             f"{int(b['parallelUsed']):,} / {int(b['submitted']):,}",b['localLeads'])
    lines.extend(['','本地前置是调度器主动留在服务器线程计算的同伴数。零提交的场景不能将变化归因于多线程。','',
        '### 大幅重排的 CPU 成本','',
        '下表按本版串行与本版默认的差值计算。单位为每刻 CPU 微秒。比值为主线程节省除以后台投入，受测量波动影响，可以超过 100% 或小于零。',''])
    header('候选数','串行主线程','默认主线程','主线程节省','后台投入','节省 / 投入','上版迟到','本版迟到')
    for i in range(4,7):
        a,b,c = rows[3*i:3*i+3]
        direct, owner, worker = float(c['main_us']), float(b['main_us']), float(b['workers_us'])
        line(b['scene'][4:], *(f'{x:.1f}' for x in (direct, owner, direct-owner, worker)),
             f'{(direct-owner)*100/worker:.1f}%',a['late'],b['late'])
    lines.extend(['','七个场景按等刻数计入下列总量。进程 CPU 包含编译、垃圾回收等其他工作。',''])
    header('总量','较 '+old,'较串行')
    for metric,label in [('combined_us','主线程和排序线程 CPU'),('process_us','进程 CPU'),('allocated_B','主线程和排序线程分配量')]:
        a,b,c = [sum(float(x[metric])*int(x['n']) for x in rows[k::3]) for k in range(3)]
        line(label,change(b,a),change(b,c))
    lines.extend(['',END])
    return '\n'.join(lines)


if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('version',type=int,choices=(7,8,9))
    ap.add_argument('--check',action='store_true')
    args=ap.parse_args()
    path=ROOT / 'docs' / f'Alpha{args.version}.md'
    section=render(args.version)
    doc=path.read_text(encoding='utf-8')
    require(doc.count(BEGIN)==doc.count(END)==1 and doc.index(BEGIN)<doc.index(END),'Release notes markers')
    expected=doc.split(BEGIN)[0]+section+doc.split(END)[1]
    if args.check:
        require(expected==doc, 'Release notes differ from recomputed tables')
    else:
        path.write_text(expected,encoding='utf-8')
