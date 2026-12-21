function senseChart(i) {
 const row=data.sense[i],r=data.main[i+1];
 const rate=v=>Number(v).toFixed(1)+'%';
 plot([['整刻对上版',mult(r[3]/r[5])],['存活判断复用率',rate(row.reuse_pct)],['快于上版的窗口',row.prior_wins+' / 18']],
      ['α16 默认','α17 串行','α17 默认'],[r[3],r[4],r[5]],0,2);
 $('message').textContent=(i===0?'村民按原版周期感知。':'这组每刻主动调用 32 次感知。')+
    '本版默认模式共执行 '+fmt(row.queries)+' 次感知，重新判断 '+fmt(row.reads)+' 次，复用 '+fmt(row.hits)+
    ' 次。复用只减少存活判断，每次仍按当下位置重新查询。';
 table('同一刻的重复判断',['场景','复用率','每次感知重新判断','对上版','胜上版','胜串行'],
   data.sense.map((s,j)=>[data.main[j+1][0],rate(s.reuse_pct),(s.reads/s.queries).toFixed(1),
     mult(s.prior_ns/s.current_ns),s.prior_wins+'/18',s.serial_wins+'/18']),i,
   '每个位置在三轮进程中各执行一次上版、本版串行和本版默认。比较同位置 128 刻的总耗时。复用率与整刻加速比分别计算。');
}
