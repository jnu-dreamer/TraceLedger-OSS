<script setup lang="ts">
import {computed,ref,shallowRef,watch,onMounted,onBeforeUnmount,nextTick} from 'vue'
import {Pause,Play,Maximize2,Minimize2} from 'lucide-vue-next'
import {init,use,graphic,type ECharts} from 'echarts/core'
import {GridComponent,TooltipComponent} from 'echarts/components'
import {LineChart} from 'echarts/charts'
import {SVGRenderer} from 'echarts/renderers'
import {size,type Metrics} from './api'
import {timelineFor} from './console'

use([GridComponent,TooltipComponent,LineChart,SVGRenderer])
const props=defineProps<{m:Metrics,dark:boolean}>()
const views=['账本接口','响应耗时','网络流量'] as const
const active=ref<typeof views[number]>(props.m.api.requests?'账本接口':'网络流量')
const network=computed(()=>active.value==='网络流量')
const latency=computed(()=>active.value==='响应耗时')
const period=ref(5)
const root=ref<HTMLElement>()
const title=computed(()=>network.value?'服务器上行与下行速率趋势':latency.value?'账本接口响应耗时趋势':'账本接口请求与错误趋势')
// 每次轮询替换整份快照，暂停只保留趋势图的读数，其他面板正常刷新。
const frozen=shallowRef<Metrics>()
const display=computed(()=>frozen.value??props.m)
const modal=ref<HTMLDialogElement>(),wide=ref(false),expand=ref<HTMLButtonElement>()
function pause(){frozen.value=frozen.value?undefined:props.m}
async function enlarge(){
  if(wide.value){modal.value?.close();return}
  wide.value=true
  await nextTick()
  modal.value?.showModal()
  expand.value?.focus()
}
async function restore(){
  wide.value=false
  await nextTick()
  expand.value?.focus({preventScroll:true})
}
const rows=computed(()=>timelineFor(display.value))
const last=computed(()=>display.value.history.at(-1))
const noSample=computed(()=>network.value?!last.value:!rows.value.some(r=>r.requests))
const totals=computed(()=>{
  const s=display.value.api
  if(network.value)return [
    ['下行',last.value?size(last.value.down)+'/s':'—'],
    ['上行',last.value?size(last.value.up)+'/s':'—']
  ]
  if(latency.value)return [['P95',s.p95Ms===null?'—':s.p95Ms+' ms']]
  return [['请求',s.requests.toLocaleString('zh-CN')+' 次'],['错误',(s.clientErrors+s.serverErrors)+' 次']]
})
// 图例和 ECharts 共用颜色。暂停只冻结数据，主题仍随页面切换。
const palette=computed(()=>props.dark?{
  series:['#62e1bf','#93b9ff'],axis:'#aec2c6',grid:'#324c53',
  hint:'#0a2028',border:'#416169',text:'#f2fbfc',pointer:'#b3cacb'
}:{
  series:['#087d6b','#406fcb'],axis:'#57696d',grid:'#dce6e6',
  hint:'#ffffff',border:'#d4e0df',text:'#172827',pointer:'#849b9c'
})
let chart:ECharts|undefined,observer:ResizeObserver|undefined

