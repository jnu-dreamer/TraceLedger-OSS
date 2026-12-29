<script setup lang="ts">
import {computed,ref,useId,watch} from 'vue'
import {Search,SearchX,RotateCcw,ChevronLeft,ChevronRight,Inbox,ArrowUpDown,ArrowUp,ArrowDown} from 'lucide-vue-next'
import {orderRows} from './console'

export type Row={cells:string[],key:string,action?:string,extra?:string,refId?:string,sortKeys?:(string|number)[]}
const props=defineProps<{
  columns:string[],rows:Row[],hint?:string,empty?:string,external?:boolean,resetKey?:string,
  actionDisabled?:boolean,openRows?:boolean,managed?:boolean,
  listName?:string,filterActive?:boolean,numeric?:number[]
}>()
const emit=defineEmits<{act:[row:Row,extra:boolean],reset:[]}>()
// 样稿也使用 managed。只有控制台列表提供名称和筛选上下文。
const adminList=computed(()=>props.managed&&!!props.listName)
const search=ref<HTMLInputElement>()
const tableId=useId()
function selectRow(event:MouseEvent,row:Row){
  if(!props.openRows||props.actionDisabled||(event.target as Element).closest('button')||window.getSelection()?.toString())return
  emit('act',row,false)
}
const query=ref(''),index=ref(1)
const sortColumn=ref(-1),descending=ref(false),pageSize=ref(10)
const filtered=computed(()=>!!query.value.trim()||props.filterActive)
function resetFilters(){
  query.value=''
  index.value=1
  emit('reset')
  search.value?.focus()
}
function sortHint(i:number){
  if(sortColumn.value!==i)return '按'+props.columns[i]+'升序排列'
  return descending.value?'当前降序，点击恢复默认顺序':'当前升序，点击切换为降序'
}
const results=computed(()=>{
  const term=query.value.trim().toLowerCase()
  const rows=props.external||!term?props.rows:props.rows.filter(row=>row.cells.join(' ').toLowerCase().includes(term))
  return orderRows(rows,sortColumn.value,descending.value)
})
function changeOrder(column:number){
  if(sortColumn.value===column&&descending.value){sortColumn.value=-1;descending.value=false}
  else if(sortColumn.value===column)descending.value=true
  else{sortColumn.value=column;descending.value=false}
  index.value=1
}
const pages=computed(()=>Math.max(1,Math.ceil(results.value.length/pageSize.value)))
const visible=computed(()=>results.value.slice((index.value-1)*pageSize.value,index.value*pageSize.value))
const actions=computed(()=>props.rows.some(r=>r.action||r.extra))
watch([query,pageSize,()=>props.resetKey],()=>index.value=1)
watch(pages,n=>index.value=Math.min(index.value,n))
watch(()=>props.columns.length,n=>{
  if(sortColumn.value>=n)changeOrder(-1)
})
</script>
<template>
  <section class="card table" :class="{managed,'admin-list':adminList}">
    <div class="tools">
      <label v-if="!external" class="search"><Search aria-hidden="true"/><input ref="search" v-model="query" type="search" :placeholder="hint||'搜索记录'" :aria-label="hint||'搜索记录'"></label>
      <slot/>
      <select v-if="managed" class="mobile-order" aria-label="管理列表排序" v-model.number="sortColumn" @change="descending=false;index=1">
        <option :value="-1">默认排序</option>
        <option v-for="(h,i) in columns" :key="h" :value="i">{{h}}</option>
      </select>
      <button v-if="managed&&sortColumn!==-1" class="mobile-order secondary" @click="descending=!descending;index=1">
        <template v-if="adminList"><ArrowDown v-if="descending" aria-hidden="true"/><ArrowUp v-else aria-hidden="true"/></template>{{descending?'降序':'升序'}}
      </button>
      <div v-if="adminList" class="matches" :class="{inactive:!filtered}">
        <span aria-live="polite" aria-atomic="true">{{filtered?'匹配 '+results.length+' 项':''}}</span>
        <button v-if="filtered" class="text" type="button" @click="resetFilters"><RotateCcw aria-hidden="true"/>重置筛选</button>
      </div>
    </div>
    <div class="scroll">
      <table :aria-label="adminList?listName:undefined">
        <thead><tr>
          <th v-for="(h,i) in columns" :key="h" :class="{numeric:numeric?.includes(i)}" :scope="adminList?'col':undefined" :aria-sort="sortColumn!==i?undefined:descending?'descending':'ascending'">
            <button v-if="managed" class="sort-header" :aria-label="'按'+h+'排序'" :title="adminList?sortHint(i):undefined" @click="changeOrder(i)">
              {{h}}<ArrowUpDown v-if="sortColumn!==i" aria-hidden="true"/><ArrowDown v-else-if="descending" aria-hidden="true"/><ArrowUp v-else aria-hidden="true"/>
            </button>
            <template v-else>{{h}}</template>
          </th>
          <th v-if="actions" :scope="adminList?'col':undefined">操作</th>
        </tr></thead>
        <tbody>
          <tr v-for="(r,pos) in visible" :key="r.key" @click="selectRow($event,r)">
            <td v-for="(v,i) in r.cells" :key="i" :data-caption="columns[i]" :title="v"
              :class="{numeric:numeric?.includes(i)}" :id="adminList&&actions&&i===0?tableId+'-'+pos:undefined">
              <slot name="cell" :row="r" :column="i" :value="v">
                <span :class="{'pill': ['已暂停','正常','有效','本机'].includes(v),muted:v==='已暂停'}">{{v}}</span>
              </slot>
            </td>
            <td v-if="actions" class="row-actions">
              <!-- 刷新使暂停与恢复互换时，不能沿用已按下的按钮。 -->
              <button v-if="r.action" :key="r.action" :disabled="actionDisabled" class="text" :aria-describedby="adminList?tableId+'-'+pos:undefined" @click="$emit('act',r,false)">{{r.action}}</button>
              <button v-if="r.extra" :disabled="actionDisabled" class="text" :aria-describedby="adminList?tableId+'-'+pos:undefined" @click="$emit('act',r,true)">{{r.extra}}</button>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
    <div v-if="adminList&&!results.length" class="empty">
      <SearchX v-if="filtered" aria-hidden="true"/><Inbox v-else aria-hidden="true"/>
      <strong>{{filtered?'未找到匹配项':empty||'暂无记录'}}</strong>
      <small v-if="filtered">请调整搜索词或重置筛选。</small>
    </div>
    <div v-else-if="!results.length" class="empty"><Inbox/>{{query?'未找到匹配项':(empty||'暂无记录')}}</div>
    <footer v-if="!adminList||results.length" class="pages">
      <span v-if="adminList" aria-live="polite">{{(index-1)*pageSize+1}}–{{Math.min(index*pageSize,results.length)}} 项，共 {{results.length}} 项</span>
      <template v-else>共 {{results.length}} 项</template>
      <div v-if="!adminList||results.length>10">
        <select v-if="managed&&results.length>10" aria-label="每页条数" v-model.number="pageSize">
          <option v-for="n in [10,20,50]" :key="n" :value="n">{{n}} 条 / 页</option>
        </select>
        <button aria-label="上一页" :disabled="index===1" @click="index--"><ChevronLeft/></button>
        {{index}} / {{pages}}<button aria-label="下一页" :disabled="index===pages" @click="index++"><ChevronRight/></button></div>
    </footer>
  </section>
