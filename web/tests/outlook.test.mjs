import {test} from 'node:test'
import assert from 'node:assert/strict'
import {outlook} from '../src/outlook.ts'
import {clusters,summary} from '../src/ledger.ts'

const month='2024-02',date=new Date(2024,1,10)
const bill=(day,amount=1000n,kind='EXPENSE',category='餐饮')=>({
  date:new Date(2024,1,day),month,kind,confirmed:true,amount,category,id:String(day)
})
const sample=[bill(1),bill(5),bill(9)]
test('monthly pace matches Android leap-month and excludes future or pending payments',()=>{
  const r=outlook([...sample,bill(11),bill(4,1n,'TRANSFER'),bill(6,1n,'INCOME'),
    {...bill(7),confirmed:false},bill(7,250n,'REFUND')],month,date,8000n)
  assert.equal(r.net,2750n)
  assert.equal(r.active,3)
  assert.equal(r.projected,7975n)
  assert.equal(r.state,'预算内')
  assert.equal(r.profile[0].amount,3000n)
  assert.equal(r.profile[0].share,100)
})
test('no projection for missing timestamps, early days, sparse or closed months',()=>{
  for(const asOf of [null,new Date(2024,1,6),new Date(2024,1,29),new Date(2024,2,10)]){
    assert.equal(outlook(sample,month,asOf,0n).projected,null)
  }
  assert.equal(outlook([bill(1),bill(1),bill(5)],month,date,0n).projected,null)
  assert.equal(outlook(sample,month,date,8000n).state,'预计超出')
  assert.equal(outlook(sample,month,date,3000n).state,'已用完')
  assert.equal(outlook(sample,month,date,2900n).state,'已超出')
})
test('calendar gaps are unknown, not zero. Refunds align with Android',()=>{
  const rows=[...sample,{...bill(1),month:'2023-12',date:new Date(2023,11,1)},bill(7,4200n,'REFUND')]
  const r=outlook(rows,month,date,0n)
  assert.deepEqual(r.trend.slice(-3).map(m=>m.net),[1000n,null,0n])
  assert.equal(r.trend.length,6)
  assert.equal(r.projected,null)
  assert.equal(summary(rows.filter(t=>t.month===month)).spend,0n)
})
test('integer precision, category ranking and quartile boundary are stable',()=>{
  const r=outlook([bill(1,9007199254740993n),bill(2,500n,'EXPENSE','学习'),bill(3,400n)],month,date,0n)
  assert.equal(r.profile[0].amount,9007199254741393n)
  assert.equal(r.projected,26120877838751490n)
  const stats=clusters([100n,100n,100n,100n,100n,200n,200n,200n,350n,351n])
  assert.equal(stats.limit,350n)
  assert.equal(stats.unusual,1)
})

test('与安卓一致，零和负金额不能把八笔有效支出凑到分组门槛',()=>{
  assert.equal(clusters([100n,100n,100n,100n,100n,201n,201n,201n,0n,-1n]),null)
})

test('与安卓一致，四分位距为 101 分时仅 353 分超过 352.5 分的偏高边界',()=>{
  const stats=clusters([353n,100n,201n,100n,352n,201n,100n,201n,100n,100n])
  assert.equal(stats.limit,352n)
  assert.equal(stats.unusual,1)
  assert.deepEqual(stats.bands,[
    {median:100n,count:5,min:100n,max:100n,spendingPercent:28},
    {median:201n,count:3,min:201n,max:201n,spendingPercent:33},
    {median:352n,count:2,min:352n,max:353n,spendingPercent:39}
  ])
})

test('与安卓一致，合计超出 Long 时价差恰好 10% 仍合档，再高一分才分档并提示偏高',()=>{
  const base=8_000_000_000_000_000_000n,limit=8_800_000_000_000_000_000n
  const common=Array(8).fill(base)
  const atLimit=clusters([...common,limit])
  assert.deepEqual(atLimit.bands,[{median:base,count:9,min:base,max:limit,spendingPercent:100}])
  assert.equal(atLimit.unusual,0)
  const nextCent=limit+1n
  const above=clusters([...common,nextCent])
  assert.deepEqual(above.bands,[
    {median:base,count:8,min:base,max:base,spendingPercent:88},
    {median:nextCent,count:1,min:nextCent,max:nextCent,spendingPercent:12}
  ])
  assert.equal(above.unusual,1)
})

test('分组占比的分母只包含实际参加聚类的正支出',()=>{
  const stats=clusters([0n,0n,100n,100n,100n,100n,100n,200n,200n,200n,351n])
  assert.equal(stats.count,9)
  assert.deepEqual(stats.bands.map(group=>group.count),[5,3,1])
  assert.equal(stats.unusual,1)
})

test('月末估算超出整数分范围时不显示截断金额，也不能误报预算内',()=>{
  const rows=[bill(1,2000000000000000000n),bill(4,1000000000000000000n),bill(7,1000000000000000000n)]
  const result=outlook(rows,month,date,5000000000000000000n)
  assert.equal(result.net,4000000000000000000n)
  assert.equal(result.projected,null)
  assert.equal(result.state,'预计超出')
  assert.equal(result.overflow,true)
  assert.equal(outlook(sample,month,date,8000n).overflow,false)
})

test('选中月份与六个月的窗口独立，跨年可回到最新月，余额允许为负数',()=>{
  const previous={...bill(1,500n),month:'2023-12',date:new Date(2023,11,1)}
  const r=outlook([previous,...sample,bill(4,900n,'INCOME'),bill(2,400n,'REFUND')],'2023-12',date,0n,month)
  assert.deepEqual(r.trend.map(t=>t.month),['2023-09','2023-10','2023-11','2023-12','2024-01','2024-02'])
  assert.deepEqual(r.trend.slice(-2).map(t=>[t.net,t.income,t.balance]),[[null,null,null],[2600n,900n,-1700n]])
  assert.equal(r.net,500n)
})
test('按相同日期比较两个月，退款和转账不计入消费排名，保留闰日',()=>{
  const jan=(day,amount)=>({...bill(day,amount),month:'2024-01',date:new Date(2024,0,day)})
  const r=outlook([jan(1,250n),jan(13,5000n),...sample.map(t=>({...t,merchant:'商店'})),
    bill(4,100n,'REFUND'),bill(4,500n,'TRANSFER'),bill(11,500n),
    {...bill(5,999n),confirmed:false}],month,date,0n)
  assert.equal(r.previousNet,250n)
  assert.equal(r.changes[0].delta,2750n)
  assert.equal(r.gross,3000n)
  assert.equal(r.refunds,100n)
  assert.equal(r.merchants[0].count,3)
  assert.equal(r.days.length,29)
  assert.equal(r.days[4].amount,1000n)
  assert.equal(r.days[10].count,0)
})
