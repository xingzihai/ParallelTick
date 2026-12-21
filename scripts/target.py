#!/usr/bin/env python3
"""Time budget toward 7x on fixed scenes. Never mix in the separate density ladder."""
import argparse
from paired import generation, current_arm
import csv
from fractions import Fraction
from pathlib import Path
import re
from balanced import LABELS, SCENES, ROOT, arms, parse, require
from scale_report import read_run
from density import SIZES, parse as density_parse

OPEN,CLOSE='<!-- target -->','<!-- end target -->'


def measurements(folder):
    version=generation(folder.name)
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
    version=generation(folder.name)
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


def density_groups(folder):
    with (folder/'density/summary.csv').open(newline='') as f:
        rows=list(csv.DictReader(f))
    if folder.name=='1.1.0-alpha.16':
        return rows
    # Each arm occupies each measured window position once across the two JVMs.
    windows=density_parse((folder/'density/paired.log').read_text(),False)
    windows+=density_parse((folder/'reverse/paired.log').read_text(),False,True)
    for row in rows:
        if row['mode']=='vanilla':
            continue
        subset=[w for w in windows if w['mode']==row['mode'] and w['count']==int(row['count'])]
        times=sorted(t for w in subset for t in w['times'])
        n=len(times)
        require(n==576,'Incomplete density crossover')
        row.update(n=str(n),total_ns=sum(times),mean_ms=sum(times)/n/1e6,
                   p99_ms=times[(99*n-1)//100]/1e6,
                   main_us=sum(w['main'] for w in subset)/n/1000)
    return rows


def ladder(folder):
    version=generation(folder.name)
    rows=density_groups(folder)
    with (folder/'density-single/summary.csv').open(newline='') as f:
        single=list(csv.DictReader(f))
    require(len(rows)==3*len(SIZES) and len(single)==len(SIZES),'Missing density groups')
    schedule=('每档每组 288 个计时刻，保留慢刻。两组官方原版分别采用单逻辑 CPU 绑定和正常调度。'
              'α15 和 α16 在同一 Forge 实例交替执行。' if version==16 else
              '两组官方原版每档各 288 刻。Forge 在两个独立进程中交替运行两版，第二次反转每个位置的版本。'
              '每版每档合计 576 个计时刻，保留所有慢刻。两张表均报告每刻算术均值。')
    lines=['## 同区块盔甲架压力测试','',
           '该专项不计入上面的七场景总分。每个实体都是普通、无重力、非标记的原版盔甲架。'
           '每层最多 16 × 16 个，全部位于同一 16³ 区段。场景中没有矿车或玩家。'
           '游戏自行执行实体 Tick，每个计时窗口前后核对所有实体的位置、存活与年龄。'
           +schedule+'该场景没有后台排序任务。','',
           f'| 实体 | 单路原版 ms | 常规原版 ms | α{version-1} ms | α{version} ms | 对单路 | 对常规 | 对 α{version-1} | α{version} P99 ms | α{version} 主线程 CPU ms |',
           '| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |']
    for i,count in enumerate(SIZES):
        a,b,c=rows[3*i:3*i+3]
        require([r['mode'] for r in (a,b,c)]==['vanilla',f'alpha{version-1}',current_arm(version)] and
                all(int(r['count'])==count for r in (a,b,c)) and a['n']=='288' and b['n']==c['n']==('288' if version==16 else '576'), 'Mismatched density rows')
        m=single[i]
        require(m['mode']=='vanilla' and int(m['count'])==count and m['n']=='288','Wrong pinned density row')
        times=' | '.join(f'{float(r["mean_ms"]):.3f}' for r in (m,a,b,c))
        base,old,new=(Fraction(int(r['total_ns']),int(r['n'])) for r in (a,b,c))
        pinned=Fraction(int(m['total_ns']),int(m['n']))
        lines.append(f'| {count:,} | {times} | {float(pinned/new):.2f}× | {float(base/new):.2f}× | {float(old/new):.2f}× | '
                     f'{float(c["p99_ms"]):.3f} | {float(c["main_us"])/1000:.3f} |')
    if version>=17:
        lines.extend(['','### 各进程单独记录','',
                      '第一轮密度测试出现回退后，增加了反向复测。A 指上版，B 指本版。每组顺序连续重复三次。','',
                      '| 实体 | ABBA 上版 ms | ABBA 本版 ms | BAAB 上版 ms | BAAB 本版 ms | 合并耗时变化 |',
                      '| ---: | ---: | ---: | ---: | ---: | ---: |'])
        groups={}
        for name in ('density','reverse'):
            with (folder/name/'summary.csv').open(newline='') as f:
                for r in csv.DictReader(f):
                    groups[name,int(r['count']),r['mode']]=int(r['total_ns'])
        for n in SIZES:
            values=[groups[name,n,m] for name in ('density','reverse') for m in (f'alpha{version-1}',current_arm(version))]
            delta=100*((values[1]+values[3])/(values[0]+values[2])-1)
            lines.append(f'| {n:,} | '+' | '.join(f'{ns/288e6:.3f}' for ns in values)+f' | {delta:+.1f}% |')
    return lines+['',CLOSE]


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('folder',type=Path)
    action=parser.add_mutually_exclusive_group()
    action.add_argument('--check',action='store_true')
    action.add_argument('--update',action='store_true')
    args=parser.parse_args()
    require(args.folder.name in ('1.1.0-alpha.16','1.1.0-alpha.17','1.1.0'),'Unsupported performance archive')
    section='\n'.join(goal(args.folder)+ladder(args.folder))
    if args.folder.name=='1.1.0':
        section=section.replace('α18','1.1.0').replace('第一轮密度测试出现回退后，增加了反向复测。','按预定计划进行两次位置互换。')
    if args.check or args.update:
        notes=ROOT/'docs'/('Release-1.1.0.md' if args.folder.name=='1.1.0' else 'Alpha'+args.folder.name.rsplit('.',1)[1]+'.md')
        doc=notes.read_text()
        require(doc.count(OPEN)==doc.count(CLOSE)==1 and doc.index(OPEN)<doc.index(CLOSE),'Report markers')
        updated=doc.split(OPEN)[0]+section+doc.split(CLOSE)[1]
        if args.check:
            require(doc==updated,'Goal report mismatch')
        else:
            notes.write_text(updated)
    else:
        print(section)
