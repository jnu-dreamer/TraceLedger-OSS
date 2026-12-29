// 常规构建后在 web 运行 node --test tests/admin-refresh-regression.mjs。
// 隔离构建可用 TL_ADMIN_STATIC 指向对应的 Vite 输出目录。
import {before,after,test} from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {fileURLToPath} from 'node:url'
import {join} from 'node:path'
import {chromium} from 'playwright-core'

const root=process.env.TL_ADMIN_STATIC||fileURLToPath(new URL('../../backend/static/',import.meta.url))
const site='https://console.test'
const state={version:'1.3.0',configured:true,paused:false,accounts:[],devices:[],versions:[],invites:[],events:[]}
const changed={...state,accounts:[{id:1,username:'demo_new',paused:0,calls:0}]}
const metrics={api:{requests:0,clientErrors:0,serverErrors:0,p95Ms:null},apiTimeline:[],history:[],
  cpu:25,cores:4,memUsed:null,memTotal:null,diskUsed:100,diskTotal:500,uptime:null,age:60,
  platform:'Linux',arch:'test',dbBytes:1024,python:'3',sqlite:'3'}
let browser
before(async()=>{
  browser=await chromium.launch({headless:true,
    executablePath:process.env.CHROME_PATH||'C:/Program Files/Google/Chrome/Application/chrome.exe',
    args:['--disable-background-networking','--disable-sync','--host-resolver-rules=MAP * ~NOTFOUND']})
})
after(()=>browser?.close())

/** 仅加载本地构建。冻结轮询时钟，按用例控制接口返回内容及先后顺序。 */
async function open(t,expiredTicket=false){
  const page=await browser.newPage({offline:true,serviceWorkers:'block',locale:'zh-CN'})
  const errors=[]
  t.after(async()=>{await page.close();assert.deepEqual(errors,[])})
  page.on('pageerror',e=>errors.push(e.message))
  page.setDefaultTimeout(3000)
  await page.route('**/*',route=>{
    const {origin,pathname}=new URL(route.request().url())
    if(origin===site&&pathname==='/')return route.fulfill({contentType:'text/html',body:readFileSync(join(root,'index.html'))})
    if(origin===site&&/^\/assets\/[\w-]+\.(js|css)$/.test(pathname))return route.fulfill({
      contentType:pathname.endsWith('.js')?'text/javascript':'text/css',body:readFileSync(join(root,pathname))})
    errors.push(pathname)
    return route.abort()
  })
  await page.clock.install({time:new Date('2026-01-01T00:00:00Z')})
  await page.clock.pauseAt(new Date('2026-01-01T00:00:01Z'))
  await page.addInitScript(({state,metrics,expiredTicket})=>{
    const expires=Date.now()/1000+1800
    localStorage.setItem('tl-admin-until',String(expires))
    if(expiredTicket)sessionStorage.setItem('tl-admin',JSON.stringify({role:'admin',token:'old',expires:1,byTicket:true}))
    const replies={state,metrics,logout:204,login:{token:'remembered',expires}}
    window.calls=[]
    window.next={}
    window.fetch=async(path,options)=>{
      const key=path.split('/').at(-1)
      if(path!=='/panel/'+key||!Object.hasOwn(replies,key)||
          (key!=='login'&&options.headers.Authorization!=='Bearer remembered'))throw Error('非预期请求')
      window.calls.push(key)
      let value=Object.hasOwn(window.next,key)?window.next[key]:replies[key]
      delete window.next[key]
      // 故意允许旧请求在切页或退出之后完成，检验响应提交时也会核对归属。
      if(value==='hold')value=await new Promise(resolve=>{window.release=resolve})
      return typeof value==='number'?new Response(null,{status:value}):Response.json(value)
    }
  },{state,metrics,expiredTicket})
  await page.goto(site+'/?admin')
  await page.getByText('服务在线',{exact:true}).waitFor()
  const click=name=>page.getByRole('button',{name,exact:true}).first().evaluate(b=>b.click())
  const next=data=>page.evaluate(data=>Object.assign(window.next,data),data)
  const release=data=>page.evaluate(data=>window.release(data),data)
  const calls=()=>page.evaluate(()=>window.calls)
  const status=()=>page.locator('.online').innerText()
  const count=()=>page.getByRole('button',{name:'查看用户管理'}).locator('strong').innerText()
  const tick=()=>page.clock.fastForward(2000)
  return {page,click,next,release,calls,status,count,tick}
}

for(const [name,data] of [
  ['状态为空',{state:204}],['指标为空',{metrics:null,state:changed}],
  ['状态列表损坏',{state:{...state,events:null}}],['指标缺少汇总',{metrics:{...metrics,api:null}}],
  ['用户记录缺失',{state:{...state,accounts:[null]}}],['采样记录缺失',{metrics:{...metrics,history:[null]}}],
  ['错误数超过请求数',{metrics:{...metrics,api:{...metrics.api,clientErrors:1}}}],
  ['请求数不是数字',{metrics:{...metrics,api:{...metrics.api,requests:'10'}}}]
]){
  test(name+'时保留上一次完整快照和更新时间，允许重试',async t=>{
    const {page,click,next,status,count}=await open(t)
    const stamp=()=>page.locator('.heading').innerText()
    const before=await stamp()
    await page.clock.fastForward(1000)
    await next(data)
    await click('立即刷新')
    assert.equal(await status(),'连接中断')
    assert.equal(await stamp(),before)
    assert.equal(await count(),'0')
    await next({state:changed})
    await click('重试')
    assert.equal(await status(),'服务在线')
    assert.equal(await count(),'1')
  })
}

