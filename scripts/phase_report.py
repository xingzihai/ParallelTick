#!/usr/bin/env python3
"""Rebuild the numerical section of the release notes from checked CSVs."""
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


def specialized(d, version):
    lines = ['## 包围盒筛选实验', '',
             '每批经过时间的中位数，单位为微秒。每种配置有 240 批。'
             '直接遍历是顺序相交计算。旧双线程来自 Alpha 7 测试代码，新双线程是 Alpha 8 引入的按位筛选。'
             '计时不含访问真实世界，后台组包含数值拷贝、提交、等待所有结果、输入复核和位集合还原。正式游戏命令不会等待。','',
             '| 实体数 | 查询数 | 分布 | 直接遍历 | 旧双线程 | 新双线程 | 较直接遍历 | 较旧双线程 | 新双线程 P99 |',
             '| ---: | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: |']

    def micros(v):
        return f'{float(v):,.2f}'

    def append(key, rows):
        a, b, c = [r['p50_us'] for r in rows]
        tail = rows[-1]['p99_us']
        fields = [*key, micros(a), micros(b), micros(c), change(c, a), change(c, b), micros(tail)]
        lines.append('| '+' | '.join(fields)+' |')

    boxes = read(d / 'overlap/summary.csv')
    require(len(boxes)==18, 'AABB arm missing')
    for i in range(0,18,3):
        row = boxes[i]
        name = '重叠' if row['overlap']=='true' else '分散'
        append((row['bodies'], row['queries'], name), boxes[i:i+3])
    if version >= 9:
        routes = read(d / 'routes/summary.csv')
        require(len(routes)==18, 'Route arm missing')
        lines.extend(['','## 平地寻路实验', '',
                      '每批经过时间的中位数，单位为微秒。三种方式使用同一套受限的平面算法，各记录 120 批。'
                      '前台串行包括地图复制与求解。后台组额外包含调度、等待、地图复查及结果核对。'
                      '这个对照只能测量该模型的并行成本，不能用来推断原版导航或服务器的加速比。','',
                      '| 地图 | 目标数 | 绕行 | 前台串行 | 一个后台线程 | 两个后台线程 | 双线程较串行 | 双线程较单后台 | 双线程 P99 |',
                      '| --- | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: |'])
        for i in range(0,18,3):
            row=routes[i]
            side=row['side']
            name='有' if row['detour']=='true' else '无'
            append((side+'×'+side, row['queries'], name),routes[i:i+3])
    if version >= 12:
        index = read(d/'index/summary.csv')
        require(len(index)==18,'Index controls missing')
        lines.extend(['','## 增量空间索引', '',
            '本表由独立批次测量。每项为整批耗时中位数，单位微秒。上表的基础包围盒实验保留了无索引入口。'
            '本表在相同输入上对照顺序遍历、Alpha 11 的完整双线程计算分支和 Alpha 12 引入的索引分支。'
            '包含数值准备、后台交接与收取，不含游戏世界采集。移动比例高时可能因重算与维护索引更慢。','',
            '| 场景 | 实体 × 查询 | 移动数 | 串行 | 完整双线程 | 增量双线程 | 较完整双线程 | 增量 P99 |',
            '| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |'])
        labels = dict(survey='命令规模',static='静止',sparse='少量移动',busy='频繁移动',all='全部移动',dense='密集重叠')
        for i in range(0,len(index),3):
            a,b,c=index[i:i+3]
            require([r['mode'] for r in (a,b,c)]==['direct','alpha11','alpha12'],'Index benchmark arms')
            fields = [labels[c['scene']], c['bodies']+' × '+c['queries'], c['moved'],
                      *(micros(r['p50_us']) for r in (a,b,c)), change(c['p50_us'],b['p50_us']), micros(c['p99_us'])]
            lines.append('| '+' | '.join(fields)+' |')
    if version >= 13:
        terrain = read(d/'terrain/summary.csv')
        require(len(terrain)==8,'Terrain controls missing')
        lines.extend(['','## 地形复验', '',
            '模拟实验按每份地图的平均纳秒比较，合计包含初次采集和使用前复验。'
            '完整重建与版本复验都检查相同的地形依赖。后者在发现首个不同状态时可以立即拒绝。','',
            '| 地形 | 复验读数 | 完整重建合计 | 版本合计 | 合计变化 | 版本复验 | 复验分配字节 |',
            '| --- | ---: | ---: | ---: | ---: | ---: | ---: |'])
        labels = dict(STABLE='稳定', SAME_MASK='格子通行性不变', SHORTCUT='出现新捷径', LAST='最后一格变化')
        for i in range(0,8,2):
            a,b=terrain[i:i+2]
            require([a['mode'],b['mode']]==['rebuild','reuse'],'Terrain benchmark arms')
            fields = [labels[b['case']],b['reads_each'],a['total_mean_ns'],b['total_mean_ns'],
                      change(b['total_mean_ns'],a['total_mean_ns']),b['verify_mean_ns'],b['verify_mean_bytes']]
            lines.append('| '+' | '.join(fields)+' |')
        import re
        rows = (d/'checks/qa.txt').read_text().splitlines()
        sample = next(r for r in rows if r.startswith('PT_TERRAIN_COST pairs=32 '))
        arrays = re.findall(r'\[([\d, ]+)\]',sample)
        times = [sorted(map(int,x.split(','))) for x in arrays]
        require(len(times)==2 and all(len(t)==32 and min(t)>0 for t in times),'Incomplete in-game verification')
        full,used = (t[15] for t in times)
        lines.extend(['',f'默认配置的 Forge GameTest 在同一块稳定地形上交替测量 32 对复验。'
                      f'按第 16 个有序样本计算，完整重建为 {full/1000:.2f} 微秒，复用前核验为 {used/1000:.2f} 微秒，'
                      f'变化 {change(used,full)}。仅计复验，未测生物寻路或整刻。'])
    return lines+['']


