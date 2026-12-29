// 在 web 目录运行 node tests/sync-browser.mjs。仅使用本机隔离库及临时构建。
import test from 'node:test'
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { createCipheriv,createDecipheriv,pbkdf2Sync,randomBytes } from 'node:crypto'
import { once } from 'node:events'
import { mkdirSync,mkdtempSync,realpathSync,rmSync,writeFileSync } from 'node:fs'
import { createServer } from 'node:net'
import { tmpdir } from 'node:os'
import { dirname,join,resolve } from 'node:path'
import { createInterface } from 'node:readline'
import { setTimeout as delay } from 'node:timers/promises'
import { fileURLToPath } from 'node:url'
import { parse,stringify } from 'lossless-json'
import { chromium } from 'playwright-core'
import { build } from 'vite'
import vue from '@vitejs/plugin-vue'

const web=fileURLToPath(new URL('../',import.meta.url))
const backend=resolve(web,'../backend')
const dest=join(backend,'build/qa/sync-browser')
const origin='http://127.0.0.1:18661'
const username='qa_user',password=randomBytes(24).toString('hex'),secret=randomBytes(24).toString('hex')
const prefix='TraceLedger-v1:',accountId=9007199254740993n
const viewport={width:1440,height:986}

// 用 Node 独立生成 Android v1 信封，末尾再解密验证网页写出的完整行。
function encrypt(payload){
  const salt=randomBytes(16),iv=randomBytes(12)
  const aes=createCipheriv('aes-256-gcm',pbkdf2Sync(secret,salt,600000,32,'sha256'),iv)
  aes.setAAD(Buffer.from(prefix))
  return prefix+Buffer.concat([salt,iv,aes.update(stringify(payload),'utf8'),aes.final(),aes.getAuthTag()]).toString('base64')
}
function decrypt(blob){
  assert.ok(blob.startsWith(prefix))
  const bytes=Buffer.from(blob.slice(prefix.length),'base64')
  const aes=createDecipheriv('aes-256-gcm',pbkdf2Sync(secret,bytes.subarray(0,16),600000,32,'sha256'),bytes.subarray(16,28))
  aes.setAAD(Buffer.from(prefix))
  aes.setAuthTag(bytes.subarray(-16))
  const json=Buffer.concat([aes.update(bytes.subarray(28,-16)),aes.final()]).toString('utf8')
  return parse(json,null,s=>/^-?\d+$/.test(s)?BigInt(s):Number(s))
}

function sample(){
  const exportedAt=Date.now(),local=new Date(exportedAt+8*3600000)
  const year=local.getUTCFullYear(),month=local.getUTCMonth()
  const start=Date.UTC(year,month,1,-8)
  // 尽量用白天的交易时间。月初没有足够天数时，把样本均匀放到当日已过时段。
  const day=86400000,elapsed=exportedAt-start
  const purchasedAt=i=>start+(elapsed<day?Math.floor(elapsed*(i+1)/13):
    Math.floor(Math.floor(elapsed/day)*i/12)*day+(9*60+i*40)*60000)
  const transaction=(id,amountCents,categoryId,merchant,occurredAt)=>({
    id,amountCents,type:categoryId===5?'INCOME':'EXPENSE',categoryId,accountId,
    targetAccountId:null,linkedTransactionId:null,merchant,note:'',tagsCsv:'校园',
    occurredAt,status:'CONFIRMED',sourceChannel:'MANUAL',dedupFingerprint:'',mergeConfidence:1,affectsBalance:true
  })
  const purchases=[
    [1880,1,'校园食堂'],[2320,2,'城市公交'],[450,2,'共享单车'],[12200,3,'教材中心'],
    [3800,4,'校园超市'],[1600,1,'早餐铺'],[1080,1,'茶饮店'],[7250,4,'生活用品店'],
    [2600,2,'地铁充值'],[3200,1,'面馆'],[4800,1,'校园餐厅'],[9600,4,'校园商店']
  ]
  return {schemaVersion:1,exportedAt,
    accounts:[{id:accountId,name:'校园卡',type:'CAMPUS_CARD',balanceCents:237650,cardLast4:null,
      creditLimitCents:null,billingDay:null,repaymentDay:null,isArchived:false}],
    categories:['餐饮','交通','学习','日用','收入'].map((name,i)=>({id:i+1,name,type:i===4?'INCOME':'EXPENSE',
      iconKey:['dining','transport','study','shopping','income'][i],sortOrder:i+1,isSystem:true})),
    budgets:[{id:1,categoryId:null,limitCents:120000}],captureTraces:[],merchantRules:[],recurringBills:[],
    transactions:[
      ...[42800,51200,38500,67800,56200].map((amount,i)=>transaction(i+1,amount,1,'往月记录',Date.UTC(year,month-5+i,10))),
      transaction(1000,180000,5,'生活费',start),
      ...purchases.map(([amount,category,name],i)=>transaction(1013+i,amount,category,name,purchasedAt(i)))
    ]}
}

