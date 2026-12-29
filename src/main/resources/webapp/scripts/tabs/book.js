function FishingBook({me, initial='baits', onSelect, onClose, onRefresh, achievements}) {
  const tr = (ru,en)=>me.language==='en'?en:ru;
  const sections = [
    ...(onSelect ? [['pick',tr('Выбор','Select')]] : []),
    ['keep',tr('Садок','Keepnet')], ['work',tr('Мастерская','Workshop')],
    ['baits',t('baits')], ['fish',t('fish')], ['waters',t('locations')], ['rods',t('rods')],
    ...(achievements ? [['awards',t('achievementsTab')+(achievements.achievementsClaimable?' ●':'')]] : [])
  ];
  const [stack,setStack] = React.useState([initial]);
  const key = stack[stack.length-1];
  const [count,setCount] = React.useState(1);
  const [revision,reload] = React.useReducer(n=>n+1,0);
  const [page,setPage] = React.useState(null);
  const [failure,setFailure] = React.useState(false);
  const [busy,setBusy] = React.useState(false);
  const [notice,setNotice] = React.useState('');
  const [search,setSearch] = React.useState('');
  const [group,setGroup] = React.useState('');
  const operation = React.useRef(null);
  const [caughtOnly,setCaughtOnly] = React.useState(false);
  const top = React.useRef(null);
  const awards = key==='awards';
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
    setStack(next.slice(-24));
    setSearch(''); setGroup(''); setCaughtOnly(false); setCount(1); setNotice('');
    reload();
    top.current?.scrollIntoView({block:'start'});
  }
  async function submit(url,payload){
    if(busy) return;
    setBusy(true); setNotice('');
    try{
      const r = await fetch(url,{method:'POST',credentials:'include',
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
      if(payload.operationId){
        setNotice(tr('Готово','Crafted')+' +'+result.quantity);
        setCount(1);
        onRefresh?.();
      }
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
    submit('/api/crafting/execute',operation.current);
  }
  const button='rounded-xl px-3 min-h-[44px] bg-white/10 hover:bg-white/20 disabled:opacity-40';
  const groups=[...new Set((page?.rows||[]).map(row=>row.group).filter(Boolean))];
  const matches=(page?.rows||[]).filter(r=>(!group || group===r.group) &&
    (!caughtOnly || (me.caughtFishIds||[]).includes(Number(r.target?.slice(2)))) &&
    [r.label,r.detail,r.group].join(' ').toLocaleLowerCase().includes(search.trim().toLocaleLowerCase()));
  const pending=operation.current!=null;
  return <div className="space-y-3 text-sm pb-6 pt-2" ref={top} data-fishing-book={key} aria-busy={busy}>
    <div className="flex flex-wrap gap-2">
      {stack.length>1 && <button className={button} disabled={busy||pending} onClick={()=>navigate(stack.slice(0,-1))}>‹ {tr('Назад','Back')}</button>}
      {sections.map(([id,label])=><button key={id} className={button+(id===stack[0]?' bg-emerald-700 ring-1 ring-emerald-300':'')}
        disabled={busy||pending} aria-pressed={id===stack[0]} onClick={()=>navigate([id])}>{label}</button>)}
    </div>
    {awards ? <AchievementsSection achievements={achievements.achievements||[]} loading={achievements.achievementsLoading}
      error={achievements.achievementsError} onReload={achievements.onReloadAchievements}
      onClaim={achievements.onClaimAchievement} claimInProgress={achievements.claimInProgress}/> : <>
      {notice && <div role="status" className="p-3 rounded-xl bg-emerald-900">{notice}</div>}
      {failure ? <div role="alert">{t('loadFailed')} <button className={button} onClick={reload}>{tr('Повторить','Retry')}</button></div>
        : !page ? <div role="status">{t('loading')}</div> : <>
        <section className="glass p-4 rounded-2xl space-y-2">
          <h2 className="text-lg font-semibold">{page.title}</h2>
          <p className="whitespace-pre-line leading-relaxed">{page.intro}</p>
          {typeof page.autoCrafted==='boolean' && <label className="flex gap-2 items-center min-h-[44px]">
            <input type="checkbox" className="w-5 h-5 accent-emerald-500" disabled={busy} checked={page.autoCrafted}
              onChange={e=>submit('/api/fishing/auto-baits/'+e.target.checked,{})}/>
            {tr('Разрешить автозамену на крафтовые','Allow crafted replacements')}</label>}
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
        </section>
        <div className="flex flex-wrap gap-2">
          <input type="search" aria-label={tr('Поиск','Search')} placeholder={tr('Поиск','Search')} value={search}
            onChange={e=>setSearch(e.target.value)} className="min-w-0 flex-1 rounded-xl bg-black/30 px-3 min-h-[44px]"/>
          {key==='fish' && <label className="flex gap-2 items-center min-h-[44px]">
            <input type="checkbox" checked={caughtOnly} onChange={e=>setCaughtOnly(e.target.checked)}/>
            {tr('Пойманные','Caught')}</label>}
          {groups.length>1 && <select className="max-w-full rounded-xl bg-slate-800 px-2 min-h-[44px]" aria-label={tr('Группа','Group')}
            value={group} onChange={e=>setGroup(e.target.value)}>
            <option value="">{tr('Все','All')}</option>{groups.map(g=><option key={g}>{g}</option>)}
          </select>}
        </div>
        {!matches.length && <p>{tr('Ничего не найдено','No matches')}</p>}
        <div className="grid gap-2 md:grid-cols-2">
          {matches.map((r,i)=>{
            const art=r.image?'/app/assets/'+r.image+'.png':r.target?.startsWith('f.')?FISH_IMG[r.label]:null;
            const tone=['weak','none'].includes(r.effectiveness)?'text-amber-200':r.effectiveness?'text-emerald-300':'opacity-80';
            const Element=r.target?'button':'div';
            return <div key={i} className="glass rounded-2xl p-3 flex flex-col gap-2">
              <Element className="flex items-center gap-3 text-left w-full min-h-[44px]" disabled={busy||pending}
                onClick={r.target?()=>navigate([...stack,r.target]):undefined}>
                {art && <AssetImage src={art} artSize="thumb" alt="" loading="lazy" className="w-14 h-14 shrink-0 object-contain"/>}
                <span className="flex-1 min-w-0 break-words">
                  <span className={'block text-xs '+tone}>{r.group}</span>
                  <strong className="block my-1">{r.label}</strong>
                  <span className={'block whitespace-pre-line '+tone}>{r.detail}</span>
                </span>
                {r.target && <span aria-hidden="true">›</span>}
              </Element>
              {r.lureId!=null && onSelect && <button disabled={busy} className={button+' mt-auto'} onClick={async()=>{
                setBusy(true);
                try{ if(await onSelect(r.lureId)!==false) onClose(); else setNotice(t('selectBaitFailed')); }
                finally{ setBusy(false); }
              }}>{tr('Выбрать','Select')} · {r.label}</button>}
            </div>;
          })}
        </div>
      </>}
    </>}
  </div>;
}

function Guide(props){
  if(!props.me.capabilities?.serverBites) return <LegacyGuide {...props}/>;
  return <FishingBook me={props.me} achievements={props} onRefresh={props.onRefresh}/>;
}

function BookDrawer(props){
  const dialog=React.useRef(null);
  React.useEffect(()=>{
    const el=dialog.current;
    el.showModal();
    return ()=>el.close();
  },[]);
  return <dialog ref={dialog} onCancel={props.onClose} aria-label={t('baits')}
    className="bg-slate-900 text-white w-full max-w-lg rounded-2xl p-4 backdrop:bg-black/60"
    style={{maxHeight:'calc(92dvh - var(--safe-top-ui))'}}>
    <div className="flex justify-between items-center">
      <h2 className="text-lg font-semibold">{t('baits')}</h2>
      <button className="w-11 h-11 rounded-xl bg-white/10" aria-label={t('close')} onClick={props.onClose}>✕</button>
    </div>
    <FishingBook {...props} initial="pick"/>
  </dialog>;
}

function BaitsDrawer(props){
  if(!props.me.capabilities?.serverBites) return <LegacyBaitsDrawer {...props}/>;
  return props.open ? <BookDrawer {...props}/> : null;
}

function BaitTip({me,onOpen,hidden}){
  const [tip,setTip]=React.useState('');
  React.useEffect(()=>{
    let active=true;
    setTip('');
    fetch('/api/fishing/book?page=tip',{credentials:'include'}).then(r=>r.ok?r.json():null)
      .then(d=>{ if(active && d?.intro) setTip(d.intro); }).catch(()=>{});
    return ()=>{active=false;};
  },[me.locationId,me.currentLureId,me.language]);
  return tip && !hidden?<button className="w-full text-sm rounded-xl bg-black/40 p-2 whitespace-pre-line" onClick={onOpen}>{tip}</button>:null;
}
