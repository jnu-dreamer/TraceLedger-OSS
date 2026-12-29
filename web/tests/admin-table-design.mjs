// 默认读取常规构建，TL_ADMIN_STATIC 可指定独立构建。TL_TABLE_SHOTS=1 时保存离线样图。
import {after,before,test} from 'node:test'
import assert from 'node:assert/strict'
import {randomBytes} from 'node:crypto'
import {readFileSync} from 'node:fs'
import {fileURLToPath} from 'node:url'
import {chromium} from 'playwright-core'
import {sample} from '../demo/sample.mjs'

const site='https://console.test'
const asset=process.env.TL_ADMIN_STATIC||fileURLToPath(new URL('../../backend/static/',import.meta.url))
const now=Math.floor(Date.now()/1000)
let browser
before(async()=>{
  browser=await chromium.launch({headless:true,
    executablePath:process.env.CHROME_PATH||'C:/Program Files/Google/Chrome/Application/chrome.exe',
    args:['--disable-background-networking','--disable-sync','--host-resolver-rules=MAP * ~NOTFOUND']})
})
after(()=>browser?.close())

// 沿用 admin-table-regression 的网络隔离与登录路径。所有写请求均视为失败，包括取消后误提交。
async function openTable(t,title){
  const {state,metrics}=sample(now)
  state.configured=true
  state.accounts.forEach((account,i)=>account.calls=i)
  const page=await browser.newPage({offline:true,serviceWorkers:'block',locale:'zh-CN',timezoneId:'Asia/Shanghai',
    reducedMotion:'reduce',viewport:{width:1440,height:960}})
  const unexpected=[]
  t.after(async()=>{await page.close();assert.deepEqual(unexpected,[])})
  page.setDefaultTimeout(5000)
  page.on('pageerror',error=>unexpected.push(error.message))
  await page.route('**/*',route=>{
    const req=route.request(),{origin,pathname:p}=new URL(req.url())
    if(origin===site){
      if(p==='/panel/login')return route.fulfill({json:{token:randomBytes(32).toString('hex'),expires:now+1800}})
      if(req.method()==='GET'){
        if(p==='/')return route.fulfill({contentType:'text/html',body:readFileSync(asset+'/index.html')})
        if(/^\/assets\/[a-z0-9_-]+\.(css|js)$/i.test(p))return route.fulfill({
          contentType:p.endsWith('js')?'text/javascript':'text/css',body:readFileSync(asset+p)})
        if(p==='/panel/state')return route.fulfill({json:state})
        if(p==='/panel/metrics')return route.fulfill({json:metrics})
      }
    }
    unexpected.push([req.method(),p])
    return route.abort()
  })
  const button=name=>page.getByRole('button',{name,exact:true})
  const refresh=async trigger=>{
    await Promise.all([page.waitForResponse(site+'/panel/state'),trigger()])
    await page.locator('button[aria-label="立即刷新"]:enabled').waitFor()
  }
  const go=name=>refresh(()=>page.getByRole('navigation').getByRole('button',{name,exact:true}).click())
  let clock=now*1000
  await page.clock.setFixedTime(clock)
  await page.goto(site+'/?admin')
  await page.getByLabel('管理员密码',{exact:true}).fill(randomBytes(18).toString('hex'))
  await refresh(()=>button('进入控制台').click())
  await go(title)
  const poll=()=>refresh(()=>page.clock.setFixedTime(clock+=2000))
  const shot=async name=>{
    if(process.env.TL_TABLE_SHOTS==='1')await page.screenshot({path:'../backend/build/qa/tables132-'+name+'.png',animations:'disabled'})
  }
  return {page,state,metrics,button,poll,go,shot}
}

