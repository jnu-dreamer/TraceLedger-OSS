// 仅测本地计算，不计入页面渲染、网络传输、文件读取和解密。
import { performance } from 'node:perf_hooks'
import { strict as assert } from 'node:assert'
import { clusters } from '../src/ledger.ts'
import { outlook } from '../src/outlook.ts'

const asOf=new Date(2026,11,15,23,59)
for(const size of [1000,10000]){
  const rows=Array.from({length:size},(_,i)=>({
    id:String(i),confirmed:true,kind:'EXPENSE',category:'分类'+(i%6),merchant:'模拟商户',
    date:new Date(2026,11,i%15+1),month:'2026-12',amount:BigInt(100+(i*239)%18000)
  }))
  const times=[]
  for(let i=0;i<35;i++){
    const start=performance.now()
    const stats=outlook(rows,'2026-12',asOf,60000n)
    const bands=clusters(rows.map(r=>r.amount))
    const elapsed=performance.now()-start
    assert.equal(stats.active,15)
    assert.equal(bands.bands.reduce((s,x)=>s+x.count,0),size)
    if(i>=5)times.push(elapsed)
  }
  times.sort((a,b)=>a-b)
  console.log(size,'records, 30 runs; median ms',((times[14]+times[15])/2).toFixed(2),'P95 ms',times[28].toFixed(2))
}
