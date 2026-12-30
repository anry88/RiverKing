const AssetImage = window.AssetImage;
const useAssetSrc = window.useAssetSrc;

const BOTTOM_NAV_ITEMS = Object.freeze([
  {id:'fish', label:() => t('fishing'), icon:'/app/assets/menu/fishing.png'},
  {id:'tournaments', label:() => t('tournaments'), icon:'/app/assets/menu/tournaments.png'},
  {id:'ratings', label:() => t('ratings'), icon:'/app/assets/menu/ratings.png'},
  {id:'guide', label:() => t('guide'), icon:'/app/assets/menu/guide.png'},
  {id:'shop', label:() => t('shop'), icon:'/app/assets/menu/shop.png'},
]);
window.BOTTOM_NAV_ITEMS = BOTTOM_NAV_ITEMS.map(item => ({...item}));

function StatChip({icon,label,value,active=false,onClick}){
  const iconContent = typeof icon === 'string'
    ? <span className="text-base" aria-hidden="true">{icon}</span>
    : icon
      ? <span className="w-6 h-6 flex items-center justify-center" aria-hidden="true">{icon}</span>
      : null;
  return (
    <button type="button" onClick={onClick}
      className={`rk-stat-chip h-10 min-w-[92px] px-3 rounded-xl flex items-center justify-center gap-2 shrink-0 glass ${onClick?'hover:bg-white/10':'pointer-events-none'} ${active?'ring-1 ring-emerald-500':''}`}>
      {iconContent}
      <div className="rk-stat-copy leading-tight">
        <div className="text-[10px] uppercase opacity-70">{label}</div>
        <div className="rk-stat-value text-sm font-semibold whitespace-nowrap">{value}</div>
      </div>
    </button>
  );
}

function Header({me,castLureId,lang,onEditNickname,onOpenLocations,onOpenBaits,onOpenRods,onOpenKeepnet,onToggleLanguage,onOpenAccount}){
  const currentLoc = (me.locations.find(x=>x.id===me.locationId)||{}).name||'—';
  const curLure = me.lures.find(l=>l.id===(castLureId ?? me.currentLureId));
  const lureName = curLure?.displayName || (curLure ? translateLure(curLure.name) : null);
  const lureVal = curLure? `${lureName} (${curLure.qty})` : '—';
  const lureIconPath = curLure ? getLureIcon(curLure) : null;
  const currentRod = (me.rods||[]).find(r=>r.id===me.currentRodId);
  const rodVal = currentRod ? currentRod.name : '—';
  const languages = [
    {code:'ru', label:'🇷🇺 RU'},
    {code:'en', label:'🇺🇸 EN'},
  ];
  const telegramLinked = me.telegramLinked === true ||
    me.capabilities?.telegramNotifications === true || me.capabilities?.shareCatchToTelegram === true;
  const showTelegram = telegramLinked || me.capabilities?.linkTelegram === true;
  const accountLabel = showTelegram ? 'Telegram' : t('accountProfile');
  return (
      <div className="-mx-4 shrink-0">
      <div className="app-header backdrop-blur bg-black/30 border-b border-white/10 flex items-center justify-between gap-2">
        <div className="flex items-center gap-1 rounded-xl bg-black/40 border border-white/15 px-1 py-1 text-[13px] font-semibold shadow-lg shrink-0">
          {languages.map(option=>(
            <button
              key={option.code}
              type="button"
              onClick={()=>{ if(lang!==option.code) onToggleLanguage?.(); }}
              className={`px-3 py-1.5 rounded-lg transition-colors ${lang===option.code ? 'bg-emerald-500/40 text-white ring-1 ring-emerald-300/70' : 'text-white/75 hover:bg-white/10 hover:text-white'}`}
              aria-pressed={lang===option.code}
            >
              {option.label}
            </button>
          ))}
        </div>
        <button
          onClick={onEditNickname}
          className="min-w-0 flex-1 truncate text-sm font-medium hover:underline leading-tight text-center px-1"
          title={me.username || '—'}
        >
          {me.username || '—'}
        </button>
        {onOpenAccount && (
          <button
            type="button"
            onClick={onOpenAccount}
            className={`flex items-center gap-1.5 shrink-0 rounded-xl border px-2.5 py-2 text-[13px] font-semibold shadow-lg transition-colors ${telegramLinked ? 'bg-emerald-500/25 border-emerald-300/50 text-white' : 'bg-black/40 border-white/15 text-white/80 hover:text-white hover:bg-white/10'}`}
            aria-label={accountLabel}
            title={accountLabel}
          >
            {showTelegram ? (
              <>
                <svg viewBox="0 0 24 24" className="w-4 h-4" aria-hidden="true" fill="currentColor">
                  <path d="M21.9 4.3 18.9 19c-.2 1-.8 1.2-1.7.8l-4.6-3.4-2.2 2.1c-.24.24-.44.44-.9.44l.32-4.6 8.4-7.6c.36-.32-.08-.5-.56-.18L7.3 12.9l-4.4-1.4c-.96-.3-.98-.96.2-1.4l17-6.6c.8-.3 1.5.2 1.8 1.4z"/>
                </svg>
                <span className="hidden sm:inline">{accountLabel}</span>
                <span className="sm:hidden">TG</span>
                <span className={`w-2 h-2 rounded-full ${telegramLinked ? 'bg-emerald-400' : 'bg-white/35'}`} aria-hidden="true"></span>
              </>
            ) : accountLabel}
          </button>
        )}
      </div>
      <div className="px-4 py-2 bg-black/20 border-b border-white/10">
        <div className="rk-player-stats flex items-stretch gap-2 overflow-x-auto no-scrollbar">
          <StatChip icon={'📍'} label={t('location')} value={currentLoc} onClick={onOpenLocations} />
          <StatChip icon={'🎣'} label={t('rod')} value={rodVal} onClick={onOpenRods} />
          <StatChip icon={lureIconPath ? <AssetImage src={lureIconPath} alt="" className="w-5 h-5 object-contain" /> : '🪱'} label={t('baits')} value={lureVal} onClick={onOpenBaits} />
          <StatChip icon={'🐟'} label={t('total')} onClick={onOpenKeepnet} value={`${Number(me.totalWeight||0).toFixed(1)} ${t('kg')}`} />
          <StatChip icon={'📅'} label={t('today')} onClick={onOpenKeepnet} value={`${Number(me.todayWeight||0).toFixed(1)} ${t('kg')}`} />
          <StatChip icon={'🪙'} label={t('coins')} value={Number(me.coins||0).toLocaleString(lang==='ru'?'ru-RU':'en-US')} />
        </div>
      </div>
    </div>
  );
}

function BottomNav({tab,setTab,dailyAvailable,achievementsAvailable,ratingPrizesAvailable,tournamentPrizesAvailable}){
  const badges = {shop:dailyAvailable,guide:achievementsAvailable,ratings:ratingPrizesAvailable,tournaments:tournamentPrizesAvailable};
  const items = BOTTOM_NAV_ITEMS.map(item => ({
    ...item,
    label: typeof item.label === 'function' ? item.label() : item.label,
  }));
  return (
    <nav className="app-footer backdrop-blur bg-black/30 border-t border-white/10 w-full flex gap-2 max-w-5xl xl:max-w-6xl mx-auto" aria-label={t('menu')}>
      {items.map(item=>(
        <button
          key={item.id}
          type="button"
          onClick={()=>setTab(item.id)}
          className={`flex-1 flex flex-col items-center justify-center gap-1 rounded-xl py-2 text-[11px] font-medium transition-colors ${tab===item.id ? 'bg-white/10 text-emerald-400' : 'text-white/70 hover:bg-white/5 hover:text-white'}`}
          aria-current={tab===item.id ? 'page' : undefined}
        >
          <div className="relative">
            <AssetImage src={item.icon} alt="" className={`w-6 h-6 ${tab===item.id ? '' : 'opacity-80'}`} />
            {badges[item.id] && (
              <span className="absolute -top-1 -right-1 w-4 h-4 rounded-full bg-red-500 text-white text-[10px] font-bold flex items-center justify-center">
                !
              </span>
            )}
          </div>
          <span className="leading-tight text-center">{item.label}</span>
        </button>
      ))}
    </nav>
  );
}

function GameDrawer({title, onClose, children}){
  const dialog=React.useRef(null);
  React.useLayoutEffect(()=>{
    const el=dialog.current;
    const background=[document.documentElement,document.body,el.closest('.app-content')].filter(Boolean);
    const previous=background.map(node=>node.style.overflow);
    background.forEach(node=>{node.style.overflow='hidden';});
    el.showModal();
    return ()=>{
      el.close();
      background.forEach((node,i)=>{node.style.overflow=previous[i];});
    };
  },[]);
  return <dialog ref={dialog} aria-label={title} onCancel={onClose}
    className="fixed inset-0 m-0 w-full h-full max-h-none max-w-none p-0 border-0 overflow-hidden overscroll-none bg-transparent text-white backdrop:bg-black/60">
    <div className="absolute inset-0 touch-none" aria-hidden="true" onClick={onClose}/>
    <div data-game-drawer="" className="absolute right-0 inset-y-0 w-[88%] sm:w-[380px] glass px-4 pb-safe flex flex-col"
      style={{paddingTop:'calc(1rem + var(--safe-top-ui) + var(--overlay-shift) + 8px)'}}>
      <div className="flex items-center justify-between mb-3 shrink-0">
        <h2 className="text-lg font-semibold">{title}</h2>
        <button type="button" onClick={onClose} className="w-11 h-11 rounded-xl hover:bg-white/10 leading-none" aria-label={t('close')}>✕</button>
      </div>
      <div data-drawer-scroll="" className="space-y-2 min-h-0 flex-1 overflow-y-auto overscroll-contain pr-1">
        {children}
      </div>
    </div>
  </dialog>;
}