test('用户筛选和搜索共同计数，重置恢复焦点、保留排序与页长，第三次排序回到默认',async t=>{
  const {page,button,shot}=await openTable(t,'用户管理')
  const table=page.getByRole('table',{name:'用户管理'})
  const query=page.getByRole('searchbox')
  const status=page.getByLabel('用户状态')
  const sort=button('按用户名排序')
  await page.getByLabel('每页条数').selectOption('20')
  await sort.click()
  assert.equal(await table.locator('th[aria-sort]').getAttribute('aria-sort'),'ascending')
  await sort.click()
  assert.equal(await table.locator('th[aria-sort]').getAttribute('aria-sort'),'descending')
  await shot('accounts')
  await button('下一页').click()
  await status.selectOption('paused')
  await query.fill('demo_26')
  await page.getByText('匹配 1 项',{exact:true}).waitFor()
  assert.equal(await table.locator('tbody tr').count(),1)
  assert.equal(await button('签发恢复码').count(),0)
  await query.fill('demo_01')
  await page.getByText('匹配 0 项',{exact:true}).waitFor()
  assert.match(await page.locator('.empty').innerText(),/未找到匹配项/)
  assert.equal(await button('下一页').count(),0)
  await shot('empty')
  await button('重置筛选').press('Enter')
  assert.ok(await query.evaluate(el=>el===document.activeElement))
  assert.equal(await query.inputValue(),'')
  assert.equal(await status.inputValue(),'all')
  assert.equal(await page.getByLabel('每页条数').inputValue(),'20')
  assert.equal(await table.locator('tbody td').first().textContent(),'demo_27')
  await sort.click()
  assert.equal(await table.locator('th[aria-sort]').count(),0)
  assert.equal(await table.locator('tbody td').first().textContent(),'demo_01')
})

test('确认框默认聚焦取消，按键和鼠标取消都不提交，撤销会话可核对登录时间',async t=>{
  const {page,button,go,shot}=await openTable(t,'用户管理')
  const dialog=page.getByRole('dialog')
  const account=button('暂停').first()
  await account.click()
  assert.equal(await page.locator(':focus').innerText(),'取消')
  assert.match(await dialog.innerText(),/demo_01/)
  await page.keyboard.press('Enter')
  await dialog.waitFor({state:'detached'})
  assert.ok(await account.evaluate(el=>el===document.activeElement),'取消后焦点应回到发起操作的按钮')
  await go('设备会话')
  const row=page.locator('tbody tr').first()
  const login=await row.locator('td').nth(2).getAttribute('title')
  await button('撤销').first().click()
  const detail=await dialog.innerText()
  for(const part of ['demo_01','TraceLedger Web',login])assert.ok(detail.includes(part))
  await shot('confirm')
  await button('取消').click()
  await dialog.waitFor({state:'detached'})
  assert.ok(await button('撤销').first().evaluate(el=>el===document.activeElement))
  await go('邀请码')
  await button('撤销').first().click()
  assert.match(await dialog.innerText(),/example0/)
  await page.keyboard.press('Escape')
  await button('签发邀请码').click()
  await button('取消').click()
  await dialog.waitFor({state:'detached'})
})

test('设备分类无匹配和没有设备分别提示，暗色窄屏保留重置和排序',async t=>{
  const {page,state,poll,button,shot}=await openTable(t,'设备会话')
  await page.getByLabel('设备分类').selectOption('web')
  await page.getByText('匹配 13 项',{exact:true}).waitFor()
  await shot('devices')
  await button('切换主题').click()
  await page.setViewportSize({width:390,height:844})
  await page.getByLabel('管理列表排序').selectOption('2')
  await button('升序').click()
  await shot('mobile-dark')
  state.devices=[]
  await poll()
  assert.match(await page.locator('.empty').innerText(),/未找到匹配项/)
  await button('重置筛选').click()
  assert.match(await page.locator('.empty').innerText(),/暂无有效会话/)
  assert.equal(await button('重置筛选').count(),0)
  assert.equal(await button('降序').count(),1)
})

test('网关状态刷新后丢弃过期的暂停确认',async t=>{
  const {page,state,poll,button}=await openTable(t,'AI 网关')
  await button('暂停问答').click()
  await button('确认暂停').waitFor()
  state.paused=true
  await poll()
  await page.getByRole('dialog').waitFor({state:'detached'})
  await button('恢复问答').click()
  await button('取消').click()
})

