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
  const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

  const SET_SEEK_STEPS = [10, 15, 30, 60, 90];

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

  const D = window.MSDevice;

  /* ============================================================
     TV 会话：页面 / 图层焦点管理、遥控器按键分发、虚拟键盘输入
     ============================================================ */
  function isTextLike(el) {
    if (!el || !el.tagName) return false;
    if (el.tagName === 'TEXTAREA') return true;
    if (el.tagName === 'INPUT') return ['search', 'text', 'password', 'url', 'number', 'email', 'tel'].indexOf(el.type || 'text') >= 0;
    return false;
  }
  function isSelectLike(el) {
    if (!el || !el.tagName) return false;
    return el.tagName === 'SELECT' || (el.tagName === 'INPUT' && el.type === 'color');
  }

  function startSession(view, ctx) {
    const layers = [];            // 图层栈：{ wrap, close, nav, opts, opener, lastFocus }
    let backFn = null;
    let alive = true;
    let clockTimer = null;
    let refreshSeq = 0;
    let lastPageFocus = null;

    const pageNav = createNav(view, (el) => { if (!isTextLike(el)) lastPageFocus = el; });

    const topLayer = () => layers[layers.length - 1] || null;
    const activeNav = () => { const t = topLayer(); return t ? t.nav : pageNav; };
    const activeRoot = () => { const t = topLayer(); return t ? t.wrap : view; };

    function pickIn(root, nav, sel, prefer) {
      if (!root || !root.isConnected) return false;
      let el = null;
      if (sel) { try { el = root.querySelector(sel); } catch (e) {} }
      const all = nav.list();
      if (el && all.indexOf(el) >= 0) { nav.focus(el, { scroll: true }); return true; }
      if (!all.length) return false;
      const target = (prefer && all.indexOf(prefer) >= 0) ? prefer : all[0];
      nav.focus(target, { scroll: true });
      return true;
    }

    function pageRefresh(sel) {
      const seq = ++refreshSeq;
      requestAnimationFrame(() => {
        if (!alive || seq !== refreshSeq) return;
        const top = topLayer();
        if (top) {
          if (!top.wrap.isConnected) return;
          const cur = top.nav.current;
          const prefer = cur && cur.isConnected ? cur : (top.lastFocus && top.lastFocus.isConnected ? top.lastFocus : null);
          pickIn(top.wrap, top.nav, sel, prefer);
        } else {
          const cur = pageNav.current;
          const prefer = cur && cur.isConnected ? cur : (lastPageFocus && lastPageFocus.isConnected ? lastPageFocus : null);
          pickIn(view, pageNav, sel, prefer);
        }
      });
    }

    function layerPush(wrap, close, opts) {
      opts = opts || {};
      const parent = topLayer();
      const opener = parent ? (parent.nav.current || parent.lastFocus) : (pageNav.current || lastPageFocus);
      const entry = { wrap, close, opts, opener, lastFocus: null, nav: null };
      entry.nav = createNav(wrap, (el) => { if (!isTextLike(el)) entry.lastFocus = el; });
      layers.push(entry);
    }
    function layerPop(wrap) {
      const i = layers.findIndex((l) => l.wrap === wrap);
      if (i < 0) return;
      const entry = layers.splice(i, 1)[0];
      try { entry.nav.blur(); } catch (e) {}
      const seq = ++refreshSeq;
      requestAnimationFrame(() => {
        if (!alive || seq !== refreshSeq) return;
        const top = topLayer();
        if (top) {
          const prefer = (top.nav.current && top.nav.current.isConnected) ? top.nav.current
            : (entry.opener && top.wrap.contains(entry.opener) ? entry.opener : top.lastFocus);
          pickIn(top.wrap, top.nav, null, prefer && prefer.isConnected ? prefer : null);
        } else {
          const prefer = entry.opener && view.contains(entry.opener) ? entry.opener : lastPageFocus;
          pickIn(view, pageNav, null, prefer && prefer.isConnected ? prefer : null);
        }
      });
    }
    function layerRefresh(wrap, sel) {
      const top = topLayer();
      if (!top || top.wrap !== wrap) return;
      pageRefresh(sel);
    }

    const dev = {
      kind: 'tv', tf: 'data-tv-focus',
      go(p) { ctx.go('tv/' + p); },
      exitToDesktop() {
        if (window.MSApp && typeof window.MSApp.finishApp === 'function') { window.MSApp.finishApp(); return; }
        ctx.go('discover');
      },
      setBack(fn) { backFn = fn; },
      pageRefresh, layerPush, layerPop, layerRefresh,
    };

    /* ---------- 时钟 ---------- */
    function paintClock() {
      const d = new Date();
      const txt = String(d.getHours()).padStart(2, '0') + ':' + String(d.getMinutes()).padStart(2, '0');
      document.querySelectorAll('[data-tv-clock]').forEach((el) => { el.textContent = txt; });
    }

    /* ---------- 虚拟键盘（遥控器输入文本） ---------- */
    const KB_LAYOUT = {
      abc: ['1234567890', 'qwertyuiop', 'asdfghjkl', 'zxcvbnm'],
      ABC: ['1234567890', 'QWERTYUIOP', 'ASDFGHJKL', 'ZXCVBNM'],
      sym: ['!@#$%^&*()', '-_=+[]{}', ';:\'",.<>', '/?\\|~`'],
    };

    function openKeyboard(input) {
      let layout = 'abc';
      let buf = String(input.value || '');
      const multi = input.tagName === 'TEXTAREA';
      const label = input.getAttribute('aria-label') || input.getAttribute('placeholder') || '输入内容';
      const previewHTML = () => (buf ? `<span>${esc(buf)}</span>` : '<span class="ds-kb-empty">（空）</span>') + '<i class="ds-kb-caret"></i>';

      function kbHTML() {
        const rows = KB_LAYOUT[layout];
        const nextLayout = layout === 'abc' ? 'ABC' : layout === 'ABC' ? 'sym' : 'abc';
        const nextLabel = layout === 'abc' ? '大写' : layout === 'ABC' ? '符号' : '小写';
        return `<div class="ds-kb">
          <div class="ds-sheet-head">
            <div class="ds-sheet-title"><b>${esc(label)}</b><span>方向键选字 · OK 输入字符 · 返回 取消</span></div>
            <button class="ds-icon-btn" data-kb-cancel aria-label="关闭">${ICON.x}</button>
          </div>
          <div class="ds-kb-preview" id="dsKbPrev">${previewHTML()}</div>
          <div class="ds-kb-keys">
            ${rows.map((row) => `<div class="ds-kb-row">${Array.from(row).map((ch) => `<button class="ds-kb-key" data-tv-focus data-kb="${esc(ch)}">${esc(ch)}</button>`).join('')}</div>`).join('')}
            <div class="ds-kb-row ds-kb-special">
              <button class="ds-kb-key wide" data-tv-focus data-kb-layout="${nextLayout}">${nextLabel}</button>
              ${multi ? `<button class="ds-kb-key wide" data-tv-focus data-kb="\n">换行</button>` : ''}
              <button class="ds-kb-key wide" data-tv-focus data-kb=" ">空格</button>
              <button class="ds-kb-key wide" data-tv-focus data-kb-bs>${ICON.back} 退格</button>
              <button class="ds-kb-key wide" data-tv-focus data-kb-clear>清空</button>
              <button class="ds-kb-key wide accent" data-tv-focus data-kb-done>${ICON.check} 完成</button>
            </div>
          </div>
          <div class="ds-kb-hint">完成后会写入输入框并触发搜索 / 保存；按返回键取消不修改原内容。</div>
        </div>`;
      }

      const layer = D.openLayer(dev, { variant: 'kb', html: kbHTML(), focusSel: '.ds-kb-row [data-tv-focus]' });
      const paintPrev = () => {
        const el = layer.panel.querySelector('#dsKbPrev');
        if (el) el.innerHTML = previewHTML();
      };
      layer.panel.addEventListener('click', (e) => {
        const b = e.target.closest('[data-kb],[data-kb-bs],[data-kb-clear],[data-kb-layout],[data-kb-done],[data-kb-cancel]');
        if (!b) return;
        if (b.hasAttribute('data-kb-cancel')) { layer.close(); return; }
        if (b.hasAttribute('data-kb-done')) {
          const val = buf;
          layer.close();
          input.value = val;
          input.dispatchEvent(new Event('input', { bubbles: true }));
          input.dispatchEvent(new Event('change', { bubbles: true }));
          const bar = input.closest('.ds-searchbar');
          if (bar) { const go = bar.querySelector('#dsGo'); if (go) go.click(); }
          return;
        }
        if (b.hasAttribute('data-kb-layout')) {
          layout = b.getAttribute('data-kb-layout') || 'abc';
          layer.setHTML(kbHTML(), '.ds-kb-row [data-tv-focus]');
          return;
        }
        if (b.hasAttribute('data-kb-bs')) { buf = buf.slice(0, -1); paintPrev(); return; }
        if (b.hasAttribute('data-kb-clear')) { buf = ''; paintPrev(); return; }
        const ch = b.getAttribute('data-kb');
        if (ch != null) { buf += ch; paintPrev(); }
      });
    }

    function stepSelectLike(el, dir) {
      if (el.tagName === 'SELECT') {
        const n = el.options.length;
        if (!n) return;
        el.selectedIndex = (el.selectedIndex + dir + n) % n;
        el.dispatchEvent(new Event('change', { bubbles: true }));
        return;
      }
      if (el.tagName === 'INPUT' && el.type === 'color') {
        const list = (D && D.ACCENTS) || [];
        if (!list.length) return;
        const cur = String(el.value || '').toLowerCase();
        let i = list.indexOf(cur);
        i = i < 0 ? (dir > 0 ? 0 : list.length - 1) : (i + dir + list.length) % list.length;
        el.value = list[i];
        el.dispatchEvent(new Event('input', { bubbles: true }));
        el.dispatchEvent(new Event('change', { bubbles: true }));
      }
    }

    /* ---------- 遥控器按键 ---------- */
    function onKey(e) {
      if (!alive) return;
      if (e.defaultPrevented) return;
      const k = evKey(e);
      if (!k) return;
      const top = topLayer();
      const nav = top ? top.nav : pageNav;
      const root = top ? top.wrap : view;
      const ae = document.activeElement;
      const editing = isTextLike(ae) && root.contains(ae);

      if (top && typeof top.opts.onKey === 'function') {
        if (top.opts.onKey(e, k) === true || e.defaultPrevented) return;
      }

      if (editing) {
        if (k === 'left' || k === 'right') return;                       // 移动光标，交给输入框
        if (k === 'ok' || k === 'menu') { e.preventDefault(); e.stopPropagation(); openKeyboard(ae); return; }
        if (k === 'back') {
          if (e.key === 'Backspace' || e.keyCode === 8) return;          // 退格删除字符
          e.preventDefault(); e.stopPropagation();
          const prev = top ? top.lastFocus : lastPageFocus;
          ae.blur();
          pickIn(root, nav, null, prev && prev.isConnected ? prev : null);
          return;
        }
        if (k === 'up' || k === 'down') {
          e.preventDefault(); e.stopPropagation();
          ae.blur();
          const moved = nav.current ? nav.move(k) : false;
          if (!moved) pickIn(root, nav, null, null);
          return;
        }
        return;                                                          // 其它可打印字符直接输入
      }

      if (isSelectLike(ae) && root.contains(ae)) {
        if (k === 'left' || k === 'right' || k === 'ok') {
          e.preventDefault(); e.stopPropagation();
          stepSelectLike(ae, k === 'left' ? -1 : 1);
          return;
        }
      }

      if (k === 'left' || k === 'right' || k === 'up' || k === 'down') {
        e.preventDefault(); e.stopPropagation();
        nav.move(k);
        return;
      }
      if (k === 'ok') {
        e.preventDefault(); e.stopPropagation();
        const cur = nav.current;
        if (cur) cur.click();
        return;
      }
      if (k === 'back') {
        e.preventDefault(); e.stopPropagation();
        if (top) {
          if (typeof top.opts.onBack === 'function') top.opts.onBack(); else top.close();
          return;
        }
        if (backFn) backFn();
        return;
      }
      if (k === 'menu') { e.preventDefault(); e.stopPropagation(); }
    }

    function destroy() {
      if (!alive) return;
      alive = false;
      window.removeEventListener('keydown', onKey);
      clearInterval(clockTimer);
      try { pageNav.blur(); } catch (e) {}
      layers.forEach((l) => { try { l.nav.blur(); } catch (e) {} });
      layers.length = 0;
      document.querySelectorAll('#layers .ds-layer.ds-tv').forEach((el) => el.remove());
    }

    window.addEventListener('keydown', onKey);
    paintClock();
    clockTimer = setInterval(paintClock, 10000);

    return { dev, destroy, pageRefresh };
  }

  function route(view, r, ctx) {
    const rest = r.params.id || '';
    if (rest.indexOf('play/') === 0) return viewPlay(view, decodeURIComponent(rest.slice(5)), ctx);
    const s = startSession(view, ctx);
    ctx.onLeave(() => s.destroy());
    if (rest.indexOf('detail') === 0) return D.viewDetail(view, r, ctx, s.dev);
    if (rest.indexOf('search') === 0) return D.viewSearch(view, r, ctx, s.dev);
    if (rest.indexOf('settings') === 0) return D.viewSettings(view, r, ctx, s.dev);
    if (rest.indexOf('discover') === 0) return D.viewDiscover(view, r, ctx, s.dev);
    return D.viewLibrary(view, r, ctx, s.dev);
  }

  /* ============================================================
     TV 播放器
     ============================================================ */
  async function viewPlay(view, id, ctx) {
    { const u = (ctx.S && ctx.S.auth && ctx.S.auth.user) || {}; if (!u.canPlay) { view.innerHTML = ctx.emptyState(ICON.lock, '当前账号不能播放', '访客账号仅可浏览影视库与发现页，请使用管理员或成员账号登录。'); return; } }
    const { esc, fmtSize, go, onLeave, emptyState, copyText, probeDesc, audioDescOf, api } = ctx;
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
    let moviePlaylist = null;   // 非剧集时「片单」抽屉的电影列表

    document.documentElement.classList.add('in-tvplayer');
    view.innerHTML = `<div class="tvp" id="tvp">
      <div class="tvp-art" id="tvpArt"></div>
      <video id="tvpVideo" playsinline webkit-playsinline preload="metadata" referrerpolicy="no-referrer"></video>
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
          <button class="tvp-btn" data-tv-focus data-act="sub" id="tvpSubBtn"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"><rect x="2.5" y="4.5" width="19" height="15" rx="3"/><path d="M10.5 10a2.5 2.5 0 1 0 0 4M17.5 10a2.5 2.5 0 1 0 0 4"/></svg><span>字幕</span></button>
          <button class="tvp-btn" data-tv-focus data-act="settings" id="tvpSet">${ICON.gear}<span>设置</span></button>
          <button class="tvp-btn" data-tv-focus data-act="exit" id="tvpExit">${ICON.back}<span>退出</span></button>
        </div>
        <div class="tvp-hints" id="tvpHints"></div>
      </div>
      <aside class="tvp-drawer" id="tvpEpsDrawer" hidden>
        <div class="tvp-drawer-head"><h3>${ICON.list} <b id="tvpEpsTitle">选集</b></h3><span id="tvpEpsCount"></span></div>
        <div class="tvp-eps" id="tvpEpsList"></div>
      </aside>
      <aside class="tvp-drawer tvp-set-drawer" id="tvpSetDrawer" hidden>
        <div class="tvp-drawer-head"><h3>${ICON.gear} 播放设置</h3><span>← → 调整 · OK 确认 · 返回</span></div>
        <div class="tvp-set" id="tvpSetList"></div>
      </aside>
      <aside class="tvp-drawer" id="tvpSubDrawer" hidden style="width:min(30em,48vw)">
        <div class="tvp-drawer-head"><h3><b>字幕</b></h3><span>方向键选择 · OK 确认 · 返回关闭</span></div>
        <div class="tvp-set" id="tvpSubList" style="display:block"></div>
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
    const epsDrawer = $('#tvpEpsDrawer'), epsList = $('#tvpEpsList'), epsCount = $('#tvpEpsCount'), epsTitle = $('#tvpEpsTitle');
    const setDrawer = $('#tvpSetDrawer'), setList = $('#tvpSetList');
    const subDrawer = $('#tvpSubDrawer'), subList = $('#tvpSubList'), subBtn = $('#tvpSubBtn');
    let subDrawerCleanup = null, subFocusTimer = null, subObs = null;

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
    let fatalAt = 0;
    function runFatalAct(act, at) {
      if (act === 'external') { if (core) core.openExternalPlayer(); return; }
      if (act === 'retry') { clearOverlay(); if (core) core.retry(false); return; }
      if (act === 'remux') { clearOverlay(); if (core) core.startServerFallback(at, false); return; }
      if (act === 'soft') { clearOverlay(); if (core) core.startServerFallback(at, true); return; }
      if (act === 'login') { go('tv/settings?tab=pan115'); return; }
    }
    function showFatal(message, fileName, at, directFailed, authRequired) {
      overlayKind = 'fatal';
      fatalAt = Number(at) || 0;
      overlayEl.hidden = false;
      tvp.classList.add('has-overlay');
      const relayOK = !!(info && info.canRelay);
      const hasExt = !!(info && info.externalDirectUrl);
      const acts = authRequired
        ? [['login', '去重新登录'], ['retry', '重试']]
        : directFailed
          ? [['retry', '重试 302 直连'], ...(hasExt ? [['external', '外部播放器 302 原画']] : []), ...(relayOK ? [['remux', '服务器转封装（耗上行）']] : [])]
          : [['retry', '重试直连'], ...(relayOK ? [['soft', '服务器转码兜底']] : [])];
      overlayEl.innerHTML = `<div class="tvp-box">
        <div class="tvp-fatal-ico">${ICON.alert}</div>
        <div class="po-title">${authRequired ? '115 网盘登录已失效' : (directFailed ? '302 直连未建立' : '无法播放')}</div>
        <div class="po-desc">${esc(message)}${fileName ? '<br><span class="tvp-file">' + esc(fileName) + '</span>' : ''}</div>
        <div style="display:flex;gap:0.6em;justify-content:center;flex-wrap:wrap;margin-top:0.9em">${acts.map(([a, label], i) => `<button class="tvp-btn ${i === 0 ? 'tv-focused' : ''}" data-fatal-act="${a}" data-tv-focus>${label}</button>`).join('')}</div>
        <div class="tvp-box-keys"><kbd>方向键</kbd> 选择 <kbd>OK</kbd> 确认 <kbd>返回</kbd> 退出</div>
      </div>`;
      if (nav) {
        const first = overlayEl.querySelector('[data-fatal-act]');
        if (first) nav.focus(first, { scroll: false });
      }
      overlayRetry = () => runFatalAct('retry', fatalAt);
    }
    function showIso(st) {
      if (drawer) return;
      overlayKind = 'iso';
      const pct = st.total > 0 ? Math.min(100, Math.round(st.downloaded / st.total * 100)) : 0;
      overlayEl.hidden = false;
      tvp.classList.add('has-overlay');
      overlayEl.innerHTML = `<div class="tvp-box">
        <div class="spinner"></div>
        <div class="po-title">正在准备 ISO 光盘镜像</div>
        <div class="po-desc">该 ISO 无法按需直通读取，已回退为缓存到服务器本地（已缓存 ${fmtSize(st.downloaded)}${st.total > 0 ? ' / ' + fmtSize(st.total) : ''}），完成后自动起播；离开播放页会自动停止并清理。</div>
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
      // 快照过期导致 dur=0 时回查内核，避免切画质后显示 --:-- 且无法定位
      dur = dur || (core ? (core.getState().duration || 0) : 0);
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
      epsBtn.style.display = '';
      epsBtn.innerHTML = ICON.list + `<span>${(info && info.versions && info.versions.length > 1) ? '版本' : (hasEps ? '选集' : '片单')}</span>`;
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
      const auds = (info && info.probe && info.probe.audios) || [];
      const audioLabel = (a, i) => [a.language, a.title].filter(Boolean).join(' · ') || ('音轨 ' + (i + 1));
      const curAudio = core ? core.getAudio() : 0;
      const rows = [
        { key: 'rate', label: '倍速播放', value: Number(st.rate || 1) + 'x', hint: '← → 切换' },
        { key: 'quality', label: '画质', value: P.QLABEL[st.quality] || '1080P', hint: '← → 切换，从当前进度续播' },
      ];
      if (info && info.toneMap && info.canRelay) rows.push({ key: 'colorFix', label: '转码正色', value: pr.colorFix ? '开启 · HDR→SDR' : '关闭 · 原画直通', hint: '直通偏色（发灰 / 发绿 / 发紫）时开启，强制色调映射转码' });
      if (auds.length > 1) rows.push({ key: 'audio', label: '音轨', value: audioLabel(auds[curAudio] || auds[0], curAudio), hint: '← → 切换音轨，从当前进度重新起播' });
      rows.push({ key: 'sub', label: '字幕', value: core && core.subLabel ? core.subLabel() : '关闭', hint: 'OK 打开字幕面板与在线搜索 · ← → 调整延迟偏移' });
      rows.push(
        { key: 'intro', label: '跳过片头', value: sk.intro > 0 ? fmtTime(sk.intro) : '关闭', hint: '← → ±5 秒 · OK 设为当前 ' + fmtTime(st.pos || 0) },
        { key: 'outro', label: '跳过片尾', value: sk.outro > 0 ? fmtTime(sk.outro) : '关闭', hint: '← → ±5 秒 · OK 设为剩余 ' + fmtTime(Math.max(0, (st.duration || 0) - (st.pos || 0))) },
        { key: 'autoNext', label: '自动连播下一集', value: pr.autoNext ? '开启' : '关闭', hint: '← → / OK 切换' },
        { key: 'seekStep', label: '快进 / 快退步长', value: Math.max(5, Number(pr.seekStepTV) || 30) + ' 秒', hint: '← → 切换' },
        { key: 'restart', label: '从头播放', value: 'OK 重新起播', hint: '清除软件编码覆盖并从 0:00 开始' },
        { key: 'copy', label: '复制播放地址', value: 'OK 复制', hint: '复制当前流地址，可粘贴到外部播放器' },
        { key: 'shot', label: '截图', value: 'OK 保存', hint: '保存当前画面为 JPG 图片' },
        { key: 'pip', label: '画中画', value: 'OK 切换', hint: '小窗播放，需浏览器支持' },
        { key: 'cast', label: '投屏', value: 'OK 投屏', hint: '投屏到其他设备，不支持时复制播放地址' },
        { key: 'exit', label: '退出播放', value: '返回影视库', hint: 'OK 确认退出' }
      );
      return rows;
    }
    function paintSet() {
      const rows = setRows();
      setIdx = clamp(setIdx, 0, rows.length - 1);
      const infoHTML = `<div class="tvp-sinfo">
        <div><span>播放策略</span><b>${esc((info && info.reason) || '—')}</b></div>
        <div><span>视频流</span><b>${esc(probeDesc(info && info.probe))}</b></div>
        <div><span>音频流</span><b>${esc(audioDescOf(info && info.probe))}</b></div>
        <div><span>STRM 文件</span><b>${info && info.strm ? esc(info.strm) : '未生成（可在影视库中补生成）'}</b></div>
        <div><span>文件</span><b>${esc((info && info.fileName) || '')}</b></div>
      </div>`;
      setList.innerHTML = rows.map((r, i) => `<div class="tvp-srow ${i === setIdx ? 'tv-focused' : ''}" data-tv-focus data-row="${i}" tabindex="-1">
        <div class="tvp-slabel"><b>${esc(r.label)}</b><small>${esc(r.hint || '')}</small></div>
        <div class="tvp-sval">${r.value === '开启' ? '<em class="on">开启</em>' : r.value === '关闭' ? '<em class="off">关闭</em>' : esc(r.value)}</div>
      </div>`).join('') + infoHTML;
      const el = setList.querySelector('[data-row="' + setIdx + '"]');
      if (nav && el) nav.focus(el, { scroll: false });
    }
    function openSetDrawer() {
      if (!core || overlayKind) return;
      if (seeking) { seeking = false; tvp.classList.remove('seeking'); }
      hideSubOnly();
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
      } else if (key === 'audio') {
        const auds = (info && info.probe && info.probe.audios) || [];
        if (auds.length > 1) {
          const cur = core.getAudio() || 0;
          core.setAudio((cur + dir + auds.length) % auds.length);
        }
      } else if (key === 'sub') {
        const s = core.getSub && core.getSub();
        if (s) { s.setOffset(s.state().offset + dir * 0.5); pill('字幕延迟 ' + (s.state().offset >= 0 ? '+' : '') + s.state().offset.toFixed(1) + 's', 1400); }
      } else if (key === 'colorFix') {
        core.setColorFix(!core.getColorFix());
        pill(core.getColorFix() ? '已开启转码正色（HDR→SDR 色调映射）' : '已切回原画直通（不重新编码）', 2000);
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
    function copyPlayUrl() {
      if (!core) return;
      const u = core.playUrl();
      if (!u) { pill('播放地址尚未就绪', 1800); return; }
      copyText(u, '播放地址已复制');
    }
    async function togglePip() {
      try {
        if (document.pictureInPictureElement) { await document.exitPictureInPicture(); pill('已退出画中画', 1600); return; }
        if (video.requestPictureInPicture) { await video.requestPictureInPicture(); pill('已进入画中画', 1600); }
        else pill('当前浏览器不支持画中画', 2200);
      } catch (e) { pill('画中画不可用：' + ((e && e.message) || e), 2600); }
    }
    async function castVideo() {
      const remote = video && video.remote;
      if (remote && remote.state !== 'disconnected') {
        try { await remote.prompt(); return; } catch (e) {}
      }
      copyPlayUrl();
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
      } else if (key === 'restart') {
        core.restart();
        pill('已从头开始播放', 1800);
      } else if (key === 'copy') {
        copyPlayUrl();
      } else if (key === 'shot') {
        D.takeShot({ video, id, title: (info && info.title) || '', kind: st.kind || state.kind, pos: st.pos || state.pos }, ctx);
      } else if (key === 'pip') {
        togglePip();
      } else if (key === 'cast') {
        castVideo();
      } else if (key === 'sub') {
        openSubDrawer();
      } else if (key === 'exit') {
        go('tv');
        return;
      } else {
        adjustSetRow(key, 1);
      }
    }

    /* ---------- 选集面板 ---------- */

    function paintEpisodes() {
      const eps = (info && info.episodes) || [];
      epsTitle.textContent = '选集';
      epsCount.textContent = `共 ${eps.length} 集`;
      epsList.innerHTML = eps.map((ep) => `<button class="tvp-ep ${ep.id === id ? 'on' : ''}" data-tv-focus data-ep="${esc(ep.id)}">
        <b>${esc(ep.label)}</b><span>${esc(String(ep.fileName || '').replace(/\.[^.]+$/, ''))}</span>${ep.id === id ? '<em>当前</em>' : ''}
      </button>`).join('');
      const act = epsList.querySelector('.tvp-ep.on') || epsList.querySelector('.tvp-ep');
      if (nav && act) nav.focus(act, { scroll: true });
    }
    function paintVersionPlaylist() {
      const vers = (info && info.versions) || [];
      epsTitle.textContent = '版本选择';
      epsCount.textContent = `共 ${vers.length} 个版本`;
      epsList.innerHTML = vers.map((v) => `<button class="tvp-ep ${v.id === id ? 'on' : ''}" data-tv-focus data-ep="${esc(v.id)}">
        <b>${esc([v.resolution, v.disc, v.format].filter(Boolean).join(' · ') || v.fileName)}</b><span>${esc(v.fileName)}${v.audio ? ' · ' + esc(v.audio) : ''}</span>${v.id === id ? '<em>当前</em>' : ''}
      </button>`).join('');
      const act = epsList.querySelector('.tvp-ep.on') || epsList.querySelector('.tvp-ep');
      if (nav && act) nav.focus(act, { scroll: true });
    }
    function paintMoviePlaylist() {
      epsTitle.textContent = '片单';
      const list = moviePlaylist || [];
      epsCount.textContent = list.length ? `共 ${list.length} 部` : '';
      epsList.innerHTML = list.length ? list.map((it) => `<button class="tvp-ep ${it.id === id ? 'on' : ''}" data-tv-focus data-pl="${esc(it.id)}">
        <b>${esc(it.title)}</b><span>${esc([it.duration > 0 ? fmtTime(it.duration) : '', it.pos > 0 && it.duration > 0 ? '已看 ' + fmtTime(it.pos) : ''].filter(Boolean).join(' · ') || '待播放')}</span>${it.id === id ? '<em>当前</em>' : ''}
      </button>`).join('') : `<div class="tvp-drawer-note">正在加载影片列表…</div>`;
      if (nav) {
        const act = epsList.querySelector('.tvp-ep.on') || epsList.querySelector('.tvp-ep');
        if (act) nav.focus(act, { scroll: true });
      }
    }
    async function loadMoviePlaylist() {
      try {
        const data = await api('/api/library?type=movie&sort=added&pageSize=30');
        if (!alive) return;
        moviePlaylist = (data.items || []).map((it) => ({ id: it.id, title: it.title, duration: it.duration || 0, pos: it.playPos || 0 }));
      } catch (e) { moviePlaylist = []; }
      if (!alive) return;
      if (drawer === 'eps' && !epsDrawer.hidden && !(info && info.episodes && info.episodes.length > 1) && !(info && info.versions && info.versions.length > 1)) paintMoviePlaylist();
    }
    function openEpsDrawer() {
      if (!info) { pill('影片信息加载中…', 1600); return; }
      if (seeking) { seeking = false; tvp.classList.remove('seeking'); }
      hideSubOnly();
      drawer = 'eps';
      tvp.classList.add('drawer-open');
      epsDrawer.hidden = false;
      clearTimeout(hideTimer);
      const hasEps = !!(info.episodes && info.episodes.length > 1);
      const hasVers = !!(info.versions && info.versions.length > 1);
      if (hasEps) paintEpisodes();
      else if (hasVers) paintVersionPlaylist();
      else { paintMoviePlaylist(); if (!moviePlaylist) loadMoviePlaylist(); }
    }
    function closeEpsDrawer() {
      if (drawer !== 'eps') return;
      drawer = ''; epsDrawer.hidden = true;
      tvp.classList.remove('drawer-open');
      showOsd('actions');
    }
    epsList.addEventListener('click', (e) => {
      const b = e.target.closest('[data-ep],[data-pl]');
      if (!b) return;
      const eid = b.dataset.ep || b.dataset.pl;
      if (eid === id) { closeEpsDrawer(); return; }
      go('tv/play/' + encodeURIComponent(eid));
    });

    /* ---------- 字幕抽屉 ---------- */

    function focusSubFirst() {
      if (!nav || drawer !== 'sub') return;
      const first = subList.querySelector('.msub-btn.primary:not([disabled]), [data-msub]:not([disabled])');
      if (first) nav.focus(first, { scroll: false });
    }
    function hideSubOnly() {
      if (subDrawerCleanup) { try { subDrawerCleanup(); } catch (e) {} subDrawerCleanup = null; }
      if (subObs) { try { subObs.disconnect(); } catch (e) {} subObs = null; }
      clearTimeout(subFocusTimer);
      subDrawer.hidden = true;
      if (drawer === 'sub') drawer = '';
    }
    function openSubDrawer() {
      if (!core || (overlayKind && overlayKind !== 'buffer')) return;
      if (overlayKind === 'buffer') clearOverlay();
      const sub = core.getSub && core.getSub();
      if (!sub || !window.MSSub) { pill('字幕组件未加载', 1800); return; }
      if (seeking) { seeking = false; tvp.classList.remove('seeking'); }
      hideSubOnly();
      drawer = 'sub';
      epsDrawer.hidden = true; setDrawer.hidden = true;
      tvp.classList.add('drawer-open');
      subDrawer.hidden = false;
      clearTimeout(hideTimer);
      subDrawerCleanup = window.MSSub.mountPanel(subList, sub, {
        tv: true,
        toast: (m) => pill(m, 2200),
      });
      focusSubFirst();
      if (window.MutationObserver) {
        subObs = new MutationObserver(() => {
          if (drawer !== 'sub') return;
          if (nav && nav.current && subDrawer.contains(nav.current) && nav.current.isConnected) return;
          focusSubFirst();
        });
        subObs.observe(subList, { childList: true, subtree: true });
      }
    }
    function closeSubDrawer() {
      if (drawer !== 'sub') return;
      hideSubOnly();
      tvp.classList.remove('drawer-open');
      if (nav) nav.blur();
      showOsd('actions');
    }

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
      } else if (act === 'sub') openSubDrawer();
      else if (act === 'settings') openSetDrawer();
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
        if (k === 'left' || k === 'right' || k === 'up' || k === 'down') {
          if (nav) nav.move(k);
        } else if (k === 'ok' || k === 'playpause') {
          const cur = nav && nav.current;
          const btn = (cur && cur.dataset && cur.dataset.fatalAct) ? cur : overlayEl.querySelector('[data-fatal-act]');
          if (btn) runFatalAct(btn.dataset.fatalAct, fatalAt);
          else if (overlayRetry) overlayRetry();
        } else if (k === 'menu') {
          const ext = overlayEl.querySelector('[data-fatal-act="external"]');
          runFatalAct(ext ? 'external' : 'soft', fatalAt);
        } else if (k === 'back') go('tv');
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
      if (drawer === 'sub') {
        e.preventDefault();
        if (k === 'back' || k === 'menu') { closeSubDrawer(); return; }
        if (!nav || !nav.current || !subDrawer.contains(nav.current) || !nav.current.isConnected) { focusSubFirst(); return; }
        if (k === 'up' || k === 'down' || k === 'left' || k === 'right') { nav.move(k); return; }
        if (k === 'ok' || k === 'playpause') {
          const c = nav.current;
          if (c && !c.disabled) c.click();
          clearTimeout(subFocusTimer);
          subFocusTimer = setTimeout(() => { if (drawer === 'sub' && (!nav.current || !nav.current.isConnected)) focusSubFirst(); }, 120);
          return;
        }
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
            if (drawer === 'set') paintSet();
            if (!info.iso || info.isoDirect === true || (info.isoState && info.isoState.cached)) {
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
            showFatal(data.message, data.fileName, data.at, data.directFailed, data.authRequired);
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
          case 'subtitle':
            if (subBtn) subBtn.classList.toggle('active', !!(data && data.active));
            if (drawer === 'set') paintSet();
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
      hideSubOnly();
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
