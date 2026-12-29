<script setup lang="ts">
import { ref,reactive,shallowRef,computed,watch,nextTick,onMounted,onBeforeUnmount,defineAsyncComponent } from 'vue'
import { LayoutDashboard,Users,Ticket,Database,MonitorSmartphone,Sparkles,ScrollText,Server,
  ChevronRight,PanelLeft,Moon,Sun,RefreshCw,LogOut,ShieldCheck,ChartColumn,
  ArrowRight,KeyRound,Smartphone,X,ArrowLeftRight } from 'lucide-vue-next'
import brandMark from './traceledger.svg?inline'
import {version as webVersion} from '../package.json'
import { request,RequestError,message,time,useToken,type Auth,type Operator,type Device,type Version,type Metrics } from './api'
import Admin from './Operator.vue'
import AdminJump from './AdminJump.vue'
import './management.css'
import RecoveryDialog from './RecoveryDialog.vue'
import DialogBox from './DialogBox.vue'
import RateDialog from './RateDialog.vue'
import { androidJoin,authBody,loginSession,parseEntry,type AuthAction } from './access'
import { useRefresh,validPanelState,validPanelMetrics,type RefreshKind } from './refresh'
const Personal=defineAsyncComponent(()=>import('./Personal.vue'))
const adminNav=[
  {name:'运行监控',items:[['系统概览',LayoutDashboard],['系统信息',Server]]},
  {name:'账号与访问',items:[['用户管理',Users],['设备会话',MonitorSmartphone],['邀请码',Ticket]]},
  {name:'数据与审计',items:[['备份存储',Database],['AI 网关',Sparkles],['操作日志',ScrollText]]}
] as const
const userNav=[{name:'个人空间',items:[['账本分析',ChartColumn],['我的备份',Database],['我的设备',MonitorSmartphone]]}] as const
const dark=ref(localStorage.getItem('tl-theme')==='dark')
watch(dark,v=>{document.documentElement.dataset.theme=v?'dark':'light';localStorage.setItem('tl-theme',v?'dark':'light')},{immediate:true})
const compact=ref(localStorage.getItem('tl-compact')==='1'),mobile=ref(false),notice=ref(''),error=ref('')
const ratesOpen=ref(false)
watch(compact,value=>localStorage.setItem('tl-compact',value?'1':'0'))
const auth=shallowRef<Auth>(),admin=computed(()=>auth.value?.role==='admin')
const state=shallowRef<Operator>(),metrics=shallowRef<Metrics>()
const pages=adminNav.map(group=>group.items).flat()
const navLinks=computed(()=>pages
  .filter(([name])=>name!=='AI 网关'||state.value?.configured||state.value?.paused))