async function localApi(path,token,body,status=200){
  const res=await fetch(origin+path,{method:body?'POST':'GET',redirect:'error',signal:AbortSignal.timeout(10000),
    headers:{...(token?{Authorization:'Bearer '+token}:{}),...(body?{'Content-Type':'application/json'}:{})},
    body:body?JSON.stringify(body):undefined})
  assert.equal(res.status,status,path+' 返回的状态码异常')
  return res.json()
}

async function startServer(cleanups,folder){
  const probe=createServer()
  probe.listen(18661,'127.0.0.1')
  await once(probe,'listening')
  await new Promise(done=>probe.close(done))
  // 仅调整本次子进程的静态目录，直接运行原 tests/serve.py，保留真实路由、响应头和鉴权。
  const python=process.env.TEST_PYTHON||join(backend,'build/venv/Scripts/python.exe')
  const launcher=[
    'import runpy, sys, pathlib',
    'sys.path.insert(0, sys.argv[1])',
    'import panel',
    'panel.WEB = pathlib.Path(sys.argv[2])',
    'runpy.run_path(sys.argv[3], run_name="__main__")'
  ].join('\n')
  const server=spawn(python,['-I','-B','-c',launcher,backend,join(folder,'static'),join(web,'tests/serve.py')],{
    cwd:folder,windowsHide:true,stdio:['ignore','pipe','inherit'],
    env:{...process.env,TEMP:folder,TMP:folder,TMPDIR:folder,TL_AI_KEY:'',TL_DB:join(folder,'test.db')}
  })
  const stopped=once(server,'close')
  cleanups.push(async()=>{
    if(server.exitCode===null)server.kill()
    await stopped
  })
  const lines=createInterface({input:server.stdout})
  const line=await Promise.race([once(lines,'line').then(([value])=>value),stopped.then(()=>null)])
  lines.close()
  const invite=line?.split(' ')[1]
  assert.ok(invite?.length===27,'临时实例未生成邀请码')
  let reason
  for(let i=0;i<60;i++){
    assert.equal(server.exitCode,null,'本地实例已停止')
    const health=await localApi('/healthz').catch(e=>{reason=e.cause?.code;return null})
    if(health?.service==='TraceLedger'&&!health.advice)return invite
    await delay(100)
  }
  throw Error('隔离实例未就绪，请检查本机 18661 端口及回环访问权限'+(reason?' · '+reason:''))
}

const click=(scope,name)=>scope.getByRole('button',{name,exact:true}).click()
const see=(scope,text)=>scope.getByText(text,{exact:true}).waitFor()
const version=(page,n)=>see(page,'加密同步账本 · 第 '+n+' 版')

async function device(browser,errors){
  const page=await browser.newPage({viewport,locale:'zh-CN',timezoneId:'Asia/Shanghai',serviceWorkers:'block'})
  page.setDefaultTimeout(9000)
  page.on('pageerror',e=>errors.push(e.name))
  const traffic=[]
  await page.route('**/*',route=>{
    const req=route.request(),url=new URL(req.url())
    if(url.origin!==origin){
      errors.push('出现第三方请求')
      return route.abort()
    }
    if(url.pathname==='/v1/sync'){
      traffic.push(req.method()+url.search)
      if(req.method()==='POST'){
        const body=req.postDataJSON()
        if(url.search||Object.keys(body).sort().join()!=='base,blob,kind'||body.kind!=='delta'||
          !/^TraceLedger-v1:[A-Za-z0-9+/]+=*$/.test(body.blob))errors.push('增量请求格式异常')
      }
    }
    if((req.postData()||'').includes(secret)||url.href.includes(secret))errors.push('同步密码泄露')
    return route.continue()
  })
  await page.goto(origin+'/')
  await click(page,'返回个人账本')
  await page.getByLabel('用户名',{exact:true}).fill(username)
  await page.getByLabel('登录密码',{exact:true}).fill(password).catch(()=>{throw Error('登录密码输入失败')})
  await click(page,'登录账本')
  await page.getByLabel('同步密码',{exact:true}).fill(secret).catch(()=>{throw Error('同步密码输入失败')})
  await click(page,'打开同步账本')
  await version(page,1)
  await see(page.locator('.gauges'),'¥ 507.80')
  await page.getByText(/按金额分成 3 组，偏高支出 0 笔/).waitFor()
  return {page,traffic}
}

