<script setup>
import {computed,ref,watch,nextTick,onMounted,onBeforeUnmount} from 'vue'
import {LayoutDashboard,Server,Users,MonitorSmartphone,Ticket,Database,ScrollText,ChevronRight,
  X,Moon,Sun,ArrowDown,ArrowUp,ShieldCheck,Clock3,RefreshCw,PanelLeft} from 'lucide-vue-next'
import Operator from '../src/Operator.vue'
import AdminJump from '../src/AdminJump.vue'
import ResourceGauges from '../src/ResourceGauges.vue'
import Traffic from '../src/Traffic.vue'
import DataTable from '../src/DataTable.vue'
import brand from '../src/traceledger.svg?inline'
import {size,time,labels,duration} from '../src/api'
import {accountUsage} from '../src/console'
import {sample} from './sample.mjs'

const designs=['资源概览','运维监控','账号工作台']
const routes=[['系统概览',LayoutDashboard],['系统信息',Server],['用户管理',Users],['设备会话',MonitorSmartphone],
  ['邀请码',Ticket],['备份存储',Database],['操作日志',ScrollText]]
const mode=ref(Math.max(0,['a','b','c'].indexOf(location.hash.slice(1))))
const scenario=ref('常规'),batch=ref(0)
const theme=ref(false),page=ref('系统概览')
const dark=computed(()=>mode.value===1||mode.value===0&&theme.value)
watch(dark,v=>{document.documentElement.dataset.theme=v?'dark':'light'},{immediate:true})
function closeMenu(e){if(e.key==='Escape')mobile.value=false}
function resize(){if(innerWidth>=900)mobile.value=false}
onMounted(()=>{window.addEventListener('keydown',closeMenu);window.addEventListener('resize',resize)})
onBeforeUnmount(()=>{window.removeEventListener('keydown',closeMenu);window.removeEventListener('resize',resize)})
const current=ref('用户管理'),panel=ref(''),drawer=ref(null),compact=ref(false),mobile=ref(false)
watch(mode,v=>{
  location.hash=['a','b','c'][v];page.value='系统概览'
  mobile.value=false;window.scrollTo(0,0)
},{immediate:true})
const data=computed(()=>{
  const clock=Math.floor(Date.now()/1000)+batch.value*2
  const {metrics:m,state}=sample(clock)
  const variation=batch.value%5
  m.cpu+=variation*1.4
  m.memUsed+=variation*41210000
  if(scenario.value==='高负载'){
    m.cpu=96.5-variation;m.memUsed=Math.round(m.memTotal*.89)
    m.apiTimeline.forEach((v,i)=>{
      if(i>17){v.serverErrors+=Math.floor(v.requests/3);v.p95Ms+=i*30}
    })
    m.api.p95Ms=816;m.api.serverErrors=m.apiTimeline.reduce((s,v)=>s+v.serverErrors,0)
  }else if(scenario.value==='无请求'){
    m.api={requests:0,clientErrors:0,serverErrors:0,p95Ms:null}
    m.apiTimeline=m.apiTimeline.map(v=>({ts:v.ts,...m.api}))
  }else if(scenario.value==='采样中'){
    m.cpu=m.memUsed=m.memTotal=m.uptime=null;m.history=[]
  }
  return {m,state,clock}
})
const s=computed(()=>data.value.state),m=computed(()=>data.value.m)
const list=computed(()=>{
  const st=s.value,host=m.value,u=accountUsage(st.devices,st.versions)
  const rows=(columns,items)=>({columns,rows:items.map((items,index)=>({key:'sample-'+index,
      cells:items.map(item=>Array.isArray(item)?item[0]:String(item)),sortKeys:items.map(item=>Array.isArray(item)?item[1]:item)}))})
  return {
    用户管理:rows(['用户名','状态','有效会话','备份版本','已用空间'],st.accounts.map(v=>{
      const a=u.get(v.username)
      return [v.username,v.paused?'已暂停':'正常',a?.sessions||0,a?.versions||0,[size(a?.bytes||0),a?.bytes||0]]
    })),
    设备会话:rows(['用户名','设备','登录时间','到期时间'],st.devices.map(v=>[v.username,v.device,time(v.created),time(v.expires)])),
    备份存储:rows(['用户名','创建时间','密文大小'],st.versions.map(v=>[v.username,time(v.created),[size(v.bytes),v.bytes]])),
    邀请码:rows(['演示编号','到期时间'],st.invites.map((v,i)=>['邀请 '+(i+1),time(v.expires)])),
    操作日志:rows(['时间','事件','对象'],st.events.map(v=>[time(v.created),labels[v.action],v.target])),
    系统信息:rows(['资源','当前读数'],[['系统',host.platform],['处理器',host.cores+' 核 · '+host.arch],
      ['内存',size(host.memUsed)+' / '+size(host.memTotal)],['磁盘',size(host.diskUsed)+' / '+size(host.diskTotal)],
      ['主机运行',duration(host.uptime)],['服务运行',duration(host.age)]])
  }
})
const shortcuts=computed(()=>[...routes.slice(2,6)].map(([label,icon])=>({label,icon,value:list.value[label].rows.length})))
const latest=computed(()=>m.value.history.at(-1))
async function open(label){
  mobile.value=false
  if(mode.value===0){page.value=label;window.scrollTo(0,0);return}
  panel.value=label
  await nextTick()
  drawer.value.showModal()
}
function rail(){if(innerWidth<900)mobile.value=!mobile.value;else compact.value=!compact.value}
</script>
<template>
  <div class="lab" :class="['variant-'+mode,{compact,mobile}]" @keydown.esc="mobile=false">
    <div class="options">
      <div class="versions" role="group" aria-label="对比方案">
        <button v-for="(name,i) in designs" :key="name" :aria-pressed="mode===i" @click="mode=i">
          <b>{{'ABC'[i]}}</b>{{name}}
        </button>
      </div>
      <label>模拟数据<select v-model="scenario" aria-label="模拟场景">
        <option v-for="x in ['常规','高负载','无请求','采样中']" :key="x">{{x}}</option>
      </select></label>
      <button class="again" aria-label="切换样本" title="切换样本" @click="batch++"><RefreshCw/></button>
    </div>
    <div v-if="mode===0" class="layout management" :class="{compact,mobile}">
      <div v-if="mobile" class="scrim" @click="mobile=false"></div>
      <aside>
        <div class="logo"><img :src="brand" alt=""><span class="wordmark">智溯记账</span>
          <button class="close" aria-label="关闭导航" @click="mobile=false"><X/></button></div>
        <nav>
          <template v-for="([title,icon],i) in routes" :key="title">
            <small v-if="i===0||i===2||i===5">{{i===0?'运行监控':i===2?'账号与访问':'数据与审计'}}</small>
            <button :class="{active:page===title}" :aria-current="page===title?'page':undefined" @click="open(title)" :aria-label="title" :title="title"><component :is="icon"/><span>{{title}}</span></button>
          </template>
        </nav>
        <div class="railfoot"><div class="lock"><ShieldCheck/><span>管理控制台<small>离线预览</small></span></div></div>
      </aside>
      <div class="workspace" :inert="mobile">
        <header>
          <button aria-label="折叠导航" @click="rail"><PanelLeft/></button>
          <span class="crumb">管理控制台<ChevronRight/>{{page}}</span>
          <AdminJump :items="routes" :page @open="open"/>
          <div class="right"><span class="online"><i></i>模拟环境</span><button aria-label="切换主题" @click="theme=!theme"><Sun v-if="dark"/><Moon v-else/></button>
            <span class="who"><i>A</i>管理员</span></div>
        </header>
        <main class="body">
          <div class="heading">
            <div><h1>{{page}}</h1><span>采样于 {{time(data.clock).slice(-8)}}</span></div>
            <div class="controls">
              <button v-if="page!=='系统概览'" class="secondary" @click="open('系统概览')">返回概览</button>
              <button v-else class="secondary" aria-label="立即刷新" @click="batch++"><RefreshCw/>刷新</button>
            </div>
          </div>
          <Operator :s :m :dark :page read-only @open="open"/>
        </main>
      </div>
    </div>
    <main class="workbench" v-else-if="mode===1">
      <div class="bar"><img :src="brand" alt="智溯记账"><h1>运行监控</h1>
        <span class="live"><Clock3/>{{time(data.clock).slice(-8)}}</span>
        <button class="secondary" @click="open('操作日志')"><ScrollText/>操作日志</button>
      </div>
      <div class="operations">
        <ResourceGauges :m @details="open('系统信息')"/>
        <section class="card signal">
          <div class="between"><h2>接口健康度</h2><small>近 5 分钟</small></div>
          <div class="signal-row">
            <div><small>正常响应率</small>
              <strong :class="{attention:m.api.serverErrors>20}">{{m.api.requests?((m.api.requests-m.api.clientErrors-m.api.serverErrors)*100/m.api.requests).toFixed(2)+'%':'—'}}</strong>
            </div>
            <div><small>服务错误</small><strong>{{m.api.serverErrors}}</strong></div>
            <div><small>P95 耗时</small><strong>{{m.api.p95Ms??'—'}}<small v-if="m.api.requests"> ms</small></strong></div>
          </div>
          <div class="tape" aria-label="每十秒一组的响应状态">
            <i v-for="v in m.apiTimeline" :key="v.ts" :class="{normal:v.requests,client:v.clientErrors,server:v.serverErrors}"
              :title="time(v.ts).slice(-8)+' · '+v.requests+' 次请求 · '+v.serverErrors+' 次服务错误'"></i>
          </div>
          <div class="between marks"><small>5 分钟前</small><span>正常</span><span>4xx</span><span>5xx</span><small>现在</small></div>
          <div class="flow"><span><ArrowDown/>下行 <b>{{latest?size(latest.down)+'/s':'—'}}</b></span>
            <span><ArrowUp/>上行 <b>{{latest?size(latest.up)+'/s':'—'}}</b></span></div>
        </section>
      </div>
      <div class="work-row">
        <div class="trend-box"><Traffic :m :dark/></div>
        <div class="card panels">
          <h2>账号与数据</h2>
          <button v-for="v in shortcuts" :key="v.label" @click="open(v.label)"><component :is="v.icon"/>{{v.label}}
            <b>{{v.value}}</b><ChevronRight/></button>
        </div>
      </div>
    </main>
    <main class="business" v-else>
      <div class="bar"><img :src="brand" alt=""><h1>账号工作台</h1>
        <button class="secondary" @click="open('操作日志')"><ScrollText/>操作日志</button></div>
      <div class="work-row">
        <div class="card board">
          <div class="chooser" role="group" aria-label="工作清单">
            <button v-for="v in shortcuts" :key="v.label" :aria-pressed="current===v.label" @click="current=v.label">
              <span><component :is="v.icon"/>{{v.label}}</span><strong>{{v.value}}</strong>
            </button>
          </div>
          <DataTable :key="current" v-bind="list[current]" managed :hint="'搜索'+current"/>
        </div>
        <div class="context">
          <ResourceGauges :m @details="open('系统信息')"/>
          <section class="card stream">
            <div class="between"><h2>活动记录</h2><button class="text" @click="open('操作日志')">全部<ChevronRight/></button></div>
            <div v-for="e in s.events.slice(0,5)" :key="e.created" class="event">
              <i></i><div>{{labels[e.action]}}<small>{{e.target}}</small></div><time>{{time(e.created).slice(-8)}}</time>
            </div>
          </section>
        </div>
      </div>
    </main>
    <dialog class="lab-drawer" ref="drawer" aria-labelledby="drawer-title" @click.self="drawer.close()" @close="panel=''">
      <section v-if="panel">
        <div class="between"><h2 id="drawer-title">{{panel}}</h2><button aria-label="关闭" @click="drawer.close()"><X/></button></div>
        <DataTable :key="panel" v-bind="list[panel]" managed/>
      </section>
    </dialog>
  </div>
