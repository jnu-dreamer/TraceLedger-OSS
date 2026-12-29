import test from 'node:test'
import assert from 'node:assert/strict'
import { randomBytes } from 'node:crypto'
import * as ledger from '../src/ledger.ts'
import * as sync from '../src/sync.ts'
import { outlook } from '../src/outlook.ts'

const now=1797200000000n, id=9007199254740993n
const account={id:1n,name:'模拟账户',type:'CASH',balanceCents:2500n,cardLast4:null,
  creditLimitCents:null,billingDay:null,repaymentDay:null,isArchived:false}
const category={id:1n,name:'餐饮',type:'EXPENSE',iconKey:'food',sortOrder:1n,isSystem:true}
const tx={id,amountCents:100n,type:'EXPENSE',categoryId:1n,accountId:1n,targetAccountId:null,
  linkedTransactionId:null,merchant:'模拟商户',note:'',tagsCsv:'午餐',occurredAt:now,status:'CONFIRMED',
  sourceChannel:'MANUAL',dedupFingerprint:'test',mergeConfidence:0.87,affectsBalance:true}
const data={schemaVersion:1n,exportedAt:now,accounts:[account,{...account,id:2n,balanceCents:-10n}],
  categories:[category,{...category,id:2n,name:'交通'},{...category,id:3n,type:'INCOME',name:'收入'}],
  transactions:[tx],budgets:[{id:1n,categoryId:null,limitCents:4000n}],captureTraces:[],merchantRules:[],recurringBills:[]}
const changes={amountCents:200n,merchant:'测试商户',note:'测试备注',categoryId:2n}

test('只允许七表及字段完整、主外键有效的手机账本进入同步',()=>{
  assert.equal(sync.validateLedger(data),data)
  for(const bad of [{recurringBills:undefined},{transactions:[tx,tx]},
    {transactions:[{...tx,note:undefined}]},{transactions:[{...tx,accountId:55n}]},
    {accounts:[{...account,balanceCents:2n**63n}]},{categories:[]}]){
    assert.throws(()=>sync.validateLedger({...data,...bad}))
  }
})

test('金额使用精确整数分，编辑即时更新月度、聚类和分类，不改变旧账本',()=>{
  assert.equal(sync.parseAmount('90071992547409.93'),9007199254740993n)
  for(const bad of ['0','-1','0.005','2e2','92233720368547758.08'])assert.throws(()=>sync.parseAmount(bad))
  const original={...data,transactions:[tx,...Array.from({length:8},(_,i)=>({...tx,id:BigInt(i+1)}))]}
  const draft=sync.editTransaction(original,id,changes)
  assert.deepEqual(draft.transactions[0],{...tx,...changes})
  assert.equal(draft.accounts[0].balanceCents,2400n)
  assert.equal(original.accounts[0].balanceCents,2500n)
  const {entries,asOf,budget}=ledger.snapshotOf(draft)
  assert.equal(ledger.summary(entries).spend,1000n)
  assert.equal(ledger.clusters(entries.map(t=>t.amount)).unusual,1)
  assert.equal(outlook(entries,entries[0].month,asOf,budget).profile[1].name,'交通')
})

test('与手机一致处理转账、退款、待确认、未入账、溢出和关联删除',()=>{
  for(const [patch,a,b] of [[{type:'TRANSFER',targetAccountId:2n},2400n,90n],
    [{type:'TRANSFER'},2500n,-10n],[{type:'REFUND'},2600n,-10n],
    [{type:'INCOME',status:'PENDING'},2600n,-10n],[{affectsBalance:false},2500n,-10n]]){
    const d=sync.editTransaction({...data,transactions:[{...tx,...patch}]},id,{amountCents:200n})
    assert.deepEqual(d.accounts.map(r=>r.balanceCents),[a,b])
  }
  assert.throws(()=>sync.editTransaction({...data,accounts:[{...account,balanceCents:-(2n**63n)}]},id,changes))
  assert.throws(()=>sync.deleteTransaction({...data,captureTraces:[{transactionId:id}]},id))
  const linked={...data,transactions:[tx,{...tx,id:5n,type:'REFUND',linkedTransactionId:id}]}
  for(const key of [id,5n]){
    assert.throws(()=>sync.deleteTransaction(linked,key))
    assert.throws(()=>sync.editTransaction(linked,key,changes))
  }
  assert.throws(()=>sync.editTransaction(data,id,{categoryId:3n}))
})

