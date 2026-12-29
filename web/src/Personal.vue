<script setup lang="ts">
import { computed,ref,onMounted,onUnmounted,watch,shallowRef } from 'vue'
import { ChevronRight,LockKeyhole,ShieldCheck,FileLock2,CloudUpload,RefreshCw,Plus } from 'lucide-vue-next'
import DataTable,{type Row} from './DataTable.vue'
import DialogBox from './DialogBox.vue'
import {size,total,time,request,message,type Version,type Device} from './api'
import LedgerGate from './LedgerGate.vue'
import { useLedgerIdle } from './useLedgerIdle'
import { matchesDetail,type DetailFilter } from './outlook'
import { rideView,useRidePreference } from './ride'
import BillTable from './BillTable.vue'
import MonthlyOutlook from './MonthlyOutlook.vue'
import SyncEditor from './SyncEditor.vue'
import SyncConflict from './SyncConflict.vue'
import { validateLedger,readLog,publish,draftState,exportTime,httpStatus,type Versioned,type Ledger,type SyncLog,type Transaction } from './sync'
import { portableCodec,snapshotOf,yuan,clusters,advicePrompt,type Snapshot } from './ledger'
const props=defineProps<{username:string,page:string,versions:Version[],devices:Device[],advice:boolean,updated:number}>()
const emit=defineEmits<{open:[value:string],refresh:[],notify:[text:string]}>()
const snapshot=shallowRef<Snapshot|null>(null)
const entries=computed(()=>snapshot.value?.entries??null)
const hideRides=useRidePreference(()=>({
  username:props.username,id:props.devices.find(d=>d.current)?.id||''
}))
// 保留原始月份和关联交易，整月骑行被隐藏时仍能切回该月恢复显示。
const analysis=computed(()=>{
  const data=snapshot.value
  return data&&hideRides.value?{...data,entries:rideView(data.entries,true).items}:data
})
const unusualOnly=ref(false),detail=ref<DetailFilter>(),groupIndex=ref<number>()
const head=ref<number>(),headRefresh=ref(0)
const detailTitle=computed(()=>{
  const d=detail.value
  return d?.kind==='day'?month.value+'-'+d.value.padStart(2,'0'):d?.value
})
function toTop(){window.scrollTo(0,0)}
function drill(filter:DetailFilter){
  groupIndex.value=undefined
  unusualOnly.value=false
  detail.value=filter
  requestAnimationFrame(()=>document.getElementById('bill-detail')?.scrollIntoView({block:'start'}))
}
function selectGroup(i:number){
  const previous=groupIndex.value
  resetDetail()
  if(previous===i)return
  groupIndex.value=i
  requestAnimationFrame(()=>document.getElementById('bill-detail')?.scrollIntoView({block:'start'}))
}
function resetDetail(){
  groupIndex.value=undefined
  detail.value=undefined
  unusualOnly.value=false
}

const month=ref(''),pass=ref(''),warning=ref(''),busy=ref(false),answer=ref('')
const modal=ref<{action:string,key:string,desc:string}>()
const file=ref<File>()
const months=computed(()=>[...new Set((entries.value||[]).map(t=>t.month))])
function latestMonth(){return entries.value?.find(t=>!t.afterCutoff)?.month||months.value[0]||''}
const monthEntries=computed(()=>(entries.value||[]).filter(t=>t.month===month.value))
const shownMonth=computed(()=>hideRides.value
  ?(analysis.value?.entries||[]).filter(t=>t.month===month.value):monthEntries.value)
const rows=computed(()=>shownMonth.value.filter(t=>!t.afterCutoff))
const bands=computed(()=>clusters(rows.value.filter(t=>t.confirmed&&t.kind==='EXPENSE').map(t=>t.amount)))
const group=computed(()=>groupIndex.value===undefined?undefined:bands.value?.bands[groupIndex.value])
const visibleRows=computed(()=>{
  const range=group.value
  if(range)return rows.value.filter(t=>t.confirmed&&t.kind==='EXPENSE'&&t.amount>=range.min&&t.amount<=range.max)
  const filter=detail.value
  if(filter)return rows.value.filter(t=>matchesDetail(t,filter))
  const b=bands.value
  return unusualOnly.value&&b?rows.value.filter(t=>t.confirmed&&t.kind==='EXPENSE'&&t.amount>b.limit):monthEntries.value
})
const canPreview=computed(()=>!busy.value&&!pending.value&&!latest.value)
const backups=computed(()=>props.versions.map(v=>({key:v.id!,cells:[time(v.created),size(v.bytes),v.sha256!.slice(0,12)],
  action:canPreview.value?'解密查看':undefined,extra:'下载密文'})))
