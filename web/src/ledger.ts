import { parse, stringify } from 'lossless-json'

const header = 'TraceLedger-v1:'
const utf8 = new TextEncoder()
export type Entry = {
  id: string, amount: bigint, merchant: string, category: string, kind: string,
  confirmed: boolean, date: Date, month: string, note?:string, tags?:string,
  account?:string, target?:string, channels?:string[], affectsBalance?:boolean, linked?:string, afterCutoff?:boolean
  /** 仅用于通用零元备注。true 表示骑行扣款，false 表示明确为其他业务。 */
  rideNotice?:boolean
}

/** asOf 是本次收支统计的截止时间，原账本的 exportedAt 保持不变。 */
export type Snapshot={entries:Entry[],budget:bigint,asOf:Date|null}

export async function unlock(text: string, password: string): Promise<Entry[]> {
  return (await unlockSnapshot(text,password)).entries
}

export async function unlockSnapshot(text: string, password: string): Promise<Snapshot> {
  return snapshotOf(await (await portableCodec(password)).open(text))
}

/** 口令输入后只持有不可导出的 PBKDF2 密钥。每份密文单独生成盐与 IV。 */
export async function portableCodec(password:string){
  const input=utf8.encode(password)
  const writable=password.trim().length>=8
  const seed=await crypto.subtle.importKey('raw',input,'PBKDF2',false,['deriveKey'])
    .finally(()=>input.fill(0))
  function derive(prefix:Uint8Array<ArrayBuffer>){
    return crypto.subtle.deriveKey({
      name:'PBKDF2',salt:prefix.slice(0,16),iterations:600000,hash:'SHA-256'
    },seed,{name:'AES-GCM',length:256},false,['encrypt','decrypt'])
  }
  const params=(prefix:Uint8Array<ArrayBuffer>)=>({
    name:'AES-GCM',iv:prefix.slice(16,28),additionalData:utf8.encode(header)
  })
  async function open(text:string){
    if(!text.startsWith(header)||text.length>32*1024*1024)throw Error('无效备份')
    const bytes=Uint8Array.from(atob(text.slice(header.length)),c=>c.charCodeAt(0))
    if(bytes.length<=44)throw Error('文件不完整')
    const plain=await crypto.subtle.decrypt(params(bytes),await derive(bytes),bytes.subarray(28))
    try{
      return parse(new TextDecoder('utf-8',{fatal:true}).decode(plain),null,
        s=>/^-?\d+$/.test(s)?BigInt(s):Number(s))
    }finally{new Uint8Array(plain).fill(0)}
  }
  async function seal(payload:object){
    if(!writable)throw Error('同步密码至少 8 位')
    const prefix=crypto.getRandomValues(new Uint8Array(28))
    const key=await derive(prefix)
    const plain=utf8.encode(stringify(payload))
    const encrypted=await crypto.subtle.encrypt(params(prefix),key,plain).finally(()=>plain.fill(0))
    const bytes=new Uint8Array(28+encrypted.byteLength)
    bytes.set(prefix)
    bytes.set(new Uint8Array(encrypted),28)
    let binary=''
    for(let i=0;i<bytes.length;i+=16384)binary+=String.fromCharCode(...bytes.subarray(i,i+16384))
    return header+btoa(binary)
  }
  return {open,seal}
}

