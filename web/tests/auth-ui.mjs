// 在 web 目录运行 node --test tests/auth-ui.mjs。只在内存中编译，浏览器离线，拦截全部请求。
import { before, after, test } from 'node:test'
import assert from 'node:assert/strict'
import { randomBytes } from 'node:crypto'
import { build } from 'vite'
import vue from '@vitejs/plugin-vue'
import { chromium } from 'playwright-core'
import jsQR from 'jsqr'

let browser,script,css
const site='https://ledger.example.org'
const invite=randomBytes(20).toString('base64url'),code=randomBytes(24).toString('base64url')
const password=randomBytes(16).toString('hex'),token=randomBytes(32).toString('base64url')
const expires=Math.floor(Date.now()/1000)+600
const account={id:17,username:'demo_1',paused:0,calls:0}
const state={accounts:[account,{...account,id:18,username:'demo_2',paused:1}],devices:[],versions:[],invites:[],
  events:['recovery.create','recovery.admin','account.reset'].map(action=>({action,created:expires-600,target:'demo_1'}))}
const metrics={api:{requests:0,clientErrors:0,serverErrors:0,p95Ms:null},history:[],platform:'test',arch:'test',
  cpu:null,cores:2,memUsed:null,memTotal:null,diskUsed:1024,diskTotal:2048,uptime:null,age:60}

before(async()=>{
  const result=await build({configFile:false,envFile:false,publicDir:false,plugins:[vue()],logLevel:'error',
    build:{write:false,minify:false,cssCodeSplit:false,rollupOptions:{input:'src/main.ts',output:{format:'iife',inlineDynamicImports:true}}}})
  script=result.output.find(x=>x.type==='chunk').code
  css=result.output.filter(x=>x.fileName.endsWith('.css')).map(x=>x.source).join('\n')
  browser=await chromium.launch({executablePath:process.env.CHROME_PATH||'C:/Program Files/Google/Chrome/Application/chrome.exe',
    args:['--disable-background-networking','--disable-sync','--host-resolver-rules=MAP * ~NOTFOUND']})
})
after(async()=>browser?.close())

async function open(t,hash='',replies={}){
  const page=await browser.newPage({offline:true,serviceWorkers:'block',viewport:{width:360,height:760},locale:'zh-CN'})
  const posts=[],unexpected=[]
  t.after(async()=>{await page.close();assert.deepEqual(unexpected,[])})
  page.setDefaultTimeout(2500)
  page.on('pageerror',e=>unexpected.push(e.name))
  await page.route('**/*',async route=>{
    const req=route.request(),url=new URL(req.url()),path=url.pathname
    if(url.origin===site&&path==='/v1/sync'&&url.search==='?head=1')return route.fulfill({json:{revision:0}})
    if(url.origin===site&&!url.search){
      if(path==='/')return route.fulfill({contentType:'text/html',body:'<!doctype html><div id="app"></div>'})
      if(req.method()==='POST'&&replies[path]?.length){
        posts.push({path,body:req.postDataJSON(),auth:req.headers().authorization})
        const [status,json]=replies[path].shift()
        return route.fulfill({status,json})
      }
      const json={'/panel/state':state,'/panel/metrics':metrics,'/healthz':{advice:false},'/v1/devices':[],'/v1/backups':[]}[path]
      if(json)return route.fulfill({json})
    }
    unexpected.push('非预期请求')
    return route.abort()
  })
  await page.goto(site+'/'+hash)
  await page.evaluate(()=>Object.defineProperty(navigator,'clipboard',{value:{writeText:async text=>{
    if(window.blocked)throw Error()
    window.copied=text
  }}}))
  await page.addStyleTag({content:css})
  await page.addScriptTag({content:script})
  const button=name=>page.getByRole('button',{name,exact:true})
  const click=name=>button(name).click()
  const field=name=>page.getByLabel(name,{exact:true})
  const fill=(name,value)=>field(name).fill(value)
  return {page,button,click,field,fill,posts}
}

