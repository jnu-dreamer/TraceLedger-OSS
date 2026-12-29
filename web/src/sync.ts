/** 与 Android LedgerBackupPayload 对应。所有整数都由 lossless-json 读作 bigint。 */
const max=9223372036854775807n
const long=(v:unknown):v is bigint=>typeof v==='bigint'&&v>=-max-1n&&v<=max
const positive=(v:unknown):v is bigint=>long(v)&&v>0n
const integer=(v:unknown):v is bigint=>long(v)&&v>=-2147483648n&&v<=2147483647n
const text=(v:unknown):v is string=>typeof v==='string'
const flag=(v:unknown):v is boolean=>typeof v==='boolean'
const optional=<T>(check:(v:unknown)=>v is T)=>(v:unknown):v is T|null=>v===null||check(v)
const oneOf=(...values:string[])=>(v:unknown):v is string=>text(v)&&values.includes(v)
const kind=oneOf('INCOME','EXPENSE','TRANSFER','REFUND')
const channel=oneOf('MANUAL','NOTIFICATION','SMS','ACCESSIBILITY','OCR','CSV_IMPORT')
const date=(v:unknown):v is bigint=>long(v)&&Number.isFinite(+new Date(Number(v)))
const schema={
  accounts:{id:positive,name:text,type:oneOf('WECHAT','ALIPAY','DEBIT_CARD','CREDIT_CARD','CAMPUS_CARD','CASH'),
    cardLast4:optional(text),balanceCents:long,creditLimitCents:optional(long),
    billingDay:optional(integer),repaymentDay:optional(integer),isArchived:flag},
  categories:{id:positive,name:text,type:kind,iconKey:text,sortOrder:integer,isSystem:flag},
  budgets:{id:positive,categoryId:optional(positive),limitCents:long},
  transactions:{id:positive,amountCents:long,type:kind,categoryId:positive,accountId:positive,
    targetAccountId:optional(positive),linkedTransactionId:optional(positive),merchant:text,note:text,
    tagsCsv:text,occurredAt:date,status:oneOf('PENDING','CONFIRMED'),sourceChannel:channel,
    dedupFingerprint:text,mergeConfidence:(v:unknown):v is number|bigint=>long(v)||Number.isFinite(v),affectsBalance:flag},
  captureTraces:{id:positive,transactionId:positive,channel,packageName:text,sanitizedSnippet:text,
    capturedAt:long,ruleId:text,rawEvidence:text},
  merchantRules:{id:positive,merchantKeyword:text,categoryId:positive,hitCount:integer,updatedAt:long},
  recurringBills:{id:positive,name:text,amountCents:positive,type:kind,categoryId:positive,accountId:positive,
    dayOfMonth:integer,lastPostedYm:text,enabled:flag,createdAt:long}
}
type Table=keyof typeof schema
type Fields<S>={[K in keyof S]: S[K] extends (v:unknown)=>v is infer V ? V : never}
export type Ledger={schemaVersion:bigint,exportedAt:bigint}&{[K in Table]:Fields<typeof schema[K]>[]}
export type Transaction=Ledger['transactions'][number]
type Row=Ledger[Table][number]
const tables=Object.keys(schema) as Table[]
function requireValid(valid:unknown):asserts valid {
  if(!valid)throw Error('同步账本不完整，或存在无效字段和关联')
}
function ids(rows:{id:bigint}[]){
  const result=new Set(rows.map(row=>row.id))
  requireValid(result.size===rows.length)
  return result
}
function validateRows(table:Table,rows:Row[]){
  requireValid(Array.isArray(rows))
  const fields=Object.entries(schema[table])
  for(const row of rows){
    requireValid(row&&fields.every(([key,check])=>check(row[key as keyof Row])))
  }
  return ids(rows)
}
export function validateLedger(value:unknown):Ledger {
  const data=value as Ledger
  requireValid(data?.schemaVersion===1n&&date(data.exportedAt)&&data.exportedAt>0n)
  const keys=new Map(tables.map(k=>[k,validateRows(k,data[k])]))
  const accounts=keys.get('accounts')!,categories=keys.get('categories')!,transactions=keys.get('transactions')!
  requireValid(accounts.size&&categories.size)
  for(const t of data.transactions){
    requireValid(t.amountCents>=0n&&accounts.has(t.accountId)&&categories.has(t.categoryId))
    requireValid(t.targetAccountId===null||t.targetAccountId!==t.accountId&&accounts.has(t.targetAccountId))
    requireValid(t.linkedTransactionId===null||t.linkedTransactionId!==t.id&&transactions.has(t.linkedTransactionId))
  }
  for(const t of data.captureTraces)requireValid(transactions.has(t.transactionId))
  for(const b of data.budgets)requireValid(b.categoryId===null||categories.has(b.categoryId))
  for(const r of data.merchantRules)requireValid(categories.has(r.categoryId))
  requireValid(new Set(data.merchantRules.map(r=>r.merchantKeyword)).size===data.merchantRules.length)
  for(const b of data.recurringBills)requireValid(accounts.has(b.accountId)&&categories.has(b.categoryId)&&b.dayOfMonth>=1n&&b.dayOfMonth<=31n)
  return data
}

