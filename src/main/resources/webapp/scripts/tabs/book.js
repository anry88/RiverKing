// Restore only navigation within the current Telegram WebView. Pages are always
// fetched again, and the picker, keepnet and workshop never use this state.
const GUIDE_SESSION_KEY = 'rk.guide.v1';
function clearGuideSession(){
  try{ sessionStorage.removeItem(GUIDE_SESSION_KEY); }catch{}
}

function readGuideSession(me){
  if(window.RK_BROWSER_MODE || !me?.capabilities?.serverBites || me.id==null) return null;
  try{
    const saved = JSON.parse(sessionStorage.getItem(GUIDE_SESSION_KEY));
    if(!saved) return null;
    const {stack} = saved;
    if(saved.owner===me.id && Array.isArray(stack) && stack.length<=24 &&
        ['baits','fish','waters','rods','awards'].includes(stack[0]) &&
        stack.slice(1).every(k=>typeof k==='string' && k.length<=64 && /^(?:f\.\d+|w\.\d+(?:\.fish)?|b\.[a-z0-9_]+)$/.test(k))){
      return saved;
    }
    clearGuideSession();
  }catch{}
  return null;
}

function FishingBook({me, initial='baits', onSelect, onClose, onRefresh, achievements}) {
  const tr = (ru,en)=>me.language==='en'?en:ru;
  const workshop = tr('Мастерская','Workshop');
  const sections = onClose ? [] : [
    ['baits',t('baits')], ['fish',t('fish')], ['waters',tr('Водоёмы','Waters')], ['rods',t('rods')],
    ...(achievements ? [['awards',t('achievementsTab')+(achievements.achievementsClaimable?' ●':'')]] : [])
  ];
  const [saved] = React.useState(()=>onClose ? null : readGuideSession(me));
  const [stack,setStack] = React.useState(saved?.stack || [initial]);
  const key = stack[stack.length-1];
  const [count,setCount] = React.useState(1);
  const [revision,reload] = React.useReducer(n=>n+1,0);
  const [page,setPage] = React.useState(null);
  const [failure,setFailure] = React.useState(false);
  const [busy,setBusy] = React.useState(false);
  const [notice,setNotice] = React.useState('');
  const [search,setSearch] = React.useState(typeof saved?.search==='string' ? saved.search : '');
  const [group,setGroup] = React.useState(saved?.language===me.language && typeof saved?.group==='string' ? saved.group : '');
  const operation = React.useRef(null);
  const [caughtOnly,setCaughtOnly] = React.useState(saved?.caughtOnly===true);
  React.useLayoutEffect(()=>{
    if(onClose || window.RK_BROWSER_MODE || me.id==null) return;
    try{
      sessionStorage.setItem(GUIDE_SESSION_KEY, JSON.stringify({
        owner:me.id, language:me.language, stack, search, group, caughtOnly
      }));
    }catch{}
  },[onClose,me.id,me.language,stack,search,group,caughtOnly]);
  const top = React.useRef(null);
  const awards = key==='awards';
  const baitCard = key.startsWith('b.');
  const waterKey = key.startsWith('w.') ? key.replace(/\.fish$/, '') : null;
  const waterPage = key==='waters' || !!waterKey;
  const picker = key==='pick';
  const fishCard = key.startsWith('f.');
  const searchable = !picker && !baitCard && !waterPage && !fishCard && key!=='keep' && !key.startsWith('r.');
  const tabRoot = sections.some(([id])=>id===key);
  React.useEffect(()=>{
    if(awards) achievements.onReloadAchievements?.();
  },[awards]);
  React.useEffect(()=>{
    if(awards) return;
    const request = new AbortController();
    setPage(null);
    setFailure(false);
    fetch('/api/fishing/book?page='+encodeURIComponent(key)+'&batches='+count,
      {credentials:'include',signal:request.signal})
      .then(r=>{ if(!r.ok) throw Error(); return r.json(); })
      .then(data=>{ if(!request.signal.aborted) setPage(data); })
      .catch(()=>{ if(!request.signal.aborted) setFailure(true); });
    return ()=>request.abort();
  },[key,count,revision,me.language,me.id]);
  function navigate(next){
    setPage(null);
    setStack(next.length>24 ? [next[0],...next.slice(-23)] : next);
    if(onClose || next[0]!==stack[0]){
      setSearch(''); setGroup(''); setCaughtOnly(false);
    }
    setCount(1); setNotice('');
    reload();
    const drawer=top.current?.closest('[data-drawer-scroll]');
    if(drawer) drawer.scrollTop=0;
    else top.current?.scrollIntoView({block:'start'});
  }
  async function submitCraft(payload){
    if(busy) return;
    setBusy(true); setNotice('');
    try{
      const r = await fetch('/api/crafting/execute',{method:'POST',credentials:'include',
        headers:{'Content-Type':'application/json'},body:JSON.stringify(payload)});
      const result = await r.json();
      if(!r.ok){
        if(r.status<500){
          operation.current=null;
          setNotice(result.message || t('loadFailed'));
          reload();
          return;
        }
        throw Error();
      }
      operation.current=null;
      setNotice(tr('Готово','Crafted')+' +'+result.quantity);
      setCount(1);
      onRefresh?.();
      reload();
    }catch{
      setNotice(tr('Нет ответа. Повторите той же кнопкой.','No response. Retry with the same button.'));
    }finally{ setBusy(false); }
  }
  const quote = page?.quote;
  function craft(){
    if(!globalThis.crypto?.randomUUID){
      setNotice(tr('Для крафта обновите браузер и откройте игру по HTTPS.', 'Update your browser and open the game over HTTPS to craft.'));
      return;
    }
    if(!operation.current) operation.current={
      version:quote.version,lureId:quote.lureId,batches:quote.batches,operationId:crypto.randomUUID()
    };
    submitCraft(operation.current);
  }
  const button='rounded-xl px-3 min-h-[44px] bg-white/10 hover:bg-white/20 disabled:opacity-40';
  const groups=[...new Set((page?.rows||[]).map(row=>row.group).filter(Boolean))];
  const filters=page?.filters?.length ? page.filters : groups.map(group=>({group,label:group}));
  const rows=page?.rows||[];
  const waterGroup=key==='waters' && filters.length ? (filters.find(f=>f.group===group) || filters[0]).group : null;
  const matches=waterGroup ? rows.filter(r=>r.group===waterGroup) : !searchable ? rows : rows.filter(r=>(!group || group===r.group) &&
    (!caughtOnly || (me.caughtFishIds||[]).includes(Number(r.target?.slice(2)))) &&
    [r.label,r.detail,r.group].join(' ').toLocaleLowerCase().includes(search.trim().toLocaleLowerCase()));
  const pending=operation.current!=null;
  const content = <div className="space-y-3 text-sm pb-6 pt-2" ref={top} data-fishing-book={key} aria-busy={busy}>
    {picker && <button type="button" disabled={busy} onClick={()=>navigate([...stack,'work'])}
      className="w-full flex items-center justify-between rounded-xl px-3 min-h-[44px] bg-emerald-500/10 border border-emerald-500 font-semibold">
      {workshop}<span aria-hidden="true">›</span>
    </button>}
    {(sections.length>0 || stack.length>1) && <div className="flex flex-wrap gap-2">
      {stack.length>1 && <button className={button} disabled={busy||pending} onClick={()=>navigate(stack.slice(0,-1))}>‹ {tr('Назад','Back')}</button>}
      {sections.map(([id,label])=><button key={id} className={button+(id===stack[0]?' bg-emerald-700 ring-1 ring-emerald-300':'')}
        disabled={busy||pending} aria-pressed={id===stack[0]} onClick={()=>navigate([id])}>{label}</button>)}
    </div>}
    {awards ? <AchievementsSection achievements={achievements.achievements||[]} loading={achievements.achievementsLoading}
      error={achievements.achievementsError} onReload={achievements.onReloadAchievements}
      onClaim={achievements.onClaimAchievement} claimInProgress={achievements.claimInProgress}/> : <>
      {notice && <div role="status" className="p-3 rounded-xl bg-emerald-900">{notice}</div>}
      {failure ? <div role="alert">{t('loadFailed')} <button className={button} onClick={reload}>{tr('Повторить','Retry')}</button></div>
        : !page ? <div role="status">{t('loading')}</div> : <>
        {!tabRoot && !picker && !baitCard && !waterPage && key!=='keep' && <section className="glass p-4 rounded-2xl space-y-2">
          {key!=='work' && <h2 className="text-lg font-semibold">{page.title}</h2>}
          {page.intro && <p className="whitespace-pre-line leading-relaxed">{page.intro}</p>}
          {quote && <>
            <div className="flex flex-wrap items-center gap-2">
              <button className={button} disabled={busy||pending||count<=1} onClick={()=>setCount(count-1)}>−</button>
              <span>{tr('Партий','Batches')} {count}</span>
              <button className={button} disabled={busy||pending||count>=quote.availableBatches} onClick={()=>setCount(count+1)}>+</button>
              <button className={button} disabled={busy||pending||!quote.availableBatches} onClick={()=>setCount(quote.availableBatches)}>MAX {quote.availableBatches}</button>
            </div>
            <button className="w-full rounded-xl bg-emerald-600 min-h-[44px] font-semibold disabled:opacity-40"
              disabled={busy||(!pending && count>quote.availableBatches)} onClick={craft}>
              {pending?tr('Повторить','Retry'):tr('Сделать','Craft')} ×{quote.quantity}</button>
          </>}
        </section>}
        {baitCard && <>
          <section className="glass p-4 rounded-2xl space-y-2">
            <div className="flex items-center gap-3">
              <AssetImage src={'/app/assets/baits/'+key.split('.')[1]+'.png'} artSize="thumb" alt=""
                className="w-16 h-16 shrink-0 object-contain"/>
              <h2 className="text-lg font-semibold">{page.title}</h2>
            </div>
            <p className="whitespace-pre-line leading-relaxed">{page.intro}</p>
          </section>
          <h3 className="font-semibold">{tr('Водоёмы','Waters')}</h3>
        </>}
        {waterGroup && <SegmentedControl value={waterGroup} onChange={setGroup}
          items={filters.map(f=>({value:f.group,label:f.label}))}/>}
        {waterKey && <>
          <h2 className="text-lg font-semibold">{page.title}</h2>
          <div className="grid grid-cols-2 gap-1 bg-black/20 rounded-2xl p-1" role="group" aria-label={page.title}>
            {[[waterKey,t('baits')],[waterKey+'.fish',t('fish')]].map(([dest,label])=>
              <button type="button" key={dest} aria-pressed={key===dest} disabled={busy}
                className={'min-h-[44px] rounded-xl font-semibold '+(key===dest?'bg-emerald-700 text-white':'hover:bg-white/10')}
                onClick={()=>{ if(key!==dest) navigate([...stack.slice(0,-1),dest]); }}>{label}</button>)}
          </div>
        </>}
        {searchable && <div className="flex flex-wrap gap-2">
          <input type="search" aria-label={tr('Поиск','Search')} placeholder={tr('Поиск','Search')} value={search}
            onChange={e=>setSearch(e.target.value)} className="min-w-0 flex-1 rounded-xl bg-black/30 px-3 min-h-[44px]"/>
          {key==='fish' && <label className="flex gap-2 items-center min-h-[44px]">
            <input type="checkbox" checked={caughtOnly} onChange={e=>setCaughtOnly(e.target.checked)}/>
            {tr('Пойманные','Caught')}</label>}
          {filters.length>1 && <select className="max-w-full rounded-xl bg-slate-800 px-2 min-h-[44px]" aria-label={tr('Группа','Group')}
            value={group} onChange={e=>setGroup(e.target.value)}>
            <option value="">{tr('Все','All')}</option>{filters.map(f=><option key={f.group} value={f.group}>{f.label}</option>)}
          </select>}
        </div>}
        {!matches.length && !quote && <p>{picker ? tr('Нет приманок','No baits left') : tr('Ничего не найдено','No matches')}</p>}
        {key==='keep' ? groups.map(name=><section key={name} className="rounded-xl glass p-3">
          <h3 className="font-semibold mb-2">{name}</h3>
          <div className="grid grid-cols-3 gap-1">
            {matches.filter(row=>row.group===name).map(row=><div key={row.image} className="text-center text-xs">
              <AssetImage src={'/app/assets/'+row.image+'.png'} alt="" artSize="thumb" className="w-12 h-12 object-contain mx-auto"/>
              <div>{row.label}</div>
            </div>)}
          </div>
        </section>) : picker ? <div className="space-y-2">
          {matches.map(r=><button key={r.lureId} disabled={busy}
            aria-pressed={me.currentLureId===r.lureId}
            className={'w-full flex items-center gap-2 text-left min-h-[44px] p-3 rounded-xl border '+
              (me.currentLureId===r.lureId?'border-emerald-500 bg-emerald-500/10':'border-white/10 hover:bg-white/5')}
            onClick={async()=>{
              setBusy(true);
              try{ if(await onSelect(r.lureId)!==false) onClose(); else setNotice(t('selectBaitFailed')); }
              finally{ setBusy(false); }
            }}>
            {r.image && <AssetImage src={'/app/assets/'+r.image+'.png'} artSize="thumb" alt=""
              className="w-10 h-10 shrink-0 object-contain"/>}
            <span>{r.label}</span>
          </button>)}
        </div> : <div className="grid gap-2 md:grid-cols-2">
          {matches.map((r,i)=>{
            const art=r.image?'/app/assets/'+r.image+'.png':r.target?.startsWith('f.')?FISH_IMG[r.label]:null;
            const tone=['weak','none'].includes(r.effectiveness)?'text-amber-200':r.effectiveness?'text-emerald-300':'opacity-80';
            const Element=r.target?'button':'div';
            return <React.Fragment key={r.target ?? i}>
              {fishCard && r.group && matches[i-1]?.group!==r.group &&
                <h3 className="col-span-full mt-2 font-semibold">{r.group}</h3>}
              <div className="glass rounded-2xl p-3 flex flex-col gap-2"
                style={r.caughtHere===false ? {filter:'grayscale(1)',backgroundColor:'#292f32'} : undefined}>
                <Element className="flex items-center gap-3 text-left w-full min-h-[44px]" disabled={busy||pending}
                  onClick={r.target?()=>navigate([...stack,r.target]):undefined}>
                  {art && <AssetImage src={art} artSize="thumb" alt="" loading="lazy" className="w-14 h-14 shrink-0 object-contain"/>}
                  <span className="flex-1 min-w-0 break-words">
                    {!fishCard && !waterGroup && r.group && <span className={'block text-xs '+tone}>{r.group}</span>}
                    <strong className="block my-1">{r.label}</strong>
                    {key!=='baits' && r.detail && <span className={'block whitespace-pre-line '+tone}>{r.detail}</span>}
                  </span>
                  {r.caughtHere===true && <span className="text-emerald-300 text-lg font-bold" role="img"
                    aria-label={tr('Поймана здесь','Caught here')}>✓</span>}
                  {r.caughtHere===false && <span className="sr-only">{tr('Ещё не поймана здесь','Not caught here yet')}</span>}
                  {r.target && <span aria-hidden="true">›</span>}
                </Element>
              </div>
            </React.Fragment>;
          })}
        </div>}
      </>}
    </>}
  </div>;
  if(!onClose) return content;
  const title = picker ? t('baits') : key==='keep' ? tr('Садок','Keepnet') : workshop;
  return <GameDrawer title={title} onClose={onClose}>{content}</GameDrawer>;
}

function Guide(props){
  if(!props.me.capabilities?.serverBites) return <LegacyGuide {...props}/>;
  return <FishingBook key={props.me.id} me={props.me} achievements={props} onRefresh={props.onRefresh}/>;
}

function BaitsDrawer(props){
  if(!props.me.capabilities?.serverBites) return <LegacyBaitsDrawer {...props}/>;
  return props.open ? <FishingBook {...props} initial="pick"/> : null;
}
