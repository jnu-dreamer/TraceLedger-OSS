<script setup lang="ts">
import { computed,ref } from 'vue'
import DialogBox from './DialogBox.vue'
import { yuan } from './ledger'
import { addTransaction,editTransaction,deleteTransaction,deletionBlocked,parseAmount,type Ledger,type Transaction } from './sync'
const props=defineProps<{data:Ledger,transaction?:Transaction,seconds:number}>()
const emit=defineEmits<{close:[],apply:[data:Ledger,focusId?:string]}>()
const t=props.transaction
const type=ref(t?.type??'EXPENSE'),amount=ref(t?yuan(t.amountCents).replaceAll(',',''):'')
const merchant=ref(t?.merchant??''),note=ref(t?.note??'')
const accountId=ref(t?String(t.accountId):''),categoryId=ref(t?String(t.categoryId):'')
const now=new Date()
const dateTime=ref(new Date(+now-now.getTimezoneOffset()*60000).toISOString().slice(0,16))
const removing=ref(false),warning=ref('')
const discarding=ref(false)
const fields=computed(()=>[type.value,amount.value,merchant.value,note.value,accountId.value,categoryId.value,dateTime.value])
const initial=fields.value
function close(){
  if(discarding.value){discarding.value=false;return}
  if(removing.value){removing.value=false;return}
  if(fields.value.some((value,index)=>value!==initial[index])){discarding.value=true;return}
  emit('close')
}
const accounts=computed(()=>props.data.accounts.filter(a=>!a.isArchived||a.id===t?.accountId))
const categories=computed(()=>props.data.categories.filter(c=>c.id===t?.categoryId||
  c.type===type.value||type.value==='REFUND'&&c.type==='EXPENSE'))
const protectedRow=t&&deletionBlocked(props.data,t)
function apply(){
  try{
    if(removing.value&&t){
      emit('apply',deleteTransaction(props.data,t.id))
      return
    }
    const amountCents=t&&amount.value===yuan(t.amountCents).replaceAll(',','')?t.amountCents:parseAmount(amount.value)
    const patch={amountCents,merchant:merchant.value,categoryId:BigInt(categoryId.value),note:note.value}
    if(t)emit('apply',editTransaction(props.data,t.id,patch))
    else{
      const ms=+new Date(dateTime.value)
      if(!Number.isFinite(ms)||ms>Date.now())throw Error('请选择有效的交易时间，不能晚于现在')
      const data=addTransaction(props.data,{...patch,accountId:BigInt(accountId.value),type:type.value,occurredAt:BigInt(ms)})
      emit('apply',data,String(data.transactions.at(-1)!.id))
    }
  }catch(e){warning.value=(e as Error).message}
}
</script>
<template>
  <DialogBox :title="discarding?'放弃这次修改？':removing?'删除交易':t?'编辑交易':'新增交易'" @close="close">
    <p v-if="seconds<=60" role="alert" class="failure">还有 {{seconds}} 秒锁定账本。继续操作可延长解锁时间。</p>
    <template v-if="discarding">
      <p>表单还有修改未应用，关闭后将丢弃本次输入。</p>
      <button class="primary" @click="discarding=false">继续编辑</button>
      <button class="text red" @click="emit('close')">放弃修改</button>
    </template>
    <form v-else class="entry-form" autocomplete="off" @submit.prevent="apply">
      <template v-if="removing&&t">
        <p>将从草稿移除「{{t.merchant||'未填商户'}}」¥ {{yuan(t.amountCents)}}，并按原入账规则撤销余额变动。加密保存后其他设备才会收到删除。</p>
        <button class="danger">确认删除交易</button>
        <button type="button" class="text" @click="removing=false">返回编辑</button>
      </template>
      <template v-else>
        <div v-if="!t" class="entry-pair">
          <label>类型<select v-model="type" @change="categoryId=''">
            <option value="EXPENSE">支出</option><option value="INCOME">收入</option>
          </select></label>
          <label>交易时间<input type="datetime-local" required v-model="dateTime"></label>
        </div>
        <label>账户<select required v-model="accountId" :disabled="!!t">
          <option disabled value="">请选择账户</option>
          <option v-for="a in accounts" :key="String(a.id)" :value="String(a.id)">{{a.name}} · ¥ {{yuan(a.balanceCents)}}</option>
        </select></label>
        <div class="entry-pair">
          <label>金额（元）<input autofocus inputmode="decimal" v-model="amount" placeholder="0.00" required></label>
          <label>分类<select required v-model="categoryId">
            <option disabled value="">请选择分类</option>
            <option v-for="c in categories" :key="String(c.id)" :value="String(c.id)">{{c.name}}</option>
          </select></label>
        </div>
        <label>商户<input v-model="merchant" placeholder="可选"></label>
        <label>备注<textarea rows="2" v-model="note" placeholder="可选"/></label>
        <p v-if="protectedRow">有关联交易或采集凭据，删除请在手机端处理。</p>
        <p v-if="t&&(!t.affectsBalance||t.type==='TRANSFER'&&!t.targetAccountId)">此笔仅记流水，不影响账户余额。</p>
        <button class="primary">应用到草稿</button>
        <button v-if="t&&!protectedRow" class="text red" type="button" @click="removing=true;warning=''">删除交易</button>
      </template>
      <p v-if="warning" role="alert" class="failure">{{warning}}</p>
    </form>
  </DialogBox>
</template>
<style scoped>
.entry-form{gap:13px;grid-template-columns:minmax(0,1fr)}
.entry-pair{display:grid;grid-template-columns:minmax(0,1fr) minmax(0,1.4fr);gap:12px}
.entry-form label,.entry-form select{min-width:0}
textarea{display:block;width:100%;margin-top:7px;resize:vertical;font:inherit;font-weight:400;padding:10px;color:inherit;background:var(--surface);border:1px solid var(--line);border-radius:8px}
@media(max-width:430px){.entry-pair:first-child{grid-template-columns:minmax(0,1fr)}}
</style>
