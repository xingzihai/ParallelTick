function releaseChart(i) {
 const list=['原版常规','α17','1.1.0 串行','1.1.0 默认'];
 const pct=(a,b)=>((a/b-1)*100).toFixed(1)+'%';
 const kib=b=>Number(b/1024).toFixed(1);
 if(tab==='roam'){
   const a=data.roaming,r=a[3],k=['mean_ms','median_ms','p99_ms'][i];
   plot([['本版所选耗时',ms(r[k])+' ms'],['相对原版耗时',pct(r[k],a[0][k])],['相对上版耗时',pct(r[k],a[1][k])]],
        list,a.map(x=>+x[k]),0,3);
   $('message').textContent='80 名村民在两个相邻区块内自由移动，保留重力、速度和原版 AI。每组计时 960 刻。四组活动轨迹不同，不能按同一条录像解释差异。';
   table('自主活动 · 完整游戏刻',['版本','均值 ms','中位 ms','P99 ms','移动','跨区块','后台采用'],
     a.map((x,j)=>[list[j],ms(x.mean_ms),ms(x.median_ms),ms(x.p99_ms),fmt(x.moved),fmt(x.crossed),fmt(x.parallel_used)]),3,
     '按每个窗口的起点与终点比较。移动列统计水平位移至少一格的实体次数，跨区块列统计首尾位于不同区块的实体次数。每组逐一核验 76,800 个实体刻，未统计中途折返。');
 }else{
   const a=data.alloc[i],values=a.slice(1).map(b=>b/1024);
   plot([['本版每刻分配',kib(a[3])+' KiB'],['相对上版',pct(a[3],a[1])],['每刻减少',kib(a[1]-a[3])+' KiB']],
        list.slice(1),values,0,2);
   $('message').textContent='每次感知都建立全新的结果列表。上次的大小只决定初始容量，数量增加后列表仍能继续增长。实体增删、移动和生命值变化仍在当前查询中生效。';
   table('每刻分配量 · KiB',['场景','α17','1.1.0 串行','1.1.0 默认','较上版'],
     data.alloc.map(([name,a,b,c])=>[name,kib(a),kib(b),kib(c),pct(c,a)]),i,
     '统计主线程和排序线程在计时窗口内分配的字节数，包含测试框架。分配量可以影响垃圾回收频率，不能直接当作常驻内存或游戏刻加速比。');
 }
}