/** 仅已解锁的同步账本传入本机时间。历史备份按导出时间统计，兼容缺少时间的旧版备份。 */
export function snapshotOf(payload:unknown,options?:{syncNow:number}):Snapshot {
  const raw=payload as {
    schemaVersion: bigint, exportedAt?:bigint, budgets?:{id:bigint,categoryId?:bigint|null,limitCents:bigint}[], categories: {id:bigint,name:string}[],
    accounts?:{id:bigint,name:string}[],
    captureTraces?:{transactionId:bigint,channel:string,rawEvidence?:string}[],
    transactions: {id:bigint, amountCents:bigint, type:string, categoryId:bigint, merchant:string,
      accountId?:bigint,targetAccountId?:bigint|null,sourceChannel?:string,linkedTransactionId?:bigint|null,affectsBalance?:boolean,
      status:string, occurredAt:bigint, note?:string, tagsCsv?:string}[]
  }
  if (raw.schemaVersion !== 1n || !Array.isArray(raw.categories) || !Array.isArray(raw.transactions))
    throw Error('备份版本不兼容')
  const accounts = new Map((Array.isArray(raw.accounts)?raw.accounts:[]).map(a=>[a.id,String(a.name??'')]))
  const channels=new Map([['MANUAL','手动记账'],['NOTIFICATION','支付通知'],['SMS','短信'],
    ['ACCESSIBILITY','无障碍识别'],['OCR','截图识别'],['CSV_IMPORT','账单导入']])
  const traces=new Map<bigint,Set<string>>()
  // 通用备注本身不能证明骑行。用 bigint 对应同笔通知，仅在此处提取布尔提示。
  const notices=new Map<bigint,boolean|undefined>()
  const noticeMerchant=/^(?:哈啰出行|(?:哈啰|美团|(?:滴滴)?青桔|共享)(?:(?:电?单车|助力车)(?:骑行)?|骑行)(?:支付|结算)?)$/
  for(const t of raw.transactions){
    if(typeof t.id!=='bigint'||t.id<=0n||t.amountCents!==0n||t.type!=='EXPENSE'||t.sourceChannel!=='NOTIFICATION'||
       String(t.note??'').replace(/\s/g,'')!=='免密/卡券0元实付')continue
    const name=String(t.merchant??'').replace(/\s/g,'').replace(/哈罗/g,'哈啰')
    if(noticeMerchant.test(name))notices.set(t.id,undefined)
  }
  // 仅扫描支付首句，忽略逗号后的营销内容。多条通知中明确的非骑行业务优先。
  const excluded=/购买|购卡|开卡|开通|续费|续卡|充值|押金|退款|转账|顺风车|打车|保险|失败|关闭|取消|优惠券|抵扣券/
  const passSale=/(?:月|周|季|年|次|会员|骑行|单车|助力车)卡(?!抵扣|减免)/
  const autoDebit=/免密(?:\/自动扣款)?支付|自动扣款/
  const rideCharge=/(?:骑行(?:费用?|订单|服务费)|(?:单车|助力车)(?:使用费|租赁费|订单))(?:支付|结算|抵扣)?(?:$|[·（(：:\d-])/
  if(Array.isArray(raw.captureTraces))for(const trace of raw.captureTraces){
    const name=channels.get(trace.channel)
    if(!name)continue
    const group=traces.get(trace.transactionId)??new Set<string>()
    group.add(name)
    traces.set(trace.transactionId,group)
    const id=trace.transactionId
    if(trace.channel!=='NOTIFICATION'||!notices.has(id)||notices.get(id)===false||typeof trace.rawEvidence!=='string')continue
    const payment=trace.rawEvidence.split(/[，,]/,1)[0].replace(/\s/g,'')
    if(excluded.test(payment)||passSale.test(payment))notices.set(id,false)
    else if(autoDebit.test(payment)||rideCharge.test(payment))notices.set(id,true)
  }
  const names = new Map(raw.categories.map(c=>[c.id,String(c.name)]))
  const limit=raw.budgets?.find(b=>b.id===1n&&b.categoryId==null)?.limitCents
  const budget=typeof limit==='bigint'&&limit>0n&&limit<=9223372036854775807n?limit:0n
  const exportedAt=typeof raw.exportedAt==='bigint'&&raw.exportedAt>0n?new Date(Number(raw.exportedAt)):null
  if(exportedAt&&!Number.isFinite(+exportedAt))throw Error('备份时间无效')
  const asOf=options?new Date(options.syncNow):exportedAt
  if(asOf&&!Number.isFinite(+asOf))throw Error('统计时间无效')
  const entries=raw.transactions.map(t=>{
    const date = new Date(Number(t.occurredAt))
    if (!Number.isFinite(+date) || typeof t.amountCents !== 'bigint' || t.amountCents<0n ||
        t.amountCents>9223372036854775807n || !['INCOME','EXPENSE','TRANSFER','REFUND'].includes(t.type))
      throw Error('记录无效')
    const sources=new Set<string>()
    const main=channels.get(t.sourceChannel||'')
    if(main)sources.add(main)
    traces.get(t.id)?.forEach(name=>sources.add(name))
    const rideNotice=notices.get(t.id)
    return {id:String(t.id), amount:t.amountCents, kind:t.type, afterCutoff:!!asOf&&date>asOf,
      ...(rideNotice===undefined?{}:{rideNotice}),
      account:t.accountId?accounts.get(t.accountId):undefined,target:t.targetAccountId?accounts.get(t.targetAccountId):undefined,
      channels:[...sources],linked:t.linkedTransactionId?String(t.linkedTransactionId):undefined,
      affectsBalance:typeof t.affectsBalance==='boolean'?t.affectsBalance:undefined,
      merchant:String(t.merchant??''),note:String(t.note??''),tags:String(t.tagsCsv??''),
      category:names.get(t.categoryId) || '其他', confirmed:t.status==='CONFIRMED',date,
      month:date.getFullYear()+'-'+String(date.getMonth()+1).padStart(2,'0')}
  }).sort((a,b)=>+b.date-+a.date)
  return {entries,budget,asOf}
}

export function yuan(cents:bigint) {
  const v=cents<0n?-cents:cents
  return (cents<0n?'-':'')+(v/100n).toLocaleString('en-US')+'.'+String(v%100n).padStart(2,'0')
}

export function summary(rows:Entry[]) {
  let spend=0n, income=0n
  for (const row of rows) {
    if (!row.confirmed||row.afterCutoff) continue
    if(row.kind==='INCOME') income+=row.amount
    if(row.kind==='EXPENSE') spend+=row.amount
    if(row.kind==='REFUND') spend-=row.amount
  }
  if(spend<0n)spend=0n
  return {spend,income,balance:income-spend}
}

/** 与 Android 同步比较分位点、两端、价格间隔三组初值。偶数笔取较低中位数。 */
export function clusters(values:bigint[]) {
  const prices=values.filter(v=>v>0n).sort((a,b)=>a<b?-1:a>b?1:0)
  const n=prices.length, unique=[...new Set(prices)]
  if(n<9 || unique.length<2) return null
  const k=Math.min(3,unique.length)
  const median=(g:bigint[])=>g[Math.floor((g.length-1)/2)]
  function fit(seed:bigint[]){
    let centers=seed
    function assign(){
      const groups:bigint[][]=centers.map(()=>[])
      for(const p of prices){
        let closest=0,distance=p>=centers[0]?p-centers[0]:centers[0]-p
        for(let i=1;i<k;i++){
          const d=p>=centers[i]?p-centers[i]:centers[i]-p
          if(d<distance){distance=d;closest=i}
        }
        groups[closest].push(p)
      }
      return groups
    }
    for(let i=0;i<24;i++){
      const groups=assign(),next=groups.map(median)
      if(next.every((v,j)=>v===centers[j]))return groups
      centers=next
    }
    return assign()
  }
  function loss(groups:bigint[][]){
    let cost=0n
    for(const g of groups){
      const m=median(g)
      for(const v of g)cost+=v>m?v-m:m-v
    }
    return cost
  }
  const seed=Array.from({length:k},(_,i)=>unique[Math.floor((2*i+1)*unique.length/(2*k))])
  const seeds=[seed]
  if(k===3){
    seeds.push([unique[0],unique[Math.floor(unique.length/2)],unique[unique.length-1]])
    // 两个最大的相邻价差分隔出三段，保留出现频率很低的价位。
    let first=0,second=0
    const gap=(i:number)=>i===0?0n:unique[i]-unique[i-1]
    for(let i=1;i<unique.length;i++){
      if(gap(i)>gap(first)){second=first;first=i}
      else if(gap(i)>gap(second))second=i
    }
    const left=Math.min(first,second),right=Math.max(first,second)
    seeds.push([median(unique.slice(0,left)),median(unique.slice(left,right)),median(unique.slice(right))])
  }
  let selected=fit(seed)
  let best:bigint|undefined
  for(let i=1;i<seeds.length;i++){
    if(seeds.slice(0,i).some(s=>s.every((p,j)=>p===seeds[i][j])))continue
    const candidate=fit(seeds[i]),cost=loss(candidate)
    best??=loss(selected)
    if(cost<best){selected=candidate;best=cost}
  }
  const groups:bigint[][]=[]
  for(const g of selected){
    const last=groups.at(-1)
    if(last&&median(g)-median(last)<=median(last)/10n)groups[groups.length-1]=last.concat(g)
    else groups.push(g)
  }
  const q3=prices[Math.floor(n*3/4)], iqr=q3-prices[Math.floor(n/4)]
  const gap=3n*iqr/2n
  const limit=q3+(gap>q3/10n?gap:q3/10n)
  const total=prices.reduce((a,b)=>a+b,0n)
  return {limit,count:n,unusual:prices.filter(x=>x>limit).length,
    bands:groups.map(g=>({count:g.length,median:median(g),min:g[0],max:g[g.length-1],
      spendingPercent:Number((g.reduce((a,b)=>a+b,0n)*100n+total/2n)/total)}))}
}

/** 仅使用已确认的收支与白名单分类。缺少的预算、日额度不作推断。 */
export function advicePrompt(month:string, rows:Entry[]) {
  if(!/^\d{4}-(0[1-9]|1[0-2])$/.test(month)) throw Error('请选择月份')
  const grouped=new Map<string,bigint>(), {income,spend}=summary(rows)
  let total=0n
  for(const t of rows.filter(t=>t.confirmed && t.kind==='EXPENSE')){
    const label=['餐饮','饮品','交通','日用','学习','居家'].includes(t.category)?t.category:'其他'
    grouped.set(label,(grouped.get(label)??0n)+t.amount)
    total+=t.amount
  }
  const categories=[...grouped].sort((a,b)=>a[1]>b[1]?-1:a[1]===b[1]?0:1).slice(0,6).map(([name,n])=>{
    const p=total===0n?0n:(1000n*n+total/2n)/total
    return {name,amount:yuan(n),ratio:String(p/10n)+'.'+String(p%10n)+'%'}
  })
  const body={mode:'L1_AGGREGATE_ONLY',period:month.slice(0,4)+'年'+Number(month.slice(-2))+'月',
    ratio_perturbed:false,net_expense:yuan(spend),income:yuan(income),categories}
  return '分析目标：分析本周期消费结构与变化\n本地脱敏聚合数据：\n'+JSON.stringify(body)
}
