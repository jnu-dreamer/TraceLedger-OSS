<script setup lang="ts">
import {computed,reactive,ref} from 'vue'
import {Search,SlidersHorizontal} from 'lucide-vue-next'
import DialogBox from './DialogBox.vue'
import DataTable,{type Row} from './DataTable.vue'
import {time} from './api'
import {type Entry,summary,yuan} from './ledger'
import {defaultFilters,filterBills} from './filters'
import {rideView} from './ride'
const props=defineProps<{rows:Entry[],all:Entry[],month:string,drilled:boolean,editable:boolean,busy:boolean}>()
const emit=defineEmits<{edit:[row:Row]}>()
const hideRides=defineModel<boolean>('hideRides',{required:true})
const filters=reactive({...defaultFilters})
const global=ref(false),expanded=ref(false)
const types:Record<string,string>={EXPENSE:'支出',INCOME:'收入',REFUND:'退款',TRANSFER:'转账'}
const cutoffLabel=computed(()=>props.editable?'晚于统计截止时间':'晚于备份导出时间')
const cutoffHint=computed(()=>props.editable
  ?'晚于本次统计截止时间的交易暂不计入收支。到达交易时间后，请点击“刷新最新”更新统计。'
  :'备份按导出时间统计，晚于导出时间的交易只显示在明细中，不计入收支。')
const source=computed(()=>global.value&&!props.drilled?props.all:props.rows)
const categories=computed(()=>[...new Set(source.value.map(t=>t.category))].sort((a,b)=>a.localeCompare(b,'zh-CN')))
const result=computed(()=>{
  const {items,error}=filterBills(source.value,filters)
  return {...rideView(items,hideRides.value),error}
})
const breakdown=computed(()=>summary(result.value.items))
const advanced=computed(()=>[filters.category,filters.status,filters.low,filters.high,filters.from,filters.to,hideRides.value].filter(Boolean).length)
const active=computed(()=>global.value||filters.kind||filters.query||advanced.value)
const index=computed(()=>new Map(result.value.items.map(t=>[t.id,t])))
const selected=ref('')
const bill=computed(()=>index.value.get(selected.value))
const linked=computed(()=>bill.value?.linked?props.all.find(t=>t.id===bill.value?.linked):undefined)
function name(t:Entry){
  return t.merchant.trim()||t.note?.trim()||(t.kind==='TRANSFER'?'账户转账':t.category)
}
function caption(t:Entry){
  const memo=t.merchant.trim()?t.note?.trim():''
  return [t.account,memo||t.tags||t.channels?.join('、')].filter(Boolean).join(' · ')
}
const bills=computed(()=>result.value.items.map(t=>({
  key:t.id,action:'详情',extra:props.editable&&!props.busy?'编辑':undefined,cells:[time(+t.date/1000),name(t),t.category,
    types[t.kind]+(t.confirmed?'':' · 待确认')+(t.afterCutoff?' · '+cutoffLabel.value:''),'¥ '+yuan(t.amount)]
})))
function open(row:Row,edit:boolean){
  if(edit&&props.editable){selected.value='';emit('edit',row)}
  else selected.value=row.key
}
function editSelected(){
  const row=bills.value.find(r=>r.key===selected.value)
  if(row)open(row,true)
}
function reset(){
  Object.assign(filters,defaultFilters)
  global.value=false
  hideRides.value=false
}
function scopeChanged(){
  filters.category=filters.from=filters.to=''
}
</script>
<template>
  <DataTable class="bills" open-rows :class="{editable}" :rows="bills" external :reset-key="JSON.stringify([filters,global,hideRides])"
    :columns="['交易时间','商户与摘要','分类','类型','金额']" :empty="result.error||(result.hidden?'匹配的交易均已隐藏':'没有匹配的交易，试试清除筛选')"
    @act="open">
    <template #cell="{row,column,value}">
      <template v-if="column===1">
        <strong class="merchant">{{value}}</strong>
        <small v-if="index.get(row.key)" class="caption">{{caption(index.get(row.key)!)}}</small>
      </template>
      <span v-else>{{value}}</span>
    </template>
    <div class="bill-tools">
      <label class="search"><Search/><input type="search" v-model="filters.query" placeholder="商户、备注、账户等" aria-label="搜索商户或分类" title="可搜索商户、分类、账户、备注、标签和来源"></label>
      <select v-if="!drilled" aria-label="明细范围" v-model="global" @change="scopeChanged">
        <option :value="false">{{month||'所选月份'}}</option><option :value="true">全部月份</option>
      </select>
      <small v-if="drilled">仅已确认支出</small>
      <select v-else v-model="filters.kind" aria-label="交易类型">
        <option value="">全部类型</option><option v-for="(v,k) in types" :key="k" :value="k">{{v}}</option>
      </select>
      <select v-model="filters.sort" aria-label="交易排序">
        <option value="newest">最新优先</option><option value="oldest">最早优先</option>
        <option value="desc">金额降序</option><option value="asc">金额升序</option>
      </select>
      <button class="secondary" :aria-expanded="expanded" @click="expanded=!expanded">
        <SlidersHorizontal/>{{expanded?'收起':'筛选'}}{{advanced?' · '+advanced:''}}
      </button>
      <button class="text" :disabled="!active&&filters.sort==='newest'" @click="reset">重置</button>
    </div>
    <div v-show="expanded" class="extra">
      <label>分类<select v-model="filters.category" aria-label="分类筛选">
        <option value="">全部分类</option><option v-for="name in categories" :key="name" :value="name">{{name}}</option>
      </select></label>
      <label v-if="!drilled">确认状态<select v-model="filters.status" aria-label="确认状态">
        <option value="">不限状态</option><option value="confirmed">已确认</option><option value="pending">待确认</option>
      </select></label>
      <label>最低金额（元）<input v-model="filters.low" inputmode="decimal" placeholder="不限"></label>
      <label>最高金额（元）<input v-model="filters.high" inputmode="decimal" placeholder="不限"></label>
      <label>开始日期<input v-model="filters.from" type="date"></label>
      <label>结束日期<input v-model="filters.to" type="date"></label>
      <label class="ride-option"><input v-model="hideRides" type="checkbox">隐藏零元骑行</label>
    </div>
    <div v-if="hideRides" class="subtotal" role="status">
      <span>已隐藏 {{result.hidden}} 笔零元骑行</span>
      <button class="text" @click="hideRides=false">恢复显示</button>
    </div>
    <small v-if="result.items.some(row=>row.afterCutoff)">{{cutoffHint}}</small>
    <div v-if="!result.error&&(active||drilled)" class="subtotal" role="status">
      <b>匹配 {{result.items.length}} 笔</b><span>净支出 ¥ {{yuan(breakdown.spend)}}</span>
      <span>收入 ¥ {{yuan(breakdown.income)}}</span><small>只统计已确认收支<template v-if="!hideRides"> · 不改变上方月报</template></small>
    </div>
  </DataTable>
  <DialogBox v-if="bill" title="账单详情" @close="selected=''">
    <div class="bill-head">
      <b>¥ {{yuan(bill.amount)}}</b>
      <div>{{bill.merchant.trim()||bill.category}} · {{types[bill.kind]}}</div>
    </div>
    <p v-if="bill.afterCutoff">{{cutoffHint}}</p>
    <dl class="bill-info">
      <dt>交易时间</dt><dd>{{time(+bill.date/1000)}}</dd>
      <dt>分类</dt><dd>{{bill.category}}</dd>
      <dt>{{bill.kind==='TRANSFER'?'转出账户':'账户'}}</dt><dd>{{bill.account||'未记录'}}</dd>
      <template v-if="bill.kind==='TRANSFER'"><dt>转入账户</dt><dd>{{bill.target||'未记录'}}</dd></template>
      <dt>来源</dt><dd>{{bill.channels?.join('、')||'未记录'}}</dd>
      <dt>确认状态</dt><dd>{{bill.confirmed?'已确认':'待确认'}}</dd>
      <template v-if="bill.affectsBalance!==undefined">
        <dt>余额变动</dt><dd>{{bill.affectsBalance&&(bill.kind!=='TRANSFER'||bill.target)?'计入余额':'仅记流水'}}</dd>
      </template>
      <template v-if="linked"><dt>关联交易</dt><dd>{{name(linked)}} · ¥ {{yuan(linked.amount)}}</dd></template>
      <dt>标签</dt><dd>{{bill.tags?.split(',').filter(Boolean).join('、')||'无'}}</dd>
      <dt>备注</dt><dd>{{bill.note?.trim()||'无'}}</dd>
    </dl>
    <button v-if="editable" class="primary edit-bill" :disabled="busy" @click="editSelected">编辑这笔账单</button>
    <small v-else>当前查看的是只读备份</small>
  </DialogBox>
