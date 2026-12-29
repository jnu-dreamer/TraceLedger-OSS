<script setup lang="ts">
import { computed,ref,watch } from 'vue'
import { ArrowDownLeft,ArrowUpRight,ChartLine,ChartColumn,ChevronLeft,ChevronRight,Wallet } from 'lucide-vue-next'
import { yuan,type Snapshot } from './ledger'
import { outlook,shiftMonth,type DetailFilter } from './outlook'
import {plot,coords,area,splitSlices} from './plot'
import SpendingDetails from './SpendingDetails.vue'

const props=defineProps<{snapshot:Snapshot,month:string,months:string[]}>()
const emit=defineEmits<{select:[month:string],detail:[filter:DetailFilter]}>()
const latest=computed(()=>props.months[0]||props.month)
const end=ref(latest.value)
const start=computed(()=>shiftMonth(end.value,-5))
const older=computed(()=>props.months.find(m=>m<start.value))
const newer=computed(()=>props.months.filter(m=>m>end.value).at(-1))
const metric=ref<'net'|'income'|'balance'>('net')
const modes=[['net','净支出'],['income','收入'],['balance','结余']] as const
function reveal(id:string){
  if(end.value>latest.value)end.value=latest.value
  if(id<start.value||id>end.value)end.value=id
}
watch([()=>props.month,latest],()=>reveal(props.month),{immediate:true})
function move(id:string,direction:number){
  const target=direction>0?shiftMonth(id,5):id
  end.value=target>latest.value?latest.value:target
  emit('select',id)
}
const report=computed(()=>outlook(props.snapshot.entries,props.month,props.snapshot.asOf,props.snapshot.budget,end.value))
const difference=computed(()=>{
  const {net,previousNet,partial}=report.value
  const label=partial?'上月同期':'上月'
  if(previousNet===null)return label+'无记录'
  const delta=net-previousNet
  return delta===0n?'与'+label+'持平':'较'+label+(delta>0n?'多 ':'少 ')+'¥ '+yuan(delta<0n?-delta:delta)
})
const colors=['var(--accent)','#577CE6','#EEA653','#9F7CE1','#DF7185','#8999AD']
const focus=ref<number>()
const slices=computed(()=>splitSlices(report.value.profile))
const activeSlice=computed(()=>slices.value[focus.value??0]??slices.value[0])
const expanded=ref(false)
watch(()=>props.month,()=>{expanded.value=false;focus.value=undefined})
const rows=computed(()=>report.value.profile.slice(0,expanded.value?undefined:5))
const progress=computed(()=>props.snapshot.budget>0n?Number(report.value.net*1000n/props.snapshot.budget)/10:0)
const elapsed=computed(()=>Math.round(100*report.value.elapsed/report.value.length))
const line=ref(true)
const charts=computed(()=>modes.map(([id,label],i)=>{
  const series=report.value.trend
  return {id,label,color:colors[i],amount:series.find(t=>t.month===props.month)?.[id]??0n,
    ...plot(series.map(t=>t[id]))}
}))
const view=computed(()=>charts.value.find(c=>c.id===metric.value)!)
const hover=ref<number>()
const cursor=computed(()=>hover.value??report.value.trend.findIndex(t=>t.month===props.month))
const peek=computed(()=>report.value.trend[cursor.value])
function shortAmount(v:bigint|null){
  if(v===null)return '—'
  const n=v<0n?-v:v
  if(n<100000n)return yuan(v).replace(/\.00$/,'')
  if(n<1000000n)return (v<0n?'-':'')+String((n+50n)/100n)
  return (v<0n?'-':'')+String(Number((n+50000n)/100000n)/10)+'万'
}
function pickSlice(i:number){
  const s=slices.value[i]
  if(s.grouped)expanded.value=true
  else emit('detail',{kind:'category',value:s.name})
}
function percent(s:number){
  return s>0&&s<1?'<1%':Math.round(s)+'%'
}
function moveFocus(event:KeyboardEvent,index:number){
  const dir=event.key==='ArrowLeft'?-1:event.key==='ArrowRight'?1:0
  if(!dir)return
  event.preventDefault()
  const group=(event.currentTarget as HTMLElement).parentElement!
  const items=group.querySelectorAll('button')
  for(let i=index+dir;items[i];i+=dir)if(!items[i].disabled){items[i].focus();break}
}
</script>
<template>
  <div class="gauges" aria-label="月度收支">
    <button v-for="(c,i) in charts" :key="c.id" class="metric card" :class="{wideValue:yuan(c.amount).length>10}" :aria-pressed="metric===c.id"
      :style="{'--tone':c.color}" :aria-label="'查看'+c.label+'趋势，¥ '+yuan(c.amount)" @click="metric=c.id">
      <span><small><component :is="[ArrowUpRight,ArrowDownLeft,Wallet][i]"/>{{c.label}}</small>
        <strong>¥ {{yuan(c.amount)}}</strong></span>
      <svg class="spark" aria-hidden="true" viewBox="0 -10 600 120" preserveAspectRatio="none">
        <defs><linearGradient :id="'mini-'+c.id" x2="0" y2="100%"><stop stop-color="currentColor" stop-opacity=".22"/><stop offset="100%" stop-color="currentColor" stop-opacity="0"/></linearGradient></defs>
        <g v-for="(seg,j) in c.segments" :key="j">
          <polygon :points="area(seg,c.zero)" :fill="'url(#mini-'+c.id+')'"/>
          <polyline :points="coords(seg)" fill="none" stroke="currentColor" stroke-width="2" vector-effect="non-scaling-stroke" stroke-linejoin="round" stroke-linecap="round"/>
          <path v-if="seg.length===1" :d="'M'+seg[0].x+' '+seg[0].y+'h.01'" stroke="currentColor" stroke-width="5" stroke-linecap="round" vector-effect="non-scaling-stroke"/>
        </g>
      </svg>
    </button>
  </div>
  <section class="outlook">
    <article class="card trend" :style="{'--tone':view.color}">
      <div class="between">
        <h2>近六个月{{view.label}}</h2>
        <div class="view-switch">
          <div class="segments">
            <button v-for="[id,name] in modes" :key="id" :aria-pressed="metric===id" :class="{chosen:metric===id}" @click="metric=id">{{name}}</button>
          </div>
          <button class="shape" :aria-label="line?'切换柱状图':'切换折线图'" :title="line?'柱状图':'折线图'" @click="line=!line">
            <ChartColumn v-if="line"/><ChartLine v-else/>
          </button>
        </div>
      </div>
      <div class="window">
        <button aria-label="更早六个月" :disabled="!older" @click="older&&move(older,-1)"><ChevronLeft/></button>
        <small>{{start}} 至 {{end}}</small>
        <button aria-label="更晚六个月" :disabled="!newer" @click="newer&&move(newer,1)"><ChevronRight/></button>
        <button class="text" :disabled="month===latest" @click="move(latest,0)">回到最新</button>
      </div>
      <div class="history">
        <div class="graph" aria-hidden="true">
          <div v-for="tick in view.ticks" :key="String(tick.cents)" class="gridline" :class="{zero:!tick.cents}" :style="{top:tick.y+'%'}">
            <small>{{shortAmount(tick.cents)}}</small>
          </div>
          <svg v-if="line" viewBox="0 0 600 100" preserveAspectRatio="none">
            <defs><linearGradient id="flow-fill" x2="0" y2="100%"><stop stop-color="currentColor" stop-opacity=".25"/><stop offset="100%" stop-color="currentColor" stop-opacity=".015"/></linearGradient></defs>
            <g v-for="(seg,i) in view.segments" :key="i">
              <polygon :points="area(seg,view.zero)" fill="url(#flow-fill)"/>
              <polyline :points="coords(seg)" fill="none" stroke="currentColor" stroke-width="2.6" stroke-linejoin="round" stroke-linecap="round" vector-effect="non-scaling-stroke"/>
            </g>
          </svg>
        </div>
        <div class="months" @mouseleave="hover=undefined" @focusout="hover=undefined">
          <button v-for="(point,i) in report.trend" :key="point.month" :disabled="!months.includes(point.month)"
            :aria-label="'查看 '+point.month" :aria-pressed="point.month===month" :class="{inspected:cursor===i}"
            @mouseenter="hover=i" @focus="hover=i" @keydown="moveFocus($event,i)" @click="emit('select',point.month)">
            <span class="mark">
              <template v-if="view.points[i]">
                <i v-if="line||!point[metric]" class="dot" :style="{top:view.points[i]!.y+'%'}"/>
                <i v-else class="bar" :class="{loss: (point[metric]??0n)<0n}"
                  :style="{top:Math.min(view.zero,view.points[i]!.y)+'%',height:Math.abs(view.zero-view.points[i]!.y)+'%'}"/>
              </template>
            </span>
            <b>{{Number(point.month.slice(5))}} 月</b>
            <small>{{shortAmount(point[metric])}}</small>
          </button>
        </div>
      </div>
      <div class="caption between">
        <span v-if="peek">{{peek.month}} · {{view.label}} <b>{{peek[metric]===null?'无记录':'¥ '+yuan(peek[metric]??0n)}}</b></span>
        <span v-if="metric==='net'&&peek?.month===month">{{difference}}</span>
      </div>
    </article>
    <article class="card profile">
      <div class="between"><h2>消费构成</h2><small>{{report.active}} 个消费日 · {{report.profile.length}} 类</small></div>
      <div v-if="activeSlice" class="composition" @mouseleave="focus=undefined" @focusout="focus=undefined">
        <div class="wheel">
          <svg viewBox="0 0 200 200" aria-hidden="true">
            <circle v-for="(slice,i) in slices" :key="i" cx="100" cy="100" r="82" pathLength="100"
              fill="none" transform="rotate(-90 100 100)" :stroke="colors[i]" :stroke-width="(focus??0)===i?27:21"
              :stroke-dasharray="Math.max(slice.portion-(slices.length===1?0:Math.min(.65,.14*slice.portion)),0)+' 100'"
              :stroke-dashoffset="-slice.offset" @mouseenter="focus=i" @click="pickSlice(i)"/>
          </svg>
          <span><b>{{percent(activeSlice.portion)}}</b><small>{{activeSlice.name}}</small></span>
        </div>
        <div class="legend">
          <button v-for="(group,i) in rows" :key="group.name" class="category" :class="{active:focus===i}"
            :title="'查看'+group.name+'支出'" @focus="focus=Math.min(i,5)" @mouseenter="focus=Math.min(i,5)" @click="emit('detail',{kind:'category',value:group.name})">
            <i :style="{background:colors[Math.min(i,5)]}"/><span>{{group.name}}</span>
            <small>{{group.share||'<1'}}%</small><b>¥ {{yuan(group.amount)}}</b>
          </button>
          <button v-if="report.profile.length>5" class="text" @click="expanded=!expanded">{{expanded?'收起分类':'其余 '+(report.profile.length-5)+' 类'}}</button>
        </div>
      </div>
      <p v-else class="empty">所选月份暂无已确认的正支出</p>
      <div v-if="report.gross||report.refunds" class="caption between"><span>支出 <b>¥ {{yuan(report.gross)}}</b></span><span>退款 ¥ {{yuan(report.refunds)}}</span></div>
    </article>
  </section>
  <section v-if="report.elapsed" class="card pace">
    <div class="forecast">
      <div class="between"><h2>月末支出估算</h2>
        <span :class="['pill',{muted:report.state==='未设置',alert:report.state==='已超出',caution:report.state==='预计超出'||report.state==='已用完'}]">{{report.state}}</span>
      </div>
      <strong>{{report.projected!==null?'¥ '+yuan(report.projected):'—'}}</strong>
      <small>截至 {{month}}-{{String(report.elapsed).padStart(2,'0')}} · {{report.projected!==null?'按已过天数日均净支出推算':report.overflow?'超出估算范围':report.elapsed===report.length?'本月已结束':'满 7 天且至少有 3 个消费日后估算'}}</small>
    </div>
    <div v-if="snapshot.budget" class="budget">
      <div class="between"><span>月预算 <b>¥ {{yuan(snapshot.budget)}}</b></span>
        <span>{{report.net>snapshot.budget?'已超出':'剩余'}} <b>¥ {{yuan(report.net>snapshot.budget?report.net-snapshot.budget:snapshot.budget-report.net)}}</b></span>
      </div>
      <div class="meter" role="meter" aria-label="预算已用" :aria-valuenow="Math.min(progress,100)" aria-valuemin="0" aria-valuemax="100" :aria-valuetext="progress+'%'">
        <i :style="{width:Math.min(100,progress)+'%'}"/><em :style="{left:elapsed+'%'}"/>
      </div>
      <div class="between"><small>预算已用 {{progress}}%</small><small>本月已过 {{elapsed}}% · {{report.elapsed}} / {{report.length}} 天</small></div>
    </div>
    <p v-else>尚未设置月预算</p>
  </section>
  <SpendingDetails :report :month @detail="emit('detail',$event)"/>