function LocationsDrawer({open, onClose, me, onSelect}){
  if(!open) return null;
  return <GameDrawer title={t('locations')} onClose={onClose}>
    {me.locations.map(l=> (
      <button key={l.id} disabled={!l.unlocked}
              onClick={()=>{ if(l.unlocked){ onSelect(l.id); onClose(); } }}
              className={`w-full text-left p-3 rounded-xl border ${l.isEvent ? 'border-amber-400/80 bg-amber-400/10' : ''} ${me.locationId===l.id? 'border-emerald-500 bg-emerald-500/10':(l.isEvent ? '' : 'border-white/10 hover:bg-white/5')} ${!l.unlocked?'opacity-60 cursor-not-allowed':''}`}>
        <div className="flex items-center justify-between">
          <div>
            <div className="font-semibold">{l.name}</div>
            {l.isEvent && <div className="text-xs text-amber-300">{t('specialEvent')}</div>}
            {l.unlocked
              ? <div className="text-xs opacity-70">{t('unlocked')}</div>
              : <div className="text-xs opacity-70">{l.lockedReason || t('requiresKg', l.unlockKg)}</div>}
          </div>
          {me.locationId===l.id && <div className="text-emerald-400 text-sm">{t('current')}</div>}
        </div>
      </button>
    ))}
  </GameDrawer>;
}

function QuestCard({quest, isClub = false}){
  if(!quest) return null;
  const progress = Math.max(0, Number(quest.progress) || 0);
  const target = Math.max(1, Number(quest.target) || 1);
  const ratio = Math.min(1, progress / target);
  const completed = !!quest.completed;
  return (
    <div className={`p-3 rounded-xl border ${completed ? 'border-emerald-500/60 bg-emerald-500/10' : 'border-white/10'}`}>
      <div className="flex items-start justify-between gap-3">
        <div>
          <div className="font-semibold">{quest.name}</div>
          <div className="text-xs opacity-70 mt-1">{quest.description}</div>
        </div>
        {completed && <div className="text-emerald-300 text-xs font-semibold uppercase">{t('questCompleted')}</div>}
      </div>
      <div className="mt-3 h-2 rounded-full bg-white/10 overflow-hidden">
        <div
          className={`h-2 rounded-full ${completed ? 'bg-emerald-400' : 'bg-emerald-600'}`}
          style={{width:`${Math.round(ratio*100)}%`}}
        ></div>
      </div>
      <div className="text-xs mt-2 text-yellow-300">
        {isClub ? t('clubQuestRewardCoins', quest.rewardCoins) : t('questRewardCoins', quest.rewardCoins)}
      </div>
    </div>
  );
}

function QuestsDrawer({open, onClose, quests, loading, error, onReload}){
  const daily = quests?.daily || [];
  const weekly = quests?.weekly || [];
  const club = quests?.club || { available:false, message:null, quests:[] };
  const clubQuests = club?.quests || [];
  return (
    <div className={`fixed inset-0 z-50 ${open?'' :'pointer-events-none'}`}>
      <div onClick={onClose} className={`absolute inset-0 transition-opacity ${open? 'opacity-100':'opacity-0'} bg-black/60`}></div>
      <div
          className={`absolute right-0 inset-y-0 w-[88%] sm:w-[420px] glass transition-transform ${open? 'translate-x-0':'translate-x-full'} px-4 pb-safe flex flex-col`}
          style={{paddingTop:'calc(1rem + var(--safe-top-ui) + var(--overlay-shift) + 8px)'}}>
        <div className="flex items-center justify-between mb-3">
          <div className="text-lg font-semibold">{t('quests')}</div>
          <button onClick={onClose} className="px-3 py-1 rounded-xl hover:bg-white/10 leading-none">✕</button>
        </div>
        {loading ? (
          <div className="text-sm opacity-70">{t('loading')}</div>
        ) : error ? (
          <div className="text-sm opacity-70">
            <div>{t('questsUnavailable')}</div>
            {onReload && (
              <button className="mt-3 px-3 py-1 rounded-xl bg-emerald-600 hover:bg-emerald-500" onClick={onReload}>
                {t('questsRefresh')}
              </button>
            )}
          </div>
        ) : (
          <div className="space-y-4 overflow-y-auto pr-1">
            <div>
              <div className="text-sm font-semibold mb-2">{t('dailyQuests')}</div>
              {daily.length === 0 ? (
                <div className="text-sm opacity-60">{t('questsEmpty')}</div>
              ) : (
                <div className="space-y-2">
                  {daily.map(q => <QuestCard key={q.code} quest={q} />)}
                </div>
              )}
            </div>
            <div>
              <div className="text-sm font-semibold mb-2">{t('weeklyQuests')}</div>
              {weekly.length === 0 ? (
                <div className="text-sm opacity-60">{t('questsEmpty')}</div>
              ) : (
                <div className="space-y-2">
                  {weekly.map(q => <QuestCard key={q.code} quest={q} />)}
                </div>
              )}
            </div>
            <div>
              <div className="text-sm font-semibold mb-2">{t('clubQuests')}</div>
              {!club.available ? (
                <div className="text-sm opacity-70 glass rounded-xl px-3 py-3">
                  {club.message || t('clubQuestsLocked')}
                </div>
              ) : clubQuests.length === 0 ? (
                <div className="text-sm opacity-60">{t('questsEmpty')}</div>
              ) : (
                <div className="space-y-2">
                  {clubQuests.map(q => <QuestCard key={q.code} quest={q} isClub />)}
                </div>
              )}
            </div>
          </div>
        )}
      </div>
    </div>
  );
}

function reorderWithCurrentFirst(items,currentId){
  const index = items.findIndex(item=>item.id===currentId);
  if(index<=0) return items;
  return [items[index], ...items.slice(0,index), ...items.slice(index+1)];
}

function usePickerScroll(open){
  const ref = React.useRef(null);
  React.useLayoutEffect(()=>{
    if(open) ref.current.scrollTop = 0;
  },[open]);
  return ref;
}

function LegacyBaitsDrawer({open,onClose,me,onSelect}){
  const listRef = usePickerScroll(open);
  const lures = reorderWithCurrentFirst(me.lures,me.currentLureId);
  return (
    <div className={`fixed inset-0 z-50 ${open?'' :'pointer-events-none'}`}>
      <div onClick={onClose} className={`absolute inset-0 transition-opacity ${open? 'opacity-100':'opacity-0'} bg-black/60`}></div>
      <div
          className={`absolute right-0 inset-y-0 w-[88%] sm:w-[380px] glass transition-transform ${open? 'translate-x-0':'translate-x-full'} px-4 pb-safe flex flex-col`}
          style={{paddingTop:'calc(1rem + var(--safe-top-ui) + var(--overlay-shift) + 8px)'}}>
        <div className="flex items-center justify-between mb-3">
          <div className="text-lg font-semibold">{t('baits')}</div>
          <button onClick={onClose} className="px-3 py-1 rounded-xl hover:bg-white/10 leading-none">✕</button>
        </div>
        <div ref={listRef} data-tackle-picker="bait" className="space-y-2 overflow-y-auto pr-1">
          {lures.map(l=> {
            const displayName = l.displayName || translateLure(l.name);
            const desc = l.description || lureDescriptionText(l);
            return (
            <button key={l.id} disabled={l.qty<=0}
                    onClick={()=>{ if(l.qty>0){ onSelect(l.id); onClose(); } }}
                    className={`w-full text-left p-3 rounded-xl border ${me.currentLureId===l.id? 'border-emerald-500 bg-emerald-500/10':'border-white/10 hover:bg-white/5'} ${l.qty<=0?'opacity-50 cursor-not-allowed':''}`}>
              <div className="flex items-center justify-between">
                <div>
                  <div className={`font-semibold ${lureColor(l)}`}>{displayName}</div>
                  {desc && <div className="text-xs opacity-70 mt-1">{desc}</div>}
                  <div className="text-xs opacity-60 mt-1">{t('qty', l.qty)}</div>
                </div>
                {me.currentLureId===l.id && <div className="text-emerald-400 text-sm">{t('current')}</div>}
              </div>
            </button>
          )})}
        </div>
      </div>
    </div>
  );
}

function rodBonusText(rod){
  if(!rod) return '';
  if(!rod.bonusWater) return t('rodNoBonus');
  if(rod.bonusWater==='fresh' && rod.bonusPredator) return t('rodBonusFreshPredator');
  if(rod.bonusWater==='fresh' && !rod.bonusPredator) return t('rodBonusFreshPeaceful');
  if(rod.bonusWater==='salt' && rod.bonusPredator) return t('rodBonusSaltPredator');
  if(rod.bonusWater==='salt' && !rod.bonusPredator) return t('rodBonusSaltPeaceful');
  return t('rodNoBonus');
}