def natural_and_sweep(d,version):
    import json
    rows = read(d/'piglins/summary.csv')
    require([r['mode'] for r in rows]==['original',f'alpha{version-1}',f'alpha{version}','serial'], 'Piglin controls')
    lines = ['## 猪灵自主 AI', '',
             '同一区块的 40 只猪灵和 40 只猪灵蛮兵保留原版 AI 调度，移动速度设为零。'
             '80 个盔甲架每五刻变更一次位置。每个观察者有 159 个候选。'
             '四种模式共用一个 Forge 世界，每种各 800 个计时刻，分成四窗。'
             '原版排序组在同一个注入点直接调用原版比较器。每窗前 60 刻逐项核对结果，计时阶段关闭额外对照。'
             '连同预跑共核对 4,800 次。', '',
             '| 路径 | 均值 ms | 中位 ms | P99 ms | 主线程 CPU μs | 感知 | 采用优化 | 后台采用 / 提交 |',
             '| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |']
    for name,r in zip(('原版排序',f'Alpha {version-1}',f'Alpha {version}',f'Alpha {version} 串行'),rows):
        lines.append(f'| {name} | {float(r["mean_ms"]):.3f} | {float(r["p50_ms"]):.3f} | {float(r["p99_ms"]):.3f} | '
                     f'{float(r["main_us"]):.1f} | {r["calls"]} | {r["applied"]} | {r["used"]} / {r["submitted"]} |')
    import statistics
    groups = ('sweep','sweep2','sweep3')
    hosts = [json.loads((d/folder/'host.json').read_text()) for folder in groups]
    require(hosts[0]==hosts[1]==hosts[2], 'Different CPU configurations')
    env = hosts[0]
    rows = [r for folder in groups for r in read(d/folder/'samples.csv')]
    lines.extend(['','## 绑核排序实验','',
                  f'系统报告 {env["model"]}，JVM 为 {env["java"]}。以下核数均为获准使用的逻辑 CPU 数。'
                  '每批用 384 份独立的 512 候选距离表，分别测试小幅移动和方向翻转。'
                  '每种配置用三个 JVM 分别计 16 批，合并 48 批。'
                  '均值加速比按同掩码、同版串行总耗时除以分片总耗时计算。中位加速比是两个中位数之比。'
                  'CPU 增量以同版串行为分母。单路复跑仍为串行。每批包含任务交接和等待，计时后核对所有下标。'
                  '没有世界查询、实体写入或后台结果到期。游戏中主线程不会等待。','',
                  f'| 情形 | 逻辑 CPU | α{version-1} 串行均值 ms | α{version} 串行均值 ms | α{version} 分片均值 ms | 均值加速比 | 中位加速比 | α{version} 合计 CPU 增量 |',
                  '| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |'])
    for scene,label in (('drift','小幅移动'),('turn','方向翻转')):
        for n in sorted({int(r['cpus']) for r in rows}):
            def metrics(mode):
                data = [r for r in rows if r['scene']==scene and int(r['cpus'])==n and r['mode']==mode]
                require(len(data)==48, 'Incomplete repeated CPU sweep')
                times = [int(r['elapsed_ns'])/1e6 for r in data]
                return (statistics.mean(times),statistics.median(times),
                        sum(int(r['main_ns'])+int(r['workers_ns']) for r in data))
            old,serial,pool = map(metrics,(f'a{version-1}serial',f'a{version}serial',f'a{version}pool'))
            lines.append(f'| {label} | {n} | {old[0]:.3f} | {serial[0]:.3f} | {pool[0]:.3f} | '
                         f'{serial[0]/pool[0]:.2f}× | {serial[1]/pool[1]:.2f}× | {change(pool[2],serial[2])} |')
    return lines+['']