export function parseAmount(value:string){
  const match=/^(\d{1,17})(?:\.(\d{1,2}))?$/.exec(value.trim())
  if(!match)throw Error('请输入正数金额，最多两位小数')
  const n=BigInt(match[1])*100n+BigInt((match[2]||'').padEnd(2,'0'))
  if(!positive(n))throw Error('金额须大于零且在可记账范围内')
  return n
}
function linked(data:Ledger,t:Transaction){
  return t.linkedTransactionId!==null||data.transactions.some(x=>x.linkedTransactionId===t.id)
}
export function deletionBlocked(data:Ledger,t:Transaction){
  return linked(data,t)||data.captureTraces.some(x=>x.transactionId===t.id)
}
export function exportTime(data:Ledger){
  // 浏览器时钟可能落后于手机，避免首次同步或编辑时统计截止时间倒退。
  const now=BigInt(Date.now())
  return now>data.exportedAt?now:data.exportedAt
}

/** 按 BalancePosting 撤销原分录、再记新分录，账户校准值保留。 */
function replace(data:Ledger,old?:Transaction,next?:Transaction):Ledger {
  const deltas=new Map<bigint,bigint>()
  function adjust(id:bigint,n:bigint){deltas.set(id,(deltas.get(id)??0n)+n)}
  function post(t:Transaction,sign:bigint){
    if(!t.affectsBalance)return
    const amount=sign*t.amountCents
    if(t.type==='TRANSFER'){
      if(t.targetAccountId===null)return
      adjust(t.targetAccountId,amount)
    }
    adjust(t.accountId,t.type==='INCOME'||t.type==='REFUND'?amount:-amount)
  }
  if(old)post(old,-1n)
  if(next)post(next,1n)
  const accounts=data.accounts.map(a=>{
    const diff=deltas.get(a.id)
    if(!diff)return a
    const balanceCents=a.balanceCents+diff
    if(!long(balanceCents))throw Error('账户余额超出范围')
    return {...a,balanceCents}
  })
  const transactions=old
    ?next?data.transactions.map(t=>t===old?next:t):data.transactions.filter(t=>t!==old)
    :[...data.transactions,next!]
  return {...data,accounts,transactions,exportedAt:exportTime(data)}
}
type Editable=Pick<Transaction,'amountCents'|'merchant'|'note'|'categoryId'>
function checkCategory(data:Ledger,type:string,id:bigint){
  if(!data.categories.some(c=>c.id===id&&(c.type===type||type==='REFUND'&&c.type==='EXPENSE')))
    throw Error('请选择与交易类型匹配的分类')
}
function findTransaction(data:Ledger,id:bigint){
  const t=data.transactions.find(t=>t.id===id)
  if(!t)throw Error('交易已不存在')
  return t
}
export function editTransaction(data:Ledger,id:bigint,patch:Partial<Editable>){
  const old=findTransaction(data,id)
  const next={...old,...patch}
  if(same(old,next))return data
  if(next.amountCents!==old.amountCents){
    if(!positive(next.amountCents))throw Error('金额超出范围')
    if(linked(data,old))throw Error('关联退款的金额请在手机端处理')
  }
  if(next.categoryId!==old.categoryId)checkCategory(data,next.type,next.categoryId)
  return replace(data,old,next)
}
export function deleteTransaction(data:Ledger,id:bigint){
  const old=findTransaction(data,id)
  if(deletionBlocked(data,old))throw Error('存在关联交易或采集凭据，请在手机端处理')
  return replace(data,old)
}
function insert(data:Ledger,t:Transaction){
  if(!data.accounts.some(a=>a.id===t.accountId&&!a.isArchived))throw Error('请选择可用账户')
  checkCategory(data,t.type,t.categoryId)
  if(data.transactions.some(x=>x.id===t.id))throw Error('交易编号已被占用')
  return replace(data,undefined,t)
}
export function addTransaction(data:Ledger,input:Editable&Pick<Transaction,'type'|'accountId'|'occurredAt'>){
  if(!['INCOME','EXPENSE'].includes(input.type)||!positive(input.amountCents)||!date(input.occurredAt))
    throw Error('请检查收支类型、金额和日期')
  let id:bigint
  do{
    id=(crypto.getRandomValues(new BigUint64Array(1))[0] & ((1n<<52n)-1n)) | (1n<<52n)
  }while(data.transactions.some(t=>t.id===id))
  return insert(data,{...input,id,targetAccountId:null,linkedTransactionId:null,tagsCsv:'',
    status:'CONFIRMED',sourceChannel:'MANUAL',dedupFingerprint:'',mergeConfidence:1n,affectsBalance:true})
}

