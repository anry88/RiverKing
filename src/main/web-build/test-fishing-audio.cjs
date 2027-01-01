'use strict';
// RIV-123: keep the audio loader opportunistic even if downloads finish late.
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const path = require('node:path');
const code = fs.readFileSync(path.join(__dirname,'../resources/webapp/scripts/fishing-audio.js'),'utf8');

(async()=>{
  const played=[], requests=[], events={};
  let next;
  const doc={
    hidden:false, querySelector:()=>({content:'/app/bundles/fishing.mp3'}),
    addEventListener:(type,fn)=>{events[type]=fn;},
  };
  class Context {
    constructor(){this.state='suspended';}
    resume(){this.state='running';return Promise.resolve();}
    decodeAudioData(){return Promise.resolve({});}
    createBufferSource(){return {connect(){},disconnect(){},stop(){},start(_,offset){played.push(offset);}};}
  }
  const window={AudioContext:Context,OfflineAudioContext:Context,addEventListener:doc.addEventListener};
  const connection={downlink:0.4,addEventListener:doc.addEventListener};
  vm.runInNewContext(code,{
    window,document:doc,navigator:{connection},AbortController,performance,
    setTimeout:fn=>{next=fn;return 1;},clearTimeout:()=>{next=null;},
    fetch:(url,opt)=>new Promise((resolve,reject)=>{
      assert.equal(opt.credentials,'omit');
      assert.equal(opt.priority,'low');
      opt.signal.addEventListener('abort',()=>reject(new Error('aborted')));
      requests.push({opt,resolve});
    }),
  });
  const audio=window.fishingAudio;
  audio.activate(true);
  assert.equal(next,null);
  connection.downlink=10;
  events.change();
  const pending=next();
  const release=audio.foreground();
  assert.equal(requests[0].opt.signal.aborted,true);
  await pending;
  assert.equal(next,null);
  release();
  const loading=next();
  events.pointerdown();
  audio.play('bite');
  assert.equal(played.length,0);
  requests[1].resolve({ok:true,headers:{get:()=>null},arrayBuffer:async()=>new ArrayBuffer(16)});
  await loading;
  assert.equal(played.length,0,'no delayed bite');
  audio.play('bite');
  doc.hidden=true;
  events.visibilitychange();
  audio.play('cast');
  doc.hidden=false;
  events.visibilitychange();
  audio.activate(false);
  audio.play('escape');
  audio.activate(true);
  audio.play('reel');
  audio.play('reel');
  audio.setEnabled(false);
  audio.play('bite');
  audio.result(true);
  audio.activate(false);
  audio.activate(true);
  audio.play('hook');
  assert.deepEqual(played,[0.955,1.827]);
  audio.setEnabled(true);
  audio.play('cast');
  assert.deepEqual(played,[0.955,1.827,0]);
  assert.equal(next,null);
  assert.equal(requests.length,2);
  console.log('PASS fishing audio: low bandwidth, cancellation, no replay, hidden tab, reel limit');
})().catch(e=>{console.error(e);process.exitCode=1;});
