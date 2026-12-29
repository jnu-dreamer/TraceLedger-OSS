import test from 'node:test'
import assert from 'node:assert/strict'
import {filterBills,defaultFilters} from '../src/filters.ts'
import {outlook} from '../src/outlook.ts'
import {advicePrompt,portableCodec,snapshotOf,summary,unlockSnapshot} from '../src/ledger.ts'
import {effectScope,ref} from 'vue'
import {rideView,useRidePreference} from '../src/ride.ts'

const ride={id:'1',month:'2026-12',date:new Date(2026,11,10),kind:'EXPENSE',amount:0n,
  merchant:'哈啰单车',category:'交通',confirmed:true}

// 与 Android ZeroFareRideRuleTest 相同的合成通知，长整型编号不能经 Number 中转。
const tx={id:9007199254740993n,amountCents:0n,type:'EXPENSE',categoryId:1n,status:'CONFIRMED',
  merchant:'哈啰出行',note:'免密/卡券 0 元实付',sourceChannel:'NOTIFICATION',occurredAt:1797235200000n}
const notice={transactionId:tx.id,channel:'NOTIFICATION',
  rawEvidence:'交易提醒\n你在哈啰出行有一笔0.00元的免密/自动扣款支付，点击领取10个支付...'}
const payload=(transactions=[tx],captureTraces=[notice])=>({schemaVersion:1n,categories:[],transactions,captureTraces})

test('解密后只隐藏对应的哈啰零元自动扣款，恢复不丢记录，明细和对外汇总都不含通知原文',async()=>{
  const raw=payload([tx,{...tx,id:tx.id-1n}])
  const password='example-ride'
  const cipher=await (await portableCodec(password)).seal(raw)
  const {entries}=await unlockSnapshot(cipher,password)
  assert.equal(rideView(entries,true).hidden,1)
  assert.deepEqual(rideView(entries,true).items.map(t=>t.id),['9007199254740992'])
  assert.equal(rideView(entries,false).items.length,2)
  assert.deepEqual(entries[0].channels,['支付通知'])
  assert.equal(entries[0].note,tx.note)
  assert.equal(entries[0].rideNotice,true)
  assert.equal(entries[1].rideNotice,undefined)
  const serialized=JSON.stringify(entries,(_,v)=>typeof v==='bigint'?String(v):v)
  assert.ok(!/rawEvidence|自动扣款|点击领取|交易提醒/.test(serialized))
  assert.equal(filterBills(entries,{...defaultFilters,query:'点击领取'}).items.length,0)
  assert.ok(!/自动扣款|点击领取|交易提醒/.test(advicePrompt(entries[0].month,entries)))
})

test('通用零元备注必须核对同笔通知，缺失、异源或仅有摘要时保留',()=>{
  const hidden=(row,traces)=>rideView(snapshotOf(payload([row],traces)).entries,true).hidden
  for(const traces of [[],[{...notice,transactionId:tx.id-1n}],[{...notice,channel:'SMS'}],
    [{...notice,rawEvidence:undefined,sanitizedSnippet:notice.rawEvidence}],[{...notice,rawEvidence:null}]]){
    assert.equal(hidden(tx,traces),0)
  }
  for(const patch of [{sourceChannel:'CSV_IMPORT'},{note:''},{merchant:'地铁'},
    {amountCents:1n},{type:'REFUND'},{type:'TRANSFER'},{type:'INCOME'}]){
    assert.equal(hidden({...tx,...patch},[notice]),0)
  }
  assert.equal(hidden({...tx,merchant:'哈罗 出行'},[{...notice,channel:'SMS'},notice]),1)
})

test('通知只看首段支付内容，购卡、打车、顺风车和推广文字不能触发隐藏',()=>{
  const count=(rawEvidence,merchant=tx.merchant)=>rideView(snapshotOf(
    payload([{...tx,merchant}],[{...notice,rawEvidence}]),{syncNow:Date.now()}).entries,true).hidden
  for(const product of ['购买骑行月卡','月卡','顺风车','打车','押金','保险','骑行卡续费']){
    const text='你在哈啰出行有一笔0.00元的'+product+'免密/自动扣款支付'
    assert.equal(count(text),0)
    assert.equal(count(text,'哈啰单车'),0)
  }
  assert.equal(count('普通商品支付，领取免密支付红包'),0)
  assert.equal(count('普通商品支付,领取哈啰骑行费抵扣券'),0)
  assert.equal(count('自动扣款失败'),0)
  assert.equal(count('已关闭免密支付服务'),0)
  assert.equal(count('骑行费抵扣券免密支付'),0)
  assert.equal(count('你在哈啰出行有一笔0.00元的骑行费用免密支付，领取打车券'),1)
  assert.equal(count('你在哈啰出行有一笔0.00元的自动扣款支付'),1)
})