</template>
<style>
.lab{--top:59px;min-height:100vh}
.options,.versions,.options label,.bar,.live,.flow,.flow span,.panels button,.event,.chooser span{display:flex;align-items:center}
.options{height:var(--top);position:sticky;top:0;z-index:30;justify-content:center;gap:16px;background:var(--surface);border-bottom:1px solid var(--line)}
.options select{margin:0;font-size:13px;width:auto;padding:3px 8px;min-height:31px}
.options label,.versions button,.again{font-size:13px;color:var(--sub);gap:7px}
.versions{gap:4px;padding:3px;background:var(--tint);border-radius:9px}
.versions button{padding:6px 12px}
.versions b{font-size:11px;font-weight:650}
.versions button[aria-pressed=true]{color:var(--strong);background:var(--surface);box-shadow:0 1px 5px #10314c19;font-weight:650}
.again{height:32px;width:32px;margin-left:-12px}
.again svg{width:16px}
.lab .layout aside{top:var(--top)}
.lab .layout .workspace{min-height:calc(100dvh - var(--top))}
.lab .layout header{top:var(--top)}
.lab .layout .who{display:flex;align-items:center;gap:8px}
.lab .layout main.body{padding-top:16px}
.lab .layout .scrim{top:var(--top)}
.workbench,.business{padding:0 4% 24px;max-width:1600px;margin:auto}
.bar{gap:14px;min-height:87px}
.bar img{width:32px}
.bar .live{margin-left:auto;color:var(--sub);font-variant-numeric:tabular-nums;gap:7px}
.bar .live svg{width:16px}
.operations,.work-row{display:grid;grid-template-columns:minmax(0,1fr) minmax(0,1fr);gap:var(--gap)}
.work-row{margin-top:var(--gap);grid-template-columns:minmax(0,1.7fr) minmax(335px,1fr)}
.variant-1{--surface:#111c26;--ink:#ecf2fa;--line:#253746;--accent:#50dcc6;--strong:#55d9c4;background:#091219;--shadow:none}
.variant-1 .card{border-radius:8px}
.variant-1 .dials{padding:18px 0}
.signal{display:flex;flex-direction:column}
.signal-row{display:grid;grid-template-columns:1.4fr 1fr 1fr;margin:auto 0 0;padding:20px 0 18px}
.signal-row strong{display:block;font-size:clamp(22px,2.25vw,32px);font-weight:560}
.signal-row>div:first-child strong,.flow svg{color:var(--accent)}
.signal-row>div:first-child .attention{color:#f4b24d}
.tape{height:44px;display:flex;gap:clamp(2px,.26vw,5px)}
.tape i{display:block;flex:1;border-radius:2px;background:var(--line)}
.tape .normal,.marks span:before{background:#28ac9a}
.tape .client,.marks span:nth-child(3):before{background:var(--blue)}
.tape .server,.marks span:nth-child(4):before{background:#f4b24d}
.marks{padding:10px 0 21px;gap:9px;font-size:12px;color:var(--sub)}
.marks span:before{display:inline-block;content:"";width:7px;height:7px;margin-right:5px;border-radius:50%}
.marks small:first-child{margin-right:auto}.marks small:last-child{margin-left:auto}
.flow{border-top:1px solid var(--line);padding-top:15px;justify-content:space-between;gap:10px;flex-wrap:wrap;margin-top:auto}
.flow span,.panels button{gap:8px;color:var(--sub);font-size:13px}
.flow b,.panels b{color:var(--ink);font-weight:550;font-variant-numeric:tabular-nums}
.flow svg{width:16px}
.trend-box{display:grid;container-type:inline-size}
.panels{display:flex;flex-direction:column}
.panels h2{margin-bottom:12px}
.panels button{width:100%;flex:1;min-height:52px;justify-content:flex-start;border-top:1px solid var(--line);border-radius:0}
.panels b{margin-left:auto;font-size:19px}
.panels button:hover{background:var(--tint)}
.panels svg:last-child{width:16px}
.variant-2{--bg:#f6f7f8;--surface:white;--accent:#08786d;--strong:#06675d;--line:#e3e7eb;--tint:#f5f7fa;background:var(--bg)}
.business .bar button{margin-left:auto}
.business .work-row{margin:0;align-items:start;grid-template-columns:minmax(0,1.9fr) minmax(340px,1fr)}
.business .bar img{filter:brightness(.62) saturate(1.3);width:33px}
.business .board.card{padding:0;overflow:hidden}
.board .card{border:none;border-radius:0}
.chooser{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));border-bottom:1px solid var(--line)}
.chooser button{border-radius:0;align-items:flex-start;flex-direction:column;text-align:left;color:var(--sub);font-size:13px;padding:18px;gap:5px}
.chooser button[aria-pressed=true]{background:#eef9f6;box-shadow:inset 0 -3px var(--accent);color:var(--strong)}
.chooser button strong{font-size:26px;line-height:1.25;color:var(--ink);font-weight:600}
.chooser span{gap:6px;white-space:nowrap}
.chooser svg{width:16px}
.context{display:grid;gap:var(--gap);min-width:0}
.event{position:relative;align-items:flex-start;gap:15px;margin-top:15px;font-size:13px}
.event i{width:8px;height:8px;border-radius:50%;background:var(--accent);margin:6px 0 0 3px}
.event:not(:last-child):before{position:absolute;content:"";top:17px;bottom:-17px;left:6px;border-left:1px solid var(--line)}
.event small{display:block;margin-top:2px}
.event time{margin-left:auto;font-size:12px;color:var(--muted)}
.lab .lab-drawer{width:min(90%,890px);max-height:90dvh;padding:0;overflow:auto}
.lab .lab-drawer section>.between{padding:16px 18px}
.lab .lab-drawer .table{border-radius:0;border-bottom:0}
@media(max-width:1070px){
 .business .work-row{grid-template-columns:minmax(0,1fr)}
 .context{grid-template-columns:repeat(2,minmax(0,1fr))}
 .workbench,.business{padding:0 2% 24px}
}
@media(max-width:890px){
 .work-row,.operations{grid-template-columns:minmax(0,1fr)}
 .operations .signal{min-height:255px}
}
@media(max-width:740px){
 .lab{--top:93px}.options{flex-wrap:wrap;padding:6px;gap:5px 16px;align-content:center}
 .versions{justify-content:center;width:100%;gap:1px}
 .versions button{padding:6px 5px;gap:4px;white-space:nowrap;font-size:12px}
 .options select{min-height:30px;font-size:12px}
 .workbench,.business{padding:0 12px 22px}
 .context{grid-template-columns:minmax(0,1fr)}
 .bar{min-height:66px;gap:9px}.bar img{width:26px}.bar h1{font-size:18px}
 .workbench .bar .live{display:none}.bar button{margin-left:auto}
 .chooser{grid-template-columns:1fr 1fr}.chooser button{padding:12px;flex-direction:row;justify-content:space-between;font-size:12px}
 .chooser button strong{font-size:19px}
 .signal-row strong{font-size:20px}
 .marks{gap:5px}.marks span:before{margin-right:3px}
 .lab .lab-drawer{width:95%}
}
</style>