test('新增使用随机高位正安全整数，删除还原余额，增量只含真实变更',()=>{
  const d=sync.addTransaction(data,{...changes,accountId:1n,type:'EXPENSE',occurredAt:now})
  const t=d.transactions[1]
  assert.ok(t.id>2n**48n&&t.id<=9007199254740991n)
  assert.equal(t.sourceChannel,'MANUAL')
  assert.equal(d.accounts[0].balanceCents,2300n)
  sync.validateLedger(d)
  assert.deepEqual(sync.deleteTransaction(d,t.id).accounts,data.accounts)
  const cut=sync.deleteTransaction(data,id)
  assert.deepEqual(sync.makeDelta(data,cut,7),{schemaVersion:1n,exportedAt:cut.exportedAt,base:7n,
    upserts:{accounts:[{...account,balanceCents:2600n}]},deletes:{transactions:[id]}})
})

test('冲突只重放本地改动，保留手机其他字段、其他交易和已校正余额',()=>{
  const local=sync.editTransaction(data,id,changes)
  const remote={...data,transactions:[{...tx,amountCents:150n,tagsCsv:'手机'}, {...tx,id:4n}],
    accounts:[{...account,balanceCents:700n}]}
  const plan=sync.reconcile(data,local,remote)
  assert.equal(plan.conflicts.length,1)
  assert.throws(()=>plan.resolve({}))
  const kept=plan.resolve({[id]:'local'})
  assert.deepEqual(kept.transactions,[{...tx,...changes,tagsCsv:'手机'},remote.transactions[1]])
  assert.equal(kept.accounts[0].balanceCents,650n)
  assert.deepEqual(plan.resolve({[id]:'remote'}).transactions,remote.transactions)
  const parallel=sync.reconcile(data,local,{...data,transactions:[{...tx,tagsCsv:'新标签'}]})
  assert.equal(parallel.conflicts.length,0)
  assert.equal(parallel.resolve({}).transactions[0].tagsCsv,'新标签')
  const deleted=sync.reconcile(data,local,{...data,transactions:[]})
  assert.throws(()=>deleted.resolve({[id]:'local'}))
})

test('原样应用与两端改成同一金额时保留原统计截止日及云端校准余额',()=>{
  const unchanged=sync.editTransaction(data,id,{amountCents:100n,merchant:tx.merchant,note:'',categoryId:1n})
  assert.equal(unchanged.exportedAt,now)
  const local=sync.editTransaction(data,id,{amountCents:200n})
  const remote={...data,transactions:[{...tx,amountCents:200n,note:'手机已核对'}],
    accounts:[{...account,balanceCents:1700n}]}
  assert.deepEqual(sync.reconcile(data,local,remote).resolve({}),remote)
})

test('同一笔交易的置信度由 1.0 序列化为 1 不产生增量或虚假删除冲突',async()=>{
  const original={...data,transactions:[{...tx,mergeConfidence:1.0}]}
  const codec=await ledger.portableCodec(randomBytes(16).toString('hex'))
  const roundTrip=sync.validateLedger(await codec.open(await codec.seal(original)))
  assert.deepEqual(sync.makeDelta(original,roundTrip,1).upserts,{})
  const plan=sync.reconcile(original,sync.deleteTransaction(original,id),roundTrip)
  assert.deepEqual(plan.conflicts,[])
  assert.equal(plan.resolve({}).accounts[0].balanceCents,2600n)
})

