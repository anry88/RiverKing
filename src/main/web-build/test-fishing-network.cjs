'use strict';
// RIV-52/56/60: run against the compiled client with synthetic data only.
// RIV_PLAYWRIGHT=/path/to/playwright RIV_CHROME=/path/to/chrome node test-fishing-network.cjs
const assert = require('node:assert/strict');
const { existsSync } = require('node:fs');
const path = require('node:path');
const { chromium } = require(process.env.RIV_PLAYWRIGHT || 'playwright');
const root = path.resolve(__dirname, '../resources/webapp');
const origin = 'https://riverking.test';
const stage = '.pro-fishing-stage';
const boards = ['/api/tournament/current','/api/events/current'];
const profile = {
  id: 70001, username: 'Synthetic profile', language: 'en', coins: 100,
  currentRodId: 1, currentLureId: 1, locationId: 1,
  rods: [{ id: 1, code: 'spark', name: 'Test rod', unlocked: true, unlockKg: 0 }],
  locations: [{id:1,code:'pond',name:'Pond',unlocked:true,unlockKg:0}],
  lures: [{id:1,name:'Worm',displayName:'Fixture Worm',qty:30},
    {id:2,name:'Maggot',displayName:'Fixture Maggot',qty:30}],
  recent: [], caughtFishIds: [], dailyAvailable: false, autoFish: false,
  capabilities: { shop:['coins'], clubs:true, tournaments:true }
};
async function scenario(browser, mini, switchBait, loseFinalReply=false) {
  const ctx = await browser.newContext({viewport:{width:390,height:844}, isMobile:true, hasTouch:true});
  const page = await ctx.newPage();
  page.setDefaultTimeout(8000);
  const requests = [];
  const errors = [];
  let releaseStart, cast;
  const startGate = new Promise(r=>{releaseStart=r;});
  page.on('pageerror',e=>errors.push(e.message));
  await page.addInitScript(()=>{
    Math.random = ()=>0;
    Object.defineProperty(navigator,'connection',{configurable:true,value:{effectiveType:'4g',downlink:10,saveData:false}});
  });
  await page.route('**/*',async req=>{
    const url = new URL(req.request().url());
    const p = url.pathname;
    if(url.hostname==='telegram.org'){
      const tg = mini ? 'synthetic-only' : '';
      return req.fulfill({contentType:'application/javascript',
        body:'window.Telegram={WebApp:{initData:'+JSON.stringify(tg)+',platform:"ios",viewportHeight:750,ready(){},expand(){},onEvent(){},offEvent(){},isVersionAtLeast(){return false;}}};'});
    }
    if(url.origin!==origin) return req.fulfill({status:204});
    requests.push({path:p, method:req.request().method()});
    const json=data=>req.fulfill({json:data});
    if(p==='/app/config.js') return req.fulfill({contentType:'application/javascript',body:'window.APP_CONFIG={devMode:false};'});
    if(p==='/api/browser/session') return json({authenticated:true,csrfToken:'fixture-only',profile});
    if(p==='/api/auth/telegram'||p==='/api/me') return json(profile);
    if(p==='/api/start-cast'){
      if(switchBait) await startGate;
      return json({currentLureId: switchBait ? 2 : 1,catchArtHint:'Щука'});
    }
    if(p==='/api/lure/2') return json({ok:true});
    if(p==='/api/hook') return json({success:true,autoFish:false,
      hookedFish:{fish:'Окунь',rarity:'COMMON'},challenge:{tapGoal:1,durationMs:6000}});
    if(p==='/api/cast') {
      cast=JSON.parse(req.request().postData());
      if(loseFinalReply) return req.abort('connectionreset');
      return json({caught:true,autoFish:false,totalCoins:104,coins:4,
        catch:{id:99,fishId:10,fish:'Окунь',rarity:'COMMON',weight:1,location:'Pond'}});
    }
    if(boards.includes(p)) return req.fulfill({status:204});
    if(p.startsWith('/api/')&&!p.startsWith('/api/assets/')) return json([]);
    const rel=p==='/app'?'index.html':p.replace(/^\/api\/assets\//,'assets/').replace(/^\/app\//,'');
    const full=path.resolve(root,rel);
    return full.startsWith(root+path.sep)&&existsSync(full) ? req.fulfill({path:full}) : req.fulfill({status:404});
  });
  const count = name => requests.filter(r=>r.path.includes(name)).length;
  try {
    await page.goto(origin+'/app');
    await page.locator(stage).waitFor();
    assert.equal(await page.evaluate(()=>window.RK_BROWSER_MODE),!mini);
    assert.equal(requests.filter(r=>boards.includes(r.path)).length,0,'no current boards on startup');
    const startSeen=page.waitForRequest(r=>new URL(r.url()).pathname==='/api/start-cast');
    const box=await page.locator(stage).boundingBox();
    await page.mouse.move(box.x+box.width*0.48,box.y+box.height*0.8);
    await page.mouse.down();
    await page.mouse.move(box.x+box.width*0.56,box.y+box.height*0.36,{steps:7});
    await page.mouse.up();
    await startSeen;
    assert.equal(count('schuka'),0,'must not preload before start-cast response');
    if(switchBait) {
      await page.getByRole('button',{name:/Baits.*Fixture Worm/i}).click();
      await page.getByRole('button',{name:/Fixture Maggot/i}).click();
      await page.getByRole('button',{name:/Baits.*Fixture Maggot/i}).waitFor();
      releaseStart();
    }
    if (!switchBait) {
      await page.waitForEvent('response',{predicate:r=>r.url().includes('schuka')});
      assert.equal(count('schuka'),1,'one speculative fetch in unchanged context');
    }
    await page.locator('.bite-splash-bite').waitFor();
    assert.equal(count('schuka'),switchBait?0:1,'stale hint must not fetch after bait change');
    const hook=page.waitForResponse(r=>new URL(r.url()).pathname==='/api/hook');
    await page.mouse.click(box.x+box.width*0.55,box.y+box.height*0.46);
    await hook;
    await page.locator('.bite-splash-tap').waitFor();
    await page.mouse.click(box.x+box.width*0.55,box.y+box.height*0.46);
    if(loseFinalReply) {
      await page.getByText('Could not confirm the result. Check your connection.',{exact:true}).first().waitFor();
      assert.equal(cast?.success,true,'finalization was sent before losing the reply');
      assert.equal(requests.filter(r=>r.path==='/api/cast').length,1,'never replay an unconfirmed finalization');
      assert.equal(requests.filter(r=>boards.includes(r.path)).length,0);
      assert.deepEqual(errors,[]);
      console.log('Telegram emulation: lost final response visibly unconfirmed, no POST retry');
      return;
    }
    await page.waitForFunction(()=>document.body.innerText.includes('104'));
    assert.equal(cast?.success,true,'fixture confirmed the catch after a successful tap');
    assert.ok(count('okun')>0,'actual fish art loaded');
    assert.equal(requests.filter(r=>boards.includes(r.path)).length,0,'no live standings while fishing');
    const onOpen=boards.map(p=>page.waitForResponse(r=>new URL(r.url()).pathname===p));
    await page.getByRole('button',{name:/^Tournaments$/}).click();
    await Promise.all(onOpen);
    assert.equal(requests.filter(r=>boards.includes(r.path)).length,2,'load each board once on entry');
    assert.deepEqual(errors,[]);
    console.log((mini?'Telegram emulation':'Browser')+': one confirmed catch; stale hint '+(switchBait?'skipped':'not present')+'; 0 board reads while fishing, 2 on entry');
  } finally { releaseStart(); await ctx.close(); }
}
(async()=>{
  const executablePath=process.env.RIV_CHROME;
  const browser=await chromium.launch({headless:true,executablePath});
  try { await scenario(browser,false,false); await scenario(browser,true,true); await scenario(browser,true,false,true); }
  finally { await browser.close(); }
})().catch(err=>{console.error(err);process.exitCode=1;});

