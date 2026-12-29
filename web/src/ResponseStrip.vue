<script setup lang="ts">
import {computed,ref,watch} from 'vue'
import {timelineFor} from './console'
import {time,type Metrics} from './api'

const props=defineProps<{m:Metrics}>()
const index=ref<number|null>(null)
const rows=computed(()=>timelineFor(props.m).slice(-30))
const first=computed(()=>30-rows.value.length)
const summary=computed(()=>index.value===null?props.m.api:rows.value[index.value-first.value]??props.m.api)
const group=computed(()=>index.value===null?null:rows.value[index.value-first.value])
const response=computed(()=>{
  const {requests,clientErrors,serverErrors}=summary.value
  return [
    {title:'正常响应',code:'< 400',value:requests-clientErrors-serverErrors},
    {title:'请求错误',code:'4xx',value:clientErrors},
    {title:'服务错误',code:'5xx',value:serverErrors}
  ]
})
const period=computed(()=>group.value?
  time(group.value.ts-10).slice(-8)+' – '+time(group.value.ts).slice(-8):
  props.m.apiTruncated?'最近 1,024 次':'近 5 分钟')
watch(first,()=>{index.value=null})
function point(e:MouseEvent){
  const box=(e.currentTarget as HTMLElement).getBoundingClientRect()
  const column=Math.floor((e.clientX-box.left)*30/box.width)
  index.value=column>=first.value&&column<30?column:null
}
function move(step:number){
  if(rows.value.length)index.value=Math.max(first.value,Math.min(29,(index.value??29)+step))
}
</script>
<template>
  <section class="card responses">
    <div class="between"><h2>响应分布</h2><small :class="{inspecting:group}">{{period}}</small></div>
    <div class="response-kpi">
      <div><small>请求数</small><strong>{{summary.requests}}</strong></div>
      <div><small>响应耗时 P95</small><strong>{{summary.p95Ms??'—'}}<small v-if="summary.p95Ms!=null"> ms</small></strong></div>
    </div>
    <div class="strip" :tabindex="rows.length?0:-1" :role="rows.length?'slider':undefined"
      aria-label="按十秒查看响应，左右键移动，Esc 返回汇总" title="每格 10 秒，移动或轻触查看详情"
      :aria-valuemin="first+1" aria-valuemax="30" :aria-valuenow="(index??29)+1"
      :aria-valuetext="period+'，'+summary.requests+' 次请求，'+summary.serverErrors+' 次服务错误'"
      @pointermove="point" @pointerdown="point" @click="point" @pointerleave="$event.pointerType==='mouse'&&(index=null)"
      @blur="index=null" @keydown.left.prevent="move(-1)" @keydown.right.prevent="move(1)"
      @keydown.home.prevent="index=first" @keydown.end.prevent="index=29" @keydown.esc="index=null">
      <i v-for="i in first" :key="'empty'+i" class="missing"/>
      <i v-for="(row,i) in rows" :key="i" :class="[
        row.serverErrors?'server':row.clientErrors?'client':row.requests?'ok':'',
        {selected:index===first+i,faded:index!==null&&index!==first+i}]"/>
    </div>
    <div class="legend">
      <div v-for="r in response" :key="r.code"><i/>{{r.title}}<small>{{r.code}}</small><b>{{r.value}}</b></div>
    </div>
  </section>
</template>
<style scoped>
.responses{display:flex;flex-direction:column}
.response-kpi{display:grid;grid-template-columns:1fr 1fr;gap:12px;margin:12px 0 9px}
.response-kpi strong{display:block;font-size:24px;font-weight:620;line-height:1.4}
.strip{display:flex;height:35px;align-items:center;cursor:crosshair;touch-action:pan-y}
.strip i{height:24px;flex:1;min-width:0;border:1.5px solid var(--surface);border-radius:4px;background:var(--line);transition:opacity .12s,transform .12s}
.strip .selected{transform:scaleY(1.25)}
.strip .faded{opacity:.55}
.strip .missing{background:var(--tint)}
.strip:focus-visible{outline:2px solid var(--accent);outline-offset:3px;border-radius:5px}
.inspecting{color:var(--strong);font-variant-numeric:tabular-nums}
.strip .ok,.legend div:first-child i{background:var(--accent)}
.strip .client,.legend div:nth-child(2) i{background:var(--blue)}
.strip .server,.legend div:nth-child(3) i{background:var(--amber)}
.legend{margin-top:10px;display:grid;gap:7px;flex:1}
.legend>div{display:flex;align-items:center;gap:7px;font-size:13px;color:var(--sub)}
.legend b{margin-left:auto;color:var(--ink);font-weight:600}
.legend i{width:8px;height:8px;border-radius:3px}
</style>
