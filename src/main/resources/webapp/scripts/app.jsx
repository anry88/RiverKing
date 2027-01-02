const tg = window.Telegram?.WebApp;
console.log('initData length:', tg?.initData?.length || 0, 'platform:', tg?.platform);
const APP_CONFIG = window.APP_CONFIG || {};
const APP_DEV_MODE = APP_CONFIG.devMode === true;
const DURABLE_FISHING = APP_CONFIG.durableFishingV2 === true && typeof globalThis.crypto?.randomUUID === 'function';
const PENDING_FINISH_KEY = 'rk.pending.finish.v2';
const FINISH_STORES = ['localStorage','sessionStorage'];

function forgetPendingFinish(owner, castId){
  for(const name of FINISH_STORES){
    try{
      const storage = window[name];
      const pending = JSON.parse(storage.getItem(PENDING_FINISH_KEY));
      if(pending?.owner===owner && pending?.castId===castId) storage.removeItem(PENDING_FINISH_KEY);
    }catch(e){}
  }
}

function readPendingFinish(owner){
  for(const name of FINISH_STORES){
    try{
      const storage = window[name];
      const pending = JSON.parse(storage.getItem(PENDING_FINISH_KEY));
      if(!pending) continue;
      const c = pending.command, age = Date.now()-pending.savedAt;
      if(pending.owner!==owner || typeof pending.castId!=='string' ||
        !/^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i.test(pending.castId) ||
        !Number.isFinite(age) || age<0 || age>=86400000 ||
        !Number.isInteger(c?.wait) || c.wait<5 || c.wait>30 ||
        !Number.isFinite(c?.reaction) || typeof c?.success!=='boolean'){
        storage.removeItem(PENDING_FINISH_KEY);
        continue;
      }
      return {owner,castId:pending.castId,command:{wait:c.wait,reaction:c.reaction,success:c.success}};
    }catch(e){}
  }
  return null;
}

function rememberPendingFinish(owner,castId,command){
  const previous = readPendingFinish(owner);
  if(previous?.castId===castId) return;
  const entry = JSON.stringify({owner,castId,command,savedAt:Date.now()});
  for(const name of FINISH_STORES){
    try{
      window[name].setItem(PENDING_FINISH_KEY,entry);
      return;
    }catch(e){}
  }
}

const TELEGRAM_BOT_NAME = APP_CONFIG.botName || 'river_king_bot';
const BROWSER_CLIENT = window.RK_BROWSER || null;
const BROWSER_MODE = Boolean(BROWSER_CLIENT?.mode);

const params = new URLSearchParams(window.location.search);
const refToken = tg?.initDataUnsafe?.start_param
  || params.get('tgWebAppStartParam')
  || params.get('ref');
