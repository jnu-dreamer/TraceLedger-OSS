<script setup lang="ts">
import {computed} from 'vue'
import {Cpu,MemoryStick,HardDrive,ChevronRight,Clock3,Activity} from 'lucide-vue-next'
import {duration,size,type Metrics} from './api'
import {resourcePercent} from './console'

const props=defineProps<{m:Metrics}>()
defineEmits<{details:[]}>()

/** 只展示当前采样。无读数与实测零值分别呈现。 */
const resources=computed(()=>{
  const m=props.m
  return [
    {name:'CPU',title:'CPU 使用率',icon:Cpu,value:resourcePercent(m.cpu,100),tone:'teal',
      detail:(m.cores?m.cores+' 核':'')+(m.arch?' · '+m.arch:'')},
    {name:'内存',title:'内存占用',icon:MemoryStick,value:resourcePercent(m.memUsed,m.memTotal),tone:'blue',
      detail:capacity(m.memUsed,m.memTotal)},
    {name:'磁盘',title:'磁盘占用',icon:HardDrive,value:resourcePercent(m.diskUsed,m.diskTotal),tone:'violet',
      detail:capacity(m.diskUsed,m.diskTotal)}
  ]
})
function capacity(used:number|null,total:number|null) {
  if(used==null||!total)return '等待采样'
  const [n,unit]=size(used).split(' '),[limit,base]=size(total).split(' ')
  return (unit===base?n:n+' '+unit)+' / '+limit+' '+base
}
</script>
<template>
  <section class="card resources" aria-label="主机资源">
    <div class="between"><h2>主机资源</h2><button class="text" @click="$emit('details')">系统信息<ChevronRight/></button></div>
    <div class="dials">
      <div class="dial" v-for="r in resources" :key="r.name" :class="[r.tone,{warn:r.value!==null&&r.value>=85}]">
        <span class="meter-name"><component :is="r.icon" aria-hidden="true"/>{{r.name}}</span>
        <div class="reading" :role="r.value==null?'img':'meter'" :aria-label="r.title+(r.value===null?'，等待采样':'')"
          :aria-valuemin="r.value===null?undefined:0" :aria-valuemax="r.value===null?undefined:100"
          :aria-valuenow="r.value===null?undefined:+r.value.toFixed(1)" :aria-valuetext="r.value===null?undefined:r.value.toFixed(1)+'%'">
          <svg viewBox="0 0 100 100" aria-hidden="true">
            <circle cx="50" cy="50" r="48" pathLength="120" class="ticks" stroke-dasharray="1 2"/>
            <circle cx="50" cy="50" r="40" class="rail"/>
            <circle v-if="r.value!==null&&r.value>0" cx="50" cy="50" r="40" class="fill"
              pathLength="100" stroke-dasharray="100" :stroke-dashoffset="100-r.value" transform="rotate(-90 50 50)"/>
          </svg>
          <strong v-if="r.value!==null">{{r.value.toFixed(1)}}<span>%</span></strong>
          <strong v-else>—</strong>
        </div>
        <small>{{r.detail}}</small>
      </div>
    </div>
    <div class="uptime">
      <div><Clock3/>主机运行<b>{{duration(m.uptime)}}</b></div>
      <div><Activity/>服务运行<b>{{duration(m.age)}}</b></div>
    </div>
  </section>
</template>
<style scoped>
.resources{display:flex;flex-direction:column;container-type:inline-size;min-width:0}
.dials{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));align-items:center;gap:clamp(4px,2cqi,16px);flex:1;padding:19px 0 16px}
.dial{display:flex;flex-direction:column;align-items:center;gap:10px;text-align:center}
.dial.warn{--tone:var(--amber)}
.meter-name,.uptime>div{display:flex;align-items:center;gap:6px;color:var(--sub);font-size:13px}
.meter-name{font-weight:550;line-height:20px}
.meter-name svg,.uptime svg{height:15px;width:15px;color:var(--muted)}
.reading{display:grid;place-items:center;width:min(98%,110px);aspect-ratio:1;container-type:inline-size}
.reading>*{grid-area:1/1}
.reading svg{width:100%;height:100%;fill:none;stroke-width:7}
.ticks{stroke:var(--muted);opacity:.42;stroke-width:2.8}
@container(max-width:86px){.ticks{display:none}}
.rail{stroke:color-mix(in srgb,var(--tone) 12%,var(--surface))}
.fill{stroke:var(--tone);stroke-linecap:round;transition:stroke-dashoffset .22s ease-out,stroke .2s}
.reading strong{font-size:18cqi;line-height:1;letter-spacing:-.035em;font-weight:650}
.reading strong span{margin-left:1px;font-size:.63em;font-weight:550}
.dial small{display:block;line-height:1.45;overflow-wrap:anywhere;max-width:100%}
.uptime{border-top:1px solid var(--line);padding-top:12px;display:grid;gap:6px}
.uptime b{font-size:13px;font-weight:550;color:var(--ink);margin-left:auto}
@container(max-width:405px){
  .dial small{font-size:11px;height:2.9em;max-width:100%;text-wrap:balance}
  .dial{gap:8px}
  .dials{padding-bottom:11px}
}
@container(max-width:305px){
  .meter-name{gap:4px;font-size:12px}
  .meter-name svg{width:14px}
  .dials{padding-top:14px}
}
</style>