const otherWeb=computed(()=>props.devices.filter(d=>!d.current&&d.device==='TraceLedger Web'))
function clearWeb(){
  const ids=otherWeb.value.map(d=>d.id)
  modal.value={action:'退出其他网页登录',key:ids.join(','),desc:'将撤销当前列表中另外 '+ids.length+' 条 TraceLedger Web 登录。当前浏览器和安卓客户端继续使用。请先在其他网页保存修改。'}
}
const sessions=computed(()=>[...props.devices].sort((a,b)=>Number(!!b.current)-Number(!!a.current)).map(d=>({key:d.id,cells:[d.device,time(d.created),time(d.expires),d.current?'本机':'有效'],
  action:d.current?undefined:'撤销'})))
const base=shallowRef<Versioned|null>(null),draft=shallowRef<Ledger>(),legacy=shallowRef<Ledger>()
const latest=shallowRef<Versioned>(),comparing=ref(false),syncError=ref('')
const editor=shallowRef<{transaction?:Transaction}>()
type Codec=Awaited<ReturnType<typeof portableCodec>>
let codec:Codec|undefined
let paused:{key:Codec,version:Versioned,month:string}|undefined
const pending=ref(0)
defineExpose({hasDraft:()=>pending.value>0||!!editor.value})
let generation=0
const {start:startTimer,stop,valid,seconds}=useLedgerIdle(()=>{
  lock()
  emit('notify','10 分钟无操作，账本已锁定，未保存的草稿已清除')
},()=>{
  if(base.value&&!busy.value&&!editor.value&&!modal.value&&!pending.value&&!latest.value)
    void synchronize(false,true)
})
watch(()=>[props.updated,headRefresh.value,!!snapshot.value,props.page] as const,async(_,__,onCleanup)=>{
  if(base.value||paused||props.page==='我的设备')return
  let current=true
  onCleanup(()=>current=false)
  try{
    const result=await request<{revision:number}>('/v1/sync?head=1')
    if(current)head.value=Number.isSafeInteger(result.revision)?result.revision:-1
  }catch{if(current)head.value=-1}
},{immediate:true})
function lock(){
  ++generation
  stop()
  resetDetail()
  codec=paused=undefined
  base.value=null
  pending.value=0
  draft.value=legacy.value=latest.value=undefined
  comparing.value=busy.value=unusualOnly.value=false
  editor.value=modal.value=file.value=undefined
  snapshot.value=null
  // 离开分析页后计算属性可能仍缓存上次的明文，锁定时一并刷新。
  void analysis.value
  void rows.value
  void visibleRows.value
  void months.value
  answer.value=month.value=pass.value=warning.value=syncError.value=''
}
function confirmLock(){
  if(pending.value)modal.value={action:'锁定并丢弃',key:'',desc:'尚未保存的网页修改将被清除，是否继续？'}
  else lock()
}
function preventLoss(event:BeforeUnloadEvent){
  if(pending.value||editor.value){event.preventDefault();event.returnValue=true}
}
onMounted(()=>{
  window.addEventListener('pagehide',lock)
  window.addEventListener('beforeunload',preventLoss)
})
onUnmounted(()=>{
  window.removeEventListener('pagehide',lock)
  window.removeEventListener('beforeunload',preventLoss)
  lock()
})
watch(month,()=>{answer.value='';resetDetail()})
function syncView(data:Ledger){
  return snapshotOf(data,{syncNow:Date.now()})
}
function display(input:Ledger,focusId?:string){
  if(!base.value)return
  const {data,pending:count}=draftState(base.value,input)
  const view=syncView(data)
  pending.value=count
  draft.value=data
  snapshot.value=view
  answer.value=syncError.value=''
  resetDetail()
  editor.value=undefined
  const focus=focusId&&view.entries.find(t=>t.id===focusId)
  if(focus)month.value=focus.month
  else if(!months.value.includes(month.value))month.value=latestMonth()
}
function accept(head:Versioned,data=head.data){
  base.value=head
  display(data)
  latest.value=legacy.value=undefined
  comparing.value=false
}
function edit(row?:Row){
  if(!draft.value||busy.value||latest.value)return
  editor.value={transaction:row?draft.value.transactions.find(t=>String(t.id)===row.key):undefined}
}
async function unlockSync(password:string){
  if(busy.value||snapshot.value)return
  const current=generation
  const active=()=>current===generation
  busy.value=true
  warning.value=''
  try{
    const task=portableCodec(password)
    password=''
    const key=await task
    if(!active())return
    const result=await pull(null,key,active)
    if(!active())return
    if(!result){head.value=0;return}
    lock()
    codec=key
    accept(result)
    head.value=result.revision
    startTimer()
    emit('open','账本分析')
  }catch(e){if(active())warning.value=message(e)}
  finally{if(active())busy.value=false}
}
function askImport(){
  modal.value={action:'首次同步',key:'',desc:'将这份完整备份作为同步账本的第 1 版，沿用本次备份密码。请确认它属于当前账号。已有同步账本时将停止，手动备份保持不变。'}
}
function postSync(body:object){
  return request<{revision:number}>('/v1/sync','POST',body)
}
async function pull(from:Versioned|null,key:NonNullable<typeof codec>,active:()=>boolean){
  const log=await request<SyncLog>(from?'/v1/sync?after='+from.revision:'/v1/sync')
  return readLog(log,key,from,active)
}
async function synchronize(save:boolean,silent=false){
  if(!base.value||!draft.value||!codec||busy.value)return
  const from=base.value,data=draft.value,key=codec,current=generation
  const active=()=>current===generation&&valid()
  busy.value=true
  syncError.value=''
  try{
    // 手动刷新也更新本地统计，即使云端版本未变。保留草稿和筛选，静默轮询不挪动截止时间。
    if(!save&&!silent){
      snapshot.value=syncView(data)
      if(groupIndex.value!==undefined&&!group.value)groupIndex.value=undefined
      if(unusualOnly.value&&!bands.value?.unusual)unusualOnly.value=false
    }
    if(save){
      try{
        const result=await publish(from,data,key,postSync,active)
        if(active()){
          accept(result)
          emit('notify','已加密保存至第 '+result.revision+' 版')
        }
        return
      }catch(e){
        if(!active())return
        if(httpStatus(e)===413)throw Error('同步空间不足或密文超过 16 MiB，草稿已保留')
        if(httpStatus(e)!==409&&httpStatus(e)!==undefined)throw e
        // 版本冲突或保存回执丢失时，先读云端核对，绝不盲重试。
      }
    }
    const head=await pull(from,key,active)
    if(!active()||!head)return
    if(head.revision===from.revision){
      if(save)throw Error('未确认保存成功，草稿已保留。请检查连接和同步额度后重试')
      if(!silent)emit('notify','云端版本未变，已按本机时间更新统计')
    }else if(pending.value&&!draftState(head,data).matches){
      latest.value=head
      comparing.value=true
    }else{
      accept(head)
      emit('notify','已载入第 '+head.revision+' 版')
    }
  }catch(e){if(active())syncError.value=message(e)}
  finally{if(current===generation)busy.value=false}
}
function resolveConflict(data:Ledger){
  if(!latest.value)return
  accept(latest.value,data)
  emit('notify',pending.value?'已合并到草稿，请核对后加密保存':'已采用云端最新版')
}
function pick(event:Event){
  const input=event.target as HTMLInputElement
  const f=input.files?.[0]
  if(!f)return
  input.value=''
  if(f.size>32*1024*1024){emit('notify','文件超过 32 MiB');return}
  if(canPreview.value)void preview({action:'解密查看',key:'',desc:f.name},f)
}
async function download(key:string){
  const item=props.versions.find(v=>v.id===key)
  const cipher=await request<string>('/v1/backups/'+key,'GET',undefined,true)
  const bytes=new TextEncoder().encode(cipher)
  const hash=Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256',bytes))).map(x=>x.toString(16).padStart(2,'0')).join('')
  if(item?.bytes!==bytes.length||item.sha256!==hash)throw Error('备份校验失败')
  return cipher
}
async function act(r:Row,extra:boolean){
  if(extra){
    try{
      const content=await download(r.key)
      const url=URL.createObjectURL(new Blob([content],{type:'application/octet-stream'}))
      const link=document.createElement('a')
      link.href=url;link.download='TraceLedger-'+r.key.slice(0,8)+'.tlb';link.click()
      setTimeout(()=>URL.revokeObjectURL(url),2000)
    }catch(e){emit('notify',message(e))}
    return
  }
  if(r.action==='解密查看'){
    if(canPreview.value)await preview({action:r.action,key:r.key,desc:r.cells[0]})
    return
  }
  warning.value=''
  modal.value={action:r.action!,key:r.key,desc:r.cells[0]}
}
// 浏览备份时保留无修改的同步基线。切回时必须重新拉取，备份永远不直接覆盖云端。
function showBackup(raw:unknown,key:Codec){
  const decoded=snapshotOf(raw)
  const saved=base.value&&codec?{key:codec,version:base.value,month:month.value}:paused
  lock()
  paused=saved
  codec=key
  try{legacy.value=validateLedger(raw)}catch{/* 兼容旧版精简备份 */}
  snapshot.value=decoded
  month.value=latestMonth()
  startTimer()
  emit('open','账本分析')
}
function backToSync(){
  if(busy.value)return
  const saved=valid()?paused:undefined
  lock()
  emit('open','账本分析')
  if(!saved)return
  codec=saved.key
  accept(saved.version)
  if(months.value.includes(saved.month))month.value=saved.month
  startTimer()
  void synchronize(false,true)
}
async function preview(item:{action:string,key:string,desc:string},local?:File){
  const current=generation
  const key=codec
  warning.value=''
  if(key&&valid()){
    busy.value=true
    try{
      const cipher=local?await local.text():await download(item.key)
      if(generation!==current||!valid())return
      let raw:unknown
      try{raw=await key.open(cipher)}
      catch{
        if(generation===current&&valid()){
          file.value=local
          modal.value=item
        }
        return
      }
      if(generation===current&&valid())showBackup(raw,key)
    }catch(e){if(generation===current)emit('notify',message(e))}
    finally{if(generation===current)busy.value=false}
    return
  }
  file.value=local
  modal.value=item
}
function close(){
  if(!busy.value){modal.value=undefined;pass.value=warning.value='';file.value=undefined}
}
async function submit(){
  const item=modal.value
  if(!item||busy.value)return
  if(item.action==='锁定并丢弃'){lock();return}
  busy.value=true;warning.value=''
  const current=generation
  const active=()=>current===generation&&(!snapshot.value||valid())
  try{
    if(item.action==='解密查看'){
      const keyPromise=portableCodec(pass.value)
      pass.value=''
      const key=await keyPromise
      if(!active())return
      const cipher=file.value?await file.value.text():await download(item.key)
      if(!active())return
      let raw:unknown
      try{raw=await key.open(cipher)}catch{throw Error('密码错误或备份损坏')}
      if(active())showBackup(raw,key)
      return
    }else if(item.action==='首次同步'&&legacy.value&&codec){
      const log=await request<{revision:number}>('/v1/sync?head=1')
      if(!active())return
      if(log.revision!==0){headRefresh.value++;throw Error('已有同步账本，请直接打开同步账本')}
      const created=await publish(null,{...legacy.value,exportedAt:exportTime(legacy.value)},codec,postSync,active)
      if(!active())return
      accept(created)
      head.value=created.revision
      emit('notify','已创建加密同步账本')
      emit('open','账本分析')
    }else if(item.action==='发送汇总'){
      const result=await request<{answer:string}>('/v1/advice','POST',{question:advicePrompt(month.value,rows.value)})
      if(active())answer.value=result.answer
    }else if(item.action==='退出其他网页登录'){
      try{
        for(const id of item.key.split(',')){
          if(!active())return
          if(!otherWeb.value.some(d=>d.id===id))continue
          try{await request('/v1/devices/'+id,'DELETE')}catch(e){if(httpStatus(e)!==404)throw e}
        }
        if(active())emit('notify','已退出所选网页登录')
      }finally{if(active())emit('refresh')}
    }else if(['撤销','删除版本'].includes(item.action)){
      const device=item.action==='撤销'
      await request('/v1/'+(device?'devices/':'backups/')+item.key,'DELETE')
      if(!active())return
      emit('refresh')
      emit('notify',device?'设备已退出':'已删除所选云端版本')
    }
    if(active()){busy.value=false;close()}
  }catch(e){
    if(active())warning.value=httpStatus(e)===409?'其他设备已创建同步账本，请直接打开':
      httpStatus(e)===413?'密文过大，无法首次同步':message(e)
  }finally{if(current===generation){busy.value=false;pass.value=''}}
}
</script>
<template>
  <section v-if="page==='账本分析'&&base&&draft" class="card sync-workspace">
    <div class="between">
      <div>
        <h2><ShieldCheck/> 加密同步账本 · 第 {{base.revision}} 版</h2>
        <p role="status">{{busy?'正在同步…':pending?pending+' 笔修改尚未同步':'已保存'}} · {{seconds<=60?seconds+' 秒后锁定，请及时保存':'无操作 10 分钟后锁定'}}</p>
        <small v-if="snapshot?.asOf">收支统计截至 {{time(+snapshot.asOf/1000)}}（本机时间）</small>
      </div>
      <div class="sync-actions">
        <button v-if="latest" class="primary" @click="comparing=true">处理版本冲突</button>
        <template v-else>
          <button class="secondary" :disabled="busy" @click="synchronize(false)"><RefreshCw/>刷新最新</button>
          <button class="primary" :disabled="busy||!pending" @click="synchronize(true)"><CloudUpload/>加密保存</button>
        </template>
        <button class="secondary" @click="confirmLock"><LockKeyhole/>锁定账本</button>
      </div>
    </div>
    <p v-if="latest" role="alert">云端已有第 {{latest.revision}} 版。请先核对冲突，网页修改仍在草稿中。</p>
    <p v-if="syncError" class="failure" role="alert">{{syncError}}</p>
    <details v-if="page==='账本分析'">
      <summary>账户余额 · {{draft.accounts.length}} 个账户</summary>
      <div class="balance-list"><span v-for="a in draft.accounts" :key="String(a.id)">
        {{a.name}}{{a.isArchived?'（已归档）':''}} · ¥ {{yuan(a.balanceCents)}}
      </span></div>
    </details>
  </section>
  <div v-else-if="entries&&page==='账本分析'" class="between card unlocked sync-workspace">
    <span><ShieldCheck/>备份只读 · 无操作 10 分钟后锁定<template v-if="snapshot?.asOf"> · 收支统计截至备份导出时间 {{time(+snapshot.asOf/1000)}}</template></span>
    <div class="sync-actions">
      <button v-if="legacy&&!paused&&head===0" class="secondary" @click="askImport">首次同步</button>
      <button v-if="paused||head" class="secondary" :disabled="busy" @click="backToSync">返回同步账本</button>
      <button class="secondary" @click="confirmLock"><LockKeyhole/>锁定账本</button>
    </div>
  </div>
  <LedgerGate v-else-if="page==='账本分析'" :head :versions :busy :warning="modal?'':warning"
    @unlock="unlockSync" @backups="emit('open','我的备份')" @pick="pick" @retry="headRefresh++"
    @latest="backups[0]&&act(backups[0],false)"/>
  <template v-if="page==='账本分析'&&entries">
    <div class="between month-tools">
      <small v-if="monthEntries.length>shownMonth.length">本月已隐藏 {{monthEntries.length-shownMonth.length}} 笔零元骑行</small>
      <div class="sync-actions">
        <button v-if="draft" class="primary" :disabled="busy||!!latest" @click="edit()"><Plus/>新增交易</button>
        <select v-if="months.length" aria-label="月份" v-model="month">
          <option v-for="v in months" :key="v" :value="v">{{v.slice(0,4)}} 年 {{Number(v.slice(5))}} 月</option>
        </select>
      </div>
    </div>
    <MonthlyOutlook v-if="analysis&&month" :snapshot="analysis" :month :months @select="month=$event" @detail="drill"/>
    <section v-else class="card empty">还没有可分析的流水</section>
    <section class="card cluster-summary">
      <div class="between"><h2>消费分组</h2><button v-if="advice&&month&&!base" class="text" @click="modal={action:'发送汇总',desc:advicePrompt(month,rows),key:''}">查看 AI 请求</button></div>
      <template v-if="bands">
        <p>{{bands.bands.length===1?'单笔金额较集中':'按金额分成 '+bands.bands.length+' 组'}}，偏高支出 {{bands.unusual}} 笔。横条按笔数统计，金额占比按各组支出原额计算。</p>
        <button class="band" v-for="(b,i) in bands.bands" :style="{'--segment':['var(--accent)','var(--blue)','var(--violet)'][i]}" :key="String(b.median)" :aria-pressed="groupIndex===i"
          @click="selectGroup(i)">
          <span><b>¥ {{yuan(b.median)}}</b><small>中位数</small></span>
          <small class="band-range">{{b.min===b.max?'¥ '+yuan(b.min):'¥ '+yuan(b.min)+' – '+yuan(b.max)}}</small>
          <progress :value="b.count" :max="bands.count"></progress>
          <span class="band-share">{{b.count}} 笔 · {{Math.round(100*b.count/bands.count)||'<1'}}%<small>占支出 {{b.spendingPercent||'<1'}}%</small></span><ChevronRight/>
        </button>
      </template>
      <p v-else>至少需要 9 笔已确认的正支出，且金额不能完全相同。</p>
      <div v-if="bands?.unusual" class="between outliers">
        <p title="超过上四分位数加 1.5 倍四分位距，且比上四分位数高出 10% 以上">本月偏高支出 · 单笔超过 ¥ {{yuan(bands.limit)}}</p>
        <button class="text" :aria-pressed="unusualOnly" @click="groupIndex=undefined;detail=undefined;unusualOnly=!unusualOnly">
          {{unusualOnly?'显示全部账单':'只看偏高支出'}}
        </button>
      </div>
      <p v-if="answer">{{answer}}</p>
    </section>
    <div id="bill-detail" class="between"><h2>{{group?'中位数 ¥ '+yuan(group.median)+' · 支出明细':detail?detailTitle+' · 支出明细':unusualOnly?'偏高支出':'交易明细'}}</h2>
      <button v-if="detail||group" class="text" @click="resetDetail">显示全部账单</button>
      <button class="text" @click="toTop">返回图表</button>
    </div>
    <BillTable :key="JSON.stringify([month,unusualOnly,detail,groupIndex])" :month :rows="visibleRows" :all="entries"
      v-model:hide-rides="hideRides" :drilled="!!detail||unusualOnly||!!group" :editable="!!base" :busy="busy||!!latest" @edit="edit"/>
  </template>
  <DataTable v-else-if="page==='我的设备'" key="devices" :rows="sessions" :columns="['设备','登录时间','到期时间','状态']" @act="act">
    <button v-if="otherWeb.length" class="text" :disabled="busy" @click="clearWeb">退出其他网页登录（{{otherWeb.length}}）</button>
  </DataTable>
  <template v-else-if="page==='我的备份'">
    <section class="card">
      <div class="between"><h2>加密备份</h2><label v-if="canPreview" class="secondary file"><FileLock2/>打开本地备份<input type="file" @change="pick"></label></div>
      <p>已使用 {{size(total(versions))}} / 128 MiB，{{versions.length}} / 20 个版本。手机端手动上传后在此刷新，备份密码仅在浏览器本地使用。</p>
    </section>
    <p v-if="pending||latest">请先{{latest?'处理冲突并':''}}保存账本修改，再查看历史备份。</p>
    <p v-else-if="base">打开备份仅供查看，可随时返回同步账本。使用不同密码的备份需要单独解锁。</p>
    <DataTable key="backups" :rows="backups" :columns="['创建时间','大小','SHA-256 前缀']" empty="暂无云端备份，可打开本地加密文件" @act="act"/>
    <details v-if="versions.length" class="card"><summary>清理云端版本</summary>
      <div v-for="v in versions" :key="v.id" class="line">{{time(v.created)}} · {{size(v.bytes)}} · {{v.sha256?.slice(0,8)}}
        <button class="text red" @click="modal={action:'删除版本',desc:time(v.created)+' · '+v.sha256?.slice(0,8),key:v.id!}">删除版本</button>
      </div>
    </details>
  </template>
  <SyncEditor v-if="editor&&draft" :seconds :data="draft" :transaction="editor.transaction" @close="editor=undefined" @apply="display"/>
  <div v-if="pending&&!editor&&!modal&&!comparing" class="pending-bar" role="status">
    <span>{{seconds<=60?seconds+' 秒后锁定并清除草稿':pending+' 笔改动未保存'}}</span>
    <button v-if="latest" class="primary" @click="comparing=true">核对冲突</button>
    <button v-else class="primary" :disabled="busy" @click="synchronize(true)">{{busy?'保存中…':'保存草稿到云端'}}</button>
  </div>
  <SyncConflict v-if="comparing&&latest&&draft&&base" :base :draft :latest @close="comparing=false" @resolve="resolveConflict"/>
  <DialogBox v-if="modal" :title="modal.action" @close="close">
    <p v-if="modal.action==='发送汇总'">以下脱敏汇总将发送到私有网关及其上游模型。</p>
    <p v-if="modal.action==='删除版本'">仅删除以下云端版本，无法撤销。</p>
    <p class="break">{{modal.desc}}</p>
    <p v-if="modal.action==='解密查看'">输入创建这份备份时设置的密码，仅用于本地解密。</p>
    <form @submit.prevent="submit">
      <label v-if="modal.action==='解密查看'">备份密码<input autofocus v-model="pass" type="password" autocomplete="off" required></label>
      <p v-if="warning" class="failure" role="alert">{{warning}}</p>
      <button :disabled="busy" :class="['撤销','删除版本','退出其他网页登录','锁定并丢弃'].includes(modal.action)?'danger':'primary'">
        {{busy?'正在处理…':modal.action==='解密查看'?'本地解密':'确认'+modal.action}}
      </button>
    </form>
  </DialogBox>
