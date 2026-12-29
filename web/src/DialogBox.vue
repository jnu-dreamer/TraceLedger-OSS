<script setup lang="ts">
import { ref,onMounted,onBeforeUnmount } from 'vue'
import { X } from 'lucide-vue-next'
defineProps<{title:string}>()
defineEmits<{close:[]}>()
const dialog=ref<HTMLDialogElement>()
onMounted(()=>dialog.value?.showModal())
onBeforeUnmount(()=>dialog.value?.close())
</script>
<template>
  <dialog ref="dialog" :aria-label="title" @cancel.prevent="$emit('close')">
    <div class="between"><h2>{{title}}</h2><button aria-label="关闭" @click="$emit('close')"><X/></button></div>
    <slot/>
  </dialog>
</template>
