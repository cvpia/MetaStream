/* ============================================================
   MetaStream 播放内核（手机版 / TV 版共用，无构建依赖）
   播放逻辑：
   - 非 ISO 一律优先 115 CDN 302 直连（按播放器自身 UA 取链，视频流不经过服务器）
   - 302 失败不自动切服务器转发/转码（避免偷跑 NAS 上传带宽），除非用户在设置中开启自动回退
   - 外部播放器 / 手动服务器转封装与转码兜底、ISO 本地缓存后转码
   - ISO 光盘镜像先缓存到服务器本地再播放
   - 断点续播（服务端保存进度）、播完自动连播下一集
   - 跳过片头 / 片尾（每部影片单独记忆）
   - 倍速播放（重启 ffmpeg 流后仍保持倍速）
   ============================================================ */
(function () {
  'use strict';

  const QLABEL = { original: '原画', '1080': '1080P', '720': '720P', '480': '480P' };
  const RATES = [0.5, 0.75, 1, 1.25, 1.5, 2, 3];
  const QUALITIES = ['original', '1080', '720', '480'];
  const DEFAULTS = {
    quality: '1080', rate: 1, autoNext: true, colorFix: false,
    seekStepPhone: 15, seekStepTV: 30, nextCountdown: 5,
    volume: 1, brightness: 1,
  };

  const I = (inner, extra = '') =>
    `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" ${extra}>${inner}</svg>`;
  const ICON = {
    play: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M7 4.5l13 7.5-13 7.5z" fill="currentColor"/></svg>',
    pause: '<svg viewBox="0 0 24 24" aria-hidden="true"><rect x="6" y="4.5" width="4" height="15" rx="1.2" fill="currentColor"/><rect x="14" y="4.5" width="4" height="15" rx="1.2" fill="currentColor"/></svg>',
    replay: I('<path d="M4 12a8 8 0 1 0 2.4-5.7"/><path d="M4 4v5h5"/>'),
    back: I('<path d="M19 12H5M11 18l-6-6 6-6"/>'),
    fwd: I('<path d="M5 12h14M13 6l6 6-6 6"/>'),
    forward: I('<path d="M4 6l7 6-7 6zM12 6l7 6-7 6z" fill="currentColor" stroke="none"/>'),
    rewind: I('<path d="M20 6l-7 6 7 6zM12 6l-7 6 7 6z" fill="currentColor" stroke="none"/>'),
    forward15: I('<path d="M5 12a7 7 0 1 1 2 4.9"/><path d="M5 5v4h4"/><text x="12.2" y="15.6" font-size="7.2" font-weight="800" text-anchor="middle" fill="currentColor" stroke="none" font-family="Inter,Arial,sans-serif">15</text>'),
    rewind15: I('<path d="M19 12a7 7 0 1 0-2 4.9"/><path d="M19 5v4h-4"/><text x="11.8" y="15.6" font-size="7.2" font-weight="800" text-anchor="middle" fill="currentColor" stroke="none" font-family="Inter,Arial,sans-serif">15</text>'),
    volume: I('<path d="M4 9.5h3.5L12 5.5v13l-4.5-4H4z" fill="currentColor" stroke="none"/><path d="M15.5 9a4.2 4.2 0 0 1 0 6M18 6.6a7.6 7.6 0 0 1 0 10.8"/>'),
    volumeMute: I('<path d="M4 9.5h3.5L12 5.5v13l-4.5-4H4z" fill="currentColor" stroke="none"/><path d="M16 9.5l5 5M21 9.5l-5 5"/>'),
    sun: I('<circle cx="12" cy="12" r="4"/><path d="M12 2.5v2.2M12 19.3v2.2M4.2 4.2l1.6 1.6M18.2 18.2l1.6 1.6M2.5 12h2.2M19.3 12h2.2M4.2 19.8l1.6-1.6M18.2 5.8l1.6-1.6"/>'),
    lock: I('<rect x="4" y="10" width="16" height="10" rx="2.5"/><path d="M8 10V7a4 4 0 0 1 8 0v3M12 14v2.5"/>'),
    unlock: I('<rect x="4" y="10" width="16" height="10" rx="2.5"/><path d="M8 10V7a4 4 0 0 1 7.5-2M12 14v2.5"/>'),
    full: I('<path d="M8 3H3v5M16 3h5v5M8 21H3v-5M16 21h5v-5"/>'),
    fullExit: I('<path d="M3 8h5V3M21 8h-5V3M3 16h5v5M21 16h-5v5"/>'),
    sliders: I('<path d="M4 6h9M17 6h3M4 12h3M11 12h9M4 18h11M19 18h1"/><circle cx="15" cy="6" r="2"/><circle cx="9" cy="12" r="2"/><circle cx="17" cy="18" r="2"/>'),
    list: I('<path d="M8 6h12M8 12h12M8 18h12M4 6h.01M4 12h.01M4 18h.01"/>'),
    copy: I('<rect x="9" y="9" width="11" height="11" rx="2"/><path d="M5 15V6a2 2 0 0 1 2-2h9"/>'),
    camera: I('<path d="M4 8h3l1.5-2h7L17 8h3a1 1 0 0 1 1 1v9a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V9a1 1 0 0 1 1-1z"/><circle cx="12" cy="13" r="3.2"/>'),
    pip: I('<rect x="3" y="5" width="18" height="14" rx="2"/><rect x="12" y="11" width="7" height="5.5" rx="1.2" fill="currentColor" stroke="none"/>'),
    cast: I('<rect x="3" y="4" width="18" height="13" rx="2"/><path d="M8 21h8M12 17v4"/><path d="M3 15a4 4 0 0 1 4 4M3 11a8 8 0 0 1 8 8"/>'),
    refresh: I('<path d="M4 12a8 8 0 1 0 2.4-5.7"/><path d="M4 4v5h5"/>'),
    speed: I('<path d="M5 18a8 8 0 1 1 14 0"/><path d="M12 14l4.2-4.2"/><circle cx="12" cy="14" r="1.2" fill="currentColor" stroke="none"/>'),
    zoom: I('<circle cx="11" cy="11" r="7"/><path d="M21 21l-4.3-4.3M8 11h6M11 8v6"/>'),
    x: I('<path d="M6 6l12 12M18 6L6 18"/>'),
    check: I('<path d="M4.5 12.5l5 5 10-11"/>'),
    alert: I('<path d="M12 3.5l9.5 16.5h-19z"/><path d="M12 10v4.5M12 17.3v.01"/>'),
    info: I('<circle cx="12" cy="12" r="9.5"/><path d="M12 11v5.5M12 7.5v.01"/>'),
    skipNext: I('<path d="M5 5l9 7-9 7zM16 5v14" fill="currentColor" stroke="none"/>'),
    skipPrev: I('<path d="M19 5l-9 7 9 7zM8 5v14" fill="currentColor" stroke="none"/>'),
    tv: I('<rect x="3" y="6" width="18" height="12" rx="2.5"/><path d="M8 21h8M12 18v3"/>'),
    phone: I('<rect x="7" y="2.5" width="10" height="19" rx="2.5"/><path d="M11 18.5h2"/>'),
    desktop: I('<rect x="3" y="4" width="18" height="12" rx="2"/><path d="M8 20h8M12 16v4"/>'),
    gear: I('<circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.7 1.7 0 0 0 .3 1.9l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.9-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.9.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.9 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.9l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.9.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.9-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.9V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z"/>'),
  };

  function fmtTime(s) {
    s = Math.max(0, Math.floor(Number(s) || 0));
    const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), ss = s % 60;
    return (h ? h + ':' : '') + String(m).padStart(2, '0') + ':' + String(ss).padStart(2, '0');
  }

  function loadPrefs(dev) {
    try { return Object.assign({}, DEFAULTS, JSON.parse(localStorage.getItem('ms-player-' + dev) || '{}')); }
    catch (e) { return Object.assign({}, DEFAULTS); }
  }
  function savePrefs(dev, p) {
    try { localStorage.setItem('ms-player-' + dev, JSON.stringify(p)); } catch (e) {}
  }
  function loadSkip(id) {
    try {
      const o = JSON.parse(localStorage.getItem('ms-skip-' + id) || '{}');
      return { intro: Math.max(0, Math.round(Number(o.intro) || 0)), outro: Math.max(0, Math.round(Number(o.outro) || 0)) };
    } catch (e) { return { intro: 0, outro: 0 }; }
  }
  function saveSkip(id, v) {
    try {
      localStorage.setItem('ms-skip-' + id, JSON.stringify({ intro: Math.max(0, Math.round(Number(v.intro) || 0)), outro: Math.max(0, Math.round(Number(v.outro) || 0)) }));
    } catch (e) {}
  }

  function apiBase() {
    const s = window.MS && window.MS.shared;
    if (s && s.api) return (url, opts) => s.api(url, opts);
    // Fallback used only when device bundles run standalone.
    return async (url, opts = {}) => {
      const res = await fetch(url, Object.assign({ headers: { 'Content-Type': 'application/json' } }, opts, {
        body: opts.body && typeof opts.body !== 'string' ? JSON.stringify(opts.body) : opts.body,
      }));
      let data = {};
      try { data = await res.json(); } catch (e) {}
      if (!res.ok) throw new Error(data.error || ('请求失败 (HTTP ' + res.status + ')'));
      return data;
    };
  }
  function toastFn(msg, kind) {
    const s = window.MS && window.MS.shared;
    if (s && s.toast) s.toast(msg, kind || 'info');
  }
  function audioTrackDecodable(a) {
    const c = String((a && a.codecName) || '').trim().toLowerCase();
    return c !== '' && c !== 'none' && c !== 'unknown' && c.indexOf('av3a') !== 0;
  }
  function preferredAudioIdx(probe, hint) {
    const auds = (probe && probe.audios) || [];
    if (!auds.length) return 0;
    if (typeof hint === 'number' && hint >= 0 && hint < auds.length && audioTrackDecodable(auds[hint])) return hint;
    if (audioTrackDecodable(auds[0])) return 0;
    for (let i = 0; i < auds.length; i++) {
      const c = String(auds[i].codecName || '').toLowerCase();
      if (c === 'aac' && audioTrackDecodable(auds[i])) return i;
    }
    for (let i = 0; i < auds.length; i++) if (audioTrackDecodable(auds[i])) return i;
    return 0;
  }
  // Chrome/Chromium cannot decode AC3/EAC3/DTS/TrueHD in 302 direct: video plays
  // with zero audio and video.error === null. Android MediaCodec and Edge on
  // Windows often DO decode AC3/EAC3, so those devices try 302 first and are
  // guarded by the webkitAudioDecodedByteCount watchdog instead.
  function needsAudioTranscodeNow(probe) {
    if (!probe || !Array.isArray(probe.audios) || !probe.audios.length) return false;
    const a = probe.audios[0];
    if (!audioTrackDecodable(a)) return true;
    const c = String(a.codecName || '').trim().toLowerCase();
    if (c === 'aac' || c === 'mp3') return false;
    const ua = navigator.userAgent || '';
    if (/Android/i.test(ua) || window.MSApp) return false;
    if (/Edg\/|EdgA\//.test(ua)) return c !== 'ac3' && c !== 'eac3';
    return true;
  }

  /**
   * 创建播放控制器。
   * opts: { id, device:'mobile'|'tv'|'desktop', video: HTMLVideoElement, on: (event, data) => void }
   * events: info / state / time / buffer / toast / resume / iso / rate / skipEnding / ended / fatal / pause / play / volume
   */
  function create(opts) {
    const api = apiBase();
    const video = opts.video;
    const id = opts.id;
    const dev = opts.device || 'desktop';
    const emit = (name, data) => { if (opts.on) { try { opts.on(name, data); } catch (e) { console.error(e); } } };

    const prefs = loadPrefs(dev);
    const ac = new AbortController();
    const sig = ac.signal;

    let info = null;
    let streamKind = '';      // direct | proxy | stream
    let streamMode = '';      // remux | transcode
    let directRetried = false; // 302 失败后是否已用全新签名重试过一次
    let directCheckSeq = 0;    // 直连预检序号：防止旧请求覆盖新的播放/切集
    let manualServer = false; // 用户已明确选择服务器转封装/转码兜底
    let seekBase = 0;         // -ss offset for restarted fMP4 stream
    let pendingResume = 0;    // seek target applied when a direct stream loads
    let totalDuration = 0;
    let encOverride = '';     // '' | 'software'
    let quality = QUALITIES.includes(prefs.quality) ? prefs.quality : '1080';
    let rate = Number(prefs.rate) || 1;
    let colorFix = !!prefs.colorFix; // 转码正色：HDR/广色域不直通，强制色调映射转码为 SDR BT.709
    let audioIndex = 0;       // index of selected audio track (0 = default)
    let audioTouched = false; // user explicitly picked a track
    let silentTimer = null;   // 302 silent-audio watchdog timer
    let watchdog = null;
    let destroyed = false;
    let started = false;
    let introChecked = false;
    let outroFired = false;
    let skip = { intro: 0, outro: 0 };
    let isoPoll = null;
    let infoPoll = null;
    let pollGen = 0;
    let tickTimer = null;
    let lastTimeEmit = 0;
    let frameHandle = null;
    let frameKind = '';
    let lastFrameEmit = 0;
    let seekTimer = null;
    let pendingSeekTarget = 0;
    let pendingSeekDir = 0;
    let seekBurst = 0;
    let lastSeekInputAt = 0;
    let hiddenAt = 0;
    let resumeAfterVisible = false;
    let silentRecoveries = 0;
    let playStartedAt = 0;
    let firstFrameLogged = false;
    let bufferStartedAt = 0;
    let rebufferCount = 0;
    let subCtl = null;
    if (window.MSSub) {
      subCtl = window.MSSub.create({
        itemId: id, video, api,
        getBase: () => (streamKind === 'stream' ? seekBase : 0),
        onChange: (st) => emit('subtitle', st),
      });
      subCtl.restore();
    }
    function subStateLabel() {
      if (!subCtl) return '关闭';
      const st = subCtl.state();
      return st.active ? (st.label || '已开启') : '关闭';
    }

    const clamp = (v, a, b) => Math.max(a, Math.min(b, v));
    const clearWatchdog = () => { if (watchdog) { clearTimeout(watchdog); watchdog = null; } };
    const armWatchdog = (ms, fn) => { clearWatchdog(); watchdog = setTimeout(fn, ms); };

    function markSourceStart() {
      playStartedAt = performance.now();
      firstFrameLogged = false;
      bufferStartedAt = 0;
      rebufferCount = 0;
      cancelFrameUpdates();
    }
    function logFirstFrame() {
      if (firstFrameLogged) return;
      firstFrameLogged = true;
      console.info('[MSPlayer] firstFrame=' + Math.round(performance.now() - playStartedAt) + 'ms kind=' + streamKind + ' item=' + id);
    }
    function cancelFrameUpdates() {
      if (frameHandle === null || !video) return;
      try {
        if (frameKind === 'video' && video.cancelVideoFrameCallback) video.cancelVideoFrameCallback(frameHandle);
        else if (frameKind === 'raf') cancelAnimationFrame(frameHandle);
      } catch (e) {}
      frameHandle = null;
      frameKind = '';
    }
    function scheduleFrameUpdates() {
      if (destroyed || !video || video.paused || video.ended || document.visibilityState === 'hidden' || frameHandle !== null) return;
      const onFrame = () => {
        frameHandle = null;
        frameKind = '';
        if (destroyed || video.paused || document.visibilityState === 'hidden') return;
        logFirstFrame();
        const now = performance.now();
        if (now - lastFrameEmit >= 30) {
          lastFrameEmit = now;
          emit('time', snapshot());
        }
        scheduleFrameUpdates();
      };
      if (video.requestVideoFrameCallback) {
        frameKind = 'video';
        frameHandle = video.requestVideoFrameCallback(onFrame);
      } else if (window.requestAnimationFrame) {
        frameKind = 'raf';
        frameHandle = requestAnimationFrame(onFrame);
      }
    }

    function nextEpInfo() {
      if (!info || !info.episodes || !info.nextId) return null;
      return info.episodes.find((x) => x.id === info.nextId) || null;
    }
    function displayTime() {
      return (streamKind === 'stream' ? seekBase : 0) + (video ? (video.currentTime || 0) : 0);
    }
    // 直连 / 服务器转发时浏览器能给出原生 duration；流式 fMP4 的
    // video.duration 只有已缓冲的一小段（或 Infinity），必须忽略。
    function nativeDuration() {
      if (streamKind === 'stream' || !video) return 0;
      const d = Number(video.duration);
      return isFinite(d) && d > 0 ? d : 0;
    }
    // 时长只接受有效正数：后台探测 / 旧 /info 响应里的 0 不能把已知时长清掉，
    // 否则进度条会退回 --:-- 且 max=1，表现为「不显示时长、拖不动进度」。
    function setDuration(v) {
      const d = Number(v) || 0;
      if (d > 0) totalDuration = d;
      return totalDuration;
    }
    function duration() {
      return totalDuration || (info && Number(info.duration)) || nativeDuration() || 0;
    }
    // 时长未知时重新回查 /info（服务端只用缓存探测结果，开销极小），
    // 也会顺带重试后台 ffprobe。多次调用会合并成一条轮询链。
    function ensureDuration() {
      if (destroyed || duration() > 0) return;
      pollGen++;
      pollDuration(0);
    }
    function applyRate() {
      try {
        video.defaultPlaybackRate = rate;
        video.playbackRate = rate;
      } catch (e) {}
    }
    function saveProgress(beacon) {
      if (!video || !info) return;
      if (destroyed && !beacon) return;
      const pos = Math.floor(displayTime());
      const dur = Math.floor(duration());
      if (pos < 1 && !info.position) return;
      const payload = JSON.stringify({ pos, duration: dur });
      const url = '/api/library/' + encodeURIComponent(id) + '/progress';
      if (beacon && navigator.sendBeacon) {
        try { navigator.sendBeacon(url, new Blob([payload], { type: 'application/json' })); return; } catch (e) {}
      }
      fetch(url, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: payload, keepalive: true }).catch(() => {});
    }

    function snapshot() {
      return {
        id, pos: displayTime(), duration: duration(), paused: !!video.paused, ended: !!video.ended,
        kind: streamKind, mode: streamMode, rate, quality, colorFix,
        buffered: video.buffered && video.buffered.length ? video.buffered.end(video.buffered.length - 1) : 0,
        info,
      };
    }
    function setBuffer(title, desc, blocking) {
      emit('buffer', { show: true, title, desc, blocking: !!blocking });
    }
    function clearBuffer() { emit('buffer', { show: false }); }

    function clearSilentAudioCheck() {
      if (silentTimer) { clearTimeout(silentTimer); silentTimer = null; }
    }
    // Detect "video playing, audio decoded bytes stay 0" on 302 direct. Unlike
    // audio tracks codecs lists, decoded byte counts reflect what THIS device's
    // decoder actually managed to decode (no false positives on Edge/Android TV).
    function armSilentAudioCheck() {
      clearSilentAudioCheck();
      if (!video || streamKind !== 'direct') return;
      if (typeof video.webkitAudioDecodedByteCount !== 'number') return;
      let baseMediaTime = -1, ticks = 0;
      const sample = () => {
        silentTimer = null;
        if (destroyed || !video || streamKind !== 'direct' || !video.src) return;
        if (video.muted || video.volume === 0 || video.seeking || video.readyState < 2) {
          if (++ticks < 20) silentTimer = setTimeout(sample, 1500);
          return;
        }
        const audioBytes = Number(video.webkitAudioDecodedByteCount) || 0;
        if (audioBytes > 512) { clearSilentAudioCheck(); return; } // confirmed audible
        const curTime = Number(video.currentTime) || 0;
        if (baseMediaTime < 0) baseMediaTime = curTime;
        if ((curTime - baseMediaTime >= 1.5 && audioBytes === 0) || ++ticks >= 14) {
          clearSilentAudioCheck();
          const at = Math.max(0, Math.floor(curTime || pendingResume || 0));
          toastFn('当前浏览器无法解码原画音轨（有画面但无声音），已切换转封装并转 AAC 音轨', 'info');
          startStreamWithMode(audioServerMode(), at);
          return;
        }
        silentTimer = setTimeout(sample, 1500);
      };
      silentTimer = setTimeout(sample, 2500);
    }
    function audioServerMode() {
      if (colorFix && info && info.toneMap) return 'transcode';
      return (info && info.compatMode === 'transcode') ? 'transcode' : 'remux';
    }
    function applyProbeInfo(j) {
      if (!j) return;
      const hasProbe = !!j.probe;
      info = Object.assign({}, info, j);
      if (hasProbe) info.probe = j.probe;
      setDuration(j.duration);
      if (!audioTouched && info.probe) audioIndex = preferredAudioIdx(info.probe, info.preferredAudioIndex);
      emit('info', info);
      emit('time', snapshot());
      // Non-Chromium browsers lack webkitAudioDecodedByteCount: switch silent 302
      // streams once probe proves the default track is incompatible.
      if (hasProbe && streamKind === 'direct' && video && typeof video.webkitAudioDecodedByteCount !== 'number' && needsAudioTranscodeNow(info.probe)) {
        const at = Math.max(0, Math.floor(displayTime()));
        startStreamWithMode(audioServerMode(), at);
      }
    }

    async function load() {
      info = await api('/api/play/' + encodeURIComponent(id) + '/info');
      setDuration(info.duration);
      if (info.probe) audioIndex = preferredAudioIdx(info.probe, info.preferredAudioIndex);
      skip = loadSkip(id);
      emit('info', info);
      // 未探测过或探测暂时失败时都要回查（即便时长已知，音轨列表也要拿到）：服务端每次 /info 都会重试后台探测。
      if (!info.iso && (duration() <= 0 || !info.probe || info.probePending)) pollDuration(0);
      return info;
    }
    // 远端 ffprobe 在后台跑：拿到时长与编码信息后回填进度条、音轨列表与策略，不阻塞起播。
    // destroyed / 代数检查保证切画质、离开页面后的旧响应不会覆盖状态。
    function pollDuration(tries) {
      if (destroyed || (duration() > 0 && info && info.probe)) return;
      if (tries > 40) return; // 约 1 分钟后停止，期间每 3 秒回查一次
      if (infoPoll) { clearTimeout(infoPoll); infoPoll = null; }
      const gen = pollGen;
      infoPoll = setTimeout(async () => {
        infoPoll = null;
        if (destroyed || gen !== pollGen || (duration() > 0 && info && info.probe)) return;
        try {
          const j = await api('/api/play/' + encodeURIComponent(id) + '/info');
          if (destroyed || gen !== pollGen) return;
          if (Number(j.duration) > 0 || j.probe) {
            applyProbeInfo(j);
            if (info.probe) return;
          }
        } catch (e) {}
        pollDuration(tries + 1);
      }, tries < 8 ? 1300 : 3000);
    }

    /* ---------- 起播策略 ---------- */

    function tryDirect(at, fresh) {
      manualServer = false;
      streamKind = 'direct';
      streamMode = '';
      seekBase = 0;
      if (subCtl) subCtl.syncBase();
      pendingResume = at;
      markSourceStart();
      emit('state', { kind: 'direct', mode: '', label: '115 CDN 302 直连', tone: false });
      const seq = ++directCheckSeq;
      setBuffer('正在验证 115 直连…', '正在通过服务端检查 115 登录状态并获取直链', true);
      // Preflight with ?check=1 so an expired 115 cookie is reported as such
      // instead of surfacing as a generic codec/302 failure from <video>.
      (async () => {
        let authErr = false, errMsg = '';
        try {
          const res = await fetch(info.directUrl + '?check=1&k=' + Date.now() + (fresh ? '&fresh=1' : ''), { credentials: 'same-origin', cache: 'no-store' });
          let data = {};
          try { data = await res.json(); } catch (e) {}
          if (!res.ok) {
            authErr = data.code === 'pan115_login_required' || res.status === 401;
            errMsg = data.error || ('获取 115 直链失败（HTTP ' + res.status + '）');
          }
        } catch (e) {
          errMsg = '无法连接服务获取 115 直链：' + (e.message || e);
        }
        if (destroyed || seq !== directCheckSeq) return;
        if (authErr) {
          clearBuffer();
          emit('fatal', {
            message: errMsg + ' 请管理员在服务端「系统设置 → 115 网盘」重新扫码登录（或粘贴新的 Cookie），保存后立即恢复播放。',
            fileName: info.fileName, at: at, directFailed: false, authRequired: true,
          });
          return;
        }
        if (errMsg) {
          clearBuffer();
          emit('fatal', {
            message: errMsg + ' 未开始播放，服务器未代传视频流。',
            fileName: info.fileName, at: at, directFailed: true, directCheckFailed: true,
          });
          return;
        }
        setBuffer('正在 302 跳转 115 直链…', '视频流由 115 CDN 直发本设备，不经过服务器中转', true);
        armWatchdog(15000, () => onVideoError('timeout'));
        try { video.referrerPolicy = 'no-referrer'; } catch (e) {}
        video.src = info.directUrl + '?k=' + Date.now() + (fresh ? '&fresh=1' : '');
        video.load();
        applyRate();
        video.play().catch(() => {});
        armSilentAudioCheck();
      })();
    }

    function relayOK() { return !!(info && info.canRelay); }

    function tryProxy(at) {
      if (!relayOK()) { toastFn('当前账号未开通 NAS 纯转发权限，不能使用服务器转发', 'err'); return; }
      clearSilentAudioCheck();
      streamKind = 'proxy';
      streamMode = '';
      seekBase = 0;
      if (subCtl) subCtl.syncBase();
      pendingResume = at;
      markSourceStart();
      emit('state', { kind: 'proxy', mode: '', label: '服务器转发', tone: false });
      setBuffer('正在切换服务器转发…', '不转码，仅转发原始数据', true);
      armWatchdog(10000, () => onVideoError('timeout'));
      video.src = info.proxyUrl + '?k=' + Date.now();
      video.load();
      applyRate();
      video.play().catch(() => {});
    }

    function startStreamWithMode(mode, startAt) {
      if (!relayOK()) { toastFn('当前账号未开通 NAS 纯转发权限，不能使用转封装 / 转码', 'err'); return; }
      manualServer = true;
      const at = Math.max(0, Math.floor(startAt || 0));
      clearWatchdog();
      streamMode = mode;
      streamKind = 'stream';
      seekBase = at;
      if (subCtl) subCtl.syncBase();
      pendingResume = 0;
      markSourceStart();
      const tone = !!info.toneMap;
      const encName = encOverride === 'software' ? 'x264 软件编码' : (info.encoderLabel || info.encoder);
      const isRemux = mode === 'remux';
      const isColorFix = tone && colorFix && !isRemux;
      const label = isRemux ? (tone ? ((info.hdr || 'HDR') + ' 原画直通') : '无损转封装')
        : isColorFix ? ((info.hdr || 'HDR') + ' 转码正色')
        : (tone ? ((info.hdr || 'HDR') + ' 色调映射') : (encOverride === 'software' ? '软件转码兜底' : '硬件转码兜底'));
      emit('state', { kind: 'stream', mode, label, tone, colorFix: isColorFix });
      const title = ((isRemux ? (tone ? '原画直通 · 无损转封装…' : '正在无损转封装…') : (isColorFix ? '转码正色 · 色调映射处理中…' : (tone ? 'HDR 色调映射处理中…' : '转码兜底起播中…'))) + (at ? ' · ' + fmtTime(at) : ''));
      const desc = isRemux ? (tone ? '仅换封装不重新编码，秒开可拖进度' : '仅转换封装格式，秒开无损')
        : (tone ? ('将 ' + (info.hdr || 'HDR') + ' 转换为标准 BT.709 SDR 色彩' + (isColorFix ? '（修正直通偏色）' : '')) : ('由 ' + encName + ' 加速'));
      setBuffer(title, desc, true);
      clearSilentAudioCheck();
      const qs = new URLSearchParams({ t: String(at), q: quality, mode });
      if (encOverride) qs.set('enc', encOverride);
      qs.set('aidx', String(audioIndex));
      video.src = info.streamUrl + '?' + qs.toString() + '&k=' + Date.now();
      video.load();
      applyRate();
      video.play().catch(() => {});
      // 换流（切画质 / 切音轨 / 定位 / 编码兜底）后立刻用已知时长重绘进度条，
      // 避免界面停在 --:--；时长未知时回查 /info。
      ensureDuration();
      emit('time', snapshot());
    }

    function startPlayback(startAt) {
      const at = Math.max(0, Math.floor(startAt || 0));
      if (!info) return;
      started = true;
      manualServer = false;
      directRetried = false;
      silentRecoveries = 0;
      introChecked = false;
      outroFired = false;
      const relay = relayOK();
      // 个人默认播放方式 = NAS 纯转发：不跳 302，直接由服务器转发原始流（仅开通该权限的账号）
      if (relay && !info.iso && !encOverride && info.playMode === 'relay') {
        if (needsAudioTranscodeNow(info.probe)) { startStreamWithMode(audioServerMode(), at); return; }
        tryProxy(at);
        return;
      }
      // 非 ISO 且默认音轨浏览器可解码时优先 302 原画直连；已知音轨浏览器解不了
      // （如 Chrome 下的 EAC3/DTS/TrueHD）直接走 remux 转 AAC，避免无声播放。
      if (relay && colorFix && info.toneMap) { startStreamWithMode('transcode', at); return; }
      if (!info.iso && !encOverride) {
        if (needsAudioTranscodeNow(info.probe)) {
          const codec = String((info.probe.audios && info.probe.audios[0] && info.probe.audios[0].codecName) || '特殊编码').toUpperCase();
          if (!relay) {
            clearBuffer();
            emit('fatal', {
              message: '原画默认音轨（' + codec + '）当前浏览器不支持解码，而当前账号未开通 NAS 纯转发（转封装 / 转码）权限，无法起播。请联系管理员开通权限，或换用支持该音轨的浏览器 / 外部播放器。',
              fileName: info.fileName, at: at, directFailed: false,
            });
            return;
          }
          toastFn('原画默认音轨（' + codec + '）当前浏览器不支持解码，已切换无损转封装并转 AAC 音轨', 'info');
          startStreamWithMode(audioServerMode(), at);
          return;
        }
        tryDirect(at, false);
        return;
      }
      // ISO 或用户指定软件编码：必须走服务器转封装 / 转码
      if (!relay) {
        clearBuffer();
        emit('fatal', {
          message: '当前账号未开通 NAS 纯转发（转封装 / 转码）权限，无法播放该文件（ISO 光盘镜像或指定了软件编码）。请联系管理员开通权限。',
          fileName: info.fileName, at: at, directFailed: false,
        });
        return;
      }
      startStreamWithMode(info.mode === 'direct' || !info.mode ? 'remux' : info.mode, at);
    }

    function onVideoError(reason) {
      clearWatchdog();
      if (!video || !info || destroyed) return;
      const code = video.error ? video.error.code : 0;
      const fallbackAt = Math.max(0, Math.floor(
        streamKind === 'direct' ? (pendingResume || video.currentTime || seekBase) : (streamKind === 'proxy' ? (pendingResume || seekBase) : seekBase)
      ));
      if (info.toneMap && streamKind === 'stream') {
        if (streamMode !== 'transcode') {
          toastFn('浏览器无法解码原画，自动切换 GPU 色调映射转码', 'info');
          startStreamWithMode('transcode', seekBase);
          return;
        }
        if (!encOverride && info.encoder !== 'software') {
          toastFn('HDR 色调映射硬件编码不可用，切换软件编码重试', 'info');
          encOverride = 'software';
          startStreamWithMode('transcode', seekBase);
          return;
        }
      }
      if (streamKind === 'direct') {
        if (video.currentTime > 0 && silentRecoveries < 2 && !manualServer) {
          silentRecoveries++;
          tryDirect(Math.max(0, Math.floor(video.currentTime)), true);
          return;
        }
        // 首次 302 失败（Chromium 对 403 有时报 code 4 而非 code 2）先用全新签名重试一次，
        // 绝不直接甩给 /proxy 或 remux 偷跑 NAS 上传。
        if (!directRetried) {
          directRetried = true;
          toastFn('302 直链首次连接未成功，正在刷新签名重试（不经服务器中转）', 'info');
          tryDirect(fallbackAt, true);
          return;
        }
        if (info.autoFallback && relayOK()) {
          toastFn('302 直连失败，按设置回退到服务器转封装 / 转码（将占用 NAS 上传带宽）', 'info');
          startStreamWithMode(colorFix && info.toneMap ? 'transcode' : 'remux', fallbackAt);
          return;
        }
        clearBuffer();
        const why = code === 4
          ? '115 302 直链已返回，但当前浏览器原生不支持该封装/编码（例如 MKV 容器或特殊音轨）。'
          : (reason === 'timeout' ? '连接 115 直链超时。' : '115 302 直链请求失败或被 CDN 拒绝。');
        emit('fatal', {
          message: why + (relayOK()
            ? ' 已停止自动服务器中转/转码，NAS 不会因此产生上行视频流量。可改用外部播放器 302 原画播放，或手动开启服务器转封装。'
            : ' 当前账号未开通 NAS 纯转发（转封装 / 转码）权限，只能 302 直连播放；请联系管理员开通权限，或换用支持该编码的浏览器 / 外部播放器。'),
          fileName: info.fileName, at: fallbackAt, directFailed: true,
        });
        return;
      }
      if (streamKind === 'proxy') {
        if (!relayOK()) { clearBuffer(); emit('fatal', { message: '当前账号未开通 NAS 纯转发权限，服务器转发不可用。', fileName: info.fileName, at: fallbackAt }); return; }
        toastFn('服务器转发仍不可用，切换为无损转封装', 'info');
        startStreamWithMode(colorFix && info.toneMap ? 'transcode' : 'remux', fallbackAt);
        return;
      }
      if (streamKind === 'stream' && streamMode === 'remux') {
        toastFn('浏览器仍不支持该编码，自动启用转码兜底', 'info');
        startStreamWithMode('transcode', seekBase);
        return;
      }
      if (streamKind === 'stream' && streamMode === 'transcode' && !encOverride && info.encoder !== 'software') {
        toastFn('硬件转码不可用，切换软件编码重试', 'info');
        encOverride = 'software';
        startStreamWithMode('transcode', seekBase);
        return;
      }
      const msg = encOverride === 'software'
        ? '转码失败：请确认 ffmpeg 已安装并支持 libx264，或查看服务端日志。'
        : '播放失败：可能是硬件编码器不可用、115 直链过期或 ffmpeg 未安装。';
      clearBuffer();
      emit('fatal', { message: msg, fileName: info.fileName, at: fallbackAt });
    }

    /* ---------- 播放控制 ---------- */

    function seekTo(sec) {
      if (!video || !info || destroyed) return;
      if (seekTimer) { clearTimeout(seekTimer); seekTimer = null; }
      pendingSeekDir = 0;
      seekBurst = 0;
      if (duration() <= 0) ensureDuration();
      const target = clamp(Number(sec) || 0, 0, duration() || Number.MAX_SAFE_INTEGER);
      emit('seeking', { target });
      if (streamKind === 'direct' || streamKind === 'proxy') {
        try {
          video.currentTime = target;
          video.play().catch(() => {});
          return;
        } catch (e) {}
      }
      if (!video.src) { startPlayback(target); return; }
      if (Math.abs(target - displayTime()) < 2) {
        video.play().catch(() => {});
        return;
      }
      setBuffer('正在定位到 ' + fmtTime(target), streamMode === 'remux' ? '从该时间点无损转封装并起播…' : '从该时间点重新定位片源并起播…', true);
      startStreamWithMode(streamMode || 'remux', target);
    }
    function seekBy(delta) {
      const amount = Number(delta) || 0;
      if (dev !== 'tv' || !amount) { seekTo(displayTime() + amount); return; }
      const now = performance.now();
      const dir = amount > 0 ? 1 : -1;
      if (pendingSeekDir !== dir || now - lastSeekInputAt > 1200) {
        pendingSeekTarget = displayTime();
        seekBurst = 0;
      }
      pendingSeekDir = dir;
      lastSeekInputAt = now;
      seekBurst++;
      const base = Math.abs(amount);
      const step = seekBurst >= 6 ? Math.max(60, base) : seekBurst >= 3 ? Math.max(30, base) : base;
      pendingSeekTarget = clamp(pendingSeekTarget + dir * step, 0, duration() > 0 ? Math.max(0, duration() - 1) : Number.MAX_SAFE_INTEGER);
      if (seekTimer) clearTimeout(seekTimer);
      seekTimer = setTimeout(() => { seekTimer = null; seekTo(pendingSeekTarget); }, 180);
      emit('seeking', { target: pendingSeekTarget, pending: true });
    }
    function toggle() {
      if (!video) return;
      if (!video.src || (video.error && !info)) { startPlayback(Math.floor(displayTime())); return; }
      if (video.ended) { seekTo(0); return; }
      if (video.paused) video.play().catch(() => {}); else video.pause();
    }
    function play() { if (video) video.play().catch(() => {}); }
    function pause() { if (video) video.pause(); }

    function retry(software) {
      if (!info) return;
      encOverride = software ? 'software' : '';
      const at = Math.max(0, Math.floor(displayTime()));
      if (software) startStreamWithMode('transcode', at);
      else startPlayback(at);
    }

    function setRate(r, ephemeral) {
      rate = clamp(Number(r) || 1, 0.25, 4);
      if (!ephemeral) { prefs.rate = rate; savePrefs(dev, prefs); }
      applyRate();
      emit('rate', rate);
    }
    function setQuality(q) {
      if (!QUALITIES.includes(q) || q === quality || destroyed) return;
      quality = q;
      prefs.quality = q;
      savePrefs(dev, prefs);
      const at = Math.max(0, Math.floor(displayTime()));
      toastFn('画质已切换为 ' + QLABEL[q] + '，从 ' + fmtTime(at) + ' 继续', 'info');
      // 切换画质会重启 ffmpeg 流，此处先固定并广播一次时长，
      // 保证进度条在重新起播期间仍显示总时长、仍可拖动定位。
      if (duration() > 0) setDuration(duration());
      ensureDuration();
      emit('time', snapshot());
      if (started) {
        introChecked = true;
        // 仅在已处于服务器转码模式时按新上限重启转码；302 直连本身就是原画。
        if (manualServer && streamKind === 'stream') startStreamWithMode(streamMode || 'remux', at);
        else startPlayback(at);
      }
    }
    function setPref(key, val) {
      prefs[key] = val;
      savePrefs(dev, prefs);
      if (key === 'rate') setRate(val);
      if (key === 'quality') setQuality(val);
      if (key === 'colorFix') setColorFix(val);
      if (key === 'volume' && video) { try { video.volume = clamp(Number(val), 0, 1); } catch (e) {} }
    }

    // 转码正色：直通播放 HDR / 杜比视界出现偏色（发灰 / 发绿 / 发紫）时开启，
    // 跳过 302 直连与无损转封装，强制走 GPU 色调映射转码输出 SDR BT.709。
    function setColorFix(v) {
      v = !!v;
      if (v === colorFix) return;
      colorFix = v;
      prefs.colorFix = v;
      savePrefs(dev, prefs);
      emit('colorFix', v);
      if (!info) return;
      const tone = !!info.toneMap;
      if (tone) toastFn(v ? '已开启转码正色：' + (info.hdr || 'HDR') + ' 色调映射为 SDR BT.709' : '已切回原画直通（不重新编码）', 'info');
      if (!started) return;
      introChecked = true;
      const at = Math.max(0, Math.floor(displayTime()));
      if (v && tone) startStreamWithMode('transcode', at);
      else startPlayback(at);
    }
    function getColorFix() { return colorFix; }

    // 切换音轨：直连/转发模式无法换轨，改为从当前位置以 remux / transcode 重新请求流。
    function setAudio(idx) {
      if (!info || destroyed) return;
      idx = Math.max(0, Math.floor(Number(idx) || 0));
      const auds = (info.probe && info.probe.audios) || [];
      if (idx === audioIndex) return;
      if (auds.length && idx >= auds.length) idx = 0;
      audioTouched = true;
      audioIndex = idx;
      emit('audio', audioIndex);
      if (!started) return;
      const at = Math.max(0, Math.floor(displayTime()));
      introChecked = true;
      let mode;
      if (colorFix && info.toneMap) mode = 'transcode';
      else if (streamKind === 'stream') mode = streamMode === 'transcode' ? 'transcode' : 'remux';
      else mode = (info.mode === 'direct' || !info.mode) ? 'remux' : info.mode;
      startStreamWithMode(mode, at);
      const a = auds[audioIndex];
      toastFn('已切换音轨' + (a ? '：' + [a.language, a.title].filter(Boolean).join(' · ') : ''), 'info');
    }
    function getAudio() { return audioIndex; }

    // 从头播放：清除软件编码覆盖并重新起播。
    function restart() {
      if (!info || destroyed) return;
      encOverride = '';
      const at = 0;
      introChecked = false;
      outroFired = false;
      if (!video.src) { startPlayback(0); return; }
      if (streamKind === 'stream') { startStreamWithMode(streamMode || 'remux', at); return; }
      try { video.currentTime = 0; } catch (e) {}
      video.play().catch(() => {});
    }

    // 当前可复制的播放地址（供「复制播放地址 / 投屏」使用）。
    // 外部播放器 / 投屏使用的 302 地址：服务端按请求方 UA 现签 115 直链再 302 跳转，
    // 带 key 参数时无需浏览器登录 Cookie。
    function directExternalURL(fresh) {
      if (!info) return '';
      try {
        const u = new URL(info.externalDirectUrl || info.directUrl, location.origin);
        if (fresh) u.searchParams.set('fresh', '1');
        return u.href;
      } catch (e) { return (info.externalDirectUrl || info.directUrl || ''); }
    }
    function openExternalPlayer() {
      const u = directExternalURL(false);
      if (!u) return;
      if (/Android/i.test(navigator.userAgent) || window.MSApp) {
        const scheme = u.indexOf('https:') === 0 ? 'https' : 'http';
        const rest = u.replace(/^[a-z]+:\/\//i, '');
        try { window.location.href = 'intent://' + rest + '#Intent;scheme=' + scheme + ';type=video/*;end'; return; } catch (e) {}
      }
      try { window.open(u, '_blank', 'noopener'); } catch (e) { window.location.href = u; }
    }
    function startServerFallback(at, transcode) {
      if (!info) return;
      manualServer = true;
      const pos = Math.max(0, Math.floor(at == null ? displayTime() : at));
      startStreamWithMode(transcode || (colorFix && info.toneMap) ? 'transcode' : 'remux', pos);
    }
    function playUrl() {
      if (!info) return '';
      const origin = location.origin;
      if (streamKind === 'direct') return directExternalURL(false);
      if (streamKind === 'proxy' && info.proxyUrl) return origin + info.proxyUrl;
      const qs = new URLSearchParams({ t: String(Math.floor(seekBase)), q: quality, mode: streamMode || 'remux' });
      qs.set('aidx', String(audioIndex));
      if (encOverride) qs.set('enc', encOverride);
      return origin + (info.streamUrl || ('/api/play/' + encodeURIComponent(id) + '/stream')) + '?' + qs.toString();
    }
    function getSkip() { return { intro: skip.intro, outro: skip.outro }; }
    function setSkip(patch) {
      skip = Object.assign({}, skip, patch || {});
      skip.intro = Math.max(0, Math.round(Number(skip.intro) || 0));
      skip.outro = Math.max(0, Math.round(Number(skip.outro) || 0));
      saveSkip(id, skip);
      introChecked = false;
      outroFired = false;
      emit('skip', skip);
    }

    /* ---------- 事件绑定 ---------- */

    video.addEventListener('loadedmetadata', () => {
      applyRate();
      if ((streamKind === 'direct' || streamKind === 'proxy') && pendingResume > 0) {
        try { video.currentTime = pendingResume; } catch (e) {}
        pendingResume = 0;
      }
      // 直连/转发时浏览器在这里才知道真实时长，立即回填给进度条
      if (duration() > 0) { setDuration(duration()); emit('time', snapshot()); }
    }, { signal: sig });
    video.addEventListener('loadeddata', () => { clearWatchdog(); clearBuffer(); emit('time', snapshot()); }, { signal: sig });
    video.addEventListener('canplay', () => { clearWatchdog(); clearBuffer(); emit('time', snapshot()); }, { signal: sig });
    video.addEventListener('playing', () => {
      clearWatchdog(); clearBuffer(); applyRate();
      if (!video.requestVideoFrameCallback) logFirstFrame();
      if (bufferStartedAt > 0) {
        rebufferCount++;
        console.info('[MSPlayer] rebuffer=' + Math.round(performance.now() - bufferStartedAt) + 'ms count=' + rebufferCount + ' item=' + id);
        bufferStartedAt = 0;
      }
      if (!started) started = true;
      scheduleFrameUpdates();
      emit('play', snapshot());
    }, { signal: sig });
    video.addEventListener('play', () => { scheduleFrameUpdates(); emit('play', snapshot()); }, { signal: sig });
    video.addEventListener('pause', () => { cancelFrameUpdates(); saveProgress(false); emit('pause', snapshot()); }, { signal: sig });
    video.addEventListener('timeupdate', () => {
      scheduleFrameUpdates();
      if (!video.paused && (video.requestVideoFrameCallback || window.requestAnimationFrame)) return;
      const now = Date.now();
      if (now - lastTimeEmit > 180) { lastTimeEmit = now; emit('time', snapshot()); }
    }, { signal: sig });
    video.addEventListener('waiting', () => {
      if (video.paused || video.readyState >= 3) return;
      if (!bufferStartedAt) bufferStartedAt = performance.now();
      const tone = !!(info && info.toneMap), hdr = (info && info.hdr) || 'HDR';
      const desc = streamKind === 'direct' ? (tone ? ('正在从 115 CDN 缓冲 ' + hdr + ' 原画数据…') : '正在从 115 CDN 缓冲数据…')
        : streamKind === 'proxy' ? '服务器正在转发 115 数据流…'
        : streamMode === 'remux' ? (tone ? ('正在无损转封装 ' + hdr + ' 原画并传输…') : '正在无损转封装并传输…')
        : tone ? ('正在将 ' + hdr + ' 色调映射为 SDR BT.709 并传输…')
        : '服务器正在转换并传输数据流（转码兜底）…';
      setBuffer('缓冲中…', desc, false);
    }, { signal: sig });
    video.addEventListener('error', () => { clearSilentAudioCheck(); onVideoError(); }, { signal: sig });
    video.addEventListener('seeking', () => { if (streamKind === 'direct') armSilentAudioCheck(); }, { signal: sig });
    video.addEventListener('volumechange', () => {
      if (!video.muted && video.volume > 0 && streamKind === 'direct' && silentTimer === null) armSilentAudioCheck();
    }, { signal: sig });
    video.addEventListener('volumechange', () => {
      emit('volume', { volume: video.volume, muted: video.muted });
    }, { signal: sig });
    video.addEventListener('ended', () => {
      if (destroyed) return;
      saveProgress(false);
      const next = nextEpInfo();
      if (next && prefs.autoNext) { emit('ended', { next, auto: true }); return; }
      emit('ended', {});
    }, { signal: sig });

    // 页面隐藏 / 关闭时用 sendBeacon 保存进度
    const onHide = () => saveProgress(true);
    window.addEventListener('pagehide', onHide, { signal: sig });
    window.addEventListener('beforeunload', onHide, { signal: sig });
    document.addEventListener('visibilitychange', () => {
      if (document.visibilityState === 'hidden') {
        hiddenAt = performance.now();
        resumeAfterVisible = !!video && !video.paused && !video.ended;
        cancelFrameUpdates();
        saveProgress(true);
        return;
      }
      if (!video || destroyed) return;
      const hiddenMs = hiddenAt > 0 ? performance.now() - hiddenAt : 0;
      hiddenAt = 0;
      if (resumeAfterVisible && streamKind === 'direct' && hiddenMs > 30000 && video.readyState < 2) {
        tryDirect(Math.max(0, Math.floor(displayTime())), true);
      } else if (resumeAfterVisible && video.paused) {
        video.play().catch(() => {});
      }
      resumeAfterVisible = false;
      scheduleFrameUpdates();
      tick();
    }, { signal: sig });

    /* ---------- 定时检查：进度上报、跳过片头片尾 ---------- */

    function tick() {
      if (destroyed || !video) return;
      const dur = duration();
      if (!started || dur <= 0 || video.ended) return;
      const pos = displayTime();
      if (!introChecked && pos > 0.8) {
        introChecked = true;
        if (skip.intro > 0 && pos < skip.intro - 0.8) {
          toastFn('已跳过片头至 ' + fmtTime(skip.intro), 'info');
          seekTo(skip.intro);
          return;
        }
      }
      if (skip.outro > 0 && !outroFired && pos >= dur - skip.outro) {
        outroFired = true;
        const next = nextEpInfo();
        emit('skipEnding', { at: pos, next: next || null });
        if (next && prefs.autoNext) {
          try { video.pause(); } catch (e) {}
          emit('ended', { next, auto: true, bySkip: true });
        } else if (streamKind === 'direct' || streamKind === 'proxy') {
          try { video.currentTime = Math.max(0, dur - 0.4); } catch (e) {}
        }
      }
    }

    function startISOFlow() {
      // 回退流程：ISO 无法按需直通读取时，等待服务器缓存完成后起播。
      const st0 = info.isoState || {};
      emit('iso', st0);
      fetch(info.streamUrl + '?t=0', { signal: sig }).catch(() => {});
      let busy = false;
      isoPoll = setInterval(async () => {
        if (destroyed || busy) return;
        busy = true;
        try {
          const j = await api('/api/play/' + encodeURIComponent(id) + '/info');
          if (destroyed) return;
          if (j.isoState) emit('iso', j.isoState);
          if (j.isoDirect === true || (j.isoState && j.isoState.cached)) {
            clearInterval(isoPoll); isoPoll = null;
            info = j;
            setDuration(j.duration);
            emit('info', j);
            emit('time', snapshot());
            startPlayback(0);
          }
        } catch (e) {} finally { busy = false; }
      }, 1300);
    }

    function begin() {
      if (!info) return;
      if (info.iso && info.isoDirect !== true) { startISOFlow(); return; }
      let start = 0;
      const dur = duration();
      if (info.position > 20 && (!dur || info.position < dur - 30)) start = info.position;
      if (start > 0) emit('resume', start);
      startPlayback(start);
    }

    function destroy() {
      if (destroyed) return;
      saveProgress(true);
      destroyed = true;
      pollGen++;
      clearWatchdog();
      clearSilentAudioCheck();
      cancelFrameUpdates();
      if (seekTimer) { clearTimeout(seekTimer); seekTimer = null; }
      if (isoPoll) { clearInterval(isoPoll); isoPoll = null; }
      if (infoPoll) { clearTimeout(infoPoll); infoPoll = null; }
      if (tickTimer) { clearInterval(tickTimer); tickTimer = null; }
      if (subCtl) { try { subCtl.destroy(); } catch (e) {} subCtl = null; }
      ac.abort();
      // 离开播放页：立即停止服务器端可能还在进行的 ISO 回退缓存
      if (info && info.iso && info.isoDirect !== true) {
        try {
          fetch('/api/play/' + encodeURIComponent(id) + '/iso/cancel', {
            method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}', keepalive: true,
          }).catch(() => {});
        } catch (e) {}
      }
      try { video.pause(); video.removeAttribute('src'); video.load(); } catch (e) {}
    }

    tickTimer = setInterval(tick, 500);

    return {
      id, video, device: dev,
      load, begin, startPlayback, seekTo, seekBy, toggle, play, pause, retry, restart,
      startServerFallback, openExternalPlayer, directExternalURL,
      setRate, setQuality, setPref, setAudio, getAudio, playUrl, setColorFix, getColorFix,
      getPrefs: () => prefs, getSkip, setSkip,
      saveProgress, tick, destroy,
      getInfo: () => info,
      getState: snapshot,
      getSub: () => subCtl,
      subLabel: subStateLabel,
    };
  }

  window.MSPlayer = {
    create, loadPrefs, savePrefs, loadSkip, saveSkip, fmtTime,
    ICON, QLABEL, RATES, QUALITIES, DEFAULTS,
  };
})();