test('云端已改用另一账户时，旧草稿不能删除新账户上的流水并冲回余额',()=>{
  const remote={...data,transactions:[{...tx,accountId:2n}]}
  const plan=sync.reconcile(data,sync.deleteTransaction(data,id),remote)
  assert.throws(()=>plan.resolve({[id]:'local'}),/账户/)
  assert.equal(plan.resolve({[id]:'remote'}),remote)
})

test('撤回全部编辑或删除刚新增的交易后恢复已保存的统计截止日',()=>{
  const base={revision:2,data}
  const draft=sync.editTransaction(data,id,{amountCents:123n})
  assert.equal(sync.draftState(base,draft).pending,1)
  const restored=sync.editTransaction(draft,id,{amountCents:100n})
  const added=sync.addTransaction(data,{...changes,accountId:1n,type:'EXPENSE',occurredAt:now})
  for(const reverted of [restored,sync.deleteTransaction(added,added.transactions.at(-1).id)]){
    assert.equal(sync.draftState(base,reverted).pending,0)
    assert.equal(sync.draftState(base,reverted).data.exportedAt,now)
  }
})

test('手机时钟稍快时编辑不能让原来可见的交易从账单和月度分析中消失',()=>{
  const ahead=BigInt(Date.now()+60000)
  const original={...data,exportedAt:ahead,transactions:[{...tx,occurredAt:ahead}]}
  assert.equal(sync.exportTime(original),ahead,'首次同步也要保留手机的统计截止时间')
  const draft=sync.editTransaction(original,id,{amountCents:200n})
  const {entries,asOf,budget}=ledger.snapshotOf(draft)
  assert.equal(outlook(entries,entries[0].month,asOf,budget).net,200n)
  assert.equal(draft.accounts[0].balanceCents,2400n)
})

test('保存回执丢失后以解密的七表核对草稿，不把余额或预算不同的版本当成同一份',async()=>{
  const draft=sync.editTransaction(data,id,changes)
  const codec=await ledger.portableCodec(randomBytes(16).toString('hex'))
  const blob=await codec.seal(sync.makeDelta(data,draft,2))
  const head=await sync.readLog({revision:3,entries:[{revision:3,kind:'delta',blob}]},codec,{revision:2,data})
  assert.equal(sync.draftState(head,draft).matches,true)
  for(const changed of [{accounts:data.accounts},{budgets:[]},{transactions:data.transactions}]){
    const different={...head,data:{...head.data,...changed}}
    assert.equal(sync.draftState(different,draft).matches,false)
  }
})

test('WebCrypto 互通、密文请求、快照裁剪、增量回放和版本断层保护',async()=>{
  const secret=randomBytes(16).toString('hex')
  const codec=await ledger.portableCodec(secret)
  const log={revision:0,entries:[]}
  const post=async body=>{
    assert.deepEqual(Object.keys(body).sort(),['base','blob','kind'])
    assert.match(body.blob,/^TraceLedger-v1:[A-Za-z0-9+/]+=*$/)
    assert.equal(body.base,log.revision)
    const revision=++log.revision
    log.entries.push({revision,kind:body.kind,blob:body.blob})
    return {revision}
  }
  assert.equal(await sync.readLog(log,codec),null)
  await sync.publish(null,data,codec,post)
  assert.equal(log.entries[0].kind,'snapshot')
  assert.equal((await ledger.unlock(log.entries[0].blob,secret))[0].id,String(id))
  const start=await sync.readLog(log,codec)
  const draft=sync.editTransaction(start.data,id,changes)
  await sync.publish(start,draft,codec,post)
  assert.equal(log.entries[1].kind,'delta')
  assert.deepEqual(await codec.open(log.entries[1].blob),{schemaVersion:1n,exportedAt:draft.exportedAt,base:1n,
    upserts:{accounts:[{...account,balanceCents:2400n}],transactions:[{...tx,...changes}]},deletes:{}})
  assert.deepEqual((await sync.readLog(log,codec)).data,draft)
  await assert.rejects(sync.readLog({...log,revision:3},codec))
  await assert.rejects(sync.readLog({revision:3,entries:[{...log.entries[1],revision:3}]},codec,start))
  assert.equal((await sync.readLog({revision:33,entries:[{...log.entries[0],revision:33}]},codec,start)).revision,33)
})