function byId<T extends {id:bigint}>(rows:T[]){
  return new Map(rows.map(row=>[row.id,row]))
}
function same(a?:Row,b?:Row){
  return a===b||!!a&&!!b&&Object.keys(a).length===Object.keys(b).length&&
    Object.entries(a).every(([k,v])=>{
      // 只有置信度允许小数。JSON 往返后 1.0 会读成 1n，金额和编号仍严格比较。
      if(k==='mergeConfidence'&&'mergeConfidence' in b)return b.mergeConfidence==v
      return b[k as keyof Row]===v
    })
}
type Delta={schemaVersion:bigint,exportedAt:bigint,base:bigint,
  upserts:Partial<Record<Table,Row[]>>,deletes:Partial<Record<Table,bigint[]>>}
export function makeDelta(before:Ledger,after:Ledger,base:number):Delta {
  const delta:Delta={schemaVersion:1n,exportedAt:after.exportedAt,base:BigInt(base),upserts:{},deletes:{}}
  for(const k of tables){
    if(before[k]===after[k])continue
    const old=byId<Row>(before[k]),changed:Row[]=[]
    for(const row of after[k]){
      if(!same(old.get(row.id),row))changed.push(row)
      old.delete(row.id)
    }
    if(changed.length)delta.upserts[k]=changed
    if(old.size)delta.deletes[k]=[...old.keys()]
  }
  return delta
}
export function applyDelta(data:Ledger,value:unknown,base:number){
  const delta=value as Delta
  requireValid(delta?.schemaVersion===1n&&delta.base===BigInt(base))
  const next={...data,exportedAt:delta.exportedAt}
  for(const part of [delta.upserts,delta.deletes]){
    requireValid(part&&typeof part==='object'&&!Array.isArray(part)&&Object.keys(part).every(k=>Object.hasOwn(schema,k)))
  }
  for(const k of tables){
    const remove=delta.deletes[k],write=delta.upserts[k]
    if(remove===undefined&&write===undefined)continue
    const rows=byId<Row>(data[k])
    if(remove!==undefined){
      requireValid(Array.isArray(remove)&&remove.every(positive)&&new Set(remove).size===remove.length)
      for(const id of remove)requireValid(rows.delete(id))
    }
    if(write!==undefined){
      validateRows(k,write)
      for(const row of write)rows.set(row.id,row)
    }
    Object.assign(next,{[k]:[...rows.values()]})
  }
  return validateLedger(next)
}