test('同笔通知有明确非骑行说明时优先保留，无法关联的通知不参与判断',()=>{
  const regular={...notice,rawEvidence:'交易提醒'}
  const card={...notice,rawEvidence:'哈啰出行月卡免密支付'}
  const hidden=(row,traces)=>rideView(snapshotOf(payload([row],traces)).entries,true).hidden
  assert.equal(hidden(tx,[regular,notice]),1)
  assert.equal(hidden(tx,[notice,card]),0)
  assert.equal(hidden(tx,[card,notice]),0)
  assert.equal(hidden({...tx,id:undefined},[{...notice,transactionId:undefined}]),0)
})

test('与 Android 一致识别商品栏骑行、骑行服务费和骑行卡抵扣',()=>{
  for(const note of ['哈啰单车','哈啰骑行','青桔单车骑行','美团单车骑行支付','共享电单车骑行订单']){
    assert.equal(rideView([{...ride,merchant:'平台商户',note:note+' · 0元全额抵扣'}],true).hidden,1,note)
  }
  for(const note of ['哈啰单车卡抵扣骑行费用','原价 ¥1.80 · 哈啰骑行卡 -¥1.80',
    '骑行费用免密支付','骑行服务费','骑行卡全额抵扣','骑行卡减免','助力车租赁费','单车使用费']){
    assert.equal(rideView([{...ride,merchant:'平台商户',note}],true).hidden,1,note)
  }
})

test('骑行商户的券、会员商品、其他业务以及含单车字样的商品均保留',()=>{
  for(const note of ['单车骑行费抵扣券','骑行费用优惠券','骑行费月卡','骑行费保险','骑行卡抵扣券',
    '骑行卡 30 天','顺风车订单','打车免密支付','转账','会员卡','普通商品']){
    assert.equal(rideView([{...ride,note}],true).hidden,0,note)
  }
  assert.equal(rideView([{...ride,merchant:'运动商城',note:'共享单车坐垫'}],true).hidden,0)
  assert.equal(rideView([{...ride,merchant:'平台商户',note:'哈啰单车 · 骑行月卡'}],true).hidden,0)
})

test('商户或备注明确是零元骑行，支持常见平台、空格和月卡抵扣',()=>{
  for(const [merchant,note] of [
    ['哈啰单车'],['哈啰出行','骑行费'],['支付宝','哈啰 0 元骑行'],
    ['哈罗助力车'],['美团单车','骑行月卡抵扣'],['滴滴出行','青桔单车骑行订单'],
    ['','共享电单车骑行'],['HelloBike'],['哈啰出行','单车骑行费（月卡已抵扣）'],
    ['哈啰出行','本次骑行费'],['支付宝','哈啰 ０.００ 元骑行'],['哈啰出行','助力车骑行费']
  ]){
    const result=rideView([{...ride,merchant,note}],true)
    assert.equal(result.hidden,1,merchant+' '+note)
    assert.deepEqual(result.items,[])
  }
})

test('保留购卡、续费、非骑行业务和无明确骑行信息的零元交易',()=>{
  for(const [merchant,note] of [
    ['哈啰单车','购买骑行月卡'],['哈啰出行','骑行卡续费'],['美团单车月卡'],
    ['青桔单车','充值'],['哈啰顺风车'],['哈啰出行'],['美团外卖'],['哈啰骑行服'],
    ['骑行装备店'],['共享单车维修'],['单车店','购买头盔'],['食堂','零元券'],
    ['',''],['普通商户','骑行回家']
  ]){
    const bill={...ride,merchant,note,tags:'哈啰单车',category:'骑行'}
    assert.deepEqual(rideView([bill],true),{items:[bill],hidden:0},merchant+' '+note)
  }
})

test('月卡商品用优惠券抵扣仍属于购卡，不能被骑行抵扣规则误隐藏',()=>{
  const cards=['哈啰单车月卡','美团骑行次卡','青桔单车畅骑卡'].map(merchant=>({
    ...ride,merchant,note:'优惠券抵扣 10 元'
  }))
  assert.deepEqual(rideView(cards,true),{items:cards,hidden:0})
})

