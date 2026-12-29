import {build} from 'vite'
import vue from '@vitejs/plugin-vue'
import {mkdir,writeFile} from 'node:fs/promises'
import {fileURLToPath} from 'node:url'

// 预览只产出独立本地 HTML，不进入站点的 static 目录。
const path=fileURLToPath(new URL('../../backend/build/qa/',import.meta.url))
const result=await build({configFile:false,plugins:[vue()],build:{
  write:false,cssCodeSplit:false,target:'es2022',
  rollupOptions:{input:'demo/main.mjs',output:{inlineDynamicImports:true}}
}})
const js=result.output.find(o=>o.type==='chunk').code
const css=result.output.find(o=>o.fileName.endsWith('.css')).source
const html=`<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:; connect-src 'none'; base-uri 'none'; form-action 'none'">
<title>智溯记账 · 控制台方案对比</title>
<style>${css}</style></head><body><div id="app"></div><script type="module">${js.replaceAll(/<\/script/gi,'<\\/script')}</script></body></html>`
await mkdir(path,{recursive:true})
await writeFile(path+'console-lab.html',html)
console.log('控制台方案已写入 backend/build/qa/console-lab.html')
