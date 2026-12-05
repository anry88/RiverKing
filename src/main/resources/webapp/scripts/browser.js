/*
 * Browser bootstrap for RiverKing.
 *
 * The Telegram Mini App receives a signed `initData` payload from the Telegram
 * client. When that payload is absent the page is running as a normal website,
 * so it must authenticate through the browser password/Google endpoints and
 * receive a host-only `rksid` session cookie instead.
 *
 * This file must run before the application scripts: it patches `fetch` so
 * every same-origin state-changing API call carries the per-session CSRF token
 * returned by `/api/browser/session`, and it exposes `window.RK_BROWSER` for the
 * React entry point.
 */
(() => {
  const params = new URLSearchParams(window.location.search);
  const hasTelegramPayload = (() => {
    try {
      if (window.Telegram?.WebApp?.initData) return true;
      const raw = window.location.search + window.location.hash;
      return /(?:^|[?&#])tgWebAppData=([^&]+)/.test(raw);
    } catch (_) {
      return false;
    }
  })();

  const browserMode = !hasTelegramPayload;
  window.RK_BROWSER_MODE = browserMode;
  if (browserMode) {
    try { document.documentElement.classList.add('rk-browser'); } catch (_) { }
  }

  const REFERRAL_KEY = 'rk_ref_token';
  const REFERRAL_PATTERN = /^[A-Za-z0-9_-]{1,64}$/;
  const refFromUrl = params.get('ref') || params.get('tgWebAppStartParam');
  if (refFromUrl && REFERRAL_PATTERN.test(refFromUrl)) {
    try { sessionStorage.setItem(REFERRAL_KEY, refFromUrl); } catch (_) { }
  }

  const nativeFetch = window.fetch.bind(window);
  const config = window.APP_CONFIG || {};

  let csrfToken = null;
  let session = null;
  const sessionListeners = new Set();

  function referralToken() {
    try { return sessionStorage.getItem(REFERRAL_KEY); } catch (_) { return null; }
  }

  function clearReferralToken() {
    try { sessionStorage.removeItem(REFERRAL_KEY); } catch (_) { }
  }

  function setSession(next) {
    session = next || null;
    csrfToken = session?.csrfToken || null;
    sessionListeners.forEach(listener => {
      try { listener(session); } catch (err) { console.warn('browser session listener failed', err); }
    });
  }

  function isMutation(method) {
    return method === 'POST' || method === 'PUT' || method === 'PATCH' || method === 'DELETE';
  }

  function sameOrigin(url) {
    if (!/^https?:\/\//i.test(url)) return true;
    try { return new URL(url).origin === window.location.origin; } catch (_) { return false; }
  }

  async function readJson(response) {
    const text = await response.text();
    if (!text) return null;
    try { return JSON.parse(text); } catch (_) { return null; }
  }

  async function postJson(path, payload) {
    const response = await nativeFetch(path, {
      method: 'POST',
      credentials: 'include',
      headers: { 'Content-Type': 'application/json', 'Accept': 'application/json' },
      body: JSON.stringify(payload || {}),
    });
    const data = await readJson(response);
    if (!response.ok) {
      const error = new Error(data?.error || 'request_failed');
      error.status = response.status;
      error.retryAfterSeconds = data?.retryAfterSeconds;
      throw error;
    }
    setSession(data);
    return data;
  }

  async function restore() {
    if (!browserMode) return null;
    try {
      const response = await nativeFetch('/api/browser/session', {
        credentials: 'include',
        headers: { 'Accept': 'application/json' },
      });
      const data = await readJson(response);
      if (response.ok && data?.authenticated) {
        setSession(data);
        return data;
      }
      setSession(null);
      return data || null;
    } catch (err) {
      console.warn('browser session restore failed', err);
      setSession(null);
      return null;
    }
  }

  async function login(loginValue, password) {
    const data = await postJson('/api/browser/auth/password/login', {
      login: String(loginValue || '').trim(),
      password: String(password || ''),
    });
    clearReferralToken();
    return data;
  }

  async function register(loginValue, password, language) {
    const data = await postJson('/api/browser/auth/password/register', {
      login: String(loginValue || '').trim(),
      password: String(password || ''),
      language: language || null,
      ref: referralToken(),
    });
    clearReferralToken();
    return data;
  }

  async function google(idToken) {
    const data = await postJson('/api/browser/auth/google', {
      idToken,
      ref: referralToken(),
    });
    clearReferralToken();
    return data;
  }

  async function logout() {
    try {
      await nativeFetch('/api/browser/logout', {
        method: 'POST',
        credentials: 'include',
        headers: csrfToken ? { 'X-CSRF-Token': csrfToken } : {},
      });
    } finally {
      setSession(null);
    }
  }

  // Inject the CSRF token into every same-origin API mutation and make sure the
  // session cookie travels with the request. Telegram sessions have no CSRF
  // token, so their traffic is left untouched.
  window.fetch = function patchedFetch(input, init) {
    let nextInit = init ? { ...init } : {};
    let requestUrl = '';
    try {
      const url = typeof input === 'string'
        ? input
        : (input instanceof Request ? input.url : String(input));
      requestUrl = url;
      if (sameOrigin(url) && /\/api\//.test(url)) {
        const method = String(nextInit.method || (input instanceof Request ? input.method : 'GET')).toUpperCase();
        const headers = new Headers(nextInit.headers || (input instanceof Request ? input.headers : undefined));
        // Declare the browser channel so the server prefers the browser session
        // even when a Mini App session cookie shares the same cookie jar.
        if (browserMode && !headers.has('X-RiverKing-Client')) {
          headers.set('X-RiverKing-Client', 'browser');
        }
        if (csrfToken && isMutation(method) && !headers.has('X-CSRF-Token')) {
          headers.set('X-CSRF-Token', csrfToken);
        }
        if (!headers.has('Accept')) headers.set('Accept', 'application/json');
        nextInit.headers = headers;
        if (nextInit.credentials == null) nextInit.credentials = 'include';
      }
    } catch (err) {
      console.warn('browser fetch preparation failed', err);
    }
    return nativeFetch(input, nextInit).then(response => {
      if (browserMode && response.status === 401 && !/\/api\/browser\/auth\//.test(requestUrl)) {
        setSession(null);
        window.dispatchEvent(new CustomEvent('rk-browser-session-expired'));
      }
      return response;
    });
  };

  window.RK_BROWSER = Object.freeze({
    mode: browserMode,
    restore,
    login,
    register,
    google,
    logout,
    referralToken,
    onSession(listener) {
      sessionListeners.add(listener);
      return () => sessionListeners.delete(listener);
    },
    get session() { return session; },
    get csrfToken() { return csrfToken; },
    googleClientId: config.googleClientId || '',
    hasGoogle: Boolean(config.googleClientId),
  });
})();
