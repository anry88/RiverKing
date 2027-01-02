const AssetImage = window.AssetImage;

function RatingFilter({title, value, options, onSelect, tone, searchLabel}){
  const [open,setOpen] = React.useState(false);
  const [query,setQuery] = React.useState('');
  const selected = options.find(option=>option.value===value) || options[0];
  const term = query.trim().toLowerCase();
  const matches = term ? options.filter(option=>option.label.toLowerCase().includes(term)) : options;
  function close(){
    setOpen(false);
    setQuery('');
  }
  return <>
    <button type="button" className="rk-rating-filter" style={{'--filter-accent':tone}}
      aria-haspopup="dialog" aria-expanded={open} onClick={()=>setOpen(true)}>
      <span><small>{title}</small><strong>{selected.label}</strong></span>
      <RiverIcon name="down"/>
    </button>
    {open && <GameDrawer title={title} onClose={close}>
      {searchLabel && options.length>8 && <div className="rk-rating-search">
        <input type="search" value={query} placeholder={searchLabel} aria-label={searchLabel}
          onChange={e=>setQuery(e.target.value)}/>
      </div>}
      {matches.map(option=><button key={option.value} type="button" className="rk-rating-option"
        aria-pressed={selected.value===option.value} onClick={()=>{
          if(value!==option.value) onSelect(option.value);
          close();
        }}>
        {option.location && <window.LocationImage id={option.location.id} name={option.label}
          url={option.location.imageUrl} className="rk-water-thumb" artSize="thumb" loading="lazy" alt=""/>}
        {option.fish && <AssetImage src={option.fish} loading="lazy" artSize="thumb" alt=""/>}
        <span>{option.label}</span>
        {selected.value===option.value && <b aria-hidden="true">✓</b>}
      </button>)}
      {!matches.length && <p className="py-3 text-center">{t('noData')}</p>}
    </GameDrawer>}
  </>;
}

