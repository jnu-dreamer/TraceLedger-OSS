// 在 web 下构建后运行 node --test tests/admin-table-regression.mjs。可用 TL_ADMIN_STATIC 指向独立构建。
import {after,before,test} from 'node:test'
import assert from 'node:assert/strict'
import {randomBytes} from 'node:crypto'
import {readFileSync} from 'node:fs'
import {fileURLToPath} from 'node:url'
import {chromium} from 'playwright-core'

const site='https://console.test'
const asset=process.env.TL_ADMIN_STATIC||fileURLToPath(new URL('../../backend/static/',import.meta.url))
const now=Math.floor(Date.now()/1000)
const metrics={cpu:12,cores:4,memUsed:100,memTotal:200,diskUsed:100,diskTotal:200,
  api:{requests:0,clientErrors:0,serverErrors:0,p95Ms:null},apiTimeline:[],age:120,uptime:3600,
  platform:'Linux',arch:'x86_64',dbBytes:1024,sqlite:'3.x',python:'3.13',history:[]}
let browser
before(async()=>{
  browser=await chromium.launch({headless:true,
    executablePath:process.env.CHROME_PATH||'C:/Program Files/Google/Chrome/Application/chrome.exe',
    args:['--disable-background-networking','--disable-sync','--host-resolver-rules=MAP * ~NOTFOUND']})
})
after(()=>browser?.close())

async function openTable(t,title='用户管理'){
  const accounts=Array.from({length:26},(_,i)=>({id:26-i,username:i?'demo_'+(26-i):'W'.repeat(32),paused:i>=23?1:0,calls:i}))
  const state={version:'1.3.0',configured:true,paused:false,accounts,events:[],versions:[],
    invites:[{id:'1234567890abcdef',expires:now+3600}],
    devices:[{id:'abc123',username:accounts[0].username,device:'W'.repeat(48),created:now-60,expires:now+3600}]}
  const page=await browser.newPage({offline:true,serviceWorkers:'block',locale:'zh-CN',timezoneId:'Asia/Shanghai',
    reducedMotion:'reduce',viewport:{width:1440,height:960}})
  const unexpected=[],writes=[]
  t.after(async()=>{await page.close();assert.deepEqual(unexpected,[])})
  page.setDefaultTimeout(4000)
  page.on('pageerror',error=>unexpected.push(error.message))
  await page.route('**/*',route=>{
    const req=route.request(),{origin,pathname:p}=new URL(req.url())
    if(origin===site){
      if(p==='/')return route.fulfill({contentType:'text/html',body:readFileSync(asset+'/index.html')})
      if(/^\/assets\/[a-z0-9_-]+\.(css|js)$/i.test(p))return route.fulfill({
        contentType:p.endsWith('js')?'text/javascript':'text/css',body:readFileSync(asset+p)})
      if(p==='/panel/login')return route.fulfill({json:{token:randomBytes(32).toString('hex'),expires:now+1800}})
      if(p==='/panel/state')return route.fulfill({json:state})
      if(p==='/panel/metrics')return route.fulfill({json:metrics})
      if(/^\/panel\/accounts\/\d+$/.test(p)&&req.method()==='POST'){
        writes.push([p,req.postDataJSON()])
        return route.fulfill({status:204})
      }
    }
    unexpected.push(p)
    return route.abort()
  })
  const button=name=>page.getByRole('button',{name,exact:true})
  // 只推进 Date.now()，让应用自己的定时器发起刷新，等两份响应都渲染完再断言。
  let clock=now*1000
  await page.clock.setFixedTime(clock)
  async function refresh(trigger){
    await Promise.all([page.waitForResponse(site+'/panel/state'),trigger()])
    await page.locator('button[aria-label="立即刷新"]:enabled').waitFor()
  }
  await page.goto(site+'/?admin')
  await page.getByLabel('管理员密码',{exact:true}).fill(randomBytes(18).toString('hex'))
  await refresh(()=>button('进入控制台').click())
  await refresh(()=>page.getByRole('navigation').getByRole('button',{name:title,exact:true}).click())
  assert.equal(await page.getByLabel('自动刷新').inputValue(),'2')
  const poll=()=>refresh(()=>page.clock.setFixedTime(clock+=2000))
  const names=()=>page.locator('tbody tr td:first-child').allTextContents()
  return {page,state,button,poll,names,writes}
}

