import {test} from 'node:test'
import assert from 'node:assert/strict'
import {pathToFileURL} from 'node:url'
import {chromium} from 'playwright-core'

test('离线控制台对比页的三套布局与四种负载场景',{timeout:90000},async t=>{
  const root='../backend/build/qa'
  const browser=await chromium.launch({headless:true,
    executablePath:process.env.CHROME_PATH||'C:/Program Files/Google/Chrome/Application/chrome.exe'})
  t.after(()=>browser.close())
  const page=await browser.newPage({offline:true,serviceWorkers:'block',locale:'zh-CN'})
  page.setDefaultTimeout(3600)
  const problems=[]
  page.on('request',r=>{if(!r.url().startsWith('file:'))problems.push('出现网络请求')})
  page.on('pageerror',e=>problems.push(e.message.slice(0,120)))
  page.on('console',e=>{if(e.type()==='error')problems.push(e.text().slice(0,120))})
  await page.goto(pathToFileURL(process.env.TL_LAB||root+'/console-lab.html').href)
  const click=async name=>page.getByRole('button',{name,exact:true}).first().click()
  const choose=async label=>page.getByLabel('模拟场景').selectOption(label)
  const shot=async title=>page.screenshot({path:root+'/'+title+'.png',animations:'disabled'})
  for(const width of [1440,1080,920,768,390,320]){
    await page.setViewportSize({width,height:width>=900?960:844})
    for(const [i,design] of ['A','B','C'].entries()){
      await page.locator('.versions button').nth(i).click()
      await choose('常规')
      await page.waitForTimeout(260)
      if(width===1440||width===390)await shot('lab'+design+width)
      for(const scene of ['常规','高负载','无请求','采样中']){
        await choose(scene)
        await page.getByText('主机资源',{exact:true}).waitFor()
        assert.equal(await page.getByRole('meter').count(),scene==='采样中'?1:3)
        if(scene==='高负载')assert.equal(await page.locator('.dial.warn').count(),2)
        const overflow=await page.evaluate(()=>document.documentElement.scrollWidth-innerWidth)
        if(overflow>1)problems.push([design,width,scene,overflow])
        if(i===1&&scene==='高负载'&&width===1440)await shot('labLoad131')
      }
      await choose('常规')
      if(i===0){
        await click('查看用户管理')
        await page.getByRole('searchbox').fill('demo_0')
        await page.getByRole('button',{name:'暂停',exact:true}).first().click()
        await page.getByRole('dialog').waitFor()
        assert.ok(await page.getByRole('button',{name:'确认暂停'}).isDisabled())
        await click('取消')
        await click('返回概览')
      }else{
        await click('操作日志')
        await page.getByRole('dialog').getByRole('searchbox').fill('demo_0')
        await click('关闭')
      }
      if(i<2){
        await click('网络流量');await click('1 分钟');await click('账本接口')
      }else{
        await page.locator('.chooser button').nth(1).click()
        assert.equal(await page.locator('tbody tr').count(),10)
        await page.locator('.chooser button').first().click()
      }
      await click('切换样本')
      await page.evaluate(()=>scrollTo(0,0))
    }
  }
  assert.deepEqual(problems,[])
})
