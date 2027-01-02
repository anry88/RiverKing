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
const profileBase = {
  id: 70001, username: 'Synthetic profile', language: 'en', coins: 100,
  currentRodId: 1, currentLureId: 1, locationId: 1,
  rods: [{ id: 1, code: 'spark', name: 'Test rod', unlocked: true, unlockKg: 0 }],
  locations: [{id:1,code:'pond',name:'Pond',unlocked:true,unlockKg:0}],
  lures: [{id:1,name:'Worm',displayName:'Fixture Worm',qty:30,icon:'/app/assets/baits/meadow_worm.png'},
    {id:2,name:'Maggot',displayName:'Fixture Maggot',qty:30,icon:'/app/assets/baits/grain_crumble.png'}],
  recent: [], caughtFishIds: [], dailyAvailable: false, autoFish: false,
  capabilities: { shop:['coins'], clubs:true, tournaments:true }
};
const profileFor = autoFish => ({...profileBase, autoFish});
async function scenario(browser, mini, switchBait, recoveryMode=0, hookLoss=0, startLoss=0, autoCast=false, struggleIntensity=0, empty=false) {
  const durable = empty || recoveryMode>0 || hookLoss>0 || startLoss>0;
  const layoutCheck = !durable && !autoCast && recoveryMode === 0;
  const profile = profileFor(autoCast || (layoutCheck && mini));
  if(empty) profile.capabilities={...profile.capabilities,serverBites:true};
  if(layoutCheck){
    profile.lures = [profile.lures[1], {id:3,name:'Empty bait',displayName:'Empty bait',qty:0}, profile.lures[0]];
    profile.rods = [{id:2,name:'Locked rod',unlocked:false,unlockKg:50},
      {id:3,name:'Reserve rod',unlocked:true,unlockKg:10}, ...profile.rods];
  }
  if(switchBait) profile.lures = profile.lures.map(lure=>lure.id===1 ? {...lure,qty:1} : lure);
  let prizes = layoutCheck ? [
    {id:41,packageId:'bundle_whale',displayName:'Whale Crate',qty:1},
    {id:42,packageId:'coins',coins:25,qty:25}
  ] : [];
  const knownId = "f4a7f920-3c48-4c83-943d-f18932abca3a";
  const finishBodies = [];
  const hookBodies = [];
  const startBodies = [];
  let sawRecovery = false;
  const ctx = await browser.newContext({viewport:layoutCheck&&mini?{width:320,height:670}:{width:390,height:844}, isMobile:true, hasTouch:true, deviceScaleFactor:3});
  const page = await ctx.newPage();
  page.setDefaultTimeout(8000);
  const requests = [];
  const errors = [];
  let releaseBait, releaseBobber, releaseAnalytics, cast;
  const baitGate = new Promise(r=>{releaseBait=r;});
  const bobberGate = new Promise(r=>{releaseBobber=r;});
  const analyticsGate = new Promise(r=>{releaseAnalytics=r;});
  page.on('pageerror',e=>errors.push(e.message));
  await page.addInitScript(()=>{
    const start = AudioBufferSourceNode.prototype.start;
    window.cueStarts = [];
    AudioBufferSourceNode.prototype.start = function(when, offset, duration){
      window.cueStarts.push({offset, duration, state:this.context.state});
      return start.apply(this, arguments);
    };
    const decode = BaseAudioContext.prototype.decodeAudioData;
    BaseAudioContext.prototype.decodeAudioData = function(){
      return decode.apply(this,arguments).then(buffer=>{
        window.decodedClip = buffer.duration;
        return buffer;
      });
    };
    const setItem = Storage.prototype.setItem;
    Storage.prototype.setItem = function(key,value){
      if(this===window.localStorage && key==='rk.pending.finish.v2') window.fixtureSavedFinish=true;
      return setItem.call(this,key,value);
    };
    new MutationObserver(()=>{
      if(document.querySelector('[data-fishing-recovery]')) window.fixtureSawRecovery=true;
    }).observe(document,{childList:true,subtree:true});
    Math.random = ()=>0;
    Object.defineProperty(navigator,'connection',{configurable:true,value:{effectiveType:'4g',downlink:10,saveData:false}});
  });
  await page.route('**/*',async req=>{
    const url = new URL(req.request().url());
    const p = url.pathname;
    if(url.hostname==='tganalytics.xyz'){
      await analyticsGate;
      return req.fulfill({contentType:'application/javascript',body:
        'window.telegramAnalytics={init(){window.fixtureAnalyticsStarted=true;},track(){}};'});
    }
    if(url.hostname==='telegram.org'){
      const tg = mini ? 'synthetic-only' : '';
      return req.fulfill({contentType:'application/javascript',
        body:`window.fixtureTgHandlers={};window.fixtureFullscreenCalls=0;window.Telegram={WebApp:{
          initData:${JSON.stringify(tg)}, platform:${layoutCheck&&mini?'"android"':'"ios"'}, viewportHeight:${layoutCheck&&mini?670:750},
          isFullscreen:false,safeAreaInset:{top:27,bottom:16},contentSafeAreaInset:{top:54,bottom:12},
          ready(){}, requestFullscreen(){window.fixtureFullscreenCalls++;this.isFullscreen=true}, expand(){},
          onEvent(name,handler){window.fixtureTgHandlers[name]=handler},offEvent(){},isVersionAtLeast(){return true}
        }};`});
    }
    if(url.origin!==origin) return req.fulfill({status:204});
    requests.push({path:p, method:req.request().method()});
    const json=data=>req.fulfill({json:data});
    if(p==='/app/config.js') return req.fulfill({contentType:'application/javascript',
      body:'window.APP_CONFIG='+JSON.stringify({devMode:false,durableFishingV2:durable,
        tgAnalytics:layoutCheck?{token:'fixture-analytics'}:undefined})+';'});
    if(p==='/api/browser/session') return json({authenticated:true,csrfToken:'fixture-only',profile});
    if(p==='/api/auth/telegram'||p==='/api/me') return json(profile);
    if(p==='/api/fishing/book'){
      const keep=url.searchParams.get('page')==='keep';
      return json({title:keep?'Keepnet':'Workshop',rows:keep?[{label:'Medium 1',group:'Predator'}]:[{label:'Recipe',target:'r.1'}]});
    }
    if(p==='/api/prizes') return json(prizes);
    if(p.startsWith('/api/prizes/') && p.endsWith('/claim')){
      assert.equal(url.searchParams.get('source'),'tournament');
      const id=Number(p.split('/')[3]);
      assert.ok(prizes.some(prize=>prize.id===id),'claim is submitted once for a pending prize');
      prizes=prizes.filter(prize=>prize.id!==id);
      return json({});
    }
    if(p==='/api/start-cast'||p==='/api/fishing/v2/start'){
      startBodies.push(req.request().postData());
      if(empty) return json({castId:knownId,result:{currentLureId:switchBait?null:1,lureChanged:switchBait,castId:knownId,hasBite:false,waitSeconds:30}});
      if(durable && startLoss>0 && startBodies.length<=startLoss) return req.abort('connectionreset');
      const result={currentLureId:switchBait?2:1,lureChanged:switchBait,catchArtHint:'Щука'};
      if(hookLoss>0) Object.assign(result,{hasBite:true,waitSeconds:5});
      return json(durable?{castId:knownId,result}:result);
    }
    if(layoutCheck && mini && p.includes('/web-startup/menu/bobber-')) await bobberGate;
    if(p==='/fixture/broken.png') return req.fulfill({status:404});
    if(p==='/api/lure/2') {
      if(autoCast && !switchBait) await baitGate;
      return json({ok:true});
    }
    if(p==='/api/hook'||p.endsWith('/'+knownId+'/hook')) {
      hookBodies.push(req.request().postData());
      if(durable && hookLoss>0 && hookBodies.length<=hookLoss) return req.abort('connectionreset');
      return json({success:true,autoFish:autoCast,
        hookedFish:{fish:'Окунь',rarity:'COMMON'},challenge:{tapGoal:1,durationMs:6000,struggleIntensity}});
    }
    if(p==='/api/cast'||p.endsWith('/'+knownId+'/finish')) {
      finishBodies.push(req.request().postData());
      cast=JSON.parse(finishBodies.at(-1));
      if(recoveryMode===-1||finishBodies.length<=recoveryMode) return req.abort('connectionreset');
      return json({caught:true,autoFish:autoCast,totalCoins:104,coins:4,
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
    if(layoutCheck){
      await page.locator('script[data-tg-analytics]').waitFor({state:'attached'});
      assert.equal(await page.evaluate(()=>document.readyState),'complete','analytics does not hold the document load event');
      assert.equal(await page.evaluate(()=>window.fixtureAnalyticsStarted),undefined);
      releaseAnalytics();
      await page.waitForFunction(()=>window.fixtureAnalyticsStarted);
      assert.deepEqual(await page.locator('.app-footer button').allTextContents(),['Fishing','Leaders','Catalog','Club','Shop']);
      assert.equal(await page.locator('.rk-setup button').count(),3);
      assert.ok(await page.locator('.rk-setup').evaluate(el=>el.scrollWidth===el.clientWidth),'setup fits without scrolling');
      for(const [picker, chip, expected] of [
        ['bait',/Bait.*Fixture Worm/i,['Fixture Worm','Fixture Maggot','Empty bait']],
        ['rod',/Rod.*Test rod/i,['Test rod','Locked rod','Reserve rod']]
      ]){
        const opener = page.getByRole('button',{name:chip});
        const list = page.locator(`[data-tackle-picker="${picker}"]`);
        const close = page.locator('dialog[open] [aria-label]').first();
        await opener.click();
        const cards = await list.locator(':scope > *').allTextContents();
        assert.equal(cards.length,expected.length);
        expected.forEach((title,index)=>assert.ok(cards[index].includes(title),`${title} is card ${index+1}`));
        await list.evaluate(node=>{node.style.maxHeight='60px'; node.scrollTop=node.scrollHeight;});
        assert.ok(await list.evaluate(node=>node.scrollTop>0));
        await close.click();
        await opener.click();
        assert.equal(await list.evaluate(node=>node.scrollTop),0,'reopening shows the current tackle at the top');
        await close.click();
        await list.waitFor({state:'detached'});
      }
      if(mini){
        const bobber=page.locator(stage).locator('img[alt="bobber"]');
        const placeholder=await bobber.evaluate(img=>({
          src:img.getAttribute('src'), visibility:getComputedStyle(img).visibility, width:img.getBoundingClientRect().width,
        }));
        assert.match(placeholder.src,/^data:image\/gif;/,'unresolved image uses inline transparent placeholder');
        assert.equal(placeholder.visibility,'hidden');
        assert.equal(placeholder.width,32,'transparent placeholder keeps the scaled image box');
        releaseBobber();
        await page.waitForFunction(()=> {
          const img=document.querySelector('.pro-fishing-stage img[alt="bobber"]');
          return img?.src.startsWith('blob:') && getComputedStyle(img).visibility==='visible';
        });
        await page.evaluate(()=> {
          const el=document.createElement('div');
          document.body.append(el);
          const root=ReactDOM.createRoot(el);
          root.render(React.createElement(window.QuietImage,{
            id:'fixture-broken',src:'/fixture/broken.png',alt:'Image failed',
            style:{width:40,height:40},onError:()=>{window.fixtureImageFailed=true;},
          }));
        });
        await page.waitForFunction(()=>window.fixtureImageFailed && document.querySelector('#fixture-broken')?.src.startsWith('data:'));
        assert.equal(await page.locator('#fixture-broken').evaluate(img=>getComputedStyle(img).visibility),'hidden');
        assert.equal(await page.locator('#fixture-broken').evaluate(img=>img.getBoundingClientRect().width),40);
      }
      await page.locator('[data-fishing-rod]').waitFor({state:'attached'});
      const measure = await page.locator(stage).evaluate(container=>{
        const stageBox=container.getBoundingClientRect();
        const img=container.querySelector('img[alt="bobber"]');
        const bobber=img.parentElement.getBoundingClientRect();
        const rigElement=container.querySelector('[data-fishing-rig]');
        const rig=rigElement.getBoundingClientRect();
        const line=container.querySelector('[data-fishing-water-line]');
        const end=line.getPointAtLength(line.getTotalLength());
        const guides=container.querySelector('[data-fishing-rod-guides]');
        const rod=container.querySelector('[data-fishing-rod]');
        const butt=window.ROD_PRO_BUTT_ANCHOR;
        const gripAnchor=new DOMPoint(rod.x.baseVal.value+rod.width.baseVal.value*butt.x,
          rod.y.baseVal.value+rod.height.baseVal.value*butt.y).matrixTransform(rod.getScreenCTM());
        const grip=guides.getPointAtLength(0).matrixTransform(guides.getScreenCTM());
        const tip=guides.getPointAtLength(guides.getTotalLength()).matrixTransform(guides.getScreenCTM());
        const x=bobber.x+bobber.width/2, y=bobber.y+bobber.height/2;
        const dx=tip.x-grip.x, dy=tip.y-grip.y;
        return {
          lineStyles:[line,guides].map(path=>{
            const style=getComputedStyle(path);
            const layers=[...path.ownerSVGElement.querySelectorAll('path')].filter(p=>p.getAttribute('d')===path.getAttribute('d'));
            return [style.stroke,style.strokeWidth,layers.length];
          }),
          size:bobber.width,
          baitWidth:rigElement.querySelector('img').getBoundingClientRect().width,
          hiddenGrip:gripAnchor.x>stageBox.right,
          rodClearance:Math.abs(dx*(y-grip.y)-dy*(x-grip.x))/Math.hypot(dx,dy),
          rotation:new DOMMatrixReadOnly(getComputedStyle(img).transform).b,
          upper:[end.x+stageBox.x-bobber.x,end.y+stageBox.y-bobber.y],
          lower:[rig.x+rig.width/2-bobber.x,rig.y-bobber.y],
        };
      });
      for(const style of measure.lineStyles){
        assert.deepEqual(style,['rgba(255, 255, 255, 0.3)','1.2px',1],'line has one translucent stroke and no outline');
      }
      assert.equal(measure.size,32,'the mobile bobber uses the same 80% scale as the rod');
      assert.equal(measure.baitWidth,24,'the mobile bait uses the same 80% scale');
      assert.ok(measure.hiddenGrip,'the end of the rod grip stays outside the scene');
      assert.ok(measure.rodClearance>measure.size/2,'the resting bobber clears the rod');
      assert.ok(Math.abs(measure.rotation)<0.01,'the native tilt of the sprite must not be rotated upright');
      const assertCentered = ({size,upper,lower})=>{
        assert.ok(Math.abs(upper[0]-lower[0])<1,'the main line and leader share the vertical axis');
        assert.ok(Math.abs(upper[0]-size/2)<1.5,'the line axis is centered on the bobber');
        assert.ok(upper[1]>size*0.28 && upper[1]<size*0.46 && lower[1]>size*0.54 && lower[1]<size*0.72,'both line segments overlap the visible body');
      };
      assertCentered(measure);
      const nickname=page.locator('.rk-nickname');
      const nameTop=(await nickname.boundingBox()).y;
      if(mini){
        const toggle=page.getByRole('button',{name:/Auto cast/i});
        const toggleBox=await toggle.boundingBox();
        const navBox=await page.locator('nav.app-footer').boundingBox();
        const stageBox=await page.locator(stage).boundingBox();
        assert.ok(toggleBox.y+toggleBox.height<navBox.y,'auto-cast is above the footer on a narrow Mini App');
        assert.ok(Math.abs(stageBox.height+stageBox.y-(toggleBox.height+toggleBox.y)-16)<2,'auto-cast remains at the bottom');
        assert.ok(Math.abs(stageBox.width+stageBox.x-(toggleBox.width+toggleBox.x)-14)<2,'auto-cast remains at the right');
        assert.ok(nameTop>=81,'nickname is below native Telegram controls and device safe area');
        await page.evaluate(()=>{
          window.Telegram.WebApp.contentSafeAreaInset.top+=10;
          window.fixtureTgHandlers.contentSafeAreaChanged();
        });
        assert.ok((await nickname.boundingBox()).y>=nameTop+9,'safe-area changes reposition the header');
        const after=await toggle.boundingBox();
        assert.ok(after.y+after.height<navBox.y,'a changing safe area must not hide the bottom control');
        assert.equal(await page.evaluate(()=>window.fixtureFullscreenCalls),1,'do not request fullscreen during resize');
      }else{
        assert.ok(nameTop<25,'browser must not reserve Telegram toolbar space');
      }
      console.log((mini?'Mini App safe area and toggle':'Browser header and fishing geometry')+': RIV layout regression passed');
    }
    assert.equal(requests.filter(r=>boards.includes(r.path)).length,0,'no current boards on startup');
    const ripple = page.locator('[data-fishing-ripple]');
    assert.equal(await ripple.count(),0,'idle bobber has no ripple');
    const autoCastToggle = autoCast ? page.getByRole('button',{name:/Auto cast/i}) : null;
    if(autoCastToggle){
      await autoCastToggle.click();
      await page.waitForFunction(()=>{
        const button = [...document.querySelectorAll('button[aria-pressed]')]
          .find(el=>/Auto cast/i.test(el.textContent||''));
        return button?.getAttribute('aria-pressed')==='true';
      });
    }
    // Exercise both a fully decoded sprite and casts started before it is ready.
    if(layoutCheck) await page.waitForFunction(()=>window.decodedClip > 3.85);
    const startSeen=page.waitForRequest(r=>['/api/start-cast','/api/fishing/v2/start'].includes(new URL(r.url()).pathname));
    const box=await page.locator(stage).boundingBox();
    await page.mouse.move(box.x+box.width*0.48,box.y+box.height*0.8);
    await page.mouse.down();
    await page.mouse.move(box.x+box.width*0.56,box.y+box.height*0.36,{steps:7});
    await page.mouse.up();
    await startSeen;
    if(empty){
      const started=Date.now();
      assert.ok(!('autoCast' in (await startSeen).postDataJSON()),'the toggle stays local');
      for(const [name,label] of [['Keepnet','Medium 1'],['Workshop','Recipe']]){
        await page.getByRole('button',{name,exact:true}).click();
        await page.locator('dialog[open]').getByText(label,{exact:true}).waitFor();
        await page.keyboard.press('Escape');
        assert.ok(await page.locator('.rk-setup button').first().isDisabled(),'the cast is still running');
        assert.equal(startBodies.length,1);
      }
      const message=page.getByText('No bites this time',{exact:true});
      await message.waitFor({timeout:35000});
      assert.ok(Date.now()-started>=29950,'no early message');
      assert.equal(startBodies.length,1);
      if(switchBait){
        assert.equal(await autoCastToggle.getAttribute('aria-pressed'),'false');
        await page.waitForTimeout(3500);
        assert.equal(startBodies.length,1,'no recast after using the last bait');
      }else await page.waitForRequest(r=>r.url().endsWith('/api/fishing/v2/start'));
      assert.equal(hookBodies.length+finishBodies.length,0);
      assert.equal(requests.filter(r=>r.path.startsWith('/api/fishing/v2/') && !r.path.endsWith('/start')).length,0);
      assert.deepEqual(errors,[]);
      const cues = await page.evaluate(()=>window.cueStarts);
      assert.ok(cues.every(s=>s.offset===0 || s.offset===0.55),'no bite or escape sound on an empty cast');
      console.log('Server plan: full empty wait, no poll, no hook',switchBait?'stopped on depletion':'automatic recast');
      return;
    }
    assert.equal(count('schuka'),0,'must not preload before start-cast response');
    if(switchBait) {
      await page.getByRole('button',{name:/Bait.*Fixture Worm.*\(0\)/i}).waitFor();
      if(autoCastToggle){
        await page.waitForFunction(()=>{
          const button = [...document.querySelectorAll('button[aria-pressed]')]
            .find(el=>/Auto cast/i.test(el.textContent||''));
          return button?.getAttribute('aria-pressed')==='false';
        });
        assert.equal(await autoCastToggle.getAttribute('aria-pressed'),'false','using the last lure stops auto-cast');
      }
    }
    if (!switchBait) {
      await page.waitForEvent('response',{predicate:r=>r.url().includes('schuka')});
      assert.equal(count('schuka'),1,'one speculative fetch in unchanged context');
    }
    if(startLoss>0){
      assert.equal(startBodies.length,startLoss+1,'start must replay exactly once per lost reply');
      assert.equal(new Set(startBodies).size,1,'start replay must reuse the identical operation body');
      assert.ok((startBodies[0]||'').includes('operationId'),'start replay must keep a stable operation id');
      assert.equal(await page.locator('[data-fishing-recovery]').count(),0,'one lost start reply stays quiet');
      console.log('v2 start result restored: '+startLoss+' lost reply, same operation and payload, no text');
    }
    await page.locator('[data-fishing-ripple="bite"]').waitFor({state:'attached'});
    const rodCoversBobber = await page.locator(stage).evaluate(container=>{
      const bobber = container.querySelector('img[alt="bobber"]').parentElement.parentElement;
      const rodLayer = container.querySelector('[data-fishing-rod]').closest('svg');
      return getComputedStyle(rodLayer).zIndex === getComputedStyle(bobber).zIndex &&
        Boolean(bobber.compareDocumentPosition(rodLayer) & Node.DOCUMENT_POSITION_FOLLOWING);
    });
    assert.ok(rodCoversBobber,'the rod paints over a bobber in the water');
    const rings = await ripple.locator('circle').evaluateAll(circles => circles.map(circle => {
      const style = getComputedStyle(circle);
      return { duration: style.animationDuration, delay: style.animationDelay, radius: parseFloat(style.r) };
    }));
    assert.equal(rings.length,2,'the bite shows the two Android ripple rings');
    assert.ok(rings.every(ring => ring.duration === '1.4s' && ring.radius > 0));
    assert.notEqual(rings[0].delay,rings[1].delay,'the rings expand out of phase');
    const maxRippleRadiusRatio = () => ripple.evaluate(group =>
      parseFloat(getComputedStyle(group).getPropertyValue('--ripple-end-radius')) / group.ownerSVGElement.width.baseVal.value);
    assert.ok(Math.abs(await maxRippleRadiusRatio() - 0.12) < 0.001,'the initial bite uses the Android baseline');
    const strokeInPixels = await ripple.evaluate(group => Number(group.getAttribute('stroke-width')) * window.devicePixelRatio);
    assert.equal(strokeInPixels,3,'ring stroke is three physical pixels as on Android');
    assert.equal(count('schuka'),switchBait?0:1,'stale hint must not fetch after bait change');
    if(hookLoss>0){
      await page.waitForTimeout(5150);
      assert.equal(hookBodies.length,0,'a planned bite stays actionable after five seconds');
    }
    const hook=page.waitForResponse(r=>['/api/hook','/api/fishing/v2/'+knownId+'/hook'].includes(new URL(r.url()).pathname));
    await page.mouse.click(box.x+box.width*0.55,box.y+box.height*0.46);
    await hook;
    if(hookLoss>0){
      assert.equal(hookBodies.length,hookLoss+1,'hook must replay exactly once per lost reply');
      assert.equal(new Set(hookBodies).size,1,'hook replay must use the identical payload');
      const {reaction}=JSON.parse(hookBodies[0]);
      assert.ok(reaction>=5 && reaction<6,'hook sends elapsed time including grace');
      assert.equal(await page.locator('[data-fishing-recovery]').count(),0,'one lost hook reply stays quiet');
      console.log('v2 hook result restored: '+hookLoss+' lost reply, same cast and payload, no text');
    }
    await page.locator('[data-fishing-ripple="tap"]').waitFor({state:'attached'});
    assert.equal(await ripple.locator('circle').count(),2,'the two rings continue during reeling');
    const expectedRadiusRatio = 0.12 + struggleIntensity * 0.06;
    assert.ok(Math.abs(await maxRippleRadiusRatio() - expectedRadiusRatio) < 0.001,'the rings use the same struggle intensity as Android');
    const legacyRecheck = recoveryMode===-1 ?
      page.waitForResponse(r=>new URL(r.url()).pathname==='/api/me') : null;
    await page.mouse.click(box.x+box.width*0.55,box.y+box.height*0.46);
    if(recoveryMode===-1) {
      await legacyRecheck;
      assert.equal(cast?.success,true,'finalization was sent before losing the reply');
      assert.equal(finishBodies.length,1,'legacy request must not repeat');
      assert.equal(await page.getByText('Could not confirm the result.',{exact:false}).count(),0);
      console.log('Legacy lost response: read-only profile sync, no replay or technical toast');
      return;
    }
    await page.waitForFunction(()=>document.body.innerText.includes('104'));
    assert.equal(await ripple.count(),0,'the rings disappear after reeling');
    if(switchBait) await page.getByRole('button',{name:/Bait.*Fixture Maggot/i}).waitFor();
    assert.equal(cast?.success,true,'fixture confirmed the catch after a successful tap');
    if(layoutCheck){
      const cues = await page.evaluate(()=>window.cueStarts);
      assert.deepEqual(cues.map(s=>s.offset),[0,0.55,0.955,1.56,1.827,2.985],
        'cast, contact, bite, hook, reel and catch each sound once');
      assert.ok(cues.every(s=>s.state==='running'));
      assert.equal(count('.mp3'),1,'one sprite for the whole session');
      await page.evaluate(()=>{
        window.fishingAudio.result(false,'CANCELLED');
        window.fishingAudio.result(false,'NO_BITE');
        window.fishingAudio.result(false,'ESCAPED');
      });
      assert.deepEqual(await page.evaluate(()=>window.cueStarts.slice(-2).map(s=>s.offset)),[2.985,2.274]);
    }
    assert.ok(count('okun')>0,'actual fish art loaded');
    assert.equal(requests.filter(r=>boards.includes(r.path)).length,0,'no live standings while fishing');
    if(durable){
      assert.equal(await page.evaluate(()=>window.fixtureSavedFinish),true,'the submitted finish survives reopening');
      sawRecovery = await page.evaluate(()=>Boolean(window.fixtureSawRecovery));
      assert.equal(sawRecovery,recoveryMode>=2,'show only the quiet indicator after repeated failures');
      assert.equal(await page.locator('[data-fishing-recovery]').count(),0,'remove the indicator after recovery');
      assert.equal(await page.getByText('Could not confirm the result.',{exact:false}).count(),0);
      assert.equal(finishBodies.length,recoveryMode+1);
      assert.equal(new Set(finishBodies).size,1,'replay must use the identical payload');
      assert.equal(requests.filter(r=>r.path==='/api/fishing/v2/'+knownId+'/finish').length,recoveryMode+1);
      console.log('v2 final result restored: '+recoveryMode+' lost replies, same cast and payload, no text');
    }
    if(autoCastToggle){
      const startsBefore = requests.filter(r=>['/api/start-cast','/api/fishing/v2/start'].includes(r.path)).length;
      if(!switchBait){
        assert.equal(await autoCastToggle.getAttribute('aria-pressed'),'true','same active lure leaves auto-cast on');
        await page.getByRole('button',{name:/Bait.*Fixture Worm/i}).click();
        await page.getByRole('button',{name:/Fixture Maggot/i}).click();
        await page.locator('button[aria-pressed="false"]').filter({hasText:'Auto cast'}).waitFor();
      }
      await page.waitForTimeout(4500);
      const startsAfter = requests.filter(r=>['/api/start-cast','/api/fishing/v2/start'].includes(r.path)).length;
      assert.equal(startsAfter,startsBefore,'no automatic cast after lure replacement or while changing it');
      releaseBait();
      await page.getByRole('button',{name:/Bait.*Fixture Maggot/i}).waitFor();
      await autoCastToggle.dispatchEvent('click');
      await page.waitForFunction(()=>{
        const button = [...document.querySelectorAll('button[aria-pressed]')]
          .find(el=>/Auto cast/i.test(el.textContent||''));
        return button?.getAttribute('aria-pressed')==='true';
      });
      console.log('RIV-41: lure change stopped auto-cast; explicit re-enable works');
      assert.deepEqual(errors,[]);
      return;
    }
    const onOpen=boards.map(p=>page.waitForResponse(r=>new URL(r.url()).pathname===p));
    await page.getByRole('button',{name:/^Leaders$/}).click();
    await Promise.all(onOpen);
    assert.equal(requests.filter(r=>boards.includes(r.path)).length,2,'load each board once on entry');
    if(layoutCheck){
      const claim=page.getByRole('button',{name:'Claim',exact:true});
      await page.getByText('Whale Crate',{exact:true}).waitFor();
      assert.equal(await claim.count(),2);
      await claim.first().click();
      await page.getByText('Whale Crate',{exact:true}).waitFor({state:'detached'});
      await claim.click();
      await claim.waitFor({state:'detached'});
      assert.equal(requests.filter(r=>r.path.endsWith('/claim')).length,2);
      assert.equal(prizes.length,0);
    }
    assert.deepEqual(errors,[]);
    console.log((mini?'Telegram emulation':'Browser')+': one confirmed catch; stale hint '+(switchBait?'skipped':'not present')+'; 0 board reads while fishing, 2 on entry');
  } finally { releaseBait(); releaseBobber(); releaseAnalytics(); await ctx.close(); }
}

async function resetInterruptedCast(browser, reload, planned=false) {
  let reads=0;
  const ctx = await browser.newContext({viewport:{width:390,height:844}});
  const id = 'f4a7f920-3c48-4c83-943d-f18932abca3a';
  let active = null;
  let lure = 1;
  let starts = 0;
  let resets = 0;
  let resetAttempts = 0;
  const openPage = async ()=>{
    const page = await ctx.newPage();
    await page.route('**/*',async route=>{
      const url = new URL(route.request().url());
      const p = url.pathname;
      if(url.hostname==='telegram.org') return route.fulfill({contentType:'application/javascript',body:
        "window.Telegram={WebApp:{initData:'fixture',ready(){},expand(){}}};"});
      if(url.origin!==origin) return route.fulfill({status:204});
      if(p==='/app/config.js') return route.fulfill({contentType:'application/javascript',
        body:'window.APP_CONFIG={devMode:false,durableFishingV2:true};'});
      if(p==='/api/me'||p==='/api/auth/telegram') return route.fulfill({json:{...profileFor(false),
        lures:profileBase.lures.map(item=>active && item.id===lure ? {...item,qty:item.qty-1} : item),
        currentLureId:lure,activeFishingCastId:active,capabilities:{...profileBase.capabilities,serverBites:planned}}});
      if(planned && p==='/api/fishing/v2/'+id){
        reads++;
        return route.fulfill({json:{castId:id,phase:'waiting',plan:{
          currentLureId:lure,hasBite:false,waitSeconds:30,remainingMillis:600
        }}});
      }
      if(p==='/api/fishing/v2/start'){
        assert.equal(active,null,'never start over an occupied server slot');
        starts++;
        active=id;
        return route.fulfill({json:{castId:id,result:{currentLureId:lure,
          ...(planned?{hasBite:false,waitSeconds:30}:{})}}});
      }
      if(p===`/api/fishing/v2/${id}/abandon`){
        assert.equal(route.request().method(),'POST');
        resetAttempts++;
        if(!reload && resetAttempts===1) return route.fulfill({status:503});
        resets++;
        active=null;
        return route.fulfill({status:204});
      }
      if(p==='/api/lure/2'){
        assert.equal(active,null,'reset releases equipment selection');
        lure=2;
        return route.fulfill({json:{ok:true}});
      }
      if(p.startsWith('/api/')&&!p.startsWith('/api/assets/')) return route.fulfill({json:[]});
      const rel=p==='/app'?'index.html':p.replace(/^\/api\/assets\//,'assets/').replace(/^\/app\//,'');
      const full=path.resolve(root,rel);
      return full.startsWith(root+path.sep)&&existsSync(full)?route.fulfill({path:full}):route.fulfill({status:404});
    });
    await page.goto(origin+'/app');
    await page.locator(stage).waitFor();
    return page;
  };
  const cast = async page=>{
    const box = await page.locator(stage).boundingBox();
    const started = page.waitForResponse(r=>new URL(r.url()).pathname==='/api/fishing/v2/start');
    await page.mouse.move(box.x+box.width*0.48,box.y+box.height*0.8);
    await page.mouse.down();
    await page.mouse.move(box.x+box.width*0.56,box.y+box.height*0.36,{steps:7});
    await page.mouse.up();
    await started;
    await page.getByRole('button',{name:/Bait.*\(29\)/i}).waitFor();
  };
  try{
    let page = await openPage();
    await cast(page);
    if(reload){
      await page.reload();
    }else{
      await page.close();
      page = await openPage();
    }
    if(planned){
      await page.getByText('No bites this time',{exact:true}).waitFor({timeout:5000});
      assert.equal(starts,1);
      assert.equal(reads,1);
      assert.equal(resetAttempts,0);
      console.log('Reload: recovered the remaining wait once without a refund or a second cast');
      return;
    }
    await page.getByRole('button',{name:/Bait.*Fixture Worm.*\(30\)/i}).click();
    assert.equal(await page.getByRole('button',{name:'Reset cast'}).count(),0);
    await page.getByRole('button',{name:/Fixture Maggot/i}).click();
    await page.getByRole('button',{name:/Bait.*Fixture Maggot/i}).waitFor();
    await page.keyboard.press('Escape');
    await cast(page);
    assert.equal(resets,1);
    assert.equal(resetAttempts,reload?1:2);
    assert.equal(starts,2);
    console.log((reload?'Reload':'Mini App reopen')+': abandoned cast released gear selection and the next cast');
  }finally{ await ctx.close(); }
}

async function reloadPendingFinish(browser, phase, reopen = false) {
  const ctx = await browser.newContext({viewport:{width:390,height:844}});
  const id = 'f4a7f920-3c48-4c83-943d-f18932abca3a';
  const command = {wait:8,reaction:0.4,success:true};
  const receipt = {caught:true,autoFish:false,totalCoins:104,coins:4,
    catch:{id:99,fishId:10,fish:'Окунь',rarity:'COMMON',weight:1,location:'Pond'}};
  const statePath = '/api/fishing/v2/'+id;
  const query = [];
  let activeFishingCastId = phase==='hooked' ? id : null;
  const profile = ()=>({...profileFor(false),activeFishingCastId});
  if(reopen){
    const previousPage = await ctx.newPage();
    await previousPage.route(origin+'/reopen-fixture',route=>route.fulfill({contentType:'text/html',body:''}));
    await previousPage.goto(origin+'/reopen-fixture');
    await previousPage.evaluate(({id,command})=>{
      localStorage.setItem('rk.pending.finish.v2',JSON.stringify({castId:id,owner:70001,command,savedAt:Date.now()}));
    },{id,command});
    await previousPage.close();
  }
  const page = await ctx.newPage();
  if(!reopen) await page.addInitScript(({id,command,phase})=>{
    if(sessionStorage.getItem('riv59-fixture-seeded')) return;
    sessionStorage.setItem('riv59-fixture-seeded','1');
    sessionStorage.setItem('rk.pending.finish.v2',JSON.stringify({
      castId:id, owner:phase==='other-owner'?70002:70001, command, savedAt:Date.now()
    }));
  },{id,command,phase});
  await page.route('**/*',async route=>{
    const u=new URL(route.request().url()), p=u.pathname;
    if(u.origin!==origin) return route.fulfill({status:204});
    if(p==='/app/config.js') return route.fulfill({contentType:'application/javascript',
      body:'window.APP_CONFIG={devMode:false,durableFishingV2:true};'});
    if(p==='/api/browser/session') return route.fulfill({json:{authenticated:true,csrfToken:'fixture-only',profile:profile()}});
    if(p==='/api/me') return route.fulfill({json:profile()});
    if(p.startsWith('/api/fishing/')){
      query.push({path:p,method:route.request().method(),data:route.request().postData()});
      if(p===statePath) return route.fulfill({json:{castId:id,phase,result:phase==='finalized'?receipt:undefined}});
      if(p===statePath+'/finish'){
        activeFishingCastId = null;
        return route.fulfill({json:receipt});
      }
      return route.fulfill({status:500});
    }
    if(p.startsWith('/api/')&&!p.startsWith('/api/assets/')) return route.fulfill({json:[]});
    const rel=p==='/app'?'index.html':p.replace(/^\/api\/assets\//,'assets/').replace(/^\/app\//,'');
    const full=path.resolve(root,rel);
    return full.startsWith(root+path.sep)&&existsSync(full)?route.fulfill({path:full}):route.fulfill({status:404});
  });
  try {
    await page.goto(origin+'/app');
    await page.locator(stage).waitFor();
    await page.waitForFunction(reopen=>(reopen?localStorage:sessionStorage).getItem('rk.pending.finish.v2')===null,reopen);
    if(phase==='other-owner'){
      assert.deepEqual(query,[],'never query or replay a previous account');
    }else if(phase==='finalized'){
      assert.deepEqual(query,[{path:statePath,method:'GET',data:null}],'must not POST an already finalized cast');
    }else{
      assert.deepEqual(query,[{path:statePath,method:'GET',data:null},
        {path:statePath+'/finish',method:'POST',data:JSON.stringify(command)}],'replay only recorded finish after verifying the server phase');
    }
    await page.reload();
    await page.locator(stage).waitFor();
    assert.equal(query.length, phase==='other-owner'?0:phase==='finalized'?1:2,'settled journal is not sent again after reload');
    console.log((reopen?'Reopen ':'Reload ')+phase+': checked server before replay; account scope preserved');
  } finally { await ctx.close(); }
}

async function bookFlow(browser,mini,legacy=false,retryCast=false){
  const page=await browser.newPage({viewport:{width:360,height:740}});
  const profile={...profileBase,capabilities:{...profileBase.capabilities,serverBites:!legacy}};
  if(retryCast) profile.lures=profile.lures.map(l=>l.id===1?{...l,qty:0}:l);
  profile.dailyAvailable=!legacy && !retryCast;
  profile.dailyStreak=2;
  let dailyClaims=0;
  const purchases=[], pages=[];
  await page.route('**/*',async route=>{
    const url=new URL(route.request().url()), p=url.pathname;
    const json=data=>route.fulfill({json:data});
    if(url.hostname==='telegram.org') return route.fulfill({contentType:'application/javascript',
      body:'window.Telegram={WebApp:{initData:"'+(mini?'test':'')+'",ready(){},expand(){}}};'});
    if(url.origin!==origin) return route.fulfill({status:204});
    if(p==='/app/config.js') return route.fulfill({contentType:'application/javascript',body:'window.APP_CONFIG={devMode:false};'});
    if(p==='/api/browser/session') return json({authenticated:true,csrfToken:'fixture-only',profile});
    if(p==='/api/auth/telegram'||p==='/api/me') return json(profile);
    if(p==='/api/daily' && route.request().method()==='POST'){
      dailyClaims++;
      profile.dailyAvailable=false;
      profile.dailyStreak++;
      return json({lures:profile.lures,currentLureId:profile.currentLureId,dailyStreak:profile.dailyStreak});
    }
    if(retryCast && p==='/api/start-cast') return json({currentLureId:2,waitSeconds:30,hasBite:false});
    if(p==='/api/achievements') return json([
      {code:'epic_fisher',name:'In progress',levelIndex:1,progress:1,target:5,claimable:false},
      {code:'simple_fisher',name:'Simple Fisher',levelIndex:1,progress:5,target:5,claimable:true}]);
    if(p==='/api/achievements/simple_fisher/claim') return json({code:'simple_fisher',rewards:[
      {pack:'fresh_topup_s',qty:2,displayName:'Freshwater refill'},
      {pack:'hidden_reward',qty:1}]});
    if(boards.includes(p)) return route.fulfill({status:204});
    if(p==='/api/stats/catch') return json({totalWeight:3,totalCount:4,byRarity:[{rarity:'common',weight:3,count:4}]});
    if(p==='/event-assets/bay.png') return route.fulfill({path:path.join(root,'assets/backgrounds/heron_island.png')});
    if(p==='/api/guide') return json({locations:[{id:1,name:'Pond',fish:[],lures:[]}],
      fish:Array.from({length:10},(_,i)=>({id:i+1,name:'Species '+(i+1),locationIds:[1]})),lures:[],rods:[]});
    if(p==='/api/guide/event-locations') return json({locations:[
      {id:2,name:'Island',imageUrl:'/event-assets/bay.png',isEvent:true,isPastEvent:false,fish:[],lures:[]},
      {id:3,name:'Old Bay',isEvent:true,isPastEvent:true,fish:[],lures:[]}],hasMore:false});
    if(p==='/api/fishing/book'){
      const key=url.searchParams.get('page'), batches=Number(url.searchParams.get('batches'));
      pages.push(key);
      if(key==='pick' && purchases.length===2) return json({title:'Baits',rows:[
        {label:'🟢 Maggot ×15',lureId:2,image:'baits/maggot',effectiveness:'good'}]});
      if(key==='pick' && pages.filter(k=>k==='pick').length===2) return json({title:'Baits',rows:[]});
      if(key==='pick') return json({title:'Baits',intro:'',rows:[
        {label:'🔴 Worm ×30 ✓',lureId:1,image:'baits/earthworm',effectiveness:'weak'},{label:'🟢 Maggot ×30',lureId:2,image:'baits/maggot',effectiveness:'good'}]});
      if(key==='keep') return json({title:'Keepnet',rows:['Small 5','Medium 1','Large 0'].map((label,i)=>({label,group:'Freshwater · Predator',image:'keepnet/fresh_predator_'+['small','medium','large'][i]}))});
      if(key==='baits') return json({title:'Baits',rows:[
        {label:'Corn',group:'Basic',detail:'Carp in still water',target:'b.sweet_corn'},
        {label:'Maggot',group:'Crafted',target:'b.maggot'}]});
      if(key==='rods') return json({title:'Rods',rows:[{label:'Test rod'}]});
      if(key==='b.sweet_corn') return json({title:'Corn',intro:'Catch rarity — common, uncommon, rare.',rows:[
        {label:'🟢 Pond',target:'w.1'},{label:'🟡 Lake',target:'w.2'},{label:'🔴 Ocean',target:'w.3'}]});
      if(key==='fish') return json({title:'Fish',rows:[
        {label:'Pike',target:'f.1',group:'Rare'},{label:'Roach',target:'f.2',group:'Common'}],
        filters:[{group:'Common',label:'Common'},{group:'Rare',label:'Rare'}]});
      if(key==='f.1') return json({title:'Pike',intro:'Predator',rows:[
        {label:'Live bait',target:'b.live',group:'Best baits'},
        {label:'Eel strips',target:'b.eel',group:'Best baits'},
        {label:'Pond',target:'w.1',group:'Waters'}]});
      if(key==='waters') return json({title:'Waters',filters:['Current','Past events'].map(group=>({group,label:group})),
        rows:[{label:'Pond',target:'w.1',group:'Current'},{label:'Island',locationImageUrl:'/event-assets/bay.png',target:'w.2',group:'Current',detail:'Event'},
          {label:'Old Bay',target:'w.3',group:'Past events'}]});
      if(key==='w.3') return json({title:'Old Bay',rows:[]});
      if(key==='w.1') return json({title:'Pond',rows:[{label:'🟡 Corn',target:'b.sweet_corn',image:'baits/sweet_corn'}]});
      if(key==='work') return json({title:'Workshop',rows:[{label:'Maggot',target:'r.2',group:'Ready'}]});
      if(key==='r.2') return json({title:'Maggot',rows:[],quote:{version:1,lureId:2,batches,quantity:batches*5,availableBatches:3}});
    }
    if(p==='/api/crafting/execute'){
      purchases.push(route.request().postDataJSON());
      return purchases.length===1 ? route.abort('connectionreset') : json({quantity:15});
    }
    if(p.startsWith('/api/')&&!p.startsWith('/api/assets/')) return json([]);
    const rel=p==='/app'?'index.html':p.replace(/^\/api\/assets\//,'assets/').replace(/^\/app\//,'');
    const full=path.resolve(root,rel);
    return full.startsWith(root+path.sep)&&existsSync(full)?route.fulfill({path:full}):route.fulfill({status:404});
  });
  try{
    page.on('pageerror',err=>console.error(err.message));
    page.setDefaultTimeout(6500);
    await page.goto(origin+'/app');
    assert.equal(await page.evaluate(()=>window.RK_BROWSER_MODE),!mini);
    if(retryCast){
      const cast=async()=>{
        const box=await page.locator(stage).boundingBox();
        await page.mouse.move(box.x+box.width*0.48,box.y+box.height*0.8);
        await page.mouse.down();
        await page.mouse.move(box.x+box.width*0.56,box.y+box.height*0.36,{steps:7});
        await page.mouse.up();
      };
      const bait=page.getByRole('button',{name:/Bait.*Fixture Worm/i});
      await bait.waitFor();
      await cast();
      const warning=page.locator('.pro-message-toast').filter({hasText:'No baits.'});
      await warning.waitFor();
      await bait.click();
      await page.getByText('🟢 Maggot ×30').click();
      await page.getByRole('button',{name:/Bait.*Fixture Maggot/i}).waitFor();
      await warning.waitFor({state:'detached',timeout:700});
      const started=page.waitForRequest(r=>new URL(r.url()).pathname==='/api/start-cast');
      await cast();
      await started;
      assert.equal(await warning.count(),0);
      console.log(mini?'Mini App':'Browser','no bait warning cleared before retry');
      return;
    }
    if(!legacy){
      await page.locator('.rk-nickname').click();
      await page.getByRole('button',{name:'Settings'}).click();
      const settings=page.getByRole('dialog',{name:'Settings'});
      const checkSurface=async expected=>{
        const colors=await page.evaluate(()=>['body','.app-footer','dialog[open] [data-game-drawer]','.rk-quest','.rk-setup']
          .map(selector=>getComputedStyle(document.querySelector(selector)).backgroundColor));
        const overlay=colors[3];
        assert.deepEqual(colors.slice(0,3),[expected,expected,expected]);
        assert.equal(overlay,expected.replace('rgb(', 'rgba(').replace(')', ', 0.937)'));
        assert.equal(colors[4],overlay);
      };
      assert.equal(await settings.getByRole('button',{name:'Dark'}).getAttribute('aria-pressed'),'true');
      await checkSurface('rgb(23, 58, 62)');
      await settings.getByRole('button',{name:'Light'}).click();
      await checkSurface('rgb(226, 249, 236)');
      assert.equal(await page.evaluate(()=>localStorage.getItem('rk.theme')),'light');
      await page.reload();
      await page.locator('.rk-nickname').waitFor();
      assert.equal(await page.evaluate(()=>document.documentElement.dataset.theme),'light');
      await page.locator('.rk-nickname').click();
      await page.getByRole('button',{name:'Settings'}).click();
      await settings.getByRole('button',{name:'Dark'}).click();
      await checkSurface('rgb(23, 58, 62)');
      await settings.getByRole('switch').click();
      assert.equal(await settings.getByRole('switch').getAttribute('aria-checked'),'false');
      await page.reload();
      await page.locator('.rk-nickname').waitFor();
      assert.equal(await page.evaluate(()=>document.documentElement.dataset.theme),'dark');
      assert.equal(await page.evaluate(()=>window.fishingAudio.enabled),false);
      assert.equal(await page.evaluate(async()=>{await document.fonts.ready;return document.fonts.check('700 16px Nunito','Водоёмы');}),true);
    }
    await page.locator('.rk-nickname').click();
    await page.getByRole('button',{name:'Statistics'}).click();
    await page.locator('dialog[open]').getByText('4 fish').waitFor();
    await page.keyboard.press('Escape');
    await page.locator('.app-header .rk-balance').last().click();
    await page.getByRole('heading',{name:'Shop'}).waitFor();
    const daily=page.getByRole('dialog',{name:'Gift'});
    const claimDaily=daily.getByRole('button',{name:'Tap to claim',exact:true});
    const daySeven=daily.getByText('Day 7',{exact:true});
    if(!legacy){
      await page.getByRole('button',{name:/🎁.*Gift/}).click();
      await claimDaily.click();
      await daySeven.waitFor({state:'detached'});
      assert.equal(dailyClaims,1);
    }
    await page.locator('.app-footer button').first().click();
    await page.getByRole('button',{name:'Gift '+profile.dailyStreak,exact:true}).click();
    await daySeven.waitFor();
    assert.equal(await claimDaily.count(),0);
    await daily.getByRole('button',{name:'Close',exact:true}).click();
    await daySeven.waitFor({state:'detached'});
    assert.equal(dailyClaims,legacy?0:1);
    if(legacy){
      await page.getByRole('button',{name:'Catalog',exact:true}).click();
      await page.getByText('Island',{exact:true}).waitFor();
      await page.waitForFunction(()=>document.querySelector('img[src="/event-assets/bay.png"]')?.naturalWidth>0);
      assert.equal(await page.getByText('Old Bay',{exact:true}).count(),0);
      await page.getByRole('button',{name:'Past events'}).click();
      await page.getByText('Old Bay',{exact:true}).waitFor();
      assert.equal(await page.getByText('Island',{exact:true}).count(),0);
      await page.getByRole('button',{name:'Current',exact:true,disabled:false}).click();
      await page.getByText('Island',{exact:true}).waitFor();
      console.log(mini?'Mini App':'Browser','legacy guide waters OK');
      return;
    }
    await page.getByRole('button',{name:/Bait.*Fixture Worm/i}).click();
    const el=page.locator('dialog[open]');
    await el.getByText('🔴 Worm ×30 ✓').waitFor();
    assert.deepEqual(pages,['pick']);
    assert.equal(await el.locator('[aria-pressed] img').count(),2);
    const drawer = el.locator('[data-game-drawer]');
    const bounds=await drawer.boundingBox();
    assert.ok(Math.abs(bounds.width-360)<1 && Math.abs(bounds.y+bounds.height-740)<1);
    const assertSheet=async ()=>{
      const rect=await drawer.boundingBox();
      assert.ok(rect.width===bounds.width && Math.abs(rect.y+rect.height-740)<1);
    };
    assert.equal(await page.locator('.app-content').evaluate(n=>getComputedStyle(n).overflow),'hidden');
    assert.equal(await el.getByRole('button').count(),4);
    assert.match(await drawer.locator('[data-fishing-book] button').first().innerText(),/^Workshop/);
    await el.getByText('🟢 Maggot ×30').click();
    await page.getByRole('button',{name:/Bait.*Fixture Maggot/i}).waitFor();
    await page.getByRole('button',{name:'Workshop',exact:true}).click();
    await el.getByText('Maggot',{exact:true}).waitFor();
    await page.keyboard.press('Escape');
    await page.getByRole('button',{name:'Keepnet',exact:true}).click();
    await el.getByText('Medium 1').waitFor();
    await assertSheet();
    assert.equal(await el.locator('[data-drawer-scroll]').evaluate(n=>getComputedStyle(n).overscrollBehaviorY),'contain');
    assert.equal(await el.getByText('Freshwater · Predator').count(),1);
    assert.equal(await el.getByRole('searchbox').count(),0);
    await page.keyboard.press('Escape');
    await page.getByRole('button',{name:/Water.*Pond/i}).first().click();
    await assertSheet();
    await page.keyboard.press('Escape');
    assert.equal(await page.getByRole('button',{name:'Workshop'}).count(),1);
    await page.getByRole('button',{name:/Bait.*Fixture Maggot/i}).click();
    await el.getByText('No baits left').waitFor();
    const sameDrawer=await drawer.elementHandle();
    await el.getByRole('button',{name:'Workshop'}).click();
    await el.getByRole('heading',{name:'Workshop'}).waitFor();
    await el.getByText('Maggot').click();
    await el.getByText('MAX 3').click();
    await el.getByText('Craft ×15').click();
    await el.getByText('Retry ×15').click();
    await el.getByText('Crafted +15').waitFor();
    assert.equal(purchases.length,2);
    assert.equal(purchases[0].batches,3);
    assert.ok(purchases[0].operationId);
    assert.deepEqual(purchases[0],purchases[1]);
    assert.ok(await el.evaluate(node=>node.scrollWidth<=node.clientWidth+1));
    await el.getByRole('button',{name:/Back/}).click();
    await el.getByText('Maggot',{exact:true}).waitFor();
    await el.getByRole('button',{name:/Back/}).click();
    await el.getByText('🟢 Maggot ×15').waitFor();
    assert.equal(await el.getAttribute('aria-label'),'Baits');
    assert.ok(await sameDrawer.evaluate(node=>node.isConnected));
    await page.keyboard.press('Escape');
    await page.getByRole('button',{name:'Catalog',exact:true}).click();
    const guide=page.locator('[data-fishing-book]');
    await guide.getByText('Corn',{exact:true}).waitFor();
    assert.equal(await guide.getByRole('heading',{name:'Baits'}).count(),0);
    assert.equal(await guide.locator('.rk-line').getByText(/Basic|Crafted/).count(),2);
    assert.equal(await guide.getByText('Carp in still water').count(),0);
    await guide.getByText('Corn',{exact:true}).click();
    await guide.getByText('🔴 Ocean').waitFor();
    const waitForBaitArt=()=>page.waitForFunction(()=>document.querySelector('[data-fishing-book] section.glass img')?.naturalWidth>1);
    await waitForBaitArt();
    assert.deepEqual(await guide.locator('.rk-line button').filter({hasText:/🟢|🟡|🔴/}).allTextContents(),
      ['🟢 Pond','🟡 Lake','🔴 Ocean']);
    assert.equal(await guide.getByRole('searchbox').count(),0);
    await guide.getByRole('button',{name:'Rods',exact:true}).click();
    await guide.getByText('Test rod').waitFor();
    assert.equal(await guide.getByRole('heading',{name:'Rods'}).count(),0);
    await guide.getByRole('button',{name:'Fish',exact:true}).click();
    await guide.getByText('Roach',{exact:true}).waitFor();
    assert.deepEqual(await guide.locator('select option').allTextContents(),['All','Common','Rare']);
    await guide.locator('select').selectOption('Rare');
    assert.equal(await guide.getByText('Roach',{exact:true}).count(),0);
    if(mini){
      await page.clock.install();
      await page.clock.fastForward(6*60*1000);
    }
    await guide.getByText('Pike',{exact:true}).click();
    await guide.getByText('Eel strips').waitFor();
    assert.equal(await guide.getByText('Best baits',{exact:true}).count(),1);
    assert.equal(await guide.getByRole('searchbox').count(),0);
    if(mini){
      // Backgrounded Telegram WebViews can reload the document between taps.
      await page.clock.fastForward(6*60*1000);
      await guide.getByText('Pond',{exact:true}).click();
      await guide.getByText('🟡 Corn').click();
      await guide.getByText('🔴 Ocean').waitFor();
      await page.reload();
      await guide.getByText('🔴 Ocean').waitFor();
      const back=guide.getByRole('button',{name:/Back/});
      await back.click();
      await guide.getByText('🟡 Corn').waitFor();
      await back.click();
      await guide.getByText('Eel strips').waitFor();
      await page.clock.fastForward(6*60*1000);
      await back.click();
      await guide.getByText('Pike',{exact:true}).waitFor();
      assert.equal(await guide.locator('select').inputValue(),'Rare');
      await page.locator('.app-footer button').first().click();
      await page.reload();
      await page.locator(stage).waitFor();
      await page.getByRole('button',{name:'Catalog',exact:true}).click();
      await guide.getByText('Corn',{exact:true}).waitFor();
    }
    await guide.getByRole('button',{name:'Waters',exact:true}).click();
    await guide.getByText('Island',{exact:true}).waitFor();
    await page.waitForFunction(()=>document.querySelector('img[src="/event-assets/bay.png"]')?.naturalWidth>0);
    assert.equal(await guide.getByText('Old Bay',{exact:true}).count(),0);
    await guide.getByRole('button',{name:'Past events'}).click();
    assert.equal(await guide.getByText('Island',{exact:true}).count(),0);
    assert.equal(await guide.getByText('Pond',{exact:true}).count(),0);
    await guide.getByText('Old Bay',{exact:true}).click();
    await guide.getByRole('heading',{name:'Old Bay'}).waitFor();
    await guide.getByRole('button',{name:/Back/}).click();
    await guide.getByText('Old Bay',{exact:true}).waitFor();
    await guide.getByRole('button',{name:'Current',exact:true}).click();
    await guide.locator('.rk-line').getByText('Pond',{exact:true}).click();
    await guide.locator('.rk-line').getByText('🟡 Corn').waitFor();
    assert.equal(await guide.locator('.rk-line img').count(),1);
    assert.equal(await guide.getByRole('heading',{name:'Pond'}).count(),1);
    assert.equal(await guide.getByRole('searchbox').count(),0);
    await guide.getByText('🟡 Corn').click();
    await guide.locator('.rk-line').getByText('🟢 Pond').waitFor();
    await waitForBaitArt();
    assert.equal(await guide.getByText(/Workshop|Keepnet/).count(),0);
    await page.getByRole('button',{name:'Leaders',exact:true}).click();
    const leaders=page.locator('.rk-leader-tabs');
    assert.deepEqual(await leaders.locator('button').allTextContents(),['Tournaments','Ratings','Achievements']);
    for(const label of ['Tournaments','Ratings','Achievements']){
      await leaders.getByRole('button',{name:label,exact:true}).click();
      assert.equal(await page.getByRole('heading',{name:/^(Leaders|Tournaments|Ratings|Achievements)$/}).count(),0);
      if(label==='Ratings'){
        const filters=page.locator('.rk-rating-filter');
        const picker=page.getByRole('dialog');
        await filters.nth(0).click();
        await picker.getByRole('button',{name:'Yesterday'}).click();
        await filters.nth(1).click();
        await picker.locator('.rk-rating-option').first().click();
        const updated=page.waitForRequest(r=>r.url().includes('/ratings/global/species/7?period=yesterday'));
        await filters.nth(2).click();
        await picker.getByRole('searchbox').fill('cies 7');
        await picker.getByRole('button',{name:'Species 7'}).click();
        await updated;
        assert.equal(await picker.count(),0);
        assert.match(await filters.nth(2).innerText(),/Species 7/);
      }
    }
    await page.locator('.rk-achievement').first().getByRole('button',{name:'Claim reward'}).click();
    await page.getByText('Freshwater refill x2',{exact:true}).waitFor();
    await page.getByText('Reward pack',{exact:true}).waitFor();
    assert.equal(await page.getByText(/fresh_topup_s|hidden_reward/).count(),0);
    assert.ok(!pages.includes('tip'));
    console.log(mini?'Mini App':'Browser','separate picker, keepnet, workshop MAX/retry and waters OK');
  }finally{await page.close();}
}

(async()=>{
  const executablePath=process.env.RIV_CHROME;
  const browser=await chromium.launch({headless:true,executablePath});
  try {
    if(process.env.RIV_CAST_UI_ONLY){
      await Promise.all([
        scenario(browser,true,false,0,0,0,true,0,true),
        scenario(browser,false,true,0,0,0,true,0,true),
        scenario(browser,false,false),
        scenario(browser,true,true,0,0,0,false,9/19),
      ]);
      return;
    }
    if(process.env.RIV_SOUNDS_ONLY){
      await scenario(browser,false,false);
      await scenario(browser,true,true,0,0,0,false,9/19);
      return;
    }
    await Promise.all([bookFlow(browser,true,false,true),bookFlow(browser,false,false,true)]);
    await bookFlow(browser,true);
    await bookFlow(browser,false);
    await bookFlow(browser,true,true);
    await bookFlow(browser,false,true);
    if(process.env.RIV_BOOK_ONLY) return;
    await resetInterruptedCast(browser,true,true);
    await Promise.all([
      scenario(browser,true,false,0,0,0,true,0,true),
      scenario(browser,false,true,0,0,0,true,0,true),
    ]);
    await resetInterruptedCast(browser,true); await resetInterruptedCast(browser,false); await scenario(browser,false,false); await scenario(browser,true,true,0,0,0,false,9/19); await scenario(browser,true,true,0,0,0,true); await scenario(browser,true,false,0,0,0,true,1); await scenario(browser,true,false,-1); await scenario(browser,false,false,1); await scenario(browser,true,false,2); await scenario(browser,false,false,0,1); await scenario(browser,false,false,0,0,1); for(const phase of ["finalized","hooked","other-owner"]) await reloadPendingFinish(browser,phase); for(const phase of ["finalized","hooked"]) await reloadPendingFinish(browser,phase,true); }
  finally { await browser.close(); }
})().catch(err=>{console.error(err);process.exitCode=1;});

