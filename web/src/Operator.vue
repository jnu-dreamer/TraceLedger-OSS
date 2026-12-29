<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Plus,Info,MonitorSmartphone,Globe,ShieldCheck,UserRound,Server,Database,Cpu,
  CircleCheck,CirclePause,Ticket } from 'lucide-vue-next'
import { accountUsage,deviceClass } from './console'
import { duration,size,time,total,formatPanelEvent,request,message,type Operator,type Metrics,type IssuedInvite } from './api'
import DataTable,{ type Row } from './DataTable.vue'
import Overview from './Overview.vue'
import DialogBox from './DialogBox.vue'
import InviteShare from './InviteShare.vue'
import RecoveryDialog from './RecoveryDialog.vue'
import { issuedInvite } from './access'
const props=defineProps<{s:Operator,m:Metrics,page:string,dark:boolean,readOnly?:boolean}>()
const emit=defineEmits<{open:[page:string],refresh:[],notify:[text:string]}>()
type Section={cols:string[],rows:Row[],hint:string,empty:string,numeric?:number[],dates?:number[]}
const history=ref(false)
const filter=ref('all')
watch(()=>props.page,()=>{filter.value='all';history.value=false})
const usage=computed(()=>accountUsage(props.s.devices,props.s.versions))
const filters=computed(():string[][]=>{
  if(props.page==='用户管理')return [['all','全部状态'],['active','正常账号'],['paused','暂停账号']]
  if(props.page==='设备会话')return [['all','全部设备'],['web','浏览器'],['other','其他客户端']]
  if(props.page==='操作日志')return [['all','全部事件'],['account','账号操作'],['panel','管理员'],['invite','邀请'],['device','设备'],['recovery','恢复码'],['ai','问答']]
  return []
})
const summary=computed(()=>{
  const data=props.s
  if(props.page==='用户管理')return {items:[
    ['全部用户',data.accounts.length],['可登录',data.accounts.filter(a=>!a.paused).length],
    ['暂停中',data.accounts.filter(a=>a.paused).length],['有会话的用户',new Set(data.devices.map(d=>d.username).filter(Boolean)).size]]}
  if(props.page==='设备会话')return {items:[
    ['有效会话',data.devices.length],['网页登录',data.devices.filter(d=>deviceClass(d.device)==='浏览器').length],
    ['关联账号',new Set(data.devices.map(d=>d.username).filter(Boolean)).size]]}
  if(props.page==='备份存储')return {items:[
    ['独立备份',data.versions.length],['已备份账号',new Set(data.versions.map(v=>v.username).filter(Boolean)).size],
    ['密文占用',size(total(data.versions))]]}
  if(props.page==='操作日志')return {items:[
    ['保留记录',data.events.length],['账号操作',data.events.filter(e=>e.action.startsWith('account.')).length],
    ['邀请操作',data.events.filter(e=>e.action.startsWith('invite.')).length]]}
  return null
})
function eventRow(event:Operator['events'][number],index:number):Row{
  const {created,label,target}=formatPanelEvent(event)
  return {key:String(index),cells:[time(created),label,target],sortKeys:[created]}
}
const section=computed(():Section=>{
  const s=props.s
  switch(props.page){
    case '用户管理':return {cols:['用户名','状态','有效会话','备份版本','已用空间',...(s.configured?['今日 AI']:[])],hint:'搜索用户名或状态',
      empty:'暂无用户',numeric:[2,3,4,5],
      rows:s.accounts.filter(a=>filter.value==='all'||(filter.value==='paused')===Boolean(a.paused)).map(a=>{
        const {sessions,versions,bytes}=usage.value.get(a.username)??{sessions:0,versions:0,bytes:0}
        const status=a.paused?'已暂停':'正常'
        return {key:String(a.id),cells:[a.username,status,String(sessions),versions+' / 20',
          size(bytes),...(s.configured?[a.calls+' / 30']:[])],sortKeys:[a.username,status,sessions,versions,bytes,a.calls],
          action:a.paused?'恢复':'暂停',extra:a.paused||props.readOnly?undefined:'签发恢复码'}
      })}
    case '设备会话':return {cols:['用户名','设备','登录时间','到期时间'],hint:'搜索用户或设备',empty:'暂无有效会话',dates:[2,3],
      rows:s.devices.filter(d=>filter.value==='all'||(filter.value==='web')===(deviceClass(d.device)==='浏览器'))
        .map(d=>({key:d.id,cells:[d.username||'',d.device,time(d.created),time(d.expires)],
          sortKeys:[d.username||'',d.device,d.created,d.expires],action:'撤销'}))}
    case '备份存储':return {cols:['用户名','创建时间','密文大小','格式'],hint:'搜索用户名或日期',empty:'暂无云端备份',numeric:[2],dates:[1],
      rows:s.versions.map((v,i)=>({key:String(i),cells:[v.username||'',time(v.created),size(v.bytes),'AES-256-GCM'],
        sortKeys:[v.username||'',v.created,v.bytes,'AES-256-GCM']}))}
    case '邀请码':
      if(history.value)return {cols:['操作时间','操作','编号'],hint:'搜索操作或编号',empty:'暂无邀请记录',dates:[0],
        rows:s.events.filter(e=>e.action.startsWith('invite.')).map(eventRow)}
      return {cols:['编号','到期时间','状态'],hint:'搜索编号或到期时间',empty:'暂无有效邀请',dates:[1],
      rows:s.invites.map(v=>({key:v.id,cells:[v.id.slice(0,8),time(v.expires),'有效'],sortKeys:[v.id.slice(0,8),v.expires],action:'撤销'}))}
    case 'AI 网关':return {cols:['用户名','今日请求','每日上限'],hint:'搜索用户名',empty:'暂无用户',numeric:[1,2],
      rows:s.accounts.map(a=>({key:String(a.id),cells:[a.username,String(a.calls),'30'],sortKeys:[a.username,a.calls,30]}))}
    default:return {cols:['时间','操作','对象或方式'],hint:'搜索操作、对象、登录方式或日期',empty:'暂无操作记录',dates:[0],
      rows:s.events.filter(e=>filter.value==='all'||e.action.startsWith(filter.value+'.')).map(eventRow)}
  }
})
const note=computed(():string=>({
  '邀请码':history.value?'显示最近 500 条操作中的邀请记录。可按编号查找签发、使用和撤销操作。':'每份邀请只能注册一个账号。编号仅供查询，原码和二维码只在签发时显示。',
  '备份存储':'每个账号最多保留 20 份独立备份，共 128 MiB。管理员只能查看备份元数据。',
  '设备会话':'这里列出尚未过期的登录会话，同一台设备可能有多次登录。',
  '操作日志':'保留最近 500 条管理操作与账本登录记录。显示时间采用浏览器时区。',
  '用户管理':'暂停账号会使其所有已登录设备退出，云端备份仍保留。签发恢复码前须线下核验本人身份。'
} as Record<string,string>)[props.page]||'')
const system=computed(()=>{
  const m=props.m
  return [
    {title:'运行环境',icon:Server,items:[
      ['服务版本','TraceLedger v'+props.s.version],['运行时','Python '+m.python],
      ['服务运行时间',duration(m.age)],['访问方式',props.readOnly?'离线预览':location.protocol==='https:'?'公网 HTTPS':'本机回环 · SSH 转发']]},
    {title:'主机资源',icon:Cpu,items:[
      ['主机系统',m.platform+' · '+m.arch],['主机 CPU',m.cores+' 核'],
      ['内存总量',size(m.memTotal)],['主机运行时间',duration(m.uptime)]]},
    {title:'数据库与存储',icon:Database,items:[
      ['数据库','SQLite '+m.sqlite],['数据库大小',size(m.dbBytes)],
      ['磁盘容量',size(m.diskTotal)],['备份上限','16 MiB / 份']]}
  ]
})
const job=ref<{title:string,subject:string,description:string,path:string,method:string,body?:object,done:string,row?:Row}>()
const cancelButton=ref<HTMLButtonElement>()
const days=ref(7),created=ref<IssuedInvite>(),busy=ref(false),warning=ref('')
const outcome=ref('')
const recovery=ref<{id:number,username:string}>()
// 按记录标识和操作核对确认框，翻页或排序导致行位置变化不影响已选目标。
watch([()=>props.s,busy],()=>{
  const current=job.value
  if(!current||busy.value)return
  const row=current.row
  if(row){
    if(section.value.rows.some(r=>r.key===row.key&&r.action===row.action&&r.cells[0]===row.cells[0]
      &&(props.page!=='设备会话'||(r.cells[1]===row.cells[1]&&r.cells[2]===row.cells[2]))))return
  }else{
    if(current.path!=='/panel/advice')return
    const available=props.s.configured||props.s.paused
    if(available&&Boolean(props.s.paused)===(current.title==='恢复'))return
  }
  close()
  emit('notify','记录已变更，请重新核对')
})
watch(()=>props.s.accounts,accounts=>{
  const owner=recovery.value
  if(owner&&!accounts.some(a=>a.id===owner.id&&a.username===owner.username&&!a.paused))recovery.value=undefined
})
// 复用管理面板的定时刷新。只有本次签发的编号已经失效时，才收起分享内容。
watch(()=>props.s,s=>{
  const grant=created.value
  if(!grant||s.invites.some(i=>i.id===grant.id))return
  const last=s.events.find(e=>e.action.startsWith('invite.')&&e.target===grant.id.slice(0,8))
  if(last?.action==='invite.redeem')outcome.value='注册已完成'
  else if(last?.action==='invite.revoke')outcome.value='邀请已撤销'
  else if(grant.expires*1000<=Date.now())outcome.value='邀请已过期'
  if(outcome.value)created.value=undefined
})
function act(row:Row,extra:boolean){
  if(extra&&props.page==='用户管理'){
    if(props.readOnly)return
    recovery.value={id:Number(row.key),username:row.cells[0]}
    return
  }
  const pause=row.action==='暂停'
  if(props.page==='用户管理')job.value={row,title:row.action!,subject:'账号',
    description:pause?'该账号的所有设备将退出登录，恢复账号前无法再次登录。云端备份会保留。':'该账号将可以重新登录，已退出的设备需要再次验证。',
    path:'/panel/accounts/'+row.key,method:'POST',body:{paused:pause},done:pause?'账号已暂停':'账号已恢复'}
  else{
    const invite=props.page==='邀请码'
    job.value={row,title:'撤销',subject:invite?'邀请码':'设备会话',
      description:invite?'此邀请码及对应的注册链接、二维码将立即失效，无法撤回。':'仅结束这次登录，其他会话不受影响。该设备可重新登录。',
      path:'/panel/'+(invite?'invites/':'devices/')+row.key,method:'DELETE',done:invite?'邀请码已撤销':'设备已退出'}
  }
}
function issue(){
  job.value={title:'签发',subject:'邀请码',description:'每份邀请限注册一个账号，邀请码和二维码仅在签发后显示一次。',path:'/panel/invites',method:'POST',done:'已签发邀请码'}
}
function toggle(){
  const pause=!props.s.paused
  job.value={title:pause?'暂停':'恢复',subject:'私有问答',description:pause?'将暂停所有用户的私有 AI 问答，离线分析仍可使用。':'允许已开启私有问答的用户调用模型。',path:'/panel/advice',method:'POST',body:{paused:pause},done:'网关状态已更新'}
}
async function confirm(){
  if(props.readOnly)return
  const current=job.value
  if(!current||busy.value)return
  warning.value=''
  busy.value=true
  try {
    const reply=await request<IssuedInvite|undefined>(current.path,current.method,
      current.title==='签发'?{days:days.value}:current.body)
    if(current.title==='签发'){created.value=issuedInvite(reply);history.value=false}
    else emit('notify',current.done)
    job.value=undefined
    emit('refresh')
  }catch(e){warning.value=message(e)}
  finally{busy.value=false}
}
function close(){
  if(busy.value)return
  // 卸载前先关闭原生对话框，让浏览器把键盘焦点交还给发起操作的按钮。
  cancelButton.value?.closest('dialog')?.close()
  job.value=undefined
  warning.value=outcome.value=''
  created.value=undefined
}
</script>
<template>
  <Overview v-if="page==='系统概览'" :s :m :dark @open="emit('open',$event)"/>
  <template v-else-if="page==='系统信息'">
    <div class="system-grid">
      <section v-for="group in system" :key="group.title" class="card system-group">
        <h2><component :is="group.icon" aria-hidden="true"/>{{group.title}}</h2>
        <dl>
          <div v-for="[name,value] in group.items" :key="name"><dt>{{name}}</dt><dd>{{value}}</dd></div>
        </dl>
      </section>
    </div>
    <p class="note"><ShieldCheck aria-hidden="true"/>管理员负责账号与服务维护。账本由用户在本机解密，恢复码只能重置登录密码，无法恢复账本密码。</p>
  </template>
  <template v-else>
    <section v-if="page==='AI 网关'" class="card">
      <div class="between"><h2>私有财务问答</h2><span class="pill" :class="{muted:s.paused||!s.configured}">{{s.paused?'已暂停':s.configured?'已配置':'未配置'}}</span></div>
      <p>只接收 L1 预设意图与脱敏汇总。每天每账号最多 30 次，UTC 零点重置。</p>
      <p v-if="!s.configured">请在服务器的 service.env 中配置上游地址、模型与密钥，重启专属服务后刷新。网页不读取密钥。</p>
      <button v-if="s.configured||s.paused" class="secondary" @click="toggle">{{s.paused?'恢复问答':'暂停问答'}}</button>
    </section>
    <div v-if="page==='邀请码'" class="between invite-tools">
      <div class="segments">
        <button :class="{chosen:!history}" :aria-pressed="!history" @click="history=false">有效邀请</button>
        <button :class="{chosen:history}" :aria-pressed="history" @click="history=true">邀请记录</button>
      </div>
      <button class="primary" @click="issue"><Plus/>签发邀请码</button>
    </div>
    <section v-if="summary" class="card audit-summary" :class="{four:summary.items.length===4}" :aria-label="page+'统计'">
      <div v-for="[label,value] in summary.items" :key="label">
        <small>{{label}}</small><strong>{{value}}</strong>
      </div>
    </section>
    <DataTable :key="page+(page==='邀请码'&&history?'历史':'')" :columns="section.cols" managed
      :class="{'account-table':page==='用户管理'}"
      :list-name="history?'邀请记录':page" :numeric="section.numeric" :empty="section.empty"
      :rows="section.rows" :hint="section.hint" :reset-key="filter" :action-disabled="busy" @act="act"
      :filter-active="filter!=='all'" @reset="filter='all'">
      <select v-if="filters.length" v-model="filter"
        :aria-label="page==='用户管理'?'用户状态':page==='操作日志'?'事件类型':'设备分类'">
        <option v-for="[key,label] in filters" :value="key" :key="key">{{label}}</option>
      </select>
      <template #cell="{column,value}">
        <span v-if="column===0&&section.cols[0]==='用户名'" class="account-name">
          <UserRound v-if="page==='用户管理'" aria-hidden="true"/><bdi>{{value||'—'}}</bdi>
        </span>
        <span v-else-if="section.cols[column]==='状态'" class="row-status" :class="{paused:value==='已暂停'}">
          <CirclePause v-if="value==='已暂停'" aria-hidden="true"/><CircleCheck v-else aria-hidden="true"/>{{value}}
        </span>
        <span v-else-if="column===1&&page==='设备会话'" class="device-kind">
          <Globe v-if="deviceClass(value)==='浏览器'" aria-hidden="true"/><MonitorSmartphone v-else aria-hidden="true"/><bdi>{{value||'—'}}</bdi>
        </span>
        <span v-else-if="column===3&&page==='备份存储'" class="device-kind"><ShieldCheck aria-hidden="true"/>{{value}}</span>
        <span v-else-if="column===0&&page==='邀请码'&&!history" class="invite-id"><Ticket aria-hidden="true"/>{{value}}</span>
        <span v-else-if="section.dates?.includes(column)" class="stamp">{{value.slice(0,10)}} <span>{{value.slice(11)}}</span></span>
        <span v-else-if="page==='用户管理'&&(column===3||column===5)" class="quota">{{value.split(' / ')[0]}}<span> / {{value.split(' / ')[1]}}</span></span>
        <bdi v-else>{{value||'—'}}</bdi>
      </template>
    </DataTable>
    <p v-if="note" class="note"><Info aria-hidden="true"/>{{note}}</p>
  </template>
  <DialogBox v-if="job" :title="job.title+job.subject"
    :aria-describedby="job.row?'operation-target operation-impact':'operation-impact'" @close="close">
    <dl v-if="job.row" id="operation-target" class="target">
      <div><dt>{{page==='邀请码'?'邀请编号':'用户名'}}</dt><dd><bdi>{{job.row.cells[0]||'—'}}</bdi></dd></div>
      <template v-if="page==='设备会话'">
        <div><dt>设备</dt><dd><bdi>{{job.row.cells[1]||'—'}}</bdi></dd></div>
        <div><dt>登录时间</dt><dd>{{job.row.cells[2]}}</dd></div>
      </template>
      <div v-if="page==='邀请码'"><dt>到期时间</dt><dd>{{job.row.cells[1]}}</dd></div>
    </dl>
    <p id="operation-impact">{{job.description}}</p>
    <small v-if="readOnly">离线预览，操作不会提交。</small>
    <label v-if="job.title==='签发'">有效期<select v-model="days" :disabled="busy"><option v-for="n in [1,3,7,14,30]" :key="n" :value="n">{{n}} 天</option></select></label>
    <p class="failure" role="alert" v-if="warning">{{warning}}</p>
    <div class="confirm-actions" :aria-busy="busy">
      <button ref="cancelButton" class="secondary" autofocus :disabled="busy" @click="close">取消</button>
      <button :class="job.title==='撤销'?'danger':'primary'" :disabled="busy||readOnly" @click="confirm">{{busy?'提交中…':'确认'+job.title}}</button>
    </div>
  </DialogBox>
  <InviteShare v-if="created" :grant="created" @close="close"/>
  <RecoveryDialog v-if="recovery" :account-id="recovery.id" :username="recovery.username"
    @close="recovery=undefined" @issued="emit('refresh')"/>
  <DialogBox v-if="outcome" :title="outcome" @close="close">
    <p>{{outcome==='注册已完成'?'这份邀请已使用。新用户可以用同一账号登录网页和安卓端。':'原链接和二维码已失效。如需邀请，请重新签发。'}}</p>
    <button class="primary" @click="close">完成</button>
  </DialogBox>
