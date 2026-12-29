export type IssuedInvite={id:string,invite:string,expires:number,webHost:string}
export type RecoveryCode={code:string,expires:number}
export type Operator = {
  version:string, configured:boolean, paused:boolean,
  accounts:{id:number,username:string,paused:number,calls:number}[],
  devices:Device[], versions:Version[], invites:{id:string,expires:number}[],
  events:{created:number,action:string,target:string}[]
}
export type Device = {id:string,username?:string,device:string,created:number,expires:number,current?:boolean}
export type Version = {id?:string,username?:string,created:number,bytes:number,sha256?:string}
export type Point = {ts:number,down:number,up:number,cpu:number}
export type RequestWindow = {requests:number,clientErrors:number,serverErrors:number,p95Ms:number|null}
export type Metrics = {
  api:RequestWindow,apiTimeline?:(RequestWindow&{ts:number})[],apiTruncated?:boolean,
  cpu:number|null,cores:number,memUsed:number|null,memTotal:number|null,diskUsed:number,diskTotal:number,
  uptime:number|null,age:number,history:Point[],platform:string,arch:string,dbBytes:number,python:string,sqlite:string
}
export type Auth={role:'user'|'admin',token:string,expires:number,username:string}
export const time=(sec:number)=>new Date(sec*1000).toLocaleString('sv-SE',{hour12:false})
export function duration(sec:number|null) {
  if(sec==null)return '—'
  const days=Math.floor(sec/86400), hours=Math.floor(sec%86400/3600), minutes=Math.floor(sec%3600/60)
  return days?days+' 天 '+hours+' 小时':hours?hours+' 小时 '+minutes+' 分':minutes?minutes+' 分钟':sec+' 秒'
}
export function size(n:number|null|undefined){
  if(n==null)return '—'
  const i=Math.min(4,Math.max(0,Math.floor(Math.log(n||1)/Math.log(1024))))
  return (n/1024**i).toFixed(i?1:0)+' '+['B','KiB','MiB','GiB','TiB'][i]
}
export const total=(versions:Version[])=>versions.reduce((s,v)=>s+v.bytes,0)
export const labels:Record<string,string>={
  'panel.password':'修改管理员密码','panel.login':'管理员登录','panel.logout':'管理员退出','invite.create':'签发邀请码','invite.revoke':'撤销邀请码','invite.redeem':'使用邀请码',
  'account.login':'账本用户登录','account.register':'注册账号','device.revoke':'撤销设备',
  'recovery.create':'生成个人恢复码','recovery.admin':'管理员签发恢复码','account.reset':'重置登录密码',
  'account.pause':'暂停账号','account.resume':'恢复账号','ai.pause':'暂停问答','ai.resume':'恢复问答'
}

const loginMethods=new Map([
  ['remember','记住登录 7 天'],['password','密码登录'],
  ['admin','本机登录票'],['web-admin','公网登录票']
])

/** 管理员登录的目标是登录方式。其他事件的用户名、邀请编号即使与方式同名也须原样保留。 */
export function formatPanelEvent({action,created,target}:Operator['events'][number]){
  const known=Object.hasOwn(labels,action)
  const label=known?labels[action]:'其他操作'
  let value='—'
  if(known&&typeof target==='string'&&target.trim()){
    if(action==='panel.login')value=loginMethods.get(target)??'未知登录方式'
    else if(action==='panel.password')value='管理员账号'
    else if(/^(account|device|invite|recovery)\./.test(action))value=target
  }
  return {action,created,label,target:value}
}

export class RequestError extends Error{
  readonly status:number
  constructor(status:number,description:string){
    super(description)
    this.status=status
  }
}

let token=''
export function useToken(value:string){ token=value }
/** 仅发送到本站。登录票和令牌均不进入查询参数。 */
export async function request<T=void>(path:string,method='GET',body?:object,binary=false,
  scope?:{signal:AbortSignal,current:()=>boolean}):Promise<T>{
  const reset=path==='/v1/reset-password'
  const recovery=method==='POST'&&(reset||path==='/v1/recovery-code'||/^\/panel\/accounts\/[1-9]\d*\/recovery-code$/.test(path))
  const after=/^\/v1\/sync\?after=([1-9]\d{0,15})$/.exec(path)
  const incremental=method==='GET'&&body===undefined&&(path==='/v1/sync?head=1'||after&&Number.isSafeInteger(Number(after[1])))
  if(!incremental&&!recovery&&!/^\/(panel|v1)\/[a-z0-9/]+$/.test(path)&&path!=='/healthz')throw Error('无效请求')
  const headers:Record<string,string>={}
  const used=reset?'':token
  if(used)headers.Authorization='Bearer '+used
  if(body)headers['Content-Type']='application/json'
  const res=await fetch(path,{method,headers,body:body?JSON.stringify(body):undefined,
    cache:'no-store',redirect:'error',credentials:path.startsWith('/panel/')||path==='/v1/login'||path==='/v1/register'||used.startsWith('web.')?'same-origin':'omit',signal:
      scope?AbortSignal.any([scope.signal,AbortSignal.timeout(35000)]):AbortSignal.timeout(35000)})
  if(!res.ok){
    if(path==='/panel/login'&&res.status===401&&body&&'username' in body)throw new RequestError(401,'管理员账号或密码不正确，首次请用登录票设置密码')
    if(path==='/panel/login'&&res.status===403)throw new RequestError(403,'当前密码不正确或访问受限')
    // 两次记住登录可能使用同一个标记。已取消的轮询不能让新会话退出。
    if(res.status===401 && used && used===token && (!scope||scope.current()))window.dispatchEvent(new Event('session-ended'))
    throw requestFailure(res.status,path,!!used)
  }
  if(res.status===204)return undefined as T
  return binary ? await res.text() as T : await res.json() as T
}
export function requestFailure(status:number,path:string,authenticated:boolean){
  const messages:Record<number,string>={
    400:'请求字段不符合要求',401:authenticated?'会话已失效，请重新登录':path==='/panel/login'?'登录票无效或已过期，请为当前入口重新获取':'账号或密码不正确',
    403:path==='/v1/reset-password'?'恢复码无效、已过期或已使用，或账号已暂停。请核对用户名和恢复码，或联系管理员。':
      path==='/v1/register'?'邀请码已使用、已撤销或已过期，请向管理员索取新码':'账号已暂停或访问受限',
    404:'记录不存在，请刷新',
    409:path==='/v1/register'?'该用户名已注册':path.split('?')[0]==='/v1/sync'?'账本已更新，请核对云端版本':'记录已变更，请刷新后核对',
    422:'请检查输入格式和长度',429:'请求频繁或额度不足',
    503:path==='/v1/advice'?'AI 网关未启用':'服务暂不可用，请稍后重试'
  }
  return new RequestError(status,messages[status]||'服务暂不可用')
}
export function message(e:unknown){
  if(e instanceof SyntaxError)return '服务返回的数据不完整，请重试'
  return e instanceof Error&&!['TypeError','TimeoutError','AbortError'].includes(e.name)?e.message:'连接中断，请检查网络后重试'
}