async function edit(page,merchant,amount,note,rename){
  const row=page.locator('.bills tbody tr').filter({hasText:merchant})
  await click(row,'编辑')
  const dialog=page.getByRole('dialog',{name:'编辑交易'})
  await dialog.getByLabel('金额（元）').fill(amount)
  if(rename){
    await dialog.getByLabel('商户').fill(rename)
    await dialog.getByLabel('分类').selectOption({label:'学习'})
  }
  await dialog.getByLabel('备注').fill(note)
  if(rename){
    await page.keyboard.press('Escape')
    await click(page,'继续编辑')
    assert.equal(await dialog.getByLabel('备注').inputValue(),note)
    assert.equal(await dialog.getByLabel('商户').inputValue(),rename)
  }
  if(amount==='198.00'){
    mkdirSync(dest,{recursive:true})
    writeFileSync(join(dest,'web-edit.png'),await screenshot(page))
  }
  await click(dialog,'应用到草稿')
  await dialog.waitFor({state:'hidden'})
  await see(page.locator('.bills tbody tr').filter({hasText:rename||merchant}),'¥ '+amount)
}

async function save(page,base,status=200){
  const [reply]=await Promise.all([
    page.waitForResponse(r=>r.url()===origin+'/v1/sync'&&r.request().method()==='POST'),
    click(page,'加密保存')
  ])
  assert.equal(reply.request().postDataJSON().base,base)
  assert.equal(reply.status(),status)
  if(status===200)await version(page,base+1)
}

async function refresh(page,after,revision){
  const [reply]=await Promise.all([
    page.waitForResponse(r=>r.url()===origin+'/v1/sync?after='+after),
    click(page,'刷新最新')
  ])
  assert.equal(reply.status(),200)
  const log=await reply.json()
  assert.equal(log.revision,revision)
  assert.deepEqual(log.entries.map(e=>e.revision),Array.from({length:revision-after},(_,i)=>after+i+1))
  await version(page,revision)
  await page.getByRole('button',{name:'刷新最新'}).waitFor()
}

async function screenshot(page){
  await page.bringToFront()
  await page.locator('.toast').waitFor({state:'hidden'})
  await page.mouse.move(1,1)
  await page.evaluate(()=>document.fonts.ready)
  assert.equal(await page.locator('input[type=password],code').count(),0)
  assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1))
  await page.context().setOffline(true)
  try{
    // 即便测试用户名也不写进课程截图。保持页面原始桌面布局，仅截取当前视口。
    const png=await page.screenshot({animations:'disabled',fullPage:false,style:'.who{visibility:hidden!important}'})
    assert.equal(png.readUInt32BE(16),viewport.width)
    assert.equal(png.readUInt32BE(20),viewport.height)
    return png
  }finally{await page.context().setOffline(false)}
}

