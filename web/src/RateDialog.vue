<script setup lang="ts">
import {computed,onMounted,onBeforeUnmount,ref,shallowRef} from 'vue'
import {RefreshCw} from 'lucide-vue-next'
import DialogBox from './DialogBox.vue'
import {time} from './api'

defineEmits<{close:[]}>()
const currencies=[
  ['USD','美元'],['EUR','欧元'],['JPY','日元'],['HKD','港元'],['GBP','英镑'],
  ['KRW','韩元'],['TWD','新台币'],['AUD','澳元'],['CAD','加元'],['SGD','新加坡元']
] as const
type Table={source:string,base:string,asOf:string,fetchedAt:number,stale:boolean,rates:Record<string,Record<string,string>>}
const feed=shallowRef<Table>(),busy=ref(false),failed=ref(false),selected=ref('')
const days=computed(()=>Object.keys(feed.value?.rates??{}).sort())
const quoteDay=computed(()=>{
  if(!feed.value||!selected.value)return ''
  const day=days.value.filter(d=>d<=selected.value).at(-1)
  return day&&Date.parse(selected.value)-Date.parse(day)<=3*86400000?day:''
})
const controller=new AbortController()
async function load(){
  if(busy.value)return
  busy.value=true;failed.value=false
  try{
    const res=await fetch('/v1/rates',{credentials:'omit',cache:'no-store',redirect:'error',signal:controller.signal})
    if(!res.ok)throw Error()
    const data:Table=await res.json()
    if(data.source!=='Frankfurter'||data.base!=='CNY'||!Number.isSafeInteger(data.fetchedAt)||!data.rates[data.asOf]||
      !Object.entries(data.rates).every(([day,basket])=>/^\d{4}-\d{2}-\d{2}$/.test(day)&&
        currencies.every(([code])=>typeof basket[code]==='string'&&/^(?:0|[1-9]\d{0,3})(?:\.\d{1,12})?$/.test(basket[code])&&/[1-9]/.test(basket[code]))))throw Error()
    const latest=!selected.value||selected.value===feed.value?.asOf
    feed.value=data
    if(latest)selected.value=data.asOf
  }catch{
    if(!controller.signal.aborted)failed.value=true
  }finally{busy.value=false}
}
onMounted(load)
onBeforeUnmount(()=>controller.abort())
</script>

<template>
  <DialogBox title="外币参考汇率" @close="$emit('close')">
    <div class="quote-top">
      <label>报价日期<input type="date" aria-label="报价日期" :min="days[0]" :max="feed?.asOf" v-model="selected" :disabled="!feed"></label>
      <button class="secondary" :disabled="busy" @click="load"><RefreshCw :class="{spin:busy}"/>更新</button>
    </div>
    <small v-if="busy" role="status">正在获取报价…</small>
    <small v-else-if="failed||feed?.stale" role="alert">{{feed?'暂时无法更新，以下是缓存报价。':'暂时无法获取报价，请稍后重试。'}}</small>
    <template v-if="feed">
      <small v-if="!quoteDay">当前日期没有可用的参考价。</small>
      <template v-else>
        <small v-if="selected!==quoteDay">当天无报价，使用 {{quoteDay}} 的参考价。</small>
        <div class="quote-list">
          <div class="rates-heading"><span>1 单位外币</span><span>折合人民币（元）</span></div>
          <div v-for="[code,label] in currencies" :key="code">
            <span><b>{{code}}</b>{{label}}</span>
            <span class="rate-value">{{feed.rates[quoteDay][code]}}</span>
          </div>
        </div>
      </template>
      <small>Frankfurter · {{time(feed.fetchedAt)}} 获取<br>优先采用银行实际扣款金额。查看参考价不会修改账本。</small>
    </template>
  </DialogBox>
</template>

<style scoped>
.quote-top{display:flex;align-items:end;gap:12px}
.quote-top label{flex:1;min-width:0}
.quote-top input{min-height:38px;max-width:100%;font-family:inherit}
.quote-list>div{display:flex;justify-content:space-between;align-items:center;gap:9px;color:var(--sub);min-height:35px;font-size:13px}
.quote-list>div+div{border-top:1px solid var(--line)}
.quote-list .rates-heading{font-size:12px;color:var(--muted);min-height:30px}
.quote-list b{color:var(--ink);display:inline-block;width:47px}
.rate-value{color:var(--ink);font-variant-numeric:tabular-nums}
@media(max-width:430px){.quote-list>div{font-size:12px}.quote-list b{width:34px}}
</style>
