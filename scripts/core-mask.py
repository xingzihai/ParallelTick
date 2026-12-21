#!/usr/bin/env python3
"""Print a single-package CPU mask or audit the topology reported by Linux. No global affinity changes."""
import argparse
import json
import os
from pathlib import Path
import re

from verify import require


def topology(text, allowed):
    # Only store numeric scheduling information. In a guest this describes virtual CPUs.
    rows=[]
    for block in text.split('\n\n'):
        fields={k.strip():v.strip() for k,sep,v in (s.partition(':') for s in block.splitlines()) if sep}
        if not fields.get('processor','').isdigit() or int(fields['processor']) not in allowed:
            continue
        def number(name):
            value=fields.get(name,'')
            return int(value) if value.isdigit() else None
        rows.append(dict(cpu=number('processor'),socket=number('physical id'),core=number('core id'),
                         guest_flag='hypervisor' in fields.get('flags','').split()))
    rows.sort(key=lambda row:row['cpu'])
    require([r['cpu'] for r in rows]==sorted(allowed),'Incomplete Linux CPU list')
    return rows


def select(rows, cores, socket=None):
    require(cores>0,'Expected a positive core count')
    by_socket={}
    for r in rows:
        if r['socket'] is None or r['core'] is None or socket is not None and r['socket']!=socket:
            continue
        # A sibling or a second socket must never fill an otherwise missing core.
        by_socket.setdefault(r['socket'],{}).setdefault(r['core'],r['cpu'])
    for ident in sorted(by_socket):
        if len(by_socket[ident])>=cores:
            return sorted(by_socket[ident].values())[:cores]
    largest=max((len(v) for v in by_socket.values()),default=0)
    raise ValueError(f'Requested {cores} distinct cores on one socket, at most {largest} reported')


def verify(folder):
    rows=json.loads((folder/'topology.json').read_text())
    ids=[row['cpu'] for row in rows]
    require(ids and ids==sorted(set(ids)) and all(type(i) is int and i>=0 for i in ids),'Unknown CPU mask')
    for row in rows:
        require(set(row)=={'cpu','socket','core','guest_flag'} and type(row['guest_flag']) is bool and
                all(x is None or type(x) is int and x>=0 for x in [row['socket'],row['core']]),
                'Malformed topology')
    for directory in ('sweep','sweep2','sweep3'):
        host=json.loads((folder/directory/'host.json').read_text())
        require(host['allowed']==ids,'Sweep CPU availability changed')
    for directory in ('single','density-single'):
        log=(folder/directory/'vanilla.log').read_text()
        require(re.findall(r'^PTSCALE,affinity,(\d+)$',log,re.M)==[str(ids[0])],'Pinned CPU changed')
    print('Verified reported CPU layout and two pinned controls')


def selftest():
    # Two packages, interleaved siblings and a restricted process mask.
    text='\n\n'.join(f'processor : {i}\nphysical id : {i//20}\ncore id : {i%20//2}\nflags : hypervisor'
                      for i in range(40))
    rows=topology(text,set(range(1,40)))
    require(select(rows,10)==[1,*range(2,20,2)] and select(rows,10,1)==list(range(20,40,2))
            and all(r['guest_flag'] for r in rows),'SMT or socket selection')
    for data,n in ((rows,11),(rows[:14],9),(topology('processor : 0',{0}),1),(rows,0)):
        try:
            select(data,n)
        except ValueError:
            continue
        raise AssertionError('Accepted missing or ambiguous cores')
    print('Single-package mask checks passed')


if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    modes=ap.add_mutually_exclusive_group(required=True)
    modes.add_argument('--cores',type=int)
    modes.add_argument('--record',type=Path)
    modes.add_argument('--check',type=Path)
    modes.add_argument('--selftest',action='store_true')
    ap.add_argument('--socket',type=int)
    args=ap.parse_args()
    if args.socket is not None and args.cores is None:
        ap.error('--socket requires --cores')
    if args.check:
        verify(args.check)
    elif args.selftest:
        selftest()
    else:
        rows=topology(Path('/proc/cpuinfo').read_text(),os.sched_getaffinity(0))
        if args.record:
            with args.record.open('x') as out:
                out.write(json.dumps(rows,indent=2)+'\n')
        else:
            try:
                mask=select(rows,args.cores,args.socket)
            except ValueError as exc:
                ap.error(str(exc))
            print(','.join(map(str,mask)))