test('扫码注册失败后只需修正用户名，注册成功移除邀请，个人恢复码只显示一次',async t=>{
  const {page,click,fill,posts}=await open(t,'#invite='+invite,{
    '/v1/register':[[409,{}],[201,{token,username:'demo_1',expires}]],
    '/v1/recovery-code':[[200,{code,expires:expires+2591400}]]
  })
  const link=page.getByRole('link',{name:/安卓/})
  assert.ok(!new URL(page.url()).hash)
  assert.ok(await link.getAttribute('href')==='traceledger://join#invite='+invite)
  await fill('用户名','Demo_2')
  await fill('登录密码',password)
  await fill('确认密码',password+'x')
  await click('注册并登录')
  assert.equal(posts.length,0)
  await fill('确认密码',password)
  await click('注册并登录')
  await page.getByText('该用户名已注册').waitFor()
  await fill('用户名','Demo_1')
  await click('注册并登录')
  await page.getByRole('heading',{name:'账本分析'}).waitFor()
  assert.equal(await link.getAttribute('href'),'traceledger://join')
  assert.ok(posts[1].body.invite===invite)
  await click('设备与恢复码')
  await click('恢复码')
  await click('生成恢复码')
  await page.locator('dialog code').waitFor()
  assert.ok(await page.locator('dialog').evaluate(el=>el.scrollWidth<=el.clientWidth&&el.clientHeight<=innerHeight))
  assert.equal(posts[2].path,'/v1/recovery-code')
  assert.ok(posts[2].auth==='Bearer '+token&&!posts[2].body)
  await click('复制恢复码')
  assert.ok(await page.evaluate(value=>window.copied===value,code))
  await click('已保存')
  await click('恢复码')
  assert.equal(await page.locator('dialog code').count(),0)
  assert.equal(posts.length,3)
  assert.ok(await page.evaluate(values=>values.every(v=>![document.body.innerHTML,location.href,
    JSON.stringify(localStorage),JSON.stringify(sessionStorage)].some(x=>x.includes(v))),[code,invite,password]))
})

test('忘记密码校验确认密码，失败后修改恢复码即可重试，成功后需重新登录',async t=>{
  const {page,click,fill,field,posts}=await open(t,'',{
    '/v1/reset-password':[[403,{}],[200,{ok:true}]],
    '/v1/login':[[401,{}],[200,{token,username:account.username,expires}]]
  })
  await click('忘记密码')
  await fill('用户名','Demo_1')
  await fill('恢复码',code)
  await fill('新密码',password)
  await fill('确认密码',password+'x')
  await click('重置密码')
  await page.getByText('两次输入的密码不一致').waitFor()
  assert.equal(posts.length,0)
  await fill('确认密码',password)
  await click('重置密码')
  await page.getByRole('alert').filter({hasText:'过期'}).waitFor()
  const correct=randomBytes(24).toString('base64url')
  await fill('恢复码',correct)
  await click('重置密码')
  await page.getByText('登录账本',{exact:true}).waitFor()
  assert.equal(posts.length,2)
  assert.ok(!posts[1].auth&&posts[1].body.code===correct&&posts[1].body.password===password)
  assert.equal(await field('用户名').inputValue(),'demo_1')
  assert.equal(await field('登录密码').inputValue(),'')
  await click('忘记密码')
  assert.equal(await field('恢复码').inputValue(),'')
  await click('返回登录')
  await fill('登录密码',randomBytes(16).toString('hex'))
  await click('登录账本')
  await page.getByRole('alert').filter({hasText:'账号或密码不正确'}).waitFor()
  await fill('登录密码',password)
  await click('登录账本')
  await page.getByRole('heading',{name:'账本分析'}).waitFor()
  assert.deepEqual(Object.keys(posts[3].body).sort(),['device','password','username'])
  assert.ok(posts[3].body.password===password&&!posts[3].auth)
  assert.equal(await page.getByRole('link',{name:/安卓/}).count(),0)
})

test('管理员须先线下核验指定账号，暂停账号不可签发，剪贴板受限可手动复制',async t=>{
  const {page,click,button,posts}=await open(t,'#ticket='+randomBytes(32).toString('base64url'),{
    '/panel/login':[[200,{token,expires}]],'/panel/accounts/17/recovery-code':[[200,{code,expires}]]
  })
  await page.setViewportSize({width:1240,height:800})
  await click('用户管理')
  await click('签发恢复码')
  const dialog=page.getByRole('dialog')
  assert.match(await dialog.innerText(),/demo_1/)
  assert.ok(await button('确认签发').isDisabled())
  assert.equal(posts.length,1)
  await dialog.getByRole('checkbox',{name:/线下核验/}).check()
  await click('确认签发')
  await dialog.locator('code').waitFor()
  assert.ok(posts[1].auth==='Bearer '+token&&!posts[1].body)
  await page.evaluate(()=>window.blocked=true)
  await click('复制恢复码')
  assert.ok(await dialog.getByLabel('手动复制').inputValue()===code)
  await page.keyboard.press('Escape')
  await dialog.waitFor({state:'detached'})
  await click('操作日志')
  const actions=await page.locator('tbody td:nth-child(2)').allTextContents()
  assert.equal(actions.length,3)
  assert.ok(actions.every(s=>/恢复码|重置.*密码/.test(s)))
})

