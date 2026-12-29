<script setup lang="ts">
import {computed,ref,watch,nextTick,onMounted,onBeforeUnmount,type Component} from 'vue'
import {Search,CornerDownLeft,Check,X} from 'lucide-vue-next'

const props=defineProps<{items:ReadonlyArray<readonly [string,Component]>,page:string}>()
const emit=defineEmits<{open:[value:string]}>()
const box=ref<HTMLDialogElement>(),field=ref<HTMLInputElement>(),query=ref(''),selected=ref(0)
const shown=ref(false)
const links=computed(()=>props.items.filter(([label])=>label.toLowerCase().includes(query.value.trim().toLowerCase())))
watch(query,()=>selected.value=0)
watch(links,items=>{if(selected.value>=items.length)selected.value=0})
async function show(){
  if(document.querySelector('dialog[open]')||document.querySelector('.layout.mobile'))return
  query.value=''
  selected.value=0
  shown.value=true
  await nextTick()
  box.value?.showModal()
  field.value?.focus()
}
function jump(label?:string){
  if(!label||!props.items.some(([name])=>name===label))return
  box.value?.close()
  emit('open',label)
}
function move(step:number){
  const count=links.value.length
  if(!count)return
  selected.value=(selected.value+step+count)%count
  nextTick(()=>box.value?.querySelector('[aria-selected="true"]')?.scrollIntoView({block:'nearest'}))
}
function shortcut(event:KeyboardEvent){
  if(event.isComposing||event.altKey||!(event.metaKey||event.ctrlKey)||event.key.toLowerCase()!=='k')return
  if(document.querySelector('dialog[open]'))return
  event.preventDefault()
  show()
}
onMounted(()=>window.addEventListener('keydown',shortcut))
onBeforeUnmount(()=>window.removeEventListener('keydown',shortcut))
</script>
<template>
  <button class="quick-jump" aria-label="搜索页面" aria-haspopup="dialog" aria-keyshortcuts="Control+k Meta+k" @click="show">
    <Search/><span>搜索页面</span><kbd>Ctrl K</kbd>
  </button>
  <dialog v-if="shown" ref="box" @close="shown=false" aria-label="搜索页面" class="jump-box" @click.self="box?.close()">
    <section>
      <div class="jump-input">
        <Search/><input ref="field" v-model="query" placeholder="输入页面名称" role="combobox" aria-label="输入页面名称"
          autocomplete="off" aria-controls="jump-links" aria-expanded="true" :aria-activedescendant="links.length?'jump-'+selected:undefined"
          @keydown.down.prevent="move(1)" @keydown.up.prevent="move(-1)"
          @keydown.enter="!$event.isComposing&&$event.keyCode!==229&&jump(links[selected]?.[0])">
        <button aria-label="关闭" @click="box?.close()"><X/></button>
      </div>
      <div class="jump-list" id="jump-links" role="listbox" aria-label="管理页面">
        <div v-for="([label,icon],i) in links" :id="'jump-'+i" :key="label" role="option"
          :aria-selected="i===selected" @pointermove="selected=i" @click="jump(label)">
          <component :is="icon"/>{{label}}<Check v-if="page===label" aria-label="当前页"/><CornerDownLeft v-if="i===selected" class="return"/>
        </div>
      </div>
      <p v-if="!links.length" role="status">没有匹配的页面</p>
      <footer>↑ ↓ 选择页面　 Enter 打开　 Esc 关闭</footer>
    </section>
  </dialog>
</template>
<style scoped>
.quick-jump{width:clamp(175px,17vw,265px);height:34px;border:1px solid var(--line);border-radius:8px;background:var(--tint);padding:0 9px;color:var(--muted);font-size:13px}
.quick-jump:hover{border-color:var(--accent)}
.quick-jump svg,.jump-box svg{width:16px;height:16px}
kbd{margin-left:auto;font:11px var(--font);padding:1px 6px;border-radius:5px;border:1px solid var(--line);background:var(--surface)}
.jump-box{padding:0;width:min(480px,94vw);margin:12vh auto auto;max-height:80dvh}
.jump-input,.jump-list>div{display:flex;gap:12px;align-items:center}
.jump-input{padding:10px 17px;border-bottom:1px solid var(--line);color:var(--sub)}
.jump-input input{border:0;padding:0;flex:1;background:none;font-size:15px;outline:none}
.jump-input button{height:30px;width:30px}
.jump-list{padding:7px;max-height:54dvh;overflow:auto}
.jump-list>div{padding:12px;border-radius:8px;cursor:pointer}
.jump-list>div[aria-selected=true]{background:var(--accentSoft);color:var(--strong)}
.return{margin-left:auto}
footer{border-top:1px solid var(--line);color:var(--muted);padding:12px 17px;font-size:12px}
p{text-align:center;padding:16px 10px 30px}
@media(max-width:1060px){.quick-jump{width:34px;background:none;border:0}.quick-jump span,kbd{display:none}}
@media(max-width:570px){.quick-jump{display:none}}
</style>