type Kind='snapshot'|'delta'
type Envelope={kind:Kind,blob:string}
export type SyncLog={revision:number,entries:(Envelope&{revision:number})[]}
export type Versioned={revision:number,data:Ledger,bytes?:number,count?:number}
/** 撤回修改和核对保存回执共用七表比较。仅导出时间变化时沿用云端统计截止日。 */
export function draftState(base:Versioned,data:Ledger){
  if(data===base.data)return {data,pending:0,matches:true}
  const change=makeDelta(base.data,data,base.revision)
  const pending=(change.deletes.transactions?.length??0)+(change.upserts.transactions?.length??0)
  const matches=!Object.keys(change.upserts).length&&!Object.keys(change.deletes).length
  return {data:matches?base.data:data,pending,matches}
}
function advance(previous:Versioned|null,revision:number,data:Ledger,kind:Kind,size:number):Versioned{
  const tail=kind==='snapshot'?null:previous
  return {revision,data,bytes:(tail?.bytes??0)+size,count:(tail?.count??0)+1}
}
type Codec={open:(blob:string)=>Promise<unknown>,seal:(payload:object)=>Promise<string>}
const maxBlob=16*1024*1024
function checkActive(active:()=>boolean){
  if(!active())throw Error('账本已锁定')
}
export async function readLog(log:SyncLog,codec:Codec,from:Versioned|null=null,active=()=>true){
  let head=from
  requireValid(Number.isSafeInteger(log.revision)&&Array.isArray(log.entries)&&log.entries.length<=64)
  for(const {revision,kind,blob} of log.entries){
    checkActive(active)
    requireValid(Number.isSafeInteger(revision)&&revision>(head?.revision??0)&&revision<=log.revision)
    requireValid(kind==='snapshot'||kind==='delta'&&head&&revision===head.revision+1)
    requireValid(text(blob)&&blob.length<=maxBlob)
    let raw:unknown
    try{raw=await codec.open(blob)}
    catch{throw Error('同步密码错误或密文损坏')}
    checkActive(active)
    const data:Ledger=kind==='snapshot'?validateLedger(raw):applyDelta(head!.data,raw,head!.revision)
    head=advance(head,revision,data,kind,blob.length)
  }
  requireValid((head?.revision??0)===log.revision)
  return head
}
export function httpStatus(e:unknown){
  return (e as {status?:number})?.status
}
export async function publish(from:Versioned|null,data:Ledger,codec:Codec,
    post:(request:Envelope&{base:number})=>Promise<{revision:number}>,active=()=>true):Promise<Versioned>{
  checkActive(active)
  validateLedger(data)
  const base=from?.revision??0
  async function send(kind:Kind,payload:object){
    const blob=await codec.seal(payload)
    checkActive(active)
    if(blob.length>maxBlob)throw Object.assign(Error('同步密文超过 16 MiB'),{status:413})
    if(kind==='delta'&&((from?.bytes??0)+blob.length>32*1024*1024||(from?.count??0)>=64))
      throw Object.assign(Error('需要压缩同步记录'),{status:413})
    const result=await post({base,kind,blob})
    checkActive(active)
    requireValid(result.revision===base+1)
    return advance(from,result.revision,data,kind,blob.length)
  }
  if(from&&base%16!==0){
    try{return await send('delta',makeDelta(from.data,data,base))}
    catch(e){if(httpStatus(e)!==413)throw e}
  }
  checkActive(active)
  return send('snapshot',data)
}

export type Choices=Record<string,'local'|'remote'>
type Conflict={id:string,local?:Transaction,remote?:Transaction,reason:string}
const editable=['amountCents','merchant','categoryId','note'] as const

/** 只把网页编辑过的字段重放到新版，余额以新版为准重新过账。 */
export function reconcile(original:Ledger,draft:Ledger,latest:Ledger){
  const before=byId(original.transactions),local=byId(draft.transactions),remote=byId(latest.transactions)
  const conflicts:Conflict[]=[]
  const steps:((d:Ledger,choices:Choices)=>Ledger)[]=[]
  for(const key of new Set([...before.keys(),...local.keys()])){
    const a=before.get(key),b=local.get(key),c=remote.get(key)
    if(same(a,b)||same(b,c))continue
    const fields=editable.filter(k=>a?.[k]!==b?.[k])
    const patch=Object.fromEntries(fields.map(k=>[k,b?.[k]]))
    const id=String(key)
    const apply=(d:Ledger)=>{
      if(!a)return insert(d,b!)
      if(!b)return deleteTransaction(d,key)
      return editTransaction(d,key,patch)
    }
    let reason=''
    if(a&&b&&!c)reason='手机已删除此交易'
    else if(a&&c&&(a.type!==c.type||a.accountId!==c.accountId||a.targetAccountId!==c.targetAccountId||
      a.affectsBalance!==c.affectsBalance||a.linkedTransactionId!==c.linkedTransactionId))reason='交易账户或关联已改变'
    else{
      try{apply(latest)}catch(e){reason=(e as Error).message}
    }
    const conflict=!!reason||!same(a,c)&&(!b||!a||fields.some(k=>a[k]!==c?.[k]&&b[k]!==c?.[k]))
    if(conflict)conflicts.push({id,local:b,remote:c,reason})
    steps.push((d,choices)=>{
      if(conflict){
        if(choices[id]==='remote')return d
        if(reason||choices[id]!=='local')throw Error(reason||'请逐笔选择保留的版本')
      }
      return apply(d)
    })
  }
  return {conflicts,resolve:(choices:Choices)=>steps.reduce((d,step)=>step(d,choices),latest)}
}
