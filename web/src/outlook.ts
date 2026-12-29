import type { Entry } from './ledger'

const key=(date:Date)=>date.getFullYear()+'-'+String(date.getMonth()+1).padStart(2,'0')
const positive=(n:bigint)=>n>0n?n:0n
export function shiftMonth(month:string,offset:number){
  const [year,m]=month.split('-').map(Number)
  return key(new Date(year,m-1+offset,1))
}
export type DetailFilter={kind:'category'|'merchant'|'day',value:string}
export const shop=(t:Entry)=>t.merchant?.trim()||'未填商户'
export function matchesDetail(row:Entry,filter:DetailFilter){
  if(!row.confirmed||row.kind!=='EXPENSE'||row.amount<=0n)return false
  if(filter.kind==='day')return String(row.date.getDate())===filter.value
  return (filter.kind==='merchant'?shop(row):row.category)===filter.value
}

type Total={spent:bigint,income:bigint}
const empty=():Total=>({spent:0n,income:0n})
function add(total:Total,row:Entry){
  if(row.kind==='INCOME')total.income+=row.amount
  if(row.kind==='EXPENSE')total.spent+=row.amount
  if(row.kind==='REFUND')total.spent-=row.amount
}
const rank=(a:{amount:bigint,name:string},b:{amount:bigint,name:string})=>
  a.amount===b.amount?a.name.localeCompare(b.name):a.amount>b.amount?-1:1

/** 趋势横轴独立于所选月份。月收支按整数分计算，分类、商户及日历仅统计已确认的正支出。 */
export function outlook(rows:Entry[],month:string,asOf:Date|null,budget:bigint,end=month){
  const [year,number]=month.split('-').map(Number)
  const length=new Date(year,number,0).getDate()
  const elapsed=asOf&&key(asOf)===month?asOf.getDate():0
  const partial=elapsed>0&&elapsed<length
  const last=shiftMonth(month,-1)
  const totals=new Map<string,Total>()
  const comparison=empty()
  const groups=new Map<string,bigint>(),prior=new Map<string,bigint>()
  const shops=new Map<string,{name:string,count:number,amount:bigint}>()
  const days=Array.from({length},(_,i)=>({day:i+1,amount:0n,count:0}))
  let gross=0n,refunds=0n,hasPrevious=false
  for(const t of rows){
    if(!t.confirmed||t.kind==='TRANSFER'||(asOf&&t.date>asOf))continue
    let total=totals.get(t.month)
    if(!total){total=empty();totals.set(t.month,total)}
    add(total,t)
    const day=t.date.getDate()
    const expense=t.kind==='EXPENSE'&&t.amount>0n
    if(t.month===last&&(!partial||day<=elapsed)){
      hasPrevious=true
      add(comparison,t)
      if(expense)prior.set(t.category,(prior.get(t.category)??0n)+t.amount)
    }
    if(t.month!==month)continue
    if(t.kind==='REFUND')refunds+=t.amount
    if(!expense)continue
    groups.set(t.category,(groups.get(t.category)??0n)+t.amount)
    const name=shop(t)
    const bucket=shops.get(name)??{name,count:0,amount:0n}
    bucket.amount+=t.amount
    bucket.count++
    shops.set(name,bucket)
    days[day-1].amount+=t.amount
    days[day-1].count++
    gross+=t.amount
  }
  const trend=Array.from({length:6},(_,i)=>{
    const id=shiftMonth(end,i-5),total=totals.get(id)
    const net=total?positive(total.spent):null
    return {month:id,net,income:total?.income??null,balance:total?total.income-positive(total.spent):null}
  })
  const previousNet=hasPrevious?positive(comparison.spent):null
  const changes=hasPrevious?[...new Set([...groups.keys(),...prior.keys()])].map(name=>{
    const delta=(groups.get(name)??0n)-(prior.get(name)??0n)
    return {name,delta,amount:delta<0n?-delta:delta}
  }).filter(t=>t.delta!==0n).sort(rank):[]
  const profile=[...groups].map(([name,amount])=>({
    name,amount,share:Number((amount*100n+gross/2n)/gross)
  })).sort(rank)
  const merchants=[...shops.values()].sort(rank)
  const net=positive(gross-refunds)
  const active=days.filter(t=>t.count>0).length
  const estimate=elapsed>=7&&elapsed<length&&active>=3&&net>0n
    ?(net*BigInt(length)+BigInt(Math.floor(elapsed/2)))/BigInt(elapsed):null
  const overflow=estimate!==null&&estimate>9223372036854775807n
  const projected=overflow?null:estimate
  const state=budget<=0n?'未设置':net>budget?'已超出':net===budget?'已用完':
    estimate!==null&&estimate>budget?'预计超出':'预算内'
  return {net,projected,overflow,state,active,profile,trend,elapsed,length,partial,
    previousNet,changes,merchants,gross,refunds,days}
}
