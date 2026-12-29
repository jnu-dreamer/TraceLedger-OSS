import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createCipheriv, pbkdf2Sync, randomBytes } from 'node:crypto'
import { snapshotOf, unlockSnapshot, unlock, clusters, summary, yuan, advicePrompt } from '../src/ledger.ts'

const valid = {schemaVersion:1,exportedAt:1797235200000,accounts:[],categories:[{id:1,name:'私人分类'}],
    transactions:[{id:1,merchant:'模拟店铺',categoryId:1,amountCents:1250,type:'EXPENSE',status:'CONFIRMED',occurredAt:1797235200000}]}
export function seal(payload, password) {
  const prefix = 'TraceLedger-v1:', salt=randomBytes(16), iv=randomBytes(12)
  const key = pbkdf2Sync(password, salt, 600000, 32, 'sha256')
  const aes = createCipheriv('aes-256-gcm',key,iv)
  aes.setAAD(Buffer.from(prefix))
  return prefix + Buffer.concat([salt,iv,aes.update(payload,'utf8'),aes.final(),aes.getAuthTag()]).toString('base64')
}
test('Android v1 envelope authenticates password, header and ciphertext', async () => {
  const cipher=seal(JSON.stringify(valid).replace('1250','9007199254740993'),'测试口令12345')
  const rows=await unlock(cipher,'测试口令12345')
  assert.equal(rows[0].amount,9007199254740993n)
  assert.equal(yuan(rows[0].amount),'90,071,992,547,409.93')
  assert.equal(rows[0].category,'私人分类')
  await assert.rejects(unlock(cipher,'wrong'))
  await assert.rejects(unlock(cipher.replace('v1','v0'),'测试口令12345'))
  await assert.rejects(unlock(cipher.slice(0,-8)+'AAAAAAAA','测试口令12345'))
})
test('snapshot reads the Android global budget and timestamp without substituting a category limit',async()=>{
  const data={...valid,budgets:[{id:4,categoryId:1,limitCents:300},{id:1,categoryId:null,limitCents:12345}]}
  const snapshot=await unlockSnapshot(seal(JSON.stringify(data),'example-key'),'example-key')
  assert.equal(snapshot.budget,12345n)
  assert.equal(+snapshot.asOf,data.exportedAt)
  assert.equal(snapshot.entries.length,1)
})
test('totals separate transfer, pending, refund and earned income',()=>{
  const rows=['EXPENSE','INCOME','TRANSFER','REFUND','EXPENSE'].map((kind,i)=>({
    kind, amount:[3000n,1200n,10000n,500n,100n][i], confirmed:i!==4,category:'私人分类',merchant:'模拟店铺'
  }))
  const stats=summary(rows)
  assert.equal(stats.spend,2500n)
  assert.equal(stats.income,1200n)
  assert.equal(stats.balance,-1300n)
  const ask=advicePrompt('2026-12',rows)
  assert.ok(ask.includes('25.00') && ask.includes('其他'))
  assert.ok(!ask.includes('私人分类') && !ask.includes('模拟店铺'))
})
test('local clustering uses lower median and skips sparse data',()=>{
  assert.equal(clusters([3n,4n]),null)
  const result=clusters([120n,110n,100n,1000n,1000n,1100n,1200n,1300n,8000n])
  assert.equal(result.unusual,1)
  assert.equal(result.bands.reduce((sum,g)=>sum+g.count,0),9)
  assert.equal(result.bands[0].median,110n)
})

test('明细保留本地可读字段，兼容缺少账号和来源的历史备份，不暴露原始凭据',()=>{
  const id=9007199254740993n
  const raw={schemaVersion:1n,accounts:[{id,name:'校园卡'},{id:2n,name:'钱包'}],categories:[{id:1n,name:'其他'}],
    transactions:[{id,amountCents:567n,type:'TRANSFER',categoryId:1n,accountId:id,targetAccountId:2n,
      merchant:'',note:'分摊',tagsCsv:'同学,代付',sourceChannel:'SMS',status:'CONFIRMED',affectsBalance:true,occurredAt:12345n}],
    captureTraces:[{transactionId:id,channel:'NOTIFICATION',rawEvidence:'不可显示原文'}]}
  const [t]=snapshotOf(raw).entries
  assert.equal(t.account,'校园卡')
  assert.equal(t.target,'钱包')
  assert.deepEqual(t.channels,['短信','支付通知'])
  assert.equal(t.affectsBalance,true)
  assert.equal(JSON.stringify(t,(_,v)=>typeof v==='bigint'?String(v):v).includes('不可显示原文'),false)
  const [old]=snapshotOf({...raw,accounts:undefined,captureTraces:undefined}).entries
  assert.equal(old.account,undefined)
  assert.deepEqual(old.channels,['短信'])
})

