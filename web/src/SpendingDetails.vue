<script setup lang="ts">
import { computed,ref } from 'vue'
import { yuan } from './ledger'
import type { outlook,DetailFilter } from './outlook'
const props=defineProps<{report:ReturnType<typeof outlook>,month:string}>()
const emit=defineEmits<{detail:[filter:DetailFilter]}>()
const first=computed(()=>{const [y,m]=props.month.split('-').map(Number);return (new Date(y,m-1,1).getDay()+6)%7})
const peak=computed(()=>props.report.days.reduce((a,b)=>b.amount>a.amount?b:a))
const byCount=ref(false)
const shops=computed(()=>{
  const sorted=props.report.merchants.slice()
  if(byCount.value)sorted.sort((a,b)=>b.count-a.count)
  return sorted.slice(0,5)
})
const width=(n:bigint,max:bigint)=>Math.max(1,Number(n*1000n/(max||1n))/10)+'%'
const dayStyle=(amount:bigint)=>amount?{'--weight':(12+Number(amount*62n/peak.value.amount))+'%'}:{}
</script>
<template>
  <div class="more">
    <section class="card calendar">
      <div class="between"><h2>消费日历</h2><small class="scale">少<i v-for="n in 5" :key="n" :style="{'--level':(n*18)+'%'}"/>多</small></div>
      <div class="calendar-grid">
        <small v-for="w in '一二三四五六日'" :key="w">{{w}}</small>
        <span v-for="i in first" :key="'empty'+i"/>
        <button v-for="d in report.days" :key="d.day" :disabled="!d.count"
          :aria-label="d.day+' 日消费 '+d.count+' 笔，'+yuan(d.amount)+' 元'"
          :title="d.day+' 日 · '+d.count+' 笔 · ¥ '+yuan(d.amount)"
          :class="{filled:d.count,deep:d.amount>0n&&d.amount*2n>peak.amount,future:report.elapsed&&d.day>report.elapsed}"
          :style="dayStyle(d.amount)" @click="emit('detail',{kind:'day',value:String(d.day)})">
          <b>{{d.day}}</b><span v-if="d.count">{{yuan(d.amount)}}</span>
        </button>
      </div>
      <p v-if="peak.count">{{month}} · {{peak.day}} 日支出最高，{{peak.count}} 笔共 ¥ {{yuan(peak.amount)}}</p>
      <p v-else>本月暂无已确认的支出。</p>
    </section>
    <section class="card shops">
      <div class="between">
        <h2>常去商户</h2>
        <div class="segments"><button v-for="mode in [false,true]" :key="String(mode)" :class="{chosen:byCount===mode}" :aria-pressed="byCount===mode" @click="byCount=mode">{{mode?'按次数':'按金额'}}</button></div>
      </div>
      <button v-for="(shop,i) in shops" :key="shop.name" class="shop" :title="shop.name"
        @click="emit('detail',{kind:'merchant',value:shop.name})">
        <span class="rank">{{i+1}}</span><b>{{shop.name}}</b><small>{{shop.count}} 笔</small><strong>¥ {{yuan(shop.amount)}}</strong>
        <i><em :style="{width:byCount?width(BigInt(shop.count),BigInt(shops[0].count)):width(shop.amount,shops[0].amount)}"/></i>
      </button>
      <p>{{shops.length?'仅统计已确认支出，按当前排序显示前五名。':'本月暂无商户支出。'}}</p>
    </section>
  </div>
  <section v-if="report.changes.length" class="card">
    <div class="between">
      <h2>分类变化</h2>
      <small>较上月{{report.partial?'同期':''}} · 按变化金额取前五类</small>
    </div>
    <div v-for="item in report.changes.slice(0,5)" :key="item.name" class="change">
      <span :title="item.name">{{item.name}}</span>
      <div><i :class="{less:item.delta<0n}" :style="{width:width(item.amount,report.changes[0].amount*2n)}"/></div>
      <b>{{item.delta>0n?'多':'少'}} ¥ {{yuan(item.amount)}}</b>
    </div>
    <p>左侧为减少，右侧为增加。按付款金额比较，退款在净支出中抵扣。</p>
  </section>
</template>
<style scoped>
.more{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:var(--gap)}
.between{flex-wrap:wrap}
.calendar{container-type:inline-size}
.calendar-grid{display:grid;grid-template-columns:repeat(7,minmax(0,1fr));gap:5px;text-align:center;margin-top:16px}
.calendar-grid button{background:var(--tint);border-radius:6px;display:flex;flex-direction:column;gap:0;min-height:40px;font-size:12px}
.calendar-grid button.filled{background:color-mix(in srgb,var(--accent) var(--weight),var(--surface))}
.calendar-grid button.deep{background:var(--strong);color:var(--surface)}
.calendar-grid button.future{background:none}
.calendar-grid button:hover:enabled{outline:2px solid var(--strong)}
.calendar-grid button span{max-width:96%;font-size:11px;overflow:hidden;text-overflow:ellipsis}
p{font-size:12px;margin-top:13px;overflow-wrap:anywhere}
.shops{display:flex;flex-direction:column}
.shop{display:grid;grid-template-columns:20px 1fr auto minmax(80px,30%);gap:6px 10px;align-items:center;text-align:left;padding:9px 3px;flex:1;margin-top:4px}
.shop .rank{grid-row:1/3;color:var(--sub);background:var(--tint);width:24px;height:24px;border-radius:7px;display:grid;place-items:center;font-size:12px;font-weight:600}
.shop:first-of-type .rank{color:var(--strong);background:var(--accentSoft)}
.scale{display:flex;align-items:center;gap:4px}
.scale i{background:color-mix(in srgb,var(--accent) var(--level),var(--surface));width:11px;height:11px;border-radius:3px}
.calendar-grid button.future{opacity:.58}
.shop{grid-template-columns:24px minmax(0,1fr) auto minmax(80px,30%)}
.shop em{opacity:.88}
.shop b,.change span{font-weight:500;white-space:nowrap;text-overflow:ellipsis;overflow:hidden}
.shop:hover{background:var(--tint)}
.shop strong,.change b{text-align:right;font-size:13px;font-weight:600;overflow-wrap:anywhere}
.shop i{grid-column:2/5;background:var(--tint)}
.shop i,.shop em{height:6px;display:block;border-radius:4px}
.shop em{background:var(--blue)}
.change{display:grid;grid-template-columns:minmax(64px,17%) 1fr minmax(104px,18%);gap:10px;align-items:center;margin-top:12px;font-size:13px}
.change div{height:10px;background:var(--tint);border-radius:4px;position:relative}
.change div:after{position:absolute;left:50%;top:-3px;height:16px;content:'';border-left:1px solid var(--muted)}
.change i{height:100%;position:absolute;left:50%;background:var(--amber);border-radius:0 4px 4px 0}
.change i.less{left:auto;right:50%;background:var(--accent);border-radius:4px 0 0 4px}
@container(max-width:420px){.calendar-grid button span{display:none}.calendar-grid button{min-height:34px}}
@media(max-width:1080px){.more{grid-template-columns:minmax(0,1fr)}}
</style>