</template>
<style scoped>
.band{width:100%;font-size:13px;gap:12px;text-align:left;padding:7px 8px;border-radius:9px}
.band:hover,.band[aria-pressed=true]{background:var(--accentSoft);color:var(--strong)}
.band>span:first-child{min-width:84px;max-width:39%;display:grid;gap:2px}
.band b{width:auto;overflow-wrap:anywhere;font-variant-numeric:tabular-nums}
.band-share{display:grid;text-align:right;gap:2px;min-width:92px}
.band-range{width:175px;color:var(--sub);overflow-wrap:anywhere}
.band>span:first-child{overflow-wrap:anywhere}
.band>span:last-of-type{font-variant-numeric:tabular-nums;white-space:nowrap}
.outliers{border-top:1px solid var(--line);padding-top:12px}
@media(max-width:900px){.band-range{display:none}}
.band progress{appearance:none;border:0;border-radius:9px;height:10px;overflow:hidden;background:var(--tint)}
.band progress::-webkit-progress-bar{background:var(--tint)}
.band progress::-webkit-progress-value{background:var(--segment);border-radius:9px}
.band progress::-moz-progress-bar{background:var(--segment);border-radius:9px}
.band svg{width:15px;height:15px;color:var(--sub)}
@media(max-width:480px){.band{gap:6px;padding-inline:2px}}
#bill-detail{scroll-margin-top:84px;flex-wrap:wrap}
.pending-bar{display:flex;position:sticky;bottom:12px;z-index:3;justify-self:center;align-items:center;gap:16px;
  padding:10px 14px;border-radius:14px;background:var(--surface);box-shadow:0 6px 24px #10293c26;
  border:1px solid var(--line);font-size:13px;font-weight:550}
