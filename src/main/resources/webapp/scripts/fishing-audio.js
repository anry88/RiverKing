// One small, versioned MP3. The pairs are start and duration in seconds, with
// silent guards between cues. Only the current event can start playback.
window.fishingAudio = (() => {
  const clips = {'cast': [0.0, 0.47], 'land': [0.55, 0.325], 'bite': [0.955, 0.525], 'hook': [1.56, 0.187], 'reel': [1.827, 0.367], 'escape': [2.274, 0.631], 'caught': [2.985, 0.89]};
  const Context = window.AudioContext || window.webkitAudioContext;
  const url = document.querySelector('meta[name="rk-fishing-audio"]')?.content;
  const network = navigator.connection;
  let context, buffer, source, request, timer, retryAfter = 0;
  let enabled = true;
  try { enabled = localStorage.getItem('rk.sounds') !== 'off'; } catch {}
  let active = false, busy = 0, lastReel = -Infinity;

  function unlock(){
    if(!enabled || !Context || !active || document.hidden) return;
    try {
      if(!context) context = new Context({latencyHint:'interactive'});
      if(context.state !== 'running') context.resume().catch(()=>{});
    } catch (_) { /* An unavailable audio device never blocks a cast. */ }
  }

  function stop(){
    if(!source) return;
    try { source.stop(); } catch (_) {}
    source.disconnect();
    source = null;
  }

  function play(name){
    if(!enabled || !active || document.hidden || !buffer || context?.state !== 'running') return;
    const now = performance.now();
    if(name === 'reel'){
      if(now - lastReel < 370) return;
      lastReel = now;
    }
    try {
      stop();
      const node = context.createBufferSource();
      source = node;
      node.buffer = buffer;
      node.connect(context.destination);
      node.onended = () => {
        node.disconnect();
        if(source === node) source = null;
      };
      const [offset, seconds] = clips[name];
      node.start(0, offset, seconds);
    } catch (_) { stop(); }
  }

  function eligible(){
    return enabled && Context && url && active && !busy && !document.hidden && !buffer &&
      navigator.onLine !== false && !network?.saveData &&
      !['slow-2g','2g'].includes(network?.effectiveType) &&
      !(network?.downlink > 0 && network.downlink < 0.5);
  }

  async function load(){
    if(!eligible() || request) return;
    const controller = new AbortController();
    request = controller;
    try {
      const res = await fetch(url, {credentials:'omit', priority:'low', signal:controller.signal});
      if(!res.ok || Number(res.headers.get('Content-Length')) > 40960) throw Error('audio');
      const bytes = await res.arrayBuffer();
      if(bytes.byteLength > 40960 || controller.signal.aborted) return;
      // Decode once, even if the first player gesture hasn't occurred yet.
      const Decoder = window.OfflineAudioContext || window.webkitOfflineAudioContext;
      const decoder = context || new Decoder(1, 1, 24000);
      buffer = await decoder.decodeAudioData(bytes);
    } catch (_) {
      if(!controller.signal.aborted) retryAfter = Date.now() + 60000;
    } finally {
      request = null;
      schedule();
    }
  }

  function schedule(){
    clearTimeout(timer);
    if(!eligible()) {
      request?.abort();
      return;
    }
    if(!request) timer = setTimeout(load, Math.max(400, retryAfter - Date.now()));
  }

  // Yield the speculative slot to visible art, catch hints and player actions.
  function foreground(){
    busy++;
    schedule();
    return () => { busy--; schedule(); };
  }
  function visibility(){
    if(document.hidden || !active) stop();
    schedule();
  }
  for(const event of ['pointerdown','touchend','click','keydown']){
    document.addEventListener(event, unlock, {capture:true, passive:true});
  }
  document.addEventListener('visibilitychange', visibility);
  window.addEventListener('online', schedule);
  window.addEventListener('offline', schedule);
  network?.addEventListener?.('change', schedule);
  return {
    play, foreground,
    get enabled(){ return enabled; },
    setEnabled(value){
      enabled = value;
      try { localStorage.setItem('rk.sounds', enabled ? 'on' : 'off'); } catch {}
      if(enabled) unlock(); else stop();
      schedule();
    },
    activate(value){ active = value; visibility(); },
    result(caught, outcome){
      if(outcome !== 'NO_BITE' && outcome !== 'CANCELLED') play(caught ? 'caught' : 'escape');
    },
  };
})();
