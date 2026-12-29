<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { Copy, Link2 } from 'lucide-vue-next'
import { time, type IssuedInvite } from './api'
import { androidJoin,inviteLink } from './access'
import DialogBox from './DialogBox.vue'
const props=defineProps<{grant:IssuedInvite}>()
defineEmits<{close:[]}>()
const link=computed(()=>inviteLink(props.grant.webHost,props.grant.invite,location.origin))
const supportsAndroid=computed(()=>link.value&&androidJoin(new URL(link.value).origin))
const canvas=ref<HTMLCanvasElement>(),failed=ref(false),feedback=ref(''),manual=ref('')

// 仅在当前弹窗绘制，四周保留 4 格白边，深色主题下也保持扫码对比度。
onMounted(async()=>{
  if(!link.value)return
  try{
    const {default:qrCode}=await import('qrcode-generator')
    const el=canvas.value
    if(!el)return
    const qr=qrCode(0,'M')
    qr.addData(link.value)
    qr.make()
    const n=qr.getModuleCount(),cell=6
    el.height=el.width=(n+8)*cell
    const ctx=el.getContext('2d')
    if(!ctx)throw Error()
    ctx.fillStyle='#fff'
    ctx.fillRect(0,0,el.width,el.height)
    ctx.fillStyle='#102234'
    for(let r=0;r<n;r++)for(let c=0;c<n;c++){
      if(qr.isDark(r,c))ctx.fillRect((c+4)*cell,(r+4)*cell,cell,cell)
    }
  }catch{failed.value=true}
})
async function copy(value:string,label:string){
  manual.value=''
  try{
    await navigator.clipboard.writeText(value)
    feedback.value=label+'已复制'
  }catch{
    feedback.value='请手动选中并复制'+label
    manual.value=value
  }
}
</script>
<template>
  <DialogBox title="仅显示一次" @close="$emit('close')">
    <div class="share">
      <template v-if="link">
        <canvas v-if="!failed" ref="canvas" role="img" aria-label="一次性注册二维码"/>
        <b>{{failed?'复制链接完成注册':'用手机扫码注册账本'}}</b>
        <small>{{grant.webHost}}</small>
        <p v-if="supportsAndroid">扫码后可在安卓应用或网页注册，只需注册一次。</p>
      </template>
      <b v-else>请将邀请码交给注册人</b>
      <p>编号 {{grant.id.slice(0,8)}} · {{time(grant.expires)}} 到期</p>
      <div class="code">
        <code>{{grant.invite}}</code>
        <button aria-label="复制邀请码" @click="copy(grant.invite,'邀请码')"><Copy/></button>
      </div>
      <button v-if="link" class="secondary" @click="copy(link,'注册链接')"><Link2/>复制注册链接</button>
      <p role="status">{{feedback||'仅限一人注册，关闭后无法再次查看原码。'}}</p>
      <input v-if="manual" readonly aria-label="手动复制" :value="manual" @focus="($event.target as HTMLInputElement).select()">
    </div>
    <button class="primary" @click="$emit('close')">已保存</button>
  </DialogBox>
</template>
<style scoped>
.share{display:grid;grid-template-columns:minmax(0,1fr);text-align:center;gap:9px;min-width:0}
.share canvas{justify-self:center;max-width:100%;width:190px;image-rendering:pixelated;border-radius:8px;box-shadow:0 0 0 1px var(--line)}
.share p,.share small{font-size:12px;overflow-wrap:anywhere}
.share small{color:var(--strong)}
.code{font-size:14px;text-align:left}
.code code{user-select:all}
.code button{width:32px;height:32px;color:var(--strong)}
</style>