const makeT = window.makeT || ((lang) => (key) => key);
let t = window.t || ((key) => key);
const TAP_CHALLENGE_DURATION_MS = window.TAP_CHALLENGE_DURATION_MS || 5000;
const TAP_CHALLENGE_GOAL = window.TAP_CHALLENGE_GOAL || 10;
const CAST_READY_DELAY_MS = window.CAST_READY_DELAY_MS || 3000;
const CAST_ANIMATION_DEFAULT_MS = 560;
const initLang = window.initLang || 'en';
const translateLure = (name, lang) => {
  const fn = window.translateLure;
  if (typeof fn === 'function' && fn !== translateLure) return fn(name, lang);
  return name;
};
const useResizeObserver = window.useResizeObserver || (() => ({ w: 0, h: 0 }));
const ROD_IMG = window.ROD_IMG || '/app/assets/rods/yellow_rod.png';
const tgParam = (()=>{
  try{
    const raw = window.location.search + window.location.hash;
    const m = raw.match(/(?:^|[?&#])tgWebAppData=([^&]+)/);
    return m ? decodeURIComponent(m[1]) : null;
  }catch{ return null; }
})();
const hasTelegramContext = Boolean(tg?.initData || tgParam);
const openInTelegramUrl = `https://t.me/${TELEGRAM_BOT_NAME}/app`;

const MAIN_TAB_IDS = new Set(['fish', ...LEADER_TABS, 'guide', 'club', 'shop']);

const HOOK_WINDOW_MS = 5000;
const HOOK_GRACE_MS = 1000;
const FAIL_REACTION_SECONDS = (HOOK_WINDOW_MS + HOOK_GRACE_MS) / 1000;
const BOBBER_ICON = window.BOBBER_ICON || '/app/assets/menu/bobber.png';
const AssetImage = window.AssetImage;
const preloadAsset = window.preloadAsset;

function randomProFishingCastSpot(){
  return { xRoll: Math.random(), yRoll: Math.random(), proMode: true, castDurationMs: CAST_ANIMATION_DEFAULT_MS };
}

function EyeIcon(){
  return (
    <svg viewBox="0 0 24 24" className="w-5 h-5" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <path d="M1 12s4-7 11-7 11 7 11 7-4 7-11 7-11-7-11-7z"/>
      <circle cx="12" cy="12" r="3"/>
    </svg>
  );
}

function EyeOffIcon(){
  return (
    <svg viewBox="0 0 24 24" className="w-5 h-5" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <path d="M17.94 17.94A10.07 10.07 0 0 1 12 20c-7 0-11-8-11-8a18.45 18.45 0 0 1 5.06-5.94M9.9 4.24A9.12 9.12 0 0 1 12 4c7 0 11 8 11 8a18.5 18.5 0 0 1-2.16 3.19m-6.72-1.07a3 3 0 1 1-4.24-4.24"/>
      <line x1="1" y1="1" x2="23" y2="23"/>
    </svg>
  );
}

function PasswordField({ label, hint, value, onChange, autoComplete, maxLength, t }){
  const [show,setShow] = React.useState(false);
  const toggleLabel = show ? t('browserAuthHidePassword') : t('browserAuthShowPassword');
  return (
    <label className="block">
      <span className="text-xs opacity-80">{label}</span>
      <div className="relative mt-1">
        <input
          type={show ? 'text' : 'password'}
          value={value}
          onChange={onChange}
          autoComplete={autoComplete}
          maxLength={maxLength}
          className="w-full p-2 pr-10 rounded-lg bg-black/30 border border-white/10"
        />
        <button
          type="button"
          onClick={e => { e.preventDefault(); e.stopPropagation(); setShow(s => !s); }}
          aria-label={toggleLabel}
          title={toggleLabel}
          aria-pressed={show}
          className="absolute inset-y-0 right-0 px-2.5 flex items-center justify-center text-white/60 hover:text-white"
        >
          {show ? <EyeOffIcon/> : <EyeIcon/>}
        </button>
      </div>
      {hint && <span className="text-[10px] opacity-60">{hint}</span>}
    </label>
  );
}

function BrowserAuthScreen({ onAuthenticated }){
  const [mode,setMode] = React.useState('login');
  const [login,setLogin] = React.useState('');
  const [password,setPassword] = React.useState('');
  const [confirm,setConfirm] = React.useState('');
  const [busy,setBusy] = React.useState(false);
  const [error,setError] = React.useState(null);
  const [telegramLink,setTelegramLink] = React.useState(null);
  const [telegramStatus,setTelegramStatus] = React.useState(null);
  const [lang,setLang] = React.useState(() => window.initLang || 'en');
  const tt = React.useMemo(() => (window.makeT || makeT)(lang), [lang]);
  const loginPattern = /^[a-z0-9._-]{3,32}$/;
  const telegramOidcEnabled = Boolean(window.APP_CONFIG?.telegramOidcEnabled);
  const oidcParams = React.useMemo(() => new URLSearchParams(window.location.search), []);
  const oidcError = oidcParams.get('oidc_error');
  const oidcConflict = oidcParams.get('oidc_conflict') === '1';

  React.useEffect(() => {
    document.documentElement.lang = lang;
    try{ localStorage.setItem('lang', lang); }catch(e){}
    if(typeof window.makeT === 'function') window.t = window.makeT(lang);
  }, [lang]);

  async function submit(event){
    event.preventDefault();
    if(busy) return;
    const normalized = login.trim().toLowerCase();
    if(!loginPattern.test(normalized)){
      setError(tt('browserAuthInvalidLogin'));
      return;
    }
    if(password.length < 8 || password.length > 128){
      setError(tt('browserAuthInvalidPassword'));
      return;
    }
    if(mode === 'register' && password !== confirm){
      setError(tt('browserAuthPasswordMismatch'));
      return;
    }
    setBusy(true);
    setError(null);
    try{
      if(mode === 'register') await BROWSER_CLIENT.register(normalized, password, lang);
      else await BROWSER_CLIENT.login(normalized, password);
      onAuthenticated?.();
    }catch(e){
      const code = e?.message || '';
      if(code === 'login_taken') setError(tt('browserAuthLoginTaken'));
      else if(code === 'invalid_credentials' || code === 'invalid_login') setError(tt('browserAuthInvalidCredentials'));
      else if(code === 'invalid_password') setError(tt('browserAuthInvalidPassword'));
      else if(code === 'too_many_attempts') setError(tt('browserAuthTooManyAttempts', e.retryAfterSeconds || 60));
      else setError(tt('browserAuthGenericError'));
      setBusy(false);
    }
  }

  async function telegramLogin(){
    if(busy) return;
    setBusy(true);
    setError(null);
    setTelegramStatus(null);
    try{
      if(telegramOidcEnabled){
        const ref = BROWSER_CLIENT?.referralToken ? BROWSER_CLIENT.referralToken() : null;
        const r = await fetch('/api/browser/auth/telegram/start', {
          method: 'POST', credentials: 'include',
          headers: { 'Content-Type': 'application/json', 'Accept': 'application/json' },
          body: JSON.stringify({ ref }),
        });
        const d = await r.json().catch(() => null);
        if(!r.ok || !d?.authorizationUrl){
          setError(tt('browserAuthGenericError'));
          setBusy(false);
          return;
        }
        window.location.href = d.authorizationUrl;
        return;
      }
      const r = await fetch('/api/browser/auth/telegram/bot/start', {
        method: 'POST',
        credentials: 'include',
        headers: { 'Accept': 'application/json' },
      });
      const d = await r.json().catch(() => null);
      if(!r.ok || !d?.telegramLink){
        setError(tt('browserAuthGenericError'));
        setBusy(false);
        return;
      }
      setTelegramLink(d);
      setBusy(false);
      window.open(d.telegramLink, '_blank', 'noopener,noreferrer');
    }catch(e){
      setError(tt('browserAuthGenericError'));
      setBusy(false);
    }
  }

  React.useEffect(() => {
    if(!telegramLink?.sessionToken) return undefined;
    let cancelled = false;
    const poll = async () => {
      try{
        const r = await fetch(`/api/browser/auth/telegram/bot/status/${encodeURIComponent(telegramLink.sessionToken)}`, {
          credentials: 'include',
          headers: { 'Accept': 'application/json' },
        });
        const d = await r.json().catch(() => null);
        if(cancelled || !d) return;
        if(d.authenticated){
          cancelled = true;
          setTelegramLink(null);
          onAuthenticated?.();
          return;
        }
        if(d.status === 'expired' || d.status === 'failed'){
          cancelled = true;
          setTelegramLink(null);
          setTelegramStatus(d.status);
        }
      }catch(e){}
    };
    const timer = setInterval(poll, 2000);
    poll();
    return () => { cancelled = true; clearInterval(timer); };
  }, [telegramLink, onAuthenticated]);

  function switchMode(next){
    if(busy) return;
    setMode(next);
    setError(null);
  }

  return (
    <div className="app-content w-full overflow-auto flex items-center justify-center px-4 py-8">
      <div className="w-full max-w-sm">
        <div className="flex items-center justify-between mb-4">
          <div className="text-2xl font-semibold">RiverKing</div>
          <div className="flex items-center gap-2 text-[11px] font-medium">
            {['ru','en'].map(code => (
              <button
                key={code}
                type="button"
                onClick={() => setLang(code)}
                className={`px-2 py-1 rounded-md transition-colors ${lang===code ? 'bg-white/15 text-white' : 'text-white/60 hover:text-white/80'}`}
                aria-pressed={lang===code}
              >
                {code === 'ru' ? '🇷🇺 RU' : '🇺🇸 EN'}
              </button>
            ))}
          </div>
        </div>
        <div className="glass rounded-2xl p-4">
          <div className="text-lg font-semibold">{tt('browserAuthTitle')}</div>
          <div className="text-xs opacity-70 mt-1 mb-4">{tt('browserAuthIntro')}</div>
          {BROWSER_MODE && (
            <div className="mb-4">
              <button
                type="button"
                onClick={telegramLogin}
                disabled={busy}
                className="w-full py-2.5 rounded-xl bg-[#229ED9] hover:bg-[#1e8fc4] disabled:opacity-60 font-semibold flex items-center justify-center gap-2"
              >
                <svg viewBox="0 0 24 24" className="w-5 h-5" aria-hidden="true" fill="currentColor">
                  <path d="M21.9 4.3 18.9 19c-.2 1-.8 1.2-1.7.8l-4.6-3.4-2.2 2.1c-.24.24-.44.44-.9.44l.32-4.6 8.4-7.6c.36-.32-.08-.5-.56-.18L7.3 12.9l-4.4-1.4c-.96-.3-.98-.96.2-1.4l17-6.6c.8-.3 1.5.2 1.8 1.4z"/>
                </svg>
                {tt('browserAuthTelegram')}
              </button>
              <div className="text-[11px] opacity-65 mt-2 leading-snug">{tt('browserAuthTelegramHint')}</div>
              {telegramLink && (
                <div className="mt-2 space-y-2">
                  <a
                    href={telegramLink.telegramLink}
                    target="_blank"
                    rel="noopener noreferrer"
                    className="block text-center w-full py-2 rounded-xl glass border border-white/10"
                  >{tt('browserAuthOpenTelegram')}</a>
                  <div className="text-xs text-emerald-300 text-center">{tt('browserAuthTelegramPending')}</div>
                </div>
              )}
              {telegramStatus === 'expired' && (
                <div className="text-xs text-rose-300 text-center mt-2">{tt('browserAuthTelegramExpired')}</div>
              )}
              {telegramStatus === 'failed' && (
                <div className="text-xs text-rose-300 text-center mt-2">{tt('oidcConflict')}</div>
              )}
              <div className="flex items-center gap-3 mt-4">
                <div className="h-px flex-1 bg-white/15"></div>
                <div className="text-[11px] opacity-60">{tt('browserAuthOrPassword')}</div>
                <div className="h-px flex-1 bg-white/15"></div>
              </div>
            </div>
          )}
          <div className="flex gap-2 mb-4">
            <button
              type="button"
              onClick={() => switchMode('login')}
              className={`flex-1 py-2 rounded-xl text-sm ${mode==='login' ? 'bg-emerald-600' : 'glass'}`}
            >{tt('browserAuthSignIn')}</button>
            <button
              type="button"
              onClick={() => switchMode('register')}
              className={`flex-1 py-2 rounded-xl text-sm ${mode==='register' ? 'bg-emerald-600' : 'glass'}`}
            >{tt('browserAuthSignUp')}</button>
          </div>
          <form onSubmit={submit} className="space-y-3">
            <label className="block">
              <span className="text-xs opacity-80">{tt('browserAuthLogin')}</span>
              <input
                value={login}
                onChange={e => setLogin(e.target.value)}
                autoComplete="username"
                autoCapitalize="none"
                spellCheck={false}
                maxLength={32}
                className="mt-1 w-full p-2 rounded-lg bg-black/30 border border-white/10"
              />
              <span className="text-[10px] opacity-60">{tt('browserAuthLoginHint')}</span>
            </label>
            <PasswordField
              label={tt('browserAuthPassword')}
              hint={tt('browserAuthPasswordHint')}
              value={password}
              onChange={e => setPassword(e.target.value)}
              autoComplete={mode === 'register' ? 'new-password' : 'current-password'}
              maxLength={128}
              t={tt}
            />
            {mode === 'register' && (
              <PasswordField
                label={tt('browserAuthPasswordConfirm')}
                value={confirm}
                onChange={e => setConfirm(e.target.value)}
                autoComplete="new-password"
                maxLength={128}
                t={tt}
              />
            )}
            {error && (
              <div className="text-xs text-rose-300 bg-rose-900/30 rounded-lg px-3 py-2">{error}</div>
            )}
            <button
              type="submit"
              disabled={busy}
              className="w-full py-2 rounded-xl bg-emerald-600 hover:bg-emerald-500 disabled:opacity-60"
            >
              {busy
                ? tt('browserAuthWorking')
                : (mode === 'register' ? tt('browserAuthSubmitSignUp') : tt('browserAuthSubmitSignIn'))}
            </button>
          </form>
          {oidcConflict ? (
            <div className="text-xs text-rose-300 bg-rose-900/30 rounded-lg px-3 py-2 mt-3">{tt('oidcConflict')}</div>
          ) : (oidcError && (
            <div className="text-xs text-rose-300 bg-rose-900/30 rounded-lg px-3 py-2 mt-3">{tt('oidcError')}</div>
          ))}
        </div>
      </div>
    </div>
  );
}

function AccountMenu({ me, onClose, onRefresh }){
  const capabilities = me?.capabilities || {};
  const linked = !BROWSER_MODE || me?.telegramLinked === true ||
    capabilities.telegramNotifications === true || capabilities.shareCatchToTelegram === true;
  const canLink = capabilities.linkTelegram === true;
  const [link,setLink] = React.useState(null);
  const [status,setStatus] = React.useState(null);
  const [linkError,setLinkError] = React.useState(null);
  const [busy,setBusy] = React.useState(false);

  React.useEffect(() => {
    if(!link?.sessionToken) return undefined;
    let cancelled = false;
    const poll = async () => {
      try{
        const r = await fetch(`/api/auth/telegram/link/status/${encodeURIComponent(link.sessionToken)}`, { credentials: 'include' });
        if(!r.ok || cancelled) return;
        const data = await r.json();
        if(cancelled) return;
        if(data.status === 'completed' || data.status === 'consumed'){
          setStatus('completed');
          setLink(null);
          setBusy(false);
          onRefresh?.();
        }else if(data.status === 'expired'){
          setStatus('expired');
          setLink(null);
          setBusy(false);
        }else if(data.status === 'failed'){
          setStatus('failed');
          setLinkError(data.error || null);
          setLink(null);
          setBusy(false);
        }
      }catch(e){}
    };
    const timer = setInterval(poll, 2000);
    poll();
    return () => { cancelled = true; clearInterval(timer); };
  }, [link, onRefresh]);

  async function startLink(){
    if(busy) return;
    setBusy(true);
    setStatus(null);
    try{
      const r = await fetch('/api/auth/telegram/link/start', { method: 'POST', credentials: 'include' });
      if(!r.ok){
        setStatus('failed');
        setBusy(false);
        return;
      }
      setLink(await r.json());
      setBusy(false);
    }catch(e){
      setStatus('failed');
      setBusy(false);
    }
  }

  const oidcParams = React.useMemo(() => new URLSearchParams(window.location.search), []);
  const oidcNotice = oidcParams.get('oidc') === 'link_ok' ? 'ok'
    : oidcParams.get('oidc_error') === 'telegram_already_bound' ? 'conflict'
    : oidcParams.get('oidc_error') ? 'error' : null;
  const telegramOidcEnabled = Boolean(window.APP_CONFIG?.telegramOidcEnabled);

  async function startOidcLink(){
    if(busy) return;
    setBusy(true);
    setStatus(null);
    try{
      const r = await fetch('/api/browser/auth/telegram/link/start', { method: 'POST', credentials: 'include' });
      const d = await r.json().catch(() => null);
      if(!r.ok || !d?.authorizationUrl){
        setStatus('failed');
        setBusy(false);
        return;
      }
      window.location.href = d.authorizationUrl;
    }catch(e){
      setStatus('failed');
      setBusy(false);
    }
  }

  async function logout(){
    if(busy) return;
    setBusy(true);
    try{
      await BROWSER_CLIENT.logout();
      window.location.reload();
    }catch(e){
      setBusy(false);
    }
  }

  return (
    <div className="fixed inset-0 z-50">
      <div onClick={onClose} className="absolute inset-0 bg-black/60"></div>
      <div className="absolute top-1/2 left-1/2 -translate-x-1/2 -translate-y-1/2 glass p-4 rounded-xl w-[90%] max-w-sm">
        <div className="flex items-center justify-between mb-3">
          <div className="text-lg font-semibold">{t('accountTitle')}</div>
          <button type="button" onClick={onClose} className="px-3 py-1 rounded-xl hover:bg-white/10 leading-none">✕</button>
        </div>
        <div className="text-sm font-medium mb-1">{me?.username || '—'}</div>
        <div className="text-xs opacity-70 mb-4">{linked ? t('accountTelegramLinked') : null}</div>
        {!linked && canLink && (
          <div className="space-y-2 mb-4">
            <div className="text-xs opacity-70">{t('accountLinkTelegramHint')}</div>
            <button
              type="button"
              onClick={startLink}
              disabled={busy}
              className="w-full py-2 rounded-xl bg-emerald-600 hover:bg-emerald-500 disabled:opacity-60"
            >{t('accountLinkTelegram')}</button>
            {link && (
              <a
                href={link.telegramLink}
                target="_blank"
                rel="noopener noreferrer"
                className="block text-center w-full py-2 rounded-xl glass border border-white/10"
              >{t('accountLinkOpenTelegram')}</a>
            )}
            {link && <div className="text-xs opacity-70 text-center">{t('accountLinkPending')}</div>}
            {status === 'completed' && <div className="text-xs text-emerald-300 text-center">{t('accountLinkCompleted')}</div>}
            {status === 'expired' && <div className="text-xs text-rose-300 text-center">{t('accountLinkExpired')}</div>}
            {status === 'failed' && <div className="text-xs text-rose-300 text-center">{t('accountLinkFailed')}</div>}
            {status === 'failed' && linkError === 'telegram_already_bound' && (
              <div className="text-xs text-amber-200/90 text-center leading-snug">{t('accountLinkUseTelegram')}</div>
            )}
            {oidcNotice === 'ok' && <div className="text-xs text-emerald-300 text-center">{t('oidcLinkOk')}</div>}
            {oidcNotice === 'conflict' && <div className="text-xs text-rose-300 text-center">{t('oidcConflict')}</div>}
            {oidcNotice === 'error' && <div className="text-xs text-rose-300 text-center">{t('oidcError')}</div>}
            {telegramOidcEnabled && (
              <button
                type="button"
                onClick={startOidcLink}
                disabled={busy}
                className="w-full py-2 rounded-xl glass border border-white/10 disabled:opacity-60"
              >{t('accountLinkTelegram')} (OIDC)</button>
            )}
          </div>
        )}
        {BROWSER_MODE && (
          <div className="border-t border-white/10 pt-3">
            <div className="text-xs opacity-70 mb-2">{t('accountLogoutHint')}</div>
            <button
              type="button"
              onClick={logout}
              disabled={busy}
              className="w-full py-2 rounded-xl bg-rose-600/80 hover:bg-rose-500 disabled:opacity-60"
            >{t('accountLogout')}</button>
          </div>
        )}
      </div>
    </div>
  );
}

function App(){
  const [me,setMe] = React.useState(null);
  const [loading,setLoading] = React.useState(true);
  const [loadingHint] = React.useState(()=>{
    const hints = [t('hintFastBite'), t('hintWaitRare'), t('hintTapPrize'), t('hintAutoCatch'), t('hintNoCloseRod')];
    return hints[Math.floor(Math.random()*hints.length)];
  });
  const [casting,setCasting] = React.useState(false);
  const castingRef = React.useRef(false);
  const [biting,setBiting] = React.useState(false);
  const bitingRef = React.useRef(false);
  const waitRef = React.useRef(0);
  const biteTimeRef = React.useRef(0);
  const hookTimeoutRef = React.useRef(null);
  const [result,setResult] = React.useState(null);
  const [error,setError] = React.useState(null);
  const [drawerOpen, setDrawerOpen] = React.useState(false);
  const [quickBook,setQuickBook] = React.useState(null);
  const [baitsOpen, setBaitsOpen] = React.useState(false);
  const [rodsOpen, setRodsOpen] = React.useState(false);
  const [tab, setTab] = React.useState('fish');
  const surfaceRef = React.useRef(null);
  React.useLayoutEffect(()=>{ if(surfaceRef.current) surfaceRef.current.scrollTop=0; },[tab]);
  const [authRequired, setAuthRequired] = React.useState(false);
  React.useEffect(()=>{
    window.fishingAudio.activate(Boolean(me && !loading && !authRequired && tab === 'fish'));
    return ()=>window.fishingAudio.activate(false);
  }, [me?.id, me?.locationId, loading, authRequired, tab]);
  const [accountOpen, setAccountOpen] = React.useState(false);
  const [shop,setShop] = React.useState([]);
  const loadedStartupFeedsRef = React.useRef(new Set());
  const firstCastPendingRef = React.useRef(false);
  const durableCastIdRef = React.useRef(null);
  const fishingRequestRef = React.useRef(null);
  const [fishingRecovery,setFishingRecovery] = React.useState(false);
  const resumeScopeRef = React.useRef(null);

  React.useEffect(()=>{
    setFishingRecovery(false);
    return ()=>{
      const request = fishingRequestRef.current;
      fishingRequestRef.current = null;
      request?.abort();
      durableCastIdRef.current = null;
    };
  },[me?.id,authRequired]);
  const deferStartupAlertsRef = React.useRef(null);
  const achievementFlightRef = React.useRef(null);
  const starterPackName = React.useMemo(() => (
    shop.reduce((acc,c)=>acc.concat(c.packs),[]).find(p=>p.id==='bundle_starter')?.name || t('prizePackage')
  ), [shop]);
  const [boardRevision,bumpBoardRevision] = React.useReducer(n=>n+1,0);
  const boardScope = me && !authRequired ? JSON.stringify([me.id,me.language]) : null;
  const [currentBoards,setCurrentBoards] = React.useState(null);
  const currentTournament = currentBoards?.scope===boardScope ? currentBoards?.tournament : null;
  const [upcomingTournaments,setUpcomingTournaments] = React.useState([]);
  const [pastTournaments,setPastTournaments] = React.useState([]);
  const [pastResult,setPastResult] = React.useState(null);
  const [tournamentTab,setTournamentTab] = React.useState('current');
  const [tournamentKind,setTournamentKind] = React.useState('regular');
  const currentEvent = currentBoards?.scope===boardScope ? currentBoards?.event : null;
  const [previousEvent,setPreviousEvent] = React.useState(null);
  const [nickOpen,setNickOpen] = React.useState(false);
  const [prizeList,setPrizeList] = React.useState(null);
  const [prizeRevision,refreshPrizes] = React.useReducer(n=>n+1,0);
  const [claimingPrize,setClaimingPrize] = React.useState(false);
  const [prizeError,setPrizeError] = React.useState(null);
  const [prizeHint,setPrizeHint] = React.useState(null);
  const [catchDetails,setCatchDetails] = React.useState(null);
  const [dailyOpen,setDailyOpen] = React.useState(false);
  const dailyPromptDismissedRef = React.useRef(false);
  const [refOpen,setRefOpen] = React.useState(false);
  const [refInfo,setRefInfo] = React.useState(null);
  const [refRewards,setRefRewards] = React.useState(null);
  const [coinPurchasePack,setCoinPurchasePack] = React.useState(null);
  const [coinPurchaseProcessing,setCoinPurchaseProcessing] = React.useState(false);
  const [coinInsufficientOpen, setCoinInsufficientOpen] = React.useState(false);
  const prevTabRef = React.useRef('fish');
  const tabRef = React.useRef('fish');
  tabRef.current = tab;
  const navigateTo = React.useCallback(nextTab => {
    setPrizeHint(null);
    const prev = tabRef.current;
    if(prev === nextTab) return;
    if(nextTab==='club') prevTabRef.current = prev;
    if(!BROWSER_MODE && prev==='guide') clearGuideSession();
    if(BROWSER_MODE){
      try{
        window.history.pushState(
          { ...(window.history.state || {}), rkRiverKing: true, rkTab: nextTab, rkPrevTab: prev },
          ''
        );
      }catch(e){}
    }
    setTab(nextTab);
  }, []);
  const closeClub = React.useCallback(() => {
    if(BROWSER_MODE){
      try{
        if(window.history.state?.rkTab === 'club' && window.history.state?.rkRiverKing){
          window.history.back();
          return;
        }
      }catch(e){}
    }
    setPrizeHint(null);
    setTab(prevTabRef.current || 'fish');
  }, []);
  React.useEffect(() => {
    if(!BROWSER_MODE) return undefined;
    try{
      window.history.replaceState({ ...(window.history.state || {}), rkRiverKing: true, rkTab: tab }, '');
    }catch(e){}
    const handler = event => {
      const state = event.state;
      const next = state?.rkTab;
      if(MAIN_TAB_IDS.has(next)){
        prevTabRef.current = state?.rkPrevTab || 'fish';
        setPrizeHint(null);
        setTab(next);
      }else{
        setPrizeHint(null);
        setTab('fish');
      }
    };
    window.addEventListener('popstate', handler);
    return () => window.removeEventListener('popstate', handler);
  }, []);
  React.useEffect(() => {
    if(!BROWSER_MODE) return undefined;
    const handler = () => {
      setMe(null);
      setAuthRequired(true);
    };
    window.addEventListener('rk-browser-session-expired', handler);
    return () => window.removeEventListener('rk-browser-session-expired', handler);
  }, []);
  const handleBrowserAuthenticated = React.useCallback(() => {
    window.location.reload();
  }, []);
  const [achievements, setAchievements] = React.useState([]);
  const [achievementsLoading, setAchievementsLoading] = React.useState(false);
  const [achievementsError, setAchievementsError] = React.useState(null);
  const [achievementsClaimable, setAchievementsClaimable] = React.useState(false);
  const achievementsRef = React.useRef([]);
  const [claimingAchievement, setClaimingAchievement] = React.useState(null);
  const [achievementReward, setAchievementReward] = React.useState(null);
  const [questsOpen, setQuestsOpen] = React.useState(false);
  const [quests, setQuests] = React.useState({ daily: [], weekly: [], club: { available: false, message: null, quests: [] } });
  const [questsLoading, setQuestsLoading] = React.useState(false);
  const [questsError, setQuestsError] = React.useState(null);
  const analyticsPrevTabRef = React.useRef(tab);
  const coinLocale = (typeof document!=='undefined' && document.documentElement.lang==='en') ? 'en-US' : 'ru-RU';
  const coinPurchasePriceLabel = coinPurchasePack
    ? Number(coinPurchasePack.coinPrice).toLocaleString(coinLocale)
    : '';
  const prizeSource = {ratings:'rating',club:'club',tournaments:tournamentKind==='special'?'event':'tournament'}[tab];
  const pendingPrizes = prizeList?.scope===boardScope ? prizeList.items : [];
  const buildAnalyticsParams = React.useCallback((params) => (
    Object.fromEntries(
      Object.entries(params).filter(([, value]) => value !== undefined && value !== null && value !== '')
    )
  ), []);
  const trackEvent = React.useCallback((eventName, params = {}) => {
    if (window.Analytics?.track) {
      window.Analytics.track(eventName, params);
    }
  }, []);
  const getTabLabel = React.useCallback((tabId) => {
    switch (tabId) {
      case 'fish':
        return t('fishing');
      case 'tournaments':
        return t('tournaments');
      case 'ratings':
        return t('ratings');
      case 'guide':
        return t('catalog');
      case 'club': return t('clubShort');
      case 'achievements': return t('achievementsTab');
      case 'shop':
        return t('shop');
      default:
        return tabId;
    }
  }, [t]);
  const [autoCast,setAutoCast] = React.useState(()=>{ try{ return localStorage.getItem('autoCast')==='1'; }catch(e){ return false; }});
  const autoCastRef = React.useRef(autoCast);
  const nextAutoCastRef = React.useRef(null);
  nextAutoCastRef.current = ()=>cast(true);
  const autoCastTimeoutRef = React.useRef(null);
  const lureSelectingRef = React.useRef(false);
  const proFishingMode = true;
  const [currentCastSpot,setCurrentCastSpot] = React.useState(null);
  const [castReady,setCastReady] = React.useState(true);
  const castReadyRef = React.useRef(true);
  const castReadyTimeoutRef = React.useRef(null);
  const [tapActive,setTapActive] = React.useState(false);
  const tapActiveRef = React.useRef(false);
  const [tapCount,setTapCount] = React.useState(0);
  const tapCountRef = React.useRef(0);
  const [tapGoal,setTapGoal] = React.useState(TAP_CHALLENGE_GOAL);
  const tapGoalRef = React.useRef(TAP_CHALLENGE_GOAL);
  const tapDurationMsRef = React.useRef(TAP_CHALLENGE_DURATION_MS);
  const [tapTimeLeft,setTapTimeLeft] = React.useState(TAP_CHALLENGE_DURATION_MS/1000);
  const tapDeadlineRef = React.useRef(0);
  const tapReactionRef = React.useRef(0);
  const tapTimerRef = React.useRef(null);
  const tapFinishingRef = React.useRef(false);
  const [hookedFish,setHookedFish] = React.useState(null);
  const [struggleIntensity,setStruggleIntensity] = React.useState(0);
  const catchAnimationIdRef = React.useRef(0);
  const lastCatchAnimationShownRef = React.useRef(null);
  const pendingCatchArtRef = React.useRef(null);
  const catchArtContextRef = React.useRef('');
  catchArtContextRef.current = (window.catchArtContextKey || ((tab, me, authRequired) => tab === 'fish' && me && !authRequired ? `${me.id}:${me.locationId}` : ''))(tab, me, authRequired);
  const claimingPrizeRef = React.useRef(false);
  const claimingRefRewardsRef = React.useRef(false);
  const markCatchAnimationShown = React.useCallback(id => {
    if(id == null) return;
    lastCatchAnimationShownRef.current = id;
  }, []);
  const hasCatchAnimationBeenShown = React.useCallback(id => {
    if(id == null) return false;
    return lastCatchAnimationShownRef.current === id;
  }, []);

  const handleCatchClick = React.useCallback(data => {
    if(!data) return;
    setCatchDetails({...data});
  }, []);

  const clearFishingError = React.useCallback(message => {
    setError(current => (current === message ? null : current));
  }, []);

  const achievementNameByCode = React.useCallback(code => {
    if(!code) return '';
    return achievementsRef.current.find(a => a.code === code)?.name || code;
  }, []);

  const reloadProfile = React.useCallback(async ()=>{
    try{
      const meResp = await fetch(`/api/me`,{credentials:'include'});
      if(meResp.ok){
        setMe(await meResp.json());
      }
    }catch(e){}
  }, []);

  React.useEffect(() => {
    if(!BROWSER_MODE) return;
    const p = new URLSearchParams(window.location.search);
    if(p.get('oidc') === 'link_ok' || p.get('oidc_error') === 'telegram_already_bound' || p.get('oidc_error')){
      setAccountOpen(true);
    }
    if(p.get('oidc') === 'link_ok') reloadProfile();
  }, [reloadProfile]);
  React.useEffect(()=>{
    if(!BROWSER_MODE) return undefined;
    const onVisible = ()=>{
      if(document.hidden) return;
      if(!castingRef.current && !bitingRef.current && !tapActiveRef.current){
        reloadProfile();
      }
    };
    document.addEventListener('visibilitychange', onVisible);
    return ()=>document.removeEventListener('visibilitychange', onVisible);
  }, [reloadProfile]);

  const loadAchievements = React.useCallback(({signal, afterClaim = false} = {})=>{
    const scope = `${me?.id}:${me?.language}`;
    const active = achievementFlightRef.current;
    if(!afterClaim && active?.scope === scope && !active.signal?.aborted) return active.promise;
    const flight = {scope, signal};
    achievementFlightRef.current = flight;
    setAchievementsLoading(true);
    setAchievementsError(null);
    flight.promise = (async ()=>{
      try{
        const r = await fetch('/api/achievements',{credentials:'include', signal});
        if(!r.ok){
          if(r.status===401) throw new Error('unauthorized');
          throw new Error('load_failed');
        }
        const list = await r.json();
        if(signal?.aborted || achievementFlightRef.current !== flight) return;
        achievementsRef.current = list;
        setAchievements(list);
        setAchievementsClaimable(list.some(a=>a.claimable));
      }catch(e){
        if(signal?.aborted || achievementFlightRef.current !== flight) return;
        setAchievementsError(e.message);
        if(e.message==='unauthorized') setError(t('authRequired'));
      }finally{
        if(achievementFlightRef.current === flight){
          achievementFlightRef.current = null;
          setAchievementsLoading(false);
        }
      }
    })();
    return flight.promise;
  }, [me?.id, me?.language, t]);

  const loadQuests = React.useCallback(async ()=>{
    setQuestsLoading(true);
    setQuestsError(null);
    try{
      const r = await fetch(`/api/quests`,{credentials:'include'});
      if(!r.ok){
        if(r.status===401) throw new Error('unauthorized');
        throw new Error('load_failed');
      }
      setQuests(await r.json());
    }catch(e){
      setQuestsError(e.message);
      if(e.message==='unauthorized') setError(t('authRequired'));
    }finally{
      setQuestsLoading(false);
    }
  }, [t]);

  React.useEffect(() => {
    trackEvent('app_open', buildAnalyticsParams({
      tab,
      ref_token: refToken,
      platform: tg?.platform,
      start_param: tg?.initDataUnsafe?.start_param,
    }));
  }, [buildAnalyticsParams, trackEvent]);

  React.useEffect(() => {
    const prevTab = analyticsPrevTabRef.current;
    if (prevTab !== tab && MAIN_TAB_IDS.has(tab)) {
      trackEvent('tab_opened', buildAnalyticsParams({
        tab_id: tab,
        tab_label: getTabLabel(tab),
        previous_tab: prevTab,
      }));
    }
    analyticsPrevTabRef.current = tab;
  }, [tab, buildAnalyticsParams, getTabLabel, trackEvent]);

  React.useEffect(()=>{
    if(tab === 'achievements'){
      loadAchievements();
    }
    if(tab !== 'fish'){
      setResult(null);
      setCatchDetails(null);
    }
  }, [tab, loadAchievements]);

  const claimAchievement = React.useCallback(async code => {
    if(!code) return;
    setClaimingAchievement(code);
    try{
      const r = await fetch(`/api/achievements/${code}/claim`,{method:'POST',credentials:'include'});
      if(!r.ok){
        if(r.status===401) throw new Error('unauthorized');
        throw new Error('claim_failed');
      }
      const data = await r.json();
      const rewards = Array.isArray(data?.rewards) ? data.rewards : [];
      setAchievementReward({ code, rewards, name: achievementNameByCode(code) });
      await loadAchievements({afterClaim:true});
      await reloadProfile();
    }catch(e){
      setError(e.message==='unauthorized' ? t('authRequired') : t('achievementsUnavailable'));
    }finally{
      setClaimingAchievement(null);
    }
  }, [achievementNameByCode, loadAchievements, reloadProfile, t]);

  const openQuests = React.useCallback(() => {
    setQuestsOpen(true);
    loadQuests();
  }, [loadQuests]);

  const achievementRewardLabel = React.useCallback((reward)=>{
    if(!reward) return '';
    if(reward.pack === 'coins'){
      const coins = reward.coins ?? reward.qty ?? 0;
      return t('achievementRewardCoins', coins);
    }
    const pack = (shop.reduce((acc,c)=>acc.concat(c.packs||[]),[]).find(p=>p.id===reward.pack));
    const label = reward.displayName || pack?.name || (reward.pack === 'autofish' ? t('autoFishExtend') : t('prizePackage'));
    return t('achievementRewardPack', { name: label, qty: reward.qty || 1 });
  }, [shop, t]);

  React.useEffect(()=>{
    autoCastRef.current = autoCast;
    if(!me?.autoFish) setAutoCast(false);
    if(!autoCast){
      clearTimeout(autoCastTimeoutRef.current);
      autoCastTimeoutRef.current = null;
    }
  }, [autoCast, me?.autoFish]);
  React.useEffect(()=>{ try{ localStorage.setItem('autoCast', autoCast?'1':'0'); }catch(e){} }, [autoCast]);
  React.useEffect(()=>{
    const active = tab === 'fish';
    try{
      if(active){
        if (typeof window.expandTelegramViewport === 'function') window.expandTelegramViewport();
        else if(typeof tg?.requestFullscreen === 'function' && (typeof tg?.isVersionAtLeast !== 'function' || tg.isVersionAtLeast('8.0'))) tg.requestFullscreen();
        else if(typeof tg?.expand === 'function') tg.expand();
        tg?.expand?.();
        tg?.disableVerticalSwipes?.();
      }else{
        tg?.enableVerticalSwipes?.();
        tg?.expand?.();
      }
    }catch(e){}
    return ()=>{
      try{ tg?.enableVerticalSwipes?.(); }catch(e){}
    };
  }, [tab]);

  React.useEffect(()=>()=>{
    if(castReadyTimeoutRef.current){
      clearTimeout(castReadyTimeoutRef.current);
      castReadyTimeoutRef.current = null;
    }
  }, []);

  function startCastCooldown(){
    castReadyRef.current = false;
    setCastReady(false);
    if(castReadyTimeoutRef.current){
      clearTimeout(castReadyTimeoutRef.current);
    }
    castReadyTimeoutRef.current = setTimeout(()=>{
      castReadyRef.current = true;
      setCastReady(true);
      castReadyTimeoutRef.current = null;
    }, CAST_READY_DELAY_MS);
  }

  React.useEffect(()=>{ tapActiveRef.current = tapActive; }, [tapActive]);
  React.useEffect(()=>{ tapCountRef.current = tapCount; }, [tapCount]);
  React.useEffect(()=>{
    if(!tapActive) return;
    tapActiveRef.current = true;
    const tick = ()=>{
      if(!tapActiveRef.current) return;
      const remaining = tapDeadlineRef.current - Date.now();
      const clamped = Math.max(0, remaining);
      setTapTimeLeft(clamped / 1000);
      if(clamped <= 0){
        finishTap(tapCountRef.current >= tapGoalRef.current);
        return;
      }
      tapTimerRef.current = requestAnimationFrame(tick);
    };
    tapTimerRef.current = requestAnimationFrame(tick);
    return ()=>{
      if(tapTimerRef.current){
        cancelAnimationFrame(tapTimerRef.current);
        tapTimerRef.current = null;
      }
    };
  }, [tapActive]);

  React.useEffect(()=>{
    if(me?.needsNickname){
      setNickOpen(true);
    }
  },[me?.needsNickname]);

  React.useEffect(()=>{
    if(loading) return;
    if(!me?.dailyAvailable){
      dailyPromptDismissedRef.current = false;
      if(dailyOpen){
        setDailyOpen(false);
      }
    }
  }, [loading, me?.dailyAvailable, dailyOpen]);

  React.useEffect(()=>{
    if(tournamentTab!=='past') setPastResult(null);
  },[tournamentTab]);

  React.useEffect(()=>{
    try{ tg?.ready(); tg?.expand(); tg?.MainButton?.hide?.(); tg?.enableClosingConfirmation?.(); }catch(e){}
    let cancelled = false;
    const controller = new AbortController();
    (async()=>{
      setLoading(true);
      try{
        let profile = null;
        if(BROWSER_MODE){
          const restored = await BROWSER_CLIENT.restore();
          if(!restored?.authenticated && !APP_DEV_MODE) throw new Error('unauthorized');
          profile = restored?.profile;
        } else {
          const initData = tg?.initData || tgParam;
          if(!initData && !APP_DEV_MODE) throw new Error('unauthorized');
          if(initData){
            const ref = refToken ? `&ref=${encodeURIComponent(refToken)}` : '';
            const auth = await fetch(`/api/auth/telegram?profile=1${ref}`, {
              method:'POST', headers:{'Telegram-Init-Data':initData},
              credentials:'include', signal:controller.signal
            });
            if(!auth.ok) throw new Error(auth.status===401 ? 'unauthorized' : 'load_failed');
            const data = await auth.json().catch(()=>null);
            if(data?.id != null && Array.isArray(data.lures)) profile = data;
          }
        }
        if(!profile){
          // Older servers still return only the session summary (or empty 200 in Telegram).
          const r = await fetch('/api/me',{credentials:'include', signal:controller.signal});
          if(!r.ok) throw new Error(r.status===401 ? 'unauthorized' : 'load_failed');
          profile = await r.json();
        }
        if(cancelled) return;
        t = makeT(profile.language);
        window.t = t;
        document.documentElement.lang = profile.language;
        try{ localStorage.setItem('lang', profile.language); }catch(e){}
        if(!BROWSER_MODE && !profile.activeFishingCastId && readGuideSession(profile)) setTab('guide');
        setMe(profile);
        try{ window.assetAuthReady?.(); }catch(e){}
      }catch(e){
        if(cancelled) return;
        if(e.message==='unauthorized'){
          if(BROWSER_MODE) setAuthRequired(true);
          else setError(t('authRequired'));
        } else {
          setError(t('loadProfileFailed'));
        }
        setMe(null);
      }finally{
        if(!cancelled) setLoading(false);
      }
    })();
    return ()=>{ cancelled = true; controller.abort(); };
  },[]);

  // A submitted finish takes precedence over discarding an unfinished cast.
  React.useEffect(()=>{
    const owner = me?.id;
    if(owner==null || authRequired || resumeScopeRef.current===owner) return;
    resumeScopeRef.current = owner;
    const interruptedCastId = me.activeFishingCastId;
    let pending = DURABLE_FISHING ? readPendingFinish(owner) : null;
    if(!pending && !interruptedCastId) return ()=>{ resumeScopeRef.current=null; };
    const controller = new AbortController();
    const {signal} = controller;
    firstCastPendingRef.current = true;
    const show = result => {
      if(signal.aborted || !result || typeof result.caught!=='boolean') return;
      if(result.caught && result.catch?.id!=null){
        setResult({...result.catch,coins:result.coins??0,todayCoins:result.todayCoins,
          totalCoins:result.totalCoins,animationId:++catchAnimationIdRef.current});
      }else if(!result.caught){
        setError(t(result.outcome==='NO_BITE'?'noBite':result.outcome==='CANCELLED'?'castReturned':'fishEscaped'));
      }
      reloadProfile();
    };
    (async()=>{
      let failures = 0;
      try{
        while(!signal.aborted && (pending || interruptedCastId)){
          const attempt = new AbortController();
          const abort = ()=>attempt.abort();
          const cancel = setTimeout(abort,15000);
          signal.addEventListener('abort',abort,{once:true});
          let observed;
          try{
            const path = '/api/fishing/v2/'+encodeURIComponent(pending?.castId ?? interruptedCastId);
            const options = {credentials:'include',cache:'no-store',signal:attempt.signal};
            if(pending || me.capabilities?.serverBites){
              const r = await fetch(path,options);
              if(r.ok) observed=await r.json();
              else if(r.status===404){
                if(!pending){ reloadProfile(); return; }
                forgetPendingFinish(owner,pending.castId);
                pending=null;
                continue;
              }else if(r.status===401 || r.status===403) return;
            }else{
              const r = await fetch(path+'/abandon',{...options,method:'POST'});
              if(r.status===401 || r.status===403) return;
              if(r.ok){
                const profileResponse = await fetch('/api/me',options);
                if(profileResponse.ok){
                  const profile = await profileResponse.json();
                  if(!signal.aborted) setMe(profile);
                  return;
                }
              }
            }
          }catch(e){}finally{
            clearTimeout(cancel);
            signal.removeEventListener('abort',abort);
          }
          if(signal.aborted) return;
          if(!pending && observed?.castId===interruptedCastId){
            if(observed.phase==='finalized') show(observed.result);
            else if((observed.phase==='waiting' && observed.plan) || (observed.phase==='hooked' && observed.hook)){
              durableCastIdRef.current=interruptedCastId;
              castingRef.current=true;
              setCasting(true);
              setFishingRecovery(false);
              setCurrentCastSpot({...randomProFishingCastSpot(),lureId:me.currentLureId});
              if(observed.phase==='waiting') await waitForCast(observed.plan,signal);
              else startTapChallenge(0,observed.hook.challenge,observed.hook.hookedFish);
            }else reloadProfile();
            return;
          }
          if(observed && observed.castId===pending?.castId){
            if(observed.phase==='finalized' && observed.result){
              forgetPendingFinish(owner,pending.castId);
              show(observed.result);
              return;
            }
            if(observed.phase==='hooked'){
              durableCastIdRef.current=pending.castId;
              const {r,data} = await sendFishingAction('/api/cast',pending.command);
              if(r.ok) show(data);
              return;
            }
            if(['waiting','expired','escaped'].includes(observed.phase)){
              forgetPendingFinish(owner,pending.castId);
              if(observed.phase==='escaped') show({caught:false});
              pending=null;
              continue;
            }
          }
          failures++;
          if(failures>=2) setFishingRecovery(true);
          await waitFishingRetry(failures===1?350:failures===2?950:15000,signal);
        }
      }catch(e){}finally{
        if(!signal.aborted){
          firstCastPendingRef.current=false;
          setFishingRecovery(false);
        }
      }
    })();
    return ()=>{
      controller.abort();
      firstCastPendingRef.current=false;
      resumeScopeRef.current=null;
    };
  },[me?.id,authRequired]);

  // Events and the shop don't belong to the fishing startup path. Load each
  // section on demand, even if another section's request fails or is cancelled.
  React.useEffect(()=>{
    if(!me || authRequired || !['shop','club','tournaments'].includes(tab)) return;
    const controller = new AbortController();
    const request = async (path, key, assign, empty)=>{
      const scope = `${me.id}:${me.language}:${key}`;
      if(loadedStartupFeedsRef.current.has(scope)) return;
      try{
        const r = await fetch(path,{credentials:'include', signal:controller.signal});
        if(!r.ok) return;
        const data = r.status===204 ? empty : await r.json();
        if(controller.signal.aborted) return;
        assign(data);
        loadedStartupFeedsRef.current.add(scope);
      }catch(e){}
    };
    request('/api/shop','shop',setShop,[]);
    if(tab==='tournaments'){
      request('/api/tournaments/upcoming','upcoming',setUpcomingTournaments,[]);
      request('/api/tournaments/past','past',setPastTournaments,[]);
      request('/api/events/previous','previous',setPreviousEvent,null);
    }
    return ()=>controller.abort();
  },[tab, me?.id, me?.language, authRequired]);

  // A confirmed catch changes live standings, not the history. Don't download
  // either board on the fishing screen; revalidate it when the player opens it.
  React.useEffect(()=>{
    if(tab!=='tournaments' || !boardScope) return;
    const controller = new AbortController();
    const {signal} = controller;
    const read = async (path, field)=>{
      try{
        const r = await fetch(path,{credentials:'include',signal,cache:'no-cache'});
        if(!r.ok) return;
        const value = r.status===204 ? null : await r.json();
        if(signal.aborted) return;
        setCurrentBoards(prev=>({
          ...(prev?.scope===boardScope ? prev : {scope:boardScope}),
          [field]:value
        }));
      }catch(e){}
    };
    read('/api/tournament/current','tournament');
    read('/api/events/current','event');
    return ()=>controller.abort();
  },[tab,boardScope,boardRevision]);

  React.useEffect(()=>{
    if(!prizeSource || !boardScope) return;
    const controller = new AbortController();
    fetch('/api/prizes',{credentials:'include',signal:controller.signal})
      .then(r=>r.ok ? r.json() : null)
      .then(items=>{
        if(Array.isArray(items) && !controller.signal.aborted) setPrizeList({scope:boardScope,items});
      }).catch(()=>{});
    return ()=>controller.abort();
  },[prizeSource,boardScope,prizeRevision]);

  // Keep automatic reward / achievement notices, but yield to a user's cast.
  React.useEffect(()=>{
    if(!me || authRequired) return;
    let timer, controller, disposed = false, finished = false;
    const busy = ()=>firstCastPendingRef.current || castingRef.current;
    const delay = ms => { clearTimeout(timer); timer=setTimeout(poll,ms); };
    const poll = async ()=>{
      if(disposed || finished) return;
      if(busy() || document.hidden){ delay(1200); return; }
      controller = new AbortController();
      const {signal} = controller;
      const read = async path =>{
        try{
          const r = await fetch(path,{credentials:'include',signal,priority:'low'});
          return r.ok ? await r.json() : null;
        }catch(e){ return null; }
      };
      const [prizes,rewards] = await Promise.all([
        read('/api/prizes'), read('/api/referrals/rewards'), loadAchievements({signal})
      ]);
      const refs = !signal.aborted && rewards?.length ? await read('/api/referrals') : null;
      if(disposed || signal.aborted) return;
      if(busy()){ delay(1200); return; }
      if(Array.isArray(prizes)) setPrizeList(prev=>prev?.scope===boardScope ? prev : {scope:boardScope,items:prizes});
      if(refs) setRefInfo(refs);
      if(rewards?.length) setRefRewards(rewards);
      finished = true;
    };
    const yieldToCast = ()=>{
      if(disposed || finished) return;
      controller?.abort();
      delay(1200);
    };
    deferStartupAlertsRef.current = yieldToCast;
    delay(7000);
    return ()=>{
      disposed = true;
      clearTimeout(timer);
      controller?.abort();
      if(deferStartupAlertsRef.current===yieldToCast) deferStartupAlertsRef.current = null;
    };
  },[boardScope, loadAchievements]);


  function cancelPendingCatchArt(){
    if(pendingCatchArtRef.current !== null){
      clearTimeout(pendingCatchArtRef.current);
      pendingCatchArtRef.current = null;
    }
  }

  React.useEffect(()=>{
    if(tab !== 'fish') cancelPendingCatchArt();
    return cancelPendingCatchArt;
  }, [tab, me?.locationId, me?.id, authRequired, me?.currentLureId]);

  function scheduleCatchArt(fish, castContext){
    cancelPendingCatchArt();
    const asset = fish && window.FISH_IMG?.[fish];
    if(!asset || !preloadAsset) return;
    pendingCatchArtRef.current = setTimeout(()=>{
      pendingCatchArtRef.current = null;
      const connection = navigator.connection;
      if(!castContext || catchArtContextRef.current !== castContext || document.hidden || connection?.saveData || (connection?.downlink > 0 && connection.downlink < 1.5)
          || (connection?.effectiveType && connection.effectiveType !== '4g')) return;
      // At most one speculative image per cast, after the cast itself is acknowledged.
      preloadAsset(asset, {priority: 'low'});
    }, 900);
  }

  async function claimPrize(prize){
    if(claimingPrizeRef.current) return;
    claimingPrizeRef.current = true;
    setClaimingPrize(true);
    setPrizeError(null);
    const source = prize.source || 'tournament';
    try{
      const r = await fetch(`/api/prizes/${prize.id}/claim?source=${source}`,{method:'POST',credentials:'include'});
      if(!r.ok) throw new Error('claim_failed');
      setPrizeList(prev=>prev?.scope===boardScope ? {...prev,items:prev.items.filter(
        p=>p.id!==prize.id || (p.source || 'tournament')!==source
      )} : prev);
    }catch(e){
      setPrizeError({scope:boardScope,source});
    }finally{
      refreshPrizes();
      reloadProfile();
      claimingPrizeRef.current = false;
      setClaimingPrize(false);
    }
  }

  async function claimRefRewards(){
    if(!refRewards || claimingRefRewardsRef.current) return;
    const pendingRewards = refRewards;
    setRefRewards(null);
    claimingRefRewardsRef.current = true;
    try{
      await fetch(`/api/referrals/rewards/claim`,{method:'POST',credentials:'include'});
      const r = await fetch(`/api/me`,{credentials:'include'});
      if(r.ok) setMe(await r.json());
      await loadReferrals();
    }catch(e){
      console.warn('referral reward claim failed', e);
      setRefRewards(pendingRewards);
    }finally{
      claimingRefRewardsRef.current = false;
    }
  }

  async function openPast(id){
    setPastResult(null);
    try{
      const r = await fetch(`/api/tournament/${id}`,{credentials:'include'});
      if(r.status===200){
        setPastResult(await r.json());
      }
    }catch(e){}
  }

  async function claimDaily(){
    setError(null);
    try{
      const r = await fetch(`/api/daily`,{method:'POST',credentials:'include'});
      if(r.status===409){
        setMe(p=> (p ? {
          ...p,
          dailyAvailable:false,
        } : p));
        dailyPromptDismissedRef.current = true;
        setDailyOpen(false);
        setError(t('dailyTaken'));
        return;
      }
      if(!r.ok){
        if(r.status===401) throw new Error('unauthorized');
        throw 0;
      }
      const d = await r.json();
      setMe(p=> (p ? {
        ...p,
        lures: d.lures,
        currentLureId:d.currentLureId,
        dailyAvailable:false,
        dailyStreak:d.dailyStreak
      } : p));
      dailyPromptDismissedRef.current = true;
      setDailyOpen(false);
    }catch(e){
      setError(e.message==='unauthorized'
        ? t('authRequired')
        : t('dailyTaken'));
    }
  }

  function openDaily(){
    dailyPromptDismissedRef.current = false;
    setDailyOpen(true);
  }

  const closeDailyModal = React.useCallback(()=>{
    dailyPromptDismissedRef.current = true;
    setDailyOpen(false);
  }, []);

  async function loadReferrals(){
    try{
      const r = await fetch(`/api/referrals`,{credentials:'include'});
      if(r.ok) setRefInfo(await r.json());
    }catch(e){}
  }

  async function generateRefLink(){
    try{
      const r = await fetch(`/api/referrals`,{method:'POST',credentials:'include'});
      if(r.ok){
        const d = await r.json();
        setRefInfo(p=>({invited:p?.invited || [], token:d.token, link:d.link}));
      }
    }catch(e){}
  }

  async function copyRefLink(){
    if(!refInfo) return;
    try{ await navigator.clipboard.writeText(refInfo.link); }catch(e){}
  }

  async function refreshAfterPurchase(){
    try{
      const meResp = await fetch(`/api/me`,{credentials:'include'});
      if(meResp.ok){
        setMe(await meResp.json());
      }
    }catch(err){}
    try{
      const shopResp = await fetch(`/api/shop`,{credentials:'include'});
      if(shopResp.ok){
        setShop(await shopResp.json());
      }
    }catch(err){}
  }

  async function buyPack(id){
    setError(null);
    if(BROWSER_MODE){
      setError(t('browserCoinsOnly'));
      return;
    }
    try{
      const initData = tg?.initData || tgParam;
      const r = await fetch('/api/create-invoice',{
        method:'POST',
        headers:{'Content-Type':'application/json'},
        body: JSON.stringify({productId:id, initData})
      });
      if(!r.ok){
        if(r.status===401) throw new Error('unauthorized');
        let data = null;
        try{ data = await r.json(); }catch(err){}
        if(data?.error==='rod_unlocked'){
          setError(t('rodAlreadyUnlocked'));
          return;
        }
        throw 0;
      }
      const {invoice_url} = await r.json();
      tg?.openInvoice(invoice_url, async (status)=>{
        if(status==='paid'){
          await refreshAfterPurchase();
        }
      });
    }catch(e){
      setError(e.message==='unauthorized'
        ? t('authRequired')
        : t('purchaseFailed'));
    }
  }

  async function buyPackWithCoins(id){
    setError(null);
    try{
      const r = await fetch(`/api/shop/${id}/coins`,{method:'POST',credentials:'include'});
      if(!r.ok){
        if(r.status===401) throw new Error('unauthorized');
        let data = null;
        try{ data = await r.json(); }catch(err){}
        if(data?.error==='not_enough_coins') throw new Error('not_enough_coins');
        if(data?.error==='coin_purchase_unavailable') throw new Error('coin_unavailable');
        throw new Error('purchase_failed');
      }
      try{
        const meResp = await fetch(`/api/me`,{credentials:'include'});
        if(meResp.ok){
          setMe(await meResp.json());
        }
      }catch(err){}
      try{
        const shopResp = await fetch(`/api/shop`,{credentials:'include'});
        if(shopResp.ok){
          setShop(await shopResp.json());
        }
      }catch(err){}
      return true;
    }catch(e){
      if(e.message==='unauthorized'){
        setError(t('authRequired'));
      }else if(e.message==='not_enough_coins'){
        setCoinPurchasePack(null);
        setCoinInsufficientOpen(true);
      }else{
        setError(t('purchaseFailed'));
      }
      return false;
    }
  }

  function requestCoinPurchase(id){
    if(!Array.isArray(shop) || shop.length===0) return;
    let pack = null;
    for(const category of shop){
      if(!category?.packs) continue;
      const found = category.packs.find(p=>p.id===id);
      if(found){
        pack = found;
        break;
      }
    }
    if(pack && typeof pack.coinPrice === 'number'){
      const currentCoins = typeof me?.coins === 'number' ? me.coins : null;
      if(currentCoins != null && currentCoins < Number(pack.coinPrice)){
        setCoinPurchaseProcessing(false);
        setCoinPurchasePack(null);
        setCoinInsufficientOpen(true);
        return;
      }
      setCoinPurchaseProcessing(false);
      setCoinPurchasePack(pack);
    }
  }

  function closeCoinPurchaseModal(){
    if(coinPurchaseProcessing) return;
    setCoinPurchasePack(null);
  }

  function closeInsufficientCoinsModal(){
    setCoinInsufficientOpen(false);
  }

  async function confirmCoinPurchase(){
    if(!coinPurchasePack || coinPurchaseProcessing) return;
    setCoinPurchaseProcessing(true);
    try{
      const success = await buyPackWithCoins(coinPurchasePack.id);
      if(success){
        setCoinPurchasePack(null);
      }
    }finally{
      setCoinPurchaseProcessing(false);
    }
  }

  async function selectLocation(id){
    if(me.activeFishingCastId) return;
    setError(null);
    try{
      const r = await fetch(`/api/location/`+id,{method:'POST',credentials:'include'});
      if(!r.ok){
        if(r.status===401) throw new Error('unauthorized');
        throw r.status;
      }
      setMe(p=>({...p,locationId:id}));
    }catch(e){
      setError(e.message==='unauthorized'
        ? t('authRequired')
        : e===403? t('locationLocked') : t('changeLocationFailed'));
    }
  }

  async function saveNickname(nick){
    nick = (nick||'').replace(/[\u200E\u200F\u202A-\u202E\u2066-\u2069]/g,'').slice(0,30);
    if(!nick || nick===me?.username){
      setNickOpen(false);
      return;
    }
    try{
      const r = await fetch('/api/nickname',{method:'POST',credentials:'include',headers:{'Content-Type':'application/json'},body:JSON.stringify({nickname:nick})});
      if(r.ok){
        const body = await r.json().catch(()=>null);
        const sanitized = body?.nickname || nick;
        setMe(p=>({...p, username:sanitized, needsNickname:false}));
      }
    }catch(e){}
    finally{
      setNickOpen(false);
    }
  }

  async function toggleLanguage(){
    const newLang = me.language==='ru' ? 'en' : 'ru';
    try{
      await fetch('/api/language',{method:'POST',credentials:'include',headers:{'Content-Type':'application/json'},body:JSON.stringify({language:newLang})});
      const r = await fetch(`/api/me`,{credentials:'include'});
      if(r.ok){
        const m = await r.json();
        t = makeT(m.language);
        window.t = t;
        document.documentElement.lang = m.language;
        try{ localStorage.setItem('lang', m.language); }catch(e){}
        setMe(m);
      }
    }catch(e){}
  }

  function resetHookChallenge(){
    tapGoalRef.current = TAP_CHALLENGE_GOAL;
    tapDurationMsRef.current = TAP_CHALLENGE_DURATION_MS;
    setTapGoal(TAP_CHALLENGE_GOAL);
    setTapTimeLeft(TAP_CHALLENGE_DURATION_MS/1000);
    setHookedFish(null);
    setStruggleIntensity(0);
  }

  function resetTapState(clearHook = true){
    tapActiveRef.current = false;
    setTapActive(false);
    tapFinishingRef.current = false;
    tapReactionRef.current = 0;
    tapDeadlineRef.current = 0;
    tapCountRef.current = 0;
    setTapCount(0);
    if(tapTimerRef.current){
      cancelAnimationFrame(tapTimerRef.current);
      tapTimerRef.current = null;
    }
    if(clearHook){
      resetHookChallenge();
    }else{
      setTapTimeLeft(tapDurationMsRef.current/1000);
    }
  }

  function waitFishingRetry(ms, signal){
    return new Promise(resolve=>{
      let timer;
      const wake = ()=>{
        clearTimeout(timer);
        window.removeEventListener('online',wake);
        signal.removeEventListener('abort',wake);
        resolve();
      };
      if(signal.aborted) return wake();
      window.addEventListener('online',wake,{once:true});
      signal.addEventListener('abort',wake,{once:true});
      timer=setTimeout(wake,ms);
    });
  }

  // Legacy writes are never replayed. An opt-in write may be replayed only
  // with the original cast ID (or start operation ID) and identical body.
  async function sendFishingAction(path, body){
    const request = new AbortController();
    fishingRequestRef.current = request;
    const starting = path.startsWith('/api/start-cast');
    const finishing = path === '/api/cast';
    let target = path;
    let command = body;
    const stable = DURABLE_FISHING && (starting || durableCastIdRef.current);
    if(stable){
      if(starting){
        target = '/api/fishing/v2/start';
        command = {operationId:crypto.randomUUID(),issuedAtMs:Date.now(),artHint:true};
      }else{
        const id = encodeURIComponent(durableCastIdRef.current);
        target = '/api/fishing/v2/'+id+(finishing?'/finish':'/hook');
      }
    }
    const encoded = command===undefined ? null : JSON.stringify(command);
    const finishId = stable && finishing ? durableCastIdRef.current : null;
    if(finishId && me?.id!=null) rememberPendingFinish(me.id,finishId,command);
    let retries = 0;
    try{
      while(!request.signal.aborted){
        if(stable && navigator.onLine===false){
          setFishingRecovery(true);
          await waitFishingRetry(15000,request.signal);
          continue;
        }
        const attempt = new AbortController();
        const abort = ()=>attempt.abort();
        request.signal.addEventListener('abort',abort,{once:true});
        let reply;
        const timeout = setTimeout(abort, 15000);
        try{
          const r = await fetch(target,{
            method:'POST', credentials:'include', signal:attempt.signal,
            ...(encoded===null ? {} : {
              headers:{'Content-Type':'application/json'},body:encoded
            })
          });
          if(r.status>=500) throw new Error('unavailable');
          const data = r.ok ? await r.json() : await r.json().catch(()=>null);
          if(r.ok && (!data || typeof data!=='object')) throw new Error('unavailable');
          if(stable && r.ok && (
            starting ? typeof data.castId!=='string' || !data.result || !('currentLureId' in data.result)
              : typeof (finishing?data.caught:data.success)!=='boolean'
          )) throw new Error('unavailable');
          reply = {r,data};
        }catch(e){}finally{
          clearTimeout(timeout);
          request.signal.removeEventListener('abort',abort);
        }
        if(request.signal.aborted) break;
        if(reply){
          const {r,data} = reply;
          if(stable && r.ok && starting){
            durableCastIdRef.current = data.castId;
            return {r,data:data.result};
          }
          if(finishId && (r.ok || [400,404,409].includes(r.status))) forgetPendingFinish(me?.id,finishId);
          if(stable && (finishing || (!starting && r.ok && data.success===false))){
            const castId = durableCastIdRef.current;
            durableCastIdRef.current = null;
            if(r.ok) setMe(profile=>profile?.activeFishingCastId===castId ? {...profile,activeFishingCastId:null} : profile);
          }
          if(stable && !r.ok && (r.status===404 || r.status===409)){
            reloadProfile();
            throw new Error('fishing_cancelled');
          }
          return reply;
        }
        if(!stable) throw new Error('fishing_unconfirmed');
        retries++;
        if(retries>=2) setFishingRecovery(true);
        const backoff = retries===1?350:retries===2?950:15000;
        await waitFishingRetry(backoff,request.signal);
      }
      throw new Error('fishing_cancelled');
    }finally{
      if(fishingRequestRef.current===request){
        fishingRequestRef.current = null;
        setFishingRecovery(false);
      }
    }
  }

  async function finalizeCatch(reaction, success){
    let caught = false;
    let autoFishActive = me.autoFish;
    try{
      const {r,data:d} = await sendFishingAction('/api/cast',{wait:waitRef.current,reaction,success});
      if(!r.ok){
        if(r.status===401) throw new Error('unauthorized');
        throw 0;
      }
      if(typeof d.caught!=='boolean') throw new Error('fishing_unconfirmed');
      caught = d.caught;
      window.fishingAudio.result(caught, d.outcome);
      autoFishActive = d.autoFish;
      setMe(p=>({...p,autoFish:d.autoFish}));
      if(!d.autoFish) setAutoCast(false);
      if(d.caught){
        const c = d.catch;
        const isNewFish = !(me.caughtFishIds||[]).includes(c.fishId);
        const newTotal = (me.totalWeight||0)+c.weight;
        const newLocs = me.locations.filter(l=>!l.isEvent && !l.unlocked && newTotal>=l.unlockKg).map(l=>l.name);
        const newRods = Array.isArray(d.unlockedRods) ? d.unlockedRods : [];
        const achievementUnlocks = Array.isArray(d.achievements)
          ? d.achievements.map(a => ({
              ...a,
              name: achievementNameByCode(a.code),
              levelLabel: typeof window.achievementLevelLabel === 'function'
                ? window.achievementLevelLabel(a.newLevelIndex, me.language)
                : a.newLevelIndex,
            }))
          : [];
        const questUpdates = Array.isArray(d.questUpdates) ? d.questUpdates : [];
        const questProgressChanged = d.questProgressChanged === true || questUpdates.length > 0;
        const animationId = ++catchAnimationIdRef.current;
        setResult({
          ...c,
          coins: typeof d.coins === 'number' ? d.coins : 0,
          todayCoins: typeof d.todayCoins === 'number' ? d.todayCoins : undefined,
          totalCoins: typeof d.totalCoins === 'number' ? d.totalCoins : undefined,
          newFish:isNewFish,newLocations:newLocs,newRods,animationId,achievements: achievementUnlocks,questUpdates
        });
            setMe(p=>{
              const tot = (p.totalWeight||0)+c.weight;
              const totalCoins = typeof d.totalCoins === 'number' ? d.totalCoins : p.coins;
              const todayCoins = typeof d.todayCoins === 'number' ? d.todayCoins : p.todayCoins;
              return {
                ...p,
                totalWeight:tot,
                todayWeight:(p.todayWeight||0)+c.weight,
                coins: totalCoins,
                todayCoins: todayCoins,
                locations:p.locations.map(l=> l.isEvent ? l : (l.unlocked || tot>=l.unlockKg ? {...l,unlocked:true} : l)),
                rods:(p.rods||[]).map(r=> r.unlocked || tot>=r.unlockKg ? {...r,unlocked:true} : r),
                recent:[{id:c.id,fish:c.fish,weight:c.weight,location:c.location,rarity:c.rarity,at:new Date().toISOString()},...(p.recent||[])].slice(0,5),
                caughtFishIds: isNewFish ? [...(p.caughtFishIds||[]), c.fishId] : p.caughtFishIds
              };
            });
        if(achievementUnlocks.length>0){
          loadAchievements();
        }
        if(questProgressChanged){
          loadQuests();
        }
        bumpBoardRevision();
      } else {
        setError(t('fishEscaped'));
      }
    }catch(e){
      if(e.message==='unauthorized'){
        setError(t('authRequired'));
      } else if(e.message==='fishing_unconfirmed'){
        reloadProfile();
      } else if(e.message!=='fishing_cancelled'){
        setError(t('castOften'));
      }
    }finally{
      castingRef.current = false;
      setCasting(false);
      setCurrentCastSpot(null);
      startCastCooldown();
      resetTapState();
      if(caught && autoCastRef.current && autoFishActive){
        autoCastTimeoutRef.current = setTimeout(()=>nextAutoCastRef.current(), CAST_READY_DELAY_MS);
      }
    }
  }

  function startTapChallenge(reaction, challenge, fish){
    const goal = Math.max(1, Math.round(Number(challenge?.tapGoal) || TAP_CHALLENGE_GOAL));
    const duration = Math.max(1000, Math.round(Number(challenge?.durationMs) || TAP_CHALLENGE_DURATION_MS));
    const intensity = Math.max(0, Math.min(1, Number(challenge?.struggleIntensity) || 0));
    tapGoalRef.current = goal;
    tapDurationMsRef.current = duration;
    tapFinishingRef.current = false;
    tapReactionRef.current = reaction;
    tapDeadlineRef.current = Date.now() + duration;
    tapCountRef.current = 0;
    if(tapTimerRef.current){
      cancelAnimationFrame(tapTimerRef.current);
      tapTimerRef.current = null;
    }
    tapActiveRef.current = true;
    setHookedFish(fish || null);
    setStruggleIntensity(intensity);
    setTapGoal(goal);
    setTapCount(0);
    setTapTimeLeft(duration/1000);
    setTapActive(true);
  }

  function finishTap(success){
    if(tapFinishingRef.current) return;
    tapFinishingRef.current = true;
    tapActiveRef.current = false;
    if(tapTimerRef.current){
      cancelAnimationFrame(tapTimerRef.current);
      tapTimerRef.current = null;
    }
    setTapActive(false);
    finalizeCatch(tapReactionRef.current, success);
  }

  function handleTap(){
    if(!tapActiveRef.current) return;
    window.fishingAudio.play('reel');
    const next = tapCountRef.current + 1;
    tapCountRef.current = next;
    setTapCount(next);
    if(next >= tapGoalRef.current){
      finishTap(true);
    }
  }

  function stopAutoCast(){
    autoCastRef.current = false;
    clearTimeout(autoCastTimeoutRef.current);
    autoCastTimeoutRef.current = null;
    setAutoCast(false);
  }

  async function cast(auto=false, visualSpot=null){
    if(auto ? !autoCastRef.current : !castReadyRef.current) return;
    if(castingRef.current || firstCastPendingRef.current || lureSelectingRef.current || !me || me.activeFishingCastId) return;
    const curId = me.currentLureId;
    const curLure = me.lures.find(l=>l.id===curId);
    if(!curLure || curLure.qty<=0){ setError(t('noBaits')); return; }
    const nextCastSpot = visualSpot || randomProFishingCastSpot();
    setError(null);
    resetTapState();
    setDrawerOpen(false);
    setBaitsOpen(false);
    setRodsOpen(false);
    const castContext = catchArtContextRef.current;
    let fishArtHint,plan;
    firstCastPendingRef.current = true;
    deferStartupAlertsRef.current?.();
    try{
      const {r,data} = await sendFishingAction('/api/start-cast?artHint=1');
      if(!r.ok){
        if(r.status===401) throw new Error('unauthorized');
        throw new Error(data?.error||'failed');
      }
      if(!('currentLureId' in data)) throw new Error('fishing_unconfirmed');
      const {currentLureId, catchArtHint} = data;
      plan=data;
      if(data.lureChanged || currentLureId!==curId) stopAutoCast();
      fishArtHint = catchArtHint;
      setMe(p=>({
        ...p,
        currentLureId,
        lures:p.lures.map(l=> l.id===curId ? {...l,qty:Math.max(0,l.qty-1)} : l)
      }));
    }catch(e){
      if(e.message==='fishing_unconfirmed'){ reloadProfile(); return; }
      if(e.message==='fishing_cancelled') return;
      setError(e.message==='unauthorized'
        ? t('authRequired')
        : e.message==='failed'? t('castFailed')
        : e.message==='casting'? t('alreadyCasting')
        : e.message==='No suitable fish'? t('noSuitableFish')
        : (e.message||t('wrongLure')));
      return;
    }finally{
      firstCastPendingRef.current = false;
    }
    castingRef.current = true;
    setCurrentCastSpot({...nextCastSpot,lureId:curId});
    setCasting(true);
    setResult(null);
    if(castContext) scheduleCatchArt(fishArtHint, castContext);
    await waitForCast(plan);
  }

  async function waitForCast(plan,signal){
    const id = durableCastIdRef.current;
    const wait = plan.waitSeconds ?? (5 + Math.floor(Math.random()*26));
    waitRef.current = wait;
    await new Promise(r=>setTimeout(r, plan.remainingMillis ?? wait*1000));
    if(signal?.aborted || id!==durableCastIdRef.current) return;
    if(plan.hasBite===false){
      durableCastIdRef.current=null;
      setMe(p=>p?.activeFishingCastId===id ? {...p,activeFishingCastId:null} : p);
      setError(t('noBite'));
      castingRef.current=false;
      setCasting(false);
      setCurrentCastSpot(null);
      startCastCooldown();
      resetTapState();
      if(autoCastRef.current && me.autoFish){
        autoCastTimeoutRef.current=setTimeout(()=>nextAutoCastRef.current(), CAST_READY_DELAY_MS);
      }
      return;
    }
    window.fishingAudio.play('bite');
    biteTimeRef.current = Date.now();
    setBiting(true);
    bitingRef.current = true;
    const grace = plan.hasBite === true ? HOOK_GRACE_MS : 0;
    hookTimeoutRef.current = setTimeout(()=>hook(true), HOOK_WINDOW_MS + grace);
  }

  async function hook(auto=false){
    if(!bitingRef.current) return;
    cancelPendingCatchArt();
    if(!auto) window.fishingAudio.play('hook');
    const reaction = auto ? FAIL_REACTION_SECONDS : (Date.now()-biteTimeRef.current)/1000;
    clearTimeout(hookTimeoutRef.current);
    hookTimeoutRef.current = null;
    setBiting(false);
    bitingRef.current = false;
    setError(null);
    try{
      const {r:resp,data} = await sendFishingAction('/api/hook',{wait:waitRef.current,reaction});
      if(!resp.ok){
        if(resp.status===401) throw new Error('unauthorized');
        throw 0;
      }
      if(typeof data.success!=='boolean') throw new Error('fishing_unconfirmed');
      setMe(p=>({...p, autoFish:data.autoFish}));
      if(!data.autoFish) setAutoCast(false);
      if(!data.success){
        window.fishingAudio.result(false, data.outcome);
        if(data.outcome==='CANCELLED') reloadProfile();
        setError(t(data.outcome==='CANCELLED'?'castReturned':'fishEscaped'));
        castingRef.current = false;
        setCasting(false);
        setCurrentCastSpot(null);
        startCastCooldown();
        resetTapState();
        return;
      }
      const hookedArt = data.hookedFish?.fish && window.FISH_IMG?.[data.hookedFish.fish];
      if(catchArtContextRef.current && hookedArt) preloadAsset?.(hookedArt);
      startTapChallenge(reaction, data.challenge, data.hookedFish);
    }catch(e){
      if(e.message==='fishing_unconfirmed') reloadProfile();
      else if(e.message!=='fishing_cancelled') setError(e.message==='unauthorized' ? t('authRequired') : t('castOften'));
      castingRef.current = false;
      setCasting(false);
      setCurrentCastSpot(null);
      startCastCooldown();
      resetTapState();
    }
  }

  React.useEffect(()=>()=>{
    if(hookTimeoutRef.current){
      clearTimeout(hookTimeoutRef.current);
    }
    if(autoCastTimeoutRef.current){
      clearTimeout(autoCastTimeoutRef.current);
    }
    if(tapTimerRef.current){
      cancelAnimationFrame(tapTimerRef.current);
    }
  },[]);

  React.useEffect(()=>{
    const handler = ()=>{
      if(BROWSER_MODE && tapActiveRef.current){
        finishTap(tapCountRef.current >= tapGoalRef.current);
        return;
      }
      tapActiveRef.current = false;
      setTapActive(false);
      if(tapTimerRef.current){
        cancelAnimationFrame(tapTimerRef.current);
        tapTimerRef.current = null;
      }
    };
    const onVisibility = ()=>{ if(document.hidden) handler(); };
    window.addEventListener('blur', handler);
    document.addEventListener('visibilitychange', onVisibility);
    return ()=>{
      window.removeEventListener('blur', handler);
      document.removeEventListener('visibilitychange', onVisibility);
    };
  },[]);

  if(loading){
    return (
      <div className="app-content flex items-center justify-center">
        <div className="animate-pulse text-center">
          <div className="text-2xl font-semibold">RiverKing</div>
          <div className="opacity-70 mt-2">{loadingHint}</div>
        </div>
      </div>
    );
  }

  if(!me){
    if(BROWSER_MODE && authRequired){
      return <BrowserAuthScreen onAuthenticated={handleBrowserAuthenticated} />;
    }
    const showTelegramBlocker = !BROWSER_MODE && !hasTelegramContext && !APP_DEV_MODE && error === t('authRequired');
    return (
      <div className="app-content flex items-center justify-center">
        <div className="text-center max-w-sm px-6">
          <div className="text-2xl font-semibold">RiverKing</div>
          <div className="opacity-70 mt-2">
            {showTelegramBlocker ? t('browserBlockedBody') : (error || t('loadFailed'))}
          </div>
          {BROWSER_MODE && (
            <button
              type="button"
              onClick={()=>window.location.reload()}
              className="inline-flex mt-5 px-4 py-2 rounded-xl bg-emerald-600 hover:bg-emerald-500 text-white font-medium"
            >{t('questsRefresh')}</button>
          )}
          {showTelegramBlocker && (
            <a
              href={openInTelegramUrl}
              className="inline-flex mt-5 px-4 py-2 rounded-xl bg-emerald-600 hover:bg-emerald-500 text-white font-medium"
            >
              {t('openViaTelegram')}
            </a>
          )}
        </div>
      </div>
    );
  }

  const sectionPrizes = pendingPrizes.filter(prize=>(prize.source || 'tournament')===prizeSource);
  const prizeClaimFailed = prizeError?.scope===boardScope && prizeError.source===prizeSource;
  const prizePanel = (sectionPrizes.length>0 || prizeClaimFailed) && (
    <section className="glass rounded-xl p-3 mb-3" aria-label={t('prizes')}>
      <h2 className="font-semibold mb-2">{t('prizes')}</h2>
      {prizeClaimFailed && <p role="alert" className="text-sm mb-2">{t('prizeClaimFailed')}</p>}
      {sectionPrizes.map(prize=>(
        <div key={prize.id} className="flex items-center justify-between gap-3 py-2 border-t border-white/10">
          <div>
            <div className="font-semibold">
              {prize.packageId === 'coins' || typeof prize.coins === 'number'
                ? `🪙 ${Number(prize.coins ?? prize.qty).toLocaleString(coinLocale)}`
                : `${prize.displayName || (prize.packageId==='autofish_week' ? t('autofishWeek') : t('prizePackage'))}${prize.qty>1 ? ` ×${prize.qty}` : ''}`}
            </div>
            {prize.sourceLabel && <div className="text-sm text-white/70">{prize.sourceLabel}</div>}
          </div>
          <button type="button" className="px-3 py-2 rounded-lg bg-emerald-700 font-semibold disabled:opacity-50"
            disabled={claimingPrize} onClick={()=>claimPrize(prize)}>{t('collectPrize')}</button>
        </div>
      ))}
    </section>
  );

  const badges = {
    achievements: achievementsClaimable,
    ratings: pendingPrizes.some(prize=>prize.source==='rating'),
    tournaments: pendingPrizes.some(prize=>!prize.source || ['tournament','event'].includes(prize.source)),
    club: pendingPrizes.some(prize=>prize.source==='club'),
  };
  return (<>
    <div
      className={`app-content w-full px-4 flex justify-center ${tab === 'fish' ? 'rk-fishing-content' : ''}`}
      onClick={()=>setPrizeHint(null)}
    >
      <div className="rk-game-frame w-full max-w-5xl xl:max-w-6xl flex flex-col min-h-full">
        {achievementReward && (
          <div className="fixed inset-0 flex items-center justify-center bg-black/70 z-50" onClick={()=>setAchievementReward(null)}>
            <div className="glass p-6 rounded-xl text-center animate-pop">
              <AssetImage src={BOBBER_ICON} alt="achievement" className="w-20 h-20 mx-auto mb-3 animate-bounce object-contain" />
              <div className="text-lg font-semibold mb-1">{t('achievementRewardTitle')}</div>
              <div className="text-sm opacity-80 mb-2">{achievementReward.name || achievementReward.code}</div>
              <div className="text-left inline-block text-sm font-semibold space-y-1">
                {(achievementReward.rewards||[]).map((reward, idx)=>(
                  <div key={`${achievementReward.code}-${idx}`} className="flex items-center gap-2">
                    <span>•</span>
                    <span>{achievementRewardLabel(reward)}</span>
                  </div>
                ))}
              </div>
              <div className="text-sm opacity-80 mt-2">{t('tapToClaim')}</div>
            </div>
          </div>
        )}
        {refRewards && (
          <div className="fixed inset-0 flex items-center justify-center bg-black/70 z-50" onClick={claimRefRewards}>
            <div className="glass p-6 rounded-xl text-center animate-pop">
              <AssetImage src={BOBBER_ICON} alt="reward" className="w-20 h-20 mx-auto mb-3 animate-bounce object-contain" />
              <div className="mb-2">{t(
                (!refInfo || refInfo.invited.length===0)
                  ? 'welcomeBonus'
                  : refRewards.some(r=>r.packageId==='bundle_starter')
                    ? 'referralBonus'
                    : 'referralPurchaseBonus'
              )}</div>
              {refRewards.map(r => (
                <div key={r.packageId} className="text-lg font-semibold mb-1">
                  {
                    (r.name!==r.packageId && r.name)
                    || shop.reduce((acc,c)=>acc.concat(c.packs),[]).find(p=>p.id===r.packageId)?.name
                    || (r.packageId==='autofish_week' ? t('autofishWeek') : t('prizePackage'))
                  } x{r.qty}
                </div>
              ))}
              <div className="text-sm opacity-80 mt-2">{t('tapToClaim')}</div>
            </div>
          </div>
        )}
        <Header
          me={me}
          onEditNickname={()=>setNickOpen(true)}
          onOpenBook={tab==='fish'?setQuickBook:null}
          onOpenShop={()=>navigateTo('shop')}
          onOpenDaily={openDaily}
          onToggleLanguage={toggleLanguage}
          onOpenAccount={()=>setAccountOpen(true)}
          onInvite={()=>{setRefOpen(true); loadReferrals();}}
          onLogout={BROWSER_MODE ? async ()=>{
            try{ await BROWSER_CLIENT.logout(); window.location.reload(); }
            catch{ setAccountOpen(true); }
          } : window.Telegram?.WebApp?.close ? ()=>window.Telegram.WebApp.close() : null}
        />
        {refOpen && <ReferralSheet onClose={()=>setRefOpen(false)} refInfo={refInfo}
          copyRefLink={copyRefLink} generateRefLink={generateRefLink} starterPackName={starterPackName}/>}
        {nickOpen && <NicknameModal me={me} onClose={()=>setNickOpen(false)} onSave={saveNickname} />}
        {accountOpen && <AccountMenu me={me} onClose={()=>setAccountOpen(false)} onRefresh={reloadProfile} />}
        {dailyOpen && <DailyModal streak={me.dailyStreak} available={me.dailyAvailable} rewards={me.dailyRewards} onClose={closeDailyModal} onClaim={claimDaily} />}
        {catchDetails && <CatchDetailsModal catchData={catchDetails} me={me} onClose={()=>setCatchDetails(null)} />}
        {coinPurchasePack && (
          <div
            className="fixed inset-0 flex items-center justify-center bg-black/70 z-50"
            onClick={()=>{ if(!coinPurchaseProcessing) closeCoinPurchaseModal(); }}
          >
            <div
              className="glass p-5 rounded-xl max-w-xs w-[90%] text-center animate-pop"
              onClick={e=>e.stopPropagation()}
            >
              <div className="text-lg font-semibold mb-2">{t('confirmCoinPurchaseTitle')}</div>
              <div className="text-sm opacity-80">
                {t('confirmCoinPurchaseText', {
                  name: coinPurchasePack.name || coinPurchasePack.id,
                  price: coinPurchasePriceLabel
                })}
              </div>
              <div className="flex gap-3 mt-5 text-sm">
                <button
                  type="button"
                  className="flex-1 px-3 py-1.5 rounded-xl bg-red-600 hover:bg-red-500 disabled:opacity-60 disabled:hover:bg-red-600"
                  onClick={closeCoinPurchaseModal}
                  disabled={coinPurchaseProcessing}
                >{t('cancel')}</button>
                <button
                  type="button"
                  className="flex-1 px-3 py-1.5 rounded-xl bg-yellow-400 text-black hover:bg-yellow-300 disabled:opacity-60 disabled:hover:bg-yellow-400"
                  onClick={confirmCoinPurchase}
                  disabled={coinPurchaseProcessing}
                >{t('confirmCoinPurchaseButton', coinPurchasePriceLabel)}</button>
              </div>
            </div>
          </div>
        )}

        {coinInsufficientOpen && (
          <div
            className="fixed inset-0 flex items-center justify-center bg-black/70 z-50"
            onClick={closeInsufficientCoinsModal}
          >
            <div
              className="glass p-5 rounded-xl max-w-xs w-[90%] text-center animate-pop"
              onClick={e=>e.stopPropagation()}
            >
              <div className="text-lg font-semibold mb-2">{t('notEnoughCoinsTitle')}</div>
              <div className="text-sm opacity-80 mb-4">{t('notEnoughCoins')}</div>
              <button
                type="button"
                className="w-full px-3 py-1.5 rounded-xl bg-emerald-600 hover:bg-emerald-500"
                onClick={closeInsufficientCoinsModal}
              >{t('close')}</button>
            </div>
          </div>
        )}

        <div ref={surfaceRef} className="rk-game-surface flex-1 flex flex-col">
          {tab === 'fish' && fishingRecovery && (
            <div data-fishing-recovery="" role="status" aria-label={me.language==='ru'?'Подождите':'Please wait'}
              className="pointer-events-none fixed right-3 top-[calc(var(--safe-top-ui)+6px)] z-30">
              <span aria-hidden="true" className="block h-3 w-3 rounded-full border border-current border-r-transparent opacity-60 motion-safe:animate-spin" />
            </div>
          )}
          {tab === 'fish' && (
            <FishingTab
              me={me}
              setMe={setMe}
              casting={casting}
              biting={biting}
              tapActive={tapActive}
              struggleIntensity={struggleIntensity}
              castReady={castReady}
              onCast={(visualSpot)=>cast(false, visualSpot)}
              onHook={()=>hook(false)}
              onTap={handleTap}
              castSpot={currentCastSpot}
              proMode={proFishingMode}
              result={result}
              error={error}
              onClearError={clearFishingError}
              autoCast={autoCast}
              setAutoCast={setAutoCast}
              autoCastRef={autoCastRef}
              autoCastTimeoutRef={autoCastTimeoutRef}
              hasCatchAnimationBeenShown={hasCatchAnimationBeenShown}
              markCatchAnimationShown={markCatchAnimationShown}
              onCatchClick={handleCatchClick}
              onOpenQuests={openQuests}
              onOpenLocations={!casting ? ()=>setDrawerOpen(true) : undefined}
              onOpenBaits={!casting ? ()=>setBaitsOpen(true) : undefined}
              onOpenRods={!casting ? ()=>setRodsOpen(true) : undefined}
            />
          )}
          {tab === 'club' && (
            <ClubScreen
              active={tab === 'club'}
              onClose={closeClub}
              me={me}
              shop={shop}
              onReloadProfile={reloadProfile}
              prizePanel={prizePanel}
            />
          )}

          {LEADER_TABS.includes(tab) && (
            <div className="rk-tabs rk-leader-tabs">
              {LEADER_TABS.map(key=><button key={key} type="button" aria-pressed={tab===key} onClick={()=>navigateTo(key)}>
                {t(key==='achievements'?'achievementsTab':key)}{badges[key] && <i className="rk-dot"/>}
              </button>)}
            </div>
          )}
          {tab === 'shop' && <>
            <h1 className="rk-title">{t('shop')}</h1>
            <div className="rk-info">{me.language==='ru'?'Баланс':'Balance'}
              <b className="rk-balance"><RiverIcon name="coin"/>{Number(me.coins||0).toLocaleString('ru-RU')}</b>
            </div>
          </>}
          {tab === 'tournaments' && (
            <TournamentsTab
              me={me}
              tournamentTab={tournamentTab}
              setTournamentTab={setTournamentTab}
              tournamentKind={tournamentKind}
              setTournamentKind={setTournamentKind}
              currentTournament={currentTournament}
              upcomingTournaments={upcomingTournaments}
              pastTournaments={pastTournaments}
              currentEvent={currentEvent}
              previousEvent={previousEvent}
              pastResult={pastResult}
              openPast={openPast}
              setPastResult={setPastResult}
              prizeHint={prizeHint}
              setPrizeHint={setPrizeHint}
              shop={shop}
              onCatchClick={handleCatchClick}
              prizePanel={prizePanel}
            />
          )}
          {tab === 'ratings' && (
            <Ratings me={me} setMe={setMe} onCatchClick={handleCatchClick} prizePanel={prizePanel} />
          )}
          {tab === 'shop' && (
            <ShopTab
              shop={shop}
              buyPack={buyPack}
              dailyAvailable={me.dailyAvailable}
              onOpenDaily={openDaily}
              onCoinPurchaseRequest={requestCoinPurchase}
              paymentMethods={me.capabilities?.shop}
            />
          )}
          {tab === 'guide' && <Guide onRefresh={reloadProfile} me={me}/>}
          {tab === 'achievements' && <AchievementsSection achievements={achievements} loading={achievementsLoading}
            error={achievementsError} onReload={loadAchievements} onClaim={claimAchievement} claimInProgress={claimingAchievement}/>}
        </div>

        <QuestsDrawer
          open={questsOpen}
          onClose={()=>setQuestsOpen(false)}
          quests={quests}
          loading={questsLoading}
          error={questsError}
          onReload={loadQuests}
        />
        <LocationsDrawer open={drawerOpen} onClose={()=>setDrawerOpen(false)} me={me} onSelect={selectLocation} />
        {quickBook && <FishingBook key={quickBook} initial={quickBook} me={me} onRefresh={reloadProfile}
          onClose={()=>setQuickBook(null)}/>}
        <BaitsDrawer open={baitsOpen} onRefresh={reloadProfile} onClose={()=>setBaitsOpen(false)} me={me} onSelect={async id=>{
          if(id===me.currentLureId || castingRef.current || firstCastPendingRef.current || lureSelectingRef.current || me.activeFishingCastId) return;
          lureSelectingRef.current = true;
          stopAutoCast();
          try{
            const r = await fetch(`/api/lure/`+id,{method:'POST',credentials:'include'});
            if(!r.ok){
              if(r.status===401) throw new Error('unauthorized');
              throw 0;
            }
            setMe(p=>({...p,currentLureId:id}));
            clearFishingError(t('noBaits'));
          }catch(e){
            setError(e.message==='unauthorized'
              ? t('authRequired')
              : t('selectBaitFailed'));
            return false;
          }finally{
            lureSelectingRef.current = false;
          }
        }} />
        <RodsDrawer open={rodsOpen} onClose={()=>setRodsOpen(false)} me={me}
          canBuyStars={me.capabilities ? (me.capabilities.shop || []).includes('telegram_stars') : true}
          onSelect={async id=>{
          if(me.activeFishingCastId) return;
          try{
            const r = await fetch(`/api/rod/`+id,{method:'POST',credentials:'include'});
            if(!r.ok){
              if(r.status===401) throw new Error('unauthorized');
              const err = await r.json().catch(()=>({}));
              throw new Error(err.error||'failed');
            }
            setMe(p=>({...p,currentRodId:id}));
          }catch(e){
            const reason = e.message;
            setError(reason==='unauthorized'
              ? t('authRequired')
              : reason==='casting' ? t('rodCasting')
              : reason==='locked' ? t('rodLocked')
              : reason==='no rod' ? t('rodUnavailable')
              : t('selectRodFailed'));
          }
        }}
          onUnlock={rod=>{
            if(!rod?.packId) return;
            buyPack(rod.packId);
          }}
        />
      </div>
    </div>
    <BottomNav tab={tab} setTab={navigateTo} badges={badges}/>
  </>);
}

const root = ReactDOM.createRoot(document.getElementById('root'));
root.render(<App />);