test('系统信息按组展示，缺失的运行时间和内存不补零，长字段不横向溢出',async t=>{
  const {page,metrics,poll,shot}=await openTable(t,'系统信息')
  for(const name of ['运行环境','主机资源','数据库与存储'])await page.getByRole('heading',{name}).waitFor()
  assert.equal(await page.locator('main dt').count(),12)
  await shot('system')
  metrics.memTotal=metrics.uptime=null
  metrics.arch='a'.repeat(80)
  await poll()
  assert.equal(await page.locator('main dd').getByText('—',{exact:true}).count(),2)
  for(const width of [1440,950,741,390,320]){
    await page.setViewportSize({width,height:844})
    assert.ok(await page.locator('main dl,main dd').evaluateAll(els=>els.every(el=>el.scrollWidth<=el.clientWidth+1)))
  }
})

test('概览、悬停提示和操作详情使用相同的管理员登录方式与账号名称',async t=>{
  const {page,state,go,button}=await openTable(t,'操作日志')
  state.events=['remember','password','admin','web-admin','admin'].map((target,i)=>({
    action:i===4?'panel.password':'panel.login',target,created:now-i
  }))
  await go('系统概览')
  const recent=page.locator('.log-list button')
  const expected=['记住登录 7 天','密码登录','本机登录票','公网登录票','管理员账号']
  assert.deepEqual(await recent.locator('span + span').allTextContents(),expected)
  for(const [i,value] of expected.entries()){
    const row=recent.nth(i)
    assert.equal(await row.locator('span + span').getAttribute('title'),value)
    await row.click()
    const dialog=page.getByRole('dialog',{name:'操作详情'})
    assert.equal(await dialog.locator('dd').nth(1).textContent(),value)
    assert.equal(await dialog.locator('dt').nth(1).textContent(),i===4?'对象':'登录方式')
    await button('关闭').click()
  }
})

test('日志按可见的中文方式搜索，账号同名时仍按原用户名查找',async t=>{
  const {page,state,poll}=await openTable(t,'操作日志')
  state.events=[
    {action:'panel.login',target:'remember',created:now},
    {action:'panel.login',target:'password',created:now-1},
    {action:'account.login',target:'remember',created:now-2},
    {action:'account.pause',target:'password',created:now-3}
  ]
  await poll()
  const query=page.getByRole('searchbox'),kind=page.getByLabel('事件类型')
  const targets=page.locator('tbody td:last-child')
  await kind.selectOption('panel')
  for(const [term,expected] of [['记住登录',['记住登录 7 天']],['密码登录',['密码登录']],['remember',[]],['password',[]]]){
    await query.fill(term)
    assert.deepEqual(await targets.allTextContents(),expected)
    if(expected.length)assert.equal(await targets.first().getAttribute('title'),expected[0])
  }
  await kind.selectOption('account')
  assert.equal(await kind.locator('option:checked').textContent(),'账号操作')
  assert.deepEqual(await targets.allTextContents(),['password'])
  await query.fill('REMEMBER')
  assert.deepEqual(await targets.allTextContents(),['remember'])
})

test('未知登录方式与空目标不暴露内部标识，邀请编号在两张表中保持原值',async t=>{
  const {page,state,poll,go,button}=await openTable(t,'操作日志')
  state.events=[
    {action:'panel.login',target:'future-method',created:now},
    {action:'panel.logout',target:'',created:now-1},
    {action:'invite.create',target:'password',created:now-2},
    {action:'invite.revoke',target:'',created:now-3}
  ]
  await poll()
  const targets=page.locator('tbody td:last-child')
  assert.deepEqual(await targets.allTextContents(),['未知登录方式','—','password','—'])
  await go('邀请码')
  await button('邀请记录').click()
  assert.deepEqual(await targets.allTextContents(),['password','—'])
  await page.getByRole('searchbox').fill('password')
  assert.deepEqual(await targets.allTextContents(),['password'])
})

