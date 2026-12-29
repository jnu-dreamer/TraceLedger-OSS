<script setup lang="ts">
import {ref,watch} from 'vue'
import {LockKeyhole,FileLock2,Smartphone,ChevronRight} from 'lucide-vue-next'
import {time,type Version} from './api'
const props=defineProps<{head?:number,versions:Version[],busy:boolean,warning:string}>()
const emit=defineEmits<{unlock:[value:string],backups:[],latest:[],retry:[],pick:[event:Event]}>()
const password=ref('')
function unlock(){
  if(!password.value||props.busy)return
  emit('unlock',password.value)
  password.value=''
}
watch(()=>props.head,()=>password.value='')
</script>
<template>
  <section class="card gate">
    <template v-if="head===undefined">
      <h2>正在检查账本</h2>
    </template>
    <template v-else-if="head!==0">
      <span class="symbol"><LockKeyhole/></span>
      <div>
        <h2>解锁同步账本</h2>
        <p>输入手机开启同步时设置的密码，本次使用期间只需解锁一次。</p>
      </div>
      <form @submit.prevent="unlock">
        <input type="password" v-model="password" aria-label="同步密码" placeholder="同步密码" :disabled="busy" autocomplete="off" required>
        <button class="primary" :disabled="busy">{{busy?'正在解锁…':'打开同步账本'}}</button>
      </form>
      <p v-if="warning" role="alert" class="failure">{{warning}}</p>
      <p v-if="head<0">未能检查同步状态。<button class="text" @click="emit('retry')">重新检查</button></p>
      <small>密码只在浏览器内使用。连续 10 分钟无操作后自动锁定。</small>
    </template>
    <template v-else>
      <span class="symbol"><Smartphone/></span>
      <h2>{{versions.length?'打开已有账本':'从手机连接账本'}}</h2>
      <p v-if="versions.length">最近备份于 {{time(versions[0].created)}}，可以只读查看，也可从完整备份开启同步。</p>
      <p v-else>在手机「我的 → 同步与备份 → 多设备同步」开启自动同步。上传完成后在这里刷新。</p>
      <button v-if="versions.length" class="primary" @click="emit('latest')">打开最近备份</button>
      <button class="secondary" @click="emit('retry')">已在手机同步，重新检查</button>
    </template>
    <div class="alternatives">
      <button class="text" @click="emit('backups')">我的备份 <ChevronRight/></button>
      <label class="file text"><FileLock2/>打开本地备份<input type="file" @change="emit('pick',$event)"></label>
    </div>
  </section>
</template>
<style scoped>
.gate{display:grid;justify-items:center;text-align:center;gap:16px;padding:clamp(28px,6vw,72px) 20px}
.gate h2{font-size:21px}
.symbol{display:grid;place-items:center;color:var(--strong);background:var(--accentSoft);width:56px;height:56px;border-radius:18px}
.symbol svg{width:26px;height:26px}
form{grid-template-columns:minmax(0,1fr) auto;gap:8px;max-width:440px;width:100%}
form input{min-height:44px}
.alternatives{display:flex;gap:20px;align-items:center;flex-wrap:wrap;justify-content:center;margin-top:8px;border-top:1px solid var(--line);padding-top:20px}
.alternatives label{display:flex;align-items:center;gap:6px}
@media(max-width:520px){form{grid-template-columns:minmax(0,1fr)}}
</style>