</template>
<style scoped>
/* 侧栏收展、分屏和滚动条都会改变实际可用宽度。以表格容器作为切换依据。 */
.managed{container-type:inline-size}
.mobile-order{display:none}
.sort-header{color:inherit;justify-content:flex-start;padding:4px 0;gap:5px;font-weight:inherit}
.sort-header svg{width:13px;height:13px;color:var(--muted)}
.sort-header:hover,th[aria-sort] .sort-header,th[aria-sort] .sort-header svg{color:var(--strong)}
.managed .tools{justify-content:flex-start;gap:10px}
.managed .tools select,.managed .pages select{min-height:34px;color:var(--sub);font-size:13px}
.managed th{padding-block:8px}
.managed td{height:56px}
.managed td:first-child{font-weight:550;white-space:normal;overflow-wrap:anywhere}
.managed th,.managed td{padding-inline:17px}
.managed .row-actions,.managed th:last-child:not([aria-sort]):not(:has(button)){text-align:right}
.managed .row-actions{position:sticky;right:0;background:var(--surface)}
.managed tr:hover .row-actions{background:var(--tint)}
.managed .row-actions .text+.text{margin-left:13px}
@container(max-width:893px){
  .managed td,.managed th{padding-inline:12px}
}
@container(max-width:724px){
  .managed .tools{padding:13px}
  .managed .tools .search{flex:1 1 100%;max-width:none}
  .managed .mobile-order{display:flex}
  .managed select{max-width:100%}
  .managed thead{display:none}
  .managed table,.managed tbody{display:block}
  .managed tr{display:grid;grid-template-columns:1fr;padding:13px 16px;gap:8px;border-block-start:1px solid var(--line)}
  .managed td{max-width:none;white-space:normal;overflow-wrap:anywhere;display:flex;gap:12px;padding:0;height:auto;justify-content:space-between;text-align:right;align-items:baseline;border:none}
  .managed td:not(.row-actions)::before{content:attr(data-caption);font-size:12px;flex:none;color:var(--muted);font-weight:400}
  .managed td.row-actions{justify-content:flex-end;position:static;align-items:center}
  .managed .row-actions .text+.text{margin-left:5px}
  .managed .pages{border-top:1px solid var(--line);font-size:12px}
  .managed .pages div{gap:7px;flex-wrap:wrap}
}

