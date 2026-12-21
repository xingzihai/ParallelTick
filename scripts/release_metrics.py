#!/usr/bin/env python3
"""Rebuild the shipping report from measured windows, without rerunning Minecraft."""
from pathlib import Path
import csv
import argparse

from balanced import arm, LABELS, SCENES
from paired import parse, require
from scale import ROOT
from sense_report import section
from roaming import read as read_roaming
from verify import stats

FOLDER = ROOT/'docs/measurements/1.1.0'
OPEN, CLOSE = '<!-- release metrics -->','<!-- end release metrics -->'


def table(path):
    with path.open(newline='') as f:
        return list(csv.DictReader(f))


def windows(folder):
    records = []
    for index,name in enumerate(('paired','r1','r2')):
        v,rows=parse((folder/name/'paired.log').read_text(),index)
        require(v==18 and len(rows)==126,'Wrong release')
        records.extend(rows)
    return records


def allocations(folder):
    records=windows(folder)
    out=[]
    for label,key in zip(('七场景合计',*LABELS),(None,*SCENES),strict=True):
        out.append([label]+[arm(records,mode,key)['allocated_B'] for mode in ('alpha17','serial','release')])
    return out


def churn(path):
    rows=path.read_text().splitlines()
    before,after=map(stats,rows[2:4])
    counters=['submitted','invalid','late','parallelUsed','policyProbe','policyBackoff','policySkip']
    result=[int(after[k])-int(before[k]) for k in counters]
    require(result[0]==sum(result[1:4]),'Unexpected adoption or abandonment during mutation replay')
    return result


