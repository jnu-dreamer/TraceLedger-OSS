// 先运行 npm run build。用离线请求拦截提供虚构的状态数据，截图和日志不含线上账号。
import {test} from 'node:test'
import {sample} from '../demo/sample.mjs'
import assert from 'node:assert/strict'
import {readFileSync,mkdirSync} from 'node:fs'
import {randomBytes} from 'node:crypto'
import {chromium} from 'playwright-core'

const site='https://console.test'
const asset='../backend/static'
const dest='../backend/build/qa'
const now=Math.floor(Date.now()/1000)
const {state,metrics}=sample(now)

test('控制台通过本地样例验证趋势、筛选、分页和窄屏布局',{timeout:90000},async t=>{
  const browser=await chromium.launch({headless:true,
    executablePath:process.env.CHROME_PATH||'C:/Program Files/Google/Chrome/Application/chrome.exe',
    args:['--disable-background-networking','--disable-sync','--host-resolver-rules=MAP * ~NOTFOUND']})
  t.after(()=>browser.close())
  const page=await browser.newPage({offline:true,serviceWorkers:'block',viewport:{width:1440,height:960},locale:'zh-CN',timezoneId:'Asia/Shanghai'})
  page.setDefaultTimeout(4500)
  const unexpected=[]
  page.on('pageerror',e=>unexpected.push(e.message.slice(0,160)))
  await page.route('**/*',route=>{
    const u=new URL(route.request().url()),p=u.pathname
    if(u.origin===site){
      if(p==='/')return route.fulfill({contentType:'text/html',body:readFileSync(asset+'/index.html')})
      if(/^\/assets\/[a-z0-9_-]+\.(css|js)$/i.test(p))return route.fulfill({
        contentType:p.endsWith('js')?'text/javascript':'text/css',body:readFileSync(asset+p)})
      if(p==='/panel/login')return route.fulfill({json:{token:randomBytes(32).toString('hex'),expires:now+1800}})
      if(p==='/panel/state')return route.fulfill({json:state})
      if(p==='/panel/metrics')return route.fulfill({json:metrics})
    }
    unexpected.push(p);return route.abort()
  })
  const click=name=>page.getByRole('button',{name,exact:true}).first().click()
  const size=async(width,height=844)=>{
    await page.setViewportSize({width,height})
    await page.waitForTimeout(300)
    assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1),'布局超宽 '+width)
  }
  mkdirSync(dest,{recursive:true})
  const shot=async name=>{
    await page.waitForTimeout(350)
    await page.screenshot({path:dest+'/'+name+'.png',animations:'disabled',fullPage:false})
  }
  await page.goto(site+'/?admin')
  await page.getByLabel('管理员密码',{exact:true}).fill(randomBytes(18).toString('hex'))
  await click('进入控制台')
  await page.getByRole('heading',{name:'系统概览'}).waitFor()
  await page.getByRole('img',{name:'账本接口请求与错误趋势'}).waitFor()
  await page.locator('.chart svg').waitFor()
  await shot('console131')
  await click('响应耗时')
  await page.getByRole('img',{name:'账本接口响应耗时趋势'}).waitFor()
  await click('切换主题')
  await shot('consoleDark131')
  await click('网络流量')
  await click('10 分钟')
  await click('切换主题')
  await click('账本接口')
  for(const w of [320,390,740,820,930,1024,1180,1280,1536]){
    await size(w)
    if(w===390)await shot('consolePhone131')
  }
  await size(1440,960)
  await click('查看用户管理')
  assert.equal(await page.locator('tbody tr').count(),10)
  await page.getByLabel('每页条数').selectOption('20')
  await click('下一页')
  assert.equal(await page.locator('tbody tr').count(),7)
  await page.getByLabel('用户状态').selectOption('paused')
  assert.equal(await page.locator('tbody tr').count(),2)
  await page.getByLabel('用户状态').selectOption('all')
  await page.getByLabel('每页条数').selectOption('10')
  await click('按已用空间排序')
  await click('按已用空间排序')
  await shot('operatorAccounts131')
  await size(390)
  await shot('operatorAccountsMobile131')
  await size(1440,960)
  await click('设备会话')
  await page.getByLabel('设备分类').selectOption('web')
  assert.equal(await page.locator('tbody').getByText('Android QA').count(),0)
  await click('操作日志')
  await page.getByLabel('事件类型').selectOption('invite')
  assert.equal(await page.locator('tbody tr').count(),2)
  await click('系统信息')
  await page.getByRole('heading',{name:'运行环境'}).waitFor()
  assert.deepEqual(unexpected,[])
})
