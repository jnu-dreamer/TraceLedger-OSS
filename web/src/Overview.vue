<script setup lang="ts">
import {computed,defineAsyncComponent,shallowRef} from 'vue'
import ResourceGauges from './ResourceGauges.vue'
import ResponseStrip from './ResponseStrip.vue'
import DialogBox from './DialogBox.vue'
import {Users,MonitorSmartphone,Database,Sparkles,Ticket,ArrowUpRight,ChevronRight,ListChecks,LogIn,KeyRound,ShieldCheck,Activity} from 'lucide-vue-next'
import {size,total,formatPanelEvent,time,type Metrics,type Operator} from './api'
import {deviceClass} from './console'
const Traffic=defineAsyncComponent(()=>import('./Traffic.vue'))
const props=defineProps<{m:Metrics,s:Operator,dark:boolean}>()
defineEmits<{open:[value:string]}>()

const stats=computed(()=>{
  const s=props.s,paused=s.accounts.filter(a=>a.paused).length
  const web=s.devices.filter(d=>deviceClass(d.device)==='浏览器').length
  return [
    {title:'账本用户',page:'用户管理',icon:Users,value:s.accounts.length,detail:'正常 '+(s.accounts.length-paused)+' · 暂停 '+paused},
    {title:'有效会话',page:'设备会话',icon:MonitorSmartphone,value:s.devices.length,detail:'网页 '+web+' · 其他 '+(s.devices.length-web)},
    {title:'备份版本',page:'备份存储',icon:Database,value:s.versions.length,detail:'密文占用 '+size(total(s.versions))},
    s.configured||s.paused?{title:'今日 AI 调用',page:'AI 网关',icon:Sparkles,value:s.accounts.reduce((n,a)=>n+a.calls,0),
      detail:s.paused?'网关已暂停':'按 UTC 自然日统计'}:
      {title:'有效邀请',page:'邀请码',icon:Ticket,value:s.invites.length,
        detail:s.invites.length?'最早到期 '+time(Math.min(...s.invites.map(i=>i.expires))).slice(5,16):'暂无待使用邀请'}
  ]
})
const recent=computed(()=>props.s.events.slice(0,5).map(formatPanelEvent))
const entry=shallowRef<ReturnType<typeof formatPanelEvent>>()
function eventIcon(action:string){
  const kind=action.split('.')[0]
  if(kind==='invite')return Ticket
  if(kind==='device')return MonitorSmartphone
  if(kind==='recovery')return KeyRound
  if(kind==='panel')return ShieldCheck
  if(kind==='account')return action==='account.login'?LogIn:Users
  return Activity
}
</script>

<template>
  <div class="ops">
    <section class="card kpi" aria-label="业务概览">
      <button v-for="(item,i) in stats" :class="['teal','blue','violet','ochre'][i]" :key="item.title" @click="$emit('open',item.page)" :aria-label="'查看'+item.page">
        <i><component :is="item.icon"/></i>
        <span>{{item.title}}<ArrowUpRight/></span>
        <strong>{{item.value.toLocaleString('zh-CN')}}</strong>
        <small>{{item.detail}}</small>
      </button>
    </section>
    <div class="monitor">
      <!-- 固定网格单元，图表按需下载时资源卡也留在原位。 -->
      <div class="trend-slot">
        <Suspense>
          <Traffic :m :dark/>
          <template #fallback><section role="status" class="card waiting">正在载入运行趋势…</section></template>
        </Suspense>
      </div>
      <ResourceGauges :m @details="$emit('open','系统信息')"/>
    </div>
    <div class="monitor lower">
      <section class="card latest-log">
        <div class="between">
          <h2>最近操作</h2><button class="text" @click="$emit('open','操作日志')">全部日志<ChevronRight/></button>
        </div>
        <div v-if="!s.events.length" class="empty"><ListChecks/>暂无操作</div>
        <div v-else class="log-list">
          <button v-for="(item,index) in recent" :key="item.created+item.action+index" @click="entry=item" aria-haspopup="dialog">
            <span><component :is="eventIcon(item.action)"/>{{item.label}}</span>
            <span :title="item.target">{{item.target}}</span>
            <time :title="time(item.created)">{{time(item.created).slice(5)}}</time>
            <ChevronRight/>
          </button>
        </div>
      </section>
      <ResponseStrip :m/>
      <DialogBox v-if="entry" title="操作详情" @close="entry=undefined">
        <dl class="operation-detail">
          <div><dt>操作</dt><dd>{{entry.label}}</dd></div>
          <div><dt>{{entry.action==='panel.login'?'登录方式':'对象'}}</dt><dd>{{entry.target}}</dd></div>
          <div><dt>时间</dt><dd>{{time(entry.created)}}</dd></div>
        </dl>
        <button class="secondary" @click="entry=undefined;$emit('open','操作日志')">查看全部日志<ChevronRight/></button>
      </DialogBox>
    </div>
  </div>