/** 网络采样是速率，接口是每十秒计数。空白耗时不补成零。 */
function update(){
  if(!root.value||!chart)return
  const current=(network.value?last.value?.ts:rows.value.at(-1)?.ts)??Date.now()/1000
  const start=current-60*(network.value?period.value:5)
  const history=display.value.history.filter(p=>p.ts>=start)
  const {axis:fg,grid:line,series:accents,hint,border,text,pointer}=palette.value
  const unit=history.some(p=>p.up>=1048576||p.down>=1048576)?1048576:1024
  const unitName=unit===1024?' KiB/s':' MiB/s'
  const ticks=(v:number)=>!v?'0':network.value?+(v/unit).toFixed(1)+unitName:latency.value?v+' ms':String(v)
  type Value=[number,number|null]
  const lines:{name:string,data:Value[]}[]=network.value?
    (['down','up'] as const).map((k,i)=>({name:i?'上行':'下行',data:history.map(p=>[p.ts*1000,p[k]])})):
    latency.value?[{name:'P95',data:rows.value.map(p=>[p.ts*1000,p.p95Ms])}]:
    [{name:'请求',data:rows.value.map(p=>[p.ts*1000,p.requests])},
     {name:'错误',data:rows.value.map(p=>[p.ts*1000,p.clientErrors+p.serverErrors])}]
  chart.setOption({
    animation:false,
    // 为不同位数的刻度保留固定栏宽。轮询变化只更新读数和曲线。
    grid:{left:network.value?78:latency.value?65:35,right:21,bottom:24,top:12,outerBoundsMode:'none'},
    tooltip:{trigger:'axis',renderMode:'richText',confine:true,transitionDuration:0,
      backgroundColor:hint,borderColor:border,textStyle:{color:text,fontSize:12},
      axisPointer:{lineStyle:{color:pointer,type:'dashed'}},
      valueFormatter:(v:number|null)=>v==null?'—':network.value?size(v)+'/s':v+(latency.value?' ms':' 次')},
    xAxis:{type:'time',min:start*1000,max:current*1000,splitNumber:root.value.clientWidth<460?3:6,
      axisTick:{show:false},axisLine:{show:false},
      axisLabel:{color:fg,fontSize:11,hideOverlap:true,formatter:network.value&&period.value===1?'{HH}:{mm}:{ss}':'{HH}:{mm}'}},
    yAxis:{type:'value',min:0,minInterval:network.value?undefined:1,splitNumber:4,
      axisLabel:{color:fg,fontSize:11,formatter:ticks},
      splitLine:{lineStyle:{color:line,type:'dashed'}}},
    series:lines.map(({name,data},i)=>({
      id:name,name,data,type:'line',smooth:network.value?0.2:false,connectNulls:false,
      showSymbol:latency.value||data.length===1,symbol:'circle',symbolSize:5,
      itemStyle:{color:accents[i]},lineStyle:{width:2.3,color:accents[i]},
      areaStyle:{color:new graphic.LinearGradient(0,0,0,1,
        [{offset:0,color:accents[i]+(props.dark?(i?'26':'54'):(i?'14':'2e'))},{offset:1,color:accents[i]+'00'}])}
    }))
  },{replaceMerge:['series']})
}
onMounted(()=>{
  if(!root.value)return
  chart=init(root.value,undefined,{renderer:'svg'})
  observer=new ResizeObserver(()=>{
    if(!chart||!root.value||chart.getWidth()===root.value.clientWidth&&chart.getHeight()===root.value.clientHeight)return
    chart.resize();update()
  })
  observer.observe(root.value)
  update()
})
watch([display,active,period,wide,palette],update,{flush:'post'})
onBeforeUnmount(()=>{observer?.disconnect();chart?.dispose();chart=undefined})
</script>
<template>
  <dialog class="wide-trend" ref="modal" aria-label="运行趋势大图" @close="restore" @click.self="modal?.close()"/>
  <Teleport :to="modal||'body'" :disabled="!wide">
    <section class="card telemetry" :class="{enlarged:wide,night:dark}" aria-label="运行趋势"
      :style="{'--curve-main':palette.series[0],'--curve-alt':palette.series[1]}">
      <div class="switcher">
        <div class="view-tabs" role="group" aria-label="趋势指标">
          <button v-for="name in views" :key="name" :aria-pressed="active===name" @click="active=name">{{name}}</button>
        </div>
        <div class="chart-tools">
          <button :aria-label="frozen?'继续趋势更新':'暂停趋势更新'" :title="frozen?'继续趋势更新':'暂停趋势更新'" :aria-pressed="!!frozen" @click="pause">
            <Play v-if="frozen"/><Pause v-else/>
          </button>
          <button ref="expand" :aria-label="wide?'还原趋势图':'放大趋势图'" :title="wide?'还原趋势图':'放大趋势图'" @click="enlarge">
            <Minimize2 v-if="wide"/><Maximize2 v-else/>
          </button>
        </div>
      </div>
      <div class="figures">
        <span v-for="[name,value] in totals" :key="name">{{name}}<strong>{{value}}</strong></span>
        <div class="range">
          <small v-if="frozen" class="paused">已暂停</small>
          <div v-if="network" class="period" role="group" aria-label="网络统计周期">
            <button v-for="n in [1,5,10]" :key="n" :aria-pressed="period===n" @click="period=n">{{n}} 分钟</button>
          </div>
          <small v-else-if="display.apiTruncated">仅含最近 1,024 次</small>
          <small v-else>{{latency?'响应首部耗时 · 近 5 分钟':'近 5 分钟 · 每 10 秒一组'}}</small>
        </div>
      </div>
      <div class="plot">
        <div class="chart" ref="root" role="img" :aria-label="title"></div>
        <small v-if="noSample">{{network?'等待主机采样':'这段时间暂无接口请求'}}</small>
      </div>
    </section>
  </Teleport>
