"""Generate the README figure using the checked timing data."""
import csv
from pathlib import Path
import sys

path = Path(sys.argv[1])
with (path/'timing.csv').open() as f:
    rows = list(csv.DictReader(f))
scenes = [('grid64','分散猪群 · 64'),('pile256','同点猪群 · 256'),('pile512','同点猪群 · 512'),
          ('pen256','活动猪群 · 256'),('village96','活动村民 · 96'),('brain192','同点村民 · 192')]
colors = ['#096466','#4BAFA2','#2154A8','#7A58A3','#D78922','#DCE3EB']
labels = ['推挤查询','推挤其余逻辑','其他实体查询','AI 与寻路','移动','其余时间']
svg = ['<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1080 700" width="1080" height="700">',
       '<title>Minecraft 1.20.1 单区块实测</title>',
       '<rect width="1080" height="700" fill="#FAFBFD"/>',
       '<g font-family="Inter, Noto Sans CJK SC, Microsoft YaHei, sans-serif">']


def text(x, y, msg, size=16, fill='#182A40', weight=400, anchor='start'):
    svg.append(f'<text x="{x}" y="{y}" font-size="{size}" font-weight="{weight}" '
               f'text-anchor="{anchor}" fill="{fill}">{msg}</text>')


def rect(x,y,w,h,c):
    svg.append(f'<rect x="{x:.3f}" y="{y}" width="{w:.3f}" height="{h}" fill="{c}"/>')


text(40,51,'同一个区块，时间花在哪里？',30,weight=700)
text(1040,49,'ParallelTick   /   R1',19,'#096466',700,'end')
text(40,86,'原版 1.20.1 GameTest    ·    每条为 180 刻实测总时间的分布    ·    上行为正序，下行为逆序',17,'#405874')
for x,c,l in zip([40,194,385,580,750,884],colors,labels):
    rect(x,114,16,16,c)
    text(x+24,129,l)
for n in [0,25,50,75,100]:
    x=235+n*6.7
    rect(x,179,1,461,'#DAE1EA')
    text(x,169,str(n)+'%',14,'#576C81',400,'middle')
text(1040,169,'推挤合计',15,anchor='end')
for i,(key,label) in enumerate(scenes):
    y=191+78*i
    text(40,y+30,label,18,weight=600)
    for j,order in enumerate(['forward','reverse']):
        row=next(r for r in rows if r['scene']==key and r['run']==order)
        parts=[float(row[k+'_pct']) for k in ['pushQuery','push','query','ai_combined','move']]
        parts[2]+=float(row['typed_pct'])
        parts.append(100-sum(parts))
        x=235
        for v,c in zip(parts,colors):
            rect(x,y+26*j,6.7*v,21,c)
            x+=6.7*v
        text(1040,y+17+26*j,f"{float(row['push_combined_pct']):.1f}%",17,'#096466',600,'end')
text(40,674,'各项按最内层计时，互不重复。图中包含计时探针开销，推挤合计包括查询及其余逻辑。',16,'#465D74')
svg.append('</g></svg>')
(path/'shares.svg').write_text('\n'.join(svg)+'\n')