test('分组明细按原分组的金额范围回查，包含每笔正支出且不重复',()=>{
  const values=[120n,110n,100n,1000n,1000n,1100n,1200n,1300n,8000n]
  const {bands}=clusters(values)
  for(const b of bands)assert.equal(values.filter(x=>x>=b.min&&x<=b.max).length,b.count)
  for(const x of values)assert.equal(bands.filter(b=>x>=b.min&&x<=b.max).length,1)
})

test('晚于快照的交易可核对但不改变截止时的收支',()=>{
  const {entries}=snapshotOf({schemaVersion:1n,exportedAt:100n,categories:[],
    transactions:[100n,101n].map(id=>({id,occurredAt:id,amountCents:id,type:'EXPENSE',status:'CONFIRMED'}))})
  assert.deepEqual(entries.map(row=>row.afterCutoff),[true,false])
  assert.equal(summary(entries).spend,100n)
})

test('同一版同步账本刷新后计入刚到时的交易，原始备份仍按导出时间统计',()=>{
  const data={schemaVersion:1n,exportedAt:100n,categories:[],
    transactions:[100n,105n,110n,111n].map(id=>({id,occurredAt:id,amountCents:id,type:'EXPENSE',status:'CONFIRMED'}))}
  const original=structuredClone(data)
  const opened=snapshotOf(data,{syncNow:105})
  assert.equal(+opened.asOf,105)
  assert.equal(summary(opened.entries).spend,205n)

  const refreshed=snapshotOf(data,{syncNow:110})
  assert.equal(+refreshed.asOf,110)
  assert.deepEqual(refreshed.entries.map(row=>row.afterCutoff),[true,false,false,false])
  assert.equal(summary(refreshed.entries).spend,315n)
  assert.equal(summary(opened.entries).spend,205n)
  assert.deepEqual(data,original)
  const backup=snapshotOf(data)
  assert.equal(+backup.asOf,100)
  assert.equal(summary(backup.entries).spend,100n)
})

test('同步账本的导出时间快于浏览器时，未来收入仍只显示在明细中',()=>{
  const data={schemaVersion:1n,exportedAt:120n,categories:[],
    transactions:[{id:1n,occurredAt:111n,amountCents:500n,type:'INCOME',status:'CONFIRMED'}]}
  const view=snapshotOf(data,{syncNow:110})
  assert.equal(view.entries[0].afterCutoff,true)
  assert.equal(summary(view.entries).income,0n)
  assert.equal(summary(snapshotOf(data).entries).income,500n)
})


test('消费笔数相同也能看见支出占比的差异',()=>{
  const {bands}=clusters([100n,110n,120n,1000n,1010n,1020n,5000n,5100n,5200n])
  assert.deepEqual(bands.map(t=>t.spendingPercent),[2,16,82])
  assert.deepEqual(bands.map(t=>t.count),[3,3,3])
})


test('近似定价不强行分档，不因一分差额报警，孤立大额单独呈现',()=>{
  const flat=clusters(Array(19).fill(1000n).concat(1001n))
  assert.equal(flat.unusual,0)
  assert.equal(flat.bands.length,1)
  assert.equal(clusters(Array.from({length:15},(_,i)=>1000n+BigInt(i))).bands.length,1)
  const book=clusters(Array.from({length:11},(_,i)=>1000n+BigInt(i*10)).concat(26000n))
  assert.deepEqual(book.bands.map(b=>[b.count,b.median]),[[11,1050n],[1,26000n]])
  assert.equal(book.unusual,1)
})

test('高频小额不应掩盖中间消费档',()=>{
  const values=[...Array.from({length:25},(_,i)=>388n+BigInt(i)),
    ...Array.from({length:8},(_,i)=>1796n+BigInt(i)),7000n]
  const {bands}=clusters(values)
  assert.deepEqual(bands.map(b=>b.count),[25,8,1])
  assert.deepEqual(bands.map(b=>b.median),[400n,1799n,7000n])
})