</template>
<style scoped>
.wide-trend{padding:0;width:min(1230px,94vw);border:0;overflow:hidden;container-type:inline-size}
.telemetry.card{
  --plot-bg:var(--surface);--plot-ink:var(--ink);--plot-sub:var(--sub);--plot-label:#57696d;
  --tabs-bg:var(--tint);--active-bg:var(--surface);--tab-hover:#e9efef;
  --selected-bg:var(--accentSoft);--selected-ink:var(--strong);--paused:#905808;
  background:var(--plot-bg);color:var(--plot-ink);display:flex;flex-direction:column;min-width:0;min-height:332px;padding:18px 21px}
.telemetry.night{
  --plot-bg:#132f37;--plot-ink:#f7fcfd;--plot-sub:#c8dedd;--plot-label:#b3ccce;
  --tabs-bg:#0c242b;--active-bg:#305058;--tab-hover:#ffffff10;
  --selected-bg:#22474a;--selected-ink:#86f4d2;--paused:#ffe09e;
  border-color:#1a383f
}
.telemetry.enlarged{height:min(82dvh,800px);min-height:min(300px,85dvh);border-radius:0}
.switcher,.view-tabs,.figures,.figures span,.chart-tools,.period,.range{display:flex;align-items:center}
.switcher{justify-content:space-between;gap:5px}
.view-tabs{background:var(--tabs-bg);padding:3px;border-radius:9px;gap:2px}
.telemetry button{min-height:31px;color:var(--plot-sub);font-size:13px;white-space:nowrap;border-radius:7px;padding:0 12px}
.telemetry button:hover{background:var(--tab-hover);color:var(--plot-ink)}
.telemetry button:focus-visible{outline:2px solid var(--curve-main);outline-offset:1px}
.view-tabs button[aria-pressed=true]{color:var(--plot-ink);background:var(--active-bg);font-weight:600;box-shadow:0 1px 2px #08182030}
.chart-tools{gap:3px}
.chart-tools button{width:32px;padding:0}
.chart-tools button[aria-pressed=true],.chart-tools button:hover{color:var(--selected-ink);background:var(--selected-bg)}
.chart-tools svg{width:16px;height:16px}
.figures{height:57px;gap:18px}
.figures span{gap:6px;color:var(--plot-sub);font-size:12px;white-space:nowrap}
.figures span:before{content:'';width:9px;height:9px;border-radius:3px;background:var(--curve-main)}
.figures span+span:before{background:var(--curve-alt)}
.figures strong{color:var(--plot-ink);font-size:16px;font-weight:620}
.range{margin-left:auto;gap:10px}
.telemetry small{font-size:12px;color:var(--plot-label);white-space:nowrap}
.telemetry .paused{color:var(--paused)}
.period button{min-height:29px;padding:0 8px;font-size:12px}
.period [aria-pressed=true]{color:var(--selected-ink);background:var(--selected-bg)}
.plot{position:relative;display:flex;flex:1;min-height:128px;min-width:0}
.plot small{position:absolute;top:45%;left:50%;transform:translate(-50%,-50%);background:var(--plot-bg);padding:4px 9px}
.chart{position:absolute;inset:0;height:100%;min-height:0}
@container(max-width:560px){
  .telemetry.card{padding:16px;min-height:332px}
  .figures{height:84px;display:grid;grid-template-columns:auto 1fr;grid-template-rows:28px 32px;align-content:center;gap:4px 10px}
  .range{grid-column:1/-1;margin-left:0}
  .figures strong{font-size:14px}
  .view-tabs button{padding:0 8px;font-size:12px}
}
@container(max-width:395px){
  .chart-tools{gap:0}.chart-tools button{width:27px}
  .view-tabs{gap:0}.view-tabs button{padding:0 5px}
  .figures strong{font-size:12px}
  .figures span{gap:4px}
  .figures span:before{width:6px;height:6px}
  .period button{padding:0 5px}
  .telemetry small{font-size:11px}
}
@container(max-width:310px){
  .telemetry.card{padding-inline:10px}
  .view-tabs button{padding:0 4px}
  .figures{gap:3px 6px}
  .figures strong{font-size:11px}
}
</style>