test('只刷新指标时空汇总不能替换已有统计或推进更新时间',async t=>{
  const {page,next,tick,status}=await open(t)
  const before=await page.locator('.heading').innerText()
  await next({metrics:{api:{},history:[]}})
  await tick()
  assert.equal(await status(),'连接中断')
  assert.equal(await page.locator('.heading').innerText(),before)
})

test('概览指标失败后按所选周期重试全量，状态仍失败时保持离线',async t=>{
  const {next,tick,calls,status,count}=await open(t)
  await next({metrics:503})
  await tick()
  assert.equal(await status(),'连接中断')
  await next({state:503})
  await tick()
  assert.deepEqual(await calls(),['state','metrics','metrics','state','metrics'])
  assert.equal(await status(),'连接中断')
  await next({state:changed})
  await tick()
  assert.equal(await status(),'服务在线')
  assert.equal(await count(),'1')
})

test('手动模式切回概览也读取新快照，同页重复点击不重复请求',async t=>{
  const {page,click,next,tick,calls,count}=await open(t)
  await page.getByLabel('自动刷新').selectOption('0')
  await click('用户管理')
  await next({state:changed})
  await click('系统概览')
  assert.equal(await count(),'1')
  await click('系统概览')
  await tick()
  assert.equal((await calls()).length,6)
})

test('重复点击当前列表不触发额外全量请求',async t=>{
  const {click,calls}=await open(t)
  await click('用户管理')
  await click('用户管理')
  assert.deepEqual(await calls(),['state','metrics','state','metrics'])
})

test('系统时钟回拨后自动刷新仍能更新列表',async t=>{
  const {page,next,tick,click}=await open(t)
  await click('用户管理')
  await page.clock.setSystemTime(new Date('2025-12-31T23:00:01Z'))
  await next({state:changed})
  await tick()
  assert.match(await page.locator('main.body').innerText(),/demo_new/)
})

test('切页不能被在途全量刷新阻塞，迟到的旧状态不能覆盖新列表',async t=>{
  const {page,click,next,release,status}=await open(t)
  await next({state:'hold'})
  await click('立即刷新')
  await next({state:changed})
  await click('用户管理')
  assert.match(await page.locator('main.body').innerText(),/demo_new/)
  await release(state)
  assert.match(await page.locator('main.body').innerText(),/demo_new/)
  assert.equal(await status(),'服务在线')
})

test('网关停用且不再配置时离开已隐藏的管理页',async t=>{
  const {page,click,next}=await open(t)
  await click('AI 网关')
  await next({state:{...state,configured:false}})
  await click('立即刷新')
  assert.equal(await page.locator('h1').innerText(),'系统概览')
  assert.equal(await page.locator('nav [aria-current=page]:visible').count(),1)
})

test('退出请求未完成时停止管理员轮询',async t=>{
  const {click,next,release,tick,calls}=await open(t)
  await next({logout:'hold'})
  await click('退出登录')
  await tick()
  assert.deepEqual(await calls(),['state','metrics','logout'])
  await release(204)
})

test('过期的登录票不能让随后恢复的密码会话跳过当前密码输入',async t=>{
  const {page,click}=await open(t,true)
  assert.equal(await page.getByRole('button',{name:'设置管理密码'}).count(),0)
  await click('系统信息与密码')
  await click('修改管理密码')
  assert.ok(await page.getByLabel('当前密码').isVisible())
})

test('写入新密码期间不发起轮询，避免新密码生效后的 401 干扰退出',async t=>{
  const {page,click,next,tick,calls,release}=await open(t)
  await click('系统信息与密码')
  await click('修改管理密码')
  for(const label of ['当前密码','新密码','确认新密码']){
    await page.getByLabel(label,{exact:true}).fill('offline-test-only')
  }
  await next({login:'hold'})
  await click('保存并重新登录')
  await tick()
  assert.deepEqual(await calls(),['state','metrics','state','metrics','login'])
  await release(204)
  assert.equal(await page.locator('h1').innerText(),'管理员登录')
})

test('记住登录后重新进入，旧会话迟到的 401 不能清除新会话，当前 401 必须退出',async t=>{
  const {page,click,next,release}=await open(t)
  await next({state:'hold'})
  await click('立即刷新')
  await click('退出登录')
  await page.getByLabel('管理员密码',{exact:true}).fill('offline-test-only')
  await page.getByLabel('在此设备记住登录 7 天').check()
  await click('进入控制台')
  await page.getByText('服务在线',{exact:true}).waitFor()
  await release(401)
  assert.equal(await page.locator('h1').innerText(),'系统概览')
  await next({metrics:401})
  await click('立即刷新')
  assert.equal(await page.locator('h1').innerText(),'管理员登录')
  assert.equal(await page.evaluate(()=>localStorage.getItem('tl-admin-until')),null)
})