function Ratings({me, setMe, onCatchClick, prizePanel}){
  const [mode,setMode] = React.useState('global');
  const [period,setPeriod] = React.useState('today');
  const defaultLocationId = String(me.locationId ?? 'all');
  const [locId,setLocId] = React.useState(defaultLocationId);
  const [fishList,setFishList] = React.useState([]);
  const [fishId,setFishId] = React.useState('all');
  const [list,setList] = React.useState([]);
  const [order,setOrder] = React.useState('desc');
  const [prizeHint,setPrizeHint] = React.useState(null);

  React.useEffect(()=>{
    setLocId(defaultLocationId);
  },[defaultLocationId]);

  React.useEffect(()=>{
    fetch('/api/guide',{credentials:'include'})
      .then(r=>r.json())
      .then(d=> setFishList(d.fish||[]))
      .catch(()=>{});
  },[me.language]);

  React.useEffect(()=>{
    if(me.needsNickname) return;
    const usingSpecies = fishId !== 'all';
    const url = usingSpecies
      ? `/api/ratings/${mode}/species/${fishId}?period=${period}&order=${order}`
      : `/api/ratings/${mode}/location/${locId}?period=${period}&order=${order}`;
    const controller = new AbortController();
    fetch(url,{credentials:'include',signal:controller.signal})
      .then(r=>r.json())
      .then(data=>{
        if(controller.signal.aborted) return;
        if(usingSpecies && locId !== 'all'){
          const locName = (me.locations||[]).find(l=>String(l.id)===String(locId))?.name;
          if(locName){
            setList(data.filter(c=>c.location===locName));
            return;
          }
        }
        setList(data);
      })
      .catch(()=>{ if(!controller.signal.aborted) setList([]); });
    return ()=>controller.abort();
  },[mode,locId,fishId,period,order,me.needsNickname,me.language,me.locations]);

  React.useEffect(()=>{
    setPrizeHint(null);
  },[mode,locId,fishId,period,order,list]);

  const fishLocale = me.language === 'ru' ? 'ru-RU' : 'en-US';
  const locationName = (me.locations||[]).find(l=>String(l.id)===String(locId))?.name;
  const locationId = Number(locId);
  const filteredFishList = React.useMemo(()=>{
    const byLocation = locId === 'all'
      ? fishList
      : fishList.filter(f=>{
          if(Array.isArray(f.locationIds) && Number.isFinite(locationId)){
            return f.locationIds.includes(locationId);
          }
          if(locationName){
            return (f.locations||[]).includes(locationName);
          }
          return false;
        });
    return [...byLocation].sort((a,b)=>translateFish(a.name, me.language).localeCompare(translateFish(b.name, me.language), fishLocale));
  },[fishList, locId, locationName, fishLocale, locationId, me.language]);

  React.useEffect(()=>{
    if(fishId !== 'all' && !filteredFishList.some(f=>String(f.id)===String(fishId))){
      setFishId('all');
    }
  },[fishId, filteredFishList]);

  const usingSpecies = fishId !== 'all';
  const coinLocale = (typeof document!=='undefined' && document.documentElement.lang==='ru') ? 'ru-RU' : 'en-US';
  const ru = me.language==='ru';
  const caught = new Set(me.caughtFishIds || []);
  const showPrizePreview = mode==='global' && fishId==='all' && locId!=='all' && order==='desc';

  return (
    <div className="mt-4 space-y-4">
      {prizePanel}
      <SegmentedControl value={mode} onChange={setMode}
        items={['personal','global'].map(value=>({value,label:t(value)}))}/>
      <SegmentedControl value={order} onChange={setOrder}
        items={[{value:'desc',label:t('largest')},{value:'asc',label:t('smallest')}]}/>
      <div className="grid gap-2 text-sm">
        <RatingFilter title={ru?'Период':'Period'} value={period} onSelect={setPeriod} tone="var(--gold)"
          options={Object.entries({today:'today',yesterday:'yesterday',week:'lastWeek',month:'lastMonth',year:'lastYear',all:'allTime'})
            .map(([value,key])=>({value,label:t(key)}))}/>
        <RatingFilter title={t('location')} value={locId} onSelect={setLocId} tone="var(--rare)"
          searchLabel={ru?'Найти водоём':'Find a location'} options={[
            {value:'all',label:t('allLocations')},
            ...(me.locations||[]).map(location=>({value:String(location.id),label:location.name,location})),
          ]}/>
        <RatingFilter title={ru?'Рыба':'Fish'} value={fishId} onSelect={setFishId} tone="var(--success)"
          searchLabel={ru?'Найти рыбу':'Find a fish'} options={[
            {value:'all',label:t('allFish')},
            ...filteredFishList.map(f=>({value:String(f.id),label:translateFish(f.name),
              fish:caught.has(f.id)?FISH_IMG[f.name]:null})),
          ]}/>
      </div>

      <div className="space-y-2">
        {list.map((c,i)=>(
          <button
            key={i}
            type="button"
            onClick={()=>{
              if(onCatchClick && c.id){
                onCatchClick({
                  ...c,
                  userId: usingSpecies ? c.userId : (c.userId ?? me.id),
                  user: c.user,
                });
              }
            }}
            className="w-full p-3 glass rounded-xl flex justify-between text-left"
          >
            <div className="flex flex-1 min-w-0 items-center gap-3">
              <div className="flex items-center gap-2 shrink-0">
                {(me.caughtFishIds||[]).includes(c.fishId) ? (
                  <AssetImage loading="lazy" artSize="thumb" src={FISH_IMG[c.fish]} alt={translateFish(c.fish)} className="w-10 h-10 object-contain" onError={e=>{ if(e?.currentTarget) e.currentTarget.style.display='none'; }} />
                ) : (
                  <div className="w-10 h-10 bg-gray-800 rounded flex items-center justify-center relative">
                    <span className="text-xl opacity-20">🐟</span>
                    <span className="absolute">?</span>
                  </div>
                )}
                {showPrizePreview && typeof c.prizeCoins === 'number' && c.prizeCoins>0 && (
                  <div className={`relative ${prizeHint?.index===i?'z-10':''}`}>
                    <button
                      type="button"
                      onClick={ev=>{
                        ev.stopPropagation();
                        setPrizeHint(p=>p && p.index===i ? null : {index:i, coins:c.prizeCoins});
                      }}
                      className="w-8 h-8 flex items-center justify-center rounded-md hover:bg-white/10"
                      aria-label={t('prizes')}
                    >
                      <span className="text-lg">🪙</span>
                    </button>
                    {prizeHint?.index===i && (
                      <div className="absolute left-1/2 -translate-x-1/2 bottom-full mb-1 text-xs bg-gray-800 border border-white/10 p-2 whitespace-nowrap rounded-lg text-amber-300">
                        🪙 +{Number(prizeHint.coins).toLocaleString(coinLocale)}
                      </div>
                    )}
                  </div>
                )}
              </div>
              <div className="flex-1 min-w-0">
                <div className={`font-medium ${rarityColors[c.rarity]||''}`}>{translateFish(c.fish)}</div>
                <div className="text-xs opacity-70 leading-tight break-words">
                  <bdi className="text-[13px] leading-tight break-words">{c.user}</bdi>
                  {usingSpecies || locId==='all' ? (
                    <> {c.location}</>
                  ) : null}
                  {c.at ? <> {new Date(c.at).toLocaleString()}</> : null}
                </div>
              </div>
            </div>
            <div className="font-semibold shrink-0 text-right">{Number(c.weight).toFixed(2)} {t('kg')}</div>
          </button>
        ))}
        {list.length===0 && <div className="text-center text-sm opacity-70">{t('noData')}</div>}
      </div>
    </div>
  );
}
