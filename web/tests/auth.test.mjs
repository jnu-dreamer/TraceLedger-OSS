import { test } from 'node:test'
import assert from 'node:assert/strict'
import { randomBytes } from 'node:crypto'
import * as access from '../src/access.ts'
import { message, request, requestFailure, useToken } from '../src/api.ts'

const site='https://ledger.example.org'
const invite='Aa_-'+'x'.repeat(23), code='bB_-'+'y'.repeat(28)
const password=' '+randomBytes(12).toString('hex')+' '
const form={username:' Demo_1 ',password,confirmation:password,invite,code}

test('安卓接力只允许正式 HTTPS 站点，注册后不再携带邀请码',()=>{
  assert.equal(access.androidJoin(site,invite),'traceledger://join#invite='+invite)
  assert.equal(access.androidJoin(site),'traceledger://join')
  for(const origin of [site+'.example.org',site+':444','http://ledger.example.org','http://127.0.0.1:18660']){
    assert.equal(access.androidJoin(origin,invite),'')
    assert.equal(access.androidJoin(origin),'')
  }
  for(const value of ['',invite+'a',invite.slice(1),invite+'&ticket=x',code]){
    assert.equal(access.androidJoin(site,value),'')
  }
})

test('登录和注册沿用原设备字段，重置仅发送用户名、恢复码和新密码',()=>{
  const login={username:'demo_1',password,device:'TraceLedger Web'}
  assert.deepEqual(access.authBody('login',form),login)
  assert.deepEqual(access.authBody('register',form),{...login,invite})
  assert.deepEqual(access.authBody('reset',form),{username:'demo_1',code,password})
})

test('密码按 Unicode 字符计长，大小写、空格和确认密码必须原样匹配',()=>{
  for(const n of [11,12,128,129]){
    const value='🧾'.repeat(n)
    const submit=()=>access.authBody('register',{...form,password:value,confirmation:value})
    if(n===11||n===129)assert.throws(submit,/密码/)
    else assert.equal(submit().password,value)
  }
  for(const action of ['register','reset']){
    assert.throws(()=>access.authBody(action,{...form,confirmation:password.trim()}),/不一致/)
    assert.throws(()=>access.authBody(action,{...form,username:'a'.repeat(33)}),/用户名/)
    assert.throws(()=>access.authBody(action,{...form,username:'ab'}),/用户名/)
    assert.throws(()=>access.authBody(action,{...form,username:'abc-1'}),/用户名/)
  }
})

test('注册和重置分别校验 27 位邀请码和 32 位恢复码，允许改正后重试',()=>{
  for(const [action,key,value] of [['register','invite',invite],['reset','code',code]]){
    for(const invalid of [value.slice(1),value+'a','+'+value.slice(1)]){
      assert.throws(()=>access.authBody(action,{...form,[key]:invalid}),/码/)
    }
    assert.equal(access.authBody(action,{...form,[key]:' '+value+' '})[key],value)
  }
})

test('仅允许新增的三个 POST 路径，签发带令牌且无请求体，重置不带令牌',async t=>{
  const token=randomBytes(18).toString('hex'),body={username:'demo_1',code,password}
  useToken(token)
  t.after(()=>useToken(''))
  const calls=[]
  t.mock.method(globalThis,'fetch',async (path,options)=>{
    calls.push({path,...options})
    return Response.json(path==='/v1/reset-password'?{ok:true}:{code,expires:2000000000})
  })
  for(const path of ['/v1/recovery-code','/panel/accounts/13/recovery-code']){
    assert.deepEqual(await request(path,'POST'),{code,expires:2000000000})
    const call=calls.at(-1)
    assert.equal(call.path,path)
    assert.equal(call.method,'POST')
    assert.equal(call.body,undefined)
    assert.deepEqual(call.headers,{Authorization:'Bearer '+token})
  }
  assert.deepEqual(await request('/v1/reset-password','POST',body),{ok:true})
  assert.equal(calls[2].headers.Authorization,undefined)
  assert.deepEqual(JSON.parse(calls[2].body),body)
  for(const path of ['/panel/accounts/x/recovery-code','/v1/other-path','/v1/reset-password?code=x']){
    await assert.rejects(request(path,'POST'),/无效请求/)
  }
  await assert.rejects(request('/v1/recovery-code'),/无效请求/)
  assert.equal(calls.length,3)
})

test('恢复码失效和格式错误可区分，修正后可以直接重试',async t=>{
  const statuses=[403,422,200]
  t.mock.method(globalThis,'fetch',async ()=>Response.json({ok:true},{status:statuses.shift()}))
  const reset=()=>request('/v1/reset-password','POST',{username:'demo_1',code,password})
  await assert.rejects(reset(),/恢复码.*过期/)
  await assert.rejects(reset(),/格式|长度/)
  assert.deepEqual(await reset(),{ok:true})
})

test('响应异常时不回显可能包含凭据的内容，也不引导刷新丢失输入',()=>{
  assert.ok(!message(new SyntaxError(code)).includes(code))
  assert.match(message(new TypeError()),/重试/)
})

test('服务不可用和版本冲突的提示只引用当前操作，不误报 AI 停用或用户名占用',()=>{
  for(const path of ['/v1/login','/v1/recovery-code','/panel/invites','/v1/sync']){
    const error=requestFailure(503,path,false)
    assert.equal(error.status,503)
    assert.match(message(error),/服务.*不可用/)
  }
  assert.match(message(requestFailure(503,'/v1/advice',true)),/AI 网关/)
  assert.match(message(requestFailure(409,'/v1/register',false)),/用户名/)
  assert.match(message(requestFailure(409,'/v1/sync?after=2',true)),/账本/)
  assert.doesNotMatch(message(requestFailure(409,'/v1/recovery-code',true)),/用户名/)
})

test('缺少令牌、用户名或有效期时不能进入工作区，管理员登录无需返回用户名',()=>{
  const expires=Math.floor(Date.now()/1000)+600
  const reply={username:'demo_1',token:randomBytes(32).toString('base64url'),expires}
  for(const bad of [undefined,{}, {...reply,token:''},{...reply,username:''},{...reply,expires:1}]){
    assert.throws(()=>access.loginSession(bad,'user'),/登录/)
  }
  assert.throws(()=>access.loginSession({expires},'admin'),/登录/)
  assert.deepEqual(access.loginSession({...reply,role:'admin'},'user'),{...reply,role:'user'})
  assert.deepEqual(access.loginSession({token:reply.token,expires},'admin'),{...reply,username:'管理员',role:'admin'})
})

test('签发响应缺少原码、格式错误或已过期时不提示成功，也不回显原码',()=>{
  const expires=Math.floor(Date.now()/1000)+600
  const issued={id:'0123456789abcdef',invite,expires,webHost:'ledger.example.org'}
  for(const bad of [undefined,{}, {...issued,id:''},{...issued,invite:code},{...issued,expires:0}]){
    assert.throws(()=>access.issuedInvite(bad),e=>/邀请码/.test(e.message)&&!e.message.includes(invite))
  }
  for(const bad of [undefined,{}, {code:invite,expires},{code,expires:1},{code,expires:Number.MAX_SAFE_INTEGER}]){
    assert.throws(()=>access.issuedRecovery(bad),e=>/恢复码/.test(e.message)&&!e.message.includes(code))
  }
  assert.deepEqual(access.issuedInvite(issued),issued)
  assert.deepEqual(access.issuedRecovery({code,expires}),{code,expires})
})
