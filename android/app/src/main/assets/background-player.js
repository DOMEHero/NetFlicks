(() => {
  if (window.top !== window || window.__netflicksBackgroundInstalled) return;
  window.__netflicksBackgroundInstalled = true;
  let details = null;
  let detailsKey = '';
  let manifest = null;
  let lastSent = 0;
  let restore = null;
  let restoring = false;
  const key = () => {
    const p = new URLSearchParams(location.search);
    return `${p.get('id')}|${p.get('source')}`;
  };
  const isPlayer = () => /^\/player\/?$/.test(location.pathname);
  function cachePlaylist(url, content, page) {
    if (!isPlayer() || page !== location.href || !content.trimStart().startsWith('#EXTM3U')) return;
    const address = new URL(url, location.href);
    const master = content.includes('#EXT-X-STREAM-INF');
    if (master || manifest?.page !== page) manifest = { page, url: address.href };
    // Cache finite VOD manifests only. Live playlists must continue refreshing.
    if (content.length > 120000 || (!master && !content.includes('#EXT-X-ENDLIST'))) return;
    try {
      const global = JSON.parse(localStorage.getItem('netflicks-settings') || '{}');
      const settings = new URLSearchParams(location.search).get('premium') === '1'
        ? JSON.parse(localStorage.getItem('netflicks-premium-mode-settings') || '{}') : global;
      const filtered = NetFlicksPlaylist.filterM3u8Ad(content, url, settings.adFilterMode || 'heuristic', global.adKeywords || []);
      NetFlicksBackground.postMessage(JSON.stringify({ type: 'playlist', url: address.href, content: filtered, page }));
    } catch { /* Playback can still use the original manifest. */ }
  }
  if (typeof XMLHttpRequest !== 'undefined') {
    const open = XMLHttpRequest.prototype.open;
    XMLHttpRequest.prototype.open = function (method, url, ...rest) {
      const page = location.href;
      if (isPlayer()) this.addEventListener('load', () => {
        if (this.status >= 200 && this.status < 300 && (!this.responseType || this.responseType === 'text')) {
          cachePlaylist(String(url), this.responseText, page);
        }
      }, { once: true });
      return open.call(this, method, url, ...rest);
    };
  }
  const originalFetch = window.fetch;
  window.fetch = async function (...args) {
    const page = location.href;
    const requestedKey = key();
    const requestedUrl = new URL(args[0]?.url ?? String(args[0]), page);
    let requestedId = requestedUrl.searchParams.get('id');
    let requestedSource = requestedUrl.searchParams.get('source');
    try {
      const body = JSON.parse(args[1]?.body || '{}');
      requestedId = body.id ?? requestedId;
      requestedSource = body.source?.id ?? requestedSource;
    } catch { /* Non-JSON requests do not carry catalog details. */ }
    const response = await originalFetch.apply(this, args);
    const url = requestedUrl;
    if (response.ok && isPlayer() && (url.href.includes('.m3u8') || /mpegurl/i.test(response.headers.get('Content-Type') || ''))) {
      response.clone().text().then(text => cachePlaylist(url.href, text, page)).catch(() => {});
    }
    if (url.origin === location.origin && url.pathname === '/api/detail') {
      response.clone().json().then(body => {
        if (`${requestedId}|${requestedSource}` === requestedKey && requestedKey === key() && body.success && Array.isArray(body.data?.episodes)) {
          details = body.data;
          detailsKey = requestedKey;
        }
      }).catch(() => {});
    }
    return response;
  };
  const send = (video, force = false) => {
    if (restoring || !video || !isPlayer()) return;
    if (!force && performance.now() - lastSent < 2000) return;
    const params = new URLSearchParams(location.search);
    let index = Number(params.get('episode') || 0);
    if (!params.has('episode') && detailsKey === key()) {
      try {
        const settings = JSON.parse(localStorage.getItem(params.get('premium') === '1' ? 'netflicks-premium-mode-settings' : 'netflicks-settings') || '{}');
        if (settings.episodeReverseOrder) index = details.episodes.length - 1;
      } catch { /* Default to the first episode. */ }
    }
    const episode = detailsKey === key() ? details?.episodes[index] : null;
    const direct = /^https?:\/\//i.test(video.currentSrc || '') ? video.currentSrc : null;
    const hls = !direct && manifest?.page === location.href ? manifest.url : null;
    const src = direct || hls || episode?.url;
    if (!/^https?:\/\//i.test(src || '')) return;
    lastSent = performance.now();
    NetFlicksBackground.postMessage(JSON.stringify({
      page: location.href, url: src, hls: Boolean(hls), title: details?.vod_name || params.get('title') || document.title,
      episode: episode?.name || '', position: Math.max(0, video.currentTime * 1000),
      duration: Number.isFinite(video.duration) ? video.duration * 1000 : 0,
      playing: !video.paused && !video.ended, speed: video.playbackRate,
      userAgent: navigator.userAgent
    }));
  };
  window.__netflicksRestore = state => {
    restore = state;
    restoring = true;
    const video = document.querySelector('video');
    if (video?.readyState >= 1) applyRestore(video);
  };
  function applyRestore(video) {
    if (!restore || video.readyState < 1) return;
    const state = restore;
    restore = null;
    const seconds = state.position / 1000;
    video.currentTime = Number.isFinite(video.duration) ? Math.min(seconds, Math.max(0, video.duration - 0.1)) : seconds;
    video.playbackRate = state.speed || 1;
    // Loaded metadata and seek callbacks let NetFlicks update its normal history store.
    video.dispatchEvent(new Event('timeupdate'));
    restoring = false;
    if (state.playing) video.play().catch(() => {});
    else video.pause();
    send(video, true);
  }
  ['play', 'pause', 'seeked', 'ratechange', 'ended', 'timeupdate', 'loadedmetadata'].forEach(event => {
    document.addEventListener(event, e => {
      if (!(e.target instanceof HTMLVideoElement)) return;
      if (restore && e.target.readyState >= 1) applyRestore(e.target);
      send(e.target, event !== 'timeupdate');
    }, true);
  });
})();