function RodsDrawer({open,onClose,me,onSelect,onUnlock,canBuyStars=true}){
  const listRef = usePickerScroll(open);
  const rods = reorderWithCurrentFirst(me.rods || [],me.currentRodId);
  return (
    <div className={`fixed inset-0 z-50 ${open?'' :'pointer-events-none'}`}>
      <div onClick={onClose} className={`absolute inset-0 transition-opacity ${open? 'opacity-100':'opacity-0'} bg-black/60`}></div>
      <div
          className={`absolute right-0 inset-y-0 w-[88%] sm:w-[380px] glass transition-transform ${open? 'translate-x-0':'translate-x-full'} px-4 pb-safe flex flex-col`}
          style={{paddingTop:'calc(1rem + var(--safe-top-ui) + var(--overlay-shift) + 8px)'}}>
        <div className="flex items-center justify-between mb-3">
          <div className="text-lg font-semibold">{t('rods')}</div>
          <button onClick={onClose} className="px-3 py-1 rounded-xl hover:bg-white/10 leading-none">✕</button>
        </div>
        <div ref={listRef} data-tackle-picker="rod" className="space-y-2 overflow-y-auto pr-1">
          {rods.map(rod=>{
            const locked = !rod.unlocked;
            const isCurrent = me.currentRodId===rod.id;
            const unlockKg = Number(rod.unlockKg).toFixed(0);
            const price = typeof rod.priceStars === 'number' ? rod.priceStars : null;
            const priceText = canBuyStars && price != null ? `${price}⭐` : null;
            const bonusText = rodBonusText(rod);
            const bonusLine = bonusText ? t('rodBonusLine', bonusText) : '';
            const info = locked
              ? [priceText ? t('rodLockedStars', {kg: unlockKg, stars: priceText}) : t('requiresKg', unlockKg), bonusLine]
                  .filter(Boolean)
                  .join('\n')
              : bonusText;
            const canUnlock = locked && rod.packId && priceText;
            return (
              <div key={rod.id}
                   className={`p-3 rounded-xl border ${isCurrent? 'border-emerald-500 bg-emerald-500/10':'border-white/10'} ${locked?'opacity-80':''}`}>
                <div className="flex items-start justify-between gap-3">
                  <div>
                    <div className="font-semibold">{rod.name}</div>
                    <div className="text-xs opacity-70 mt-1 whitespace-pre-line">{info}</div>
                  </div>
                  {isCurrent && rod.unlocked && (
                    <div className="text-emerald-400 text-sm">{t('current')}</div>
                  )}
                </div>
                <div className="mt-3 flex flex-wrap gap-2">
                  {rod.unlocked ? (
                    <button
                      onClick={()=>{ onSelect(rod.id); onClose(); }}
                      className={`flex-1 min-w-[120px] py-2 rounded-xl ${isCurrent? 'glass border border-emerald-400 text-emerald-100':'bg-emerald-600 hover:bg-emerald-500'}`}
                      disabled={isCurrent}
                    >
                      {isCurrent ? t('current') : t('useRod')}
                    </button>
                  ) : (
                    <>
                      <button
                        disabled
                        className="flex-1 min-w-[140px] py-2 rounded-xl border border-white/10 bg-white/5 text-sm"
                      >
                        {t('rodLocked')}
                      </button>
                      {canUnlock && (
                        <button
                          onClick={()=>{ onUnlock && onUnlock(rod); }}
                          className="flex-1 min-w-[160px] py-2 rounded-xl bg-amber-500 hover:bg-amber-400 text-black font-semibold"
                        >
                          {t('unlockRodFor', priceText)}
                        </button>
                      )}
                    </>
                  )}
                </div>
              </div>
            );
          })}
        </div>
      </div>
    </div>
  );
}

function NicknameModal({me,onClose,onSave}){
  const [value,setValue] = React.useState(me.username||'');
  return (
    <div className="fixed inset-0 z-50">
      <div onClick={onClose} className="absolute inset-0 bg-black/60"></div>
      <div className="absolute top-1/2 left-1/2 -translate-x-1/2 -translate-y-1/2 glass p-4 rounded-xl w-[90%] max-w-sm">
        <div className="text-lg font-semibold mb-3">{t('nickname')}</div>
        <input value={value} maxLength={30} onChange={e=>setValue(e.target.value.replace(/[\u200E\u200F\u202A-\u202E\u2066-\u2069]/g,''))} className="w-full p-2 mb-4 rounded-lg bg-black/20 border border-white/10" />
        <div className="flex gap-2">
          <button onClick={onClose} className="flex-1 py-2 rounded-xl glass">{t('cancel')}</button>
          <button onClick={()=>onSave(value)} className="flex-1 py-2 rounded-xl bg-emerald-600">{t('save')}</button>
        </div>
      </div>
    </div>
  );
}

function CatchDetailsModal({catchData, me, onClose}){
  const [status,setStatus] = React.useState(null);
  const [error,setError] = React.useState(null);
  const [sending,setSending] = React.useState(false);
  if(!catchData) return null;
  const weight = Number(catchData.weight||0).toFixed(2);
  const dateLabel = catchData.at ? new Date(catchData.at).toLocaleString() : null;
  const fishId = catchData.fishId != null ? Number(catchData.fishId) : null;
  const unlockedFishIds = Array.isArray(me?.caughtFishIds) ? me.caughtFishIds : [];
  const fishUnlocked = fishId == null || unlockedFishIds.some(id => Number(id) === fishId);
  const fishImg = fishUnlocked && catchData.fish ? FISH_IMG[catchData.fish] : null;
  const rarityClass = catchData.rarity && rarityColors[catchData.rarity] ? rarityColors[catchData.rarity] : '';
  const isOwnCatch = catchData.userId != null && me?.id != null && Number(catchData.userId) === Number(me.id);
  const telegramShareAllowed = me?.capabilities ? me.capabilities.shareCatchToTelegram === true : true;
  const canSend = Boolean(isOwnCatch && catchData.id && catchData.fish && telegramShareAllowed);
  const locationBg = React.useMemo(()=>{
    if(catchData.locationImageUrl) return catchData.locationImageUrl;
    if(catchData.locationBg) return catchData.locationBg;
    const resolver = typeof window.getLocationBackground === 'function'
      ? window.getLocationBackground
      : (id, name) => {
          const normalized = typeof name === 'string' ? name.trim().toLowerCase() : '';
          if (normalized && window.LOCATION_BG_BY_NAME && window.LOCATION_BG_BY_NAME[normalized]) {
            return window.LOCATION_BG_BY_NAME[normalized];
          }
          const numId = Number(id);
          if (Number.isFinite(numId) && window.LOCATION_BG && window.LOCATION_BG[numId]) {
            return window.LOCATION_BG[numId];
          }
          return null;
        };
    const direct = resolver(catchData.locationId, catchData.location);
    if(direct) return direct;
    if(Array.isArray(me?.locations)){
      const normalized = typeof catchData.location === 'string' ? catchData.location.trim().toLowerCase() : '';
      const match = normalized
        ? me.locations.find(loc=> typeof loc.name === 'string' && loc.name.trim().toLowerCase() === normalized)
        : me.locations.find(loc=> Number(loc.id) === Number(catchData.locationId));
      if(match){
        if(match.imageUrl) return match.imageUrl;
        const resolved = resolver(match.id, match.name);
        if(resolved) return resolved;
      }
    }
    return null;
  }, [catchData.locationImageUrl, catchData.locationBg, catchData.locationId, catchData.location, me?.locations]);
  const locationBgIsRemote = typeof locationBg === 'string' && /^https?:\/\//i.test(locationBg);

  async function handleSend(){
    if(!canSend || sending) return;
    setSending(true);
    setStatus(null);
    setError(null);
    try{
      const res = await fetch(`/api/catches/${catchData.id}/send`,{method:'POST',credentials:'include'});
      if(!res.ok) throw new Error('send_failed');
      setStatus(t('catchSent'));
    }catch(e){
      setError(t('catchSendFailed'));
    }finally{
      setSending(false);
    }
  }

  return (
    <div className="fixed inset-0 z-50">
      <div onClick={onClose} className="absolute inset-0 bg-black/60"></div>
      <div className="relative mx-4 mt-safe flex items-center justify-center min-h-full pointer-events-none">
        <div className="glass w-full max-w-sm rounded-2xl p-4 pointer-events-auto relative overflow-hidden">
          {locationBg && (
            <>
              {locationBgIsRemote ? (
                <window.QuietImage
                  src={locationBg}
                  alt={catchData.location || ''}
                  className="absolute inset-0 w-full h-full object-cover"
                  onError={e=>{ if(e?.currentTarget) e.currentTarget.style.display='none'; }}
                />
              ) : (
                <AssetImage
                  src={locationBg}
                  alt={catchData.location || ''}
                  className="absolute inset-0 w-full h-full object-cover"
                  onError={e=>{ if(e?.currentTarget) e.currentTarget.style.display='none'; }}
                />
              )}
              <div className="absolute inset-0 bg-black/60 pointer-events-none"></div>
            </>
          )}
          <div className="relative">
            <div className="flex items-start justify-between mb-3">
              <div className={`text-lg font-semibold ${rarityClass}`}>{translateFish(catchData.fish) || '-'}</div>
              <button onClick={onClose} className="px-3 py-1 rounded-xl hover:bg-white/10 leading-none">✕</button>
            </div>
            <div className="mt-3 relative w-full pb-24">
              <div className="flex justify-center">
                {fishUnlocked ? (
                  fishImg ? (
                    <AssetImage src={fishImg} alt={translateFish(catchData.fish)} className="w-32 h-32 object-contain" onError={e=>{ if(e?.currentTarget) e.currentTarget.style.display='none'; }} />
                  ) : (
                    <div className="w-32 h-32 bg-gray-800 rounded-xl flex items-center justify-center text-4xl">🐟</div>
                  )
                ) : (
                  <div className="w-32 h-32 bg-gray-800/70 rounded-xl flex items-center justify-center relative">
                    <span className="text-5xl opacity-20">🐟</span>
                    <span className="absolute text-3xl">?</span>
                  </div>
                )}
              </div>
              <div className="absolute bottom-0 right-0 p-2 flex flex-col items-end text-right gap-1">
                {catchData.location && <div className={`text-sm opacity-70 ${rarityClass}`}>{t('locationLabel')} {catchData.location}</div>}
                {catchData.user && <div className={`text-xs opacity-70 ${rarityClass}`}><bdi>{catchData.user}</bdi></div>}
                {dateLabel && <div className={`text-xs opacity-60 ${rarityClass}`}>{dateLabel}</div>}
                <div className={`text-2xl font-semibold ${rarityClass}`}>{weight} {t('kg')}</div>
              </div>
            </div>
            {canSend && (
              <button
                type="button"
                onClick={handleSend}
                disabled={sending}
                className={`w-full mt-4 px-4 py-3 rounded-xl font-semibold ${sending?'bg-emerald-500/60':'bg-emerald-600 hover:bg-emerald-500'}`}
              >
                {sending ? t('sendingCatch') : t('sendToMe')}
              </button>
            )}
            {status && <div className="text-xs text-emerald-300 mt-2">{status}</div>}
            {error && <div className="text-xs text-red-300 mt-2">{error}</div>}
          </div>
        </div>
      </div>
    </div>
  );
}

