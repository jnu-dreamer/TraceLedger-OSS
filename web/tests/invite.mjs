import assert from 'node:assert/strict'
import {randomBytes} from 'node:crypto'
import jsQR from 'jsqr'

/** 仅使用本机临时库，避免将真实票据写入截图、测试日志或系统剪贴板。 */
export async function checkInvite(page,base,browser,click,see,snap){
  assert.equal(base,'http://127.0.0.1:18661')
  await page.evaluate(()=>Object.defineProperty(navigator,'clipboard',{configurable:true,value:{
    writeText:async value=>{window.copied=value}
  }}))
  await click('签发邀请码')
  await click('确认签发')
  await see('仅显示一次')
  await click('复制注册链接')
  await see('注册链接已复制')
  const link=await page.evaluate(()=>window.copied)
  const code=await page.locator('dialog code').innerText()
  assert.ok(code.length===27&&link==='https://ledger.example.org/#invite='+code)
  const pixels=await page.locator('dialog canvas').evaluate(el=>({
    w:el.width,h:el.height,rgba:[...el.getContext('2d').getImageData(0,0,el.width,el.height).data]
  }))
  const qr=jsQR(new Uint8ClampedArray(pixels.rgba),pixels.w,pixels.h)
  assert.ok(qr?.data===link,'QR must decode to the registration link')
  await click('复制邀请码')
  assert.ok(await page.evaluate(()=>window.copied)===code)
  await page.setViewportSize({width:360,height:720})
  assert.ok(await page.locator('dialog').evaluate(el=>el.scrollWidth<=el.clientWidth&&el.clientHeight<=innerHeight))
  await page.setViewportSize({width:1440,height:960})
  await page.evaluate(()=>Object.defineProperty(navigator,'clipboard',{configurable:true,value:{
    writeText:async()=>{throw Error('clipboard blocked')}
  }}))
  await click('复制注册链接')
  await see('请手动选中并复制注册链接')
  assert.ok(await page.getByLabel('手动复制').inputValue()===link)
  const guest=await browser.newPage({viewport:{width:390,height:844},locale:'zh-CN'})
  guest.setDefaultTimeout(6500)
  const unexpected=[]
  guest.on('request',r=>{if(new URL(r.url()).origin!==base||r.url().includes(code))unexpected.push(true)})
  const press=label=>guest.getByRole('button',{name:label,exact:true}).first().click()
  const show=t=>guest.getByText(t,{exact:true}).first().waitFor()
  try{
    await guest.goto(base+'/#invite=malformed')
    await show('链接格式无效，请重新获取')
    await guest.goto(base+'/'+new URL(link).hash)
    await show('邀请码已填入')
    assert.equal(await guest.getByRole('button',{name:'管理员入口'}).count(),0)
    await guest.screenshot({path:'../backend/build/qa/register-mobile.png',fullPage:true,animations:'disabled'})
    assert.ok(!new URL(guest.url()).hash)
    assert.ok(await guest.evaluate(code=>![localStorage,sessionStorage].some(s=>JSON.stringify(s).includes(code)),code))
    const password=randomBytes(18).toString('hex')
    await guest.getByLabel('用户名').fill('guest_qa')
    await guest.getByLabel('登录密码',{exact:true}).fill(password)
    await guest.getByLabel('确认密码').fill(password+'x')
    await press('注册并登录')
    await show('两次输入的密码不一致')
    await guest.getByLabel('确认密码').fill(password)
    await press('注册并登录')
    await guest.getByRole('heading',{name:'账本分析'}).waitFor()
    await see('注册已完成')
    assert.equal(await page.locator('dialog canvas,dialog code,dialog input').count(),0)
    assert.ok(!(await page.locator('body').innerText()).includes(code))
    await snap('invite-redeemed')
    await click('完成')
    await press('折叠导航')
    await press('退出登录')
    await show('使用邀请码注册')
    await guest.goto(base+'/'+new URL(link).hash)
    await show('邀请码已填入')
    await guest.getByLabel('用户名').fill('another_qa')
    for(const label of ['登录密码','确认密码'])await guest.getByLabel(label,{exact:true}).fill(password)
    await press('注册并登录')
    await show('邀请码已使用、已撤销或已过期，请向管理员索取新码')
    await guest.goto(base+'/#invite=broken')
    await show('链接格式无效，请重新获取')
    assert.equal(await guest.getByText('邀请码已填入',{exact:true}).count(),0)
    assert.equal(unexpected.length,0)
  }finally{await guest.close()}
  await click('立即刷新')
  await click('邀请记录')
  await page.locator('td').getByText('使用邀请码',{exact:true}).first().waitFor()
  await snap('invite-history')
  await click('有效邀请')
  console.log('QR decode, mobile registration, single use and invitation history passed')
}