def profile_table(d,version):
    probe = 'NearestLivingEntitySensor.doTick+LivingEntity.isAlive+SynchedEntityData.get'
    keys = ('ArmorStand.pushEntities','ClassInstanceMultiMap.iterator','EntitySection.getEntities',
            'SynchedEntityData.get','NearestLivingEntitySensor.doTick',probe,'Brain.tick','LiveSort.apply')
    def histogram(version):
        rows = read(d/f'profile/alpha{version}.csv')
        total = int(rows[0]['total'])
        counts = {row['method']:int(row['inclusive_samples']) for row in rows}
        require(len(counts)==len(rows) and total==counts['GameTestServer.tickServer'] and total>=100
                and all(int(row['total'])==total and 0<=int(row['inclusive_samples'])<=total for row in rows)
                and counts[probe]<=min(counts[key] for key in (keys[3],keys[4])),
                'Invalid JFR histogram')
        return {key:f'{counts[key]:,} ({counts[key]/total:.1%})' for key in keys},total
    a,old = histogram(version-1)
    b,new = histogram(version)
    lines = ['## 主线程采样', '',
             '单独启动两次 Forge 进程，分别用上版和本版执行自主村民、479 小幅移动和 512 大幅重排。'
             'JFR 每 2 毫秒尝试采样。只统计主线程中带有 GameTestServer.tickServer 的执行栈。'
             '同一个栈可以计入多行。两次采样包含预热和其他准备工作，不计入性能主表。','',
             f'| 栈中出现的方法 | α{version-1} 共 {old:,} 个样本 | α{version} 共 {new:,} 个样本 |',
             '| --- | ---: | ---: |']
    for key in keys:
        label='感知、存活判定、同步数据读取三者同时出现' if key==probe else key
        lines.append(f'| {label} | {a[key]} | {b[key]} |')
    return lines+['']


def worker_table(d):
    rows=read(d/'workers/summary.csv')
    require(len(rows)==18 and len({r['cpus'] for r in rows})==1, 'Incomplete worker trial')
    lines=['## 游戏内工作线程对照','',
           f'同一 Forge JVM，{rows[0]["cpus"]} 个可见逻辑 CPU。主线程之外允许 0、1、2、4、6 或 8 个工作线程。'
           '每种候选数的每档计 768 刻。加速比和 CPU 增量均与同场景 0 档对照。贡献数取单批实际被采用结果的线程数最大值。'
           '每六个窗口含所有档位各一次，胜出指该档平均用时低于同组串行。此分档实验独立于七场景主表。','',
           '| 候选 | 后台上限 | 整刻均值 ms | P99 ms | 对串行 | 胜出 | 合计 CPU 增量 | 最大贡献数 | 采用 / 提交 |',
           '| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |']
    for i,r in enumerate(rows):
        size=(256,384,512)[i//6]
        limit=(0,1,2,4,6,8)[i%6]
        require((r['scene'],int(r['limit']))==(f'turn{size}',limit),'Worker trial arm')
        wins=r['wins']+'/6' if limit else '—'
        lines.append(f'| {size} | {limit} | {float(r["mean_ms"]):.3f} | {float(r["p99_ms"]):.3f} | '
                     f'{float(r["speed"]):.3f}× | {wins} | {change(r["cpu_ratio"],1)} | '
                     f'{r["max_contributors"]} | {int(r["used"]):,} / {int(r["sent"]):,} |')
    return lines+['']


def render(version):
    d = ROOT / 'docs' / 'measurements' / f'1.1.0-alpha.{version}'
    rows = read(d / 'paired/summary.csv')
    v = read(d / 'vanilla/summary.csv')
    pairs = read(d / 'paired/pairs.csv')
    old, new = f'α{version-1}', f'α{version}'
    lines = [BEGIN, '']
    if version >= 17:
        from sense_report import section
        lines.extend(section(d))
    if version >= 16:
        lines.extend(profile_table(d,version))
        lines.extend(worker_table(d))
    if version >= 15:
        lines.extend(natural_and_sweep(d,version))
        lines.extend(['## 首轮 R0 的单独记录', '',
                      '下面两张游戏内对照表和 R0 的 CPU 汇总均只包含首轮。三轮合计见本文上方。',''])
    lines += ['## 七组游戏内对照', '',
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
             f'{(direct-owner)*100/worker:.1f}%' if worker else '—',a['late'],b['late'])
    if version>=10:
        lines.extend(['','未消耗后台 CPU 时不计算比值。原版与模组使用不同进程，差异包含加载器等成本。'])
    lines.extend(['','七个场景按等刻数计入下列总量。进程 CPU 包含编译、垃圾回收等其他工作。',''])
    header('总量','较 '+old,'较串行')
    for metric,label in [('combined_us','主线程和排序线程 CPU'),('process_us','进程 CPU'),('allocated_B','主线程和排序线程分配量')]:
        a,b,c = [sum(float(x[metric])*int(x['n']) for x in rows[k::3]) for k in range(3)]
        line(label,change(b,a),change(b,c))
    if version >= 8:
        lines.extend(['']+specialized(d,version))
    lines.extend(['',END])
    return '\n'.join(lines)


if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('version',type=int,choices=range(7,18))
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
