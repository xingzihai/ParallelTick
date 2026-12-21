#!/usr/bin/env python3
"""Time budget toward 7x on fixed scenes. Never mix in the separate density ladder."""
import argparse
import csv
from fractions import Fraction
from pathlib import Path
import re
from balanced import LABELS, SCENES, ROOT, arms, parse, require
from scale_report import read_run
from density import SIZES

OPEN,CLOSE='<!-- target -->','<!-- end target -->'


def measurements(folder):
    version=int(folder.name.rsplit('.',1)[1])
    previous,current,serial=arms(version)
    rows=[]
    for i,dirname in enumerate(('paired','r1','r2')):
        v,trial=parse((folder/dirname/'paired.log').read_text(),i)
        require(v==version,'Wrong arm')
        rows.extend(trial)
    for directory in ('vanilla','single'):
        log,base=read_run(folder/directory,'vanilla')
        masks=re.findall(r'^PTSCALE,affinity,(\d+)$',log,flags=re.M)
        require(len(masks)==int(directory=='single'),'Wrong CPU affinity control')
        for row in base:
            row['mode']=directory
            rows.append(row)

    def ms(mode,scene=None,field='ticks'):
        subset=[r for r in rows if r['mode']==mode and (not scene or r['scene']==scene)]
        n=sum(len(r['ticks']) for r in subset)
        require(n==(1536 if mode in ('vanilla','single') else 2304)*(1 if scene else len(SCENES)),
                'Incomplete measurement')
        total=sum(sum(r.get(field,())) for r in subset)
        return Fraction(total,1_000_000*n)

    return ms


def goal(folder):
    version=int(folder.name.rsplit('.',1)[1])
    previous,current,serial=arms(version)
    ms=measurements(folder)
    lines=[OPEN,'','## 七倍目标的进度','',
           '每列均为完整游戏刻耗时的算术平均值，单位为毫秒。分别运行官方原版的正常调度和单逻辑 CPU 绑定。'
           '两次原版各计 10,752 刻，每次单独启动 JVM。Forge 三组各计 16,128 刻。'
           '总计行用相同权重计算七个场景的平均耗时，再用对照耗时除以本版耗时，不平均各行的倍率。','',
           f'| 场景 | 原版单路 | 原版常规 | α{version-1} | 本版串行 | α{version} | 对单路 | 对常规 |',
           '| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |']
    for scene,label in zip([*SCENES,None],[*LABELS,'**七场景合计**']):
        a,b,c,d,e=(ms(mode,scene) for mode in ('single','vanilla',previous,serial,current))
        numbers=' | '.join(f'{float(x):.3f}' for x in (a,b,c,d,e))
        lines.append(f'| {label} | {numbers} | {float(a/e):.3f}× | {float(b/e):.3f}× |')
    target=ms('single')/7
    live=ms(current)
    step=ms(current,field='steps')
    verdict='达到' if live<=target else '未达到'
    lines.extend(['',f'本次实测{verdict}单路原版七倍。以单路原版为基准，七倍所需平均每刻耗时为 '
                  f'**{float(target):.3f} 毫秒**。本版实测 {float(live):.3f} 毫秒，'
                  f'相当于该预算的 {float(live/target):.2f} 倍。','',
                  f'按七场景摊算，主动感知重放段占 {float(step):.3f} 毫秒，整刻其余部分约 '
                  f'{float(live-step):.3f} 毫秒。该分段包含位置调整、感知和核验，自主 AI 组没有人工重放段。'
                  '这项拆分仅用于定位开销。绑定会同时影响垃圾回收、编译和服务器辅助线程。'
                  '云主机的单逻辑 CPU 和老至强的单个物理核不能直接等同。',''])
    return lines


def ladder(folder):
    data=folder/'density/summary.csv'
    with data.open(newline='') as f:
        rows=list(csv.DictReader(f))
    with (folder/'density-single/summary.csv').open(newline='') as f:
        single=list(csv.DictReader(f))
    require(len(rows)==3*len(SIZES) and len(single)==len(SIZES),'Missing density groups')
    lines=['## 同区块盔甲架压力测试','',
           '该专项不计入上面的七场景总分。每个实体都是普通、无重力、非标记的原版盔甲架。'
           '每层最多 16 × 16 个，全部位于同一 16³ 区段。场景中没有矿车或玩家。'
           '游戏自行执行实体 Tick，每个计时窗口前后核对所有实体的位置、存活与年龄。'
           '每档每组 288 个计时刻，保留慢刻。两组官方原版分别采用单逻辑 CPU 绑定和正常调度。'
           'α15 和 α16 在同一 Forge 实例交替执行。该场景没有后台排序任务。','',
           '| 实体 | 单路原版 ms | 常规原版 ms | α15 ms | α16 ms | 对单路 | 对常规 | 对 α15 | α16 P99 ms | α16 主线程 CPU ms |',
           '| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |']
    for i,count in enumerate(SIZES):
        a,b,c=rows[3*i:3*i+3]
        require([r['mode'] for r in (a,b,c)]==['vanilla','alpha15','alpha16'] and
                all(int(r['count'])==count and r['n']=='288' for r in (a,b,c)), 'Mismatched density rows')
        m=single[i]
        require(m['mode']=='vanilla' and int(m['count'])==count and m['n']=='288','Wrong pinned density row')
        times=' | '.join(f'{float(r["mean_ms"]):.3f}' for r in (m,a,b,c))
        base,old,new=(int(r['total_ns']) for r in (a,b,c))
        pinned=int(m['total_ns'])
        lines.append(f'| {count:,} | {times} | {pinned/new:.2f}× | {base/new:.2f}× | {old/new:.2f}× | '
                     f'{float(c["p99_ms"]):.3f} | {float(c["main_us"])/1000:.3f} |')
    return lines+['',CLOSE]


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('folder',type=Path)
    action=parser.add_mutually_exclusive_group()
    action.add_argument('--check',action='store_true')
    action.add_argument('--update',action='store_true')
    args=parser.parse_args()
    require(args.folder.name=='1.1.0-alpha.16','Expected Alpha 16')
    section='\n'.join(goal(args.folder)+ladder(args.folder))
    if args.check or args.update:
        notes=ROOT/'docs/Alpha16.md'
        doc=notes.read_text()
        require(doc.count(OPEN)==doc.count(CLOSE)==1 and doc.index(OPEN)<doc.index(CLOSE),'Report markers')
        updated=doc.split(OPEN)[0]+section+doc.split(CLOSE)[1]
        if args.check:
            require(doc==updated,'Goal report mismatch')
        else:
            notes.write_text(updated)
    else:
        print(section)
