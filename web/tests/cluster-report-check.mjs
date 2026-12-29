/** 先运行 cluster-report.mjs，再用禁止联网的浏览器核对对照页。 */
import assert from 'node:assert/strict'
import {pathToFileURL,fileURLToPath} from 'node:url'
import {chromium} from 'playwright-core'
const file=fileURLToPath(new URL('../../backend/build/qa/cluster-compare.html',import.meta.url))
const url=pathToFileURL(file).href
const browser=await chromium.launch({headless:true,executablePath:process.env.CHROME_PATH||'C:/Program Files/Google/Chrome/Application/chrome.exe',args:['--disable-background-networking','--no-first-run','--no-proxy-server','--disable-sync']})
try{
 const errors=[]
 for(const [width,height] of [[1440,960],[390,844],[320,710]]){
  const page=await browser.newPage({viewport:{width,height},offline:true})
  page.setDefaultTimeout(3100)
  page.on('pageerror',e=>errors.push(e.message))
  page.on('console',m=>{if(m.type()==='error')errors.push(m.text().slice(0,160))})
  page.on('request',r=>{if(!r.url().startsWith('file:'))errors.push('external request')})
  await page.goto(url)
  assert.deepEqual(errors,[])
  assert.equal(await page.locator('#n').textContent(),'12 笔')
  assert.equal(await page.locator('.current .band').count(),2)
  assert.equal(await page.locator('article:first-child .band').count(),3)
  assert.equal(await page.locator('#sum').textContent(),'¥375.50')
  await page.screenshot({path:fileURLToPath(new URL('../../backend/build/qa/report-'+width+'.png',import.meta.url))})
  const fits=async()=>assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1),'horizontal overflow '+width)
  await fits()
  await page.locator('.current summary').click()
  assert.ok((await page.locator('.current details').textContent()).includes('3.00'))
  for(const [label,count] of [['安卓演示账本',3],['只差一分',1],['小额居多',3],['三档消费',3],['价格接近',1],['不足九笔',0],['偶发大额',2]]){
   await page.getByRole('button',{name:label}).click()
   assert.equal(await page.locator('.current .band').count(),count)
   if(label==='安卓演示账本'){
     assert.equal(await page.locator('#sum').textContent(),'¥313.00')
     assert.ok((await page.locator('.current .band').last().textContent()).includes('¥189.00'))
     assert.ok((await page.locator('.current .kpis').textContent()).includes('55.25'))
   }
   await fits()
  }
  await page.getByRole('button',{name:'修改金额'}).click()
  const entry=page.locator('#amounts')
  for(const raw of ['-3,4','100.234','1e7','0.00','', '<img src=x>']){
    await entry.fill(raw)
    await page.locator('#apply').click()
    assert.ok(await page.locator('#error').textContent())
    assert.equal(await page.locator('#n').textContent(),'12 笔')
  }
  await entry.fill('1，1，1，2，2，2，72.20，60，80')
  await page.locator('#apply').click()
  assert.equal(await page.locator('#n').textContent(),'9 笔')
  assert.equal(await page.locator('#sum').textContent(),'¥221.20')
  await fits()
  await entry.fill(Array(1000).fill('999999999.99 400000000.33').join(' '))
  await page.locator('#apply').click()
  await fits()
  await page.close()
  console.log('Offline interactions passed at '+width+'px')
 }
 assert.deepEqual(errors,[])
}finally{await browser.close()}