</template>
<style scoped>
.audit-summary{display:flex;padding:18px 22px;gap:18px}
.audit-summary>div{flex:1;min-width:0;display:grid;gap:6px;align-content:start;overflow-wrap:anywhere}
.audit-summary>div+div{border-left:1px solid var(--line);padding-left:clamp(14px,2vw,30px)}
.audit-summary small{color:var(--sub);font-size:13px}
.audit-summary strong{font-size:22px;line-height:1.25;font-weight:640;letter-spacing:-.4px;font-variant-numeric:tabular-nums}
.account-name,.device-kind,.invite-id,.row-status{display:inline-flex;align-items:center;gap:8px;max-width:100%;vertical-align:middle;overflow-wrap:anywhere}
.account-name bdi,.device-kind bdi{min-width:0}
.account-name{font-weight:600;gap:10px}
.account-name svg{box-sizing:content-box;width:16px;height:16px;padding:7px;background:var(--tint);border-radius:50%;color:var(--sub)}
.device-kind svg,.invite-id svg,.row-status svg{width:16px;height:16px;color:var(--sub)}
.invite-id{font-family:ui-monospace,Consolas,monospace}
.row-status{gap:5px;white-space:nowrap;color:var(--strong);font-weight:550}
.row-status.paused,.stamp span,.quota span{color:var(--sub);font-weight:400}
.row-status svg{color:currentColor;width:15px;height:15px}
.stamp{display:inline-flex;flex-wrap:wrap;gap:0 7px;white-space:nowrap;max-width:100%;font-weight:500}
.quota{font-weight:550}
.note{margin-top:-3px;font-size:13px;color:var(--sub)}
.system-grid{display:grid;gap:var(--gap);grid-template-columns:repeat(3,minmax(0,1fr))}
.system-group h2{display:flex;align-items:center;gap:9px;margin-bottom:12px}
.system-group h2 svg{color:var(--strong)}
.system-group dl>div,.target>div{display:flex;justify-content:space-between;align-items:baseline;gap:14px;font-size:13px}
.system-group dl>div{padding:14px 0}
.system-group dl>div+div{border-top:1px solid var(--line)}
.system-group dl>div:last-child{padding-bottom:2px}
dt{color:var(--sub);flex-shrink:0}
dd{font-weight:550;text-align:right;overflow-wrap:anywhere;min-width:0}
.target{display:grid;gap:9px;background:var(--tint);padding:14px;border-radius:9px}
.confirm-actions{display:flex;justify-content:flex-end;gap:10px;flex-wrap:wrap}
.confirm-actions button{min-width:84px}
@container(max-width:724px){
  .stamp{justify-content:flex-end}
  .account-name svg{padding:5px}
  .account-table :deep(tbody tr){grid-template-columns:minmax(0,1fr) auto}
  .account-table :deep(tbody td:nth-child(2)::before){content:none}
  .account-table :deep(tbody td:nth-child(n+3)){grid-column:1/-1}
}
@media(max-width:1160px){
  .system-grid{grid-template-columns:1fr}
  .system-group dl{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));column-gap:32px}
  .system-group dl>div:nth-child(2){border-top:0}
  .system-group dl>div:nth-child(3){padding-bottom:2px}
}
@media(max-width:740px){
  .audit-summary{gap:8px}
  .audit-summary>div+div{padding-left:10px}
  .audit-summary.four{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:16px}
  .audit-summary.four>div:nth-child(3){border:0;padding-left:0}
  .audit-summary small{font-size:12px}
  .audit-summary strong{font-size:18px}
  .system-group dl{display:block}
  .system-group dl>div:nth-child(2){border-top:1px solid var(--line)}
  .system-group dl>div:nth-child(3){padding-bottom:14px}
}
</style>