.admin-list{--inset:clamp(14px,1.5vw,22px)}
.admin-list .tools,.admin-list .pages{padding:15px var(--inset)}
.admin-list .tools{gap:12px}
.admin-list .tools .search{max-width:330px}
.admin-list .tools :deep(select){min-height:38px;color:var(--sub);font-size:13px}
.matches{margin-left:auto;display:flex;align-items:center;gap:14px;color:var(--sub);font-size:13px}
.matches.inactive{position:absolute;width:0;overflow:hidden}
.matches .text{gap:5px}
.matches svg,.admin-list .mobile-order svg{width:14px;height:14px}
.admin-list .scroll{scrollbar-width:none}
.admin-list th,.admin-list td{max-width:none;padding:9px clamp(8px,1.2cqi,18px)}
.admin-list th:first-child,.admin-list td:first-child{padding-left:var(--inset)}
.admin-list th:last-child,.admin-list td:last-child{padding-right:var(--inset)}
.admin-list th{padding-block:6px;border-top:1px solid var(--line)}
.admin-list .sort-header{min-height:32px;gap:6px}
.admin-list .sort-header svg{width:14px;height:14px}
.admin-list th[aria-sort]{box-shadow:inset 0 -2px var(--accent)}
.admin-list th[aria-sort] .sort-header{font-weight:650}
.admin-list .numeric{text-align:right;font-variant-numeric:tabular-nums}
.admin-list td{white-space:normal;overflow-wrap:anywhere;height:58px;line-height:1.55}
.admin-list td.numeric,.admin-list td.row-actions{white-space:nowrap}
.admin-list td.row-actions{position:static;width:1%;padding-left:clamp(10px,3cqi,42px)}
.admin-list .row-actions .text{min-height:34px}
.admin-list .row-actions .text:has(+button){color:var(--sub)}
.admin-list .row-actions .text+.text{margin-left:18px}
.admin-list tr:focus-within td{background:var(--tint)}
.admin-list .pages{color:var(--sub)}
.admin-list .pages div{gap:12px}
.admin-list .pages button:enabled:hover{color:var(--strong);background:var(--tint)}
.admin-list .empty{padding:32px 16px;text-align:center;gap:6px}
.admin-list .empty strong{font-size:14px;color:var(--ink);font-weight:600}
.admin-list .empty svg{margin-bottom:6px;stroke-width:1.75}
@container(max-width:724px){
  .admin-list .tools{gap:9px}
  .admin-list .tools .search{max-width:none}
  .admin-list .tools :deep(select){flex:1;min-width:0;padding-inline:8px}
  .admin-list .mobile-order.secondary{padding-inline:10px;gap:4px}
  .admin-list .matches{flex-basis:100%;justify-content:space-between}
  .admin-list tr{grid-template-columns:minmax(0,1fr);padding:15px var(--inset);gap:9px}
  .admin-list tr:is(:hover,:focus-within){background:var(--tint)}
  .admin-list tr td,.admin-list tr td:first-child,.admin-list tr td:last-child{
    padding:0;height:auto;min-width:0;overflow:visible;align-items:center
  }
  .admin-list tr td:first-child{justify-content:flex-start;text-align:left;font-size:14px;margin-bottom:2px}
  .admin-list tr td:first-child::before{content:none}
  .admin-list td:not(.row-actions)::before{color:var(--sub)}
  .admin-list td.row-actions{width:auto;gap:0}
  .admin-list .pages{gap:10px}
  .admin-list .pages div{gap:9px;margin-left:auto}
}
@container(max-width:319px){
  .admin-list .tools :deep(select:not(.mobile-order)){flex-basis:100%}
}
</style>
