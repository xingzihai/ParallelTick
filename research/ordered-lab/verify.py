"""Offline archive check. Rebuild geometry summaries without Minecraft or Java."""
import csv
import hashlib
import io
from pathlib import Path
import report

ROOT=Path(__file__).resolve().parent

def check(path):
    rows=(path/'SHA256SUMS').read_text().splitlines()
    for row in rows:
        sha,name=row.split('  ',1)
        f=(path/name).resolve()
        report.need(f.is_relative_to(path.resolve()) and hashlib.sha256(f.read_bytes()).hexdigest()==sha,name)
    for sub in ('', 'repeat'):
        output=io.StringIO()
        report.main(path/sub,output)
        report.need((path/sub/'summary.csv').read_text()==output.getvalue(),'summary '+sub)
    checks=(path/'repeat/checks.txt').read_text().splitlines()
    report.need(checks==[
        'EXTRACT calls=9 alias=false levels=4 maxWidth=4 mismatches=0',
        'EXTRACT calls=9 alias=true levels=7 maxWidth=2 mismatches=0',
        'TRACE lanes=1,2,4,8 traces=128 results=131072 callbacks=1024 faultChecks=4 mismatches=0',
        *['AABB readFields=6 writes=0 boundaryFixtures=40 mismatches=0']*2], 'trace or geometry checks')
    report.need((path/'repeat/core.txt').read_text().count('Test passed')==18,'core tests')
    with (path/'repeat/coverage.csv').open() as f:
        scan=list(csv.DictReader(f))
        report.need(len(scan)==8, 'scan inputs')
        for row in scan:
            report.need(int(row['methods'])==sum(int(v) for k,v in row.items()
                        if k not in ('classes','methods','input')),row['input'])
    print('Verified recorded inputs, traces, method counts and four geometry runs.')

if __name__=='__main__':
    check(ROOT/'results')
