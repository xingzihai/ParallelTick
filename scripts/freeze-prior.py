#!/usr/bin/env python3
"""Freeze the committed previous ranking implementation before editing the next Alpha."""
import argparse
import hashlib
from pathlib import Path
import subprocess
import tempfile

from paired import previous, ranking_sources
from scale import ROOT
from verify import require


def git(*args):
    return subprocess.check_output(['git', *args], cwd=ROOT)


def freeze(version, rev, verify_only):
    old = version - 1
    commit = git('rev-parse', '--verify', '--end-of-options', rev+'^{commit}').decode().strip()
    props = ROOT/'gradle.properties'
    data = git('show', commit+':gradle.properties')
    marker = f'modVersion=1.1.0-alpha.{old}'.encode()
    require([s for s in data.splitlines() if s.startswith(b'modVersion=')]==[marker],
            f'Expected Alpha {old} in {commit}')
    forge = Path('forge-1.20.1/src/main/java/dev/paralleltick/forge')
    live = Path('core/src/main/java/dev/paralleltick/core/live')
    names = ranking_sources(old)
    listed = git('ls-tree', '-r', '--name-only', commit, '--', live.as_posix()).decode().splitlines()
    require({s for s in listed if s.endswith('.java')} ==
            {(live/n).as_posix() for n in names if n!='LiveSort.java'},
            'Update the ranking source list to match the committed live package')
    sources = {}
    for name in sorted(names):
        path = (forge if name=='LiveSort.java' else live)/name
        sources[name] = git('show', commit+':'+path.as_posix())
        if not verify_only:
            require((ROOT/path).read_bytes()==sources[name], f'Uncommitted change in {path}')
    target = ROOT/'bench/prior'/f'a{old}'
    if not verify_only:
        require(not target.exists(), f'{target} already exists')
        require(props.read_bytes()==data, 'Working gradle.properties differs from the selected commit')
        with tempfile.TemporaryDirectory(dir=target.parent) as folder:
            staged = Path(folder)/target.name
            staged.mkdir()
            sums = []
            for name,content in sources.items():
                (staged/name).write_bytes(content)
                sums.append(hashlib.sha256(content).hexdigest()+'  '+name+'\n')
            (staged/'SHA256SUMS').write_text(''.join(sums), encoding='ascii', newline='\n')
            staged.rename(target)
    # Reuse the benchmark's allowlist and digest checks, then compare bytes with Git.
    previous(version)
    require(all((target/name).read_bytes()==content for name,content in sources.items()),
            f'{target} does not match {commit}')
    if not verify_only:
        props.write_bytes(data.replace(marker, (b"modVersion=1.1.0" if version==18 else f"modVersion=1.1.0-alpha.{version}".encode())))
    print(f'Alpha {old} frozen ranking sources match {commit}')


if __name__=='__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('version', type=int, choices=range(10,19), help='Next Alpha version')
    cli.add_argument('--rev', default='HEAD', help='Previous release commit')
    cli.add_argument('--verify-only', action='store_true', help='Verify an existing snapshot without editing files')
    args = cli.parse_args()
    freeze(args.version, args.rev, args.verify_only)