function DailyModal({streak,available,rewards,onClose,onClaim}){
  const defaultRewards = [
    [ {name:'Зерновая крошка',qty:8}, {name:'Ручейный малек',qty:4} ],
    [ {name:'Зерновая крошка',qty:10}, {name:'Ручейный малек',qty:6} ],
    [ {name:'Зерновая крошка',qty:12}, {name:'Ручейный малек',qty:6} ],
    [ {name:'Зерновая крошка',qty:12}, {name:'Ручейный малек',qty:8} ],
    [ {name:'Зерновая крошка',qty:12}, {name:'Ручейный малек',qty:8}, {name:'Луговой червь',qty:1} ],
    [ {name:'Зерновая крошка',qty:12}, {name:'Ручейный малек',qty:10} ],
    [
      {name:'Зерновая крошка',qty:12},
      {name:'Ручейный малек',qty:12},
      {name:'Луговой червь',qty:1},
      {name:'Серебряный живец',qty:1},
    ],
  ];
  const displayRewards = (rewards && rewards.length ? rewards : defaultRewards);
  const totalDays = displayRewards.length;
  const day = Math.min(Math.max(streak,0), totalDays);
  const current = totalDays === 0
    ? -1
    : (available
      ? Math.min(day, totalDays - 1)
      : Math.min(Math.max(day - 1, 0), totalDays - 1));
  const doneThreshold = available
    ? Math.min(day, Math.max(totalDays - 1, 0))
    : Math.min(day, totalDays);
  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center">
      <div onClick={onClose} className="absolute inset-0 bg-black/60"></div>
      <div className="relative w-[90%] max-w-sm rounded-xl overflow-hidden">
        <AssetImage src="/app/assets/backgrounds/pond.png" alt="" className="absolute inset-0 w-full h-full object-cover"/>
        <div className="absolute inset-0 bg-black/50"></div>
        <div className="relative p-4">
          <div className="text-lg font-semibold mb-3 text-center">{t('gift')}</div>
          <div className="grid grid-cols-2 gap-2 mb-3 text-sm">
            {displayRewards.map((items,i)=>{
              const done = i < doneThreshold;
              const isCurrent = i === current;
              return (
                <div key={i} className={`p-2 rounded-lg text-center ${done ? 'opacity-40' : 'bg-white/10'} ${isCurrent ? 'ring-2 ring-yellow-300' : ''}`}>
                  <div className="font-semibold mb-1">{t('day')} {i+1}</div>
                  {items.map(it=> <div key={it.name} className="text-xs">{it.qty} {translateLure(it.name)}</div>)}
                </div>
              );
            })}
          </div>
          {available && <button onClick={onClaim} className="w-full py-2 rounded-xl bg-emerald-600 mb-2">{t('tapToClaim')}</button>}
          <button onClick={onClose} className="w-full py-2 rounded-xl glass">{t('cancel')}</button>
        </div>
      </div>
    </div>
  );
}

function SegmentedControl({items, value, onChange, className = ''}){
  return (
    <div className={`flex gap-1 rounded-xl glass p-1 text-sm ${className}`}>
      {items.map(item => {
        const selected = item.value === value;
        return (
          <button
            key={item.value}
            type="button"
            onClick={()=>onChange?.(item.value)}
            className={`flex-1 min-w-0 rounded-lg px-2 py-2 font-semibold transition whitespace-nowrap overflow-hidden text-ellipsis ${
              selected ? (item.activeClass || 'bg-emerald-600 text-white') : 'text-white/70 hover:bg-white/10'
            }`}
          >
            {item.label}
          </button>
        );
      })}
    </div>
  );
}