@media(max-width:540px){.pending-bar{gap:8px;padding:8px 10px}.pending-bar button{padding:6px 9px}}
#bill-detail h2{margin-right:auto;overflow-wrap:anywhere}
.sync-workspace.card{padding:12px 20px}
.sync-workspace.unlocked{padding:0;border:0;background:none;box-shadow:none;color:var(--sub)}
.month-tools{justify-content:flex-end}
.month-tools select{color:var(--ink);font-weight:550}
@media(max-width:740px){
  .sync-workspace.card{padding:12px}.sync-workspace.unlocked{padding:0;font-size:12px}
  .sync-workspace .secondary{min-height:34px}
  .sync-workspace.unlocked span{gap:5px;font-size:11px}
  .month-tools select{padding-inline:8px}
}
.sync-workspace h2+p{margin-top:3px;font-size:12px}

.month-tools,.sync-workspace,.sync-workspace>.between,.sync-actions,.balance-list{flex-wrap:wrap}
.sync-workspace h2,.sync-actions,.balance-list{display:flex;align-items:center;gap:10px}
.sync-workspace h2 svg{color:var(--accent);width:20px;height:20px}
.sync-workspace details{border-top:1px solid var(--line);margin-top:14px;padding-top:12px;color:var(--sub);font-size:13px}
.balance-list{margin-top:12px;gap:8px 22px;overflow-wrap:anywhere}
.sync-actions{justify-content:flex-end}
@media(max-width:740px){
  .sync-actions{justify-content:flex-start;gap:6px}
  .sync-actions button{padding-inline:10px}
}
</style>
