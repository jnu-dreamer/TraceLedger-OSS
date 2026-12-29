import type { Auth,IssuedInvite,RecoveryCode } from './api'

type Entry={kind:'empty'|'invalid'}|{kind:'ticket'|'invite',value:string}
export type AuthAction='login'|'register'|'reset'
type AuthForm={username:string,password:string,confirmation:string,invite:string,code:string}
const invitePattern=/^[A-Za-z0-9_-]{27}$/
const usernamePattern=/^[A-Za-z0-9_]{3,32}$/
export const recoveryPattern=/^[A-Za-z0-9_-]{32}$/

function validExpiry(seconds:number){
  return Number.isSafeInteger(seconds)&&seconds*1000>Date.now()&&Number.isFinite(+new Date(seconds*1000))
}
export function loginSession(reply:Auth,role:Auth['role']):Auth{
  const username=role==='admin'?'管理员':reply?.username
  if(typeof reply?.token!=='string'||!reply.token||/\s/.test(reply.token)||!validExpiry(reply.expires)||
    role==='user'&&(typeof username!=='string'||!usernamePattern.test(username))){
    throw Error('未收到有效的登录信息，请重新登录')
  }
  return {username,role,token:reply.token,expires:reply.expires}
}
export function issuedInvite(reply:IssuedInvite|undefined){
  if(typeof reply?.id!=='string'||!reply.id||typeof reply.invite!=='string'||
    !invitePattern.test(reply.invite)||!validExpiry(reply.expires)){
    throw Error('未收到有效的邀请码，请刷新邀请列表后核对')
  }
  return reply
}
export function issuedRecovery(reply:RecoveryCode){
  if(typeof reply?.code!=='string'||!recoveryPattern.test(reply.code)||!validExpiry(reply.expires)){
    throw Error('未收到有效的恢复码，请重新生成')
  }
  return reply
}

/** 用户名不区分大小写。密码与两种一次性凭据均保留原始大小写。 */
export function authBody(action:AuthAction,form:AuthForm){
  const username=form.username.trim(),password=form.password
  if(!usernamePattern.test(username))throw Error('用户名须为 3 至 32 位英文字母、数字或下划线')
  const length=Array.from(password).length
  if(length<12||length>128)throw Error('登录密码须为 12 至 128 个字符')
  if(action!=='login'&&password!==form.confirmation)throw Error('两次输入的密码不一致')
  const credentials={username:username.toLowerCase(),password}
  if(action==='reset'){
    const code=form.code.trim()
    if(!recoveryPattern.test(code))throw Error('请输入完整的 32 位恢复码，注意区分大小写')
    return {...credentials,code}
  }
  const login={...credentials,device:'TraceLedger Web'}
  if(action==='login')return login
  const invite=form.invite.trim()
  if(!invitePattern.test(invite))throw Error('请输入完整的 27 位邀请码，不能使用编号或管理登录票')
  return {...login,invite}
}

/** 安卓端固定连接此站点。只有注册前可传入邀请码，登录时不带任何凭据。 */
export function androidJoin(origin:string,invite?:string){
  if(origin!=='https://ledger.example.org')return ''
  if(invite===undefined)return 'traceledger://join'
  return invitePattern.test(invite)?'traceledger://join#invite='+invite:''
}

/** 登录票和注册邀请分开解析，不接受重复参数或混合凭据。 */
export function parseEntry(raw:string):Entry{
  if(!raw)return {kind:'empty'}
  if(raw.startsWith('#invite=')&&invitePattern.test(raw.slice(8)))return {kind:'invite',value:raw.slice(8)}
  if(/^#ticket=[A-Za-z0-9_-]{43}$/.test(raw))return {kind:'ticket',value:raw.slice(8)}
  return {kind:'invalid'}
}

/** 仅将邀请放入片段。SSH 入口使用服务端配置的域名，公网还须与当前站点一致。 */
export function inviteLink(host:string,code:string,origin:string){
  if(!host||host.length>253||!/^([a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$/.test(host))return ''
  const site='https://'+host
  if(origin!==site&&!/^http:\/\/127\.0\.0\.1:\d+$/.test(origin))return ''
  return invitePattern.test(code)?site+'/#invite='+code:''
}