</template>
<style scoped>
.between{flex-wrap:wrap}
.gauges{gap:var(--gap)}
.metric{position:relative;justify-content:space-between;text-align:left;min-width:0;gap:14px;container-type:inline-size;box-shadow:var(--shadow)}
.metric[aria-pressed=true]{border-color:color-mix(in srgb,var(--tone) 45%,var(--line));background:linear-gradient(115deg,color-mix(in srgb,var(--tone) 7%,var(--surface)),var(--surface) 85%)}
.metric:hover{border-color:var(--tone)}
.metric small{display:flex;align-items:center;gap:6px;color:var(--sub);font-weight:550;font-size:13px}
.metric small svg{width:16px;height:16px;color:var(--tone);stroke-width:2.2}
.metric strong{display:block;font-size:clamp(18px,8.5cqw,28px);font-weight:650;letter-spacing:-.035em;line-height:1.22;margin-top:6px;overflow-wrap:anywhere}
.metric span{min-width:0}
.metric.wideValue .spark{display:none}
.gauges:has(.wideValue) strong{font-size:clamp(15px,5.5cqw,22px)}
@media(max-width:740px){
  .gauges:has(.wideValue){grid-template-columns:minmax(0,1fr)}
  .gauges:has(.wideValue) .metric span{display:flex;align-items:center;justify-content:space-between;gap:8px}
  .gauges:has(.wideValue) .metric strong{margin:0;text-align:right;max-width:75%}
  .gauges:has(.wideValue) .metric svg.spark{display:none}
}
.spark{width:32%;height:39px;max-width:125px;color:var(--tone);overflow:visible}
.outlook{display:grid;grid-template-columns:minmax(0,1.25fr) minmax(0,1fr);gap:var(--gap)}
.trend,.profile{display:flex;flex-direction:column;container-type:inline-size}
.view-switch,.window{display:flex;align-items:center;gap:8px}
.shape{width:31px;height:31px;background:var(--tint);color:var(--sub)}
.shape svg{width:16px;height:16px}
.window{margin-top:8px;gap:4px}
.window button{height:28px;min-width:28px}
.window button:hover,.category.active,.category:hover,.shape:hover{background:var(--tint);color:var(--strong)}
.window .text{margin-left:auto;font-size:12px}
.history{position:relative;flex:1;min-height:176px;margin:15px 0 0 44px;--labels:48px}
.graph,.months,.gridline,.graph svg,.mark,.mark i{position:absolute}
.graph{inset:0 0 var(--labels);color:var(--tone)}
.graph svg{inset:0;width:100%;height:100%;overflow:visible}
.gridline{left:0;right:0;border-top:1px dashed var(--line)}
.gridline.zero{border-top-style:solid}
.gridline small{position:absolute;right:calc(100% + 6px);top:0;transform:translateY(-50%);font-size:11px;white-space:nowrap}
.months{inset:0;display:grid;grid-template-columns:repeat(6,minmax(0,1fr))}
.months button{position:relative;flex-direction:column;gap:1px;justify-content:flex-end;min-width:0;line-height:18px;font-size:12px;padding:0}
.mark{inset:0 0 var(--labels)}
.inspected .mark:before{content:"";position:absolute;inset:0 50% 0 0;border-right:1px dashed var(--tone);opacity:.45}
.mark .dot{background:var(--surface);border-radius:50%;border:2px solid var(--tone);width:9px;height:9px;transform:translate(-50%,-50%);left:50%}
.inspected .dot{width:12px;height:12px;background:var(--tone);border-color:var(--surface);box-shadow:0 0 0 5px color-mix(in srgb,var(--tone) 17%,transparent)}
.mark .bar{border-radius:5px 5px 0 0;left:27%;width:46%;background:var(--tone);opacity:.46;min-height:1px}
.mark .loss{border-radius:0 0 5px 5px;background:var(--red)}
.inspected .bar,.months button[aria-pressed=true] .bar{opacity:1}
.months b{font-weight:500}
.months button[aria-pressed=true] b{color:var(--strong);font-weight:700}
.months small{font-size:clamp(10px,2.6cqw,12px);max-width:100%;overflow:hidden;white-space:nowrap;text-overflow:ellipsis}
.caption{font-size:12px;line-height:18px;margin-top:14px;padding-top:12px;border-top:1px solid var(--line);color:var(--sub);overflow-wrap:anywhere;gap:4px 12px}
.caption b{color:var(--ink);font-weight:600}
.composition{display:grid;grid-template-columns:39% minmax(0,1fr);align-items:center;gap:5%;flex:1;margin-top:10px}
.wheel{position:relative;display:grid;place-items:center;width:100%;max-width:208px;justify-self:center;aspect-ratio:1}
.wheel svg{width:100%;height:100%;transform:rotate(0)}
.wheel circle{cursor:pointer;transition:stroke-width .16s;pointer-events:visibleStroke}
.wheel span{position:absolute;max-width:58%;pointer-events:none;display:grid;text-align:center}
.wheel b{font-size:clamp(21px,6.5cqw,33px);letter-spacing:-.04em;line-height:1.22}
.wheel small,.category span{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.wheel small{margin-top:4px}
.category{display:grid;width:100%;grid-template-columns:9px minmax(0,1fr) auto minmax(72px,1.38fr);gap:7px;align-items:center;text-align:left;font-size:13px;padding:10px 3px;border-radius:5px}
.category i{width:9px;height:9px;border-radius:50%}
.category b{text-align:right;font-weight:600;overflow-wrap:anywhere}
.pace{display:grid;grid-template-columns:minmax(240px,34%) 1fr;align-items:center;gap:5%;font-size:13px}
.forecast{padding-right:10%;border-right:1px solid var(--line)}
.forecast strong{display:block;font-size:24px;letter-spacing:-.03em;font-weight:650;margin:4px 0}
.budget b{font-size:15px;margin-left:4px}
.forecast,.budget{overflow-wrap:anywhere}
.meter{height:10px;border-radius:8px;background:var(--tint);position:relative;margin:15px 0 10px}
.meter i{background:var(--accent);display:block;height:100%;border-radius:inherit}
.meter em{position:absolute;top:-4px;bottom:-4px;width:3px;border-radius:3px;background:var(--ink);box-shadow:0 0 0 2px var(--surface);transform:translateX(-50%)}
.pill.alert{background:color-mix(in srgb,var(--red) 9%,var(--surface));color:var(--red)}
.pill.caution{background:color-mix(in srgb,var(--amber) 15%,var(--surface));color:var(--ink)}
.pill.caution:before{background:var(--amber)}
@container(max-width:232px){.spark{display:none}}
@container(max-width:390px){
  .composition{grid-template-columns:36% minmax(0,1fr);gap:3%}
  .category{grid-template-columns:7px minmax(0,1fr) auto;gap:4px}
  .category b{grid-column:2/4;font-size:12px;text-align:left}
  .category small{font-size:11px}
  .window{gap:1px}.segments button{padding-inline:7px}
  .history{margin-left:31px;min-height:158px}
  .gridline small{font-size:10px;max-width:36px;overflow:hidden;text-overflow:ellipsis}
  .caption{font-size:11px}
}
@media(max-width:1110px){.outlook{grid-template-columns:minmax(0,1fr) minmax(0,.9fr)}.metric{padding:16px}}
@media(max-width:980px){.outlook{grid-template-columns:minmax(0,1fr)}.composition{flex:none}.wheel{max-width:168px}}
@media(max-width:740px){
  .gauges{gap:0;background:var(--surface);border:1px solid var(--line);border-radius:14px}
  .metric.card,.metric.card[aria-pressed=true]{padding:12px 8px;box-shadow:none;border:0;background:none}
  .metric.card[aria-pressed=true] small{color:var(--strong)}
  .metric span{width:100%;text-align:center}
  .metric small{font-size:12px;justify-content:center;gap:3px}
  .metric small svg{width:13px;height:13px}
  .metric strong{font-size:clamp(13px,4vw,17px);letter-spacing:-.03em}
  .pace{grid-template-columns:1fr;gap:12px}.forecast{border-right:0;padding:0}
  .forecast strong{font-size:21px}
}
@media(max-width:389px){.view-switch{width:100%;justify-content:space-between}.metric.card{padding-inline:4px}}
</style>