function ClubScreen({active,onClose,me,onReloadProfile,shop=[],prizePanel}){
  const CLUB_CREATE_COST = 1000;
  const CLUB_MIN_WEIGHT = me?.capabilities?.clubCreateMinKg ?? 1000;
  const [mode, setMode] = React.useState('hub');
  const [club, setClub] = React.useState(null);
  const [clubView, setClubView] = React.useState('ratings');
  const [clubTab, setClubTab] = React.useState('current');
  const [selectedEventBoardKey, setSelectedEventBoardKey] = React.useState('weight');
  const [clubCurrentEvent, setClubCurrentEvent] = React.useState(null);
  const [clubPreviousEvent, setClubPreviousEvent] = React.useState(null);
  const [selectedQuestCode, setSelectedQuestCode] = React.useState('');
  const [loading, setLoading] = React.useState(false);
  const [error, setError] = React.useState(null);
  const [search, setSearch] = React.useState([]);
  const [searchLoading, setSearchLoading] = React.useState(false);
  const [searchError, setSearchError] = React.useState(null);
  const [selectedClubId, setSelectedClubId] = React.useState(null);
  const [searchQuery, setSearchQuery] = React.useState('');
  const [name, setName] = React.useState('');
  const [confirming, setConfirming] = React.useState(false);
  const [createLoading, setCreateLoading] = React.useState(false);
  const [createError, setCreateError] = React.useState(null);
  const [joinLoading, setJoinLoading] = React.useState(false);
  const [joinError, setJoinError] = React.useState(null);
  const [chatOpen, setChatOpen] = React.useState(false);
  const [chatMessages, setChatMessages] = React.useState([]);
  const [chatLoading, setChatLoading] = React.useState(false);
  const [chatOlderLoading, setChatOlderLoading] = React.useState(false);
  const [chatHasMore, setChatHasMore] = React.useState(true);
  const [chatSending, setChatSending] = React.useState(false);
  const [chatDraft, setChatDraft] = React.useState('');
  const [chatError, setChatError] = React.useState(null);
  const chatScrollRef = React.useRef(null);
  const chatMessagesRef = React.useRef([]);
  const chatOlderLoadingRef = React.useRef(false);
  const chatHasMoreRef = React.useRef(true);
  const chatScrollModeRef = React.useRef(null);
  const [infoDraft, setInfoDraft] = React.useState('');
  const [infoSaving, setInfoSaving] = React.useState(false);
  const [infoError, setInfoError] = React.useState(null);
  const [settingsWeight, setSettingsWeight] = React.useState('');
  const [settingsRecruiting, setSettingsRecruiting] = React.useState(true);
  const [settingsSaving, setSettingsSaving] = React.useState(false);
  const [settingsError, setSettingsError] = React.useState(null);
  const coinLocale = (typeof document!=='undefined' && document.documentElement.lang==='en') ? 'en-US' : 'ru-RU';
  const roleLabel = React.useCallback(role => {
    if(role === 'president') return t('clubRolePresident');
    if(role === 'heir') return t('clubRoleHeir');
    if(role === 'veteran') return t('clubRoleVeteran');
    if(role === 'novice') return t('clubRoleNovice');
    return role;
  }, []);

  const roleColorClass = React.useCallback(role => {
    if(role === 'president') return 'text-amber-300';
    if(role === 'heir') return 'text-red-400';
    if(role === 'veteran') return 'text-blue-400';
    if(role === 'novice') return 'text-green-400';
    return 'text-teal-200';
  }, []);

  const canCreate = (me?.totalWeight || 0) >= CLUB_MIN_WEIGHT;

  const resetState = React.useCallback(() => {
    setMode('hub');
    setClub(null);
    setClubView('ratings');
    setClubTab('current');
    setSelectedEventBoardKey('weight');
    setClubCurrentEvent(null);
    setClubPreviousEvent(null);
    setSelectedQuestCode('');
    setLoading(false);
    setError(null);
    setSearch([]);
    setSearchLoading(false);
    setSearchError(null);
    setSelectedClubId(null);
    setSearchQuery('');
    setName('');
    setConfirming(false);
    setCreateLoading(false);
    setCreateError(null);
    setJoinLoading(false);
    setJoinError(null);
    setChatOpen(false);
    setChatMessages([]);
    setChatLoading(false);
    setChatOlderLoading(false);
    setChatHasMore(true);
    setChatSending(false);
    setChatDraft('');
    setChatError(null);
    setInfoDraft('');
    setInfoSaving(false);
    setInfoError(null);
    setSettingsWeight('');
    setSettingsRecruiting(true);
    setSettingsSaving(false);
    setSettingsError(null);
  }, []);

  const loadClub = React.useCallback(async () => {
    setLoading(true);
    setError(null);
    try{
      const resp = await fetch(`/api/club`, {credentials:'include'});
      if(resp.status === 204){
        setClub(null);
        setClubCurrentEvent(null);
        setClubPreviousEvent(null);
        setMode('hub');
        return;
      }
      if(!resp.ok){
        if(resp.status===401) throw new Error('unauthorized');
        throw new Error('load_failed');
      }
      const data = await resp.json();
      setClub(data);
      setClubView('ratings');
      setClubTab('current');
      setSelectedQuestCode('');
      setMode('club');
      try{
        const currentResp = await fetch(`/api/events/current`, {credentials:'include'});
        setClubCurrentEvent(currentResp.status === 200 ? await currentResp.json() : null);
        const previousResp = await fetch(`/api/events/previous`, {credentials:'include'});
        setClubPreviousEvent(previousResp.status === 200 ? await previousResp.json() : null);
      }catch(_){
        setClubCurrentEvent(null);
        setClubPreviousEvent(null);
      }
    }catch(e){
      setError(e.message==='unauthorized' ? t('authRequired') : t('clubLoadFailed'));
    }finally{
      setLoading(false);
    }
  }, []);

  const loadSearch = React.useCallback(async (query) => {
    setSearchLoading(true);
    setSearchError(null);
    try{
      const trimmed = typeof query === 'string' ? query.trim() : searchQuery.trim();
      const url = trimmed
        ? `/api/club/search?q=${encodeURIComponent(trimmed)}`
        : '/api/club/search';
      const resp = await fetch(url, {credentials:'include'});
      if(!resp.ok){
        if(resp.status===401) throw new Error('unauthorized');
        throw new Error('search_failed');
      }
      const data = await resp.json();
      const list = Array.isArray(data) ? data : [];
      setSearch(list);
      if(list.length === 0){
        setSelectedClubId(null);
      }else{
        setSelectedClubId((currentId) => {
          const hasSelected = currentId && list.some(item => item.id === currentId);
          return hasSelected ? currentId : (list[0]?.id || null);
        });
      }
    }catch(e){
      setSearchError(e.message==='unauthorized' ? t('authRequired') : t('clubSearchFailed'));
    }finally{
      setSearchLoading(false);
    }
  }, [searchQuery]);

  const loadChat = React.useCallback(async () => {
    setChatLoading(true);
    setChatError(null);
    chatScrollModeRef.current = { type: 'bottom' };
    try{
      const resp = await fetch(`/api/club/chat`, {credentials:'include'});
      if(!resp.ok){
        if(resp.status===401) throw new Error('unauthorized');
        throw new Error('chat_failed');
      }
      const data = await resp.json();
      const list = Array.isArray(data) ? data : [];
      setChatMessages(list);
      setChatHasMore(list.length >= 100);
    }catch(e){
      setChatError(e.message==='unauthorized' ? t('authRequired') : t('clubChatFailed'));
    }finally{
      setChatLoading(false);
    }
  }, []);

  const loadOlderChat = React.useCallback(async () => {
    const current = chatMessagesRef.current;
    if(chatOlderLoadingRef.current || !chatHasMoreRef.current || current.length === 0) return;
    const oldestId = current[0]?.id;
    if(!oldestId) return;
    const node = chatScrollRef.current;
    chatScrollModeRef.current = {
      type: 'preserve',
      scrollHeight: node?.scrollHeight || 0,
      scrollTop: node?.scrollTop || 0,
    };
    setChatOlderLoading(true);
    setChatError(null);
    try{
      const resp = await fetch(`/api/club/chat?beforeId=${encodeURIComponent(oldestId)}&limit=20`, {credentials:'include'});
      if(!resp.ok){
        if(resp.status===401) throw new Error('unauthorized');
        throw new Error('chat_failed');
      }
      const data = await resp.json();
      const older = Array.isArray(data) ? data : [];
      setChatHasMore(older.length >= 20);
      if(older.length > 0){
        setChatMessages(existing => {
          const existingIds = new Set(existing.map(item => item.id));
          return older.filter(item => !existingIds.has(item.id)).concat(existing);
        });
      }
    }catch(e){
      setChatError(e.message==='unauthorized' ? t('authRequired') : t('clubChatFailed'));
    }finally{
      setChatOlderLoading(false);
    }
  }, []);

  const parseClubError = React.useCallback((code, fallbackKey) => {
    if(code === 'already_in_club') return t('clubAlreadyIn');
    if(code === 'club_full') return t('clubFull');
    if(code === 'recruitment_closed') return t('clubRecruitmentClosed');
    if(code?.startsWith('weight_required')) {
      const weight = code.split(':')[1];
      const value = weight ? Number(weight) : CLUB_MIN_WEIGHT;
      return t('clubNeedWeightError', Number.isFinite(value) ? value : CLUB_MIN_WEIGHT);
    }
    if(code === 'not_enough_coins') return t('clubNotEnoughCoins');
    if(code === 'name_empty') return t('clubNameEmpty');
    if(code === 'name_too_long') return t('clubNameTooLong');
    if(code === 'name_profanity') return t('clubNameProfanity');
    if(code === 'message_empty') return t('clubChatMessageEmpty');
    if(code === 'not_found') return t('clubNotFound');
    if(code === 'info_too_long') return t('clubInfoTooLong');
    if(code === 'invalid_min_weight') return t('clubInvalidMinWeight');
    return t(fallbackKey);
  }, []);

  const handleCreate = React.useCallback(async () => {
    const trimmed = name.trim();
    setCreateError(null);
    if(!trimmed){
      setCreateError(t('clubNameEmpty'));
      return;
    }
    if(trimmed.length > 20){
      setCreateError(t('clubNameTooLong'));
      return;
    }
    setCreateLoading(true);
    try{
      const resp = await fetch(`/api/club/create`, {
        method:'POST',
        credentials:'include',
        headers:{'Content-Type':'application/json'},
        body: JSON.stringify({name: trimmed})
      });
      if(!resp.ok){
        const data = await resp.json().catch(()=> ({}));
        throw new Error(data.error || 'create_failed');
      }
      const data = await resp.json();
      setClub(data);
      setMode('club');
      setClubView('ratings');
      setClubTab('current');
      setSelectedQuestCode('');
      setName('');
      setConfirming(false);
      onReloadProfile?.();
    }catch(e){
      setCreateError(parseClubError(e.message, 'clubCreateFailed'));
    }finally{
      setCreateLoading(false);
    }
  }, [name, onReloadProfile, parseClubError]);

  const handleJoin = React.useCallback(async () => {
    if(!selectedClubId) return;
    setJoinError(null);
    setJoinLoading(true);
    try{
      const resp = await fetch(`/api/club/${selectedClubId}/join`, {method:'POST', credentials:'include'});
      if(!resp.ok){
        const data = await resp.json().catch(()=> ({}));
        throw new Error(data.error || 'join_failed');
      }
      const data = await resp.json();
      setClub(data);
      setMode('club');
      setClubView('ratings');
      setClubTab('current');
      setSelectedQuestCode('');
      setSelectedClubId(null);
      onReloadProfile?.();
    }catch(e){
      setJoinError(parseClubError(e.message, 'clubJoinFailed'));
    }finally{
      setJoinLoading(false);
    }
  }, [selectedClubId, onReloadProfile, parseClubError]);

  const canManageMembers = React.useMemo(() => (
    club?.role === 'president' || club?.role === 'heir'
  ), [club?.role]);
  const [infoEditOpen, setInfoEditOpen] = React.useState(false);
  const infoPanelRef = React.useRef(null);

  const canActOnMember = React.useCallback((member) => {
    if(!club || !member) return false;
    if(member.userId === me?.id) return false;
    if(club.role === 'president') return member.role !== 'president';
    if(club.role === 'heir') return member.role === 'veteran' || member.role === 'novice';
    return false;
  }, [club, me?.id]);

  React.useEffect(() => {
    if(!active) return;
    resetState();
    loadClub();
  }, [active, resetState, loadClub]);

  React.useEffect(() => {
    if(!club) return;
    setInfoDraft(club.info || '');
    setSettingsWeight(String(Math.round(club.minJoinWeightKg || 0)));
    setSettingsRecruiting(!!club.recruitingOpen);
    setInfoError(null);
    setSettingsError(null);
    setInfoEditOpen(false);
  }, [club?.id]);
  React.useEffect(() => {
    if(!canManageMembers) setInfoEditOpen(false);
  }, [canManageMembers]);
  React.useEffect(() => {
    if(!infoEditOpen) return;
    const handleOutside = (event) => {
      if(infoPanelRef.current && !infoPanelRef.current.contains(event.target)){
        setInfoEditOpen(false);
      }
    };
    document.addEventListener('mousedown', handleOutside);
    document.addEventListener('touchstart', handleOutside);
    return () => {
      document.removeEventListener('mousedown', handleOutside);
      document.removeEventListener('touchstart', handleOutside);
    };
  }, [infoEditOpen]);

  const searchTimeoutRef = React.useRef(null);
  const lastAutoSearchQueryRef = React.useRef('');
  React.useEffect(() => {
    if(mode !== 'search') return;
    const trimmed = searchQuery.trim();
    if(!trimmed){
      lastAutoSearchQueryRef.current = '';
      return;
    }
    if(trimmed === lastAutoSearchQueryRef.current) return;
    if(searchTimeoutRef.current) clearTimeout(searchTimeoutRef.current);
    searchTimeoutRef.current = setTimeout(() => {
      lastAutoSearchQueryRef.current = trimmed;
      loadSearch(searchQuery);
    }, 500);
    return () => {
      if(searchTimeoutRef.current) clearTimeout(searchTimeoutRef.current);
    };
  }, [mode, searchQuery, loadSearch]);

  React.useEffect(() => {
    chatMessagesRef.current = chatMessages;
  }, [chatMessages]);

  React.useEffect(() => {
    chatOlderLoadingRef.current = chatOlderLoading;
  }, [chatOlderLoading]);

  React.useEffect(() => {
    chatHasMoreRef.current = chatHasMore;
  }, [chatHasMore]);

  React.useEffect(() => {
    if(!chatOpen || chatLoading || chatOlderLoading) return;
    const node = chatScrollRef.current;
    if(!node) return;
    requestAnimationFrame(() => {
      const mode = chatScrollModeRef.current;
      if(mode?.type === 'preserve'){
        node.scrollTop = node.scrollHeight - mode.scrollHeight + mode.scrollTop;
      }else if(mode?.type === 'bottom'){
        node.scrollTop = node.scrollHeight;
      }
      chatScrollModeRef.current = null;
    });
  }, [chatOpen, chatMessages, chatLoading, chatOlderLoading]);

  const handleChatScroll = React.useCallback(() => {
    const node = chatScrollRef.current;
    if(!node || node.scrollTop > 32) return;
    loadOlderChat();
  }, [loadOlderChat]);

  const weekData = clubTab === 'previous' ? club?.previousWeek : club?.currentWeek;
  const questWeekData = clubTab === 'previous' ? club?.previousQuestWeek : club?.currentQuestWeek;
  const clubEventData = clubTab === 'previous' ? clubPreviousEvent : clubCurrentEvent;
  const questList = Array.isArray(questWeekData?.quests) ? questWeekData.quests : [];
  const selectedQuest = questList.find(quest => quest.code === selectedQuestCode) || questList[0] || null;
  const viewingPreviousWeek = clubTab === 'previous';
  const formatWeekRange = (weekStartValue) => {
    if(!weekStartValue) return '';
    const start = new Date(`${weekStartValue}T00:00:00`);
    if(Number.isNaN(start.getTime())) return weekStartValue;
    const end = new Date(start);
    end.setDate(start.getDate() + 6);
    const formatter = new Intl.DateTimeFormat(coinLocale, { day:'2-digit', month:'2-digit' });
    return `${formatter.format(start)}–${formatter.format(end)}`;
  };
  const renderClubMemberEventRows = (title, rows, mode) => {
    const list = Array.isArray(rows) ? rows : [];
    const renderRow = row => {
      const isTopFish = mode === 'fish';
      const hasFish = isTopFish && row.fish && Number(row.weight || 0) > 0;
      const discovered = hasFish && ((me.caughtFishIds||[]).includes(row.fishId) || Number(row.userId) === Number(me.id));
      return (
        <div key={`${title}:${row.rank}:${row.userId}`} className={`p-2 rounded-xl border ${Number(row.userId) === Number(me.id) ? 'border-emerald-400' : 'border-white/10'}`}>
          <div className="flex items-center justify-between gap-3">
            <div className="min-w-0">
              <div className="font-semibold text-sm truncate">
                {row.rank} <bdi>{row.user || t('you')}</bdi>
              </div>
              <div className="text-xs opacity-70 truncate">{roleLabel(row.role)}</div>
              {isTopFish && (
                <div className="text-xs opacity-70 truncate">
                  {hasFish ? `${discovered ? translateFish(row.fish) : '???'} · ${Number(row.weight || 0).toFixed(2)} ${t('kg')}` : t('noData')}
                </div>
              )}
            </div>
            <div className="text-sm text-emerald-300 shrink-0">
              {isTopFish && !hasFish
                ? '—'
                : mode === 'count'
                  ? Number(row.value || 0).toFixed(0)
                  : `${Number(row.value || 0).toFixed(2)} ${t('kg')}`}
            </div>
          </div>
        </div>
      );
    };
    return (
      <div className="space-y-2">
        <div className="text-xs font-semibold opacity-80">{title}</div>
        {list.length === 0 ? <div className="text-sm opacity-70">{t('noData')}</div> : list.map(row => renderRow(row))}
      </div>
    );
  };

  React.useEffect(() => {
    if(!questList.length){
      setSelectedQuestCode('');
      return;
    }
    if(questList.some(quest => quest.code === selectedQuestCode)) return;
    setSelectedQuestCode(questList[0].code);
  }, [club?.id, clubTab, questWeekData?.weekStart, selectedQuestCode, questList]);

  React.useEffect(() => {
    setSelectedEventBoardKey('weight');
  }, [clubView, clubTab, clubEventData?.event?.id]);

  if(!active) return null;

  const handleLeave = async () => {
    if(!window.confirm(t('clubConfirmLeave'))) return;
    try{
      const resp = await fetch(`/api/club/leave`, {method:'POST', credentials:'include'});
      if(!resp.ok){
        const data = await resp.json().catch(()=> ({}));
        throw new Error(data.error || 'leave_failed');
      }
      resetState();
      onReloadProfile?.();
    }catch(e){
      setError(t('clubLeaveFailed'));
    }
  };

  const handleMemberAction = async (memberId, action) => {
    try{
      const resp = await fetch(`/api/club/members/${memberId}/${action}`, {method:'POST', credentials:'include'});
      if(!resp.ok){
        const data = await resp.json().catch(()=> ({}));
        throw new Error(data.error || 'action_failed');
      }
      const data = await resp.json();
      setClub(data);
    }catch(e){
      setError(t('clubActionFailed'));
    }
  };

  const handleSaveInfo = async (nextInfo) => {
    if(infoSaving) return;
    const infoValue = nextInfo ?? infoDraft;
    if((club?.info || '') === infoValue) return;
    setInfoError(null);
    setInfoSaving(true);
    try{
      const resp = await fetch(`/api/club/info`, {
        method:'POST',
        credentials:'include',
        headers:{'Content-Type':'application/json'},
        body: JSON.stringify({info: infoValue})
      });
      if(!resp.ok){
        const data = await resp.json().catch(()=> ({}));
        throw new Error(data.error || 'info_failed');
      }
      const data = await resp.json();
      setClub(data);
    }catch(e){
      setInfoError(parseClubError(e.message, 'clubInfoFailed'));
    }finally{
      setInfoSaving(false);
    }
  };

  const handleSaveSettings = async (nextWeight, nextRecruiting) => {
    if(settingsSaving) return;
    const weightValue = Number(nextWeight ?? settingsWeight);
    if(!Number.isFinite(weightValue) || weightValue < 0){
      setSettingsError(t('clubInvalidMinWeight'));
      return;
    }
    const recruitingValue = nextRecruiting ?? settingsRecruiting;
    if(Math.round(club?.minJoinWeightKg || 0) === Math.round(weightValue) && !!club?.recruitingOpen === !!recruitingValue){
      return;
    }
    setSettingsError(null);
    setSettingsSaving(true);
    try{
      const resp = await fetch(`/api/club/settings`, {
        method:'POST',
        credentials:'include',
        headers:{'Content-Type':'application/json'},
        body: JSON.stringify({minJoinWeightKg: weightValue, recruitingOpen: recruitingValue})
      });
      if(!resp.ok){
        const data = await resp.json().catch(()=> ({}));
        throw new Error(data.error || 'settings_failed');
      }
      const data = await resp.json();
      setClub(data);
    }catch(e){
      setSettingsError(parseClubError(e.message, 'clubSettingsFailed'));
    }finally{
      setSettingsSaving(false);
    }
  };

  const handleSendChat = async () => {
    const trimmed = chatDraft.trim();
    if(!trimmed){
      setChatError(t('clubChatMessageEmpty'));
      return;
    }
    if(chatSending) return;
    setChatSending(true);
    setChatError(null);
    try{
      const resp = await fetch(`/api/club/chat`, {
        method:'POST',
        credentials:'include',
        headers:{'Content-Type':'application/json'},
        body: JSON.stringify({text: trimmed}),
      });
      if(!resp.ok){
        const data = await resp.json().catch(()=> ({}));
        throw new Error(data.error || 'chat_failed');
      }
      const data = await resp.json();
      chatScrollModeRef.current = { type: 'bottom' };
      setChatMessages(existing => existing.some(item => item.id === data.id) ? existing : existing.concat(data));
      setChatDraft('');
    }catch(e){
      setChatError(parseClubError(e.message, 'clubChatSendFailed'));
    }finally{
      setChatSending(false);
    }
  };

  const localizeChatMessage = (message) => {
    if(typeof message !== 'string') return message;
    const trimmed = message.trim();
    if(!trimmed.startsWith('{')) return message;
    try{
      const payload = JSON.parse(trimmed);
      if(!payload || typeof payload.key !== 'string') return message;
      const params = payload.params && typeof payload.params === 'object' ? payload.params : undefined;
      return t(payload.key, params);
    }catch(e){
      return message;
    }
  };

  const parseChatPayload = (message) => {
    if(typeof message !== 'string') return null;
    const trimmed = message.trim();
    if(!trimmed.startsWith('{')) return null;
    try{
      const payload = JSON.parse(trimmed);
      if(!payload || typeof payload.key !== 'string') return null;
      const params = payload.params && typeof payload.params === 'object' ? payload.params : {};
      return { key: payload.key, params };
    }catch(e){
      return null;
    }
  };

  const renderChatMessage = (item) => {
    const message = typeof item === 'string' ? item : item?.message;
    const payload = parseChatPayload(message);
    if(payload?.key === 'clubChatMemberMessage'){
      const rank = payload.params.rank || payload.params.role || '';
      const sender = payload.params.sender || payload.params.name || t('you');
      const text = payload.params.text || payload.params.message || '';
      const colorClass = roleColorClass(rank);
      return (
        <span>
          <span className={`font-semibold ${colorClass}`}>{sender}</span>
          {' '}
          <span className={`font-semibold ${colorClass}`}>({roleLabel(rank)})</span>
          {`: ${text}`}
        </span>
      );
    }
    const localizedMessage = localizeChatMessage(message);
    if(!localizedMessage) return localizedMessage;
    const rarityColorMap = window.rarityColors || {};
    const ruMatch = localizedMessage.match(/^(.*поймал )(?:(мифическую|легендарную)) рыбу: (.+?)(?: на ([^,]+), ([0-9.,]+) кг)?(\.?)$/i);
    if(ruMatch){
      const [, prefix, rarityLabel, fishName, locationName, weightLabel, suffix] = ruMatch;
      const rarityKey = rarityLabel?.toLowerCase() === 'мифическую' ? 'mythic' : 'legendary';
      const className = rarityColorMap[rarityKey] || '';
      return (
        <span>
          {prefix}{rarityLabel} рыбу: <span className={className}>{translateFish(fishName)}</span>
          {locationName ? ` на ${locationName}, ${weightLabel} кг` : ''}{suffix}
        </span>
      );
    }
    const enMatch = localizedMessage.match(/^(.*caught a )(?:(mythic|legendary)) fish: (.+?)(?: at ([^,]+), ([0-9.,]+) kg)?(\.?)$/i);
    if(enMatch){
      const [, prefix, rarityLabel, fishName, locationName, weightLabel, suffix] = enMatch;
      const rarityKey = rarityLabel?.toLowerCase() === 'mythic' ? 'mythic' : 'legendary';
      const className = rarityColorMap[rarityKey] || '';
      return (
        <span>
          {prefix}{rarityLabel} fish: <span className={className}>{translateFish(fishName)}</span>
          {locationName ? ` at ${locationName}, ${weightLabel} kg` : ''}{suffix}
        </span>
      );
    }
    return localizedMessage;
  };

  return (
    <div className="flex-1 flex flex-col pb-safe">
      <div className="flex items-center justify-between gap-2 mb-3">
        <button onClick={onClose} className="px-4 py-2 rounded-xl glass flex items-center gap-2 font-semibold">
          <span>←</span>
          <span>{t('back')}</span>
        </button>
        {mode === 'club' && club && (
          <button
            type="button"
            className="px-4 py-2 rounded-xl glass text-sm font-semibold"
            onClick={()=>{
              setChatOpen(true);
              loadChat();
            }}
          >{t('clubChat')}</button>
        )}
      </div>

      {prizePanel}
      {chatOpen && (
        <div className="fixed inset-0 z-50">
          <div onClick={()=>setChatOpen(false)} className="absolute inset-0 bg-black/60"></div>
          <div className="absolute inset-x-4 top-16 bottom-16 glass rounded-2xl p-4 flex flex-col">
            <div className="flex items-center justify-between mb-3">
              <div className="text-lg font-semibold">{t('clubChatTitle')}</div>
              <div className="flex items-center gap-2">
                <button
                  type="button"
                  className="px-3 py-1 rounded-xl glass text-sm"
                  onClick={loadChat}
                  disabled={chatLoading}
                >{t('clubChatRefresh')}</button>
                <button onClick={()=>setChatOpen(false)} className="px-3 py-1 rounded-xl glass">✕</button>
              </div>
            </div>
            <div ref={chatScrollRef} onScroll={handleChatScroll} className="flex-1 space-y-2 overflow-y-auto pr-1 text-sm">
              {chatLoading ? (
                <div className="text-sm opacity-70">{t('loading')}</div>
              ) : chatMessages.length === 0 ? (
                <div className="text-sm opacity-70">{t('clubChatEmpty')}</div>
              ) : (
                <>
                  {chatOlderLoading && <div className="text-xs opacity-70 text-center">{t('loading')}</div>}
                  {chatMessages.map(item => {
                    const ts = item.createdAt ? new Date(item.createdAt).toLocaleString(coinLocale) : '';
                    return (
                      <div key={item.id || item.createdAt} className="p-2 rounded-xl border border-white/10">
                        <div className="text-xs opacity-70">{ts}</div>
                        <div className="mt-1">{renderChatMessage(item)}</div>
                      </div>
                    );
                  })}
                </>
              )}
            </div>
            {chatError && <div className="mt-2 text-xs text-red-300">{chatError}</div>}
            <form
              className="mt-3 flex items-end gap-2"
              onSubmit={ev=>{
                ev.preventDefault();
                handleSendChat();
              }}
            >
              <textarea
                value={chatDraft}
                onChange={ev=>setChatDraft(ev.target.value)}
                placeholder={t('clubChatPlaceholder')}
                maxLength={500}
                rows={1}
                className="flex-1 min-h-[42px] max-h-24 px-3 py-2 rounded-xl glass outline-none resize-none text-sm"
                disabled={chatSending}
              />
              <button
                type="submit"
                className="px-3 py-2 rounded-xl glass text-sm font-semibold disabled:opacity-50"
                disabled={chatSending || !chatDraft.trim()}
              >{chatSending ? t('loading') : t('clubChatSend')}</button>
            </form>
          </div>
        </div>
      )}

      {loading ? (
        <div className="text-sm opacity-70">{t('loading')}</div>
      ) : error ? (
        <div className="text-sm opacity-70">{error}</div>
      ) : mode === 'club' && club ? (
        <div className="space-y-4 pb-2">
          <div className="flex items-start justify-between gap-3">
            <div>
              <div className="text-base font-semibold">{club.name}</div>
              <div className="text-xs opacity-70">{roleLabel(club.role)}</div>
            </div>
            <div className="text-xs opacity-70">{club.memberCount}/{club.capacity}</div>
          </div>

          <div
            ref={infoPanelRef}
            onClick={() => {
              if(canManageMembers && !infoEditOpen) setInfoEditOpen(true);
            }}
            className={`p-3 rounded-xl border border-white/10 space-y-3 ${canManageMembers && !infoEditOpen ? 'cursor-pointer' : ''}`}
          >
            <div className="text-sm font-semibold mb-1">{t('clubInfoTitle')}</div>
            {canManageMembers && infoEditOpen ? (
              <div className="space-y-2">
                <textarea
                  value={infoDraft}
                  onChange={e=>{ setInfoDraft(e.target.value); setInfoError(null); }}
                  onBlur={e=>handleSaveInfo(e.target.value)}
                  maxLength={500}
                  rows={4}
                  className="w-full px-3 py-2 rounded-xl bg-black/40 border border-white/10 text-xs"
                  placeholder={t('clubInfoPlaceholder')}
                />
                {infoError && <div className="text-xs text-red-400">{infoError}</div>}
              </div>
            ) : (
              <div className="text-xs opacity-70">{club.info?.trim() ? club.info : t('clubInfoPlaceholder')}</div>
            )}
            {canManageMembers && infoEditOpen ? (
              <div className="space-y-3">
                <div className="space-y-1">
                  <div className="text-xs opacity-70">{t('clubMinJoinWeightLabel')}</div>
                  <input
                    type="number"
                    min="0"
                    step="1"
                    value={settingsWeight}
                    onChange={e=>{ setSettingsWeight(e.target.value); setSettingsError(null); }}
                    onBlur={e=>handleSaveSettings(e.target.value, settingsRecruiting)}
                    className="w-full px-3 py-2 rounded-xl bg-black/40 border border-white/10 text-xs"
                  />
                </div>
                <label className="flex items-center gap-2 text-xs">
                  <input
                    type="checkbox"
                    checked={settingsRecruiting}
                    onChange={e=>{
                      const nextValue = e.target.checked;
                      setSettingsRecruiting(nextValue);
                      setSettingsError(null);
                      handleSaveSettings(settingsWeight, nextValue);
                    }}
                  />
                  {t('clubRecruitingOpenLabel')}
                </label>
                {settingsError && <div className="text-xs text-red-400">{settingsError}</div>}
              </div>
            ) : (
              <div className="space-y-1 text-xs opacity-70">
                <div>{t('clubSearchMinWeight', Math.round(club.minJoinWeightKg || 0))}</div>
                <div>{t('clubRecruitingOpenLabel')}: {club.recruitingOpen ? '✅' : '❌'}</div>
              </div>
            )}
          </div>

          <SegmentedControl
            value={clubView}
            onChange={setClubView}
            items={[
              {value:'ratings', label:t('ratings')},
              {value:'tournament', label:t('clubTournament')},
              {value:'quests', label:t('quests')},
            ]}
          />
          <SegmentedControl
            value={clubTab}
            onChange={setClubTab}
            items={[
              {value:'current', label:clubView === 'tournament' ? t('current') : t('clubCurrentWeek')},
              {value:'previous', label:clubView === 'tournament' ? t('previous') : t('clubPreviousWeek')},
            ]}
          />
          <div className="space-y-2 max-h-64 overflow-y-auto pr-1">
            <div className="text-xs opacity-70">
              {clubView === 'tournament'
                ? (clubEventData?.event ? `${new Date(clubEventData.event.startTime*1000).toLocaleString()} — ${new Date(clubEventData.event.endTime*1000).toLocaleString()}` : '')
                : formatWeekRange((clubView === 'quests' ? questWeekData?.weekStart : weekData?.weekStart))}
            </div>
            {clubView === 'ratings' ? (
              (weekData?.members || []).length === 0 ? (
                <div className="text-sm opacity-70">{t('clubNoContributions')}</div>
              ) : (
                weekData.members.map(member => (
                  <div key={member.userId} className="p-2 rounded-xl border border-white/10 space-y-2">
                    <div className="flex items-center justify-between gap-3">
                      <div>
                        <div className="font-semibold text-sm">
                          <bdi>{member.name || '—'}</bdi>
                        </div>
                        <div className="text-xs opacity-70">{roleLabel(member.role)}</div>
                      </div>
                      <div className="text-sm text-yellow-300">🪙 {Number(member.coins || 0).toLocaleString(coinLocale)}</div>
                    </div>
                    {!viewingPreviousWeek && canManageMembers && canActOnMember(member) && (
                      <div className="flex flex-wrap gap-2 text-xs">
                        {member.role !== 'heir' && member.role !== 'president' && (
                          <button
                            type="button"
                            className="px-2 py-1 rounded-lg glass"
                            onClick={()=>handleMemberAction(member.userId, 'promote')}
                          >{t('clubPromote')}</button>
                        )}
                        {member.role !== 'novice' && (
                          <button
                            type="button"
                            className="px-2 py-1 rounded-lg glass"
                            onClick={()=>handleMemberAction(member.userId, 'demote')}
                          >{t('clubDemote')}</button>
                        )}
                        <button
                          type="button"
                          className="px-2 py-1 rounded-lg glass text-red-300"
                          onClick={()=>{
                            if(window.confirm(t('clubConfirmKick', member.name || '—'))){
                              handleMemberAction(member.userId, 'kick');
                            }
                          }}
                        >{t('clubKick')}</button>
                        {club.role === 'president' && member.role === 'heir' && (
                          <button
                            type="button"
                            className="px-2 py-1 rounded-lg bg-yellow-400 text-black"
                            onClick={()=>handleMemberAction(member.userId, 'appoint-president')}
                          >{t('clubAppointPresident')}</button>
                        )}
                      </div>
                    )}
                  </div>
                ))
              )
            ) : clubView === 'tournament' ? (
              !clubEventData ? (
                <div className="text-sm opacity-70">{t('eventsEmpty')}</div>
              ) : (
                <>
                  <div className="p-3 rounded-xl border border-amber-400/40 bg-amber-400/10">
                    <div className="font-semibold">{clubEventData.event.name}</div>
                    <div className="text-xs opacity-70">{t('specialEvent')}</div>
                  </div>
                  <SegmentedControl
                    value={selectedEventBoardKey}
                    onChange={setSelectedEventBoardKey}
                    items={[
                      {value:'weight', label:t('clubEventTotalWeight')},
                      {value:'count', label:t('clubEventTotalCount')},
                      {value:'fish', label:t('clubEventTopFish')},
                    ]}
                  />
                  {selectedEventBoardKey === 'count'
                    ? renderClubMemberEventRows(t('clubEventTotalCount'), clubEventData.clubMembers?.totalCount, 'count')
                    : selectedEventBoardKey === 'fish'
                      ? renderClubMemberEventRows(t('clubEventTopFish'), clubEventData.clubMembers?.topFish, 'fish')
                      : renderClubMemberEventRows(t('clubEventTotalWeight'), clubEventData.clubMembers?.totalWeight, 'weight')}
                </>
              )
            ) : !questList.length ? (
              <div className="text-sm opacity-70">{t('noData')}</div>
            ) : (
              <>
                <SegmentedControl
                  value={selectedQuest?.code || ''}
                  onChange={setSelectedQuestCode}
                  items={questList.map(quest => ({value:quest.code, label:quest.name}))}
                />
                {selectedQuest && (
                  <>
                    <div className={`p-3 rounded-xl border ${selectedQuest.completed ? 'border-emerald-500/60 bg-emerald-500/10' : 'border-white/10'}`}>
                      <div className="flex items-start justify-between gap-3">
                        <div>
                          <div className="font-semibold">{selectedQuest.name}</div>
                          <div className="text-xs opacity-70 mt-1">{selectedQuest.description}</div>
                        </div>
                        {selectedQuest.completed && <div className="text-emerald-300 text-xs font-semibold uppercase">{t('questCompleted')}</div>}
                      </div>
                      <div className="mt-3 h-2 rounded-full bg-white/10 overflow-hidden">
                        <div
                          className={`h-2 rounded-full ${selectedQuest.completed ? 'bg-emerald-400' : 'bg-emerald-600'}`}
                          style={{width:`${Math.round(Math.min(1, (Math.max(0, Number(selectedQuest.progress) || 0) / Math.max(1, Number(selectedQuest.target) || 1))) * 100)}%`}}
                        ></div>
                      </div>
                      <div className="mt-2 flex items-center justify-between gap-3 text-xs">
                        <div className="opacity-70">{`${Number(selectedQuest.progress) || 0}/${Math.max(1, Number(selectedQuest.target) || 1)}`}</div>
                        <div className="text-yellow-300">{t('clubQuestRewardCoins', selectedQuest.rewardCoins)}</div>
                      </div>
                    </div>
                    {(selectedQuest.members || []).length === 0 ? (
                      <div className="text-sm opacity-70">{t('noData')}</div>
                    ) : (
                      selectedQuest.members.map(member => (
                        <div key={member.userId} className="p-2 rounded-xl border border-white/10">
                          <div className="flex items-center justify-between gap-3">
                            <div>
                              <div className="font-semibold text-sm">
                                <bdi>{member.name || '—'}</bdi>
                              </div>
                              <div className="text-xs opacity-70">{roleLabel(member.role)}</div>
                            </div>
                            <div className="text-sm text-emerald-300">{`${Number(member.progress || 0)}`}</div>
                          </div>
                        </div>
                      ))
                    )}
                  </>
                )}
              </>
            )}
          </div>
          {clubView === 'ratings' && (
            <div className="text-sm opacity-80 text-right">
              {t('clubWeeklyTotal', Number(weekData?.totalCoins || 0).toLocaleString(coinLocale))}
            </div>
          )}
          <button
            type="button"
            className="w-full px-3 py-2 rounded-xl glass text-red-300"
            onClick={handleLeave}
          >{t('clubLeave')}</button>
        </div>
      ) : mode === 'create' ? (
        <div className="space-y-3">
          {!canCreate && (
            <div className="text-sm opacity-70">{t('clubNeedWeightError', CLUB_MIN_WEIGHT)}</div>
          )}
          {canCreate && (
            <>
              <div className="text-sm opacity-70">{t('clubNameHint')}</div>
              <input
                type="text"
                maxLength={20}
                value={name}
                onChange={e=>{ setName(e.target.value); setCreateError(null); }}
                className="w-full px-3 py-2 rounded-xl bg-black/40 border border-white/10"
                placeholder={t('clubNamePlaceholder')}
              />
              {createError && <div className="text-sm text-red-400">{createError}</div>}
              {confirming ? (
                <div className="space-y-3">
                  <div className="text-sm opacity-80">{t('clubCreateConfirm', { name: name.trim(), coins: CLUB_CREATE_COST })}</div>
                  <div className="flex gap-2 text-sm">
                    <button
                      type="button"
                      className="flex-1 px-3 py-2 rounded-xl glass"
                      onClick={()=>setConfirming(false)}
                      disabled={createLoading}
                    >{t('cancel')}</button>
                    <button
                      type="button"
                      className="flex-1 px-3 py-2 rounded-xl bg-emerald-600 hover:bg-emerald-500 disabled:opacity-60"
                      onClick={handleCreate}
                      disabled={createLoading}
                    >{t('clubConfirmCreate')}</button>
                  </div>
                </div>
              ) : (
                <button
                  type="button"
                  className="w-full px-3 py-2 rounded-xl bg-yellow-400 text-black hover:bg-yellow-300 disabled:opacity-60"
                  onClick={()=>{
                    const trimmed = name.trim();
                    if(!trimmed){
                      setCreateError(t('clubNameEmpty'));
                      return;
                    }
                    if(trimmed.length > 20){
                      setCreateError(t('clubNameTooLong'));
                      return;
                    }
                    setConfirming(true);
                    setCreateError(null);
                  }}
                  disabled={createLoading}
                >{t('clubCreateCost', CLUB_CREATE_COST)}</button>
              )}
            </>
          )}
          <button
            type="button"
            className="w-full px-3 py-2 rounded-xl glass"
            onClick={()=>{ setMode('hub'); setConfirming(false); setCreateError(null); }}
          >{t('back')}</button>
        </div>
      ) : mode === 'search' ? (
        <div className="space-y-3">
          <input
            type="text"
            value={searchQuery}
            onChange={e=>{ setSearchQuery(e.target.value); setSearchError(null); }}
            placeholder={t('clubSearchPlaceholder')}
            className="w-full px-3 py-2 rounded-xl bg-black/40 border border-white/10"
          />
          {searchLoading ? (
            <div className="text-sm opacity-70">{t('loading')}</div>
          ) : searchError ? (
            <div className="text-sm opacity-70">{searchError}</div>
          ) : search.length === 0 ? (
            <div className="text-sm opacity-70">{t('clubSearchEmpty')}</div>
          ) : (
            <div className="space-y-2 max-h-64 overflow-y-auto pr-1">
              {search.map(item => (
                <button
                  key={item.id}
                  type="button"
                  onClick={()=>setSelectedClubId(item.id)}
                  className={`w-full text-left p-3 rounded-xl border ${selectedClubId===item.id ? 'border-emerald-500 bg-emerald-500/10' : 'border-white/10 hover:bg-white/5'}`}
                >
                  <div className="flex items-center justify-between gap-3">
                    <div className="font-semibold text-sm">
                      <bdi>{item.name}</bdi>
                    </div>
                    <div className="text-xs opacity-70">{item.memberCount}/{item.capacity}</div>
                  </div>
                  <div className="mt-1 text-xs opacity-70">
                    {item.info?.trim() ? item.info : t('clubInfoPlaceholder')}
                  </div>
                  <div className="mt-1 text-xs opacity-60">
                    {t('clubSearchMinWeight', Math.round(item.minJoinWeightKg || 0))}
                  </div>
                </button>
              ))}
            </div>
          )}
          {joinError && <div className="text-sm text-red-400">{joinError}</div>}
          <div className="flex gap-2 text-sm">
            <button
              type="button"
              className="flex-1 px-3 py-2 rounded-xl glass"
              onClick={()=>{ loadSearch(searchQuery); }}
              disabled={searchLoading}
            >{t('clubSearchSubmit')}</button>
            <button
              type="button"
              className="flex-1 px-3 py-2 rounded-xl bg-emerald-600 hover:bg-emerald-500 disabled:opacity-60"
              onClick={handleJoin}
              disabled={joinLoading || !selectedClubId || searchLoading || searchError}
            >{t('clubJoin')}</button>
          </div>
          <button
            type="button"
            className="w-full px-3 py-2 rounded-xl glass"
            onClick={()=>{ setMode('hub'); setJoinError(null); }}
          >{t('back')}</button>
        </div>
      ) : (
        <div className="space-y-3">
          <button
            type="button"
            className="w-full px-3 py-2 rounded-xl bg-emerald-600 hover:bg-emerald-500"
            onClick={()=>{ setMode('create'); setCreateError(null); setConfirming(false); }}
          >{t('clubCreate')}</button>
          <button
            type="button"
            className="w-full px-3 py-2 rounded-xl glass"
            onClick={()=>{ setMode('search'); loadSearch(); }}
          >{t('clubSearch')}</button>
          {createError && <div className="text-sm text-red-400">{createError}</div>}
        </div>
      )}
    </div>
  );
}
