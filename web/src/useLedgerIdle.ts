import {onMounted,onUnmounted,ref} from 'vue'

/** 只有本人的交互可以续期。后台轮询、服务端刷新和标签页重新可见都不延长解锁期。 */
export function useLedgerIdle(expire:()=>void,poll:()=>void){
  const seconds=ref(600)
  let deadline=0,interval=0,nextPull=0
  function valid(){return Date.now()<deadline}
  function stop(){
    window.clearInterval(interval)
    deadline=0
  }
  function check(){
    if(!deadline)return
    const now=Date.now()
    seconds.value=Math.max(0,Math.ceil((deadline-now)/1000))
    if(now>=deadline){stop();expire();return}
    if(now>=nextPull&&!document.hidden){
      nextPull=now+30000
      poll()
    }
  }
  function extend(event:Event){
    if(!event.isTrusted||!deadline||document.hidden)return
    if(!valid()){check();return}
    deadline=Date.now()+600000
    seconds.value=600
  }
  function start(){
    stop()
    deadline=Date.now()+600000
    nextPull=Date.now()+30000
    seconds.value=600
    interval=window.setInterval(check,1000)
  }
  const events=['pointerdown','keydown','wheel','touchmove','input']
  onMounted(()=>{
    for(const name of events)window.addEventListener(name,extend,{capture:true,passive:true})
    document.addEventListener('visibilitychange',check)
  })
  onUnmounted(()=>{
    stop()
    for(const name of events)window.removeEventListener(name,extend,true)
    document.removeEventListener('visibilitychange',check)
  })
  return {start,stop,valid,seconds}
}
