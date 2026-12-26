/* ============================================================
   MetaStream TV 版（#/tv 遥控器焦点首页、#/tv/play/:id 大屏播放器）
   交互逻辑参考 Ghosten-Player TV 端：
   - 方向键移动焦点，OK/Enter 确认，返回键返回/收起 OSD，菜单键打开设置
   - 播放器 OSD：进度条面板（左右键暂停并步进定位，OK 确认跳转并播放）
     选集面板、设置面板（倍速 / 画质 / 跳过片头片尾 / 自动连播 / 步长）
   - 控件 5 秒无操作自动隐藏；暂停时常驻
   - 媒体键：播放暂停、快进/快退、上一集/下一集
   ============================================================ */
(function () {
  'use strict';

  const P = window.MSPlayer;
  const ICON = P.ICON;
  const fmtTime = P.fmtTime;
  const clamp = (v, a, b) => Math.max(a, Math.min(b, v));

  const SET_SEEK_STEPS = [10, 15, 30, 60, 90];

  function route(view, r, ctx) {
    const rest = r.params.id || '';
    if (rest.indexOf('play/') === 0) return viewPlay(view, decodeURIComponent(rest.slice(5)), ctx);
    return viewHome(view, r, ctx);
  }

  /* ============================================================
     遥控器焦点导航（空间寻路）
     ============================================================ */
  function createNav(root, onFocus) {
    let cur = null;
    function visible(el) {
      if (el.disabled) return false;
      const cs = getComputedStyle(el);
      if (cs.visibility === 'hidden' || cs.display === 'none' || cs.pointerEvents === 'none' || Number(cs.opacity) === 0) return false;
      const r = el.getBoundingClientRect();
      return r.width > 1 && r.height > 1;
    }
    function list() {
      return Array.from(root.querySelectorAll('[data-tv-focus]')).filter(visible);
    }
    function focus(el, o) {
      o = o || {};
      if (!el) return;
      if (cur && cur !== el) cur.classList.remove('tv-focused');
      cur = el;
      el.classList.add('tv-focused');
      try { el.focus({ preventScroll: true }); } catch (e) {}
      if (o.scroll !== false) {
        try { el.scrollIntoView({ block: 'nearest', inline: 'center', behavior: 'smooth' }); }
        catch (e) { try { el.scrollIntoView(); } catch (e2) {} }
      }
      if (onFocus) onFocus(el);
    }
    function blur() {
      if (cur) cur.classList.remove('tv-focused');
      cur = null;
    }
    function move(dir) {
      const all = list();
      if (!all.length) return false;
      if (!cur || all.indexOf(cur) < 0) { focus(all[0]); return true; }
      const cr = cur.getBoundingClientRect();
      const cx = cr.left + cr.width / 2, cy = cr.top + cr.height / 2;
      let best = null, bestScore = Infinity;
      all.forEach((el) => {
        if (el === cur) return;
        const r = el.getBoundingClientRect();
        const dx = (r.left + r.width / 2) - cx, dy = (r.top + r.height / 2) - cy;
        let primary, secondary;
        if (dir === 'left') { if (dx > -12) return; primary = -dx; secondary = Math.abs(dy); }
        else if (dir === 'right') { if (dx < 12) return; primary = dx; secondary = Math.abs(dy); }
        else if (dir === 'up') { if (dy > -12) return; primary = -dy; secondary = Math.abs(dx); }
        else { if (dy < 12) return; primary = dy; secondary = Math.abs(dx); }
        if (primary <= 0) return;
        const score = primary + secondary * 2.6;
        if (score < bestScore) { bestScore = score; best = el; }
      });
      if (best) { focus(best); return true; }
      return false;
    }
    return { root, list, focus, blur, move, get current() { return cur; } };
  }

  function evKey(e) {
    switch (e.key) {
      case 'ArrowLeft': case 'Left': return 'left';
      case 'ArrowRight': case 'Right': return 'right';
      case 'ArrowUp': case 'Up': return 'up';
      case 'ArrowDown': case 'Down': return 'down';
      case 'Enter': case 'Select': case 'OK': case 'Accept': return 'ok';
      case 'Escape': case 'Backspace': case 'GoBack': case 'BrowserBack': case 'XF86Back': return 'back';
      case 'MediaPlayPause': case 'MediaPlay': case 'MediaPause': case 'MediaStop': return 'playpause';
      case 'MediaFastForward': return 'ff';
      case 'MediaRewind': return 'rew';
      case 'MediaTrackNext': case 'ChannelUp': return 'next';
      case 'MediaTrackPrevious': case 'ChannelDown': return 'prev';
      case 'ContextMenu': case 'Menu': return 'menu';
      default: break;
    }
    switch (e.keyCode) {
      case 37: return 'left';
      case 39: return 'right';
      case 38: return 'up';
      case 40: return 'down';
      case 13: case 23: case 66: return 'ok';
      case 8: case 27: case 4: case 461: case 10009: return 'back';
      case 179: case 85: case 415: case 19: return 'playpause';
      case 417: case 228: case 90: return 'ff';
      case 412: case 227: case 89: return 'rew';
      case 409: case 87: case 427: return 'next';
      case 413: case 88: return 'prev';
      case 82: case 93: return 'menu';
      default: return '';
    }
  }

  /* ============================================================
     TV 首页（遥控器焦点浏览影视库）
     ============================================================ */
  async function viewHome(view, r, ctx) {
    const { api, esc, fmtSize, go, onLeave, emptyState, S } = ctx;
    const state = { items: [], counts: { all: 0, movie: 0, tv: 0 }, tab: 'all', hero: null };
    let nav = null, alive = true, clockTimer = null;

    view.innerHTML = `<div class="tv-app fade-in" id="tvApp">
      <div class="tv-bg" id="tvBg"></div>
      <div class="tv-bg-shade"></div>
      <header class="tv-head">
        <div class="tv-brand"><span class="tv-logo">M</span><span class="tv-bname">MetaStream<em>TV</em></span></div>
        <nav class="tv-tabs" id="tvTabs">
          <button class="tv-tab on" data-tv-focus data-tab="all">全部 <small></small></button>
          <button class="tv-tab" data-tv-focus data-tab="movie">电影 <small></small></button>
          <button class="tv-tab" data-tv-focus data-tab="tv">剧集 <small></small></button>
        </nav>
        <div class="tv-head-right">
          <button class="tv-tab tv-desk" data-tv-focus id="tvDesk">${ICON.desktop}<span>桌面版</span></button>
          <div class="tv-clock" id="tvClock"></div>
        </div>
      </header>
      <section class="tv-hero" id="tvHero"></section>
      <section class="tv-section" id="tvSecContinue" hidden>
        <h2>${ICON.play}<span>继续观看</span></h2>
        <div class="tv-row" id="tvContinue"></div>
      </section>
      <section class="tv-section" id="tvSecAll">
        <h2>${ICON.film || ''}<span>影视库</span><small id="tvCount"></small></h2>
        <div class="tv-row" id="tvAll"></div>
      </section>
      <div class="tv-empty" id="tvEmpty" hidden></div>
      <footer class="tv-foot"><span>方向键 移动</span><i></i><span>OK 确认播放</span><i></i><span>返回键 回到桌面版</span></footer>
    </div>`;

    const app = view.querySelector('#tvApp');
    const bg = view.querySelector('#tvBg');
    const hero = view.querySelector('#tvHero');
    const secContinue = view.querySelector('#tvSecContinue');
    const rowContinue = view.querySelector('#tvContinue');
    const rowAll = view.querySelector('#tvAll');
    const countEl = view.querySelector('#tvCount');
    const emptyEl = view.querySelector('#tvEmpty');
    const tabsEl = view.querySelector('#tvTabs');
    const clockEl = view.querySelector('#tvClock');

    const fmtClock = () => {
      const d = new Date();
      return `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`;
    };
    const paintClock = () => { clockEl.textContent = fmtClock(); };

    const progressOf = (it) => it.episodeCount > 1 ? (it.seriesPct || 0) : (it.duration > 0 && it.playPos > 0 ? Math.min(100, Math.round(it.playPos / it.duration * 100)) : 0);
    const epOf = (it) => (it.season || it.episode) ? `S${String(it.season || 0).padStart(2, '0')}E${String(it.episode || 0).padStart(2, '0')}` : '';
    const hasProgress = (it) => it.episodeCount > 1 ? ((it.seriesPct || 0) > 0 || (it.watchedCount || 0) > 0) : it.playPos > 20;
    const itemById = (id) => state.items.find((x) => x.id === id);

    function cardHTML(it, idx) {
      const pct = progressOf(it);
      const art = it.poster || it.backdrop || '';
      const ep = epOf(it);
      const isSeries = it.mediaType === 'tv' && it.episodeCount > 1;
      const tag = it.mediaType === 'tv' ? (isSeries ? `共 ${it.episodeCount} 集` : (ep || '剧集')) : '电影';
      const sub = isSeries
        ? `${fmtSize(it.size)} · 已看 ${it.watchedCount || 0}/${it.episodeCount} 集`
        : `${fmtSize(it.size)}${pct > 0 ? ' · 已看 ' + pct + '%' : ''}`;
      return `<button class="tv-card" data-tv-focus data-id="${esc(it.id)}" data-idx="${idx}">
        <div class="tv-card-poster">
          ${art ? `<img src="${esc(art)}" loading="lazy" alt="${esc(it.title)}">` : `<div class="tv-card-ph">${ICON.film || ''}</div>`}
          <span class="tv-card-tag">${tag}</span>
          ${pct > 0 ? `<div class="tv-card-bar"><i style="width:${pct}%"></i></div>` : ''}
        </div>
        <div class="tv-card-t">${esc(it.title)}</div>
        <div class="tv-card-s">${sub}</div>
      </button>`;
    }

    function paintHero(it) {
      if (!it) {
        hero.innerHTML = '';
        bg.style.backgroundImage = 'none';
        return;
      }
      const art = it.backdrop || it.poster || '';
      bg.style.backgroundImage = art ? `url('${art.replace(/'/g, '%27')}')` : 'none';
      const pct = progressOf(it);
      const ep = epOf(it);
      const isSeries = it.mediaType === 'tv' && it.episodeCount > 1;
      hero.innerHTML = `<div class="tv-hero-body">
        <div class="tv-hero-eyebrow">${ICON.play}<span>${it.mediaType === 'tv' ? '剧集' : '电影'}${isSeries ? ` · 共 ${it.episodeCount} 集` : (ep ? ' · ' + ep : '')}</span></div>
        <h1>${esc(it.title)}</h1>
        <div class="tv-hero-meta">
          <span>${fmtSize(it.size)}</span>
          ${isSeries && (it.watchedCount > 0 || pct > 0) ? `<span>已看 ${it.watchedCount || 0} / ${it.episodeCount} 集</span>` : ''}
          ${pct > 0 ? `<span>已观看 ${pct}%</span><span>上次看到 ${fmtTime(it.playPos)}${ep ? ' · ' + ep : ''}</span>` : ''}
          ${it.strmPath ? '<span>STRM 已生成</span>' : ''}
        </div>
        ${pct > 0 ? `<div class="tv-hero-bar"><i style="width:${pct}%"></i></div>` : ''}
        <div class="tv-hero-cta">${ICON.play}<span>${pct > 0 ? (pct >= 98 ? '重新播放' : '继续播放') : '开始播放'}</span><kbd>OK</kbd></div>
      </div>`;
    }

    function paintTabs() {
      const c = state.counts || {};
      tabsEl.querySelectorAll('[data-tab]').forEach((b) => {
        const k = b.dataset.tab;
        b.classList.toggle('on', k === state.tab);
        const s = b.querySelector('small');
        if (s) s.textContent = c[k] != null ? c[k] : '';
      });
    }

    function paintRows(focusFirst) {
      const list = state.items.filter((it) => state.tab === 'all' || (state.tab === 'tv' ? it.mediaType === 'tv' : it.mediaType !== 'tv'));
      const cont = list.filter(hasProgress);
      secContinue.hidden = !(state.tab === 'all' && cont.length > 0);
      rowContinue.innerHTML = cont.map(cardHTML).join('');
      rowAll.innerHTML = list.map(cardHTML).join('');
      countEl.textContent = `共 ${list.length} 部`;
      if (!list.length) {
        secContinue.hidden = true;
        secAllHidden(true);
        emptyEl.hidden = false;
        emptyEl.innerHTML = `<div class="tv-empty-in">
          <div class="tv-empty-t">${state.items.length ? '这个分类下暂无内容' : '影视库还是空的'}</div>
          <div class="tv-empty-d">${state.items.length ? '按方向键切换上方分类试试。' : '请先在桌面版「发现」页把 115 分享转存到影视库，这里会自动出现。'}</div>
          <button class="tv-tab tv-empty-btn" data-tv-focus id="tvGoDesk">${ICON.desktop}<span>打开桌面版「发现」页</span></button>
        </div>`;
      } else {
        emptyEl.hidden = true;
        secAllHidden(false);
      }
      const first = list.length ? (secContinue.hidden ? rowAll.querySelector('.tv-card') : rowContinue.querySelector('.tv-card')) : emptyEl.querySelector('[data-tv-focus]');
      const wantFocus = focusFirst != null ? focusFirst : true;
      if (wantFocus && first && nav) {
        nav.focus(first, { scroll: false });
      } else if (nav) {
        const cur = nav.current;
        if (cur && cur.classList && cur.closest && !cur.isConnected) {
          const fb = rowAll.querySelector('.tv-card') || tabsEl.querySelector('[data-tv-focus]');
          if (fb) nav.focus(fb, { scroll: false });
        }
      }
      const focused = nav && nav.current;
      if (focused && focused.dataset && focused.dataset.id) {
        const it = itemById(focused.dataset.id);
        if (it) paintHero(it);
      } else {
        const base = state.tab === 'all' ? (cont[0] || list[0]) : list[0];
        if (base) paintHero(base);
      }
    }
    function secAllHidden(v) {
      const el = view.querySelector('#tvSecAll');
      if (el) el.style.visibility = v ? 'hidden' : '';
    }

    nav = createNav(app, (el) => {
      if (el.dataset && el.dataset.id) {
        const it = itemById(el.dataset.id);
        if (it) paintHero(it);
      }
    });

    function onKey(e) {
      const k = evKey(e);
      if (!k) return;
      if (k === 'left' || k === 'right' || k === 'up' || k === 'down') {
        e.preventDefault();
        if (nav.move(k)) paintTabsActiveOnly();
        return;
      }
      if (k === 'ok') {
        e.preventDefault();
        const c = nav.current;
        if (c) c.click();
        return;
      }
      if (k === 'back') {
        e.preventDefault();
        go('discover');
        return;
      }
      if (k === 'menu') {
        e.preventDefault();
        go('m');
      }
    }
    function paintTabsActiveOnly() {
      const c = nav.current;
      if (c && c.dataset && c.dataset.tab) {
        // 焦点落在顶部分类上时，不改变筛选值，只有 OK 才切换
      }
    }

    app.addEventListener('click', (e) => {
      const card = e.target.closest('.tv-card');
      if (card) { go('tv/play/' + encodeURIComponent(card.dataset.id)); return; }
      const tab = e.target.closest('[data-tab]');
      if (tab) {
        if (state.tab === tab.dataset.tab) return;
        state.tab = tab.dataset.tab;
        paintTabs();
        paintRows(false);
        return;
      }
      if (e.target.closest('#tvDesk') || e.target.closest('#tvGoDesk')) { go('discover'); return; }
      const b = e.target.closest('.tv-card') || e.target.closest('[data-tv-focus]');
      if (b && nav) nav.focus(b, { scroll: false });
    });
    app.addEventListener('mousemove', (e) => {
      // 桌面调试时鼠标悬停同步焦点
      if (e.pointerType === 'touch') return;
      const card = e.target.closest('[data-tv-focus]');
      if (card && nav && nav.current !== card) nav.focus(card, { scroll: false });
    });

    window.addEventListener('keydown', onKey);
    paintClock();
    clockTimer = setInterval(paintClock, 15000);
    onLeave(() => {
      alive = false;
      window.removeEventListener('keydown', onKey);
      clearInterval(clockTimer);
      if (nav) nav.blur();
    });

    // 加载影视库
    try {
      const data = await api('/api/library?pageSize=200&sort=played&page=1');
      if (!alive) return;
      state.items = data.items || [];
      state.counts = data.counts || { all: state.items.length, movie: 0, tv: 0 };
      paintTabs();
      paintRows(true);
    } catch (e) {
      if (!alive) return;
      emptyEl.hidden = false;
      emptyEl.innerHTML = `<div class="tv-empty-in">
        <div class="tv-empty-t">加载影视库失败</div>
        <div class="tv-empty-d">${esc(e.message || String(e))}</div>
        <button class="tv-tab tv-empty-btn" data-tv-focus id="tvGoDesk">${ICON.desktop}<span>打开桌面版</span></button>
      </div>`;
      const b = emptyEl.querySelector('[data-tv-focus]');
      if (b && nav) nav.focus(b, { scroll: false });
    }
  }

  /* ============================================================
     TV 播放器
     ============================================================ */
  async function viewPlay(view, id, ctx) {
    const { esc, fmtSize, go, onLeave, emptyState } = ctx;
    if (!id) { view.innerHTML = emptyState(ICON.alert, '参数缺失', '缺少播放 ID'); return; }

    const prefs = P.loadPrefs('tv');
    let core = null, info = null, alive = true;
    let state = { pos: 0, duration: 0, paused: true, rate: Number(prefs.rate) || 1, quality: prefs.quality || '1080', buffered: 0 };
    let modeLabel = '直连优先';
    let osdOpen = true, focusArea = 'progress', drawer = '';
    let seeking = false, seekTarget = 0;
    let hideTimer = null, nextTimer = null, nextInfo = null, pillTimer = null, flashTimer = null;
    let overlayKind = '', overlayRetry = null;
    let nav = null, lastAction = null, setIdx = 0;
    let booted = false;

    document.documentElement.classList.add('in-tvplayer');
    view.innerHTML = `<div class="tvp" id="tvp">
      <div class="tvp-art" id="tvpArt"></div>
      <video id="tvpVideo" playsinline webkit-playsinline preload="metadata"></video>
      <div class="tvp-buffer" id="tvpBuffer" hidden><span class="spinner"></span><span id="tvpBufTxt">缓冲中…</span></div>
      <div class="tvp-pill" id="tvpPill" hidden></div>
      <div class="tvp-flash" id="tvpFlash"></div>
      <div class="tvp-overlay" id="tvpOverlay" hidden></div>
      <div class="tvp-osd" id="tvpOsd">
        <div class="tvp-info">
          <div class="tvp-ep" id="tvpEp"></div>
          <h1 id="tvpTitle">加载中…</h1>
          <div class="tvp-sub" id="tvpSub"></div>
        </div>
        <div class="tvp-seek" id="tvpSeekRow">
          <span class="tvp-time" id="tvpCur">00:00</span>
          <div class="tvp-track" id="tvpTrack" data-tv-focus tabindex="-1" role="slider" aria-label="播放进度">
            <div class="tvp-buf" id="tvpBuf"></div>
            <div class="tvp-fill" id="tvpFill"></div>
            <div class="tvp-knob" id="tvpKnob"></div>
          </div>
          <span class="tvp-time" id="tvpDur">--:--</span>
        </div>
        <div class="tvp-actions" id="tvpActions">
          <button class="tvp-btn" data-tv-focus data-act="prev" id="tvpPrev">${ICON.skipPrev}<span>上一集</span></button>
          <button class="tvp-btn play" data-tv-focus data-act="play" id="tvpPlay">${ICON.play}<span>播放</span></button>
          <button class="tvp-btn" data-tv-focus data-act="next" id="tvpNext">${ICON.skipNext}<span>下一集</span></button>
          <button class="tvp-btn" data-tv-focus data-act="eps" id="tvpEps">${ICON.list}<span>选集</span></button>
          <button class="tvp-btn" data-tv-focus data-act="rate" id="tvpRate">${ICON.speed}<span>倍速 1.0x</span></button>
          <button class="tvp-btn" data-tv-focus data-act="quality" id="tvpQual">${ICON.zoom}<span>画质 1080P</span></button>
          <button class="tvp-btn" data-tv-focus data-act="settings" id="tvpSet">${ICON.gear}<span>设置</span></button>
          <button class="tvp-btn" data-tv-focus data-act="exit" id="tvpExit">${ICON.back}<span>退出</span></button>
        </div>
        <div class="tvp-hints" id="tvpHints"></div>
      </div>
      <aside class="tvp-drawer" id="tvpEpsDrawer" hidden>
        <div class="tvp-drawer-head"><h3>${ICON.list} 选集</h3><span id="tvpEpsCount"></span></div>
        <div class="tvp-eps" id="tvpEpsList"></div>
      </aside>
      <aside class="tvp-drawer tvp-set-drawer" id="tvpSetDrawer" hidden>
        <div class="tvp-drawer-head"><h3>${ICON.gear} 播放设置</h3><span>← → 调整 · OK 确认 · 返回</span></div>
        <div class="tvp-set" id="tvpSetList"></div>
      </aside>
    </div>`;

    const $ = (s) => view.querySelector(s);
    const tvp = $('#tvp'), video = $('#tvpVideo');
    const trackEl = $('#tvpTrack'), fillEl = $('#tvpFill'), bufEl = $('#tvpBuf'), knobEl = $('#tvpKnob');
    const curEl = $('#tvpCur'), durEl = $('#tvpDur');
    const titleEl = $('#tvpTitle'), subEl = $('#tvpSub'), epEl = $('#tvpEp');
    const overlayEl = $('#tvpOverlay'), bufferEl = $('#tvpBuffer'), bufTxt = $('#tvpBufTxt');
    const pillEl = $('#tvpPill'), flashEl = $('#tvpFlash');
    const hintsEl = $('#tvpHints');
    const actionsEl = $('#tvpActions');
    const playBtn = $('#tvpPlay'), prevBtn = $('#tvpPrev'), nextBtn = $('#tvpNext'), epsBtn = $('#tvpEps'), rateBtn = $('#tvpRate'), qualBtn = $('#tvpQual'), setBtn = $('#tvpSet');
    const epsDrawer = $('#tvpEpsDrawer'), epsList = $('#tvpEpsList'), epsCount = $('#tvpEpsCount');
    const setDrawer = $('#tvpSetDrawer'), setList = $('#tvpSetList');

    const HINT_PROGRESS = '← → 快退 / 快进（暂停并定位，OK 确认） · OK 播放/暂停 · ↑ 操作栏 · 菜单键 设置 · 返回 收起';
    const HINT_ACTIONS = '← → 选择按钮 · OK 确认 · ↓ 回到进度条 · 返回 收起';
    const HINT_SEEK = '← → 调整定位点 · OK 确认跳转并播放 · 返回 取消';

    function hint(t) { hintsEl.textContent = t; }

    /* ---------- 浮层（pill / flash / overlay） ---------- */

    function pill(text, ms) {
      if (!text) { pillEl.hidden = true; return; }
      pillEl.textContent = text;
      pillEl.hidden = false;
      clearTimeout(pillTimer);
      pillTimer = setTimeout(() => { pillEl.hidden = true; }, ms || 2400);
    }
    function flash(icon, text) {
      flashEl.innerHTML = (icon || '') + (text ? `<span>${esc(text)}</span>` : '');
      flashEl.classList.add('show');
      clearTimeout(flashTimer);
      flashTimer = setTimeout(() => flashEl.classList.remove('show'), 750);
    }
    function clearOverlay() {
      overlayKind = ''; overlayRetry = null;
      overlayEl.hidden = true;
      tvp.classList.remove('has-overlay');
      overlayEl.innerHTML = '';
      clearInterval(nextTimer); nextTimer = null; nextInfo = null;
    }
    function showBlocking(title, desc) {
      if (drawer) return;
      overlayKind = 'buffer';
      overlayEl.hidden = false;
      tvp.classList.add('has-overlay');
      overlayEl.innerHTML = `<div class="tvp-box"><div class="spinner"></div><div class="po-title">${esc(title)}</div>${desc ? `<div class="po-desc">${esc(desc)}</div>` : ''}</div>`;
    }
    function showFatal(message, fileName, at) {
      overlayKind = 'fatal';
      overlayEl.hidden = false;
      tvp.classList.add('has-overlay');
      overlayRetry = () => { if (core) core.retry(false); };
      overlayEl.innerHTML = `<div class="tvp-box">
        <div class="tvp-fatal-ico">${ICON.alert}</div>
        <div class="po-title">无法播放</div>
        <div class="po-desc">${esc(message)}${fileName ? '<br><span class="tvp-file">' + esc(fileName) + '</span>' : ''}</div>
        <div class="tvp-box-keys"><kbd>OK</kbd> 重试直连 <kbd>菜单键</kbd> 用软件编码重试 <kbd>返回</kbd> 退出</div>
      </div>`;
    }
    function showIso(st) {
      if (drawer) return;
      overlayKind = 'iso';
      const pct = st.total > 0 ? Math.min(100, Math.round(st.downloaded / st.total * 100)) : 0;
      overlayEl.hidden = false;
      tvp.classList.add('has-overlay');
      overlayEl.innerHTML = `<div class="tvp-box">
        <div class="spinner"></div>
        <div class="po-title">正在缓存 ISO 光盘镜像</div>
        <div class="po-desc">ISO 无法被直接播放，首次播放需先缓存到服务器本地（已缓存 ${fmtSize(st.downloaded)}${st.total > 0 ? ' / ' + fmtSize(st.total) : ''}），完成后自动起播。</div>
        <div class="progress"><i style="width:${pct}%"></i></div>
        <div class="po-desc">${st.error ? esc(st.error) : pct + '%'}</div>
      </div>`;
    }
    function showNextOverlay(next) {
      overlayKind = 'next';
      nextInfo = next;
      clearInterval(nextTimer);
      let left = Math.max(3, Number(prefs.nextCountdown) || 5);
      const paint = () => {
        overlayEl.hidden = false;
      tvp.classList.add('has-overlay');
        overlayEl.innerHTML = `<div class="tvp-box tvp-next">
          <div class="tvp-next-ico">${ICON.skipNext}</div>
          <div class="po-title">即将播放下一集</div>
          <div class="po-desc">${esc(next ? next.label + ' · ' + next.fileName : '')}</div>
          <div class="tvp-next-count"><b>${left}</b> 秒后自动开始</div>
          <div class="tvp-box-keys"><kbd>OK</kbd> 立即播放 <kbd>返回</kbd> 取消</div>
        </div>`;
      };
      paint();
      nextTimer = setInterval(() => {
        left--;
        if (left <= 0) {
          clearInterval(nextTimer); nextTimer = null;
          go('tv/play/' + encodeURIComponent(next.id));
          return;
        }
        paint();
      }, 1000);
    }
    function showEndedOverlay() {
      overlayKind = 'ended';
      overlayEl.hidden = false;
      tvp.classList.add('has-overlay');
      overlayEl.innerHTML = `<div class="tvp-box">
        <div class="tvp-next-ico">${ICON.check}</div>
        <div class="po-title">播放完毕</div>
        <div class="po-desc">${esc(info ? info.title : '')}</div>
        <div class="tvp-box-keys"><kbd>OK</kbd> 重新播放 <kbd>返回</kbd> 返回影视库</div>
      </div>`;
    }
    function cancelNextOverlay() {
      clearInterval(nextTimer); nextTimer = null; nextInfo = null;
      clearOverlay();
      showOsd('progress');
    }

    /* ---------- 进度条与按钮绘制 ---------- */

    function paintProgress(pos, dur, preview) {
      const pct = dur > 0 ? clamp(pos / dur * 100, 0, 100) : 0;
      fillEl.style.width = pct + '%';
      knobEl.style.left = pct + '%';
      const bufPct = dur > 0 && state.buffered ? clamp(state.buffered / dur * 100, 0, 100) : 0;
      bufEl.style.width = Math.max(bufPct, pct) + '%';
      curEl.textContent = fmtTime(pos);
      durEl.textContent = dur > 0 ? fmtTime(dur) : '--:--';
      tvp.classList.toggle('seeking', !!preview);
    }
    function paintPlay() {
      playBtn.innerHTML = (state.paused ? ICON.play : ICON.pause) + `<span>${state.paused ? '播放' : '暂停'}</span>`;
    }
    function paintButtons() {
      rateBtn.innerHTML = ICON.speed + `<span>倍速 ${Number(state.rate || 1)}x</span>`;
      qualBtn.innerHTML = ICON.zoom + `<span>画质 ${P.QLABEL[state.quality] || '1080P'}</span>`;
      const hasEps = !!(info && info.episodes && info.episodes.length > 1);
      epsBtn.style.display = hasEps ? '' : 'none';
      const noPrev = !(info && info.prevId), noNext = !(info && info.nextId);
      prevBtn.classList.toggle('disabled', noPrev);
      nextBtn.classList.toggle('disabled', noNext);
    }
    function paintSub() {
      if (!info) return;
      const ep = (info.season || info.episode) ? `S${String(info.season || 0).padStart(2, '0')}E${String(info.episode || 0).padStart(2, '0')}` : '';
      epEl.textContent = ep || (info.mediaType === 'tv' ? '剧集' : '电影');
      subEl.textContent = [info.mediaType === 'tv' ? '剧集' : '电影', fmtSize(info.size), modeLabel, info.encoderLabel || ''].filter(Boolean).join(' · ');
    }

    /* ---------- OSD 显示 / 隐藏 / 焦点 ---------- */

    function scheduleHide() {
      clearTimeout(hideTimer);
      if (!osdOpen || drawer || seeking || state.paused) return;
      hideTimer = setTimeout(() => { if (!seeking && !drawer && !state.paused) hideOsd(); }, 5000);
    }
    function focusTrack() {
      focusArea = 'progress';
      if (nav) nav.focus(trackEl, { scroll: false });
      hint(HINT_PROGRESS);
    }
    function focusActions(prefer) {
      focusArea = 'actions';
      const el = prefer || lastAction || playBtn;
      if (nav && el && el.isConnected) nav.focus(el, { scroll: false });
      hint(HINT_ACTIONS);
    }
    function showOsd(area) {
      osdOpen = true;
      tvp.classList.remove('osd-hidden');
      tvp.classList.toggle('drawer-open', !!drawer);
      if (area === 'actions') focusActions();
      else if (area === 'progress' || !area) { if (!drawer) focusTrack(); }
      scheduleHide();
    }
    function hideOsd() {
      if (drawer) return;
      if (seeking) { cancelSeek(); return; }
      osdOpen = false; focusArea = 'progress';
      clearTimeout(hideTimer);
      tvp.classList.add('osd-hidden');
      if (nav) nav.blur();
    }

    /* ---------- 定位（暂停 + 步进，OK 确认） ---------- */

    function seekStep() { return Math.max(5, Number(prefs.seekStepTV) || 30); }
    function beginSeek(dir) {
      if (!core) return;
      if (overlayKind) return;
      const dur = state.duration || core.getState().duration || 0;
      if (!seeking) {
        seeking = true;
        seekTarget = core.getState().pos || 0;
        core.pause();
      }
      seekTarget = clamp(seekTarget + dir * seekStep(), 0, dur > 0 ? dur : Number.MAX_SAFE_INTEGER);
      paintProgress(seekTarget, dur, true);
      hint(HINT_SEEK);
      clearTimeout(hideTimer);
    }
    function confirmSeek() {
      if (!seeking) return;
      seeking = false;
      tvp.classList.remove('seeking');
      core.seekTo(seekTarget);
      core.play();
      hint(HINT_PROGRESS);
      scheduleHide();
    }
    function cancelSeek() {
      if (!seeking) return;
      seeking = false;
      tvp.classList.remove('seeking');
      paintProgress(state.pos, state.duration, false);
      core.play();
      hint(HINT_PROGRESS);
      scheduleHide();
    }
    function quickSeek(delta) {
      if (!core) return;
      const dur = state.duration || core.getState().duration || 0;
      const target = clamp((core.getState().pos || 0) + delta, 0, dur > 0 ? dur : Number.MAX_SAFE_INTEGER);
      core.seekTo(target);
      flash(delta > 0 ? ICON.forward : ICON.rewind, (delta > 0 ? '+' : '') + delta + ' 秒 · ' + fmtTime(target));
    }
    function switchEp(dir) {
      if (!info) return;
      const to = dir === 'next' ? info.nextId : info.prevId;
      if (!to) { pill(dir === 'next' ? '已经是最后一集' : '已经是第一集'); return; }
      go('tv/play/' + encodeURIComponent(to));
    }

    /* ---------- 设置面板 ---------- */

    function setRows() {
      const st = core ? core.getState() : state;
      const sk = core ? core.getSkip() : { intro: 0, outro: 0 };
      const pr = core ? core.getPrefs() : prefs;
      return [
        { key: 'rate', label: '倍速播放', value: Number(st.rate || 1) + 'x', hint: '← → 切换' },
        { key: 'quality', label: '画质', value: P.QLABEL[st.quality] || '1080P', hint: '← → 切换，从当前进度续播' },
        { key: 'intro', label: '跳过片头', value: sk.intro > 0 ? fmtTime(sk.intro) : '关闭', hint: '← → ±5 秒 · OK 设为当前 ' + fmtTime(st.pos || 0) },
        { key: 'outro', label: '跳过片尾', value: sk.outro > 0 ? fmtTime(sk.outro) : '关闭', hint: '← → ±5 秒 · OK 设为剩余 ' + fmtTime(Math.max(0, (st.duration || 0) - (st.pos || 0))) },
        { key: 'autoNext', label: '自动连播下一集', value: pr.autoNext ? '开启' : '关闭', hint: '← → / OK 切换' },
        { key: 'seekStep', label: '快进 / 快退步长', value: Math.max(5, Number(pr.seekStepTV) || 30) + ' 秒', hint: '← → 切换' },
        { key: 'exit', label: '退出播放', value: '返回影视库', hint: 'OK 确认退出' },
      ];
    }
    function paintSet() {
      const rows = setRows();
      setIdx = clamp(setIdx, 0, rows.length - 1);
      setList.innerHTML = rows.map((r, i) => `<div class="tvp-srow ${i === setIdx ? 'tv-focused' : ''}" data-tv-focus data-row="${i}" tabindex="-1">
        <div class="tvp-slabel"><b>${esc(r.label)}</b><small>${esc(r.hint || '')}</small></div>
        <div class="tvp-sval">${r.value === '开启' ? '<em class="on">开启</em>' : r.value === '关闭' ? '<em class="off">关闭</em>' : esc(r.value)}</div>
      </div>`).join('');
      const el = setList.querySelector('[data-row="' + setIdx + '"]');
      if (nav && el) nav.focus(el, { scroll: false });
    }
    function openSetDrawer() {
      if (!core || overlayKind) return;
      if (seeking) { seeking = false; tvp.classList.remove('seeking'); }
      drawer = 'set'; setIdx = 0;
      tvp.classList.add('drawer-open');
      setDrawer.hidden = false;
      clearTimeout(hideTimer);
      paintSet();
    }
    function closeSetDrawer() {
      if (drawer !== 'set') return;
      drawer = ''; setDrawer.hidden = true;
      tvp.classList.remove('drawer-open');
      showOsd('actions');
    }
    function adjustSetRow(key, dir) {
      if (!core) return;
      const st = core.getState(), pr = core.getPrefs();
      if (key === 'rate') {
        let i = P.RATES.findIndex((r) => Math.abs(r - (st.rate || 1)) < 0.01);
        if (i < 0) i = 2;
        i = clamp(i + dir, 0, P.RATES.length - 1);
        core.setRate(P.RATES[i]);
        state.rate = P.RATES[i];
      } else if (key === 'quality') {
        let i = P.QUALITIES.indexOf(st.quality);
        if (i < 0) i = 1;
        i = (i + dir + P.QUALITIES.length) % P.QUALITIES.length;
        core.setQuality(P.QUALITIES[i]);
        state.quality = P.QUALITIES[i];
      } else if (key === 'intro' || key === 'outro') {
        const cur = core.getSkip();
        cur[key] = Math.max(0, cur[key] + dir * 5);
        core.setSkip(cur);
      } else if (key === 'autoNext') {
        pr.autoNext = !pr.autoNext;
        P.savePrefs('tv', pr);
      } else if (key === 'seekStep') {
        let i = SET_SEEK_STEPS.indexOf(Number(pr.seekStepTV) || 30);
        if (i < 0) i = 2;
        i = (i + dir + SET_SEEK_STEPS.length) % SET_SEEK_STEPS.length;
        pr.seekStepTV = SET_SEEK_STEPS[i];
        P.savePrefs('tv', pr);
      }
    }
    function activateSetRow(key) {
      if (!core) return;
      const st = core.getState();
      if (key === 'intro') {
        const cur = core.getSkip();
        cur.intro = Math.max(0, Math.floor(st.pos || 0));
        core.setSkip(cur);
        pill('片头已设为 ' + fmtTime(cur.intro), 1800);
      } else if (key === 'outro') {
        const cur = core.getSkip();
        cur.outro = Math.max(0, Math.ceil((st.duration || 0) - (st.pos || 0)));
        core.setSkip(cur);
        pill('片尾已设为 ' + fmtTime(cur.outro), 1800);
      } else if (key === 'exit') {
        go('tv');
        return;
      } else {
        adjustSetRow(key, 1);
      }
    }

    /* ---------- 选集面板 ---------- */

    function openEpsDrawer() {
      if (!info || !info.episodes || info.episodes.length < 2) { pill('本片没有其他剧集'); return; }
      if (seeking) { seeking = false; tvp.classList.remove('seeking'); }
      drawer = 'eps';
      tvp.classList.add('drawer-open');
      epsDrawer.hidden = false;
      clearTimeout(hideTimer);
      epsList.innerHTML = info.episodes.map((ep) => `<button class="tvp-ep ${ep.id === id ? 'on' : ''}" data-tv-focus data-ep="${esc(ep.id)}">
        <b>${esc(ep.label)}</b><span>${esc(String(ep.fileName || '').replace(/\.[^.]+$/, ''))}</span>${ep.id === id ? '<em>当前</em>' : ''}
      </button>`).join('');
      epsCount.textContent = `共 ${info.episodes.length} 集`;
      const act = epsList.querySelector('.tvp-ep.on') || epsList.querySelector('.tvp-ep');
      if (nav && act) nav.focus(act, { scroll: true });
    }
    function closeEpsDrawer() {
      if (drawer !== 'eps') return;
      drawer = ''; epsDrawer.hidden = true;
      tvp.classList.remove('drawer-open');
      showOsd('actions');
    }
    epsList.addEventListener('click', (e) => {
      const b = e.target.closest('[data-ep]');
      if (!b) return;
      const eid = b.dataset.ep;
      if (eid === id) { closeEpsDrawer(); return; }
      go('tv/play/' + encodeURIComponent(eid));
    });

    /* ---------- 操作栏按钮 ---------- */

    actionsEl.addEventListener('click', (e) => {
      const b = e.target.closest('[data-act]');
      if (!b || !core || overlayKind) return;
      lastAction = b;
      const act = b.dataset.act;
      if (act === 'prev') switchEp('prev');
      else if (act === 'next') switchEp('next');
      else if (act === 'play') { core.toggle(); }
      else if (act === 'eps') openEpsDrawer();
      else if (act === 'rate') {
        let i = P.RATES.findIndex((r) => Math.abs(r - (core.getState().rate || 1)) < 0.01);
        if (i < 0) i = 2;
        i = (i + 1) % P.RATES.length;
        core.setRate(P.RATES[i]); state.rate = P.RATES[i];
        paintButtons(); pill('倍速 ' + P.RATES[i] + 'x', 1500);
      } else if (act === 'quality') {
        let i = P.QUALITIES.indexOf(core.getState().quality);
        if (i < 0) i = 1;
        i = (i + 1) % P.QUALITIES.length;
        core.setQuality(P.QUALITIES[i]); state.quality = P.QUALITIES[i];
        paintButtons(); pill('画质 ' + P.QLABEL[P.QUALITIES[i]] + ' · 从当前进度续播', 2200);
      } else if (act === 'settings') openSetDrawer();
      else if (act === 'exit') go('tv');
      scheduleHide();
    });
    actionsEl.addEventListener('mouseover', (e) => {
      const b = e.target.closest('.tvp-btn');
      if (b && !b.classList.contains('disabled') && nav && nav.current !== b && focusArea === 'actions' && !drawer) {
        lastAction = b; nav.focus(b, { scroll: false });
      }
    });

    /* ---------- 焦点导航 ---------- */

    nav = createNav(tvp, (el) => {
      if (el && el.classList && el.classList.contains('tvp-btn')) lastAction = el;
      if (el === trackEl) hint(HINT_PROGRESS);
    });

    /* ---------- 遥控器按键 ---------- */

    function onKey(e) {
      const k = evKey(e);
      if (!k) return;
      // 下一集倒计时覆盖层
      if (overlayKind === 'next') {
        if (k === 'ok' || k === 'playpause') {
          e.preventDefault();
          const n = nextInfo;
          clearInterval(nextTimer); nextTimer = null;
          if (n) go('tv/play/' + encodeURIComponent(n.id));
        } else if (k === 'back') {
          e.preventDefault();
          cancelNextOverlay();
        }
        return;
      }
      if (overlayKind === 'fatal') {
        e.preventDefault();
        if (k === 'ok' || k === 'playpause') { const fn = overlayRetry; clearOverlay(); if (fn) fn(); }
        else if (k === 'menu') { clearOverlay(); if (core) core.retry(true); }
        else if (k === 'back') go('tv');
        return;
      }
      if (overlayKind === 'ended') {
        e.preventDefault();
        if (k === 'ok' || k === 'playpause') { clearOverlay(); if (core) { core.seekTo(0); core.play(); } showOsd('progress'); }
        else if (k === 'back') go('tv');
        return;
      }
      if (overlayKind === 'iso') {
        if (k === 'back') go('tv');
        return;
      }
      if (overlayKind === 'buffer') {
        e.preventDefault();
        if (k === 'back') go('tv');
        return;
      }
      if (drawer === 'eps') {
        e.preventDefault();
        if (k === 'back') { closeEpsDrawer(); return; }
        if (k === 'up' || k === 'down') { if (nav) nav.move(k); }
        else if (k === 'ok') { const c = nav && nav.current; if (c) c.click(); }
        else if (k === 'left' || k === 'right') { if (nav) nav.move(k === 'left' ? 'up' : 'down'); }
        return;
      }
      if (drawer === 'set') {
        e.preventDefault();
        const rows = setRows();
        if (k === 'back') { closeSetDrawer(); return; }
        if (k === 'up') { setIdx = clamp(setIdx - 1, 0, rows.length - 1); paintSet(); return; }
        if (k === 'down') { setIdx = clamp(setIdx + 1, 0, rows.length - 1); paintSet(); return; }
        if (k === 'left' || k === 'right') {
          const r = rows[setIdx];
          if (r && r.key !== 'exit') { adjustSetRow(r.key, k === 'left' ? -1 : 1); paintButtons(); paintSet(); }
          return;
        }
        if (k === 'ok') {
          const r = rows[setIdx];
          if (r) { activateSetRow(r.key); if (drawer === 'set') { paintButtons(); paintSet(); } }
          return;
        }
        if (k === 'menu') { closeSetDrawer(); return; }
        return;
      }
      if (!core) return;

      if (!osdOpen) {
        switch (k) {
          case 'ok':
          case 'playpause': e.preventDefault(); core.toggle(); flash(state.paused ? ICON.play : ICON.pause, state.paused ? '播放' : '暂停'); break;
          case 'left': e.preventDefault(); showOsd('progress'); beginSeek(-1); break;
          case 'right': e.preventDefault(); showOsd('progress'); beginSeek(1); break;
          case 'up': e.preventDefault(); showOsd('progress'); break;
          case 'down': break;
          case 'back': e.preventDefault(); go('tv'); break;
          case 'menu': e.preventDefault(); showOsd('actions'); openSetDrawer(); break;
          case 'ff': e.preventDefault(); quickSeek(30); break;
          case 'rew': e.preventDefault(); quickSeek(-30); break;
          case 'next': e.preventDefault(); switchEp('next'); break;
          case 'prev': e.preventDefault(); switchEp('prev'); break;
          default: break;
        }
        return;
      }

      if (focusArea === 'actions') {
        if (k === 'left' || k === 'right') {
          e.preventDefault();
          if (nav && nav.move(k)) lastAction = nav.current;
          clearTimeout(hideTimer); scheduleHide();
          return;
        }
        if (k === 'down') { e.preventDefault(); focusTrack(); scheduleHide(); return; }
        if (k === 'up') { e.preventDefault(); return; }
        if (k === 'ok') {
          e.preventDefault();
          const c = nav && nav.current;
          if (c) { lastAction = c; c.click(); }
          return;
        }
        if (k === 'back') { e.preventDefault(); hideOsd(); return; }
        if (k === 'menu') { e.preventDefault(); openSetDrawer(); return; }
        if (k === 'playpause') { e.preventDefault(); core.toggle(); return; }
        if (k === 'ff' || k === 'rew') { e.preventDefault(); quickSeek(k === 'ff' ? 30 : -30); return; }
        if (k === 'next' || k === 'prev') { e.preventDefault(); switchEp(k); return; }
        return;
      }

      // 焦点在进度条上
      switch (k) {
        case 'left': e.preventDefault(); if (!seeking) { clearTimeout(hideTimer); } beginSeek(-1); break;
        case 'right': e.preventDefault(); if (!seeking) { clearTimeout(hideTimer); } beginSeek(1); break;
        case 'up': e.preventDefault(); focusActions(); scheduleHide(); break;
        case 'down': e.preventDefault(); hideOsd(); break;
        case 'ok': e.preventDefault(); if (seeking) confirmSeek(); else core.toggle(); break;
        case 'playpause': e.preventDefault(); if (seeking) confirmSeek(); else core.toggle(); break;
        case 'back': e.preventDefault(); if (seeking) cancelSeek(); else hideOsd(); break;
        case 'menu': e.preventDefault(); openSetDrawer(); break;
        case 'ff':
        case 'rew': {
          e.preventDefault();
          const d = k === 'ff' ? 30 : -30;
          if (seeking) {
            const dur = state.duration || 0;
            seekTarget = clamp(seekTarget + d, 0, dur > 0 ? dur : Number.MAX_SAFE_INTEGER);
            paintProgress(seekTarget, dur, true);
          } else quickSeek(d);
          break;
        }
        case 'next': e.preventDefault(); switchEp('next'); break;
        case 'prev': e.preventDefault(); switchEp('prev'); break;
        default: break;
      }
    }
    window.addEventListener('keydown', onKey);

    /* ---------- 播放内核 ---------- */

    core = P.create({
      id, device: 'tv', video,
      on: (evt, data) => {
        if (!alive) return;
        switch (evt) {
          case 'info': {
            info = data;
            titleEl.textContent = info.title || '正在播放';
            const art = info.backdrop || info.poster || '';
            $('#tvpArt').style.backgroundImage = art ? `url('${art.replace(/'/g, '%27')}')` : 'none';
            video.poster = info.poster || '';
            state.duration = Number(info.duration) || state.duration;
            paintSub(); paintButtons();
            if (!info.iso || (info.isoState && info.isoState.cached)) {
              durEl.textContent = state.duration > 0 ? fmtTime(state.duration) : '--:--';
            }
            break;
          }
          case 'state':
            if (data.label) { modeLabel = data.label; paintSub(); }
            break;
          case 'buffer':
            if (data.show) {
              if (data.blocking) { bufferEl.hidden = true; showBlocking(data.title, data.desc); }
              else { bufferEl.hidden = false; bufTxt.textContent = data.title + (data.desc ? ' · ' + data.desc : ''); }
            } else {
              bufferEl.hidden = true;
              if (overlayKind === 'buffer') clearOverlay();
            }
            break;
          case 'toast':
            pill(data.msg || data, 2600);
            break;
          case 'resume':
            pill('已定位到上次观看位置 ' + fmtTime(data), 2400);
            break;
          case 'iso':
            showIso(data);
            break;
          case 'skipEnding':
            pill('即将跳过片尾', 2200);
            break;
          case 'ended':
            bufferEl.hidden = true;
            if (data && data.next) { showNextOverlay(data.next); }
            else { state.paused = true; paintPlay(); showEndedOverlay(); }
            break;
          case 'fatal':
            bufferEl.hidden = true;
            showFatal(data.message, data.fileName, data.at);
            break;
          case 'play':
            state = Object.assign({}, state, data);
            bufferEl.hidden = true;
            if (overlayKind === 'buffer') clearOverlay();
            paintPlay(); paintProgress(state.pos, state.duration, false);
            if (osdOpen) scheduleHide();
            break;
          case 'pause':
            state = Object.assign({}, state, data);
            paintPlay();
            if (seeking) break;
            if (!overlayKind) {
              if (!osdOpen) showOsd(focusArea || 'progress'); else scheduleHide();
            }
            break;
          case 'seeking':
            if (!seeking) flash(ICON.forward, '定位到 ' + fmtTime(data.target));
            break;
          case 'rate':
            state.rate = data;
            paintButtons();
            break;
          case 'time':
            state = Object.assign({}, state, data);
            if (!info) info = data.info;
            if (!seeking) paintProgress(state.pos, state.duration, false);
            break;
          default: break;
        }
      },
    });

    onLeave(() => {
      alive = false;
      clearTimeout(hideTimer); clearTimeout(pillTimer); clearTimeout(flashTimer);
      clearInterval(nextTimer); nextTimer = null;
      window.removeEventListener('keydown', onKey);
      if (nav) nav.blur();
      if (core) { try { core.saveProgress(false); core.destroy(); } catch (e) {} }
      document.documentElement.classList.remove('in-tvplayer');
    });

    paintPlay();
    showOsd('progress');
    try {
      await core.load();
      if (!alive) return;
      state.duration = Number(info.duration) || 0;
      paintSub(); paintButtons();
      booted = true;
      core.begin();
    } catch (e) {
      if (!alive) return;
      showFatal(e.message || String(e), '', 0);
    }
  }

  window.MSTV = { route, createNav, evKey };
})();
