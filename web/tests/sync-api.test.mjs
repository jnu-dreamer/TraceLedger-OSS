import test from 'node:test'
import assert from 'node:assert/strict'
import { randomBytes } from 'node:crypto'
import { request,useToken } from '../src/api.ts'

test('同步仅允许 GET 携带一个十进制正整数 after，首次读取沿用无参数路径',async t=>{
  const token=randomBytes(24).toString('hex')
  useToken(token)
  t.after(()=>useToken(''))
  const requests=[]
  t.mock.method(globalThis,'fetch',async(path,options)=>{
    requests.push(path)
    assert.equal(options.method,'GET')
    assert.ok(options.headers.Authorization==='Bearer '+token)
    assert.equal(options.body,undefined)
    return Response.json({revision:12,entries:[]})
  })
  const allowed=['/v1/sync','/v1/sync?after=1','/v1/sync?after=12','/v1/sync?after=9007199254740991']
  for(const path of allowed)assert.equal((await request(path)).revision,12)
  for(const value of ['','0','00','01','-1','+1','1.0','1e2','%31',' 1','1#','1\n','1&after=2','1&token=x','9007199254740992']){
    await assert.rejects(request('/v1/sync?after='+value),/无效请求/)
  }
  for(const path of ['/v1/backups?after=2','/panel/sync?after=1','/v1/sync?base=1','//example.org/v1/sync?after=1']){
    await assert.rejects(request(path),/无效请求/)
  }
  for(const method of ['POST','DELETE'])await assert.rejects(request('/v1/sync?after=1',method),/无效请求/)
  await assert.rejects(request('/v1/sync?after=1','GET',{}),/无效请求/)
  assert.deepEqual(requests,allowed)
})


test('注册与登录允许同源浏览器标识，普通令牌不携带 Cookie',async t=>{
  const seen=[]
  t.mock.method(globalThis,'fetch',async(path,options)=>{
    seen.push(options.credentials)
    return Response.json({})
  })
  useToken('')
  await request('/v1/register','POST',{})
  await request('/v1/login','POST',{})
  await request('/v1/backups')
  assert.deepEqual(seen,['same-origin','same-origin','omit'])
})
