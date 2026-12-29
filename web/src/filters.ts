import type { Entry } from './ledger'

export type Order='newest'|'oldest'|'desc'|'asc'
export type BillFilters={
  low:string,high:string,query:string,category:string,kind:string,
  status:''|'confirmed'|'pending',sort:Order,from:string,to:string
}
export const defaultFilters:BillFilters={
  low:'',high:'',query:'',category:'',kind:'',status:'',sort:'newest',from:'',to:''
}

function cents(value:string){
  const amount=/^([0-9]{1,19})(?:\.([0-9]{1,2}))?$/.exec(value.trim())
  if(!amount)return null
  const exact=BigInt(amount[1]+(amount[2]||'').padEnd(2,'0'))
  return exact<=9223372036854775807n?exact:null
}

function compareId(a:string,b:string){
  if(!/^\d+$/.test(a)||!/^\d+$/.test(b))return a.localeCompare(b)
  return a.length-b.length||(a===b?0:a<b?-1:1)
}

/** 在分页前按整数分比较，日期使用与月报相同的本地自然日。 */
export function filterBills(rows:Entry[],filters:BillFilters){
  const {kind,category,status,sort,from,to}=filters
  const low=filters.low.trim()?cents(filters.low):0n
  const high=filters.high.trim()?cents(filters.high):9223372036854775807n
  if(low===null||high===null)return {items:[],error:'金额须为非负数，最多两位小数'}
  if(low>high)return {items:[],error:'最低金额不能超过最高金额'}
  if(from&&to&&from>to)return {items:[],error:'开始日期不能晚于结束日期'}
  const query=filters.query.trim().toLowerCase()
  const items=rows.filter(t=>{
    if(kind&&t.kind!==kind||category&&t.category!==category||
       status&&t.confirmed!==(status==='confirmed')||t.amount<low||t.amount>high)return false
    if(from||to){
      const day=t.month+'-'+String(t.date.getDate()).padStart(2,'0')
      if(from&&day<from||to&&day>to)return false
    }
    return !query||[t.merchant,t.category,t.note,t.tags,t.account,t.target,...(t.channels??[])].some(s=>s?.toLowerCase().includes(query))
  })
  items.sort((a,b)=>{
    if((sort==='desc'||sort==='asc')&&a.amount!==b.amount){
      const order=a.amount<b.amount?-1:1
      return sort==='asc'?order:-order
    }
    const recent=+b.date-+a.date||compareId(b.id,a.id)
    return sort==='oldest'?-recent:recent
  })
  return {items,error:''}
}