def render(folder):
    lines=[OPEN,'','## 跨区块自由移动','',
           '80 名村民在跨两个区块的石台上活动。保留重力、普通移动速度、原版 AI 和感知周期。每个窗口前后逐一检查存活、位置范围和年龄。'
           '每组 6 个窗口，每个窗口 160 刻。移动列统计水平位移至少一格的次数，跨区块列统计窗口两端位于不同区块的次数。每个实体每窗只记一次，无法捕捉中途折返。','',
           '| 组别 | 均值 ms | 中位 ms | P99 ms | 主线程与排序线程 CPU μs | 移动 | 跨区块 | 后台采用 |',
           '| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |']
    mobile=table(folder/'roaming/summary.csv')
    for name,r in zip(('官方原版','Alpha 17','1.1.0 串行','1.1.0 默认'),mobile,strict=True):
        lines.append(f'| {name} | {float(r["mean_ms"]):.3f} | {float(r["median_ms"]):.3f} | {float(r["p99_ms"]):.3f} | '
                     f'{float(r["cpu_us"]):.1f} | {r["moved"]} | {r["crossed"]} | {r["parallel_used"]} |')
    _,soak=read_roaming(folder/'profile/continuous.log',False,True)
    moved=sum(r['moved'] for r in soak)
    crossed=sum(r['crossed'] for r in soak)
    times=sorted(t for r in soak for t in r['ns'])
    require(len(times)==12000,'Short endurance trial')
    lines+=['','四组共核验 307,200 个实体刻。原版采用单独进程，Forge 三组在同一个世界中轮换。不同窗口的村民自由活动轨迹不同。'
            '这里的对照估计实际负载的波动范围，没有把各组当作完全相同的路线。','',
            '### 连续运行与服务端主线程采样','',
            f'同一服务器会话连续运行，75 个窗口共记录 12,000 刻，逐一核对 960,000 个实体刻。'
            f'窗口两端的移动计数为 {moved:,}，跨区块计数为 {crossed:,}。'
            f'开启采样时整刻均值 {sum(times)/len(times)/1e6:.3f} 毫秒，P99 为 {times[11879]/1e6:.3f} 毫秒。'
            f'超过 50 毫秒的游戏刻有 {sum(t>50_000_000 for t in times)} 个，最慢一刻 {times[-1]/1e6:.3f} 毫秒。'
            f'计时窗口采用 {sum(r["used"] for r in soak)} 份后台排序结果。'
            '该轮独立运行，未加入常规速度对比。','',
            '另开 JVM 对移动村民进行 JFR 采样。仅统计包含 GameTestServer.tickServer 的服务端主线程执行样本。'
            '统计覆盖本版默认模式和预热，单条栈可命中多项。调用栈占比不能直接相加或换算为毫秒。','',
            '| 方法 | 样本数 | 占比 |','| --- | ---: | ---: |']
    profile=table(folder/'profile/roaming.csv')
    counts={r['method']:int(r['inclusive_samples']) for r in profile}
    total=counts['GameTestServer.tickServer']
    require(total>100 and counts['Brain.tick']>0 and counts['TickSeries$Replay.step']==0 and
            all(int(r['total'])==total and 0<=int(r['inclusive_samples'])<=total for r in profile),'Bad AI profile')
    for name in ('GameTestServer.tickServer','ServerLevel.tickNonPassenger','LivingEntity.tick','LivingEntity.aiStep',
                 'Brain.tick','Sensor.tick','PathNavigation.tick','PathFinder.findPath','Entity.move',
                 'NearestLivingEntitySensor.doTick','LiveSort.apply'):
        lines.append(f'| `{name}` | {counts[name]:,} | {counts[name]/total:.1%} |')
    lines+=['','## 同刻突变与后台调度','',
            '用同一份固定种子轨迹核对村民、猪灵和猪灵蛮兵的感知记忆。每次都独立调用一次原版空间查询和稳定排序，再逐项比较对象身份及顺序。'
            '这项高频突变检查含额外的参照计算，不计入整刻速度。上版数据来自 Alpha 17 的已归档试验。','',
            '| 版本 | 派发 | 已完成但失效 | 未及时返回 | 采用 | 试派批次 | 退避次数 | 跳过组次 |',
            '| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |']
    old=folder.parent/'1.1.0-alpha.17/sense-audit.log'
    now=folder/'sense-audit.log'
    require(now.read_text().splitlines()[4]==old.read_text().splitlines()[4],'Different mutation coverage')
    for name,path in (('Alpha 17',old),('1.1.0',now)):
        lines.append(f'| {name} | '+' | '.join(map(str,churn(path)))+' |')
    lines+=['','同样的 4,096 次查询，共核对 650,412 个对象。失效和晚到的比例受调度影响。晚到只表示在使用点没有可用结果。'
            '1.1.0 只有在一批至少八个任务、没有采纳完整排序、至少半数返回排列未通过复核时，才会立即暂停该组。','',
            '## 每个完整游戏刻的分配量','',
            '单位为 KiB，合计主线程和排序线程，包括测试代码。按三轮的全部计时刻计算，不能外推为堆大小或内存峰值。','',
            '| 场景 | Alpha 17 | 1.1.0 串行 | 1.1.0 默认 | 默认较上版 |','| --- | ---: | ---: | ---: | ---: |']
    for name,a,b,c in allocations(folder):
        lines.append(f'| {name} | {a/1024:.1f} | {b/1024:.1f} | {c/1024:.1f} | {c/a-1:+.1%} |')
    lines+=['']+section(folder)+['## 自主猪灵与猪灵蛮兵','',
           '同一区块的 40 只猪灵、40 只猪灵蛮兵和 80 个盔甲架。保留原版 AI，移动速度设为零。每组 800 刻。'
           '表内对照在同一个 Forge 测试进程中使用原有查询和排序路径。','',
           '| 组别 | 均值 ms | 中位 ms | P99 ms | 后台采用 / 提交 |','| --- | ---: | ---: | ---: | ---: |']
    for label,row in zip(('Forge 内原有路径','Alpha 17','1.1.0 默认','1.1.0 串行'),table(folder/'piglins/summary.csv'),strict=True):
        lines.append(f'| {label} | {float(row["mean_ms"]):.3f} | {float(row["p50_ms"]):.3f} | {float(row["p99_ms"]):.3f} | {row["used"]} / {row["submitted"]} |')
    lines+=['','## 工作线程成本','',
            '单独用 13,824 个计时刻轮换 0、1、2、4、6 和 8 个后台排序线程的上限。每档每种规模 768 刻。'
            '按整刻均值选择该轮最快档，并与同一试验中的本版零线程档比较。CPU 仅合计主线程与排序线程。','',
            '| 大幅重排候选数 | 本轮最快上限 | 吞吐变化 | CPU 变化 | 8 线程吞吐变化 | 8 线程 CPU 变化 |',
            '| ---: | ---: | ---: | ---: | ---: | ---: |']
    workers=table(folder/'workers/summary.csv')
    for n in (256,384,512):
        group=[r for r in workers if r['scene']==f'turn{n}']
        best=min(group,key=lambda r:float(r['mean_ms']))
        changes=[float(r[k])-1 for r in (best,group[-1]) for k in ('speed','cpu_ratio')]
        lines.append(f'| {n} | {best["limit"]} | '+' | '.join(f'{change:+.1%}' for change in changes)+' |')
    return '\n'.join(lines+['',CLOSE])


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check',action='store_true')
    args=parser.parse_args()
    path=ROOT/'docs/Release-1.1.0.md'
    text=path.read_text()
    require(text.count(OPEN)==text.count(CLOSE)==1,'Release markers')
    generated=text.split(OPEN)[0]+render(FOLDER)+text.split(CLOSE)[1]
    if args.check:
        require(text==generated,'Stale release measurements')
    else:
        path.write_text(generated)