</template>

<style scoped>
.ops,.monitor{display:grid;gap:var(--gap);min-width:0;grid-template-columns:minmax(0,1fr)}
.ops{container-type:inline-size}
.monitor{grid-template-columns:minmax(0,1.58fr) minmax(355px,1fr)}
.trend-slot{display:grid;grid-template-columns:minmax(0,1fr);min-width:0;min-height:332px;container-type:inline-size}
.waiting{display:grid;place-items:center;color:var(--muted);font-size:13px}
@container(max-width:820px){
  .monitor{grid-template-columns:minmax(0,1fr)}
  .monitor:not(.lower)>.trend-slot{grid-row:2}
}
@container(max-width:550px){
  .trend-slot{min-height:350px}
}
.kpi.card{padding:0;display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:var(--gap);border:none;background:none;box-shadow:none}
.ochre{--tone:#bf7d29}
.kpi button{display:grid;position:relative;grid-template-columns:minmax(0,1fr);gap:3px;
  background:var(--surface);border:1px solid var(--line);box-shadow:var(--shadow);align-content:center;
  border-radius:14px;padding:16px 19px;min-height:116px;text-align:left;transition:border-color .16s,box-shadow .16s,transform .14s}
.kpi button>i{position:absolute;right:17px;top:16px;width:36px;height:36px;display:grid;place-items:center;border-radius:11px;
  background:color-mix(in srgb,var(--tone) 10%,var(--surface));color:var(--tone)}
.kpi button>i svg{width:19px;height:19px}
.kpi button span{display:flex;align-items:center;gap:5px;color:var(--sub);font-size:13px;font-weight:550}
.kpi button span svg{width:14px;height:14px;color:var(--muted);transition:transform .16s}
.kpi button:is(:hover,:focus-visible){
  border-color:color-mix(in srgb,var(--tone) 50%,var(--line));box-shadow:0 4px 14px #1329290a}
.kpi button:hover span svg{transform:translate(2px,-2px);color:var(--strong)}
.kpi strong{font-size:30px;font-weight:640;line-height:1.24;letter-spacing:-.6px;overflow:hidden;text-overflow:ellipsis;padding-right:26px}
.kpi small{font-weight:400;text-overflow:ellipsis;white-space:nowrap;overflow:hidden}
.log-list{margin-top:7px}
.log-list button{display:grid;width:100%;grid-template-columns:minmax(0,1.1fr) minmax(0,1fr) auto 16px;align-items:center;gap:12px;
  min-height:44px;font-size:13px;text-align:left;border-radius:0}
.log-list button+button{border-top:1px solid var(--line)}
.log-list button:hover{background:var(--tint);color:var(--strong)}
.log-list button:active{transform:none}
.log-list button>svg,.log-list span svg{width:15px;height:15px;color:var(--muted)}
.log-list span svg{margin-right:10px;vertical-align:-3px;color:var(--strong)}
.log-list span{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.log-list span+span,.log-list time{color:var(--sub)}
.log-list time{font-size:12px;font-variant-numeric:tabular-nums}
.operation-detail>div{display:flex;align-items:baseline;justify-content:space-between;gap:16px;padding:12px 0}
.operation-detail>div+div{border-top:1px solid var(--line)}
.operation-detail dt{flex:none}
.operation-detail dd{text-align:right;overflow-wrap:anywhere}
@container(max-width:935px){
  .kpi button{padding:13px;min-height:108px}
  .kpi button>i{width:29px;height:29px;top:11px;right:11px;border-radius:9px}
  .kpi button>i svg{width:16px;height:16px}
  .kpi strong{font-size:26px}
}
@container(max-width:710px){
  .kpi.card{grid-template-columns:repeat(2,minmax(0,1fr));gap:10px}
  .kpi button{min-height:100px;gap:2px}
  .kpi small{font-size:11px}
}
@container(max-width:525px){
  .log-list button{grid-template-columns:minmax(0,1fr) auto 14px;gap:2px 7px;padding:10px 0}
  .log-list span+span{grid-area:2/1/3/3;font-size:12px;padding-left:25px}
  .log-list button>svg{grid-area:1/3/3/4}
}
@container(max-width:340px){
  .kpi button{padding:10px;min-height:95px}
  .kpi button span{font-size:12px;gap:2px}
  .kpi button span svg{display:none}
  .kpi button>i{width:25px;height:25px;top:9px;right:9px}
  .kpi strong{font-size:24px}
}
</style>
