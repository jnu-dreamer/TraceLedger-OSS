/** 使用固定的合成交易复核分组。结果只衡量金额分布，不推断用户偏好。 */
import assert from 'node:assert/strict'
import {performance} from 'node:perf_hooks'
import {clusters} from '../src/ledger.ts'

const cases=[
  ['样本不足',[100,200,300,400,500,600,700,800]],
  ['单一价格',Array(25).fill(1200)],
  ['常见三档',[100,110,120,1000,1010,1020,5000,5100,5200]],
  ['单笔偏高',[1000,1010,1020,1030,1040,1050,1060,1070,1080,1090,1100,26000]],
  ['近似定价',Array.from({length:15},(_,i)=>1000+i)],
  ['集中价格',Array(19).fill(1000).concat(1001)],
  ['两档重复',Array(8).fill(500).concat(Array(8).fill(3000))],
  ['相同笔数异序',[120,110,100,5000,5200,5100,1020,1000,1010]]
]
for(const [name,amounts] of cases){
  const values=amounts.map(BigInt)
  const result=clusters(values)
  assert.deepEqual(result,clusters(values.slice().reverse()))
  if(!result){console.log(name,'不显示');continue}
  assert.equal(result.bands.reduce((s,b)=>s+b.count,0),amounts.length)
  const deviation=values.reduce((s,x)=>{
    const hits=result.bands.filter(b=>b.min<=x&&x<=b.max)
    assert.equal(hits.length,1)
    const diff=x-hits[0].median
    return s+(diff<0n?-diff:diff)
  },0n)
  console.log(name,result.bands.map(b=>[String(b.median),b.count,b.spendingPercent].join('/')).join(' '),
    '阈值(分)',String(result.limit),'偏高',result.unusual,'绝对偏差和(分)',String(deviation))
}
for(const size of [1000,10000]){
  const values=Array.from({length:size},(_,i)=>BigInt([380,1500,5100][i%3]+i*31%217))
  for(let i=0;i<5;i++)clusters(values)
  const ms=Array.from({length:30},()=>{
    const begin=performance.now()
    clusters(values)
    return performance.now()-begin
  }).sort((a,b)=>a-b)
  console.log(size,'笔耗时 ms，中位数',((ms[14]+ms[15])/2).toFixed(2),'P95',ms[28].toFixed(2))
}

// 固定序列便于复现。下列标签来自构造场景，不代表真实用户对分组的评价。
let seed=126
function random(n){
  seed=(Math.imul(seed,1664525)+1013904223)>>>0
  return seed%n
}
function sample(center,n){
  const spread=Math.floor(center/25)
  return Array.from({length:n},()=>BigInt(center+random(2*spread+1)-spread))
}
const trials=100
const matched={集中:0,偶发大额:0,常见三档:0,少量高价:0}
let verified=0
function check(name,expected,alerts){
  const values=expected.flat()
  const res=clusters(values)
  assert.ok(res)
  const shuffled=values.slice()
  for(let i=shuffled.length-1;i>0;i--){
    const j=random(i+1)
    ;[shuffled[i],shuffled[j]]=[shuffled[j],shuffled[i]]
  }
  assert.deepEqual(res,clusters(shuffled))
  assert.equal(res.count,values.length)
  const assigned=res.bands.map(b=>values.filter(x=>x>=b.min&&x<=b.max))
  assert.deepEqual(assigned.flat().sort(),values.slice().sort())
  res.bands.forEach((b,i)=>assert.equal(assigned[i].length,b.count))
  const hit=res.bands.length===expected.length&&assigned.every((g,i)=>g.length===expected[i].length)
  if(hit&&(alerts===undefined||alerts===res.unusual))matched[name]++
  verified++
}
for(let i=0;i<trials;i++){
  const ordinary=sample(800+random(1500),12+random(50))
  check('集中',[ordinary],0)
  check('偶发大额',[ordinary,[BigInt(15000+random(30000))]],1)
  check('常见三档',[sample(400,12),sample(1800,12),sample(7000,12)])
  check('少量高价',[sample(400,40+random(20)),sample(1800,8+random(10)),sample(7000,1+random(3))])
}
console.log('顺序与逐笔归属复核',verified,'组。与构造场景相符的组数，每项',trials,'组',matched)
