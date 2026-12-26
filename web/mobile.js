/* ============================================================
   MetaStream 手机版（#/m 影视库、#/m/play/:id 全屏播放器）
   手势逻辑参考 Ghosten-Player：
   - 单击 显示/隐藏控件；双击 左 1/3 快退 / 中间 播放暂停 / 右 1/3 快进（默认 15s）
   - 横向拖动 预览并跳转进度；纵向拖动 左半屏亮度 / 右半屏音量
   - 长按 3.0x 倍速，松手恢复；双指捏合缩放画面；锁屏防误触
   ============================================================ */
(function () {
  'use strict';

  const P = window.MSPlayer;
  const ICON = P.ICON;
  const fmtTime = P.fmtTime;
  const clamp = (v, a, b) => Math.max(a, Math.min(b, v));

  function route(view, r, ctx) {
    const rest = r.params.id || '';
    if (rest.indexOf('play/') === 0) return viewPlay(view, decodeURIComponent(rest.slice(5)), ctx);
    return viewHome(view, r, ctx);
  }

  /* ============================================================
     手机版影视库首页
     ============================================================ */
  async function viewHome(view, r, ctx) {
    const { api, esc, ICON: SI, fmtSize, fmtTime: ft, go, onLeave } = ctx;
    const state = { items: [], counts: { all: 0, movie: 0, tv: 0 }, tab: 'all', q: '' };

    view.innerHTML = `<div class="mh fade-in" id="mh">
      <header class="mh-head">
        <div class="mh-brand">
          <span class="mh-logo">M</span>
          <div><div class="mh-name">MetaStream</div><div class="mh-sub">手机版 · 115 影视库</div></div>
        </div>
        <div class="mh-tools">
          <button class="mh-tool" id="mhRefresh" title="刷新">${SI.refresh}</button>
          <button class="mh-tool" id="mhDesk" title="桌面版">${ICON.desktop}</button>
        </div>
      </header>
      <div id="mhBody"></div>
    </div>`;

    const body = view.querySelector('#mhBody');

    const skeleton = () => `<div class="mh-skel">
      <div class="skeleton" style="height:186px;border-radius:20px"></div>
      <div class="mh-skel-grid">${Array.from({ length: 9 }).map(() => `<div><div class="skeleton mh-sk-poster"></div><div class="skeleton mh-sk-line"></div></div>`).join('')}</div>
    </div>`;

    const progressOf = (it) => it.episodeCount > 1 ? (it.seriesPct || 0) : (it.duration > 0 && it.playPos > 0 ? Math.min(100, Math.round(it.playPos / it.duration * 100)) : 0);
    const epOf = (it) => (it.season || it.episode) ? `S${String(it.season || 0).padStart(2, '0')}E${String(it.episode || 0).padStart(2, '0')}` : '';
    const hasProgress = (it) => it.episodeCount > 1 ? ((it.seriesPct || 0) > 0 || (it.watchedCount || 0) > 0) : it.playPos > 20;

    function cardHTML(it) {
      const pct = progressOf(it);
      const art = it.poster || it.backdrop || '';
      const ep = epOf(it);
      const isSeries = it.mediaType === 'tv' && it.episodeCount > 1;
      const tag = it.mediaType === 'tv' ? (isSeries ? `共 ${it.episodeCount} 集` : (ep || '剧集')) : '电影';
      const pctTxt = isSeries ? `已看 ${it.watchedCount || 0}/${it.episodeCount} 集` : `已看 ${pct}%`;
      const sub = isSeries
        ? `${fmtSize(it.size)} · ${it.watchedCount > 0 || pct > 0 ? `已看 ${it.watchedCount || 0}/${it.episodeCount} 集` : `共 ${it.episodeCount} 集`}`
        : `${fmtSize(it.size)}${pct > 0 ? ' · 看到 ' + ft(it.playPos) : ''}`;
      return `<button class="mh-card" data-play="${esc(it.id)}">
        <div class="mh-poster">
          ${art ? `<img src="${esc(art)}" loading="lazy" alt="${esc(it.title)}">` : `<div class="mh-ph">${SI.film}</div>`}
          <span class="mh-tag">${tag}</span>
          ${pct > 0 ? `<span class="mh-pct">${pctTxt}</span>` : ''}
          ${pct > 0 ? `<div class="mh-card-bar"><i style="width:${pct}%"></i></div>` : ''}
        </div>
        <div class="mh-card-t" title="${esc(it.title)}">${esc(it.title)}</div>
        <div class="mh-card-s">${esc(sub)}</div>
      </button>`;
    }

    function heroHTML(it) {
      const art = it.backdrop || it.poster || '';
      const pct = progressOf(it);
      const ep = epOf(it);
      const isSeries = it.mediaType === 'tv' && it.episodeCount > 1;
      const dur = it.duration > 0 ? it.duration : 0;
      return `<button class="mh-hero" data-play="${esc(it.id)}" style="${art ? `background-image:url('${esc(art)}')` : ''}">
        <div class="mh-hero-shade"></div>
        <div class="mh-hero-body">
          <div class="mh-hero-eyebrow">${SI.play} 继续观看</div>
          <div class="mh-hero-title">${esc(it.title)}${isSeries ? ` <em>共 ${it.episodeCount} 集</em>` : (ep ? ` <em>${ep}</em>` : '')}</div>
          <div class="mh-hero-sub">${isSeries
            ? `已看 ${it.watchedCount || 0}/${it.episodeCount} 集${ep ? ` · 上次看到 ${ep}` : ''}`
            : (pct > 0 ? `已看 ${pct}%${dur > 0 ? ' · 剩余 ' + ft(Math.max(0, dur - it.playPos)) : ''}` : (it.mediaType === 'tv' ? '剧集' : '电影'))}</div>
          ${pct > 0 ? `<div class="mh-hero-bar"><i style="width:${pct}%"></i></div>` : ''}
        </div>
        <div class="mh-hero-orb">${SI.play}</div>
      </button>`;
    }

    function paint() {
      const { items, counts, tab, q } = state;
      if (!items.length) {
        body.innerHTML = ctx.emptyState(SI.library, '影视库还是空的', '在桌面版「发现」页选择影片并转存 115 分享后，文件就会出现在这里。',
          `<button class="mh-empty-btn primary" data-go="discover">${SI.compass} 去发现页</button>`);
        return;
      }
      const hero = tab === 'all' && !q ? (items.find(hasProgress) || items[0]) : null;
      const list = items.filter((it) => {
        if (tab === 'movie' && it.mediaType === 'tv') return false;
        if (tab === 'tv' && it.mediaType !== 'tv') return false;
        if (q) {
          const k = q.toLowerCase();
          if ((it.title || '').toLowerCase().indexOf(k) < 0 && (it.fileName || '').toLowerCase().indexOf(k) < 0) return false;
        }
        return true;
      });
      body.innerHTML = `
        ${hero ? heroHTML(hero) : ''}
        <div class="mh-bar">
          <div class="mh-tabs">
            ${[['all', '全部', counts.all], ['movie', '电影', counts.movie], ['tv', '剧集', counts.tv]].map(([k, label, n]) =>
              `<button class="mh-tab ${tab === k ? 'on' : ''}" data-tab="${k}">${label}<small>${n || 0}</small></button>`).join('')}
          </div>
          <div class="mh-search">${SI.search}<input id="mhQ" type="search" placeholder="搜索片名 / 文件名" value="${esc(q)}" autocomplete="off"></div>
        </div>
        ${list.length ? `<div class="mh-grid">${list.map(cardHTML).join('')}</div>`
          : ctx.emptyState(SI.search, '没有匹配的影片', '换个关键词或分类试试。')}
        <div class="mh-foot">共 ${items.length} 部 · 点击海报开始播放</div>`;
      const qi = body.querySelector('#mhQ');
      if (qi) {
        qi.addEventListener('input', () => {
          state.q = qi.value.trim();
          const pos = qi.selectionStart;
          paint();
          const q2 = body.querySelector('#mhQ');
          if (q2) { q2.focus(); try { q2.setSelectionRange(pos, pos); } catch (e) {} }
        });
      }
    }

    async function loadHome() {
      body.innerHTML = skeleton();
      try {
        const data = await api('/api/library?pageSize=200&sort=played&page=1');
        state.items = data.items || [];
        state.counts = data.counts || { all: state.items.length, movie: 0, tv: 0 };
        paint();
      } catch (e) {
        body.innerHTML = ctx.emptyState(SI.alert, '加载影视库失败', e.message || String(e), `<button class="mh-empty-btn primary" id="mhRetry">${SI.refresh} 重试</button>`);
        const rb = body.querySelector('#mhRetry');
        if (rb) rb.addEventListener('click', loadHome);
      }
    }

    const mh = view.querySelector('#mh');
    mh.addEventListener('click', (e) => {
      const pl = e.target.closest('[data-play]');
      if (pl) { go('m/play/' + pl.dataset.play); return; }
      const tb = e.target.closest('[data-tab]');
      if (tb) { state.tab = tb.dataset.tab; paint(); return; }
      const gb = e.target.closest('[data-go]');
      if (gb) { go(gb.dataset.go); return; }
      if (e.target.closest('#mhRefresh')) { loadHome(); return; }
      if (e.target.closest('#mhDesk')) { go('discover'); }
    });
    onLeave(() => { if (view.dataset) delete view.dataset.mobileBound; });

    await loadHome();
  }

  /* ============================================================
     手机版全屏播放器
     ============================================================ */
  async function viewPlay(view, id, ctx) {
    const { esc, fmtSize, toast, go, onLeave, emptyState } = ctx;
    if (!id) { view.innerHTML = emptyState(ICON.alert, '参数缺失', '缺少播放 ID'); return; }

    const prefs = P.loadPrefs('mobile');
    let core = null, info = null, alive = true;
    let state = { pos: 0, duration: 0, paused: true, kind: '', mode: '', rate: Number(prefs.rate) || 1, quality: prefs.quality || '1080' };
    let modeLabel = '直连优先';
    let chromeTimer = null, singleTimer = null, nextTimer = null, flashTimers = {};
    let dragging = false, locked = false, sheetKind = '', overlayKind = '';
    let zoom = 1, bright = clamp(Number(prefs.brightness) || 1, 0.3, 1.5);
    let wakeLock = null;
    const isTouch = ('ontouchstart' in window) || navigator.maxTouchPoints > 0;

    document.documentElement.classList.add('in-mplayer');
    view.innerHTML = `<div class="mp" id="mp">
      <div class="mp-stage" id="mpStage">
        <div class="mp-art" id="mpArt"></div>
        <video id="mpVideo" playsinline webkit-playsinline preload="metadata" poster=""></video>
        <div class="mp-touch" id="mpTouch" aria-hidden="true"></div>
        <div class="mp-buffer" id="mpBuffer" hidden><span class="spinner"></span><span id="mpBufTxt">缓冲中…</span></div>
        <div class="mp-boost" id="mpBoost" hidden>${ICON.speed}<b>3.0x</b><span>倍速播放中</span></div>
        <div class="mp-card" id="mpCard" hidden></div>
        <div class="mp-flash left" id="mpFlashL"></div>
        <div class="mp-flash right" id="mpFlashR"></div>
        <div class="mp-flash center" id="mpFlashC"></div>
        <div class="mp-overlay" id="mpOverlay" hidden></div>
        <div class="mp-chrome" id="mpChrome">
          <div class="mp-top">
            <button class="mp-ic" id="mpBack" aria-label="返回">${ICON.back}</button>
            <div class="mp-head"><b id="mpTitle">加载中…</b><small id="mpSub"></small></div>
            <button class="mp-ic" id="mpLock" aria-label="锁定屏幕">${ICON.lock}</button>
          </div>
          <div class="mp-bottom">
            <div class="mp-seekrow">
              <span class="mp-t" id="mpCur">00:00</span>
              <input class="mp-seek" id="mpSeek" type="range" min="0" max="1" step="1" value="0" aria-label="播放进度">
              <span class="mp-t" id="mpDur">--:--</span>
            </div>
            <div class="mp-btnrow">
              <button class="mp-ic big" id="mpPlay" aria-label="播放/暂停">${ICON.play}</button>
              <button class="mp-chip" id="mpRate">${state.rate}x</button>
              <button class="mp-chip" id="mpQual">${P.QLABEL[state.quality] || '1080P'}</button>
              <button class="mp-chip" id="mpEpsBtn" hidden>选集</button>
              <span class="sp"></span>
              <button class="mp-ic" id="mpMore" aria-label="播放设置">${ICON.sliders}</button>
              <button class="mp-ic" id="mpFull" aria-label="全屏">${ICON.full}</button>
            </div>
          </div>
        </div>
        <button class="mp-unlock" id="mpUnlock" hidden>${ICON.unlock}<span>解锁</span></button>
      </div>
      <div class="mp-sheet-wrap" id="mpSheetWrap" hidden>
        <div class="mp-sheet-mask" id="mpSheetMask"></div>
        <div class="mp-sheet" id="mpSheet"></div>
      </div>
    </div>`;

    const $ = (s) => view.querySelector(s);
    const mp = $('#mp'), video = $('#mpVideo'), touch = $('#mpTouch'), stage = $('#mpStage');
    const overlay = $('#mpOverlay'), sheetWrap = $('#mpSheetWrap'), sheet = $('#mpSheet');
    const seekEl = $('#mpSeek'), curEl = $('#mpCur'), durEl = $('#mpDur'), playBtn = $('#mpPlay');
    const titleEl = $('#mpTitle'), subEl = $('#mpSub'), rateBtn = $('#mpRate'), qualBtn = $('#mpQual'), epsBtn = $('#mpEpsBtn');
    const bufferEl = $('#mpBuffer'), bufTxt = $('#mpBufTxt'), cardEl = $('#mpCard'), boostEl = $('#mpBoost');
    const flashL = $('#mpFlashL'), flashR = $('#mpFlashR'), flashC = $('#mpFlashC'), unlockBtn = $('#mpUnlock');

    video.volume = clamp(Number(prefs.volume), 0, 1);
    applyBright();
    setZoom(1);
    if (!mp.requestFullscreen && !video.webkitEnterFullscreen) $('#mpFull').style.display = 'none';
    if (!isTouch) mp.classList.add('mp-mouse');

    /* ---------- 基础 UI ---------- */

    function paintTime(s) {
      const dur = s.duration || 0;
      if (!dragging) {
        seekEl.max = String(Math.max(1, Math.floor(dur)));
        seekEl.value = String(Math.max(0, Math.min(Math.floor(s.pos), Math.floor(dur || s.pos))));
        seekEl.style.setProperty('--pct', (dur > 0 ? clamp(s.pos / dur * 100, 0, 100) : 0) + '%');
        curEl.textContent = fmtTime(s.pos);
        durEl.textContent = dur > 0 ? fmtTime(dur) : '--:--';
      }
      playBtn.innerHTML = s.paused ? ICON.play : ICON.pause;
    }
    function paintSub() {
      if (!info) return;
      const ep = (info.season || info.episode) ? `S${String(info.season || 0).padStart(2, '0')}E${String(info.episode || 0).padStart(2, '0')}` : '';
      subEl.textContent = [ep, modeLabel, info.encoderLabel || ''].filter(Boolean).join(' · ');
      epsBtn.hidden = !(info.episodes && info.episodes.length > 1);
    }
    function setZoom(v) {
      zoom = clamp(v, 1, 3);
      video.style.transform = zoom > 1.01 ? 'scale(' + zoom.toFixed(3) + ')' : '';
    }
    function applyBright() {
      video.style.filter = Math.abs(bright - 1) > 0.01 ? 'brightness(' + bright.toFixed(2) + ')' : '';
    }
    function showChrome(autoHide) {
      if (locked) return;
      mp.classList.remove('idle');
      clearTimeout(chromeTimer);
      if (autoHide !== false && !state.paused) chromeTimer = setTimeout(hideChrome, 5000);
    }
    function hideChrome(force) {
      if (locked && !force) return;
      clearTimeout(chromeTimer);
      mp.classList.add('idle');
    }
    function toggleChrome() {
      if (locked) return;
      if (!sheetWrap.hidden) { closeSheet(); return; }
      if (mp.classList.contains('idle')) showChrome(); else hideChrome();
    }
    function setLocked(v) {
      locked = v;
      mp.classList.toggle('locked', v);
      unlockBtn.hidden = !v;
      if (v) { hideChrome(true); closeSheet(); }
      else { showChrome(); }
    }
    function flash(el, icon, text) {
      el.innerHTML = (icon || '') + (text ? `<span>${esc(text)}</span>` : '');
      el.classList.add('show');
      clearTimeout(flashTimers[el.id]);
      flashTimers[el.id] = setTimeout(() => el.classList.remove('show'), 700);
    }
    function hideFlash() { [flashL, flashR, flashC].forEach((e) => e.classList.remove('show')); }
    function acquireWake() {
      try {
        if ('wakeLock' in navigator && !wakeLock) {
          navigator.wakeLock.request('screen').then((l) => { wakeLock = l; }).catch(() => {});
        }
      } catch (e) {}
    }
    function releaseWake() { try { if (wakeLock) wakeLock.release(); } catch (e) {} wakeLock = null; }

    /* ---------- 覆盖层：缓冲 / 致命错误 / ISO / 下一集 ---------- */

    function clearOverlay() {
      overlayKind = '';
      overlay.hidden = true;
      overlay.innerHTML = '';
      clearInterval(nextTimer);
      nextTimer = null;
    }
    function showBlocking(title, desc) {
      overlayKind = 'buffer';
      overlay.hidden = false;
      overlay.innerHTML = `<div class="mp-box"><div class="spinner"></div><div class="po-title">${esc(title)}</div>${desc ? `<div class="po-desc">${esc(desc)}</div>` : ''}</div>`;
    }
    function showFatal(message, fileName) {
      overlayKind = 'fatal';
      clearInterval(nextTimer); nextTimer = null;
      overlay.hidden = false;
      overlay.innerHTML = `<div class="mp-box">
        <div class="mp-fatal-ico">${ICON.alert}</div>
        <div class="po-title">无法播放</div>
        <div class="po-desc">${esc(message)}${fileName ? '<br><span class="mp-file">' + esc(fileName) + '</span>' : ''}</div>
        <div class="mp-next-btns">
          <button class="mp-btn primary" data-retry>${ICON.replay} 重试直连</button>
          <button class="mp-btn" data-soft>用软件编码重试</button>
        </div>
      </div>`;
    }
    function showIso(st) {
      overlayKind = 'iso';
      const pct = st.total > 0 ? Math.min(100, Math.round(st.downloaded / st.total * 100)) : 0;
      overlay.hidden = false;
      overlay.innerHTML = `<div class="mp-box">
        <div class="spinner"></div>
        <div class="po-title">正在缓存 ISO 光盘镜像</div>
        <div class="po-desc">ISO 无法被浏览器直接播放，首次播放需先缓存到服务器本地（已缓存 ${fmtSize(st.downloaded)}${st.total > 0 ? ' / ' + fmtSize(st.total) : ''}），完成后自动起播。</div>
        <div class="progress"><i style="width:${pct}%"></i></div>
        <div class="po-desc">${st.error ? esc(st.error) : pct + '%'}</div>
      </div>`;
    }
    function showNextOverlay(next) {
      overlayKind = 'next';
      clearInterval(nextTimer);
      let left = Math.max(3, Number(prefs.nextCountdown) || 5);
      const paint = () => {
        overlay.hidden = false;
        overlay.innerHTML = `<div class="mp-box mp-next">
          <div class="mp-next-ico">${ICON.skipNext}</div>
          <div class="po-title">即将播放下一集</div>
          <div class="po-desc">${esc(next ? next.label + ' · ' + next.fileName : '')}</div>
          <div class="mp-next-count"><b>${left}</b> 秒后自动开始</div>
          <div class="mp-next-btns">
            <button class="mp-btn primary" data-next-now>${ICON.play} 立即播放</button>
            <button class="mp-btn" data-next-cancel>取消</button>
          </div>
        </div>`;
      };
      paint();
      nextTimer = setInterval(() => {
        left--;
        if (left <= 0) {
          clearInterval(nextTimer); nextTimer = null;
          go('m/play/' + next.id);
          return;
        }
        paint();
      }, 1000);
    }

    overlay.addEventListener('click', (e) => {
      if (e.target.closest('[data-next-now]')) {
        const n = nextEpisode();
        clearInterval(nextTimer); nextTimer = null;
        if (n) go('m/play/' + n.id);
        return;
      }
      if (e.target.closest('[data-next-cancel]')) {
        clearOverlay();
        showChrome(false);
        return;
      }
      if (e.target.closest('[data-retry]')) { clearOverlay(); if (core) core.retry(false); return; }
      if (e.target.closest('[data-soft]')) { clearOverlay(); if (core) core.retry(true); return; }
      if (e.target.closest('[data-back-list]')) { go('m'); }
    });
    function nextEpisode() {
      if (!info || !info.nextId || !info.episodes) return null;
      return info.episodes.find((x) => x.id === info.nextId) || null;
    }

    /* ---------- 播放设置 / 选集面板 ---------- */

    function sheetHTML(kind) {
      if (kind === 'eps') {
        const eps = (info && info.episodes) || [];
        const groups = new Map();
        eps.forEach((ep) => {
          const s = ep.season || 0;
          if (!groups.has(s)) groups.set(s, []);
          groups.get(s).push(ep);
        });
        return `<div class="ms-head"><b>选集</b><span>${eps.length} 集</span><button class="ms-close" data-close>${ICON.x}</button></div>
          <div class="ms-body">${Array.from(groups.entries()).map(([season, list]) => `
            <div class="ms-group">第 ${season} 季 · ${list.length} 集</div>
            <div class="ms-eps">${list.map((ep) => {
              const pct = ep.duration > 0 && ep.playPos > 0 ? Math.min(100, Math.round(ep.playPos / ep.duration * 100)) : 0;
              return `<button class="ms-ep ${ep.id === id ? 'on' : ''}" data-ep="${esc(ep.id)}">
                <b>${esc(ep.label)}</b><span>${esc(String(ep.fileName || '').replace(/\.[^.]+$/, ''))}</span>
                ${pct > 0 ? `<i style="width:${pct}%"></i>` : ''}
              </button>`;
            }).join('')}</div>`).join('')}</div>`;
      }
      const st = core ? core.getState() : state;
      const sk = core ? core.getSkip() : { intro: 0, outro: 0 };
      const pr = core ? core.getPrefs() : prefs;
      const remain = Math.max(0, (st.duration || 0) - (st.pos || 0));
      return `<div class="ms-head"><b>播放设置</b><span>${esc(modeLabel)}</span><button class="ms-close" data-close>${ICON.x}</button></div>
        <div class="ms-body">
          <div class="ms-row"><label>倍速</label><div class="ms-chips">
            ${P.RATES.map((r) => `<button class="ms-chip ${Math.abs((st.rate || 1) - r) < 0.01 ? 'on' : ''}" data-rate="${r}">${r}x</button>`).join('')}
          </div></div>
          <div class="ms-row"><label>画质</label><div class="ms-chips">
            ${P.QUALITIES.map((q) => `<button class="ms-chip ${st.quality === q ? 'on' : ''}" data-quality="${q}">${P.QLABEL[q]}</button>`).join('')}
          </div></div>
          <div class="ms-row"><label>跳过片头</label><div class="ms-step">
            <button data-skip="intro" data-delta="-5">−5</button>
            <b>${sk.intro > 0 ? fmtTime(sk.intro) : '关闭'}</b>
            <button data-skip="intro" data-delta="5">+5</button>
            <button class="ms-now" data-skip-set="intro">设为当前 ${fmtTime(st.pos || 0)}</button>
          </div></div>
          <div class="ms-row"><label>跳过片尾</label><div class="ms-step">
            <button data-skip="outro" data-delta="-5">−5</button>
            <b>${sk.outro > 0 ? fmtTime(sk.outro) : '关闭'}</b>
            <button data-skip="outro" data-delta="5">+5</button>
            <button class="ms-now" data-skip-set="outro">设为剩余 ${fmtTime(remain)}</button>
          </div></div>
          <div class="ms-row"><label>自动连播</label>
            <button class="ms-toggle ${pr.autoNext ? 'on' : ''}" data-toggle="autoNext">${pr.autoNext ? '已开启 · 播完自动下一集' : '已关闭'}</button>
          </div>
          <div class="ms-row"><label>画面缩放</label>
            <div class="ms-step"><b>${Math.round(zoom * 100)}%</b><button class="ms-now" data-zoom-reset>恢复 100%</button></div>
          </div>
          <div class="ms-tip">双击左/右两侧快退/快进 · 长按 3 倍速 · 左右滑动调进度 · 左侧上下调亮度 · 右侧上下调音量 · 双指缩放画面</div>
          <div class="ms-info">${esc((info && info.reason) || '')}${info && info.fileName ? '<br>' + esc(info.fileName) : ''}</div>
        </div>`;
    }
    function openSheet(kind) {
      if (locked || !core) return;
      sheetKind = kind;
      sheet.innerHTML = sheetHTML(kind);
      sheetWrap.hidden = false;
      // force reflow so the slide-up transition plays
      void sheetWrap.offsetHeight;
      sheetWrap.classList.add('open');
      clearTimeout(chromeTimer);
    }
    function closeSheet() {
      if (sheetWrap.hidden) return;
      sheetWrap.classList.remove('open');
      sheetWrap.hidden = true;
      sheetKind = '';
      if (!locked && !state.paused) showChrome();
    }
    $('#mpSheetMask').addEventListener('click', closeSheet);
    sheet.addEventListener('click', (e) => {
      if (!core) return;
      const t = e.target.closest('[data-close],[data-rate],[data-quality],[data-skip],[data-skip-set],[data-toggle],[data-zoom-reset],[data-ep]');
      if (!t) return;
      if (t.hasAttribute('data-close')) { closeSheet(); return; }
      if (t.dataset.rate) { core.setRate(Number(t.dataset.rate)); openSheet('settings'); return; }
      if (t.dataset.quality) { core.setQuality(t.dataset.quality); openSheet('settings'); return; }
      if (t.dataset.skip) {
        const k = t.dataset.skip;
        const cur = core.getSkip();
        cur[k] = Math.max(0, cur[k] + Number(t.dataset.delta));
        core.setSkip(cur);
        openSheet('settings');
        toast(k === 'intro' ? (cur.intro > 0 ? '跳过片头：开场 ' + fmtTime(cur.intro) + ' 后自动跳转' : '已关闭跳过片头') : (cur.outro > 0 ? '跳过片尾：剩余 ' + fmtTime(cur.outro) + ' 时跳过' : '已关闭跳过片尾'), 'info', 2200);
        return;
      }
      if (t.dataset.skipSet) {
        const k = t.dataset.skipSet;
        const cur = core.getSkip();
        const st = core.getState();
        cur[k] = k === 'intro' ? Math.max(0, Math.floor(st.pos)) : Math.max(0, Math.ceil((st.duration || 0) - st.pos));
        core.setSkip(cur);
        openSheet('settings');
        toast(k === 'intro' ? '片头已设为 ' + fmtTime(cur.intro) : '片尾已设为 ' + fmtTime(cur.outro), 'ok', 2200);
        return;
      }
      if (t.dataset.toggle === 'autoNext') {
        const pr = core.getPrefs();
        pr.autoNext = !pr.autoNext;
        P.savePrefs('mobile', pr);
        openSheet('settings');
        return;
      }
      if (t.hasAttribute('data-zoom-reset')) { setZoom(1); openSheet('settings'); return; }
      if (t.dataset.ep) {
        const eid = t.dataset.ep;
        closeSheet();
        if (eid !== id) go('m/play/' + encodeURIComponent(eid));
      }
    });

    /* ---------- 控件事件 ---------- */

    $('#mpBack').addEventListener('click', () => go('m'));
    $('#mpLock').addEventListener('click', () => setLocked(true));
    unlockBtn.addEventListener('click', () => setLocked(false));
    playBtn.addEventListener('click', () => { if (core) core.toggle(); showChrome(); });
    rateBtn.addEventListener('click', () => openSheet('settings'));
    qualBtn.addEventListener('click', () => openSheet('settings'));
    $('#mpMore').addEventListener('click', () => openSheet('settings'));
    epsBtn.addEventListener('click', () => openSheet('eps'));
    $('#mpFull').addEventListener('click', toggleFullscreen);

    seekEl.addEventListener('pointerdown', () => { dragging = true; clearTimeout(chromeTimer); });
    seekEl.addEventListener('input', () => {
      dragging = true;
      const v = Number(seekEl.value) || 0;
      const dur = core ? (core.getState().duration || 0) : 0;
      curEl.textContent = fmtTime(v);
      seekEl.style.setProperty('--pct', (dur > 0 ? clamp(v / dur * 100, 0, 100) : 0) + '%');
    });
    const endScrub = () => {
      if (!dragging) return;
      dragging = false;
      const v = Number(seekEl.value) || 0;
      if (core) core.seekTo(v);
      if (!state.paused) showChrome();
    };
    seekEl.addEventListener('change', endScrub);
    seekEl.addEventListener('pointerup', endScrub);

    async function toggleFullscreen() {
      try {
        if (document.fullscreenElement) { await document.exitFullscreen(); return; }
        if (mp.requestFullscreen) {
          await mp.requestFullscreen();
          try { if (screen.orientation && screen.orientation.lock) screen.orientation.lock('landscape').catch(() => {}); } catch (e) {}
        } else if (video.webkitEnterFullscreen) {
          video.webkitEnterFullscreen();
        }
      } catch (e) {}
    }
    const onFsChange = () => {
      const fs = !!document.fullscreenElement;
      const b = $('#mpFull');
      if (b) b.innerHTML = fs ? ICON.fullExit : ICON.full;
    };
    document.addEventListener('fullscreenchange', onFsChange);

    /* ---------- 手势：双击 / 拖动 / 长按倍速 / 捏合缩放 ---------- */

    const G = {
      ptr: new Map(), mode: '', sx: 0, sy: 0, st: 0, moved: false, lp: null,
      lastTapT: 0, lastTapX: 0, lastTapY: 0, startPos: 0, seekTarget: 0, seekDelta: 0,
      baseBright: 1, baseVol: 1, baseZoom: 1, dist0: 1, boostOld: 1,
    };

    function showSeekCard(target, delta, dur) {
      cardEl.hidden = false;
      const pct = dur > 0 ? clamp(target / dur * 100, 0, 100) : 0;
      cardEl.innerHTML = `<div class="mp-card-delta">${delta >= 0 ? ICON.forward : ICON.rewind}<span>${delta >= 0 ? '+' : '−'}${Math.abs(delta)} 秒</span></div>
        <div class="mp-card-time">${fmtTime(target)}<small> / ${dur > 0 ? fmtTime(dur) : '--:--'}</small></div>
        <div class="mp-card-bar"><i style="width:${pct}%"></i></div>`;
    }
    function showLevel(icon, ratio) {
      cardEl.hidden = false;
      cardEl.innerHTML = `<div class="mp-card-level">${icon}<div class="mp-card-bar"><i style="width:${Math.round(clamp(ratio, 0, 1) * 100)}%"></i></div></div>`;
    }
    function hideCard() { cardEl.hidden = true; }

    function onDown(e) {
      if (!core || overlayKind || locked) return;
      if (e.pointerType === 'mouse' && e.button !== 0) return;
      try { touch.setPointerCapture(e.pointerId); } catch (err) {}
      G.ptr.set(e.pointerId, { x: e.clientX, y: e.clientY });
      if (G.ptr.size === 2) {
        clearTimeout(G.lp); G.lp = null;
        G.mode = 'pinch';
        const pts = Array.from(G.ptr.values());
        G.dist0 = Math.hypot(pts[0].x - pts[1].x, pts[0].y - pts[1].y) || 1;
        G.baseZoom = zoom;
        G.moved = true;
        if (!sheetWrap.hidden) closeSheet();
        return;
      }
      if (G.ptr.size > 2) return;
      G.sx = e.clientX; G.sy = e.clientY; G.st = performance.now(); G.moved = false; G.mode = '';
      clearTimeout(G.lp);
      G.lp = setTimeout(() => {
        if (G.mode === '' && !G.moved && G.ptr.size === 1 && core) {
          G.mode = 'speed';
          G.boostOld = core.getState().rate || 1;
          core.setRate(3, true);
          boostEl.hidden = false;
          try { navigator.vibrate && navigator.vibrate(12); } catch (err) {}
        }
      }, 420);
    }

    function onMove(e) {
      if (!G.ptr.has(e.pointerId)) return;
      G.ptr.set(e.pointerId, { x: e.clientX, y: e.clientY });
      if (G.mode === 'pinch' && G.ptr.size >= 2) {
        const pts = Array.from(G.ptr.values());
        const d = Math.hypot(pts[0].x - pts[1].x, pts[0].y - pts[1].y) || 1;
        setZoom(G.baseZoom * (d / G.dist0));
        e.preventDefault();
        return;
      }
      if (G.ptr.size !== 1 || G.mode === 'speed') { e.preventDefault(); return; }
      const dx = e.clientX - G.sx, dy = e.clientY - G.sy;
      if (!G.moved && Math.hypot(dx, dy) > 14) G.moved = true;
      if (G.mode === '') {
        if (!G.moved) return;
        clearTimeout(G.lp); G.lp = null;
        if (Math.abs(dx) > Math.abs(dy)) {
          G.mode = 'seek';
          G.startPos = core.getState().pos || 0;
          hideFlash();
        } else {
          G.mode = G.sx < (touch.clientWidth || window.innerWidth) / 2 ? 'bright' : 'volume';
          G.baseBright = bright;
          G.baseVol = video.volume;
          hideFlash();
        }
      }
      if (G.mode === 'seek') {
        const dur = core.getState().duration || 0;
        G.seekDelta = Math.round(dx);
        G.seekTarget = clamp(G.startPos + G.seekDelta, 0, dur > 0 ? dur : Number.MAX_SAFE_INTEGER);
        showSeekCard(G.seekTarget, G.seekDelta, dur);
      } else if (G.mode === 'bright') {
        bright = clamp(G.baseBright - (dy / 300) * 1.2, 0.3, 1.5);
        applyBright();
        showLevel(ICON.sun, (bright - 0.3) / 1.2);
      } else if (G.mode === 'volume') {
        const v = clamp(G.baseVol - dy / 300, 0, 1);
        video.volume = v;
        video.muted = v <= 0.001;
        showLevel(v <= 0.001 ? ICON.volumeMute : ICON.volume, v);
      }
      e.preventDefault();
    }

    function finishPointer(e, cancelled) {
      if (!G.ptr.has(e.pointerId)) return;
      G.ptr.delete(e.pointerId);
      if (G.mode === 'pinch') {
        if (G.ptr.size < 2) { G.mode = ''; if (zoom < 1.05) setZoom(1); }
        return;
      }
      const mode = G.mode;
      G.mode = '';
      clearTimeout(G.lp); G.lp = null;
      if (mode === 'speed') {
        if (core) core.setRate(G.boostOld, true);
        boostEl.hidden = true;
        flash(flashC, null, '恢复 ' + (Number(G.boostOld) || 1) + 'x');
        return;
      }
      if (mode === 'seek') {
        hideCard();
        if (!cancelled && core && G.seekTarget !== G.startPos) core.seekTo(G.seekTarget);
        return;
      }
      if (mode === 'bright') {
        hideCard();
        prefs.brightness = Number(bright.toFixed(2));
        P.savePrefs('mobile', prefs);
        return;
      }
      if (mode === 'volume') {
        hideCard();
        prefs.volume = video.muted ? 0 : Number(video.volume.toFixed(2));
        P.savePrefs('mobile', prefs);
        return;
      }
      if (cancelled || G.moved || !core) return;

      // ---- 单击 / 双击判定 ----
      const now = performance.now(), x = e.clientX, y = e.clientY;
      if (now - G.lastTapT < 300 && Math.hypot(x - G.lastTapX, y - G.lastTapY) < 60) {
        G.lastTapT = 0;
        clearTimeout(singleTimer);
        onDoubleTap(x, y);
        return;
      }
      G.lastTapT = now; G.lastTapX = x; G.lastTapY = y;
      clearTimeout(singleTimer);
      singleTimer = setTimeout(() => { singleTimer = null; toggleChrome(); }, 260);
    }

    function onDoubleTap(x, y) {
      if (!core) return;
      const w = touch.clientWidth || window.innerWidth || 1;
      const step = Math.max(5, Number(prefs.seekStepPhone) || 15);
      const zone = x / w;
      if (zone < 0.33) {
        core.seekBy(-step);
        flash(flashL, ICON.rewind15, '-' + step + ' 秒');
      } else if (zone > 0.67) {
        core.seekBy(step);
        flash(flashR, ICON.forward15, '+' + step + ' 秒');
      } else {
        const paused = core.getState().paused;
        if (paused) core.play(); else core.pause();
        flash(flashC, paused ? ICON.play : ICON.pause, paused ? '播放' : '暂停');
      }
    }

    touch.addEventListener('pointerdown', onDown);
    touch.addEventListener('pointermove', onMove);
    touch.addEventListener('pointerup', (e) => finishPointer(e, false));
    touch.addEventListener('pointercancel', (e) => finishPointer(e, true));
    touch.addEventListener('contextmenu', (e) => e.preventDefault());
    // 鼠标滚轮（桌面调试）：上下滚动调音量
    touch.addEventListener('wheel', (e) => {
      if (!core) return;
      e.preventDefault();
      const v = clamp(video.volume - (e.deltaY > 0 ? 0.05 : -0.05), 0, 1);
      video.volume = v; video.muted = v <= 0.001;
      showLevel(v <= 0.001 ? ICON.volumeMute : ICON.volume, v);
      clearTimeout(flashTimers.wheel);
      flashTimers.wheel = setTimeout(hideCard, 800);
    }, { passive: false });

    /* ---------- 播放内核 ---------- */

    core = P.create({
      id, device: 'mobile', video,
      on: (evt, data) => {
        if (!alive) return;
        switch (evt) {
          case 'info': {
            info = data;
            titleEl.textContent = info.title || '正在播放';
            const art = info.backdrop || info.poster || '';
            $('#mpArt').style.backgroundImage = art ? `url('${art.replace(/'/g, '%27')}')` : 'none';
            video.poster = info.poster || '';
            state.duration = Number(info.duration) || state.duration;
            paintSub();
            paintTime(Object.assign({}, state, { duration: state.duration }));
            break;
          }
          case 'state':
            if (data.label) modeLabel = data.label;
            paintSub();
            break;
          case 'buffer':
            if (data.show) {
              if (data.blocking) showBlocking(data.title, data.desc);
              else { bufferEl.hidden = false; bufTxt.textContent = data.title + (data.desc ? ' · ' + data.desc : ''); }
            } else {
              bufferEl.hidden = true;
              if (overlayKind === 'buffer') clearOverlay();
            }
            break;
          case 'toast':
            toast(data.msg || data, data.kind || 'info', 2600);
            break;
          case 'resume':
            toast('已定位到上次观看位置 ' + fmtTime(data), 'info', 2400);
            break;
          case 'iso':
            showIso(data);
            break;
          case 'skipEnding':
            toast('即将跳过片尾', 'info', 2200);
            break;
          case 'ended':
            bufferEl.hidden = true;
            if (data && data.next) { showNextOverlay(data.next); }
            else { clearOverlay(); showChrome(false); }
            break;
          case 'fatal':
            bufferEl.hidden = true;
            showFatal(data.message, data.fileName);
            break;
          case 'play':
            state = Object.assign({}, state, data);
            releaseWake(); acquireWake();
            paintTime(state);
            clearOverlay2();
            showChrome();
            break;
          case 'pause':
            state = Object.assign({}, state, data);
            releaseWake();
            paintTime(state);
            if (!locked && !overlayKind && !sheetKind) showChrome(false);
            break;
          case 'seeking':
            if (!dragging) flash(flashC, null, fmtTime(data.target));
            break;
          case 'rate':
            state.rate = data;
            rateBtn.textContent = Number(data) + 'x';
            break;
          case 'time':
            state = Object.assign({}, state, data);
            paintTime(state);
            if (!info) { info = data.info; }
            break;
          default: break;
        }
      },
    });

    // 'play' 时隐藏阻塞层，但不关闭下一集/ISO/错误层
    function clearOverlay2() {
      if (overlayKind === 'buffer') clearOverlay();
    }

    // 页面回到前台时重新申请屏幕常亮
    const onVisible = () => { if (document.visibilityState === 'visible' && core && !state.paused) acquireWake(); };
    document.addEventListener('visibilitychange', onVisible);

    onLeave(() => {
      alive = false;
      clearTimeout(chromeTimer); clearTimeout(singleTimer); clearTimeout(G.lp);
      clearInterval(nextTimer); nextTimer = null;
      Object.keys(flashTimers).forEach((k) => clearTimeout(flashTimers[k]));
      document.removeEventListener('fullscreenchange', onFsChange);
      document.removeEventListener('visibilitychange', onVisible);
      if (document.fullscreenElement) { try { document.exitFullscreen().catch(() => {}); } catch (e) {} }
      try { if (screen.orientation && screen.orientation.unlock) screen.orientation.unlock(); } catch (e) {}
      releaseWake();
      if (core) { try { core.saveProgress(false); core.destroy(); } catch (e) {} }
      document.documentElement.classList.remove('in-mplayer');
    });

    showChrome(false);
    try {
      await core.load();
      if (!alive) return;
      state.duration = Number(info.duration) || 0;
      paintSub();
      core.begin();
    } catch (e) {
      if (!alive) return;
      overlayKind = 'fatal';
      overlay.hidden = false;
      overlay.innerHTML = `<div class="mp-box"><div class="mp-fatal-ico">${ICON.alert}</div><div class="po-title">无法开始播放</div><div class="po-desc">${esc(e.message || String(e))}</div><div class="mp-next-btns"><button class="mp-btn primary" data-back-list>返回影视库</button></div></div>`;
    }
  }

  window.MSMobile = { route };
})();
