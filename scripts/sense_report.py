#!/usr/bin/env python3
"""Pair equal window positions across three independent JVM rotations, never drop stalls."""
import argparse
from paired import generation, current_arm
from pathlib import Path
from tempfile import TemporaryDirectory
from balanced import LABELS, SCENES, arms, parse, require
from verify import write


def report(folder):
    version=generation(folder.name)
    require(version in (17,18),'Expected Alpha 17 or release')
    old,now,local=arms(version)
    groups={}
    for rotation,name in enumerate(('paired','r1','r2')):
        release,rows=parse((folder/name/'paired.log').read_text(),rotation)
        require(version==release,'Mismatched release')
        for row in rows:
            key=(row['scene'],row['window'],row['mode'])
            require(key not in groups,'Duplicate arm')
            groups[key]=row

    def window(r):
        return sum(r['ticks'])
    output=[]
    for scene in SCENES:
        a,b,c=([groups[scene,i,m] for i in range(18)] for m in (old,now,local))
        def elapsed(rows):
            return sum(map(window,rows))
        def total(field):
            return sum(r[field] for r in b)
        reads,hits,queries=map(total,('senseReads','senseHits','senseQueries'))
        require(queries>0 and reads>0 and hits>=0 and total('senseOther')==0,'Missing sensor activity')
        output.append(dict(scene=scene,queries=queries,reads=reads,hits=hits,
                           reuse_pct=round(hits*100/(reads+hits),4),
                           current_ns=elapsed(b),prior_ns=elapsed(a),serial_ns=elapsed(c),
                           prior_wins=sum(window(p)<window(q) for p,q in zip(b,a,strict=True)),
                           serial_wins=sum(window(p)<window(q) for p,q in zip(b,c,strict=True)),
                           replay_ns=sum(sum(r.get('steps',())) for r in b),
                           prior_replay_ns=sum(sum(r.get('steps',())) for r in a)))
    return output


def section(folder):
    rows=report(folder)
    lines=['## 存活判断复用与同位置整刻对照','',
           '每个场景三轮共 18 个窗口位置。每个位置在三个进程中恰好各执行一次上版、本版和本版串行。'
           '胜出指本版默认模式在相同位置的 128 个完整游戏刻总耗时更低。各窗口共享进程，不能当作独立重复实验。'
           '复用率按本版默认模式的复用次数除以已支持类型的全部非自身判断次数计算。','',
           '| 场景 | 感知次数 | 重新判断 | 复用次数 | 复用率 | 对上版吞吐 | 胜上版 | 胜串行 |',
           '| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |']
    for label,r in zip(LABELS,rows,strict=True):
        lines.append(f'| {label} | {r["queries"]:,} | {r["reads"]:,} | {r["hits"]:,} | {r["reuse_pct"]:.1f}% | '
                     f'{r["prior_ns"]/r["current_ns"]:.3f}× | {r["prior_wins"]}/18 | {r["serial_wins"]}/18 |')
    def count(k):
        return sum(r[k] for r in rows)
    lines.extend(['',f'共发起 {count("queries"):,} 次感知，重新判断 {count("reads"):,} 次，'
                  f'复用 {count("hits"):,} 次。六组主动重放每刻连续发起 32 次感知，'
                  '同一批候选在一刻内高度重复。自主村民保留原版感知周期。'
                  '位置筛选、观察者排除、实际排序及记忆更新仍逐次执行。',''])
    return lines


if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('folder',type=Path)
    ap.add_argument('--check',action='store_true')
    args=ap.parse_args()
    path=args.folder/'sense.csv'
    rows=report(args.folder)
    if args.check:
        with TemporaryDirectory() as tmp:
            scratch=Path(tmp)/path.name
            write(scratch,rows)
            require(scratch.read_bytes()==path.read_bytes(),'Sensor totals differ')
    else:
        write(path,rows)