test('两秒轮询保留搜索、状态、排序和页长，末页缩减时回退并按正确账号提交',async t=>{
  const {page,state,button,poll,names,writes}=await openTable(t)
  await page.getByRole('searchbox').fill('demo_')
  await page.getByLabel('用户状态').selectOption('active')
  await page.getByLabel('每页条数').selectOption('20')
  await button('按用户名排序').click()
  await button('下一页').click()
  assert.deepEqual(await names(),['demo_24','demo_25'])
  state.accounts[2].paused=1
  await poll()
  assert.deepEqual(await names(),['demo_25'])
  await button('暂停').click()
  state.accounts[3].paused=1
  await poll()
  assert.equal(await page.getByLabel('每页条数').inputValue(),'20')
  assert.equal((await names()).length,20)
  assert.equal((await names())[0],'demo_4')
  assert.match(await page.getByRole('dialog').innerText(),/demo_25/)
  await button('确认暂停').click()
  await page.getByRole('dialog').waitFor({state:'detached'})
  assert.deepEqual(writes,[['/panel/accounts/25',{paused:true}]])
})

test('按住空格时账号从正常变暂停，松开不能触发反向操作',async t=>{
  const {page,state,button,poll}=await openTable(t)
  await button('暂停').first().focus()
  await page.keyboard.down('Space')
  state.accounts[0].paused=1
  await poll()
  assert.equal(await page.locator('tbody tr').first().getByRole('button',{name:'恢复',exact:true}).count(),1)
  await page.keyboard.up('Space')
  assert.deepEqual(await page.getByRole('dialog').allTextContents(),[])
})

for(const [title,action,expire] of [
  ['用户管理','暂停',s=>s.accounts[0].paused=1],
  ['设备会话','撤销',s=>s.devices=[]],
  ['邀请码','撤销',s=>s.invites=[]]
])test(title+'刷新后目标失效，不能再提交旧确认',async t=>{
  const {page,state,button,poll,writes}=await openTable(t,title)
  await button(action).first().click()
  await page.getByRole('dialog').waitFor()
  expire(state)
  await poll()
  assert.equal(await button('确认'+action).count(),0)
  assert.match(await page.getByRole('status').innerText(),/记录已变更/)
  assert.deepEqual(writes,[])
})

test('刷新移除今日 AI 列时不应继续按隐藏值排序',async t=>{
  const {page,state,button,poll,names}=await openTable(t)
  await button('按今日 AI排序').click()
  await button('按今日 AI排序').click()
  assert.equal((await names())[0],'demo_1')
  state.configured=false
  await poll()
  assert.equal(await button('按今日 AI排序').count(),0)
  assert.equal((await names())[0],state.accounts[0].username)
})

test('窄屏重新选择排序列从升序开始',async t=>{
  const {page,button,names}=await openTable(t)
  await page.setViewportSize({width:390,height:844})
  const order=page.getByLabel('管理列表排序')
  await order.selectOption('5')
  await button('升序').click()
  await order.selectOption('-1')
  await order.selectOption('0')
  assert.equal((await names())[0],'demo_1')
})

test('窄屏 Tab 跳过隐藏的桌面表头',async t=>{
  const {page,button}=await openTable(t)
  await page.setViewportSize({width:390,height:844})
  await page.getByLabel('管理列表排序').focus()
  await page.keyboard.press('Tab')
  assert.ok(await button('暂停').first().evaluate(el=>el===document.activeElement))
})

for(const title of ['用户管理','设备会话'])test(title+'的长字段与操作列互不遮挡',async t=>{
  const {page}=await openTable(t,title)
  for(const width of [320,390,740,741,760,780,820,899,900,920,960,990,1024,1051,1180,1440,1920]){
    await page.setViewportSize({width,height:900})
    // 等待侧栏收展后复查实际可用宽度。
    if(width===899||width===900)await page.waitForTimeout(260)
    const overlap=await page.locator('tbody tr').first().evaluate(row=>{
      const action=row.querySelector('.row-actions').getBoundingClientRect()
      return [...row.querySelectorAll('td:not(.row-actions)')].filter(td=>{
        const r=td.getBoundingClientRect()
        return r.bottom>action.top+1&&r.right>action.left+1
      }).map(td=>td.dataset.caption)
    })
    assert.deepEqual(overlap,[],title+' '+width+'px')
    const clipped=await page.locator('.managed .scroll,.managed .tools,.managed .pages,tbody tr:first-child td')
      .evaluateAll(els=>els.filter(el=>el.scrollWidth>el.clientWidth+1).map(el=>el.dataset.caption||el.className))
    assert.deepEqual(clipped,[],title+' '+width+'px 内容溢出')
  }
})
