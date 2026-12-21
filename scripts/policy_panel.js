function samples(scene, row) {
  const group=values[scene], serial=group[control];
  const saved=serial.main_us-row.main_us;
  const ratio=row.workers_us>0 ? saved/row.workers_us : null;
  const mean=k=>row.policySamples ? (row[k]/row.policySamples/1000).toFixed(2)+' μs' : '—';
  const stages=[
    ['已结算批次','批次',count(row.policyWaves),'包含未采用结果的批次'],
    ['采纳完整排序','任务',count(row.policyFullUsed),'不含低成本修复'],
    ['进入退避 / 跳过','次数',count(row.policyBackoff)+' / '+count(row.policySkip),'同一组每刻只记一次跳过'],
    ['重新探测 / 恢复','次数',count(row.policyProbe)+' / '+count(row.policyResume),'试探时最多 12 名同伴'],
    ['扫描同伴至提交','每抽样批次',mean('policyDispatchNs'),'均值，含快照与分发'],
    ['触发者本地排序','每抽样批次',mean('policyRankNs'),'均值，不含候选查询和核验'],
    ['主线程 CPU 节省','每刻',row.workers_us ? saved.toFixed(1)+' μs':'—','串行减自适应'],
    ['后台 CPU 投入','每刻',row.workers_us.toFixed(1)+' μs','所有排序线程合计'],
    ['主线程节省 / 后台投入','比值',ratio===null?'—':ratio.toFixed(2),'窗口均值受噪声影响，可超出 0 至 1']
  ];
  $('sampleText').textContent=scenes[scene]+'。本表固定对照 α6 串行，窗口内抽取了 '+count(row.policySamples)+' 批。';
  $('samples').innerHTML=stages.map(fields=>'<tr>'+fields.map(cell).join('')+'</tr>').join('');
}
