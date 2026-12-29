/** 控制台样稿与浏览器测试共用的模拟数据，无线上账号。 */
export function sample(now){
  const accounts=Array.from({length:27},(_,i)=>({id:i+1,username:'demo_'+String(i+1).padStart(2,'0'),paused:i>=25?1:0,calls:0}))
  const devices=Array.from({length:38},(_,i)=>({
    id:String(i+1),device:i%3?'Android QA':'TraceLedger Web',username:accounts[i%22].username,created:now-i*3000,expires:now+1800+i*1200
  }))
  const versions=Array.from({length:96},(_,i)=>({username:accounts[i%20].username,created:now-i*7200,bytes:(i*78341)%2097152+32768}))
  const events=['account.login','invite.redeem','account.register','invite.create','device.revoke','panel.login']
    .map((action,i)=>({action,created:now-[71,189,311,494,621,1092][i],target:['demo_04','演示邀请','demo_23','演示邀请','demo_02','admin'][i]}))
  const state={version:'1.4.0',configured:false,paused:false,accounts,devices,versions,events,
    invites:[1,3,5,7].map((d,i)=>({id:'example'+i,expires:now+86400*d}))}
  const values=[9,14,16,13,11,17,21,24,22,18,13,12,16,14,18,27,38,45,32,29,20,14,18,22,35,37,31,27,18,25]
  const apiTimeline=values.map((requests,i)=>({ts:now-(29-i)*10,requests,
    clientErrors:[4,9,15,17,26].includes(i)?1:0,serverErrors:i===17?2:0,p95Ms:i===17?186:10+Math.round(requests*1.5)}))
  const metrics={cpu:23.7,cores:4,memUsed:1788112896,memTotal:4294967296,diskUsed:16106127360,diskTotal:42949672960,
    api:{requests:values.reduce((a,b)=>a+b,0),clientErrors:5,serverErrors:2,p95Ms:68},apiTimeline,apiTruncated:false,
    age:96210,uptime:2100360,platform:'Linux',arch:'x86_64',dbBytes:101023744,sqlite:'3.x',python:'3.13',
    history:Array.from({length:301},(_,i)=>({ts:now-(300-i)*2,down:Math.round((Math.sin(i/7)+1.5)*2097152),
      up:Math.round((Math.cos(i/8)+1.1)*501024),cpu:20}))}
  return {state,metrics}
}
