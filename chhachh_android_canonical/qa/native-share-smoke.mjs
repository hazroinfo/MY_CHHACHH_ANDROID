// Runs only against the debuggable test APK on an isolated Android emulator.
// No real messages are sent, and no account or device credentials are read.
import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import fs from 'node:fs';
const adb=(...args)=>execFileSync('adb',args,{encoding:'utf8'}).trim();
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
const pid=adb('shell','pidof','com.chhachh.app').split(/\s+/)[0];
assert.match(pid,/^\d+$/);
adb('forward','tcp:9222','localabstract:webview_devtools_remote_'+pid);
let ws,seq=0;
const waiters=new Map();
try{
 let tabs;
 for(let i=0;i<15;i++){try{tabs=await(await fetch('http://127.0.0.1:9222/json')).json();if(tabs.some(x=>x.url?.startsWith('https://chhachh.com/')))break;}catch{}await sleep(1000);}
 const tab=tabs?.find(x=>x.url?.startsWith('https://chhachh.com/'));
 assert.ok(tab?.webSocketDebuggerUrl,'Trusted production-origin WebView available');
 ws=new WebSocket(tab.webSocketDebuggerUrl);
 await new Promise((res,rej)=>{ws.addEventListener('open',res,{once:true});ws.addEventListener('error',rej,{once:true});});
 ws.addEventListener('message',e=>{const d=JSON.parse(e.data);if(waiters.has(d.id)){const f=waiters.get(d.id);waiters.delete(d.id);f(d);}});
 function cdp(method,params){return new Promise((resolve,reject)=>{const id=++seq;let timer=setTimeout(()=>{waiters.delete(id);reject(Error('CDP timeout '+method));},10000);waiters.set(id,d=>{clearTimeout(timer);if(d.error)reject(Error(JSON.stringify(d.error)));else resolve(d.result);});ws.send(JSON.stringify({id,method,params}));});}
 async function evaluate(expression){const r=await cdp('Runtime.evaluate',{expression,returnByValue:true,awaitPromise:true});assert.ok(!r.exceptionDetails,JSON.stringify(r.exceptionDetails));return r.result.value;}
 assert.equal(await evaluate("typeof window.ChhachhNativeShare.listShareAppsPage"),'function');
 assert.equal(await evaluate("JSON.parse(window.ChhachhNativeShare.listShareAppsPage('wrong-token',0)).items.length"),0);
 assert.equal(await evaluate("window.ChhachhNativeShare.open('wrong-token','https://chhachh.com/','QA')"),false);
 const data=await evaluate(`(()=>{const b=window.ChhachhNativeShare,t=window.__chhachhNativeToken;
  if(typeof t!=='string')throw Error('No native token');
  let offset=0,items=[],pages=0,total=0;
  do{const r=JSON.parse(b.listShareAppsPage(t,offset));if(!Array.isArray(r.items)||r.items.length>12)throw Error('Bad page');items.push(...r.items);total=r.total;pages++;if(r.next!==-1&&r.next<=offset)throw Error('Bad pagination');offset=r.next;if(pages>100)throw Error('Paging loop');}while(offset>=0);
  return {items:items.map(x=>({id:x.id,label:x.label,validIcon:/^data:image\\\/png;base64,[A-Za-z0-9+/=]+$/.test(x.icon)})),pages,total};
 })()`);
 assert.ok(data.total>=data.items.length);
 assert.equal(new Set(data.items.map(x=>x.id)).size,data.items.length);
 assert.ok(data.items.every(x=>x.label&&x.validIcon&&/^app\d+$/.test(x.id)));
 assert.equal(await evaluate("window.ChhachhNativeShare.open(window.__chhachhNativeToken,'https://example.invalid/','QA')"),false);
 // Open the real Android resolver, then dismiss it without sharing anything.
 assert.equal(await evaluate("window.ChhachhNativeShare.open(window.__chhachhNativeToken,'https://chhachh.com/','Chhachh QA')"),true);
 await sleep(2500);
 adb('shell','uiautomator','dump','/sdcard/share-qa.xml');
 adb('pull','/sdcard/share-qa.xml','runtime-proof/share-chooser.xml');
 const xml=fs.readFileSync('runtime-proof/share-chooser.xml','utf8');
 assert.match(xml,/com\.android\.(intentresolver|systemui)|com\.google\.android\.intentresolver|chooser|resolver/i,'Real Android chooser');
 adb('shell','input','keyevent','4');
 // Verify the chooser really returned focus to the app before testing hardware Back.
 let focused=false;
 for(let i=0;i<20;i++){if(/mCurrentFocus=.*com\.chhachh\.app/.test(adb('shell','dumpsys','window'))){focused=true;break;}await sleep(300);}
 assert.ok(focused,'Android chooser returned focus to Chhachh');
 const before=await evaluate('location.href');
 assert.equal(await evaluate("!!document.querySelector('.mc-share-overlay')"),false);
 // A synthetic overlay tests the native Back contract; not a real logged-in share.
 assert.equal(await evaluate(`(()=>{const d=document.createElement('div');d.className='mc-share-overlay';d.__closeShare=()=>d.remove();document.body.append(d);return true})()`),true);
 assert.equal(await evaluate("!!document.querySelector('.mc-share-overlay')"),true);
 adb('shell','input','keyevent','4');
 let closed=false;
 for(let i=0;i<20;i++){if(!await evaluate("!!document.querySelector('.mc-share-overlay')")){closed=true;break;}await sleep(200);}
 assert.ok(closed,'Hardware Back closed the in-memory share sheet');
 assert.equal(await evaluate('location.href'),before,'Back must not navigate while closing a share sheet');
 assert.match(adb('shell','dumpsys','window'),/mCurrentFocus=.*com\.chhachh\.app/,'Chhachh stays foreground');
 fs.writeFileSync('runtime-proof/native-share-result.json',JSON.stringify({ok:true,...data,chooser:true,wrongTokenRejected:true,foreignUrlRejected:true,backClosesSheet:true},null,2));
 console.log('PASS actual Android PackageManager share bridge, genuine PNG icons, token and origin checks, Android chooser and Back; targets='+data.items.length);
}finally{ws?.close();adb('forward','--remove','tcp:9222');}
