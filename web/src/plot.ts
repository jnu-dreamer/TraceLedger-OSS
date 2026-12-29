type Point={x:number,y:number}
const ratio=(n:bigint,d:bigint)=>Number(n*1000000n/d)/10000

/** 金额保持整数分，最后一步才转为画布坐标。无记录的月份需要断线。 */
export function plot(values:(bigint|null)[]){
  let low=0n,high=0n
  for(const n of values){
    if(n===null)continue
    if(n<low)low=n
    if(n>high)high=n
  }
  const span=high-low||100n
  let unit=1n
  while(unit*40n<span)unit*=10n
  const step=([1n,2n,3n,4n,5n,6n,8n,10n].find(n=>n*unit*4n>=span)??10n)*unit
  const start=-((-low+step-1n)/step)*step
  const end=high||low?((high+step-1n)/step)*step:step*4n
  const y=(n:bigint)=>ratio(end-n,end-start)
  const ticks=[]
  for(let cents=end;cents>=start;cents-=step)ticks.push({cents,y:y(cents)})
  const points=values.map((n,i)=>n===null?null:{x:(i+.5)*600/values.length,y:y(n)})
  const segments:Point[][]=[]
  points.forEach((p,i)=>{
    if(!p)return
    if(!points[i-1])segments.push([])
    segments[segments.length-1].push(p)
  })
  return {points,segments,ticks,zero:y(0n)}
}
export function coords(group:Point[]){
  return group.map(p=>p.x+','+p.y).join(' ')
}
export function area(group:Point[],zero:number){
  return group[0].x+','+zero+' '+coords(group)+' '+group[group.length-1].x+','+zero
}
export function splitSlices(profile:{amount:bigint,name:string}[]){
  const groups=profile.slice(0,5).map(g=>({...g,grouped:false}))
  if(profile.length>5)groups.push({name:'其余分类',amount:profile.slice(5).reduce((s,g)=>s+g.amount,0n),grouped:true})
  const total=groups.reduce((s,g)=>s+g.amount,0n)
  if(!total)return []
  let used=0n
  return groups.map(g=>{
    const offset=ratio(used,total)
    used+=g.amount
    return {...g,offset,portion:ratio(used,total)-offset}
  })
}