</template>
<style scoped>
.merchant,.caption{display:block;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.merchant{font-weight:580}.caption:not(:empty){margin-top:4px;color:var(--sub)}
.bill-head{padding:15px 0 18px;border-bottom:1px solid var(--line);overflow-wrap:anywhere}
.bill-head b{font-size:27px;font-variant-numeric:tabular-nums}
.bill-head div{margin-top:5px;color:var(--sub)}
.bill-info{display:grid;grid-template-columns:auto minmax(0,1fr);gap:13px 16px;font-size:14px;margin:18px 0}
.bill-info dt{color:var(--sub)}.bill-info dd{margin:0;overflow-wrap:anywhere;white-space:pre-wrap;text-align:right}
.edit-bill{width:100%}
.bill-tools,.subtotal{width:100%;display:flex;align-items:center;gap:10px;flex-wrap:wrap}
.bill-tools select,.extra select,.extra input{font-size:13px;min-height:38px}
.bill-tools .search{max-width:none;min-width:172px}
.extra{padding:12px;display:grid;width:100%;grid-template-columns:repeat(auto-fit,minmax(134px,1fr));gap:12px;background:var(--tint);border-radius:10px}
.extra label{min-width:0;color:var(--sub)}
.extra select,.extra input{padding-inline:7px;color:var(--ink);max-width:100%}
.extra .ride-option{grid-column:1/-1;display:flex;align-items:center;gap:8px;min-height:38px;cursor:pointer;color:var(--ink)}
.ride-option input[type=checkbox]{width:16px;height:16px;min-height:0;padding:0;margin:0;accent-color:var(--accent);cursor:pointer}
.subtotal{font-size:13px;gap:5px 18px;color:var(--sub);overflow-wrap:anywhere}
.subtotal b{color:var(--strong)}
@media(max-width:680px){
  .bill-tools,.extra{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:8px}
  .bill-tools .search{grid-column:1/-1}
  .bill-tools select,.extra input,.extra select{width:100%;min-width:0;font-size:13px}
  .bill-tools .text{min-height:32px}
}
</style>
