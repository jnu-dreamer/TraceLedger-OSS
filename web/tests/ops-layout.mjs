import {test} from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {randomBytes} from 'node:crypto'
import {chromium} from 'playwright-core'

const site='https://ops.test',asset=process.env.TEST_ASSET||'../backend/static'
const now=Math.floor(Date.now()/1000)
const state={version:'1.3.0',configured:false,paused:false,accounts:[],devices:[],versions:[],events:[],invites:[]}
const api={requests:2,clientErrors:0,serverErrors:0,p95Ms:5}
const sample={cpu:2.4,cores:2,memUsed:1073741824,memTotal:4294967296,diskUsed:2560000000,diskTotal:12800000000,
  api,apiTimeline:[{ts:now,...api}],age:123,uptime:7200,arch:'x86_64',platform:'Linux',
  history:[{ts:now-2,down:491,up:200,cpu:12},{ts:now,down:381,up:48,cpu:0}]}

test('图表延迟加载、换页、刷新、切换趋势时保持其他组件的位置',{timeout:90000},async t=>{
  const browser=await chromium.launch({headless:true,
    executablePath:process.env.CHROME_PATH||'C:/Program Files/Google/Chrome/Application/chrome.exe'})
  t.after(()=>browser.close())
  const page=await browser.newPage({offline:true,serviceWorkers:'block',viewport:{width:1440,height:960},locale:'zh-CN'})
  page.setDefaultTimeout(4500)
  const errors=[]
  let m=sample,release
  const barrier=new Promise(resolve=>{release=resolve})
  page.on('pageerror',e=>errors.push(e.message.slice(0,160)))
  await page.route('**/*',async route=>{
    const u=new URL(route.request().url()),p=u.pathname
    if(u.origin===site){
      if(p==='/')return route.fulfill({contentType:'text/html',body:readFileSync(asset+'/index.html')})
      if(/^\/assets\/[a-z0-9_-]+\.(css|js)$/i.test(p)){
        if(p.includes('Traffic-')&&p.endsWith('.js'))await barrier
        return route.fulfill({contentType:p.endsWith('js')?'text/javascript':'text/css',body:readFileSync(asset+p)})
      }
      if(p==='/panel/login')return route.fulfill({json:{token:randomBytes(32).toString('hex'),expires:now+1800}})
      if(p==='/panel/state')return route.fulfill({json:state})
      if(p==='/panel/metrics')return route.fulfill(m?{json:m}:{status:503})
    }
    errors.push(p);return route.abort()
  })
  const click=name=>page.getByRole('button',{name,exact:true}).first().click()
  const tick=()=>page.evaluate(()=>new Promise(done=>requestAnimationFrame(()=>requestAnimationFrame(()=>done(true)))))
  const bounds=async selector=>{await tick();return page.locator(selector).boundingBox()}
  const positions=async()=>Promise.all(['.resources','.lower','.kpi'].map(bounds))
  const problems=[]
  const stable=async(label,from,to)=>{
    const delta=Math.round(Math.max(...from.flatMap((v,i)=>['x','y','width','height'].map(k=>Math.abs(v[k]-to[i][k])))))
    if(delta>1)problems.push(label+' 位移 '+delta+'px')
  }
  await page.goto(site+'/?admin')
  await page.getByLabel('管理员密码',{exact:true}).fill(randomBytes(18).toString('hex'))
  await click('进入控制台')
  await page.locator('.resources').waitFor()
  await page.getByLabel('自动刷新').selectOption('0')
  const initial=await positions()
  release()
  await page.locator('.chart svg').waitFor()
  await stable('延迟加载',initial,await positions())
  for(const width of [1440,1024,920,820,760,390,320]){
    await page.setViewportSize({width,height:920})
    await page.waitForTimeout(300)
    if(width>=900){
      await click('折叠导航')
      await page.waitForTimeout(290)
      const side=await bounds('aside')
      if(side.width>90)problems.push(width+' 折叠菜单仍占 '+side.width+'px')
      await click('折叠导航')
      await page.waitForTimeout(290)
    }
    const before=await positions()
    for(const name of ['网络流量','响应耗时','账本接口']){
      await click(name)
      await stable(width+name,before,await positions())
    }
    m={...sample,cpu:null,memUsed:null,memTotal:null,uptime:null,api:{...api,requests:1024,p95Ms:12345},apiTruncated:true}
    await click('立即刷新')
    await page.getByText('仅含最近 1,024 次').waitFor()
    await stable(width+'刷新',before,await positions())
    assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1))
    m=sample
    await click('立即刷新')
    await page.getByText('仅含最近 1,024 次').waitFor({state:'detached'})
  }
  await page.setViewportSize({width:1366,height:900})
  await page.waitForTimeout(320)
  const start=await positions()
  await page.evaluate(()=>{
    const anchors=['.resources','.kpi','.latest-log','.responses','.trend-slot']
    const data=()=>anchors.flatMap(s=>{
      const el=document.querySelector(s)
      if(!el)return []
      const r=el.getBoundingClientRect()
      return [r.x,r.y,r.width,r.height]
    })
    const first=data()
    window.trace={frames:0,shift:0}
    function frame(){
      const next=data()
      const max=next.length===first.length?Math.max(...next.map((v,i)=>Math.abs(v-first[i]))):Infinity
      window.trace.shift=Math.max(max,window.trace.shift)
      window.trace.frames++
      requestAnimationFrame(frame)
    }
    frame()
  })
  await page.getByLabel('自动刷新').selectOption('2')
  m={...sample,cpu:100}
  await page.getByText('100.0%',{exact:true}).waitFor()
  await page.getByLabel('自动刷新').selectOption('0')
  assert.equal(await page.getByRole('meter',{name:'CPU 使用率'}).getAttribute('aria-valuenow'),'100')
  m=null
  await click('立即刷新')
  await page.getByText('连接中断',{exact:true}).waitFor()
  await stable('断线',start,await positions())
  m={...sample,cpu:0}
  await click('重试')
  await page.getByText('服务在线',{exact:true}).waitFor()
  assert.equal(await page.getByRole('meter',{name:'CPU 使用率'}).getAttribute('aria-valuenow'),'0')
  await stable('重连',start,await positions())
  const trace=await page.evaluate(()=>window.trace)
  t.diagnostic('实测 '+trace.frames+' 帧，锚点最大变化 '+trace.shift+'px')
  if(trace.shift>1)problems.push('自动刷新与重试时最大变化 '+trace.shift+'px')
  assert.deepEqual([...problems,...errors],[])
})
