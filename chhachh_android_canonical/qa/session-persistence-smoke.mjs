// Debug-emulator regression only: no credentials, no real session token, no live data writes.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
const pkg='com.chhachh.app';
const probeUrl='https://chhachh.com/__chhachh_session_qa__/never-requested';
const name='chhachh_qa_cookie';
const value='persist-lifecycle-probe';
const adb=(...args)=>execFileSync('adb',args,{encoding:'utf8'}).trim();
const sleep=ms=>new Promise(resolve=>setTimeout(resolve,ms));
let ws, sequence=0;
const pending=new Map();
async function connect(){
  const pid=adb('shell','pidof',pkg).split(/\s+/)[0];
  assert.match(pid,/^\d+$/);
  adb('forward','tcp:9223','localabstract:webview_devtools_remote_'+pid);
  let tab;
  for(let i=0;i<40;i++){
    try { const tabs=await (await fetch('http://127.0.0.1:9223/json')).json(); tab=tabs.find(x=>x.url?.startsWith('https://chhachh.com/')); if(tab?.webSocketDebuggerUrl)break; } catch {}
    await sleep(500);
  }
  assert.ok(tab?.webSocketDebuggerUrl,'Trusted WebView is available');
  ws=new WebSocket(tab.webSocketDebuggerUrl);
  await new Promise((resolve,reject)=>{
    const timer=setTimeout(()=>reject(Error('WebSocket connection timed out')),10000);
    ws.addEventListener('open',()=>{clearTimeout(timer);resolve();},{once:true});
    ws.addEventListener('error',()=>{clearTimeout(timer);reject(Error('WebSocket error'));},{once:true});
  });
  ws.addEventListener('message',e=>{const r=JSON.parse(e.data);const f=pending.get(r.id);if(f){pending.delete(r.id);f(r);}});
  await cdp('Network.enable',{});
}
function cdp(method,params){
  return new Promise((resolve,reject)=>{
    const id=++sequence;
    const timer=setTimeout(()=>{pending.delete(id);reject(Error('CDP timeout '+method));},10000);
    pending.set(id,r=>{clearTimeout(timer);r.error?reject(Error(JSON.stringify(r.error))):resolve(r.result);});
    ws.send(JSON.stringify({id,method,params}));
  });
}
function disconnect(){ws?.close();ws=undefined;adb('forward','--remove','tcp:9223');}
async function probe(){return (await cdp('Network.getCookies',{urls:[probeUrl]})).cookies.find(c=>c.name===name);}
async function restart(){
  // Back is the reported user interaction. HOME also ensures the activity pauses
  // if browser history or an overlay consumed Back. Never clear app data.
  adb('shell','input','keyevent','4');
  adb('shell','input','keyevent','3');
  for(let i=0;i<20;i++){
    if(!/mCurrentFocus=.*com\.chhachh\.app/.test(adb('shell','dumpsys','window')))break;
    await sleep(200);
  }
  assert.doesNotMatch(adb('shell','dumpsys','window').split('\n').find(l=>l.includes('mCurrentFocus'))||'',/com\.chhachh\.app/,'Chhachh left foreground');
  disconnect();
  adb('shell','am','force-stop',pkg);
  adb('shell','am','start','-W','-n',pkg+'/.MainActivity');
  await connect();
}
try {
  await connect();
  const cookie=await cdp('Network.setCookie',{url:probeUrl,name,value,path:'/__chhachh_session_qa__/',secure:true,httpOnly:true,sameSite:'Lax',expires:Math.floor(Date.now()/1000)+3600});
  assert.equal(cookie.success,true);
  const initial=await probe();
  assert.equal(initial?.value,value);
  assert.equal(initial?.httpOnly,true);
  assert.equal(initial?.secure,true);
  assert.equal(initial?.session,false);
  await restart();
  assert.equal((await probe())?.value,value,'Persistent HttpOnly cookie survived Back, background and process restart');
  await cdp('Network.deleteCookies',{name,url:probeUrl,path:'/__chhachh_session_qa__/'});
  assert.equal(await probe(),undefined,'Cookie deletion immediately effective');
  await restart();
  assert.equal(await probe(),undefined,'Deleted cookie was not restored');
  fs.writeFileSync('runtime-proof/session-persistence-result.json',JSON.stringify({ok:true,syntheticCookie:true,realAccountLoginTested:false,persistentHttpOnlyCookie:true,processRestart:true,deletionSurvivedRestart:true},null,2));
  console.log('PASS synthetic persistent HttpOnly cookie survives restart; deletion stays deleted. Real account login not tested.');
}finally{
  if(ws){try{await cdp('Network.deleteCookies',{name,url:probeUrl,path:'/__chhachh_session_qa__/'});}catch{}try{disconnect();}catch{}}
}
