import type {Device,Version,Metrics} from './api'

type Usage={sessions:number,versions:number,bytes:number}

/** O(n) 汇总每个账号的会话与备份用量。账号标识只在当前页面内使用。 */
export function accountUsage(devices:Device[],versions:Version[]) {
  const result=new Map<string,Usage>()
  function usage(key:string) {
    const item=result.get(key)??{sessions:0,versions:0,bytes:0}
    result.set(key,item)
    return item
  }
  for(const device of devices)if(device.username)usage(device.username).sessions++
  for(const version of versions)if(version.username){
    const user=usage(version.username)
    user.versions++
    user.bytes+=version.bytes
  }
  return result
}

export function deviceClass(name:string) {
  return name==='TraceLedger Web'?'浏览器':'其他客户端'
}

/** 优先使用字节数、Unix 时间等原始排序字段。相同值保持服务端原顺序。 */
export function orderRows<T extends {cells:string[],sortKeys?:(number|string)[]}>(
  rows:T[],column:number,descending:boolean
) {
  if(column<0)return rows
  const key=(row:T)=>row.sortKeys?.[column]??row.cells[column]??''
  const order=descending?-1:1
  const collator=new Intl.Collator('zh-CN',{numeric:true})
  return rows.slice().sort((left,right)=>{
    const a=key(left),b=key(right)
    return order*(typeof a==='number'&&typeof b==='number'?a-b:collator.compare(String(a),String(b)))
  })
}

export function resourcePercent(used:number|null,total:number|null) {
  if(used===null||total===null||total<=0||!Number.isFinite(used)||!Number.isFinite(total))return null
  return Math.min(100,Math.max(0,used*100/total))
}

/** 不将服务启动前或超出采样范围的空桶显示成真实零请求。 */
export function timelineFor(metric:Pick<Metrics,'age'|'apiTimeline'>) {
  const rows=metric.apiTimeline||[]
  return rows.slice(-Math.max(1,Math.ceil(metric.age/10)))
}