test('每 16 版做快照，413 同基线重试，409 不强写，锁定时禁止继续发布',async()=>{
  const codec={seal:async()=> 'TraceLedger-v1:fixture'}
  const next=sync.editTransaction(data,id,changes)
  const sent=[]
  const post=async({base,kind})=>{
    sent.push([base,kind])
    if(kind==='delta')throw Object.assign(Error(),{status:413})
    return {revision:base+1}
  }
  await sync.publish({revision:16,data},next,codec,post)
  await sync.publish({revision:32,data},next,codec,post)
  await sync.publish({revision:31,data},next,codec,post)
  assert.deepEqual(sent,[[16,'snapshot'],[32,'snapshot'],[31,'delta'],[31,'snapshot']])
  let attempts=0
  await assert.rejects(sync.publish({revision:1,data},next,codec,async()=>{
    attempts++;throw Object.assign(Error(),{status:409})
  }),{status:409})
  assert.equal(attempts,1)
  await assert.rejects(sync.publish({revision:1,data},next,codec,post,()=>false))
  assert.equal(sent.length,4)
})

test('七表增量顺序、完整行与上版号校验，拒绝缺表、错版和重复行',()=>{
  const trace={id:6n,transactionId:id,channel:'MANUAL',packageName:'',sanitizedSnippet:'',capturedAt:now,ruleId:'',rawEvidence:''}
  const changed={...data,accounts:[{...account,name:'更名'},data.accounts[1]],categories:[category,data.categories[1]],
    transactions:[{...tx,note:'手机备注'}],budgets:[],captureTraces:[trace],
    recurringBills:[{id:5n,name:'月费',amountCents:200n,type:'EXPENSE',categoryId:2n,accountId:2n,
      dayOfMonth:1n,lastPostedYm:'',enabled:true,createdAt:now}],
    merchantRules:[{id:7n,merchantKeyword:'测试',categoryId:2n,hitCount:1n,updatedAt:now}]}
  const patch=sync.makeDelta(data,changed,3)
  assert.deepEqual(sync.applyDelta(data,patch,3),changed)
  assert.deepEqual(patch.deletes,{categories:[3n],budgets:[1n]})
  for(const bad of [{base:4n},{deletes:undefined},{upserts:{extra:[]}},
      {upserts:{transactions:[{id}]}},{upserts:{transactions:[tx,tx]}},{deletes:{transactions:[99n]}}])
    assert.throws(()=>sync.applyDelta(data,{...patch,...bad},3))
})

test('旧请求层不传状态码时按日志总字节数提前压缩，保存后重置计数',async()=>{
  const codec={seal:async()=> 'TraceLedger-v1:fixture'}
  const next=sync.editTransaction(data,id,changes)
  const sent=[]
  const head=await sync.publish({revision:11,data,bytes:32*1024*1024-1,count:11},next,codec,async body=>{
    sent.push(body.kind)
    return {revision:12}
  })
  assert.deepEqual(sent,['snapshot'])
  assert.equal(head.count,1)
  assert.equal(head.bytes,'TraceLedger-v1:fixture'.length)
})

test('手机改动其他字段时不会重写网页未触及的内容，手机新增来源后禁止删除',()=>{
  const local=sync.deleteTransaction(data,id)
  const remote={...data,captureTraces:[{transactionId:id}]}
  const plan=sync.reconcile(data,local,remote)
  assert.equal(plan.conflicts.length,1)
  assert.throws(()=>plan.resolve({[id]:'local'}))
  assert.equal(plan.resolve({[id]:'remote'}),remote)
})