const railButton=ref<HTMLButtonElement>(),rail=ref<HTMLElement>()
watch(mobile,open=>{
  if(!admin.value)return
  nextTick(()=>{
    if(open)rail.value?.querySelector<HTMLButtonElement>('[aria-current="page"]')?.focus()
    else railButton.value?.focus({preventScroll:true})
  })
})
const devices=ref<Device[]>([]),versions=ref<Version[]>([]),advice=ref(false)
const online=location.protocol==='https:'
const page=ref(''),mode=ref<'admin'|'user'>(online&&!new URLSearchParams(location.search).has('admin')?'user':'admin'),action=ref<AuthAction>('login')
const form=reactive({username:'',password:'',confirmation:'',invite:'',code:''})
const ticket=ref(''),working=ref(false),prefilled=ref(false),resetDone=ref(false)
const useTicket=ref(!online),remember=ref(false),byTicket=ref(false),editing=ref(false)
const adminName=ref('admin'),adminPass=ref(''),current=ref(''),nextPass=ref(''),repeat=ref(''),changeError=ref('')
function closePassword(){
  editing.value=false
  current.value=nextPass.value=repeat.value=changeError.value=''
}
async function changePassword(){
  if(working.value)return
  if(nextPass.value.trim().length<12){changeError.value='新密码至少 12 位';return}
  if(nextPass.value!==repeat.value){changeError.value='两次输入的新密码不一致';return}
  working.value=true
  cancelRefresh()
  try{
    await request('/panel/login','POST',{current:current.value,new_password:nextPass.value})
    localStorage.removeItem('tl-admin-until')
    clear();useTicket.value=!online
    notify('密码已保存，请重新登录')
  }catch(e){if(admin.value)changeError.value=message(e)}
  finally{working.value=false}
}
const register=computed(()=>action.value==='register'),reset=computed(()=>action.value==='reset')
const recoveryOpen=ref(false),registered=ref(false)
const joinLink=computed(()=>register.value?androidJoin(location.origin,form.invite.trim()):'')
const loginLink=androidJoin(location.origin)
const {updated,refreshing,offline,begin,reset:resetRefresh,cancel:cancelRefresh}=useRefresh()
const interval=ref(2),clock=ref(Date.now())
let hide=0,loop=0,lastState=0,lastMetrics=0
const remaining=computed(()=>Math.max(0,Math.ceil(((auth.value?.expires??0)-clock.value/1000)/60)))
function notify(text:string){
  notice.value=text
  clearTimeout(hide)
  hide=window.setTimeout(()=>notice.value='',3200)
}
function go(target:string){
  const changed=target!==page.value
  page.value=target
  mobile.value=false
  window.scrollTo(0,0)
  if(admin.value&&changed)refresh('changed')
}
function clearForm(){
  form.password=form.confirmation=form.invite=form.code=ticket.value=''
  adminPass.value='';remember.value=false
  prefilled.value=resetDone.value=false
  action.value='login'
}
function replaceInvite(){
  prefilled.value=false
  form.invite=error.value=''
}
function clear(){
  if(auth.value?.role==='user'&&auth.value.token.startsWith('web.')){
    const saved=localStorage.getItem('tl-user')
    if(saved&&saved===JSON.stringify(auth.value))localStorage.removeItem('tl-user')
  }
  if(auth.value?.token==='remembered')localStorage.removeItem('tl-admin-until')
  closePassword()
  ratesOpen.value=false
  auth.value=undefined;state.value=undefined;metrics.value=undefined
  resetRefresh()
  versions.value=[];devices.value=[];form.username=notice.value=''
  clearForm()
  recoveryOpen.value=registered.value=false
  page.value='';useToken('');sessionStorage.removeItem('tl-admin')
  mobile.value=false;lastState=lastMetrics=0
}
function expired(){clear();error.value='会话已结束，请重新登录'}
const personal=ref<{hasDraft:()=>boolean}>()
async function logout(){
  if(working.value)return
  if(personal.value?.hasDraft()&&!window.confirm('账本还有未保存的修改。确认退出并丢弃草稿？'))return
  working.value=true
  if(admin.value)cancelRefresh()
  try{await request(admin.value?'/panel/logout':'/v1/logout','POST');error.value=''}
  catch{error.value='已清除浏览器会话，远端退出未确认'}
  finally{clear();working.value=false}
}
async function refresh(kind:RefreshKind='full'){
  const current=auth.value
  if(!current||(current.role==='admin'&&working.value))return
  const job=begin(kind),onlyMetrics=kind==='metrics'
  if(!job)return
  try{
    if(current.role==='admin'){
      const [s,m]=await Promise.all([
        onlyMetrics?null:request<Operator>('/panel/state','GET',undefined,false,job),
        request<Metrics>('/panel/metrics','GET',undefined,false,job)
      ])
      if(!job.current())return
      if(!validPanelMetrics(m)||(!onlyMetrics&&(!s||!validPanelState(s))))throw new SyntaxError()
      if(s){
        state.value=s
        if(page.value==='AI 网关'&&!s.configured&&!s.paused)page.value='系统概览'
      }
      metrics.value=m
      lastMetrics=Date.now()
    }else{
      const [v,d,h]=await Promise.all([request<Version[]>('/v1/backups'),request<Device[]>('/v1/devices'),request<{advice:boolean}>('/healthz')])
      if(!job.current())return
      versions.value=v;devices.value=d;advice.value=h.advice
    }
    if(!onlyMetrics)lastState=Date.now()
    job.finish()
  }catch(e){
    if(!job.current())return
    lastMetrics=lastState=Date.now()
    job.finish(message(e))
  }
}
function enter(a:Auth){
  auth.value=a;mode.value=a.role
  useToken(a.token)
  if(a.role==='user'&&/^web\.[a-f0-9]{32}$/.test(a.token))localStorage.setItem('tl-user',JSON.stringify(a))
  if(a.role==='admin'){
    if(a.token==='remembered'){
      localStorage.setItem('tl-admin-until',String(a.expires))
      sessionStorage.removeItem('tl-admin')
    }else sessionStorage.setItem('tl-admin',JSON.stringify({...a,byTicket:byTicket.value}))
  }
  page.value=a.role==='admin'?'系统概览':'账本分析'
  refresh()
}
function selectMode(target:'admin'|'user',next:AuthAction='login'){
  if(working.value)return
  clearForm()
  mode.value=target;action.value=next;error.value=''
  if(online)history.replaceState(null,'',location.pathname+(target==='admin'?'?admin':''))
  if(target==='user'&&online&&next==='login')restoreUser()
  if(target==='admin'&&online){
    useTicket.value=false
    if(!restoreTicket())restoreRemembered()
  }
}
async function login(){
  if(working.value)return
  working.value=true;error.value='';resetDone.value=false
  try{
    if(mode.value==='admin'){
      const body=useTicket.value?{ticket:ticket.value.trim()}:{username:adminName.value.trim(),password:adminPass.value,remember:remember.value}
      const reply=await request<Auth>('/panel/login','POST',body)
      byTicket.value=useTicket.value
      working.value=false
      enter(loginSession(reply,'admin'))
    }else{
      const body=authBody(action.value,form)
      if(reset.value){
        const reply=await request<{ok:boolean}>('/v1/reset-password','POST',body)
        if(reply?.ok!==true)throw Error('未能确认密码已重置，请尝试用新密码登录')
        clearForm()
        form.username=body.username
        resetDone.value=true
        return
      }
      const credentials=!register.value&&online&&remember.value?{...body,remember:true}:body
      const reply=await request<Auth>(register.value?'/v1/register':'/v1/login','POST',credentials)
      const session=loginSession(reply,'user')
      registered.value=register.value
      clearForm()
      form.username=''
      enter(session)
    }
  }catch(e){
    if(register.value&&e instanceof RequestError&&e.status===403)replaceInvite()
    error.value=message(e)
  }
  finally{working.value=false;ticket.value=adminPass.value=''}
}
function toggle(){if(window.innerWidth<900)mobile.value=!mobile.value;else compact.value=!compact.value}
function closeRail(e:KeyboardEvent){if(e.key==='Escape'&&mobile.value)mobile.value=false}
function resize(){if(window.innerWidth>=900)mobile.value=false}
function tick(){
  clock.value=Date.now()
  if(!auth.value)return
  if(!remaining.value){expired();return}
  if(document.hidden || !admin.value || interval.value===0)return
  const period=interval.value*1000,overview=page.value==='系统概览'
  // 时钟回拨时重建基准。离线后按所选周期重读完整快照，不等概览的慢速轮询。
  if(clock.value<lastMetrics||clock.value-lastState>=(overview&&!offline.value?15000:period))refresh('poll')
  else if(overview&&clock.value-lastMetrics>=period)refresh('metrics')
}
function readEntry(){
  const entry=parseEntry(location.hash)
  if(location.hash)history.replaceState(null,'',location.pathname)
  if(entry.kind==='empty')return
  if(auth.value){notify('请在未登录的浏览器中打开此链接');return}
  if(working.value)return
  if(entry.kind==='ticket'){
    clearForm()
    mode.value='admin'
    if(online)history.replaceState(null,'',location.pathname+'?admin')
    useTicket.value=true
    ticket.value=entry.value
    login()
  }else if(entry.kind==='invite'){
    selectMode('user','register')
    form.invite=entry.value;prefilled.value=true
  }else{
    selectMode(mode.value)
    error.value='链接格式无效，请重新获取'
  }
}
onMounted(()=>{
  window.addEventListener('keydown',closeRail)
  window.addEventListener('resize',resize)
  window.addEventListener('session-ended',expired)
  loop=window.setInterval(tick,500)
  window.addEventListener('hashchange',readEntry)
  if(['ticket','invite'].includes(parseEntry(location.hash).kind)){readEntry();return}
  if(mode.value==='user'&&online&&!location.hash)restoreUser()
  if(mode.value==='admin'&&!restoreTicket())restoreRemembered()
  readEntry()
})
function restoreUser(){
  const saved=localStorage.getItem('tl-user')
  if(!saved)return
  try{
    const a=loginSession(JSON.parse(saved),'user')
    if(!/^web\.[a-f0-9]{32}$/.test(a.token))throw Error()
    enter(a)
  }catch{localStorage.removeItem('tl-user')}
}
function restoreTicket(){
  const saved=sessionStorage.getItem('tl-admin')
  if(saved)try{
    const a=JSON.parse(saved)
    if(a.role==='admin'){
      const session=loginSession(a,'admin')
      byTicket.value=a.byTicket===true
      enter(session)
    }
    else clear()
  }catch{clear()}
  return !!auth.value
}
function restoreRemembered(){
  const until=Number(localStorage.getItem('tl-admin-until'))
  if(!auth.value&&online&&until>Date.now()/1000){
    byTicket.value=false
    enter({username:'管理员',role:'admin',token:'remembered',expires:until})
  }
}
onBeforeUnmount(()=>{if(admin.value)cancelRefresh();window.removeEventListener('keydown',closeRail);window.removeEventListener('resize',resize);clearInterval(loop);window.removeEventListener('session-ended',expired);window.removeEventListener('hashchange',readEntry)})
</script>
<template>
  <main v-if="!auth" class="login">
    <div class="loginframe">
      <section class="art">
        <div class="logo">
          <img :src="brandMark" width="36" height="36" alt="智溯记账">
          <span class="wordmark" aria-hidden="true">智溯记账</span>
        </div>
        <svg class="waves" viewBox="0 0 500 320" preserveAspectRatio="none" aria-hidden="true">
          <path v-for="i in 34" :key="i" :d="'M -5 '+(130+i*4)+' C 180 '+(370-i*6)+' 250 '+(-90+i*9)+' 505 '+(65+i*6)" fill="none" stroke="currentColor" :opacity="0.18+i/65" stroke-width="1.3"/>
        </svg>
        <span class="secure"><ShieldCheck/>{{online?'HTTPS 连接':'本机访问'}} · 加密备份</span>
      </section>
      <section class="credentials" :class="{enroll:register||reset}">
        <div class="between"><h1>{{reset?'重置登录密码':register?'注册账本账号':mode==='admin'?'管理员登录':'登录个人账本'}}</h1><button aria-label="切换主题" @click="dark=!dark"><Sun v-if="dark"/><Moon v-else/></button></div>
        <form :novalidate="mode==='user'" @submit.prevent="login">
          <template v-if="mode==='admin'">
            <template v-if="!useTicket">
              <label>管理员账号<input v-model="adminName" autocomplete="username" required></label>
              <label>管理员密码<input v-model="adminPass" type="password" autocomplete="current-password" maxlength="128" required></label>
              <label style="display:flex;align-items:center;gap:8px"><input type="checkbox" v-model="remember" style="width:16px;height:16px;min-height:0">在此设备记住登录 7 天</label>
              <p>首次设置或忘记密码时，请用一次性登录票进入控制台。</p>
            </template>
            <template v-else>
            <div class="access-note" v-if="online">
              <p>电脑上双击「公网管理登录.cmd」即可进入。</p>
              <p>手机登录时，在管理电脑运行「获取公网登录票.cmd」，在下方填入两分钟内有效的登录票。</p>
            </div>
            <p v-else>双击「启动控制台.cmd」自动登录，或输入两分钟内有效的本机管理登录票。</p>
            <label>一次性登录票<input type="password" v-model="ticket" autocomplete="off" placeholder="请使用管理登录票，邀请码仅用于注册" required></label>
            </template>
            <button v-if="online" type="button" class="text" :disabled="working" @click="clearForm();error='';useTicket=!useTicket">{{useTicket?'使用管理员密码':'使用一次性登录票'}}</button>
          </template>
          <template v-else>
            <div v-if="joinLink" class="access-note handoff">
              <a class="text" :href="working?undefined:joinLink" referrerpolicy="no-referrer"><Smartphone/>在安卓应用中注册</a>
              <p class="help">已安装智溯记账可直接带入邀请码，也可以继续在网页注册。</p>
            </div>
            <div v-if="reset" class="access-note">
              <p>使用已保存的恢复码。没有可用的码时，请联系管理员线下核验身份并获取临时恢复码。</p>
              <p>重置后所有设备都会退出登录。旧加密备份仍需原备份密码解密。</p>
            </div>
            <p v-if="resetDone" class="access-note" role="status">登录密码已重置，所有设备已退出。请使用新密码登录。</p>
            <label>用户名<input v-model="form.username" autocomplete="username" autocapitalize="none" spellcheck="false" placeholder="3 至 32 位英文字母、数字或下划线" :disabled="working" required></label>
            <label v-if="reset">恢复码<input type="password" v-model="form.code" autocomplete="off" placeholder="32 位，区分大小写" :disabled="working" required></label>
            <label>{{reset?'新密码':'登录密码'}}<input type="password" v-model="form.password" :autocomplete="register||reset?'new-password':'current-password'" placeholder="12 至 128 个字符，区分大小写" :disabled="working" required></label>
            <label v-if="online&&!register&&!reset" class="remember-user">
              <input type="checkbox" aria-label="在此设备记住登录 7 天" aria-describedby="remember-help" v-model="remember" :disabled="working">在此设备记住登录 7 天
              <small id="remember-help">仅保留账号登录，账本仍需解锁。</small>
            </label>
            <label v-if="register||reset">确认密码<input type="password" v-model="form.confirmation" autocomplete="new-password" placeholder="再次输入密码" :disabled="working" required></label>
            <template v-if="register">
              <div v-if="prefilled" class="between access-note">
                <span class="secure"><ShieldCheck/>邀请码已填入</span>
                <button class="text" type="button" :disabled="working" @click="replaceInvite">更换</button>
              </div>
              <div v-else>
                <label>邀请码<input type="password" v-model="form.invite" autocomplete="off" placeholder="27 位，区分大小写" :disabled="working" required></label>
                <p class="help">请向管理员索取一次性邀请码，也可以直接打开注册链接。</p>
              </div>
            </template>
          </template>
          <p v-if="error" class="failure" role="alert">{{error}}</p>
          <button class="primary" :disabled="working">{{working?'连接中…':mode==='admin'?'进入控制台':reset?'重置密码':register?'注册并登录':'登录账本'}}<ArrowRight/></button>
          <template v-if="mode==='user'">
            <button v-if="register||reset" class="text" type="button" @click="selectMode('user')" :disabled="working">返回登录</button>
            <div v-else class="between">
              <button class="text" type="button" @click="selectMode('user','register')" :disabled="working">使用邀请码注册</button>
              <button class="text" type="button" @click="selectMode('user','reset')" :disabled="working">忘记密码</button>
            </div>
          </template>
        </form>
        <button v-if="!register&&!reset" class="text" :disabled="working" @click="selectMode(mode==='admin'?'user':'admin')">
          {{mode==='admin'?'返回个人账本':'管理员入口'}}
        </button>
      </section>
    </div>
  </main>
  <div v-else class="layout" :class="{compact,mobile,management:admin}">
    <div v-if="mobile" class="scrim" @click="mobile=false"></div>
    <aside ref="rail" :aria-label="admin?'管理导航':undefined">
      <div class="logo">
        <img :src="brandMark" width="36" height="36" alt="智溯记账">
        <span class="wordmark" aria-hidden="true">智溯记账</span>
        <button class="close" aria-label="关闭导航" @click="mobile=false"><X/></button>
      </div>
      <nav :aria-label="admin?'后台导航':'个人导航'">
        <template v-for="group in (admin?adminNav:userNav)" :key="group.name">
          <small>{{group.name}}</small>
          <button v-for="[title,icon] in group.items" v-show="title!=='AI 网关'||state?.configured||state?.paused" :key="title" :class="{active:page===title}" :aria-current="page===title?'page':undefined" :title="title" :aria-label="title" @click="go(title)">
            <component :is="icon"/><span>{{title}}</span>
          </button>
        </template>
      </nav>
      <div class="railfoot">
        <div class="lock"><ShieldCheck/><span>{{admin?'管理员会话':'个人会话'}}<small>{{remaining>60?Math.ceil(remaining/1440)+' 天内到期':remaining+' 分钟后到期'}}</small></span></div>
        <button title="退出登录" aria-label="退出登录" @click="logout"><LogOut/><span>退出登录</span></button>
      </div>
    </aside>
    <div class="workspace" :inert="admin&&mobile">
      <header>
        <button ref="railButton" aria-label="折叠导航" title="折叠或展开导航" @click="toggle"><PanelLeft/></button>
        <span class="crumb">{{admin?'管理控制台':'个人空间'}}<ChevronRight/>{{page}}</span>
        <AdminJump v-if="admin" :items="navLinks" :page @open="go"/>
        <div class="right">
          <span class="online" :class="{disconnected:offline}"><i></i>{{offline?'连接中断':updated?'服务在线':'连接中'}}</span>
          <button class="exchange-entry" aria-label="参考汇率" title="参考汇率" @click="ratesOpen=true"><ArrowLeftRight/><span>汇率</span></button>
          <button aria-label="切换主题" title="切换主题" @click="dark=!dark"><Sun v-if="dark"/><Moon v-else/></button>
          <button class="who" :aria-label="admin?'系统信息与密码':'设备与恢复码'" :title="admin?'系统信息与密码':'设备与恢复码'" @click="go(admin?'系统信息':'我的设备')"><i>{{admin?'A':auth.username[0].toUpperCase()}}</i>{{admin?'管理员':auth.username}}</button>
        </div>
      </header>
      <main class="body">
        <div class="heading">
          <div><h1>{{page}}</h1><span v-if="updated&&(admin||page!=='账本分析')">更新于 {{time(updated/1000).slice(-8)}}</span></div>
          <div class="controls">
            <select v-if="admin" v-model.number="interval" aria-label="自动刷新">
              <option v-for="n in [2,5,10,0]" :key="n" :value="n">{{n?'每 '+n+' 秒':'手动刷新'}}</option>
            </select>
            <button v-else-if="page==='我的设备'" class="secondary" @click="recoveryOpen=true"><KeyRound/>恢复码</button>
            <button v-if="admin&&byTicket&&page==='系统概览'" class="secondary ticket-action" @click="editing=true" aria-label="设置管理密码" title="使用一次性登录票设置管理密码"><KeyRound/><span>设置管理密码</span></button>
            <button v-if="admin&&page==='系统信息'" class="secondary" @click="editing=true"><KeyRound/>{{byTicket?'设置管理密码':'修改管理密码'}}</button>
            <button v-if="admin||page!=='账本分析'" class="secondary" aria-label="立即刷新" @click="refresh()" :disabled="refreshing"><RefreshCw :class="{spin:refreshing}"/>刷新</button>
          </div>
        </div>
        <div v-if="!admin&&registered&&loginLink" class="between handoff registered">
          <span>注册成功，可用同一账号登录安卓应用。</span>
          <a class="text" :href="loginLink" referrerpolicy="no-referrer"><Smartphone/>打开安卓应用登录</a>
          <button aria-label="关闭注册提示" @click="registered=false"><X/></button>
        </div>
        <p v-if="offline" role="alert" class="failure" :class="{stale:admin&&updated}">{{offline}} · 数据可能已过期 <button class="text" @click="refresh()">重试</button></p>
        <Admin v-if="admin&&state&&metrics" :page :dark :s="state" :m="metrics" @open="go" @refresh="refresh('changed')" @notify="notify"/>
        <Personal ref="personal" v-else-if="!admin&&updated" :username="auth.username" :page :devices :versions :advice :updated @open="go" @refresh="refresh('changed')" @notify="notify"/>
        <section v-else-if="!offline" class="card empty"><RefreshCw class="spin"/>正在连接服务</section>
      </main>
      <footer class="foot">TraceLedger {{admin?'Web v'+webVersion:'· 智溯记账'}}</footer>
    </div>
    <RateDialog v-if="ratesOpen" @close="ratesOpen=false"/>
    <RecoveryDialog v-if="!admin&&recoveryOpen" :username="auth.username" @close="recoveryOpen=false"/>
    <DialogBox v-if="admin&&editing" :title="byTicket?'设置管理密码':'修改管理密码'" @close="closePassword">
      <p>管理员账号为 admin。保存后，所有管理员会话和未使用的登录票将失效。</p>
      <form @submit.prevent="changePassword" style="display:grid;gap:14px">
        <label v-if="!byTicket">当前密码<input type="password" v-model="current" autocomplete="current-password" required></label>
        <label>新密码<input type="password" v-model="nextPass" autocomplete="new-password" placeholder="12 至 128 位" maxlength="128" required></label>
        <label>确认新密码<input type="password" v-model="repeat" autocomplete="new-password" maxlength="128" required></label>
        <p v-if="changeError" role="alert" class="failure">{{changeError}}</p>
        <button class="primary" :disabled="working">保存并重新登录</button>
      </form>
    </DialogBox>
  </div>
  <div v-if="notice" role="status" class="toast">{{notice}}</div>
</template>
<style scoped>
.handoff a{display:inline-flex;align-items:center;gap:6px;text-decoration:none}
.registered{flex-wrap:wrap;padding:10px 16px;background:var(--accentSoft);border-radius:10px;color:var(--strong);font-size:13px}
.registered span{flex:1 1 200px}
.registered button{min-width:30px;height:30px}
.exchange-entry{width:auto;padding:0 7px;gap:6px;font-size:13px}
.exchange-entry svg{width:17px;height:17px}
@media(max-width:740px){
  .exchange-entry span,.ticket-action span{display:none}
  .exchange-entry{padding:0;width:30px}
  .ticket-action{min-width:34px}
}
@media(max-width:430px){
  .right{gap:5px}.online{font-size:0;gap:0;margin-right:5px}
  .ticket-action{display:none}
  .heading{flex-wrap:wrap;align-items:flex-start}
}
</style>
