/* MetaStream SPA — vanilla JS, no build step */
(() => {
  'use strict';

  /* ============================================================
     Utilities & icons
     ============================================================ */
  const $ = (sel, root = document) => root.querySelector(sel);
  const $$ = (sel, root = document) => Array.from(root.querySelectorAll(sel));
  const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

  const S = (name, extra = '') =>
    `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" ${extra}>${name}</svg>`;
  const ICON = {
    compass: S('<circle cx="12" cy="12" r="9.5"/><polygon points="15.8 8.2 13.9 13.9 8.2 15.8 10.1 10.1 15.8 8.2" fill="currentColor" stroke="none"/>'),
    film: S('<rect x="3" y="4" width="18" height="16" rx="2.5"/><path d="M7 4v16M17 4v16M3 9h4M3 15h4M17 9h4M17 15h4"/>'),
    library: S('<rect x="3" y="4" width="5" height="16" rx="1.5"/><rect x="10" y="4" width="5" height="16" rx="1.5"/><path d="M17.5 5l3.2 14.2"/>'),
    settings: S('<path d="M4 6h10M18 6h2M4 12h4M12 12h8M4 18h12"/><circle cx="16" cy="6" r="2"/><circle cx="10" cy="12" r="2"/><circle cx="18" cy="18" r="2"/>'),
    search: S('<circle cx="11" cy="11" r="7.5"/><path d="M21 21l-4.3-4.3"/>'),
    star: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 2.6l2.9 6 6.6.9-4.8 4.6 1.2 6.5L12 17.5l-5.9 3.1 1.2-6.5L2.5 9.5l6.6-.9z" fill="currentColor"/></svg>',
    play: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M7 4.5l13 7.5-13 7.5z" fill="currentColor"/></svg>',
    pause: '<svg viewBox="0 0 24 24" aria-hidden="true"><rect x="6" y="4.5" width="4" height="15" rx="1" fill="currentColor"/><rect x="14" y="4.5" width="4" height="15" rx="1" fill="currentColor"/></svg>',
    fullscreen: S('<path d="M8 3H3v5M16 3h5v5M8 21H3v-5M16 21h5v-5"/>'),
    x: S('<path d="M6 6l12 12M18 6L6 18"/>'),
    check: S('<path d="M4.5 12.5l5 5 10-11"/>'),
    refresh: S('<path d="M20 11a8 8 0 1 0-2.3 6.3"/><path d="M20 4v7h-7"/>'),
    trash: S('<path d="M4 7h16M9 7V4.5h6V7M6.5 7l1 12.5h9l1-12.5M10 11v5M14 11v5"/>'),
    copy: S('<rect x="9" y="9" width="11" height="11" rx="2"/><path d="M5 15V5a2 2 0 0 1 2-2h10"/>'),
    link: S('<path d="M10 14a4.5 4.5 0 0 0 6.4 0l2.6-2.6a4.5 4.5 0 0 0-6.4-6.4L11.4 6"/><path d="M14 10a4.5 4.5 0 0 0-6.4 0L5 12.6a4.5 4.5 0 0 0 6.4 6.4l1.2-1.2"/>'),
    qr: S('<rect x="3" y="3" width="7" height="7" rx="1.5"/><rect x="14" y="3" width="7" height="7" rx="1.5"/><rect x="3" y="14" width="7" height="7" rx="1.5"/><path d="M14 14h3v3h-3zM20 14v.01M14 20h3M20 17v4"/>'),
    server: S('<rect x="3" y="4" width="18" height="7" rx="2"/><rect x="3" y="13" width="18" height="7" rx="2"/><path d="M7 7.5h.01M7 16.5h.01M11 7.5h6M11 16.5h6"/>'),
    cloud: S('<path d="M7 18a4.5 4.5 0 0 1-.5-9 6 6 0 0 1 11.5 1.5A3.8 3.8 0 0 1 17.5 18z"/>'),
    key: S('<circle cx="8" cy="15" r="4"/><path d="M11 12l9-9M17 6l3 3M14.5 8.5l2.5 2.5"/>'),
    image: S('<rect x="3" y="4" width="18" height="16" rx="2.5"/><circle cx="8.5" cy="9.5" r="1.6"/><path d="M21 15.5l-5-5L5 20"/>'),
    chip: S('<rect x="6" y="6" width="12" height="12" rx="2"/><path d="M9 2v4M15 2v4M9 18v4M15 18v4M2 9h4M2 15h4M18 9h4M18 15h4"/><rect x="9.5" y="9.5" width="5" height="5" rx="1" fill="currentColor" stroke="none"/>'),
    palette: S('<path d="M12 3a9 9 0 1 0 0 18c1.4 0 2-.9 2-1.9 0-1.2-1-1.6-1-2.6 0-.9.7-1.5 1.7-1.5H16a5 5 0 0 0 5-5c0-4-4-7-9-7z"/><circle cx="7.5" cy="11" r="1.1" fill="currentColor" stroke="none"/><circle cx="10.5" cy="7.3" r="1.1" fill="currentColor" stroke="none"/><circle cx="15" cy="8" r="1.1" fill="currentColor" stroke="none"/>'),
    sun: S('<circle cx="12" cy="12" r="4"/><path d="M12 2.5v2.2M12 19.3v2.2M4.2 4.2l1.6 1.6M18.2 18.2l1.6 1.6M2.5 12h2.2M19.3 12h2.2M4.2 19.8l1.6-1.6M18.2 5.8l1.6-1.6"/>'),
    moon: S('<path d="M20 14.5A8.5 8.5 0 0 1 9.5 4 8.5 8.5 0 1 0 20 14.5z"/>'),
    eye: S('<path d="M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12z"/><circle cx="12" cy="12" r="3"/>'),
    eyeOff: S('<path d="M3 3l18 18M10.6 6A9.6 9.6 0 0 1 12 5.5c6 0 9.5 6.5 9.5 6.5a17 17 0 0 1-3 3.8M6.3 7.4A16.6 16.6 0 0 0 2.5 12S6 18.5 12 18.5c1.4 0 2.7-.3 3.9-.8"/><path d="M9.9 9.9a3 3 0 0 0 4.2 4.2"/>'),
    alert: S('<path d="M12 3.5l9.5 16.5h-19z"/><path d="M12 10v4.5M12 17.3v.01"/>'),
    info: S('<circle cx="12" cy="12" r="9.5"/><path d="M12 11v5.5M12 7.5v.01"/>'),
    arrowLeft: S('<path d="M19 12H5M11 18l-6-6 6-6"/>'),
    arrowRight: S('<path d="M5 12h14M13 6l6 6-6 6"/>'),
    folder: S('<path d="M3 7a2 2 0 0 1 2-2h4l2 2.5h8a2 2 0 0 1 2 2V17a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"/>'),
    chevronRight: S('<path d="M9 5l7 7-7 7"/>'),
    up: S('<path d="M12 19V5M6 11l6-6 6 6"/>'),
    download: S('<path d="M12 4v11M7 11l5 5 5-5M5 20h14"/>'),
    clapper: S('<path d="M4 8.5h16v11a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 4 19.5z"/><path d="M3.6 8.5L5 4.2l14.5 3.2-1 3.1M9.5 4.9l2 3M14.5 6l2 3"/>'),
  };

  const MODE_LABEL = { direct: '直接播放 · 302', remux: '转封装 · 无损', transcode: '硬件转码' };
  const QLABEL = { original: '原画', '1080': '1080P', '720': '720P', '480': '480P' };
  const ENC_LABEL = { nvenc: 'NVIDIA NVENC', qsv: 'Intel QSV', amf: 'AMD AMF', videotoolbox: 'VideoToolbox', software: '软件编码 x264' };

  const fmtSize = (b) => {
    b = Number(b) || 0;
    if (b <= 0) return '0 B';
    const u = ['B', 'KB', 'MB', 'GB', 'TB', 'PB'];
    let i = 0, v = b;
    while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
    return (i === 0 ? String(v) : v.toFixed(v >= 100 ? 0 : 1)) + ' ' + u[i];
  };
  const fmtTime = (s) => {
    s = Math.max(0, Math.floor(Number(s) || 0));
    const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), ss = s % 60;
    return (h ? h + ':' : '') + String(m).padStart(2, '0') + ':' + String(ss).padStart(2, '0');
  };
  const fmtDate = (v) => {
    if (!v) return '';
    const d = new Date(v);
    if (isNaN(d.getTime())) return String(v).slice(0, 10);
    return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
  };
  const imgProxy = (u) => (u ? (u.startsWith('/') ? u : '/api/img?u=' + encodeURIComponent(u)) : '');

  async function api(url, opts = {}) {
    const o = Object.assign({}, opts);
    o.headers = Object.assign({ 'Content-Type': 'application/json' }, opts.headers || {});
    if (o.body && typeof o.body !== 'string') o.body = JSON.stringify(o.body);
    let res;
    try { res = await fetch(url, o); } catch (e) { throw new Error('无法连接服务：' + e.message); }
    let data = {};
    try { data = await res.json(); } catch (e) {}
    if (!res.ok) throw new Error(data.error || `请求失败 (HTTP ${res.status})`);
    if (data && data.ok === false && data.error) throw new Error(data.error);
    return data;
  }

  function toast(msg, kind = 'info', ms = 3600) {
    const box = $('#toasts');
    const el = document.createElement('div');
    el.className = 'toast ' + kind;
    const ico = kind === 'ok' ? ICON.check : kind === 'err' ? ICON.alert : ICON.info;
    el.innerHTML = ico + `<span>${esc(msg)}</span>`;
    box.appendChild(el);
    setTimeout(() => { el.style.transition = 'opacity .3s, transform .3s'; el.style.opacity = '0'; el.style.transform = 'translateY(6px)'; setTimeout(() => el.remove(), 320); }, ms);
  }

  function copyText(text, okMsg = '已复制到剪贴板') {
    const done = () => toast(okMsg, 'ok', 2000);
    if (navigator.clipboard && window.isSecureContext) {
      navigator.clipboard.writeText(text).then(done).catch(() => fallbackCopy(text, done));
    } else fallbackCopy(text, done);
  }
  function fallbackCopy(text, done) {
    const ta = document.createElement('textarea');
    ta.value = text; ta.style.position = 'fixed'; ta.style.opacity = '0';
    document.body.appendChild(ta); ta.select();
    try { document.execCommand('copy'); done(); } catch (e) { toast('复制失败，请手动复制', 'err'); }
    ta.remove();
  }

  function inkFor(hex) {
    const c = String(hex || '#00c8a0').replace('#', '');
    const r = parseInt(c.slice(0, 2), 16) || 0, g = parseInt(c.slice(2, 4), 16) || 0, b = parseInt(c.slice(4, 6), 16) || 0;
    const lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255;
    return lum > 0.5 ? '#05130f' : '#ffffff';
  }

  function applyUI(ui) {
    ui = ui || { theme: 'dark', accent: '#00c8a0' };
    const pref = ['dark', 'light', 'system'].includes(ui.theme) ? ui.theme : 'dark';
    const resolved = pref === 'system' ? (matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light') : pref;
    const rootEl = document.documentElement;
    rootEl.dataset.theme = resolved;
    rootEl.style.setProperty('--accent', ui.accent);
    rootEl.style.setProperty('--accent-ink', inkFor(ui.accent));
    try { localStorage.setItem('ms-ui', JSON.stringify({ theme: pref, accent: ui.accent, ink: inkFor(ui.accent) })); } catch (e) {}
    S.ui = { theme: pref, accent: ui.accent };
  }

  function emptyState(icon, title, desc, action = '') {
    return `<div class="empty-state">${icon}<div class="t">${esc(title)}</div><div class="d">${esc(desc)}</div>${action}</div>`;
  }
  function skeletonCards(n = 12) {
    return `<div class="media-grid">${Array.from({ length: n }).map(() => `<div class="sk-card"><div class="skeleton sk-poster"></div><div class="skeleton sk-line"></div><div class="skeleton sk-line short"></div></div>`).join('')}</div>`;
  }

  /* ============================================================
     Boot & shell
     ============================================================ */
  let viewCleanups = [];
  const onLeave = (fn) => viewCleanups.push(fn);
  function leaveView() {
    viewCleanups.forEach((fn) => { try { fn(); } catch (e) {} });
    viewCleanups = [];
    $('#layers').innerHTML = '';
    document.body.style.overflow = '';
  }
  function closeLayers() {
    $('#layers').innerHTML = '';
    document.body.style.overflow = '';
  }
  function closeDrawerOnly() {
    const d = $('.drawer'); if (d) d.remove();
    $$('.backdrop').forEach((b) => b.remove());
    document.body.style.overflow = '';
  }

  function sidebarFootHTML() {
    const b = S.boot;
    const logged = b.pan115 && b.pan115.hasCookie;
    const acc = b.pan115 && b.pan115.account;
    if (logged) {
      const sub = acc ? `${fmtSize(acc.spaceUse)} / ${fmtSize(acc.spaceTotal)}` : (tmdbConfigured() ? 'TMDB 已配置' : '点击查看账号');
      return `<div style="display:flex;align-items:center;gap:10px;flex:1;min-width:0">
        <span class="dot ok"></span>
        <div style="flex:1;min-width:0"><div class="t1">${esc((acc && acc.userName) || '115 已登录')}</div><div class="t2">${esc(sub)}</div></div>
      </div>`;
    }
    return `<div style="display:flex;align-items:center;gap:10px;flex:1;min-width:0">
      <span class="dot"></span>
      <div style="flex:1;min-width:0"><div class="t1">未登录 115 网盘</div><div class="t2">点击扫码登录</div></div>
    </div>`;
  }

  function renderShell() {
    const app = $('#app');
    app.innerHTML = `
      <div class="app">
        <aside class="sidebar">
          <div class="brand">
            <div class="brand-mark">M</div>
            <div><div class="brand-name">MetaStream</div><div class="brand-sub">115 影视 · 302 播放</div></div>
          </div>
          <div class="nav-section">媒体库</div>
          <nav class="nav" id="nav">
            <button class="nav-item" data-nav="discover">${ICON.compass}<span>发现</span></button>
            <button class="nav-item" data-nav="library">${ICON.library}<span>影视库</span></button>
            <button class="nav-item" data-nav="settings">${ICON.settings}<span>系统设置</span></button>
          </nav>
          <div class="sidebar-foot">
            <button class="pan-mini" id="sideFoot" data-goto="settings?tab=pan115">${sidebarFootHTML()}</button>
          </div>
        </aside>
        <div class="main">
          <header class="topbar">
            <div class="topbar-title" id="topTitle">发现</div>
            <div class="searchbox">
              ${ICON.search}
              <input id="globalSearch" type="search" placeholder="搜索电影、电视剧（TMDB + 豆瓣）" autocomplete="off" />
            </div>
            <div class="top-actions">
              <button class="icon-btn" id="themeToggle" title="切换深浅色">${ICON.moon}</button>
              <button class="icon-btn" id="settingsBtn" title="系统设置">${ICON.settings}</button>
            </div>
          </header>
          <main class="view" id="view"></main>
        </div>
      </div>`;
    $('#nav').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-nav]');
      if (btn) go(btn.dataset.nav);
    });
    $('#sideFoot').addEventListener('click', () => go('settings?tab=pan115'));
    $('#settingsBtn').addEventListener('click', () => go('settings'));
    const gs = $('#globalSearch');
    gs.addEventListener('keydown', (e) => {
      if (e.key === 'Enter') {
        const q = gs.value.trim();
        if (q) go('search?q=' + encodeURIComponent(q));
      }
    });
    $('#themeToggle').addEventListener('click', async () => {
      const cur = document.documentElement.dataset.theme;
      const next = cur === 'dark' ? 'light' : 'dark';
      applyUI({ theme: next, accent: (S.boot.ui && S.boot.ui.accent) || '#00c8a0' });
      try {
        const r = await api('/api/settings/ui', { method: 'POST', body: { theme: next, accent: (S.boot.ui && S.boot.ui.accent) || '#00c8a0' } });
        if (S.boot) S.boot.ui = r.ui;
        if (S.view === 'settings') route();
      } catch (e) { toast(e.message, 'err'); }
    });
    window.addEventListener('error', (e) => {
      const t = e.target;
      if (t && t.tagName === 'IMG') {
        t.style.visibility = 'hidden';
        if (t.closest('.acc-avatar')) t.parentNode.textContent = (t.dataset.fb || '?');
      }
    }, true);
  }

  function setActiveNav(key) {
    $$('#nav .nav-item').forEach((b) => b.classList.toggle('active', b.dataset.nav === key));
    const titles = { discover: '发现', library: '影视库', settings: '系统设置', detail: '详情', play: '播放', search: '搜索' };
    $('#topTitle').textContent = titles[key] || 'MetaStream';
    updateThemeIcon();
  }
  function updateThemeIcon() {
    const dark = document.documentElement.dataset.theme === 'dark';
    $('#themeToggle').innerHTML = dark ? ICON.sun : ICON.moon;
  }
  async function refreshBoot() {
    S.boot = await api('/api/bootstrap');
    applyUI(S.boot.ui);
    const sf = $('#sideFoot');
    if (sf) sf.innerHTML = sidebarFootHTML();
    updateThemeIcon();
  }
  const tmdbConfigured = () => !!(S.boot && (S.boot.tmdb.apiKey || S.boot.tmdb.accessToken));

  /* ============================================================
     Router
     ============================================================ */
  function parseHash() {
    const raw = location.hash.replace(/^#\/?/, '');
    const [pathPart, qs = ''] = raw.split('?');
    const segs = pathPart.split('/').filter(Boolean);
    const params = Object.fromEntries(new URLSearchParams(qs));
    const head = segs[0] || 'discover';
    if (segs[1]) params.id = decodeURIComponent(segs.slice(1).join('/'));
    return { head, params };
  }
  function go(path) {
    const target = '#/' + path;
    if (location.hash === target) route(); else location.hash = target;
  }

  async function route() {
    if (!S.boot) return;
    leaveView();
    S.view = '';
    const r = parseHash();
    const view = $('#view');
    S.view = r.head;
    const navKey = ['discover', 'library', 'settings'].includes(r.head) ? r.head : (r.head === 'detail' || r.head === 'search' ? 'discover' : r.head);
    setActiveNav(navKey === 'play' || navKey === 'detail' ? (r.head === 'play' ? 'library' : 'discover') : navKey);
    window.scrollTo({ top: 0 });
    try {
      if (r.head === 'discover') await viewDiscover(view, r);
      else if (r.head === 'detail') await viewDetail(view, r);
      else if (r.head === 'search') await viewSearch(view, r);
      else if (r.head === 'play') await viewPlayer(view, r);
      else if (r.head === 'library') await viewLibrary(view, r);
      else if (r.head === 'settings') await viewSettings(view, r);
      else go('discover');
    } catch (e) {
      view.innerHTML = emptyState(ICON.alert, '页面加载失败', e.message || String(e), `<button class="btn primary" data-goto="discover">返回发现页</button>`);
    }
  }

  // Global delegation for data-goto / data-href
  document.addEventListener('click', (e) => {
    const g = e.target.closest('[data-goto]');
    if (g) { go(g.dataset.goto); return; }
    const h = e.target.closest('[data-href]');
    if (h) { go(h.dataset.href); return; }
  });

  /* ============================================================
     Discover (MoviePilot-style)
     ============================================================ */
  function mediaCard(it) {
    const href = `detail?source=${encodeURIComponent(it.source)}&type=${encodeURIComponent(it.mediaType)}&id=${encodeURIComponent(it.id)}`;
    const sub = [it.year || (it.date ? String(it.date).slice(0, 4) : ''), it.mediaType === 'tv' ? '剧集' : '电影', it.source === 'douban' ? '豆瓣' : 'TMDB'].filter(Boolean).join(' · ');
    return `<div class="media-card" data-href="${esc(href)}">
      <div class="card-poster">
        ${it.poster ? `<img src="${esc(it.poster)}" loading="lazy" alt="${esc(it.title)}">` : `<div class="ph">${ICON.film}</div>`}
        ${it.vote > 0 ? `<span class="card-rating">${ICON.star}${Number(it.vote).toFixed(1)}</span>` : ''}
        ${it.mediaType === 'tv' ? '<span class="card-flag">剧集</span>' : ''}
        <div class="card-overlay">
          <div class="ov-meta"><span>${esc(sub)}</span></div>
          <div class="ov-overview">${esc(it.overview || '暂无简介，点击查看详情并查找 115 资源')}</div>
          <div class="ov-cta">${ICON.play} 查看详情 / 找 115 资源</div>
        </div>
      </div>
      <div class="card-title" title="${esc(it.title)}">${esc(it.title)}</div>
      <div class="card-sub">${esc(sub)}</div>
    </div>`;
  }

  const DEFAULT_DISC = () => ({ source: 'tmdb', type: 'movie', category: 'all', year: '', sort: '', genre: '', region: '', rating: '', page: 1, items: [], totalPages: 1, total: 0, loading: false, error: '', reqId: 0, loaded: false });

  function catListFor(D) {
    const m = S.meta || {};
    if (D.source === 'douban') return (m.douban && m.douban[D.type]) || [];
    return (m.tmdb && m.tmdb[D.type]) || [];
  }
  function currentCatLabel(D) {
    const c = catListFor(D).find((x) => x.key === D.category);
    return c ? c.label : '全部';
  }

  function filterPanelHTML(D) {
    const meta = S.meta || {};
    const cats = catListFor(D);
    const sel = (id, label, opts, val) => `<div class="filter-row"><div class="fl">${label}</div><select class="select" data-f="${id}">${opts.map((o) => `<option value="${esc(o.key)}" ${String(o.key) === String(val) ? 'selected' : ''}>${esc(o.label)}</option>`).join('')}</select></div>`;
    let html = `
      <div class="filter-block">
        <div class="fb-title">媒体类型</div>
        <div class="seg">
          <button data-k="type" data-v="movie" class="${D.type === 'movie' ? 'active' : ''}">${ICON.film} 电影</button>
          <button data-k="type" data-v="tv" class="${D.type === 'tv' ? 'active' : ''}">${ICON.clapper} 电视剧</button>
        </div>
      </div>
      <div class="filter-block">
        <div class="fb-title">数据来源</div>
        <div class="seg">
          <button data-k="source" data-v="tmdb" class="${D.source === 'tmdb' ? 'active' : ''}">TMDB</button>
          <button data-k="source" data-v="douban" class="${D.source === 'douban' ? 'active' : ''}">豆瓣</button>
        </div>
      </div>
      <div class="filter-block">
        <div class="fb-title">分类</div>
        <div class="cat-list">
          ${cats.map((c) => `<button class="cat-item ${D.category === c.key ? 'active' : ''}" data-cat="${esc(c.key)}"><span>${esc(c.label)}</span><span class="arrow">${ICON.chevronRight}</span></button>`).join('')}
        </div>
      </div>`;
    if (D.source === 'tmdb') {
      html += `<div class="filter-block tmdb-filters">
        <div class="fb-title">筛选</div>
        ${sel('year', '年度', meta.years || [{ key: '', label: '全部年度' }], D.year)}
        ${sel('genre', '类型', [{ key: '', label: '全部类型' }].concat((meta.genres && meta.genres[D.type]) || []), D.genre)}
        ${sel('region', '地区', meta.regions || [{ key: '', label: '全部地区' }], D.region)}
        ${sel('rating', '评分', meta.ratings || [{ key: '', label: '不限评分' }], D.rating)}
        ${sel('sort', '排序', (meta.sorts && meta.sorts[D.type]) || [{ key: '', label: '热度降序' }], D.sort)}
        <button class="link-btn" id="resetFilters">重置筛选</button>
      </div>`;
    } else {
      html += `<div class="filter-block"><button class="link-btn" id="resetFilters">切换来源 / 重置</button><div class="hint" style="font-size:11.5px;color:var(--muted);padding:0 6px;line-height:1.6">豆瓣数据直连，不走代理。</div></div>`;
    }
    return html;
  }

  async function viewDiscover(view) {
    if (!S.disc) S.disc = DEFAULT_DISC();
    const D = S.disc;
    view.innerHTML = `
      <div class="discover-layout fade-in">
        <aside class="filter-panel" id="filterPanel">${filterPanelHTML(D)}</aside>
        <section style="min-width:0">
          <div id="resultsHead"></div>
          <div id="grid"></div>
          <div class="load-more" id="loadMore"></div>
        </section>
      </div>`;
    const panel = $('#filterPanel');
    const gridHost = $('#grid');
    const loadMore = $('#loadMore');

    function repaint() {
      panel.innerHTML = filterPanelHTML(D);
      renderResults();
    }
    function renderResults() {
      const head = $('#resultsHead');
      const subParts = [`${D.source === 'douban' ? '豆瓣' : 'TMDB'} · ${D.type === 'movie' ? '电影' : '电视剧'} · ${currentCatLabel(D)}`];
      if (D.source === 'tmdb') {
        const meta = S.meta || {};
        const y = (meta.years || []).find((x) => x.key === D.year);
        const g = [{ key: '', label: '' }].concat((meta.genres && meta.genres[D.type]) || []).find((x) => x.key === D.genre);
        const r = (meta.ratings || []).find((x) => x.key === D.rating);
        if (D.year && y) subParts.push(y.label);
        if (D.genre && g && g.label) subParts.push(g.label);
        if (D.rating && r) subParts.push(r.label);
      }
      head.innerHTML = `<div class="results-head">
        <h2>${esc(currentCatLabel(D))} <span style="font-weight:500;font-size:13px;color:var(--muted)">· ${D.type === 'movie' ? '电影' : '电视剧'}</span></h2>
        <span class="sub">${esc(subParts.join(' / '))}</span>
        <span class="spacer"></span>
        <span class="badge ${D.source === 'douban' ? 'warn' : 'blue'}">${D.source === 'douban' ? '豆瓣直连' : 'TMDB 代理'}</span>
      </div>`;
      if (D.loading && D.items.length === 0) {
        gridHost.innerHTML = skeletonCards(12);
        loadMore.innerHTML = '';
        return;
      }
      if (D.error) {
        let action = '';
        if (D.needsTmdb) action = `<button class="btn primary" data-goto="settings?tab=tmdb">${ICON.key} 去配置 TMDB 代理与 Key</button>`;
        else if (D.needsJy) action = `<button class="btn primary" data-goto="settings?tab=jying">${ICON.key} 去配置聚影 API Key</button>`;
        else action = `<button class="btn" id="retryLoad">${ICON.refresh} 重试</button>`;
        gridHost.innerHTML = emptyState(ICON.alert, D.errorTitle || '加载失败', D.error, action);
        loadMore.innerHTML = '';
        const rl = $('#retryLoad'); if (rl) rl.addEventListener('click', () => loadDiscover(true));
        return;
      }
      if (D.items.length === 0) {
        gridHost.innerHTML = emptyState(ICON.film, '暂无内容', '换个分类或筛选条件试试。');
        loadMore.innerHTML = '';
        return;
      }
      gridHost.innerHTML = `<div class="media-grid">${D.items.map(mediaCard).join('')}</div>`;
      if (D.page < D.totalPages) {
        loadMore.innerHTML = `<button class="btn" id="btnMore" ${D.loading ? 'disabled' : ''}>${D.loading ? '加载中…' : '加载更多'}</button>`;
        $('#btnMore').addEventListener('click', () => loadDiscover(false));
      } else {
        loadMore.innerHTML = `<div style="font-size:12.5px;color:var(--muted);padding:8px">已加载全部 ${D.items.length} 条</div>`;
      }
    }

    async function loadDiscover(reset) {
      if (D.loading) return;
      if (reset) { D.page = 1; D.items = []; D.error = ''; D.needsTmdb = false; D.needsJy = false; }
      if (D.source === 'tmdb' && !tmdbConfigured()) {
        D.error = 'TMDB 在国内网络需要先配置专用代理与 API Key（访问令牌）。配置完成后即可使用 TMDB 发现页；豆瓣来源可直接使用。';
        D.errorTitle = '尚未配置 TMDB';
        D.needsTmdb = true;
        D.loaded = true;
        renderResults();
        return;
      }
      D.loading = true;
      D.reqId++;
      const rid = D.reqId;
      renderResults();
      const qs = new URLSearchParams({ source: D.source, type: D.type, category: D.category, page: String(D.page) });
      if (D.source === 'tmdb') {
        ['year', 'sort', 'genre', 'region', 'rating'].forEach((k) => { if (D[k]) qs.set(k, D[k]); });
      }
      try {
        const data = await api('/api/discover?' + qs.toString());
        if (rid !== D.reqId) return;
        D.items = reset ? (data.items || []) : D.items.concat(data.items || []);
        D.totalPages = data.totalPages || 1;
        D.total = data.total || D.items.length;
        D.error = '';
      } catch (e) {
        if (rid !== D.reqId) return;
        D.error = e.message || String(e);
        D.errorTitle = '加载失败';
        if (/TMDB|代理|Key|令牌/i.test(D.error)) D.needsTmdb = true;
      }
      D.loading = false;
      D.loaded = true;
      renderResults();
    }

    panel.addEventListener('click', (e) => {
      const seg = e.target.closest('[data-k]');
      if (seg) {
        const k = seg.dataset.k, v = seg.dataset.v;
        if (D[k] === v) return;
        D[k] = v;
        if (k === 'type') { D.category = 'all'; D.genre = ''; D.year = ''; D.region = ''; D.rating = ''; }
        D.page = 1; D.items = []; D.error = ''; D.loaded = false;
        repaint();
        loadDiscover(true);
        return;
      }
      const cat = e.target.closest('[data-cat]');
      if (cat) {
        if (D.category === cat.dataset.cat && D.loaded) return;
        D.category = cat.dataset.cat;
        D.page = 1; D.items = []; D.error = '';
        repaint();
        loadDiscover(true);
        return;
      }
      if (e.target.closest('#resetFilters')) {
        ['year', 'sort', 'genre', 'region', 'rating'].forEach((k) => { D[k] = ''; });
        if (D.source === 'douban') { D.source = 'tmdb'; D.category = 'all'; D.type = 'movie'; }
        D.page = 1; D.items = []; D.error = '';
        repaint();
        loadDiscover(true);
      }
    });
    panel.addEventListener('change', (e) => {
      const sel = e.target.closest('[data-f]');
      if (!sel) return;
      D[sel.dataset.f] = sel.value;
      if (sel.dataset.f === 'sort' && sel.value === 'vote_average.desc' && !D.rating) { /* fine */ }
      D.page = 1; D.items = []; D.error = '';
      loadDiscover(true);
    });
    gridHost.addEventListener('click', (e) => {
      const card = e.target.closest('[data-href]');
      if (card) go(card.dataset.href);
    });

    if (!D.loaded) await loadDiscover(true);
    else if (D.error) renderResults();
    else if (D.items.length === 0) await loadDiscover(true);
    else repaint();
  }

  /* ============================================================
     Detail
     ============================================================ */
  async function viewDetail(view, r) {
    const source = r.params.source || 'tmdb', type = r.params.type || 'movie', id = r.params.id;
    if (!id) { view.innerHTML = emptyState(ICON.alert, '参数缺失', '缺少影片 ID'); return; }
    view.innerHTML = `<div class="detail-wrap"><div class="skeleton" style="height:330px;border-radius:18px"></div>${skeletonCards(6)}</div>`;
    let d;
    try {
      d = await api(`/api/detail?source=${encodeURIComponent(source)}&type=${encodeURIComponent(type)}&id=${encodeURIComponent(id)}`);
    } catch (e) {
      let action = '';
      if (/TMDB|代理|Key|令牌/i.test(e.message)) action = `<button class="btn primary" data-goto="settings?tab=tmdb">去配置 TMDB</button>`;
      view.innerHTML = emptyState(ICON.alert, '获取详情失败', e.message, action);
      return;
    }
    const meta = [];
    if (d.vote > 0) meta.push(`<span class="score">${ICON.star}${Number(d.vote).toFixed(1)}${d.voteCount ? `<small>${Number(d.voteCount).toLocaleString()} 人评价</small>` : ''}</span>`);
    if (d.year) meta.push(`<span class="badge">${esc(d.year)}</span>`);
    if (d.date && d.date !== d.year) meta.push(`<span class="badge">${esc(d.date)}</span>`);
    if (d.runtime) meta.push(`<span class="badge">${d.runtime} 分钟</span>`);
    if (d.episodes) meta.push(`<span class="badge">共 ${d.episodes} 集</span>`);
    if (d.seasons && d.seasons.length) meta.push(`<span class="badge">${d.seasons.length} 季</span>`);
    (d.countries || []).slice(0, 3).forEach((c) => meta.push(`<span class="badge">${esc(c)}</span>`));
    (d.genres || []).forEach((g) => meta.push(`<span class="badge accent">${esc(g)}</span>`));
    meta.push(`<span class="badge ${d.source === 'douban' ? 'warn' : 'blue'}">${d.source === 'douban' ? '豆瓣' : 'TMDB'}</span>`);

    let html = `<div class="detail-wrap fade-in">
      <div class="hero" style="${d.backdrop || d.poster ? `background-image:url('${esc(d.backdrop || d.poster)}')` : ''}">
        <div class="hero-inner">
          <div class="hero-poster">${d.poster ? `<img src="${esc(d.poster)}" alt="${esc(d.title)}">` : `<div class="ph" style="height:100%;display:grid;place-items:center">${ICON.film}</div>`}</div>
          <div class="hero-info">
            <h1>${esc(d.title)}</h1>
            ${d.original && d.original !== d.title ? `<div class="orig">${esc(d.original)}</div>` : ''}
            <div class="hero-meta">${meta.join('')}</div>
            ${d.tagline ? `<div class="orig" style="color:var(--accent)">“${esc(d.tagline)}”</div>` : ''}
            <div class="hero-overview">${esc(d.overview || '暂无简介')}</div>
            ${(d.directors && d.directors.length) ? `<div class="orig">导演：${esc(d.directors.join(' / '))}</div>` : ''}
            <div class="hero-actions">
              <button class="btn primary lg" id="btnFind">${ICON.search} 查找 115 资源</button>
              <a class="btn lg ghost" href="https://www.jying.top/" target="_blank" rel="noreferrer">${ICON.link} 聚影站点</a>
              <button class="btn lg ghost" id="btnBack">${ICON.arrowLeft} 返回</button>
            </div>
          </div>
        </div>
      </div>`;
    if (d.cast && d.cast.length) {
      html += `<section><h3 class="section-title">演员阵容</h3><div class="cast-scroll">${d.cast.map((c) => `<div class="cast-item">
        <div class="avatar">${c.profile ? `<img src="${esc(c.profile)}" loading="lazy" alt="">` : esc((c.name || '?').slice(0, 1))}</div>
        <div class="n">${esc(c.name)}</div><div class="r">${esc(c.character || '')}</div></div>`).join('')}</div></section>`;
    }
    if (d.similar && d.similar.length) {
      html += `<section><h3 class="section-title">相似推荐</h3><div class="media-grid">${d.similar.map(mediaCard).join('')}</div></section>`;
    }
    html += `</div>`;
    view.innerHTML = html;
    $('#btnFind').addEventListener('click', () => openResourceDrawer(d));
    $('#btnBack').addEventListener('click', () => (history.length > 1 ? history.back() : go('discover')));
  }

  /* ============================================================
     Resource drawer + transfer
     ============================================================ */
  const candTypeLabel = (t) => ({ movie: '电影', tv: '剧集', anime: '动画', doc: '纪录', other: '其他' }[t] || t || '影片');

  function resourceItemHTML(r, c) {
    const metaBits = [];
    if (r.added_at) metaBits.push(`<span>收录 ${esc(fmtDate(r.added_at))}</span>`);
    if (r.added_by) metaBits.push(`<span>by ${esc(r.added_by)}</span>`);
    if (r.extraction_code) metaBits.push(`<span>提取码 ${esc(r.extraction_code)}</span>`);
    return `<div class="res-item">
      <div class="rt">
        <span class="badge accent">${ICON.cloud} 115 网盘</span>
        ${r.resource_type_display ? `<span class="badge">${esc(r.resource_type_display)}</span>` : ''}
        ${r.file_size ? `<span class="badge">${esc(r.file_size)}</span>` : ''}
        <span class="badge blue">匹配度 ${Math.round(c.score)}</span>
      </div>
      <div class="desc">${esc(r.description || '115 分享资源')}</div>
      <div class="meta">${metaBits.join('')}</div>
      <div class="actions">
        <span class="link">${esc(r.share_link)}</span>
        <button class="btn sm ghost" data-copy="${esc(r.share_link)}">${ICON.copy} 复制</button>
        <button class="btn sm primary" data-transfer="1" data-link="${esc(r.share_link)}" data-code="${esc(r.extraction_code || '')}" data-rid="${esc(r.id)}" data-desc="${esc(r.description || '')}">${ICON.play} 转存并播放</button>
      </div>
    </div>`;
  }

  async function openResourceDrawer(d) {
    document.body.style.overflow = 'hidden';
    const layers = $('#layers');
    layers.innerHTML = `<div class="backdrop" data-close="1"></div>
      <aside class="drawer" role="dialog" aria-label="115 资源">
        <div class="drawer-head">
          <div style="flex:1;min-width:0"><h3 style="margin:0">115 资源 · ${esc(d.title)}</h3>
          <div style="font-size:12px;color:var(--muted);margin-top:2px">${esc(d.year || '')} · 通过聚影（jying.top）仅筛选 115 分享，转存后自动生成 STRM</div></div>
          <button class="icon-btn" data-close="1" title="关闭">${ICON.x}</button>
        </div>
        <div class="drawer-body" id="drawerBody">
          <div class="empty-state" style="padding:40px 16px;border:none;background:transparent"><div class="spinner" style="border-color:var(--border);border-top-color:var(--accent)"></div><div class="t">正在聚影检索 115 资源…</div><div class="d">按片名 + 年份匹配，只保留 115 网盘分享</div></div>
        </div>
      </aside>`;
    layers.onclick = (e) => {
      if (e.target.closest('[data-close]')) { closeLayers(); return; }
      const cp = e.target.closest('[data-copy]');
      if (cp) { copyText(cp.dataset.copy, '分享链接已复制'); return; }
      const tr = e.target.closest('[data-transfer]');
      if (tr) { doTransfer(tr, d); return; }
      const pl = e.target.closest('[data-play]');
      if (pl) { closeLayers(); go('play/' + pl.dataset.play); return; }
    };
    const body = $('#drawerBody');
    try {
      const res = await api('/api/resources/find', {
        method: 'POST',
        body: {
          title: d.title,
          originalTitle: d.original || '',
          year: parseInt(d.year || '0', 10) || 0,
          tmdbId: d.source === 'tmdb' ? (parseInt(d.id, 10) || 0) : 0,
          mediaType: d.mediaType,
        },
      });
      if (!res.candidates || !res.candidates.length) {
        body.innerHTML = emptyState(ICON.search, '聚影暂未收录该片',
          '已按片名与年份在聚影检索，没有找到匹配条目。可以稍后重试，或前往聚影站点反馈求片。',
          `<a class="btn" href="https://www.jying.top/" target="_blank" rel="noreferrer">${ICON.link} 打开聚影</a>`);
        return;
      }
      const with115 = res.candidates.filter((c) => c.total115 > 0).length;
      let html = `<div class="kv-line">
        <span class="badge accent">${ICON.cloud} 命中 ${res.candidates.length} 个条目</span>
        <span class="badge ${with115 ? 'ok' : 'warn'}">${with115} 个含 115 分享</span>
        <span style="font-size:12px">搜索词：<code>${esc(res.query || d.title)}</code></span>
      </div>`;
      html += res.candidates.map((c) => {
        const m = c.movie;
        const resHtml = (c.resources && c.resources.length)
          ? c.resources.map((r) => resourceItemHTML(r, c)).join('')
          : `<div style="padding:12px 14px;color:var(--muted);font-size:12.5px">该条目下暂无 115 分享${c.allCount ? `（共 ${c.allCount} 条其他网盘资源，已过滤）` : ''}</div>`;
        return `<div class="cand">
          <div class="cand-head">
            ${m.cover ? `<img src="${esc(m.cover)}" style="width:40px;height:56px;border-radius:7px;object-fit:cover;flex:none" alt="">` : ''}
            <div style="flex:1;min-width:0">
              <div class="ct">${esc(m.title)} ${m.release_year ? `<span style="color:var(--muted);font-weight:500">(${m.release_year})</span>` : ''}</div>
              <div style="font-size:11.5px;color:var(--muted)">聚影 #${m.id} · ${candTypeLabel(m.movie_type)}${m.region ? ' · ' + esc(m.region) : ''} · 匹配度 ${Math.round(c.score)}</div>
            </div>
            <span class="badge ${c.total115 ? 'accent' : ''}">${c.total115 ? c.total115 + ' 条 115' : '无 115'}</span>
          </div>
          ${resHtml}
        </div>`;
      }).join('');
      body.innerHTML = html;
    } catch (e) {
      const needKey = /API Key|聚影/i.test(e.message);
      body.innerHTML = emptyState(ICON.alert, '检索失败', e.message,
        needKey ? `<button class="btn primary" data-goto="settings?tab=jying">${ICON.key} 去配置聚影 API Key</button>` : `<button class="btn" data-goto="settings?tab=jying">检查设置</button>`);
    }
  }

  async function doTransfer(btn, d) {
    const old = btn.innerHTML;
    btn.disabled = true;
    btn.innerHTML = '转存中…';
    try {
      const res = await api('/api/transfer', {
        method: 'POST',
        body: {
          shareLink: btn.dataset.link,
          receiveCode: btn.dataset.code || '',
          title: d.title,
          poster: d.poster || '',
          backdrop: d.backdrop || '',
          mediaType: d.mediaType,
          tmdbId: d.source === 'tmdb' ? (parseInt(d.id, 10) || 0) : 0,
          season: d.mediaType === 'tv' ? 1 : 0,
          episode: 0,
          resourceId: parseInt(btn.dataset.rid, 10) || 0,
          resourceDesc: btn.dataset.desc || '',
        },
      });
      showTransferResult(res, d);
    } catch (e) {
      toast(e.message, 'err', 5200);
      btn.disabled = false;
      btn.innerHTML = old;
    }
  }

  function showTransferResult(res, d) {
    const items = res.items || [];
    const mount = (S.boot && S.boot.mount) || 'MetaStream';
    document.body.style.overflow = 'hidden';
    $('#layers').innerHTML = `<div class="backdrop" data-close="1"></div>
      <div class="modal" role="dialog" aria-label="转存结果">
        <div class="modal-head">
          <div style="width:36px;height:36px;border-radius:10px;display:grid;place-items:center;background:color-mix(in srgb,var(--ok) 16%,transparent);color:var(--ok);flex:none">${ICON.check}</div>
          <div style="flex:1;min-width:0"><h3>转存成功 · 已生成 STRM</h3>
          <div style="font-size:12px;color:var(--muted)">115 目录 <code>/${esc(mount)}/${esc(res.folder)}</code> · ${items.length} 个视频文件</div></div>
          <button class="icon-btn" data-close="1">${ICON.x}</button>
        </div>
        <div class="modal-body">
          ${items.map((it) => `<div class="file-row">
            <div class="fi">${ICON.play}</div>
            <div style="flex:1;min-width:0">
              <div class="fn">${esc(it.fileName)}</div>
              <div class="fs">${fmtSize(it.size)}${it.season || it.episode ? ` · S${String(it.season || 0).padStart(2, '0')}E${String(it.episode || 0).padStart(2, '0')}` : ''}${it.strmPath ? ` · STRM 已写入` : ''}</div>
              ${it.strmPath ? `<div class="strm">${esc(it.strmPath)}</div>` : ''}
            </div>
            <button class="btn sm primary" data-play="${esc(it.id)}">${ICON.play} 播放</button>
          </div>`).join('')}
        </div>
        <div class="modal-foot">
          <button class="btn ghost" data-close="1">稍后再看</button>
          ${items.length ? `<button class="btn primary" id="playFirst">${ICON.play} 立即播放</button>` : ''}
        </div>
      </div>`;
    const layers = $('#layers');
    layers.onclick = (e) => {
      if (e.target.closest('[data-close]')) { closeLayers(); return; }
      const p = e.target.closest('[data-play]');
      if (p) { closeLayers(); go('play/' + p.dataset.play); return; }
      if (e.target.closest('#playFirst')) { closeLayers(); go('play/' + items[0].id); }
    };
  }

  /* ============================================================
     Search
     ============================================================ */
  async function viewSearch(view, r) {
    const q = (r.params.q || '').trim();
    const gs = $('#globalSearch');
    if (gs) gs.value = q;
    if (!q) {
      view.innerHTML = emptyState(ICON.search, '输入关键词开始搜索', '支持 TMDB（经代理）与豆瓣直连，两边结果会同时展示。');
      return;
    }
    view.innerHTML = `<div class="fade-in"><div class="results-head"><h2>搜索 “${esc(q)}”</h2><span class="spacer"></span></div>${skeletonCards(8)}</div>`;
    let res;
    try { res = await api('/api/search?q=' + encodeURIComponent(q)); }
    catch (e) { view.innerHTML = emptyState(ICON.alert, '搜索失败', e.message); return; }
    const tm = res.tmdb || {}, db = res.douban || {};
    const sec = (title, badgeCls, badgeText, data, err, hint) => {
      const items = data.items || [];
      let inner;
      if (err) inner = emptyState(ICON.alert, title + ' 不可用', err, hint || '');
      else if (!items.length) inner = emptyState(ICON.search, title + ' 无结果', '换一个关键词试试。');
      else inner = `<div class="media-grid">${items.map(mediaCard).join('')}</div>`;
      return `<section style="margin-bottom:30px">
        <div class="results-head"><h2 style="font-size:17px">${esc(title)}</h2><span class="badge ${badgeCls}">${badgeText}</span></div>
        ${inner}
      </section>`;
    };
    view.innerHTML = `<div class="fade-in">
      ${sec('TMDB 结果', 'blue', 'Tmdb', tm, tm.error, `<button class="btn primary" data-goto="settings?tab=tmdb">配置 TMDB</button>`)}
      ${sec('豆瓣结果', 'warn', '豆瓣直连', db, db.error, '')}
    </div>`;
  }

  /* ============================================================
     Player
     ============================================================ */
  function probeDesc(p) {
    if (!p || !p.video) return '未知';
    const v = p.video;
    const codec = (v.codecName || '').toUpperCase();
    const res = v.width && v.height ? `${v.width}×${v.height}` : '';
    const deep = v.bitDepth >= 10 || /10|12/.test(String(v.pixFmt || '')) ? ' 10bit' : '';
    const fps = v.fps ? ` ${Math.round(v.fps)}fps` : '';
    return `${codec}${deep} · ${res}${fps}`.trim();
  }
  function audioDescOf(p) {
    if (!p || !p.audios || !p.audios.length) return '无音频';
    return p.audios.slice(0, 2).map((a) => `${(a.codecName || '').toUpperCase()} ${a.channels || '?'} 声道${a.channelLayout ? ' (' + a.channelLayout + ')' : ''}`).join(' / ');
  }

  async function viewPlayer(view, r) {
    const id = r.params.id;
    if (!id) { view.innerHTML = emptyState(ICON.alert, '参数缺失', '缺少播放 ID'); return; }
    view.innerHTML = `<div class="player-wrap"><div class="skeleton" style="height:440px;border-radius:16px"></div></div>`;
    let info = null, video = null, quality = (S.boot.play && S.boot.play.quality) || '1080';
    let streamKind = '', timers = [], encOverride = '';
    let totalDuration = 0, seekBase = 0, dragging = false;
    const clearTimers = () => { timers.forEach((t) => clearInterval(t)); timers = []; };
    // Fragmented MP4 piped to the browser reports duration=0 and cannot seek
    // beyond buffered data, so we track the real duration from ffprobe and the
    // offset of the current stream (-ss) ourselves.
    const displayTime = () => (streamKind === 'stream' ? seekBase : 0) + (video ? (video.currentTime || 0) : 0);
    const updateControls = () => {
      const seek = $('#pSeek'), label = $('#pTime'), btn = $('#pToggle');
      if (!video || !seek || !label) return;
      const pos = Math.min(displayTime(), totalDuration || Infinity);
      if (!dragging) seek.value = String(Math.floor(pos));
      seek.style.setProperty('--pct', (totalDuration > 0 ? Math.min(100, (pos / totalDuration) * 100) : 0) + '%');
      label.textContent = fmtTime(pos) + ' / ' + (totalDuration > 0 ? fmtTime(totalDuration) : '--:--');
      if (btn) btn.innerHTML = video.paused ? ICON.play : ICON.pause;
    };
    const saveProgress = (beacon) => {
      if (!video || !info) return;
      const pos = Math.floor(displayTime());
      const dur = Math.floor(totalDuration || info.duration || 0);
      if (pos < 1 && !info.position) return;
      const payload = JSON.stringify({ pos, duration: dur });
      if (beacon && navigator.sendBeacon) {
        try { navigator.sendBeacon(`/api/library/${encodeURIComponent(id)}/progress`, new Blob([payload], { type: 'application/json' })); return; } catch (e) {}
      }
      fetch(`/api/library/${encodeURIComponent(id)}/progress`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: payload, keepalive: true }).catch(() => {});
    };
    onLeave(() => {
      clearTimers();
      if (video) {
        try { saveProgress(true); } catch (e) {}
        try { video.pause(); video.removeAttribute('src'); video.load(); } catch (e) {}
      }
    });
    window.addEventListener('beforeunload', () => saveProgress(true));

    let tries = 0;
    async function loadInfo() {
      info = await api(`/api/play/${encodeURIComponent(id)}/info`);
      totalDuration = Number(info.duration) || 0;
      render();
    }
    function overlayHTML(kind, title, desc, extra = '') {
      const icon = kind === 'spin' ? `<div class="spinner"></div>` : kind === 'err' ? `<div style="width:44px;height:44px;color:#ff8a95">${ICON.alert}</div>` : '';
      return `${icon}<div class="po-title">${esc(title)}</div><div class="po-desc">${esc(desc)}</div>${extra}`;
    }
    function setOverlay(html) {
      const ov = $('#overlay'); if (!ov) return;
      if (!html) { ov.style.display = 'none'; ov.innerHTML = ''; } else { ov.style.display = 'flex'; ov.innerHTML = html; }
    }

    function render() {
      const m = info.mode;
      view.innerHTML = `<div class="player-wrap fade-in">
        <div class="player-head">
          <button class="btn ghost sm" id="pBack">${ICON.arrowLeft} 返回</button>
          <div class="pt">
            <h1>${esc(info.title)}${info.season || info.episode ? `<span style="color:var(--muted);font-weight:600;font-size:13px;margin-left:6px">S${String(info.season || 0).padStart(2, '0')}E${String(info.episode || 0).padStart(2, '0')}</span>` : ''}</h1>
            <div class="pf">${esc(info.fileName)} · ${fmtSize(info.size)}</div>
          </div>
          <span class="badge accent">${esc(MODE_LABEL[m] || m)}</span>
          ${m !== 'direct' ? `<span class="badge blue">${esc(info.encoderLabel || ENC_LABEL[info.encoder] || info.encoder)}</span>` : `<span class="badge ok">115 CDN 302</span>`}
          ${info.iso ? '<span class="badge warn">ISO</span>' : ''}
        </div>
        <div class="player-stage" id="pStage">
          <video id="video" playsinline preload="metadata"></video>
          <div class="player-overlay" id="overlay"></div>
          <div class="player-controls">
            <button class="pc-btn" id="pToggle" title="播放 / 暂停">${ICON.play}</button>
            <input type="range" id="pSeek" min="0" max="${Math.max(1, Math.floor(totalDuration))}" step="1" value="0" aria-label="播放进度">
            <span class="pc-time" id="pTime">00:00 / ${totalDuration > 0 ? fmtTime(totalDuration) : '--:--'}</span>
            <button class="pc-btn" id="pFull" title="全屏">${ICON.fullscreen}</button>
          </div>
        </div>
        <div class="player-bar">
          <button class="btn sm" id="pRestart">${ICON.refresh} 从头播放</button>
          <span class="badge" style="height:32px;gap:6px;padding-left:10px">画质
            <select id="pQuality" class="select" style="height:26px;width:auto;padding:0 24px 0 6px;border-radius:7px;font-size:12px;background-color:var(--panel-3)">
              ${['original', '1080', '720', '480'].map((v) => `<option value="${v}" ${v === quality ? 'selected' : ''}>${QLABEL[v]}</option>`).join('')}
            </select>
          </span>
          <span class="spacer"></span>
          <button class="btn sm ghost" id="pCopy">${ICON.copy} 复制播放地址</button>
        </div>
        <div class="info-grid">
          <div class="info-cell" style="grid-column:span 2"><div class="k">播放策略</div><div class="v" style="font-weight:560;font-size:13px">${esc(info.reason || '')}</div></div>
          <div class="info-cell"><div class="k">视频流</div><div class="v">${esc(probeDesc(info.probe))}</div></div>
          <div class="info-cell"><div class="k">音频流</div><div class="v">${esc(audioDescOf(info.probe))}</div></div>
          <div class="info-cell"><div class="k">STRM 文件</div><div class="v" style="font-size:12px;font-weight:500;word-break:break-all">${info.strm ? esc(info.strm) : '未生成（可在影视库中补生成）'}</div></div>
        </div>
      </div>`;
      video = $('#video');
      const seek = $('#pSeek');
      $('#pBack').addEventListener('click', () => (history.length > 1 ? history.back() : go('library')));
      $('#pRestart').addEventListener('click', () => { encOverride = ''; seekTo(0); });
      $('#pQuality').addEventListener('change', (e) => {
        quality = e.target.value;
        const at = Math.floor(displayTime());
        toast('画质已切换为 ' + QLABEL[quality] + '，从 ' + fmtTime(at) + ' 继续', 'info', 2000);
        startPlayback(at);
      });
      $('#pCopy').addEventListener('click', () => {
        const u = streamKind === 'direct' || (streamKind === '' && info.mode === 'direct')
          ? location.origin + info.directUrl
          : location.origin + info.streamUrl + '?t=' + Math.floor(seekBase) + '&q=' + quality + '&mode=' + (info.mode === 'direct' ? 'remux' : info.mode);
        copyText(u, '播放地址已复制');
      });
      $('#pToggle').addEventListener('click', () => {
        if (!video.src) { startPlayback(0); return; }
        if (video.paused) video.play().catch(() => {}); else video.pause();
      });
      $('#pFull').addEventListener('click', () => {
        const st = $('#pStage');
        if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
        else if (st && st.requestFullscreen) st.requestFullscreen().catch(() => {});
      });
      seek.addEventListener('input', () => {
        dragging = true;
        $('#pTime').textContent = fmtTime(Number(seek.value)) + ' / ' + (totalDuration > 0 ? fmtTime(totalDuration) : '--:--');
        seek.style.setProperty('--pct', (totalDuration > 0 ? (Number(seek.value) / totalDuration) * 100 : 0) + '%');
      });
      seek.addEventListener('change', () => {
        dragging = false;
        seekTo(Number(seek.value));
      });
      const onKey = (e) => {
        if (e.target && /INPUT|SELECT|TEXTAREA/.test(e.target.tagName)) return;
        if (e.code === 'Space') { e.preventDefault(); $('#pToggle').click(); }
        else if (e.code === 'ArrowRight') { e.preventDefault(); seekTo(Math.min(totalDuration || Infinity, displayTime() + 10)); }
        else if (e.code === 'ArrowLeft') { e.preventDefault(); seekTo(Math.max(0, displayTime() - 10)); }
      };
      window.addEventListener('keydown', onKey);
      onLeave(() => window.removeEventListener('keydown', onKey));
      video.addEventListener('loadeddata', () => { if (streamKind !== 'stream') setOverlay(''); updateControls(); });
      video.addEventListener('canplay', () => { if (streamKind !== 'stream') setOverlay(''); updateControls(); });
      video.addEventListener('playing', () => { setOverlay(''); updateControls(); });
      video.addEventListener('play', updateControls);
      video.addEventListener('pause', () => { saveProgress(false); updateControls(); });
      video.addEventListener('timeupdate', updateControls);
      video.addEventListener('waiting', () => { if (video && !video.paused && video.readyState < 3) setOverlay(overlayHTML('spin', '缓冲中…', streamKind === 'stream' ? '服务器正在转换并传输数据流' : '')); });
      video.addEventListener('error', onVideoError);
      video.addEventListener('ended', () => { saveProgress(false); updateControls(); });
      const tick = setInterval(updateControls, 500);
      timers.push(tick);
    }

    // Seek to an absolute position in seconds. For streamed fMP4 we restart
    // ffmpeg with -ss at that timestamp; for 302/proxy we set currentTime.
    function seekTo(sec) {
      if (!video || !info) return;
      const target = Math.max(0, Math.min(Number(sec) || 0, totalDuration || Infinity));
      if (streamKind === 'direct' || streamKind === 'proxy') {
        try { video.currentTime = target; video.play().catch(() => {}); } catch (e) { startPlayback(target); }
        return;
      }
      if (Math.abs(target - displayTime()) < 2 && video.src) {
        video.play().catch(() => {});
        return;
      }
      setOverlay(overlayHTML('spin', '正在跳转到 ' + fmtTime(target),
        '服务器从该时间点重新定位片源并起播，可能需要几秒'));
      startPlayback(target);
    }

    function startStreamWithMode(mode, startAt) {
      const at = Math.max(0, Math.floor(startAt || 0));
      streamKind = 'stream';
      seekBase = at;
      const qs = new URLSearchParams({ t: String(at), q: quality, mode });
      if (encOverride) qs.set('enc', encOverride);
      setOverlay(overlayHTML('spin', (mode === 'remux' ? '正在转封装…' : '正在启动硬件转码…') + (at ? ' · ' + fmtTime(at) : ''),
        mode === 'remux' ? '仅转换封装格式，秒开无损' : `由 ${info.encoderLabel || info.encoder} 加速，起播约需几秒`));
      video.src = info.streamUrl + '?' + qs.toString() + '&k=' + Date.now();
      video.load();
      video.play().catch(() => {});
      updateControls();
    }

    function startPlayback(startAt) {
      if (!video) return;
      const at = Math.max(0, Math.floor(startAt || 0));
      if (!info.iso && info.mode === 'direct' && !encOverride) {
        streamKind = 'direct';
        seekBase = 0;
        setOverlay(overlayHTML('spin', '正在通过 115 直链播放…', '302 跳转到 115 CDN，不经过服务器中转'));
        video.src = info.directUrl + '?k=' + Date.now();
        video.load();
        video.play().catch(() => {});
        updateControls();
        return;
      }
      const mode = info.mode === 'direct' ? 'remux' : info.mode;
      startStreamWithMode(mode, at);
    }

    function onVideoError() {
      if (!video) return;
      if (streamKind === 'direct') {
        toast('302 直链被浏览器/CDN 拒绝，自动切换为服务器转发', 'info', 3200);
        streamKind = 'proxy';
        setOverlay(overlayHTML('spin', '正在切换服务器转发…', '由服务器携带 115 凭证请求数据流'));
        video.src = info.proxyUrl + '?k=' + Date.now();
        video.load();
        video.play().catch(() => {});
        return;
      }
      if (streamKind === 'proxy') {
        toast('服务器转发仍失败，切换为转封装/转码流', 'info', 3200);
        startStreamWithMode(info.mode === 'direct' ? 'remux' : info.mode, seekBase);
        return;
      }
      const msg = encOverride === 'software'
        ? '转码失败：请确认 ffmpeg 已安装并支持 libx264，或查看服务端日志。'
        : '播放失败：可能是硬件编码器不可用、115 直链过期或 ffmpeg 未安装。';
      setOverlay(overlayHTML('err', '无法播放', msg + ' 文件：' + info.fileName,
        `<div style="display:flex;gap:10px;flex-wrap:wrap;justify-content:center">
          <button class="btn primary" id="errRetry">${ICON.refresh} 重试</button>
          <button class="btn" id="errSoftware" style="background:rgba(255,255,255,.12);color:#fff;border-color:rgba(255,255,255,.25)">用软件编码重试</button>
        </div>`));
      const r1 = $('#errRetry'), r2 = $('#errSoftware');
      if (r1) r1.addEventListener('click', () => { encOverride = ''; startPlayback(seekBase); });
      if (r2) r2.addEventListener('click', () => { encOverride = 'software'; info.mode = 'transcode'; startStreamWithMode('transcode', seekBase); });
    }

    function showIsoCaching(st) {
      const pct = st.total > 0 ? Math.min(100, Math.round((st.downloaded / st.total) * 100)) : 0;
      setOverlay(`<div class="spinner"></div>
        <div class="po-title">正在缓存 ISO 光盘镜像</div>
        <div class="po-desc">ISO 无法被浏览器直接 302 播放，首次播放需将镜像缓存到服务器本地，完成后由 ffmpeg 读取并硬件转码。已缓存 ${fmtSize(st.downloaded)}${st.total > 0 ? ' / ' + fmtSize(st.total) : ''}</div>
        <div class="progress"><i style="width:${pct}%"></i></div>
        <div class="po-desc" style="font-size:12px">${st.error ? esc(st.error) : pct + '%'}</div>`);
    }

    function beginIsoFlow() {
      if (info.iso && info.isoState && !info.isoState.cached) {
        showIsoCaching(info.isoState);
        // Kick off server-side caching by touching the stream endpoint (returns 202).
        fetch(info.streamUrl + '?t=0').catch(() => {});
        const t = setInterval(async () => {
          try {
            const j = await api(`/api/play/${encodeURIComponent(id)}/info`);
            if (j.isoState && j.isoState.cached) {
              clearInterval(t);
              info = j;
              render();
              startPlayback(0);
              return;
            }
            if (j.isoState) showIsoCaching(j.isoState);
          } catch (e) {}
        }, 1300);
        timers.push(t);
        return;
      }
      let start = 0;
      if (info.position > 20 && (!totalDuration || info.position < totalDuration - 30)) {
        start = info.position;
        toast(`已定位到上次观看位置 ${fmtTime(start)}`, 'info', 2600);
      }
      startPlayback(start);
    }

    try {
      await loadInfo();
    } catch (e) {
      view.innerHTML = emptyState(ICON.alert, '无法开始播放', e.message, `<button class="btn primary" data-goto="settings?tab=play">检查播放设置</button>`);
      return;
    }
    beginIsoFlow();
    timers.push(setInterval(() => saveProgress(false), 8000));
  }

  /* ============================================================
     Library
     ============================================================ */
  async function viewLibrary(view) {
    let data;
    try { data = await api('/api/library'); }
    catch (e) { view.innerHTML = emptyState(ICON.alert, '加载影视库失败', e.message); return; }
    const items = data.items || [];
    const strmDir = data.strmDir || '';
    function render() {
      const head = `<div class="lib-head">
        <h2>影视库</h2>
        <span class="badge accent">${items.length} 个文件</span>
        <span class="kv-line" style="margin:0">STRM 目录 <code>${esc(strmDir || '未设置')}</code></span>
        <span style="flex:1"></span>
        <button class="btn sm" id="libRefresh">${ICON.refresh} 刷新</button>
      </div>`;
      if (!items.length) {
        view.innerHTML = `<div class="fade-in">${head}${emptyState(ICON.library, '影视库还是空的',
          '在「发现」页选择电影或电视剧，点击「查找 115 资源」，把 115 分享转存到自己的网盘后，文件与 .strm 就会出现在这里。',
          `<button class="btn primary" data-goto="discover">${ICON.compass} 去发现页</button>`)}</div>`;
      } else {
        view.innerHTML = `<div class="fade-in">${head}<div class="lib-grid">${items.map((it) => {
          const pct = it.duration > 0 && it.playPos > 0 ? Math.min(100, Math.round((it.playPos / it.duration) * 100)) : 0;
          return `<div class="lib-card">
            <div class="lib-poster">${it.poster ? `<img src="${esc(it.poster)}" loading="lazy" alt="">` : ICON.film}</div>
            <div class="lib-body">
              <div class="lt" title="${esc(it.title)}">${esc(it.title)}</div>
              <div class="lf" title="${esc(it.fileName)}">${esc(it.fileName)}</div>
              <div class="lm">
                <span class="badge">${it.mediaType === 'tv' ? '剧集' : '电影'}</span>
                ${it.season || it.episode ? `<span class="badge accent">S${String(it.season || 0).padStart(2, '0')}E${String(it.episode || 0).padStart(2, '0')}</span>` : ''}
                <span class="badge">${fmtSize(it.size)}</span>
                ${it.addedAt ? `<span class="badge">${fmtDate(it.addedAt)}</span>` : ''}
                ${it.strmPath ? '<span class="badge ok">STRM</span>' : '<span class="badge warn">未生成 STRM</span>'}
              </div>
              ${pct > 0 ? `<div class="lib-progress" title="已观看 ${fmtTime(it.playPos)} / ${fmtTime(it.duration)}"><i style="width:${pct}%"></i></div>` : ''}
              <div class="la">
                <button class="btn sm primary" data-play="${esc(it.id)}">${ICON.play} 播放</button>
                <button class="btn sm ghost" data-strm="${esc(it.id)}">${ICON.download} STRM</button>
                <button class="btn sm ghost" data-copy-path="${esc(it.strmPath || '')}">${ICON.copy} 路径</button>
                <button class="btn sm danger" data-del="${esc(it.id)}">${ICON.trash}</button>
              </div>
            </div>
          </div>`;
        }).join('')}</div></div>`;
      }
    }
    render();
    view.onclick = async (e) => {
      const rf = e.target.closest('#libRefresh');
      if (rf) { go('library'); return; }
      const pl = e.target.closest('[data-play]');
      if (pl) { go('play/' + pl.dataset.play); return; }
      const cp = e.target.closest('[data-copy-path]');
      if (cp) { if (cp.dataset.copyPath) copyText(cp.dataset.copyPath, 'STRM 路径已复制'); else toast('尚未生成 STRM', 'info'); return; }
      const sm = e.target.closest('[data-strm]');
      if (sm) {
        const old = sm.innerHTML; sm.disabled = true; sm.innerHTML = '生成中…';
        try {
          const res = await api(`/api/library/${encodeURIComponent(sm.dataset.strm)}/strm`, { method: 'POST' });
          toast(`STRM 已生成：${res.path}`, 'ok', 4200);
          items.forEach((it) => { if (it.id === sm.dataset.strm) it.strmPath = res.path; });
          render();
        } catch (err) { toast(err.message, 'err'); sm.disabled = false; sm.innerHTML = old; }
        return;
      }
      const del = e.target.closest('[data-del]');
      if (del) {
        if (!confirm('从影视库移除该文件？\n（只删除本地记录与 .strm 文件，不会删除你 115 网盘里的文件）')) return;
        try {
          await api(`/api/library/${encodeURIComponent(del.dataset.del)}`, { method: 'DELETE' });
          const idx = items.findIndex((it) => it.id === del.dataset.del);
          if (idx >= 0) items.splice(idx, 1);
          toast('已从影视库移除', 'ok', 2200);
          render();
        } catch (err) { toast(err.message, 'err'); }
      }
    };
    onLeave(() => { view.onclick = null; });
  }

  /* ============================================================
     Settings
     ============================================================ */
  const ACCENTS = ['#00c8a0', '#22b8cf', '#4c6ef5', '#7c5cff', '#e64980', '#ff7a45', '#f5b800', '#40c057'];

  function renderHW(hw) {
    if (!hw) return `<div class="kv-line">尚未检测</div>`;
    if (!hw.ffmpegOk) {
      return `<div class="empty-state" style="padding:28px 16px">${ICON.chip}<div class="t">${esc(hw.message || '未找到 ffmpeg')}</div>
        <div class="d">请安装 ffmpeg 并在此填写 ffmpeg.exe 的完整路径，或在系统 PATH 中配置。Windows 推荐使用带硬件编码器的 gpl 构建。</div></div>`;
    }
    const encKeys = [['nvenc', 'NVIDIA NVENC（独显）'], ['qsv', 'Intel Quick Sync（核显/Arc）'], ['amf', 'AMD AMF（独显/核显）'], ['videotoolbox', 'Apple VideoToolbox'], ['software', '软件编码 libx264']];
    const encs = hw.encoders || {};
    const gpus = hw.gpus || [];
    return `
      <div class="kv-line"><span class="badge ok">${ICON.check} ffmpeg 可用</span><code>${esc(hw.ffmpegVersion || '')}</code><span style="word-break:break-all">${esc(hw.ffmpegPath || '')}</span></div>
      <div class="fb-title" style="font-size:11.5px;letter-spacing:1px;color:var(--muted);margin-bottom:8px">检测到的显卡（核显 / 独显）</div>
      ${gpus.length ? `<div class="hw-grid">${gpus.map((g) => `<div class="hw-card">
          <div class="hd"><span class="badge ${g.kind === '独显' ? 'blue' : 'accent'}">${esc(g.kind)}</span><span class="badge">${esc((g.vendor || '').toUpperCase())}</span></div>
          <div class="hn">${esc(g.name)}</div>
          <div style="font-size:12px;color:var(--muted)">显存 ${g.vram ? fmtSize(g.vram) : '未知'}${g.driver ? ' · 驱动 ' + esc(g.driver) : ''}</div>
        </div>`).join('')}</div>` : `<div class="kv-line">未检测到显卡信息（非 Windows 或驱动未上报）</div>`}
      <div class="fb-title" style="font-size:11.5px;letter-spacing:1px;color:var(--muted);margin:16px 0 8px">硬件编码器实测</div>
      <div class="enc-list">${encKeys.map(([k, label]) => `<div class="enc-item">
          <span class="st ${encs[k] ? 'yes' : 'no'}">${encs[k] ? ICON.check : ICON.x}</span>
          <span>${label}</span>
          ${hw.recommended === k ? '<span class="badge accent rec">推荐</span>' : ''}
        </div>`).join('')}</div>
      ${(hw.hwaccels && hw.hwaccels.length) ? `<div class="kv-line" style="margin-top:12px;margin-bottom:0">ffmpeg 硬件加速方式：${hw.hwaccels.map((a) => `<code>${esc(a)}</code>`).join(' ')}</div>` : ''}`;
  }

  function expireText(acc) {
    if (!acc) return '未知';
    if (acc.forever) return '永久有效';
    if (acc.expire > 0) {
      const ms = acc.expire > 1e12 ? acc.expire : acc.expire * 1000;
      return fmtDate(new Date(ms).toISOString());
    }
    return '未知（接口未返回）';
  }

  function qrBoxHTML() {
    return `<div class="qr-box">
      <div class="qr-frame" id="qrFrame"><div class="qr-ph">${ICON.qr}<br>点击右侧按钮<br>获取登录二维码</div></div>
      <div class="qr-status">
        <div class="qs" id="qrStatus"><span class="dot"></span>等待获取二维码</div>
        <ol class="qr-steps">
          <li>打开手机 115 生活 App，点击右上角「扫一扫」</li>
          <li>扫描二维码，并在手机上确认登录</li>
          <li>登录成功后自动保存 Cookie 并显示账号信息（不展示手机号）</li>
        </ol>
        <div><button class="btn primary sm" id="btnQR">${ICON.qr} 获取登录二维码</button></div>
      </div>
    </div>`;
  }

  function panBodyHTML() {
    const b = S.boot;
    const acc = b.pan115.account;
    const has = b.pan115.hasCookie;
    let html = '';
    if (has) {
      if (acc) {
        const total = acc.spaceTotal || 0, use = acc.spaceUse || 0, remain = acc.spaceRemain || Math.max(0, total - use);
        const pct = total > 0 ? Math.min(100, Math.round((use / total) * 100)) : 0;
        const initial = esc((acc.userName || '1').slice(0, 1).toUpperCase());
        const vipLabel = acc.forever ? '永久 VIP' : (acc.vip ? 'VIP' + acc.vip : '普通用户');
        html += `<div class="acc-card">
          <div class="acc-avatar">${acc.face ? `<img src="${esc(imgProxy(acc.face))}" alt="" data-fb="${initial}">` : initial}</div>
          <div class="acc-main">
            <div class="acc-name">${esc(acc.userName || '115 用户')}
              <span class="badge ${acc.vip || acc.forever ? 'warn' : ''}">${esc(vipLabel)}</span>
              <span class="badge ok">${ICON.check} 已登录</span>
            </div>
            <div class="acc-sub">115 账号 UID ${esc(String(acc.userId || '—'))} · 为保护隐私，不展示手机号</div>
            <div class="cap-bar" title="已使用 ${pct}%"><i style="width:${pct}%"></i></div>
            <div class="cap-legend"><span>已用 ${fmtSize(use)} · 共 ${total ? fmtSize(total) : '未知'}</span><span>剩余 ${fmtSize(remain)} · ${pct}%</span></div>
          </div>
          <div class="acc-stats" style="grid-template-columns:repeat(3,minmax(0,1fr))">
            <div class="acc-stat"><div class="k">总容量</div><div class="v">${total ? fmtSize(total) : '—'}</div></div>
            <div class="acc-stat"><div class="k">已使用</div><div class="v">${total ? fmtSize(use) : '—'}</div></div>
            <div class="acc-stat"><div class="k">到期时间</div><div class="v">${esc(expireText(acc))}</div></div>
          </div>
        </div>
        <div class="form-actions">
          <button class="btn sm" data-pan="refresh">${ICON.refresh} 刷新账号信息</button>
          <button class="btn sm danger" data-pan="logout">${ICON.trash} 退出登录</button>
          <span style="font-size:12px;color:var(--muted)">更新于 ${esc(fmtDate(acc.updatedAt))}</span>
        </div>`;
      } else {
        html += `<div class="acc-card">
          <div class="acc-avatar">115</div>
          <div class="acc-main"><div class="acc-name">已配置 115 Cookie</div><div class="acc-sub">点击刷新可从 115 获取头像、昵称、容量与到期时间</div></div>
          <div class="form-actions" style="margin:0"><button class="btn sm" data-pan="refresh">${ICON.refresh} 刷新账号信息</button><button class="btn sm danger" data-pan="logout">${ICON.trash} 退出登录</button></div>
        </div>`;
      }
    }
    html += `<div class="fb-title" style="font-size:11.5px;letter-spacing:1px;color:var(--muted);margin:4px 0 10px">${has ? '重新扫码登录' : '扫码登录 115 网盘'}</div>` + qrBoxHTML();
    html += `<hr class="hr">
      <div class="fb-title" style="font-size:11.5px;letter-spacing:1px;color:var(--muted);margin-bottom:8px">或手动填写 Cookie</div>
      <div class="field">
        <textarea class="input" id="panCookie" spellcheck="false" placeholder="UID=xxx; CID=xxx; SEID=xxx; KID=xxx">${has ? '' : ''}</textarea>
        <div class="hint">从已登录 115 的浏览器请求头中复制 Cookie（需包含 UID、CID、SEID，KID 可选）；也可使用 115 扫码登录自动获取。当前状态：${has ? '已配置 Cookie' : '未配置'}。</div>
      </div>
      <div class="form-actions">
        <button class="btn primary" id="btnPanCookie">${ICON.check} 保存并验证 Cookie</button>
        <span id="panResult"></span>
      </div>`;
    return html;
  }

  async function viewSettings(view, r) {
    const b = S.boot;
    const tab = r.params.tab || 'appearance';
    const tabs = [
      ['appearance', '外观皮肤', ICON.palette],
      ['pan115', '115 网盘', ICON.cloud],
      ['jying', '聚影 API', ICON.key],
      ['tmdb', 'TMDB 与代理', ICON.film],
      ['play', '播放与硬件加速', ICON.chip],
    ];
    const meta = S.meta || {};
    const tm = b.tmdb || {}, jy = b.jying || {}, pl = b.play || {};
    const selOpt = (opts, val) => opts.map(([v, l]) => `<option value="${v}" ${v === val ? 'selected' : ''}>${esc(l)}</option>`).join('');

    view.innerHTML = `<div class="settings-layout fade-in">
      <aside class="settings-nav" id="setNav">
        ${tabs.map(([k, label, ic]) => `<button data-tab="${k}" class="${k === tab ? 'active' : ''}">${ic}<span>${label}</span></button>`).join('')}
      </aside>
      <div class="settings-panes">
        <!-- 外观 -->
        <section class="pane ${tab === 'appearance' ? '' : 'hidden'}" data-pane="appearance">
          <div class="pane-head"><div class="ico">${ICON.palette}</div><div><h3>皮肤与主题色</h3><p>选择界面明暗模式与主题色，设置会实时生效并保存在本地服务配置中。</p></div></div>
          <div class="fb-title" style="font-size:11.5px;letter-spacing:1px;color:var(--muted);margin-bottom:9px">主题模式</div>
          <div class="theme-cards" id="themeCards">
            ${[['dark', '深色', 'moon'], ['light', '浅色', 'sun'], ['system', '跟随系统', 'settings']].map(([k, label, ic]) => `<div class="theme-card ${((S.ui && S.ui.theme) || 'dark') === k ? 'active' : ''}" data-theme="${k}">
              <div class="theme-preview ${k}"></div>
              <div class="tl"><span>${label}</span>${((S.ui && S.ui.theme) || 'dark') === k ? ICON.check : ''}</div>
            </div>`).join('')}
          </div>
          <hr class="hr">
          <div class="fb-title" style="font-size:11.5px;letter-spacing:1px;color:var(--muted);margin-bottom:9px">主题色</div>
          <div class="swatches" id="accents">
            ${ACCENTS.map((c) => `<button class="swatch ${((S.ui && S.ui.accent) || '').toLowerCase() === c ? 'active' : ''}" data-accent="${c}" style="background:${c}" title="${c}"></button>`).join('')}
            <label class="swatch custom" title="自定义颜色">
              ${ICON.palette}
              <input type="color" id="customAccent" value="${esc((S.ui && S.ui.accent) || '#00c8a0')}">
            </label>
            <span class="badge" id="accentHex">${esc((S.ui && S.ui.accent) || '#00c8a0')}</span>
          </div>
          <div class="accent-preview">
            <span class="pv-btn">主按钮</span>
            <span class="pv-chip">强调标签</span>
            <span class="pv-chip" style="background:var(--panel-2);color:var(--text-2)">普通标签</span>
            <span style="font-size:12.5px;color:var(--muted)">当前主题色实时预览，点击色块即自动保存</span>
          </div>
        </section>

        <!-- 115 -->
        <section class="pane ${tab === 'pan115' ? '' : 'hidden'}" data-pane="pan115">
          <div class="pane-head"><div class="ico">${ICON.cloud}</div><div><h3>115 网盘</h3><p>扫码登录后自动保存 Cookie，用于 115 分享转存与 302 直链播放。账号信息仅展示头像、昵称、容量与到期时间，不展示手机号。</p></div></div>
          <div id="panBody">${panBodyHTML()}</div>
        </section>

        <!-- 聚影 -->
        <section class="pane ${tab === 'jying' ? '' : 'hidden'}" data-pane="jying">
          <div class="pane-head"><div class="ico">${ICON.key}</div><div><h3>聚影（jying.top）个人 API</h3><p>用于发现页点击影片后检索 115 分享：GET /api/read/v1/movies/ 等只读接口，请求头携带 <code>X-API-Key</code>。</p></div></div>
          <div class="form-grid">
            <div class="field"><label>API 基础地址</label><input class="input" id="setJyBase" value="${esc(jy.baseUrl || 'https://www.jying.top')}" placeholder="https://www.jying.top"></div>
            <div class="field"><label>个人 API Key</label>
              <div class="input-wrap"><input class="input" id="setJyKey" type="password" value="${esc(jy.apiKey || '')}" placeholder="在聚影个人首页获取的 API Key" autocomplete="off"><button class="reveal" data-reveal="setJyKey">${ICON.eye}</button></div>
              <div class="hint">在聚影个人首页验证邮箱后查看或重置，放入请求头 X-API-Key，无需 AppID。详见 <a href="https://www.jying.top/api-developer-guide#personal-access" target="_blank" rel="noreferrer" style="color:var(--accent)">开发者文档</a>。</div>
            </div>
          </div>
          <div class="form-actions">
            <button class="btn primary" id="btnJySave">${ICON.check} 保存配置</button>
            <button class="btn" id="btnJyPing">${ICON.server} 测试连接</button>
            <span id="jyResult"></span>
          </div>
        </section>

        <!-- TMDB -->
        <section class="pane ${tab === 'tmdb' ? '' : 'hidden'}" data-pane="tmdb">
          <div class="pane-head"><div class="ico">${ICON.film}</div><div><h3>TMDB 与专属代理</h3><p>TMDB 接口与图片全部经过这里配置的代理访问；豆瓣来源不使用代理，直连抓取。</p></div></div>
          <div class="form-grid">
            <div class="field"><label>TMDB API Key（v3）</label>
              <div class="input-wrap"><input class="input" id="setTmKey" type="password" value="${esc(tm.apiKey || '')}" placeholder="32 位 api_key" autocomplete="off"><button class="reveal" data-reveal="setTmKey">${ICON.eye}</button></div></div>
            <div class="field"><label>TMDB 访问令牌（v4 Read Access Token，可选）</label>
              <div class="input-wrap"><input class="input" id="setTmToken" type="password" value="${esc(tm.accessToken || '')}" placeholder="填写后优先使用 Bearer 认证" autocomplete="off"><button class="reveal" data-reveal="setTmToken">${ICON.eye}</button></div></div>
            <div class="field"><label>专属代理地址</label>
              <input class="input" id="setTmProxy" value="${esc(tm.proxy || '')}" placeholder="http://127.0.0.1:7890（留空则直连）">
              <div class="hint">支持 HTTP/HTTPS 代理，例如 Clash / v2rayN 的本地端口。TMDB API 与图片请求都会经过此代理。</div></div>
            <div class="field"><label>界面语言</label><select class="select" id="setTmLang">${selOpt([['zh-CN', '简体中文 zh-CN'], ['zh-TW', '繁体中文 zh-TW'], ['en-US', 'English en-US'], ['ja-JP', '日本語 ja-JP']], tm.language || 'zh-CN')}</select></div>
            <div class="field"><label>API 地址</label><input class="input" id="setTmBase" value="${esc(tm.apiBase || 'https://api.themoviedb.org/3')}" placeholder="https://api.themoviedb.org/3"></div>
            <div class="field"><label>图片地址</label><input class="input" id="setTmImg" value="${esc(tm.imageBase || 'https://image.tmdb.org/t/p')}" placeholder="https://image.tmdb.org/t/p"></div>
          </div>
          <div class="form-actions">
            <button class="btn primary" id="btnTmSave">${ICON.check} 保存配置</button>
            <button class="btn" id="btnTmPing">${ICON.server} 测试 Ping</button>
            <span id="tmResult"></span>
          </div>
        </section>

        <!-- 播放 -->
        <section class="pane ${tab === 'play' ? '' : 'hidden'}" data-pane="play">
          <div class="pane-head"><div class="ico">${ICON.chip}</div><div><h3>播放与硬件加速</h3><p>浏览器原生支持的格式直接 302 跳转 115 CDN；其余格式由 ffmpeg 转封装或调用核显/独显硬件编码器（NVENC / QSV / AMF）实时转码为 H.264 + AAC。ISO 镜像会先缓存到本地再播放。</p></div></div>
          <div class="form-grid">
            <div class="field"><label>ffmpeg 路径</label><input class="input" id="setPlFfmpeg" value="${esc(pl.ffmpeg || '')}" placeholder="留空自动探测（PATH / 常见目录）"></div>
            <div class="field"><label>ffprobe 路径</label><input class="input" id="setPlFfprobe" value="${esc(pl.ffprobe || '')}" placeholder="留空则使用 ffmpeg 同目录"></div>
            <div class="field"><label>硬件编码器</label><select class="select" id="setPlEncoder">
              ${selOpt([['auto', '自动选择（推荐）'], ['nvenc', 'NVIDIA NVENC'], ['qsv', 'Intel Quick Sync (QSV)'], ['amf', 'AMD AMF'], ['videotoolbox', 'Apple VideoToolbox'], ['software', '软件编码 x264（兼容优先）']], pl.encoder || 'auto')}
            </select><div class="hint">自动模式优先独显 NVENC，其次核显 QSV / AMF；所选编码器不可用时会自动回退。</div></div>
            <div class="field"><label>转码画质上限</label><select class="select" id="setPlQuality">
              ${selOpt([['original', '原画（不缩放）'], ['1080', '1080P'], ['720', '720P'], ['480', '480P']], pl.quality || '1080')}
            </select></div>
            <div class="field"><label>STRM 输出目录</label><input class="input" id="setPlStrm" value="${esc(pl.strmDir || './data/strm')}"></div>
            <div class="field"><label>ISO 缓存目录</label><input class="input" id="setPlCache" value="${esc(pl.cacheDir || './data/cache')}"></div>
            <div class="field full"><label>对外访问地址（可选，用于写入 STRM）</label><input class="input" id="setPlPublic" value="${esc(pl.publicUrl || '')}" placeholder="例如 http://192.168.1.10:8080（留空则使用当前访问地址）"></div>
          </div>
          <div class="form-actions">
            <button class="btn primary" id="btnPlSave">${ICON.check} 保存并重新检测</button>
            <button class="btn" id="btnHwRefresh">${ICON.refresh} 重新检测硬件加速</button>
          </div>
          <hr class="hr">
          <div class="pane-head" style="margin-bottom:12px"><div class="ico" style="background:color-mix(in srgb,var(--blue,#5b9dff) 14%,transparent);color:#6ba4ff">${ICON.chip}</div><div><h3>硬件加速检测结果</h3><p>核显与独显单独识别，并对编码器做实际编码测试。</p></div></div>
          <div id="hwPanel">${renderHW(pl.hwCache || b.hw)}</div>
        </section>
      </div>
    </div>`;

    /* ----- tabs ----- */
    $('#setNav').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-tab]');
      if (!btn) return;
      $$('#setNav button').forEach((x) => x.classList.toggle('active', x === btn));
      $$('.pane').forEach((p) => p.classList.toggle('hidden', p.dataset.pane !== btn.dataset.tab));
    });
    view.querySelectorAll('[data-reveal]').forEach((b) => b.addEventListener('click', () => {
      const inp = document.getElementById(b.dataset.reveal);
      if (!inp) return;
      const show = inp.type === 'password';
      inp.type = show ? 'text' : 'password';
      b.innerHTML = show ? ICON.eyeOff : ICON.eye;
    }));

    /* ----- appearance ----- */
    async function saveUI(ui) {
      applyUI(ui);
      try {
        const res = await api('/api/settings/ui', { method: 'POST', body: { theme: ui.theme, accent: ui.accent } });
        if (S.boot) S.boot.ui = res.ui;
        const hex = $('#accentHex'); if (hex) hex.textContent = ui.accent;
        view.querySelectorAll('#accents .swatch[data-accent]').forEach((s) => s.classList.toggle('active', s.dataset.accent.toLowerCase() === ui.accent.toLowerCase()));
        updateThemeIcon();
      } catch (e) { toast(e.message, 'err'); }
    }
    view.querySelectorAll('#themeCards .theme-card').forEach((card) => card.addEventListener('click', () => {
      const theme = card.dataset.theme;
      view.querySelectorAll('#themeCards .theme-card').forEach((c) => { c.classList.toggle('active', c === card); const tl = c.querySelector('.tl'); tl.innerHTML = `<span>${tl.textContent.trim()}</span>${c === card ? ICON.check : ''}`; });
      saveUI({ theme, accent: (S.ui && S.ui.accent) || '#00c8a0' });
    }));
    view.querySelectorAll('#accents .swatch[data-accent]').forEach((sw) => sw.addEventListener('click', () => {
      saveUI({ theme: (S.ui && S.ui.theme) || 'dark', accent: sw.dataset.accent });
    }));
    const customAccent = $('#customAccent');
    if (customAccent) {
      customAccent.addEventListener('input', () => {
        const accent = customAccent.value;
        applyUI({ theme: (S.ui && S.ui.theme) || 'dark', accent });
        const hex = $('#accentHex'); if (hex) hex.textContent = accent;
      });
      customAccent.addEventListener('change', () => {
        saveUI({ theme: (S.ui && S.ui.theme) || 'dark', accent: customAccent.value });
      });
    }

    /* ----- 115 ----- */
    let qrActive = false;
    onLeave(() => { qrActive = false; });
    function bindPan() {
      const body = $('#panBody');
      if (!body) return;
      body.onclick = async (e) => {
        const act = e.target.closest('[data-pan]');
        if (act) {
          const a = act.dataset.pan;
          if (a === 'refresh') {
            act.disabled = true;
            try {
              const res = await api('/api/115/account');
              S.boot.pan115.account = res.account;
              if (res.stale) toast('115 信息刷新失败（已显示缓存）：' + res.warning, 'err', 5000); else toast('账号信息已更新', 'ok', 2200);
              body.innerHTML = panBodyHTML();
              $('#sideFoot').innerHTML = sidebarFootHTML();
            } catch (err) { toast(err.message, 'err'); act.disabled = false; }
            return;
          }
          if (a === 'logout') {
            if (!confirm('确定退出 115 登录？本地保存的 Cookie 与账号信息会被清除。')) return;
            try {
              await api('/api/115/logout', { method: 'POST', body: {} });
              await refreshBoot();
              body.innerHTML = panBodyHTML();
              toast('已退出 115 登录', 'ok', 2200);
            } catch (err) { toast(err.message, 'err'); }
            return;
          }
        }
        if (e.target.closest('#btnQR')) { startQR(); return; }
        if (e.target.closest('#btnPanCookie')) {
          const ta = $('#panCookie');
          const val = (ta.value || '').trim();
          if (!val) { toast('请先粘贴 Cookie', 'err'); return; }
          const btn = e.target.closest('#btnPanCookie');
          btn.disabled = true; btn.innerHTML = '验证中…';
          try {
            await api('/api/settings/pan115', { method: 'POST', body: { cookie: val } });
            await refreshBoot();
            body.innerHTML = panBodyHTML();
            toast('115 Cookie 验证成功，账号信息已更新', 'ok', 2600);
          } catch (err) {
            toast(err.message, 'err', 5000);
            btn.disabled = false; btn.innerHTML = ICON.check + ' 保存并验证 Cookie';
          }
        }
      };
    }
    const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
    async function startQR() {
      qrActive = false;
      const frame = $('#qrFrame'), status = $('#qrStatus'), btn = $('#btnQR');
      status.innerHTML = '<span class="dot"></span>正在获取二维码…';
      if (btn) btn.disabled = true;
      let s;
      try {
        s = await api('/api/115/qrcode/start', { method: 'POST', body: {} });
      } catch (err) {
        status.innerHTML = '<span class="dot bad"></span>' + esc(err.message);
        if (btn) btn.disabled = false;
        return;
      }
      frame.innerHTML = `<img src="${esc(s.image)}&t=${Date.now()}" alt="115 登录二维码">`;
      status.innerHTML = '<span class="dot ok"></span>等待手机扫码…';
      if (btn) btn.disabled = false;
      qrActive = true;
      // 115 status API is a long-poll (up to ~30s): poll sequentially.
      while (qrActive) {
        let res;
        try {
          res = await api('/api/115/qrcode/status?uid=' + encodeURIComponent(s.uid));
        } catch (err) {
          if (!qrActive) break;
          status.innerHTML = '<span class="dot bad"></span>' + esc(err.message);
          await sleep(1500);
          continue;
        }
        if (!qrActive) break;
        if (res.status === 0) {
          status.innerHTML = '<span class="dot"></span>' + esc(res.msg || '等待手机扫码…');
          await sleep(res.retry ? 800 : 200);
        } else if (res.status === 1) {
          status.innerHTML = '<span class="dot ok"></span>已扫码，请在手机 115 上点击「确认登录」';
          await sleep(200);
        } else if (res.status === 2 && res.done) {
          qrActive = false;
          status.innerHTML = '<span class="dot ok"></span>登录成功，正在更新账号信息…';
          await refreshBoot();
          const body = $('#panBody');
          if (body) { body.innerHTML = panBodyHTML(); bindPan(); }
          toast('115 登录成功', 'ok', 2600);
        } else if (res.status === -1 || res.status === -2) {
          qrActive = false;
          status.innerHTML = '<span class="dot bad"></span>' + esc(res.msg || '二维码已失效，请重新获取');
          frame.innerHTML = `<div class="qr-ph">${ICON.qr}<br>二维码已失效<br>请重新获取</div>`;
        } else {
          status.innerHTML = '<span class="dot"></span>' + esc(res.msg || '等待扫码…');
          await sleep(400);
        }
      }
    }
    bindPan();

    /* ----- jying ----- */
    async function saveJY() {
      await api('/api/settings/jying', { method: 'POST', body: { baseUrl: $('#setJyBase').value.trim(), apiKey: $('#setJyKey').value.trim() } });
      await refreshBoot();
    }
    $('#btnJySave').addEventListener('click', async () => {
      try { await saveJY(); toast('聚影配置已保存', 'ok', 2200); } catch (e) { toast(e.message, 'err'); }
    });
    $('#btnJyPing').addEventListener('click', async (e) => {
      const btn = e.currentTarget, box = $('#jyResult');
      btn.disabled = true; box.innerHTML = '<span class="test-result">测试中…</span>';
      try {
        await saveJY();
        const res = await api('/api/jying/ping', { method: 'POST', body: {} });
        box.innerHTML = `<span class="test-result ok">${ICON.check} ${esc(res.message || '连接成功')} · ${res.latencyMs} ms</span>`;
      } catch (err) {
        box.innerHTML = `<span class="test-result err">${ICON.alert} ${esc(err.message)}</span>`;
      }
      btn.disabled = false;
    });

    /* ----- TMDB ----- */
    async function saveTMDB() {
      await api('/api/settings/tmdb', {
        method: 'POST',
        body: {
          apiKey: $('#setTmKey').value.trim(), accessToken: $('#setTmToken').value.trim(), proxy: $('#setTmProxy').value.trim(),
          apiBase: $('#setTmBase').value.trim(), imageBase: $('#setTmImg').value.trim(), language: $('#setTmLang').value,
        },
      });
      await refreshBoot();
      if (S.disc) { S.disc.loaded = false; S.disc.items = []; S.disc.error = ''; }
    }
    $('#btnTmSave').addEventListener('click', async () => {
      try { await saveTMDB(); toast('TMDB 配置已保存', 'ok', 2200); } catch (e) { toast(e.message, 'err'); }
    });
    $('#btnTmPing').addEventListener('click', async (e) => {
      const btn = e.currentTarget, box = $('#tmResult');
      btn.disabled = true; box.innerHTML = '<span class="test-result">Ping 中…</span>';
      try {
        await saveTMDB();
        const res = await api('/api/tmdb/ping', { method: 'POST', body: {} });
        box.innerHTML = `<span class="test-result ok">${ICON.check} ${esc(res.message || '连接成功')} · ${res.latencyMs} ms${S.boot.tmdb.proxy ? '' : '（未配置代理，国内通常不可达）'}</span>`;
      } catch (err) {
        box.innerHTML = `<span class="test-result err">${ICON.alert} ${esc(err.message)}</span>`;
      }
      btn.disabled = false;
    });

    /* ----- play ----- */
    async function savePlay() {
      const body = {
        ffmpeg: $('#setPlFfmpeg').value.trim(), ffprobe: $('#setPlFfprobe').value.trim(),
        encoder: $('#setPlEncoder').value, quality: $('#setPlQuality').value,
        strmDir: $('#setPlStrm').value.trim(), cacheDir: $('#setPlCache').value.trim(), publicUrl: $('#setPlPublic').value.trim(),
      };
      await api('/api/settings/play', { method: 'POST', body });
      await refreshBoot();
    }
    $('#btnPlSave').addEventListener('click', async () => {
      try {
        await savePlay();
        toast('播放设置已保存，正在重新检测硬件加速…', 'ok', 2600);
        if (S.boot.play && S.boot.play.hwCache) $('#hwPanel').innerHTML = renderHW(S.boot.play.hwCache);
        const hw = await api('/api/hwaccel/refresh', { method: 'POST', body: {} });
        S.boot.hw = hw; if (S.boot.play) S.boot.play.hwCache = hw;
        $('#hwPanel').innerHTML = renderHW(hw);
        if (hw.ffmpegOk) toast(`检测完成：推荐编码器 ${ENC_LABEL[hw.recommended] || hw.recommended}`, 'ok', 3200);
      } catch (e) { toast(e.message, 'err', 5000); }
    });
    $('#btnHwRefresh').addEventListener('click', async (e) => {
      const btn = e.currentTarget;
      btn.disabled = true; const old = btn.innerHTML; btn.innerHTML = '检测中…';
      try {
        const hw = await api('/api/hwaccel/refresh', { method: 'POST', body: {} });
        S.boot.hw = hw; if (S.boot.play) S.boot.play.hwCache = hw;
        $('#hwPanel').innerHTML = renderHW(hw);
        if (hw.ffmpegOk) toast(`检测完成：推荐编码器 ${ENC_LABEL[hw.recommended] || hw.recommended}`, 'ok', 3000);
        else toast(hw.message || '未检测到可用的 ffmpeg', 'err', 4200);
      } catch (err) { toast(err.message, 'err'); }
      btn.disabled = false; btn.innerHTML = old;
    });

    onLeave(() => { view.onclick = null; });
  }

  /* ============================================================
     Start
     ============================================================ */
  async function start() {
    const app = $('#app');
    app.innerHTML = `<div style="min-height:100vh;display:grid;place-items:center"><div style="display:flex;flex-direction:column;align-items:center;gap:14px"><div class="brand-mark" style="width:52px;height:52px;font-size:24px;border-radius:15px">M</div><div class="spinner"></div><div style="color:var(--muted);font-size:13px">正在加载 MetaStream…</div></div></div>`;
    try {
      const [boot, meta] = await Promise.all([api('/api/bootstrap'), api('/api/meta')]);
      S.boot = boot; S.meta = meta;
      applyUI(boot.ui);
      renderShell();
      window.addEventListener('hashchange', route);
      matchMedia('(prefers-color-scheme: dark)').addEventListener('change', () => {
        if (S.ui && S.ui.theme === 'system') applyUI(S.ui);
      });
      if (!location.hash) location.hash = '#/discover';
      await route();
    } catch (e) {
      app.innerHTML = `<div style="min-height:100vh;display:grid;place-items:center;padding:24px"><div class="empty-state" style="max-width:480px">${ICON.alert}<div class="t">无法连接后端服务</div><div class="d">${esc(e.message)}<br>请确认 meta.exe 正在运行，然后刷新页面。</div><button class="btn primary" onclick="location.reload()">重新加载</button></div></div>`;
    }
  }

  document.addEventListener('DOMContentLoaded', start);
})();