test('一次性二维码始终给出 HTTPS 注册页，管理端不直接打开安卓应用',async t=>{
  const {page,click}=await open(t,'#ticket='+randomBytes(32).toString('base64url'),{
    '/panel/login':[[200,{token,expires}]],
    '/panel/invites':[[200,{id:'0123456789abcdef',invite,webHost:new URL(site).host,expires}]]
  })
  await page.setViewportSize({width:1240,height:800})
  await click('邀请码')
  await click('签发邀请码')
  await click('确认签发')
  const canvas=page.locator('dialog canvas')
  await page.waitForFunction(()=>document.querySelector('dialog canvas')?.height>150)
  const pixels=await canvas.evaluate(el=>({width:el.width,height:el.height,
    data:Array.from(el.getContext('2d').getImageData(0,0,el.width,el.height).data)}))
  const qr=jsQR(new Uint8ClampedArray(pixels.data),pixels.width,pixels.height)
  assert.ok(qr?.data===site+'/#invite='+invite)
  assert.equal(await page.locator('a[href^="traceledger:"]').count(),0)
  await page.setViewportSize({width:360,height:720})
  assert.ok(await page.locator('dialog').evaluate(el=>el.scrollWidth<=el.clientWidth&&el.clientHeight<=innerHeight))
})

test('服务端拒绝失效邀请后不再转交旧码，换新码可以继续注册',async t=>{
  const {page,click,fill,posts}=await open(t,'#invite='+invite,{
    '/v1/register':[[403,{}],[201,{token,username:account.username,expires}]]
  })
  await fill('用户名',account.username)
  await fill('登录密码',password)
  await fill('确认密码',password)
  await click('注册并登录')
  await page.getByRole('alert').filter({hasText:'邀请码已使用'}).waitFor()
  assert.equal(await page.getByRole('link',{name:/安卓/}).count(),0)
  const replacement=randomBytes(20).toString('base64url')
  await fill('邀请码',replacement)
  await click('注册并登录')
  await page.getByRole('heading',{name:'账本分析'}).waitFor()
  assert.ok(posts[1].body.invite===replacement)
})

test('管理员密码登录可记住本机，改密后退出',async t=>{
  const {page,click,fill,field,posts}=await open(t,'',{
    '/panel/login':[[200,{token:'remembered',expires}],[204,undefined]]
  })
  await click('管理员入口')
  await fill('管理员密码',password)
  await field('在此设备记住登录 7 天').check()
  await click('进入控制台')
  await click('系统信息与密码')
  await click('修改管理密码')
  assert.ok(posts[0].body.remember)
  assert.equal(await page.evaluate(()=>localStorage.getItem('tl-admin-until')),String(expires))
  await fill('当前密码',password)
  await fill('新密码',password+'2')
  await fill('确认新密码',password+'3')
  await click('保存并重新登录')
  await page.getByText('两次输入的新密码不一致').waitFor()
  assert.equal(posts.length,1)
  await fill('确认新密码',password+'2')
  await click('保存并重新登录')
  await field('管理员密码').waitFor()
  assert.equal(posts[1].auth,'Bearer remembered')
  assert.equal(await page.evaluate(()=>localStorage.getItem('tl-admin-until')),null)
})

test('本人自选记住登录，刷新无需重输账号，退出后移除记录',async t=>{
  const marker='web.'+randomBytes(16).toString('hex')
  const {page,click,fill,field,posts}=await open(t,'',{
    '/v1/login':[[200,{token:marker,username:'demo_1',expires}]],
    '/v1/logout':[[204,undefined]]
  })
  const box=field('在此设备记住登录 7 天')
  assert.equal(await box.isChecked(),false)
  await box.check()
  await fill('用户名','demo_1')
  await fill('登录密码',password)
  await click('登录账本')
  await page.getByRole('heading',{name:'账本分析'}).waitFor()
  assert.equal(posts[0].body.remember,true)
  assert.ok(await page.evaluate(p=>!JSON.stringify(localStorage).includes(p),password))
  await page.reload()
  await page.addStyleTag({content:css})
  await page.addScriptTag({content:script})
  await page.getByRole('heading',{name:'账本分析'}).waitFor()
  await click('折叠导航')
  await click('退出登录')
  await field('登录密码').waitFor()
  assert.equal(await page.evaluate(()=>localStorage.getItem('tl-user')),null)
})