test('只认 bigint 零分支出，其他类型和非零分值原样保留',()=>{
  const keep=[1n,9007199254740993n,-1n,0,'0'].map(amount=>({...ride,amount}))
  for(const kind of ['INCOME','REFUND','TRANSFER'])keep.push({...ride,kind})
  assert.deepEqual(rideView(keep,true),{items:keep,hidden:0})
})

test('默认关闭，空账本及整月隐藏后仍能恢复原始顺序、记录和金额',()=>{
  const paid=Object.freeze({...ride,id:'2',amount:200n})
  const rows=Object.freeze([Object.freeze({...ride}),paid])
  assert.deepEqual(rideView(rows),{items:rows,hidden:0})
  assert.deepEqual(rideView([],true),{items:[],hidden:0})
  const {items,hidden}=rideView(rows,true)
  assert.equal(hidden,1)
  assert.equal(items[0],paid)
  assert.deepEqual(summary(items),summary(rows))
  assert.deepEqual(rideView(rows,false).items.map(t=>t.id),['1','2'])
  const month=rideView([ride],true)
  assert.equal(month.hidden,1)
  assert.deepEqual(month.items,[])
  assert.equal(outlook(month.items,ride.month,null,0n).trend.at(-1).net,null)
  assert.equal(outlook([ride],ride.month,null,0n).trend.at(-1).net,0n)
})

test('本月、全部月份及搜索结果分别计数，跨月分析保持非骑行金额',()=>{
  const previous={...ride,id:'2',month:'2026-11',date:new Date(2026,10,23),merchant:'青桔单车'}
  const paid={...ride,id:'3',amount:350n}
  const rows=[ride,previous,paid]
  const current=rows.filter(t=>t.month===ride.month)
  assert.deepEqual(rideView(current,true),{items:[paid],hidden:1})
  assert.deepEqual(rideView(rows,true),{items:[paid],hidden:2})
  const matches=filterBills(rows,{...defaultFilters,query:'哈啰'}).items
  assert.deepEqual(rideView(matches,true),{items:[paid],hidden:1})
  const report=outlook(rideView(rows,true).items,ride.month,null,0n)
  assert.equal(report.previousNet,null)
  assert.equal(report.net,350n)
  assert.equal(report.days[9].count,1)
})

function preference(t){
  const values=new Map()
  const storage={
    getItem:key=>values.get(key)??null,
    setItem:(key,value)=>values.set(key,value),
    removeItem:key=>values.delete(key)
  }
  const scope=effectScope()
  const device=ref()
  globalThis.window={localStorage:storage}
  t.after(()=>{scope.stop();delete globalThis.window})
  const hidden=scope.run(()=>useRidePreference(()=>device.value))
  return {values,device,hidden}
}

test('浏览器偏好按账号隔离，切换即复位，回到原账号可恢复且不存明文标识',async t=>{
  const {device,values,hidden}=preference(t)
  device.value={id:'session_first',username:'Demo_user'}
  assert.equal(hidden.value,false)
  hidden.value=true
  await t.waitFor(()=>assert.equal(values.size,1))
  assert.deepEqual([...values.values()],['1'])
  assert.doesNotMatch([...values.keys()].join(''),/demo_user|session_first/i)
  device.value={id:'session_next',username:'another_user'}
  assert.equal(hidden.value,false)
  device.value={id:'session_back',username:'demo_user'}
  await t.waitFor(()=>assert.equal(hidden.value,true))
  hidden.value=false
  assert.equal(values.size,0)
})

test('仅有当前会话时不串用偏好，缺少身份或存储被禁用时仍可操作',async t=>{
  const {device,values,hidden}=preference(t)
  hidden.value=true
  assert.equal(hidden.value,true)
  assert.equal(values.size,0)
  device.value={id:'only_this_session'}
  assert.equal(hidden.value,false)
  hidden.value=true
  await t.waitFor(()=>assert.equal(values.size,1))
  assert.doesNotMatch([...values.keys()].join(''),/only_this_session/)
  device.value={id:'other_session'}
  assert.equal(hidden.value,false)
  device.value={id:'only_this_session'}
  await t.waitFor(()=>assert.equal(hidden.value,true))
  Object.defineProperty(window,'localStorage',{get(){throw Error('禁止访问')}})
  hidden.value=false
  assert.equal(hidden.value,false)
  hidden.value=true
  assert.equal(hidden.value,true)
})
