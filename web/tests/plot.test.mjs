import test from 'node:test'
import assert from 'node:assert/strict'
import { plot,splitSlices } from '../src/plot.ts'

test('六个月图保留空月份，缺失处断线，0 元仍有点',()=>{
  const p=plot([null,0n,14000n,null,24000n,50000n])
  assert.equal(p.points[0],null)
  assert.equal(p.points[1].y,p.zero)
  assert.deepEqual(p.segments.map(s=>s.length),[2,2])
  assert.equal(p.points[5].x,550)
  assert.equal(p.points[4].x,450)
})
test('负结余向下绘制，刻度包含精确零线，不以负数绘制高度',()=>{
  for(const xs of [[null,null],[0n,0n],[-3n,-5n],[-1n,1n],[9223372036854775807n,-3n]]){
    const p=plot(xs)
    assert.ok(p.ticks.some(t=>t.cents===0n))
    assert.ok([p.zero,...p.points.filter(Boolean).map(t=>t.y)].every(v=>Number.isFinite(v)&&v>=0&&v<=100))
  }
  const p=plot([-20000n,10000n])
  assert.ok(p.points[0].y>p.zero&&p.points[1].y<p.zero)
})
test('环图小类保留在图例，合并显示的其余类别不会重复计算',()=>{
  const parts=Array.from({length:8},(_,i)=>({amount:BigInt(9-i),name:String(i)}))
  const slices=splitSlices(parts)
  assert.equal(slices.length,6)
  assert.equal(slices.at(-1).amount,9n)
  assert.equal(slices.at(-1).grouped,true)
  assert.equal(slices.reduce((sum,s)=>sum+s.amount,0n),44n)
  assert.equal(splitSlices([]).length,0)
  assert.equal(splitSlices(parts.slice(0,1))[0].portion,100)
})
