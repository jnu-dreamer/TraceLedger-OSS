<script setup lang="ts">
import { computed,ref } from 'vue'
import { Copy } from 'lucide-vue-next'
import DialogBox from './DialogBox.vue'
import { message,request,time,type RecoveryCode } from './api'
import { issuedRecovery } from './access'

const props=defineProps<{username:string,accountId?:number}>()
const emit=defineEmits<{close:[],issued:[]}>()
const admin=computed(()=>props.accountId!==undefined)
const verified=ref(false),busy=ref(false),warning=ref('')
const grant=ref<RecoveryCode>(),manual=ref(false),feedback=ref('')

async function issue(){
  if(busy.value||grant.value||(admin.value&&!verified.value))return
  busy.value=true
  warning.value=''
  try{
    const path=admin.value?'/panel/accounts/'+props.accountId+'/recovery-code':'/v1/recovery-code'
    const reply=await request<RecoveryCode>(path,'POST')
    grant.value=issuedRecovery(reply)
    emit('issued')
  }catch(e){warning.value=message(e)}
  finally{busy.value=false}
}
async function copy(){
  if(!grant.value)return
  manual.value=false
  try{
    await navigator.clipboard.writeText(grant.value.code)
    feedback.value='恢复码已复制。使用后请清除剪贴板。'
  }catch{
    manual.value=true
    feedback.value='请手动选中并复制恢复码'
  }
}
function close(){
  if(busy.value)return
  grant.value=undefined
  emit('close')
}
</script>
<template>
  <DialogBox :title="grant?'恢复码仅显示一次':admin?'签发临时恢复码':'登录密码恢复码'" @close="close">
    <div class="owner">账本账号 <strong>{{username}}</strong></div>
    <template v-if="grant">
      <div class="code">
        <code>{{grant.code}}</code>
        <button aria-label="复制恢复码" @click="copy"><Copy/></button>
      </div>
      <div>
        <p>{{time(grant.expires)}} 到期，只能使用一次。</p>
        <p>{{admin?'请当面交给已核验的账号本人，请勿留存。':'请保存在安全的位置，勿向他人透露。'}}关闭后无法再次查看。</p>
      </div>
      <p v-if="feedback" role="status">{{feedback}}</p>
      <input v-if="manual" readonly aria-label="手动复制" autocomplete="off" :value="grant.code" @focus="($event.target as HTMLInputElement).select()">
      <button class="primary" @click="close">{{admin?'完成':'已保存'}}</button>
    </template>
    <template v-else>
      <div>
        <p>{{admin?'临时恢复码在 10 分钟内有效。':'忘记登录密码时，可凭此码重置。恢复码在 30 天内有效。'}}仅可使用一次，生成后旧码立即失效。</p>
        <p>重置密码会让所有设备退出登录。恢复码无法解密旧备份，请单独保管备份密码。</p>
      </div>
      <label v-if="admin" class="verify">
        <input type="checkbox" v-model="verified" :disabled="busy">我已线下核验该账号持有人的身份
      </label>
      <p v-if="warning" role="alert" class="failure">{{warning}}</p>
      <button class="primary" :disabled="busy||(admin&&!verified)" @click="issue">{{busy?'生成中…':admin?'确认签发':'生成恢复码'}}</button>
    </template>
  </DialogBox>
</template>
<style scoped>
.owner{color:var(--sub);font-size:13px;overflow-wrap:anywhere}
.owner strong{margin-left:6px;color:var(--ink)}
.verify{display:flex;align-items:center;gap:9px;cursor:pointer}
.verify input{flex:none;width:17px;height:17px;min-height:0;margin:0;accent-color:var(--accent)}
.code code{user-select:all;letter-spacing:.04em}
.code button{color:var(--strong)}
</style>
