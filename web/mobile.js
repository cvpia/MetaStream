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

  const D = window.MSDevice;

  function makeDev(ctx) {
    return {
      kind: 'mobile', tf: '',
      go(p) { ctx.go('m/' + p); },
      exitToDesktop() { ctx.go('discover'); },
      setBack() {},
      pageRefresh() {},
      layerPush() {}, layerPop() {}, layerRefresh() {},
    };
  }

  function route(view, r, ctx) {
    const rest = r.params.id || '';
    if (rest.indexOf('play/') === 0) return viewPlay(view, decodeURIComponent(rest.slice(5)), ctx);
    const dev = makeDev(ctx);
    if (rest.indexOf('detail') === 0) return D.viewDetail(view, r, ctx, dev);
    if (rest.indexOf('search') === 0) return D.viewSearch(view, r, ctx, dev);
    if (rest.indexOf('settings') === 0) return D.viewSettings(view, r, ctx, dev);
    if (rest.indexOf('discover') === 0) return D.viewDiscover(view, r, ctx, dev);
    return D.viewLibrary(view, r, ctx, dev);
  }

  /* ============================================================
     手机版全屏播放器
     ============================================================ */
  async function viewPlay(view, id, ctx) {
    const { esc, fmtSize, toast, go, onLeave, emptyState, copyText, probeDesc, audioDescOf, api } = ctx;
    if (!id) { view.innerHTML = emptyState(ICON.alert, '参数缺失', '缺少播放 ID'); return; }
    { const u = (ctx.S && ctx.S.auth && ctx.S.auth.user) || {}; if (!u.canPlay) { view.innerHTML = emptyState(ICON.lock, '当前账号不能播放', '访客账号仅可浏览影视库与发现页，请使用管理员或成员账号登录。'); return; } }

    const prefs = P.loadPrefs('mobile');
    let core = null, info = null, alive = true;
    let state = { pos: 0, duration: 0, paused: true, kind: '', mode: '', rate: Number(prefs.rate) || 1, quality: prefs.quality || '1080' };
    let modeLabel = '直连优先';
    let chromeTimer = null, singleTimer = null, nextTimer = null, flashTimers = {};
    let dragging = false, locked = false, sheetKind = '', overlayKind = '';
    let moviePlaylist = null;   // 电影片单（非剧集时「片单」面板用）
    let zoom = 1, bright = clamp(Number(prefs.brightness) || 1, 0.3, 1.5);
    let wakeLock = null;
    const isTouch = ('ontouchstart' in window) || navigator.maxTouchPoints > 0;

    document.documentElement.classList.add('in-mplayer');
    view.innerHTML = `<div class="mp" id="mp">
      <div class="mp-stage" id="mpStage">
        <div class="mp-art" id="mpArt"></div>
        <video id="mpVideo" playsinline webkit-playsinline preload="metadata" referrerpolicy="no-referrer" poster=""></video>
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
              <button class="mp-chip" id="mpCcBtn" aria-label="字幕">字幕</button>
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
    const ccBtn = $('#mpCcBtn');
    let sheetSubCleanup = null;
    const bufferEl = $('#mpBuffer'), bufTxt = $('#mpBufTxt'), cardEl = $('#mpCard'), boostEl = $('#mpBoost');
    const flashL = $('#mpFlashL'), flashR = $('#mpFlashR'), flashC = $('#mpFlashC'), unlockBtn = $('#mpUnlock');

    video.volume = clamp(Number(prefs.volume), 0, 1);
    applyBright();
    setZoom(1);
    if (!mp.requestFullscreen && !video.webkitEnterFullscreen) $('#mpFull').style.display = 'none';
    if (!isTouch) mp.classList.add('mp-mouse');

    /* ---------- 基础 UI ---------- */

    function paintTime(s) {
      // state 可能来自一次旧的快照；时长为 0 时回查内核，
      // 避免切画质期间把进度条压成 max=1、时长显示 --:--。
      const dur = s.duration || (core ? (core.getState().duration || 0) : 0);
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
      if (core && core.getSub) {
        const on = core.getSub().state().active;
        ccBtn.classList.toggle('on', !!on);
      }
      if (!info) return;
      const ep = (info.season || info.episode) ? `S${String(info.season || 0).padStart(2, '0')}E${String(info.episode || 0).padStart(2, '0')}` : '';
      subEl.textContent = [ep, modeLabel, info.encoderLabel || ''].filter(Boolean).join(' · ');
      epsBtn.hidden = false;
      epsBtn.textContent = (info.versions && info.versions.length > 1) ? '版本' : ((info.episodes && info.episodes.length > 1) ? '选集' : '片单');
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
    let fatalAt = 0;
    function showFatal(message, fileName, directFailed, at, authRequired) {
      overlayKind = 'fatal';
      fatalAt = Number(at) || 0;
      clearInterval(nextTimer); nextTimer = null;
      overlay.hidden = false;
      // 权限：非管理员不下发带密钥的外部 302 地址；未开通 NAS 纯转发的账号隐藏转封装 / 转码入口
      const relayOK = !!(info && info.canRelay);
      const hasExt = !!(info && info.externalDirectUrl);
      let btns;
      if (authRequired) {
        btns = `<div class="mp-next-btns" style="flex-wrap:wrap">
          <button class="mp-btn primary" data-auth-login>去重新登录</button>
          <button class="mp-btn" data-retry>重试</button>
        </div>`;
      } else if (directFailed) {
        const row1 = [];
        if (hasExt) row1.push(`<button class="mp-btn primary" data-ext>${ICON.play || ''} 外部播放器 302 原画</button>`);
        row1.push(`<button class="mp-btn ${hasExt ? '' : 'primary'}" data-retry>重试 302 直连</button>`);
        const row2 = [];
        if (hasExt) row2.push(`<button class="mp-btn" data-copy>复制 302 地址</button>`);
        if (relayOK) row2.push(`<button class="mp-btn" data-remux>服务器转封装（耗 NAS 上行）</button>`);
        btns = `<div class="mp-next-btns" style="flex-wrap:wrap">${row1.join('')}</div>`
          + (row2.length ? `<div class="mp-next-btns" style="flex-wrap:wrap;margin-top:8px">${row2.join('')}</div>` : '');
      } else {
        btns = `<div class="mp-next-btns">
          <button class="mp-btn primary" data-retry>${ICON.replay} 重试直连</button>
          ${relayOK ? `<button class="mp-btn" data-soft>用软件编码重试</button>` : ''}
        </div>`;
      }
      overlay.innerHTML = `<div class="mp-box">
        <div class="mp-fatal-ico">${ICON.alert}</div>
        <div class="po-title">${authRequired ? '115 网盘登录已失效' : (directFailed ? '302 直连未建立' : '无法播放')}</div>
        <div class="po-desc">${esc(message)}${fileName ? '<br><span class="mp-file">' + esc(fileName) + '</span>' : ''}</div>
        ${btns}
      </div>`;
    }
    function showIso(st) {
      overlayKind = 'iso';
      const pct = st.total > 0 ? Math.min(100, Math.round(st.downloaded / st.total * 100)) : 0;
      overlay.hidden = false;
      overlay.innerHTML = `<div class="mp-box">
        <div class="spinner"></div>
        <div class="po-title">正在准备 ISO 光盘镜像</div>
        <div class="po-desc">该 ISO 无法按需直通读取，已回退为缓存到服务器本地（已缓存 ${fmtSize(st.downloaded)}${st.total > 0 ? ' / ' + fmtSize(st.total) : ''}），完成后自动起播；离开播放页会自动停止并清理。</div>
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
      if (e.target.closest('[data-ext]')) { if (core) core.openExternalPlayer(); return; }
      if (e.target.closest('[data-copy]')) {
        if (core) copyText(core.directExternalURL(false), '已复制 302 播放地址（带访问密钥）');
        return;
      }
      if (e.target.closest('[data-remux]')) { clearOverlay(); if (core) core.startServerFallback(fatalAt, false); return; }
      if (e.target.closest('[data-retry]')) { clearOverlay(); if (core) core.retry(false); return; }
      if (e.target.closest('[data-soft]')) { clearOverlay(); if (core) core.retry(true); return; }
      if (e.target.closest('[data-auth-login]')) { go('m/settings?tab=pan115'); return; }
      if (e.target.closest('[data-back-list]')) { go('m'); }
    });
    function nextEpisode() {
      if (!info || !info.nextId || !info.episodes) return null;
      return info.episodes.find((x) => x.id === info.nextId) || null;
    }

    /* ---------- 播放设置 / 选集面板 ---------- */

    function sheetHTML(kind) {
      if (kind === 'sub') {
        return `<div class="ms-head"><b>字幕</b><span>在线搜索 · 本地上传 · 延迟调整</span><button class="ms-close" data-close>${ICON.x}</button></div>
          <div class="ms-body" id="mpSubPanel"></div>`;
      }
      if (kind === 'eps') {
        const eps = (info && info.episodes) || [];
        const vers = (info && info.versions) || [];
        if (vers.length > 1) {
          const verBlock = `<div class="ms-group">影片版本 · ${vers.length} 个</div><div class="ms-eps">${vers.map((v) => {
            const bits = [v.resolution, v.disc, v.format, v.audio].filter(Boolean).join(' · ');
            return `<button class="ms-ep ${v.id === id ? 'on' : ''}" data-ep="${esc(v.id)}">
              <b>${esc([v.resolution, v.disc, v.format].filter(Boolean).join(' · ') || v.fileName)}</b><span>${esc(v.fileName)}${bits ? ' · ' + esc(bits) : ''}</span>
            </button>`;
          }).join('')}</div>`;
          if (eps.length > 1) {
            return `<div class="ms-head"><b>选集 / 版本</b><span>${eps.length} 集 · ${vers.length} 版本</span><button class="ms-close" data-close>${ICON.x}</button></div>
              <div class="ms-body">${verBlock}<div class="ms-group">剧集</div>${Array.from((() => {
                const groups = new Map();
                eps.forEach((ep) => { const s = ep.season || 0; if (!groups.has(s)) groups.set(s, []); groups.get(s).push(ep); });
                return groups;
              })().entries()).map(([season, list]) => `
                <div class="ms-group">第 ${season} 季 · ${list.length} 集</div>
                <div class="ms-eps">${list.map((ep) => {
                  const pct = ep.duration > 0 && ep.playPos > 0 ? Math.min(100, Math.round(ep.playPos / ep.duration * 100)) : 0;
                  return `<button class="ms-ep ${ep.id === id ? 'on' : ''}" data-ep="${esc(ep.id)}">
                    <b>${esc(ep.label)}</b><span>${esc(String(ep.fileName || '').replace(/\.[^.]+$/, ''))}</span>
                    ${pct > 0 ? `<i style="width:${pct}%"></i>` : ''}
                  </button>`;
                }).join('')}</div>`).join('')}</div>`;
          }
          return `<div class="ms-head"><b>版本选择</b><span>${vers.length} 个版本</span><button class="ms-close" data-close>${ICON.x}</button></div>
            <div class="ms-body">${verBlock}</div>`;
        }
        if (eps.length > 1) {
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
        // 非剧集：显示电影片单（与 Web 端播放列表一致）
        const list = moviePlaylist || [];
        return `<div class="ms-head"><b>播放列表</b><span>${list.length ? list.length + ' 部' : '电影'}</span><button class="ms-close" data-close>${ICON.x}</button></div>
          <div class="ms-body">${list.length
            ? `<div class="ms-eps">${list.map((it) => {
                const pct = it.duration > 0 && it.pos > 0 ? Math.min(100, Math.round(it.pos / it.duration * 100)) : 0;
                return `<button class="ms-ep ${it.id === id ? 'on' : ''}" data-pl="${esc(it.id)}">
                  <b>${esc(it.title)}</b><span>${esc([it.duration > 0 ? fmtTime(it.duration) : '', it.pos > 0 && it.duration > 0 ? '已看 ' + fmtTime(it.pos) : ''].filter(Boolean).join(' · ') || '待播放')}</span>
                  ${pct > 0 ? `<i style="width:${pct}%"></i>` : ''}
                </button>`;
              }).join('')}</div>`
            : '<div class="ms-tip">正在加载影片列表…</div>'}</div>`;
      }
      const st = core ? core.getState() : state;
      const sk = core ? core.getSkip() : { intro: 0, outro: 0 };
      const pr = core ? core.getPrefs() : prefs;
      const remain = Math.max(0, (st.duration || 0) - (st.pos || 0));
      const auds = (info && info.probe && info.probe.audios) || [];
      const curAudio = core ? core.getAudio() : 0;
      const audioLabel = (a, i) => [a.language, a.title].filter(Boolean).join(' · ') || ('音轨 ' + (i + 1));
      return `<div class="ms-head"><b>播放设置</b><span>${esc(modeLabel)}</span><button class="ms-close" data-close>${ICON.x}</button></div>
        <div class="ms-body">
          <div class="ms-row"><label>倍速</label><div class="ms-chips">
            ${P.RATES.map((r) => `<button class="ms-chip ${Math.abs((st.rate || 1) - r) < 0.01 ? 'on' : ''}" data-rate="${r}">${r}x</button>`).join('')}
          </div></div>
          <div class="ms-row"><label>画质</label><div class="ms-chips">
            ${P.QUALITIES.map((q) => `<button class="ms-chip ${st.quality === q ? 'on' : ''}" data-quality="${q}">${P.QLABEL[q]}</button>`).join('')}
          </div></div>
          ${info && info.toneMap && info.canRelay ? `<div class="ms-row"><label>色彩模式</label><div class="ms-chips">
            <button class="ms-chip ${!pr.colorFix ? 'on' : ''}" data-colorfix="0" title="直通 / 无损转封装，不重新编码">原画直通</button>
            <button class="ms-chip ${pr.colorFix ? 'on' : ''}" data-colorfix="1" title="强制 HDR→SDR 色调映射转码，修正直通偏色'>转码正色</button>
          </div></div>
          ${pr.colorFix ? '<div class="ms-tip" style="margin:-4px 0 12px">转码正色：' + esc(info.hdr || 'HDR') + ' 色调映射为 SDR BT.709，画质略降但颜色正确</div>' : ''}` : ''}
          ${auds.length > 1 ? `<div class="ms-row"><label>音轨</label><div class="ms-chips">
            ${auds.map((a, i) => {
              const codecLab = a.codecName ? a.codecName.toUpperCase() : ((a.codecTag || '未知编码').toUpperCase() + '（无解码器）');
              const sub = [codecLab, a.channels ? a.channels + ' 声道' : ''].filter(Boolean).join(' ');
              return `<button class="ms-chip ${curAudio === i ? 'on' : ''}" data-audio="${i}" title="${esc(sub)}">${esc(audioLabel(a, i))}</button>`;
            }).join('')}
          </div></div>` : ''}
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
          <div class="ms-row"><label>快捷操作</label><div class="ms-acts">
            <button class="ms-chip" data-pact="sub">${ICON.list} 字幕</button>
            <button class="ms-chip" data-pact="copy">${ICON.copy} 复制地址</button>
            <button class="ms-chip" data-pact="restart">${ICON.refresh} 从头播放</button>
            <button class="ms-chip" data-pact="shot">${ICON.camera} 截图</button>
            <button class="ms-chip" data-pact="pip">${ICON.pip} 画中画</button>
            <button class="ms-chip" data-pact="cast">${ICON.cast} 投屏</button>
          </div></div>
          <div class="ms-tip">双击左/右两侧快退/快进 · 长按 3 倍速 · 左右滑动调进度 · 左侧上下调亮度 · 右侧上下调音量 · 双指缩放画面</div>
          <div class="ms-inforows">
            <div><span>播放策略</span><b>${esc((info && info.reason) || '—')}</b></div>
            <div><span>视频流</span><b>${esc(probeDesc(info && info.probe))}</b></div>
            <div><span>音频流</span><b>${esc(audioDescOf(info && info.probe))}</b></div>
            <div><span>STRM 文件</span><b>${info && info.strm ? esc(info.strm) : '未生成（可在影视库中补生成）'}</b></div>
            <div><span>文件</span><b>${esc((info && info.fileName) || '')}</b></div>
          </div>
        </div>`;
    }
    function openSheet(kind) {
      if (locked || !core) return;
      if (sheetSubCleanup) { try { sheetSubCleanup(); } catch (e) {} sheetSubCleanup = null; }
      sheetKind = kind;
      sheet.innerHTML = sheetHTML(kind);
      sheetWrap.hidden = false;
      // force reflow so the slide-up transition plays
      void sheetWrap.offsetHeight;
      sheetWrap.classList.add('open');
      mp.classList.add('sheet-open');
      clearTimeout(chromeTimer);
      if (kind === 'sub' && core.getSub && window.MSSub) {
        const host = sheet.querySelector('#mpSubPanel');
        sheetSubCleanup = window.MSSub.mountPanel(host, core.getSub(), { toast: (m, k) => toast(m, k) });
      }
    }
    function closeSheet() {
      if (sheetWrap.hidden) return;
      if (sheetSubCleanup) { try { sheetSubCleanup(); } catch (e) {} sheetSubCleanup = null; }
      sheetWrap.classList.remove('open');
      sheetWrap.hidden = true;
      mp.classList.remove('sheet-open');
      sheetKind = '';
      if (!locked && !state.paused) showChrome();
    }
    $('#mpSheetMask').addEventListener('click', closeSheet);
    sheet.addEventListener('click', (e) => {
      if (!core) return;
      const t = e.target.closest('[data-close],[data-rate],[data-quality],[data-colorfix],[data-audio],[data-skip],[data-skip-set],[data-toggle],[data-zoom-reset],[data-pact],[data-ep],[data-pl]');
      if (!t) return;
      if (t.hasAttribute('data-close')) { closeSheet(); return; }
      if (t.dataset.rate) { core.setRate(Number(t.dataset.rate)); openSheet('settings'); return; }
      if (t.dataset.quality) { core.setQuality(t.dataset.quality); openSheet('settings'); return; }
      if (t.dataset.colorfix != null) { core.setColorFix(t.dataset.colorfix === '1'); openSheet('settings'); return; }
      if (t.dataset.audio != null) {
        const idx = Number(t.dataset.audio) || 0;
        if (idx !== core.getAudio()) core.setAudio(idx);
        openSheet('settings');
        return;
      }
      if (t.dataset.pact) {
        const act = t.dataset.pact;
        if (act === 'sub') { openSheet('sub'); }
        else if (act === 'copy') { copyPlayUrl(); }
        else if (act === 'restart') { core.restart(); toast('已从头开始播放', 'info', 1800); closeSheet(); }
        else if (act === 'shot') { const o = core.getState(); D.takeShot({ video, id, title: (info && info.title) || '', kind: o.kind || state.kind, pos: o.pos || state.pos }, ctx); }
        else if (act === 'pip') { togglePip(); }
        else if (act === 'cast') { castVideo(); }
        return;
      }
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
        return;
      }
      if (t.dataset.pl) {
        const pid = t.dataset.pl;
        closeSheet();
        if (pid !== id) go('m/play/' + encodeURIComponent(pid));
      }
    });

    /* ---------- 播放器扩展操作（对齐 Web 端） ---------- */

    function copyPlayUrl() {
      if (!core) return;
      const u = core.playUrl();
      if (!u) { toast('播放地址尚未就绪', 'info', 1800); return; }
      copyText(u, '播放地址已复制');
    }
    async function castVideo() {
      const remote = video && video.remote;
      if (remote && remote.state !== 'disconnected') {
        try { await remote.prompt(); return; } catch (e) {}
      }
      copyPlayUrl();
    }
    async function togglePip() {
      try {
        if (document.pictureInPictureElement) { await document.exitPictureInPicture(); return; }
        if (video.requestPictureInPicture) { await video.requestPictureInPicture(); }
        else toast('当前浏览器不支持画中画', 'info', 2200);
      } catch (e) { toast('画中画不可用：' + (e.message || e), 'info', 2600); }
    }
    async function loadMoviePlaylist() {
      try {
        const data = await api('/api/library?type=movie&sort=added&pageSize=30');
        moviePlaylist = (data.items || []).map((it) => ({
          id: it.id, title: it.title, duration: it.duration || 0, pos: it.playPos || 0,
        }));
      } catch (e) { moviePlaylist = []; }
      if (sheetKind === 'eps' && !sheetWrap.hidden) sheet.innerHTML = sheetHTML('eps');
    }

    /* ---------- 控件事件 ---------- */

    $('#mpBack').addEventListener('click', () => go('m'));
    $('#mpLock').addEventListener('click', () => setLocked(true));
    unlockBtn.addEventListener('click', () => setLocked(false));
    playBtn.addEventListener('click', () => { if (core) core.toggle(); showChrome(); });
    rateBtn.addEventListener('click', () => openSheet('settings'));
    qualBtn.addEventListener('click', () => openSheet('settings'));
    $('#mpMore').addEventListener('click', () => openSheet('settings'));
    epsBtn.addEventListener('click', () => {
      openSheet('eps');
      const hasEps = !!(info && info.episodes && info.episodes.length > 1);
      if (!hasEps && !moviePlaylist) loadMoviePlaylist();
    });
    $('#mpCcBtn').addEventListener('click', (e) => { e.stopPropagation(); showChrome(); openSheet('sub'); });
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
            // 远端 ffprobe 回填后刷新已打开的设置面板（音轨 / 视频流 / 播放策略）
            if (sheetKind === 'settings' && !sheetWrap.hidden) sheet.innerHTML = sheetHTML('settings');
            break;
          }
          case 'state':
            if (data.label) modeLabel = data.label;
            paintSub();
            break;
          case 'subtitle':
            ccBtn.classList.toggle('on', !!(data && data.active));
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
            showFatal(data.message, data.fileName, data.directFailed, data.at, data.authRequired);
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
      if (sheetSubCleanup) { try { sheetSubCleanup(); } catch (e) {} sheetSubCleanup = null; }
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
