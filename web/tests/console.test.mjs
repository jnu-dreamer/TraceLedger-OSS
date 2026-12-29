import {test} from 'node:test'
import assert from 'node:assert/strict'
import {accountUsage,orderRows,resourcePercent,timelineFor,deviceClass} from '../src/console.ts'
import {formatPanelEvent} from '../src/api.ts'

test('日志只把已知的账号和邀请事件目标当作可见对象，不改写原始记录',()=>{
  for(const [action,target,expected] of [
    ['account.future','system-code','—'],['invite.future','system-code','—'],
    ['constructor','internal','—'],['panel.login','constructor','未知登录方式'],
    ['panel.login','remember','记住登录 7 天'],['panel.login','password','密码登录'],
    ['account.register','remember','remember'],['account.reset','admin','admin'],
    ['recovery.create','password','password'],['invite.redeem','00ab1234','00ab1234'],
    ['panel.logout','remember','—'],['ai.pause','','—'],['account.login','   ','—'],
    ['invite.create',null,'—']
  ]){
    const event=Object.freeze({action,target,created:100})
    assert.equal(formatPanelEvent(event).target,expected,action)
  }
})

test('用户统计单独汇总会话和备份，同名和无备份账户不串行',()=>{
  const summary=accountUsage(
    [{username:'a'},{username:'a'},{username:'b'},{username:'__proto__'}],
    [{username:'a',bytes:999},{username:'b',bytes:2048},{username:'b',bytes:4000}])
  assert.deepEqual(summary.get('a'),{sessions:2,versions:1,bytes:999})
  assert.deepEqual(summary.get('b'),{sessions:1,versions:2,bytes:6048})
  assert.deepEqual(summary.get('__proto__'),{sessions:1,versions:0,bytes:0})
  assert.equal(deviceClass('TraceLedger Web'),'浏览器')
  assert.equal(deviceClass('PJD110'),'其他客户端')
})
test('容量排序按原始字节且保持同值顺序，不改变筛选原始数组',()=>{
  const records=[{key:'b',cells:['1 MiB'],sortKeys:[1048576]},{key:'a',cells:['7 KiB'],sortKeys:[7168]},
    {key:'c',cells:['7 KiB'],sortKeys:[7168]}]
  assert.deepEqual(orderRows(records,0,false).map(r=>r.key),['a','c','b'])
  assert.deepEqual(orderRows(records,0,true).map(r=>r.key),['b','a','c'])
  assert.equal(records[0].key,'b')
  assert.equal(orderRows(records,-1,true),records)
})
test('无可用指标时显示缺失，真实零开销保留为零',()=>{
  assert.equal(resourcePercent(0,1),0)
  assert.equal(resourcePercent(0,0),null)
  assert.equal(resourcePercent(null,100),null)
  assert.equal(resourcePercent(122,100),100)
  assert.equal(resourcePercent(123,456),123*100/456)
})
test('趋势图截去服务启动前时段，延迟空桶不补零',()=>{
  const apiTimeline=Array.from({length:30},(_,i)=>({
    ts:100+10*i,requests:i===28?2:0,clientErrors:0,serverErrors:0,p95Ms:i===28?0:null}))
  assert.deepEqual(timelineFor({age:13,apiTimeline}).map(x=>x.p95Ms),[0,null])
  assert.equal(timelineFor({age:300,apiTimeline}).length,30)
  assert.deepEqual(timelineFor({age:22}),[])
})
