<script setup lang="ts">
import { computed,ref } from 'vue'
import DialogBox from './DialogBox.vue'
import { yuan } from './ledger'
import { reconcile,type Ledger,type Versioned,type Choices,type Transaction } from './sync'
const props=defineProps<{base:Versioned,draft:Ledger,latest:Versioned}>()
const emit=defineEmits<{close:[],resolve:[draft:Ledger]}>()
const plan=computed(()=>reconcile(props.base.data,props.draft,props.latest.data))
const choices=ref<Choices>({}),warning=ref(''),discard=ref(false)
function describe(t:Transaction|undefined,data:Ledger){
  if(!t)return '已删除'
  const category=data.categories.find(c=>c.id===t.categoryId)?.name
  const account=data.accounts.find(a=>a.id===t.accountId)?.name
  return [new Date(Number(t.occurredAt)).toLocaleString(),account,category,t.merchant||'未填商户',
    '¥ '+yuan(t.amountCents),t.note||'无备注'].join(' · ')
}
function resolve(){
  try{emit('resolve',discard.value?props.latest.data:plan.value.resolve(choices.value))}
  catch(e){warning.value=(e as Error).message}
}
</script>
<template>
  <DialogBox title="其他设备已更新账本" @close="emit('close')">
    <p>网页基于第 {{base.revision}} 版，云端已到第 {{latest.revision}} 版。你的草稿仍保留在本机。</p>
    <form @submit.prevent="resolve" class="conflict-form">
      <template v-if="!discard">
        <p>将未冲突的网页修改应用到最新版，并重新计算余额。{{plan.conflicts.length?'请逐笔选择冲突交易。':'没有需要逐笔处理的冲突。'}}核对后再加密保存。</p>
        <fieldset v-for="item in plan.conflicts" :key="item.id">
          <legend>交易 {{item.id}}</legend>
          <p>网页 · {{describe(item.local,draft)}}</p>
          <p>云端 · {{describe(item.remote,latest.data)}}</p>
          <p v-if="item.reason" class="failure">{{item.reason}}，仅可保留云端记录。</p>
          <label>处理方式<select required v-model="choices[item.id]">
            <option :value="undefined" disabled>请选择</option>
            <option v-if="!item.reason" value="local">{{item.local?'采用网页修改':'按网页删除'}}</option>
            <option value="remote">保留云端记录</option>
          </select></label>
        </fieldset>
        <button class="primary">合并到草稿</button>
        <button type="button" class="text red" @click="discard=true;warning=''">放弃全部网页修改</button>
      </template>
      <template v-else>
        <p>确认丢弃所有未同步修改并采用云端第 {{latest.revision}} 版？此操作无法撤销。</p>
        <button class="danger">确认放弃并载入云端</button>
        <button type="button" class="text" @click="discard=false">返回比较</button>
      </template>
      <p v-if="warning" role="alert" class="failure">{{warning}}</p>
    </form>
  </DialogBox>
</template>
<style scoped>
.conflict-form{grid-template-columns:minmax(0,1fr)}
fieldset{margin:0;min-width:0;border:1px solid var(--line);border-radius:10px;padding:14px}
fieldset label{display:block;margin-top:12px}
</style>
