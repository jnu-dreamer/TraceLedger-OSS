import { computed,ref,watch } from 'vue'
import type { Device } from './api'
import type { Entry } from './ledger'

// 对齐 Android ZeroFareRideRule。商户及商品名整段匹配，费用词限定结尾，避免把坐垫或券当成行程。
const rideMerchant=/^(?:hellobike|(?:哈啰|美团|(?:滴滴)?青桔|共享|松果)(?:出行)?(?:零元|0(?:\.00?)?元)?(?:(?:电?单车|助力车|自行车)(?:骑行)?|骑行)(?:支付|结算)?)$/i
const genericPayment=/^(?:0元全额抵扣|免密\/卡券0元实付|卡券\/免密全额抵扣|(?:骑行)?月卡抵扣)$/
const rideCharge=/(?:骑行(?:费用?|订单|服务费)|(?:单车|助力车)(?:使用费|租赁费|订单))(?:免密支付|支付|结算|抵扣)?(?:$|[·,(:\d-])/
const cardDeduction=/(?:骑行|单车|助力车)卡(?:全额)?(?:抵扣(?!券)|减免|-¥\d)/
// 卡商品和用卡结算分开判断，保留“月卡 + 优惠券抵扣”一类购卡记录。
const passSale=/(?:月|周|季|年|次|会员|骑行|单车|助力车)卡(?!(?:已|全额)?(?:抵扣(?!券)|减免)|-¥\d)/
const other=/购卡|购买|开通|开卡|续费|续卡|充值|押金|维修|装备|头盔|配件|保险|权益包|退款|转账|顺风车|打车/
const compact=(s:string)=>s.normalize('NFKC').replace(/\s/g,'').replace(/哈[罗囉]/g,'哈啰')

function zeroRide(row:Entry){
  if(row.kind!=='EXPENSE'||row.amount!==0n)return false
  const name=compact(row.merchant),detail=compact(row.note||'')
  const text=name+'·'+detail
  if(other.test(text)||passSale.test(text))return false
  if(detail==='免密/卡券0元实付'){
    if(row.rideNotice===false)return false
    if(name==='哈啰出行')return row.rideNotice===true
  }
  if(rideCharge.test(text)||cardDeduction.test(text))return true
  return rideMerchant.test(detail.split('·',1)[0])||
    rideMerchant.test(name)&&(!detail||genericPayment.test(detail))
}

/** 只影响当前视图。按传入范围计数，保留原交易引用和排序。 */
export function rideView(rows:Entry[],hide=false){
  const items=hide?rows.filter(row=>!zeroRide(row)):rows
  return {items,hidden:rows.length-items.length}
}

/** 仅记住当前浏览器的选择。缺少账号名时按当前会话隔离，不写入明文标识。 */
export function useRidePreference(current:()=>Pick<Device,'username'|'id'>|undefined){
  const hidden=ref(false)
  let key='',changed=false
  function save(){
    if(!key)return
    try{
      if(hidden.value)window.localStorage.setItem(key,'1')
      else window.localStorage.removeItem(key)
    }catch{/* 禁用存储时只在当前页面生效 */}
  }
  watch(()=>{
    const d=current()
    return d?.username?'user:'+d.username.toLowerCase():d?.id?'session:'+d.id:''
  },async(owner,_,onCleanup)=>{
    key=''
    hidden.value=changed=false
    if(!owner)return
    let active=true
    onCleanup(()=>active=false)
    try{
      const hash=await crypto.subtle.digest('SHA-256',new TextEncoder().encode('tl-ride:'+owner))
      if(!active)return
      key='tl-hide-rides-'+Array.from(new Uint8Array(hash),b=>b.toString(16).padStart(2,'0')).join('')
      // 读偏好前已手动切换时，保留最新选择。
      if(changed)save()
      else hidden.value=window.localStorage.getItem(key)==='1'
    }catch{/* 无法生成摘要或读取偏好时保留页面内的选择 */}
  },{immediate:true,flush:'sync'})
  return computed({
    get:()=>hidden.value,
    set:(value:boolean)=>{hidden.value=value;changed=true;save()}
  })
}
