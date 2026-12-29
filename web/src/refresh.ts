import { computed,ref,shallowRef } from 'vue'
import type { Metrics,Operator,RequestWindow } from './api'

export type RefreshKind='full'|'metrics'|'changed'|'poll'

/** 拒绝空响应和无法供列表、图表遍历的数据，避免提交半份快照。 */
export function validPanelState(s:Operator){
  return !!s&&Array.isArray(s.accounts)&&s.accounts.every(a=>a&&typeof a.username==='string'&&Number.isSafeInteger(a.id))
    &&Array.isArray(s.devices)&&s.devices.every(d=>d&&typeof d.device==='string'&&typeof d.id==='string')
    &&Array.isArray(s.versions)&&s.versions.every(v=>v&&Number.isSafeInteger(v.bytes))
    &&Array.isArray(s.invites)&&s.invites.every(i=>i&&typeof i.id==='string'&&Number.isFinite(i.expires))
    &&Array.isArray(s.events)&&s.events.every(e=>e&&typeof e.action==='string'&&Number.isFinite(e.created))
}

function validCounts({requests,clientErrors,serverErrors,p95Ms}:RequestWindow){
  return [requests,clientErrors,serverErrors].every(n=>Number.isSafeInteger(n)&&n>=0)
    &&clientErrors+serverErrors<=requests&&(p95Ms===null||Number.isFinite(p95Ms)&&p95Ms>=0)
}

/** 主机资源尚未采样时允许为空，已上报的请求数和错误数必须一致。 */
export function validPanelMetrics(m:Metrics){
  if(!m?.api||typeof m.api!=='object'||Array.isArray(m.api))return false
  if(!Array.isArray(m.history)||!m.history.every(p=>p&&Number.isFinite(p.ts)))return false
  if(m.apiTimeline===undefined)return validCounts(m.api)
  return validCounts(m.api)&&Array.isArray(m.apiTimeline)
    &&m.apiTimeline.every(p=>p&&Number.isFinite(p.ts)&&validCounts(p))
}

/** 写入、切页和会话结束时撤销旧读取，仅允许当前任务更新状态。 */
export function useRefresh(){
  const updated=ref(0),offline=ref('')
  const active=shallowRef<{kind:RefreshKind,controller:AbortController}>()
  // 后台轮询无需闪动刷新按钮，手动刷新可以取代进行中的轮询。
  const refreshing=computed(()=>active.value?.kind==='full'||active.value?.kind==='changed')
  function cancel(){
    const job=active.value
    active.value=undefined
    job?.controller.abort()
  }
  function reset(){
    cancel()
    offline.value=''
    updated.value=0
  }
  function begin(kind:RefreshKind){
    // 写入或切页必须重新读取。单独刷新指标不能消除列表加载错误。
    if(kind!=='changed'&&refreshing.value)return
    if(kind==='poll'&&active.value)return
    if(kind==='metrics'&&(active.value||offline.value))return
    cancel()
    const job={kind,controller:new AbortController()}
    active.value=job
    const current=()=>active.value===job
    function finish(error=''){
      if(!current())return
      cancel()
      offline.value=error
      if(!error)updated.value=Date.now()
    }
    return {current,finish,signal:job.controller.signal}
  }
  return {updated,offline,refreshing,reset,begin,cancel}
}