test('真实 Chrome 双端编辑、增量刷新、409 冲突选择与加密回写', {timeout:120000},async t=>{
  const parent=realpathSync(tmpdir()),folder=mkdtempSync(join(parent,'traceledger-sync-'))
  const cleanups=[]
  t.after(async()=>{
    for(const cleanup of cleanups.reverse())await cleanup()
    assert.ok(dirname(folder)===parent&&realpathSync(folder)===folder&&folder.startsWith(join(parent,'traceledger-sync-')))
    rmSync(folder,{recursive:true,force:true,maxRetries:4})
  })
  await build({root:web,configFile:false,envFile:false,publicDir:false,plugins:[vue()],logLevel:'error',
    build:{outDir:join(folder,'static'),target:'es2022',emptyOutDir:false}})
  const invite=await startServer(cleanups,folder)
  const {token}=await localApi('/v1/register',null,{username,password,device:'Android QA',invite},201)
  const data=sample()
  // 模拟最后一笔交易恰好发生在手机导出前一毫秒，浏览器时钟可以先落后再校正。
  data.transactions.at(-1).occurredAt=data.exportedAt-1
  data.transactions.splice(-1,0,
    {...data.transactions.at(-1),id:3001,merchant:'哈啰单车',note:'骑行费',amountCents:0,occurredAt:data.exportedAt-2000},
    {...data.transactions.at(-1),id:3002,merchant:'便利店优惠',note:'0元全额抵扣',amountCents:0,occurredAt:data.exportedAt-3000}
  )
  assert.deepEqual(await localApi('/v1/sync',token),{revision:0,entries:[]})
  assert.deepEqual(await localApi('/v1/sync',token,{base:0,kind:'snapshot',blob:encrypt(data)}),{revision:1})

  const browser=await chromium.launch({headless:true,
    executablePath:process.env.CHROME_PATH||'C:/Program Files/Google/Chrome/Application/chrome.exe',
    args:['--disable-background-networking','--disable-sync','--no-first-run','--no-proxy-server',
      '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1']})
  cleanups.push(()=>browser.close())
  const errors=[]
  const first=await device(browser,errors),second=await device(browser,errors)
  const a=first.page,b=second.page
  // 个人偏好应随当前用户名保存在本浏览器，不与单次会话 ID 绑定。
  const table=a.locator('.bills')
  await table.locator('tbody tr').filter({hasText:'哈啰单车'}).waitFor()
  await click(table,'筛选')
  await table.getByLabel('隐藏零元骑行').check()
  await table.getByText('已隐藏 1 笔零元骑行',{exact:true}).waitFor()
  assert.equal(await table.locator('tbody tr').filter({hasText:'哈啰单车'}).count(),0)
  await table.locator('tbody tr').filter({hasText:'便利店优惠'}).waitFor()
  await see(a.locator('.gauges'),'¥ 507.80')
  assert.ok(await a.evaluate(async user=>{
    const digest=await crypto.subtle.digest('SHA-256',new TextEncoder().encode('tl-ride:user:'+user.toLowerCase()))
    return localStorage.getItem('tl-hide-rides-'+Array.from(new Uint8Array(digest),v=>v.toString(16).padStart(2,'0')).join(''))==='1'
  },username),'零元骑行偏好应与当前浏览器账号绑定')
  await click(table,'恢复显示')
  await table.locator('tbody tr').filter({hasText:'哈啰单车'}).waitFor()
  await click(table,'收起')
  assert.equal(first.traffic.filter(r=>r.startsWith('POST')).length,0)
  // 没有新版本也要按当前时间重算。刷新不发出任何写入。
  await a.evaluate(t=>{window.realNow=Date.now;Date.now=()=>t},data.exportedAt-2)
  await refresh(a,1,1)
  await see(a.locator('.gauges'),'¥ 411.80')
  await a.locator('.bills tbody tr').filter({hasText:'校园商店'}).waitFor()
  await a.evaluate(()=>{Date.now=window.realNow;delete window.realNow})
  await refresh(a,1,1)
  await see(a.locator('.gauges'),'¥ 507.80')
  assert.equal(first.traffic.filter(r=>r.startsWith('POST')).length,0)
  await a.locator('.bills tbody tr').filter({hasText:'校园商店'}).getByRole('button',{name:'详情'}).click()
  const viewing=a.getByRole('dialog',{name:'账单详情'})
  await viewing.getByText('校园卡',{exact:true}).waitFor()
  await viewing.getByRole('button',{name:'编辑这笔账单'}).waitFor()
  await a.keyboard.press('Escape')
  await edit(a,'校园商店','186.00','教材预订','校园书店')
  await see(a.locator('.gauges'),'¥ 597.80')
  let warned=false
  a.once('dialog',async d=>{warned=d.message().includes('未保存');await d.dismiss()})
  await click(a,'退出登录')
  assert.ok(warned)
  await see(a.locator('.gauges'),'¥ 597.80')
  await a.getByText(/按金额分成 3 组，偏高支出 1 笔/).waitFor()
  await save(a,1)
  await refresh(b,1,2)
  await see(b.locator('.bills'),'校园书店')
  await see(b.locator('.gauges'),'¥ 597.80')

  // 两台设备都基于第 2 版。第一台还改了另一笔交易，合并时必须保留。
  await edit(b,'校园书店','198.00','教材和配套习题集')
  await edit(a,'校园书店','168.00','教材折后价')
  await edit(a,'校园餐厅','52.00','晚餐补记')
  await save(a,2)
  await save(b,2,409)
  const conflict=b.getByRole('dialog',{name:'其他设备已更新账本'})
  await conflict.getByText(/网页 · .*198\.00.*配套习题集/).waitFor()
  await conflict.getByText(/云端 · .*168\.00.*折后价/).waitFor()
  assert.equal(await conflict.locator('fieldset').count(),1)
  await conflict.getByLabel('处理方式').selectOption({label:'采用网页修改'})
  assert.ok(await conflict.evaluate(el=>el.scrollHeight<=el.clientHeight&&el.getBoundingClientRect().bottom<=innerHeight))
  const conflictPng=await screenshot(b)
  await click(conflict,'合并到草稿')
  await version(b,3)
  await see(b.locator('.gauges'),'¥ 613.80')
  assert.deepEqual(second.traffic,['GET?head=1','GET','GET?after=1','POST','GET?after=2'])
  assert.equal((await localApi('/v1/sync?after=3',token)).entries.length,0)
  await save(b,3)
  await refresh(a,3,4)
  await see(a.locator('.gauges'),'¥ 613.80')
  await see(a.locator('.gauges'),'¥ 1,186.20')
  await see(a.locator('.profile .category').filter({hasText:'学习'}),'¥ 320.00')
  await see(a.locator('.bills tr').filter({hasText:'校园餐厅'}),'¥ 52.00')
  await click(a,'只看偏高支出')
  assert.equal(await a.locator('.bills tbody tr').count(),1)
  await see(a.locator('.bills'),'校园书店')
  await click(a,'显示全部账单')
  await a.locator('.sync-workspace summary').click()
  await a.locator('.balance-list').getByText(/校园卡 · ¥ 2,270\.50/).waitFor()
  await a.locator('.sync-workspace summary').click()
  await a.evaluate(()=>window.scrollTo(0,0))
  assert.ok(await a.locator('.pace').evaluate(el=>el.getBoundingClientRect().bottom<=innerHeight))
  const syncPng=await screenshot(a)

  const log=await localApi('/v1/sync?after=3',token)
  assert.deepEqual(log.entries.map(e=>[e.revision,e.kind]),[[4,'delta']])
  const delta=decrypt(log.entries[0].blob)
  assert.equal(delta.base,3n)
  assert.deepEqual(delta.deletes,{})
  assert.deepEqual(Object.keys(delta.upserts).sort(),['accounts','transactions'])
  assert.equal(delta.upserts.accounts[0].balanceCents,227050n)
  assert.equal(delta.upserts.accounts[0].id,accountId)
  assert.equal(delta.upserts.transactions.length,1)
  const row=delta.upserts.transactions[0]
  assert.deepEqual(Object.keys(row).sort(),Object.keys(data.transactions.at(-1)).sort())
  assert.deepEqual([row.id,row.accountId,row.amountCents,row.merchant,row.categoryId,row.note,row.tagsCsv],
    [1024n,accountId,19800n,'校园书店',3n,'教材和配套习题集','校园'])
  assert.deepEqual(await localApi('/v1/backups',token),[])
  assert.deepEqual(first.traffic,['GET?head=1','GET','GET?after=1','GET?after=1','POST','POST','GET?after=3'])
  assert.deepEqual(second.traffic,['GET?head=1','GET','GET?after=1','POST','GET?after=2','POST'])
  // 同一个同步密码的旧文件可直接预览，退出只读视图必须回到第 4 版。
  await click(a,'我的备份')
  await a.locator('input[type=file]').setInputFiles({name:'snapshot.tlb',mimeType:'application/octet-stream',buffer:Buffer.from(encrypt(data))})
  await a.getByText(/备份只读/).waitFor()
  await see(a.locator('.gauges'),'¥ 507.80')
  assert.equal(await a.getByRole('button',{name:'新增交易'}).count(),0)
  await click(a,'返回同步账本')
  await version(a,4)
  await see(a.locator('.gauges'),'¥ 613.80')
  // 模拟空闲九分钟后操作，再过两分钟仍能工作。超过十分钟没有操作则清空。
  await b.evaluate(()=>{const now=Date.now;window.offset=540000;Date.now=()=>now()+window.offset})
  await click(b,'按次数')
  await b.evaluate(()=>{window.offset+=120000})
  await b.waitForTimeout(1200)
  await b.getByRole('button',{name:'锁定账本'}).waitFor()
  await b.evaluate(()=>{window.offset+=610000})
  await b.getByRole('button',{name:'打开同步账本'}).waitFor()
  await click(a,'锁定账本')
  for(const page of [a,b]){
    await page.getByRole('button',{name:'打开同步账本'}).waitFor()
    assert.equal(await page.getByText('校园书店').count(),0)
  }
  assert.deepEqual(errors,[])
  mkdirSync(dest,{recursive:true})
  writeFileSync(join(dest,'websync.png'),syncPng)
  writeFileSync(join(dest,'webconflict.png'),conflictPng)
})