test('未识别的管理操作和缺失的目标使用占位，不能把新协议字段当作用户名',async t=>{
  const {page,state,poll}=await openTable(t,'操作日志')
  state.events=[
    {action:'panel.future',target:'internal',created:now},
    {action:'panel.login',target:'',created:now-1},
    {action:'device.revoke',target:'admin',created:now-2},
    {action:'recovery.admin',target:'password',created:now-3}
  ]
  await poll()
  assert.deepEqual(await page.locator('tbody td:nth-child(2)').allTextContents(),
    ['其他操作','管理员登录','撤销设备','管理员签发恢复码'])
  assert.deepEqual(await page.locator('tbody td:last-child').allTextContents(),['—','—','admin','password'])
})

test('窄屏长关联对象换行，按事件筛选后可以重置',async t=>{
  const {page,state,poll,button}=await openTable(t,'操作日志')
  state.events[1].target='W'.repeat(128)
  await poll()
  await page.getByLabel('事件类型').selectOption('invite')
  await page.getByText('匹配 2 项',{exact:true}).waitFor()
  for(const width of [1440,1024,741,390,320]){
    await page.setViewportSize({width,height:844})
    assert.deepEqual(await page.locator('.managed .scroll,.managed .tools,tbody td').evaluateAll(
      els=>els.filter(el=>el.scrollWidth>el.clientWidth+1).map(el=>el.dataset.caption||el.className)),[])
  }
  await button('重置筛选').click()
  assert.equal(await page.locator('tbody tr').count(),state.events.length)
})

test('窄屏账号行与排序控件完整可读，非状态字段与状态文字同名时保持普通文本',async t=>{
  const {page,state,poll,button,shot}=await openTable(t,'用户管理')
  state.accounts[0].username='正常'
  await poll()
  await page.setViewportSize({width:390,height:844})
  await page.getByLabel('管理列表排序').selectOption('5')
  await button('升序').click()
  await shot('accounts-mobile')
  await button('降序').click()
  await page.getByLabel('用户状态').selectOption('active')
  assert.equal(await page.locator('tbody tr').first().locator('.row-status').count(),1)
  await page.setViewportSize({width:320,height:740})
  assert.ok(await page.locator('.tools select').evaluateAll(els=>els.every(el=>{
    const canvas=document.createElement('canvas').getContext('2d')
    canvas.font=getComputedStyle(el).font
    return canvas.measureText(el.selectedOptions[0].textContent).width+30<=el.clientWidth
  })),'必须留出选择器箭头宽度')
})

test('备份按原始字节数排序，搜索可重置，管理员只能查看元数据',async t=>{
  const {page,state,poll,button,shot}=await openTable(t,'备份存储')
  await button('按密文大小排序').click()
  await button('按密文大小排序').click()
  await shot('backups')
  state.versions=[
    {username:'demo_kib',created:now,bytes:900*1024},
    {username:'demo_mib',created:now-60,bytes:2*1024*1024}
  ]
  await poll()
  const table=page.getByRole('table',{name:'备份存储'})
  assert.deepEqual(await table.locator('tbody td:first-child').allTextContents(),['demo_mib','demo_kib'])
  assert.equal(await table.locator('tbody button').count(),0)
  await page.getByRole('searchbox').fill('demo_kib')
  assert.equal(await table.locator('tbody tr').count(),1)
  await button('重置筛选').click()
  assert.equal(await table.locator('tbody tr').count(),2)
})

test('同一标识的会话更换设备后需重新核对，长设备名称在窄屏确认框完整换行',async t=>{
  const {page,state,poll,button}=await openTable(t,'设备会话')
  const dialog=page.getByRole('dialog')
  await button('撤销').first().click()
  state.devices[0].device='W'.repeat(48)
  await poll()
  await dialog.waitFor({state:'detached'})
  assert.match(await page.getByRole('status').innerText(),/记录已变更/)
  await page.setViewportSize({width:320,height:740})
  await button('撤销').first().click()
  assert.ok((await dialog.innerText()).includes(state.devices[0].device))
  assert.ok(await dialog.evaluate(el=>el.scrollWidth<=el.clientWidth+1))
  await button('取消').click()
})
