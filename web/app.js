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
    lock: S('<rect x="4" y="10" width="16" height="10" rx="2.5"/><path d="M8 10V7a4 4 0 0 1 8 0v3M12 14v2.5"/>'),
    logout: S('<path d="M10 4H6a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h4M15 8l4 4-4 4M9 12h10"/>'),
    shield: S('<path d="M12 3l8 3.2v5.4c0 4.7-3.2 8.3-8 9.4-4.8-1.1-8-4.7-8-9.4V6.2z"/><path d="M9 12l2 2 4-4"/>'),
    list: S('<path d="M8 6h12M8 12h12M8 18h12M4 6h.01M4 12h.01M4 18h.01"/>'),
    grid: S('<rect x="3" y="3" width="7" height="7" rx="1.5"/><rect x="14" y="3" width="7" height="7" rx="1.5"/><rect x="3" y="14" width="7" height="7" rx="1.5"/><rect x="14" y="14" width="7" height="7" rx="1.5"/>'),
    phone: S('<rect x="7" y="2.5" width="10" height="19" rx="2.5"/><path d="M11 18.5h2"/>'),
    tv: S('<rect x="3" y="6" width="18" height="12" rx="2.5"/><path d="M8 21h8M12 18v3"/>'),
    cc: S('<rect x="3" y="5" width="18" height="14" rx="3"/><path d="M9.6 10.2a2.3 2.3 0 1 0 0 3.6M16.6 10.2a2.3 2.3 0 1 0 0 3.6"/>'),
    audio: S('<path d="M4 9v6h4l5 4V5L8 9z"/><path d="M16 8.5a5 5 0 0 1 0 7M18.5 6a8.5 8.5 0 0 1 0 12"/>'),
    camera: S('<path d="M4 8h3l1.5-2h7L17 8h3v11H4z"/><circle cx="12" cy="13" r="3.2"/>'),
    pip: S('<rect x="3" y="5" width="18" height="14" rx="2.5"/><rect x="12" y="11" width="7" height="5" rx="1" fill="currentColor" stroke="none"/>'),
    cast: S('<path d="M4 6h16v10h-5"/><path d="M4 10a10 10 0 0 1 10 10M4 14a6 6 0 0 1 6 6M4 18a2 2 0 0 1 2 2"/>'),
    quality: S('<rect x="2.5" y="4" width="19" height="13" rx="2.5"/><path d="M8 21h8M12 17v4"/><path d="M7 13V8l3 3 3-3v5M16 8h2a2.5 2.5 0 0 1 0 5h-2z"/>'),
    speed: S('<path d="M4.5 17a8.5 8.5 0 1 1 15 0"/><path d="M12 13.5l4.2-4.2"/><circle cx="12" cy="13.5" r="1.3" fill="currentColor" stroke="none"/>'),
    layers: S('<path d="M12 3l9 5-9 5-9-5z"/><path d="M3 13l9 5 9-5"/>'),
    clock: S('<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3.5 2"/>'),
    chart: S('<path d="M4 20V10M10 20V4M16 20v-7M22 20H2"/>'),
  };

  const MODE_LABEL = { direct: '直接播放 · 302', remux: '转封装 · 无损', transcode: '硬件转码' };
  const QLABEL = { original: '原画', '1080': '1080P', '720': '720P', '480': '480P' };
  const ENC_LABEL = { nvenc: 'NVIDIA NVENC', qsv: 'Intel QSV', vaapi: 'VAAPI', amf: 'AMD AMF', videotoolbox: 'VideoToolbox', software: '软件编码 x264' };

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
  const authUser = () => (S.auth && S.auth.user) || {};
  const isAdmin = () => !!authUser().isAdmin;
  const canPlay = () => !!authUser().canPlay;
  const canAdd = () => !!authUser().canAdd;
  const canRelay = () => !!authUser().canRelay;
  const ROLE_LABEL = { admin: '管理员', member: '成员', guest: '访客' };

  async function api(url, opts = {}) {
    const o = Object.assign({}, opts);
    o.headers = Object.assign({ 'Content-Type': 'application/json' }, opts.headers || {});
    if (o.body && typeof o.body !== 'string') o.body = JSON.stringify(o.body);
    let res;
    try { res = await fetch(url, o); } catch (e) { if (e && e.name === 'AbortError') throw e; throw new Error('无法连接服务：' + e.message); }
    let data = {};
    try { data = await res.json(); } catch (e) {}
    if (res.status === 401 && data && data.authRequired) {
      if (typeof onAuthRequired === 'function') onAuthRequired(!!data.setupRequired);
      throw new Error(data.setupRequired ? '请先设置访问密码' : '登录状态已过期，请重新输入访问密码');
    }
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

  const hexColorRe = /^#[0-9a-fA-F]{6}$/;
  function mixHex(a, b, t) {
    if (!hexColorRe.test(String(a || '')) || !hexColorRe.test(String(b || ''))) return a;
    const A = [1, 3, 5].map((i) => parseInt(String(a).slice(i, i + 2), 16));
    const B = [1, 3, 5].map((i) => parseInt(String(b).slice(i, i + 2), 16));
    const f = (i) => Math.round(A[i] * (1 - t) + B[i] * t);
    return '#' + [0, 1, 2].map((i) => f(i).toString(16).padStart(2, '0')).join('');
  }
  function rgbaOfHex(hex, alpha) {
    if (!hexColorRe.test(String(hex || ''))) return hex;
    const v = [1, 3, 5].map((i) => parseInt(String(hex).slice(i, i + 2), 16));
    return `rgba(${v[0]}, ${v[1]}, ${v[2]}, ${alpha})`;
  }

  const UI_TINT_KEYS = [
    '--bg', '--panel', '--panel-2', '--panel-3', '--input-bg', '--topbar-bg',
    '--text', '--text-2', '--muted', '--border', '--border-strong', '--poster-bg', '--shadow', '--shadow-sm',
  ];
  // Background color presets shared by desktop and device settings UIs.
  const BG_PRESETS = [
    ['', '默认'],
    ['#0b0d12', '午夜黑'],
    ['#0a1626', '深海蓝'],
    ['#071a16', '墨绿'],
    ['#160f26', '紫夜'],
    ['#1d1410', '暖棕'],
    ['#171a12', '森野'],
    ['#12161c', '石墨'],
    ['#f5f1e8', '米白'],
    ['#e9f2f0', '雾青'],
    ['#f4ecf1', '浅樱'],
  ];

  function applyUI(ui) {
    const cur = S.ui || {};
    const src = ui || {};
    const has = (k) => Object.prototype.hasOwnProperty.call(src, k) && src[k] !== undefined && src[k] !== null;
    const pick = (k, def) => (has(k) ? src[k] : (cur[k] !== undefined && cur[k] !== null ? cur[k] : def));
    const rawPref = String(pick('theme', 'dark') || 'dark');
    const pref = ['dark', 'light', 'system'].includes(rawPref) ? rawPref : 'dark';
    const resolved = pref === 'system' ? (matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light') : pref;
    const accent = String(pick('accent', '#00c8a0') || '#00c8a0');
    let bgColor = String(pick('bgColor', '') || '').trim().toLowerCase();
    if (!hexColorRe.test(bgColor)) bgColor = '';
    const bgImage = String(pick('bgImage', '') || '').trim();
    const rootEl = document.documentElement;
    rootEl.dataset.theme = resolved;
    rootEl.style.setProperty('--accent', accent);
    rootEl.style.setProperty('--accent-ink', inkFor(accent));
    UI_TINT_KEYS.forEach((k) => rootEl.style.removeProperty(k));
    if (bgImage) {
      // Custom background image → full-site liquid glass skin.
      delete rootEl.dataset.bg;
      rootEl.dataset.skin = 'glass';
      rootEl.style.setProperty('--bg-photo', `url("/api/ui/background?v=${encodeURIComponent(bgImage)}")`);
      rootEl.style.setProperty('--bg-user', bgColor || (resolved === 'dark' ? '#07090e' : '#e6ebf4'));
    } else {
      delete rootEl.dataset.skin;
      rootEl.style.removeProperty('--bg-photo');
      rootEl.style.removeProperty('--bg-user');
      if (bgColor) {
        rootEl.dataset.bg = 'custom';
        rootEl.style.setProperty('--bg', bgColor);
        const r = parseInt(bgColor.slice(1, 3), 16), g = parseInt(bgColor.slice(3, 5), 16), b = parseInt(bgColor.slice(5, 7), 16);
        const lum = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255;
        const put = (vars) => Object.keys(vars).forEach((k) => rootEl.style.setProperty(k, vars[k]));
        if (lum > 0.52) {
          // Bright page background → light surface palette so free-standing text stays readable.
          put({
            '--panel': mixHex(bgColor, '#ffffff', 0.72),
            '--panel-2': mixHex(bgColor, '#f1f4f9', 0.55),
            '--panel-3': mixHex(bgColor, '#e7ecf4', 0.42),
            '--input-bg': mixHex(bgColor, '#ffffff', 0.82),
            '--topbar-bg': rgbaOfHex(mixHex(bgColor, '#f4f6fb', 0.35), 0.82),
            '--text': '#131a26', '--text-2': '#3d4a5f', '--muted': '#64718a',
            '--border': 'rgba(15, 23, 42, .09)', '--border-strong': 'rgba(15, 23, 42, .18)',
            '--poster-bg': 'linear-gradient(150deg, #dde3ef, #eef1f8)',
            '--shadow': '0 18px 48px rgba(15, 23, 42, .16)', '--shadow-sm': '0 6px 18px rgba(15, 23, 42, .10)',
          });
        } else {
          // Dark page background → dark surface palette with light text.
          put({
            '--panel': mixHex(bgColor, '#141821', 0.55),
            '--panel-2': mixHex(bgColor, '#1b2130', 0.55),
            '--panel-3': mixHex(bgColor, '#232a3c', 0.5),
            '--input-bg': mixHex(bgColor, '#0f131b', 0.45),
            '--topbar-bg': rgbaOfHex(mixHex(bgColor, '#0c0e13', 0.45), 0.84),
            '--text': '#eef2f9', '--text-2': '#b3bccd', '--muted': '#8390a5',
            '--border': 'rgba(255, 255, 255, .085)', '--border-strong': 'rgba(255, 255, 255, .16)',
            '--poster-bg': 'linear-gradient(150deg, #202739, #161b27)',
            '--shadow': '0 18px 48px rgba(0, 0, 0, .5)', '--shadow-sm': '0 6px 18px rgba(0, 0, 0, .35)',
          });
        }
      } else {
        delete rootEl.dataset.bg;
      }
    }
    try { localStorage.setItem('ms-ui', JSON.stringify({ theme: pref, accent, ink: inkFor(accent), bgColor, bgImage })); } catch (e) {}
    S.ui = { theme: pref, accent, bgColor, bgImage };
    scheduleSyncSystemBars();
  }

  // Persist appearance prefs via /api/settings/ui, then re-apply the server result.
  async function applyAndSaveUI(ui) {
    applyUI(ui);
    const cur = S.ui || {};
    const res = await api('/api/settings/ui', {
      method: 'POST',
      body: { theme: cur.theme || 'dark', accent: cur.accent || '#00c8a0', bgColor: cur.bgColor || '' },
    });
    if (res && res.ui) {
      if (S.boot) S.boot.ui = res.ui;
      applyUI(res.ui);
    }
    return res;
  }

  async function uploadBgImage(file) {
    if (!file) throw new Error('请选择背景图文件');
    if (!/^image\/(jpeg|png|webp|gif)$/i.test(file.type || '')) throw new Error('仅支持 JPG / PNG / WebP / GIF 图片');
    if (file.size > 12 * 1024 * 1024) throw new Error('背景图不能超过 12MB');
    const fd = new FormData();
    fd.append('file', file);
    let res;
    try { res = await fetch('/api/settings/ui/background', { method: 'POST', body: fd, credentials: 'same-origin' }); }
    catch (e) { throw new Error('上传失败：' + e.message); }
    let data = {};
    try { data = await res.json(); } catch (e) {}
    if (!res.ok) throw new Error(data.error || `上传失败（HTTP ${res.status}）`);
    if (data.ui) {
      if (S.boot) S.boot.ui = data.ui;
      applyUI(data.ui);
    }
    return data;
  }

  async function removeBgImage() {
    const data = await api('/api/settings/ui/background', { method: 'DELETE' });
    if (data && data.ui) {
      if (S.boot) S.boot.ui = data.ui;
      applyUI(data.ui);
    }
    return data;
  }

  /* Android 壳：状态栏 / 导航栏颜色跟随当前主题背景（无 window.MSApp 时为空操作） */
  function syncSystemBars() {
    const app = window.MSApp;
    if (!app || typeof app.setSystemBars !== 'function') return;
    try {
      const rootEl = document.documentElement;
      const playing = rootEl.classList.contains('in-mplayer') || rootEl.classList.contains('in-tvplayer');
      let r = 12, g = 14, b = 19;
      if (!playing) {
        const col = (getComputedStyle(rootEl).getPropertyValue('--bg') || '').trim();
        const m = /^#([0-9a-fA-F]{6})$/.exec(col);
        if (m) {
          r = parseInt(m[1].slice(0, 2), 16); g = parseInt(m[1].slice(2, 4), 16); b = parseInt(m[1].slice(4, 6), 16);
        } else {
          const rgb = /rgba?\(\s*([\d.]+)[,\s]+([\d.]+)[,\s]+([\d.]+)/.exec(getComputedStyle(document.body).backgroundColor || '');
          if (rgb) { r = Math.round(+rgb[1]); g = Math.round(+rgb[2]); b = Math.round(+rgb[3]); }
        }
      }
      const hex = '#' + [r, g, b].map((v) => Math.max(0, Math.min(255, v)).toString(16).padStart(2, '0')).join('');
      const lum = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255;
      app.setSystemBars(hex, lum > 0.62);
    } catch (e) {}
  }
  let barsSyncRaf = 0;
  function scheduleSyncSystemBars() {
    if (barsSyncRaf) return;
    barsSyncRaf = requestAnimationFrame(() => {
      barsSyncRaf = 0;
      requestAnimationFrame(syncSystemBars);
    });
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
      if (b.pan115.authExpired) {
        return `<div style="display:flex;align-items:center;gap:10px;flex:1;min-width:0">
          <span class="dot" style="background:var(--danger);box-shadow:0 0 0 3px color-mix(in srgb,var(--danger) 22%,transparent)"></span>
          <div style="flex:1;min-width:0"><div class="t1" style="color:var(--danger)">115 登录已失效</div><div class="t2">点击重新扫码登录</div></div>
        </div>`;
      }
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

  function sidebarFootSelfHTML() {
    const u = authUser();
    const initial = esc((u.username || '?').slice(0, 1).toUpperCase());
    return `<div style="display:flex;gap:10px;align-items:center;width:100%;min-width:0">
      <div style="width:32px;height:32px;border-radius:10px;display:grid;place-items:center;background:color-mix(in srgb,var(--accent) 18%,transparent);color:var(--accent);font-weight:800;flex:none">${initial}</div>
      <div style="flex:1;min-width:0;text-align:left"><div class="t1" style="overflow:hidden;text-overflow:ellipsis;white-space:nowrap">${esc(u.username || '未登录')}</div><div class="t2">${esc(ROLE_LABEL[u.role] || '')}${u.canPlay === false ? ' · 仅浏览' : ''}</div></div>
    </div>`;
  }

  /* ----- GitHub 版本更新提示 ----- */
  function paintUpdateBadge() {
    const nav = $('#nav');
    if (!nav) return;
    const u = S.update;
    let b = $('#navUpdate');
    if (u && u.hasUpdate) {
      if (!b) {
        b = document.createElement('button');
        b.id = 'navUpdate';
        b.className = 'nav-item';
        b.dataset.goto = 'settings?tab=about';
        nav.appendChild(b);
      }
      b.innerHTML = `${ICON.download}<span>发现新版本 <span class="badge accent">${esc(u.latest || '')}</span></span>`;
      try {
        const key = 'ms_update_seen_' + (u.latest || '');
        if (!sessionStorage.getItem(key)) {
          sessionStorage.setItem(key, '1');
          toast(`发现新版本 ${u.latest}，可在「关于」查看更新说明`, 'info', 5200);
        }
      } catch (e) {}
    } else if (b) {
      b.remove();
    }
  }
  async function refreshUpdateNotice() {
    try {
      S.update = await api('/api/update');
      paintUpdateBadge();
    } catch (e) { /* 更新检测失败不影响主流程 */ }
  }

  function renderShell() {
    const app = $('#app');
    app.innerHTML = `
      <div class="app">
        <aside class="sidebar">
          <div class="brand">
            <div class="brand-mark">M</div>
            <div><div class="brand-name">MetaStream</div><div class="brand-sub" id="brandSub">115 影视 · v${esc((S.boot && S.boot.version) || '')}</div></div>
          </div>
          <div class="nav-section">媒体库</div>
          <nav class="nav" id="nav">
            <button class="nav-item" data-nav="discover">${ICON.compass}<span>发现</span></button>
            <button class="nav-item" data-nav="library">${ICON.library}<span>影视库</span></button>
            <button class="nav-item" data-nav="history">${ICON.clock}<span>观看记录</span></button>
            <button class="nav-item" data-nav="settings">${ICON.settings}<span>${isAdmin() ? '系统设置' : '个人设置'}</span></button>
            ${isAdmin() ? `<button class="nav-item" data-goto="settings?tab=about">${ICON.info}<span>关于</span></button>` : ''}
          </nav>
          <div class="sidebar-foot">
            ${isAdmin()
              ? `<button class="pan-mini" id="sideFoot" data-goto="settings?tab=pan115">${sidebarFootHTML()}</button>`
              : `<button class="pan-mini" id="sideFoot" data-goto="settings">${sidebarFootSelfHTML()}</button>`}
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
              <span id="topUser" title="当前账号" style="display:inline-flex;align-items:center;gap:6px;padding:4px 10px;border:1px solid var(--border);border-radius:999px;font-size:12px;color:var(--muted);white-space:nowrap">${esc(authUser().username || '')} · ${esc(ROLE_LABEL[authUser().role] || '')}</span>
              <a class="icon-btn" href="/m" target="_blank" rel="noreferrer" title="手机版播放器（/m）">${ICON.phone}</a>
              <a class="icon-btn" href="/tv" target="_blank" rel="noreferrer" title="TV 版播放器（/tv）">${ICON.tv}</a>
              <button class="icon-btn" id="themeToggle" title="切换深浅色">${ICON.moon}</button>
              <button class="icon-btn" id="settingsBtn" title="系统设置">${ICON.settings}</button>
              <button class="icon-btn" id="logoutBtn" title="退出登录">${ICON.logout}</button>
            </div>
          </header>
          <main class="view" id="view"></main>
        </div>
      </div>`;
    $('#nav').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-nav]');
      if (btn) go(btn.dataset.nav);
    });
    $('#sideFoot').addEventListener('click', () => go(isAdmin() ? 'settings?tab=pan115' : 'settings'));
    $('#settingsBtn').addEventListener('click', () => go('settings'));
    $('#logoutBtn').addEventListener('click', async () => {
      if (!confirm('确定退出 MetaStream 登录？')) return;
      try { await api('/api/auth/logout', { method: 'POST', body: {} }); } catch (e) {}
      S.boot = null; S.auth = { configured: true, authenticated: false, user: null };
      leaveView();
      renderAuthScreen(true);
    });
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
      try {
        await applyAndSaveUI({ theme: next, accent: (S.ui && S.ui.accent) || (S.boot.ui && S.boot.ui.accent) || '#00c8a0' });
        if (S.view === 'settings') route();
      } catch (e) { toast(e.message, 'err'); }
    });
    window.addEventListener('error', (e) => {
      const t = e.target;
      if (t && t.tagName === 'IMG') {
        if (t.dataset.retried !== '1' && t.src.includes('/api/img?u=')) {
          t.dataset.retried = '1';
          t.src = t.src + '&r=1';
          return;
        }
        t.style.visibility = 'hidden';
        if (t.closest('.acc-avatar')) t.parentNode.textContent = (t.dataset.fb || '?');
      }
    }, true);
  }

  function setActiveNav(key) {
    $$('#nav .nav-item').forEach((b) => b.classList.toggle('active', b.dataset.nav === key));
    const titles = { discover: '发现', library: '影视库', history: '观看记录', settings: '系统设置', detail: '详情', play: '播放', search: '搜索' };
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
    const bs = $('#brandSub'); if (bs) bs.textContent = '115 影视 · v' + (S.boot.version || '');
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
    delete document.documentElement.dataset.device;
    S.view = '';
    const r = parseHash();
    const view = $('#view');
    S.view = r.head;
    const navKey = ['discover', 'library', 'settings'].includes(r.head) ? r.head : (r.head === 'detail' || r.head === 'search' ? 'discover' : r.head);
    setActiveNav(navKey === 'play' || navKey === 'detail' ? (r.head === 'play' ? 'library' : 'discover') : navKey);
    window.scrollTo({ top: 0 });
    try {
      if (r.head === 'm' && window.MSMobile) {
        document.documentElement.dataset.device = 'mobile';
        await window.MSMobile.route(view, r, window.MS.shared);
      } else if (r.head === 'tv' && window.MSTV) {
        document.documentElement.dataset.device = 'tv';
        await window.MSTV.route(view, r, window.MS.shared);
      } else if (r.head === 'discover') await viewDiscover(view, r);
      else if (r.head === 'detail') await viewDetail(view, r);
      else if (r.head === 'search') await viewSearch(view, r);
      else if (r.head === 'play') await viewPlayer(view, r);
      else if (r.head === 'library') await viewLibrary(view, r);
      else if (r.head === 'history') await viewHistory(view, r);
      else if (r.head === 'settings') await viewSettings(view, r);
      else go('discover');
    } catch (e) {
      view.innerHTML = emptyState(ICON.alert, '页面加载失败', e.message || String(e), `<button class="btn primary" data-goto="discover">返回发现页</button>`);
    }
    scheduleSyncSystemBars();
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
    const inlib = !!it.inLibrary;
    return `<div class="media-card${inlib ? ' in-library' : ''}" data-href="${esc(href)}"${inlib ? ' title="已入库影视库，鼠标悬停查看提示"' : ''}>
      <div class="card-poster">
        ${it.poster ? `<img src="${esc(it.poster)}" loading="lazy" alt="${esc(it.title)}">` : `<div class="ph">${ICON.film}</div>`}
        ${it.vote > 0 ? `<span class="card-rating">${ICON.star}${Number(it.vote).toFixed(1)}</span>` : ''}
        ${it.mediaType === 'tv' ? '<span class="card-flag">剧集</span>' : ''}
        ${inlib ? `<span class="card-lib-tag">${ICON.check} 已入库</span>` : ''}
        <div class="card-overlay">
          <div class="ov-meta"><span>${esc(sub)}</span></div>
          ${inlib ? `<div class="ov-lib-tip">${ICON.check} 已在影视库中，无需重复转存</div>` : ''}
          <div class="ov-overview">${esc(it.overview || '暂无简介，点击查看详情并查找 115 资源')}</div>
          <div class="ov-cta">${ICON.play} ${inlib ? '查看详情 / 查找其他版本' : '查看详情 / 找 115 资源'}</div>
        </div>
      </div>
      <div class="card-title" title="${esc(it.title)}">${esc(it.title)}</div>
      <div class="card-sub">${esc(sub)}${inlib ? '<span class="lib-mini-pill">已入库</span>' : ''}</div>
    </div>`;
  }

  let libStatus = null;
  const normLibT = (s) => String(s || '').toLowerCase().replace(/[^0-9a-z\u4e00-\u9fa5]+/g, '');
  function loadLibraryStatus(force) {
    if (libStatus && !force) return Promise.resolve(libStatus);
    return api('/api/library/status').then((st) => { libStatus = st || {}; return libStatus; });
  }
  function applyInLibFlags(items) {
    if (!libStatus || !Array.isArray(items)) return items || [];
    const tmdbSet = new Set(libStatus.tmdb || []);
    const yrSet = new Set(libStatus.titleYears || []);
    const titleSet = new Set(libStatus.titles || []);
    items.forEach((it) => {
      const mt = it.mediaType === 'tv' ? 'tv' : 'movie';
      if (it.source === 'tmdb' && it.id && tmdbSet.has(mt + ':' + it.id)) { it.inLibrary = true; return; }
      const nt = normLibT(it.title);
      if (!nt || !titleSet.has(nt)) return;
      it.inLibrary = it.year ? yrSet.has(nt + '|' + it.year) : true;
    });
    return items;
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
      html += `<div class="filter-block tmdb-filters">
        <div class="fb-title">筛选（豆瓣直连）</div>
        ${sel('year', '年度', meta.years || [{ key: '', label: '全部年度' }], D.year)}
        ${sel('genre', '类型', [{ key: '', label: '全部类型' }].concat((meta.genres && meta.genres[D.type]) || []), D.genre)}
        ${sel('region', '地区', meta.regions || [{ key: '', label: '全部地区' }], D.region)}
        ${sel('rating', '评分', meta.ratings || [{ key: '', label: '不限评分' }], D.rating)}
        ${sel('sort', '排序', (meta.sorts && meta.sorts[D.type]) || [{ key: '', label: '热度降序' }], D.sort)}
        <button class="link-btn" id="resetFilters">重置筛选</button>
        <div class="hint" style="font-size:11.5px;color:var(--muted);padding:0 6px;line-height:1.6;margin-top:4px">豆瓣数据直连：年度 / 类型 / 地区 / 评分 / 排序会转换为豆瓣标签与评分区间筛选。</div>
      </div>`;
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
          <div id="discoverAP"></div>
          <div id="grid"></div>
          <div class="load-more" id="loadMore"></div>
        </section>
      </div>`;
    const panel = $('#filterPanel');
    const gridHost = $('#grid');
    const loadMore = $('#loadMore');
    if (isAdmin() && window.MSAutoPlan && window.MSAutoPlan.watch) {
      window.MSAutoPlan.watch($('#discoverAP'), api, () => S.view === 'discover' && $('#discoverAP') && $('#discoverAP').isConnected);
    }

    function repaint() {
      panel.innerHTML = filterPanelHTML(D);
      renderResults();
    }
    function renderResults() {
      const head = $('#resultsHead');
      const subParts = [`${D.source === 'douban' ? '豆瓣' : 'TMDB'} · ${D.type === 'movie' ? '电影' : '电视剧'} · ${currentCatLabel(D)}`];
      {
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
        ${isAdmin() ? `<button class="btn sm" id="btnAddAutoPlan" title="把当前分类、年度、类型、地区、评分、排序作为自动转存规则">${ICON.download} 加入自动转存</button>` : ''}
      </div>`;
      const apBtn = $('#btnAddAutoPlan');
      if (apBtn) apBtn.onclick = () => {
        if (!window.MSAutoPlan) return;
        window.MSAutoPlan.addFromDiscover(api, toast, D, S.meta || {}).catch(() => {});
      };
      if (D.loading && D.items.length === 0) {
        gridHost.innerHTML = skeletonCards(12);
        loadMore.innerHTML = '';
        return;
      }
      if (D.error) {
        let action = '';
        if (D.needsTmdb) action = `<button class="btn primary" data-goto="settings?tab=tmdb">${ICON.key} 去配置 TMDB 代理与 Key</button>`;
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
      const reqPage = reset ? 1 : D.page + 1;
      const qs = new URLSearchParams({ source: D.source, type: D.type, category: D.category, page: String(reqPage) });
      ['year', 'sort', 'genre', 'region', 'rating'].forEach((k) => { if (D[k]) qs.set(k, D[k]); });
      try {
        const data = await api('/api/discover?' + qs.toString());
        if (rid !== D.reqId) return;
        const fresh = applyInLibFlags(data.items || []);
        if (reset) {
          D.items = fresh;
        } else {
          const seen = new Set(D.items.map((x) => `${x.source}|${x.mediaType}|${x.id}`));
          for (const it of fresh) {
            const key = `${it.source}|${it.mediaType}|${it.id}`;
            if (!seen.has(key)) { seen.add(key); D.items.push(it); }
          }
        }
        D.page = data.page || reqPage;
        D.totalPages = data.totalPages || 1;
        D.total = data.total || D.items.length;
        D.error = '';
      } catch (e) {
        if (rid !== D.reqId) return;
        if (!reset && D.items.length > 0) {
          toast('加载第 ' + reqPage + ' 页失败：' + (e.message || String(e)), 'err', 3600);
        } else {
          D.error = e.message || String(e);
          D.errorTitle = '加载失败';
          if (/TMDB|代理|Key|令牌/i.test(D.error)) D.needsTmdb = true;
        }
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
        if (k === 'source') { D.category = v === 'douban' ? 'hot' : 'all'; D.year = D.sort = D.genre = D.region = D.rating = ''; }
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

    loadLibraryStatus(true).then(() => {
      applyInLibFlags(D.items);
      if (S.disc === D && gridHost.isConnected) renderResults();
    }).catch(() => {});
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
              ${canAdd()
                ? `<button class="btn primary lg" id="btnFind">${ICON.search} 查找 115 资源</button>`
                : `<span class="badge warn" style="padding:8px 12px">当前账号没有查找 / 添加资源权限</span>`}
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
    const detailFind = $('#btnFind');
    if (detailFind) detailFind.addEventListener('click', () => openResourceDrawer(d));
    $('#btnBack').addEventListener('click', () => (history.length > 1 ? history.back() : go('discover')));
  }

  /* ============================================================
     Resource drawer + transfer
     ============================================================ */
  const candTypeLabel = (t) => ({ movie: '电影', tv: '剧集', anime: '动画', doc: '纪录', other: '其他' }[t] || t || '影片');

  function isMagnetRes(r) {
    const sl = String(r.share_link || '').trim().toLowerCase();
    if (sl.startsWith('magnet:')) return true;
    const t = String((r.resource_type || '') + ' ' + (r.resource_type_display || '')).toLowerCase();
    return t.includes('magnet') || t.includes('磁力');
  }
  function isED2KRes(r) {
    const sl = String(r.share_link || '').trim().toLowerCase();
    if (sl.startsWith('ed2k://')) return true;
    const t = String((r.resource_type || '') + ' ' + (r.resource_type_display || '')).toLowerCase();
    return t.includes('ed2k') || t.includes('电驴') || t.includes('emule');
  }
  function resKindOf(r) { return isMagnetRes(r) ? 'magnet' : isED2KRes(r) ? 'ed2k' : '115'; }
  function priorityBadgesHTML(r) {
    const p = r.priority;
    if (!p) return '';
    const bits = [p.resolution, p.disc, p.format, p.audio].filter(Boolean);
    if (!bits.length && !(p.tags || []).length) return '';
    return `<span class="badge blue" title="自动检测画质与音轨">${ICON.chip} ${esc(bits.concat((p.tags || []).slice(0, 2)).join(' · '))}</span>`;
  }

  const SRC_LABELS = { cue: 'Cue 网关', pansou: 'PanSou', bt: 'BT 索引器' };
  function srcOfResource(r) {
    if (r.source) return r.source;
    const ab = String(r.added_by || '');
    if (ab.startsWith('BT')) return 'bt';
    if (ab === 'PanSou') return 'pansou';
    return 'cue';
  }

  function resourceItemHTML(r, c) {
    const kind = resKindOf(r);
    const cloud = kind !== '115';
    const link = String(r.share_link || '');
    const inlib = !!r.in_library;
    const inlibNote = r.in_library_note || '该影片已在影视库中，多版本会自动合并，可在播放页切换';
    const inlibAttrs = inlib ? `data-inlib="1" data-inlib-note="${esc(inlibNote)}"` : '';
    const metaBits = [];
    if (r.added_at) metaBits.push(`<span>收录 ${esc(fmtDate(r.added_at))}</span>`);
    if (r.added_by) metaBits.push(`<span>by ${esc(r.added_by)}</span>`);
    if (r.extraction_code) metaBits.push(`<span>提取码 ${esc(r.extraction_code)}</span>`);
    const kindLabel = kind === 'magnet' ? '磁力链接' : kind === 'ed2k' ? '电驴链接' : '115 网盘';
    const src = srcOfResource(r);
    return `<div class="res-item${inlib ? ' in-library' : ''}" data-kind="${kind}" data-src="${esc(src)}">
      <div class="rt">
        <span class="badge blue" title="来源：${esc(SRC_LABELS[src] || src)}">${ICON.search} ${esc(SRC_LABELS[src] || src)}</span>
        <span class="badge ${cloud ? 'warn' : 'accent'}">${cloud ? ICON.link : ICON.cloud} ${kindLabel}</span>
        ${priorityBadgesHTML(r)}
        ${r.resource_type_display ? `<span class="badge">${esc(r.resource_type_display)}</span>` : ''}
        ${r.file_size ? `<span class="badge">${esc(r.file_size)}</span>` : ''}
        <span class="badge blue">匹配度 ${Math.round(c.score)}</span>
        ${inlib ? `<span class="badge ok inlib-badge">${ICON.check} ${r.in_library_exact ? '已入库' : '本片已入库'}</span>` : ''}
      </div>
      <div class="desc">${esc(r.description || (kind === 'ed2k' ? '电驴 eD2k 资源，可推送 115 云下载' : cloud ? '磁力资源' : '115 分享资源'))}</div>
      <div class="meta">${metaBits.join('')}</div>
      ${inlib ? `<div class="inlib-hover-tip">${ICON.check}<span>${esc(inlibNote)}</span></div>` : ''}
      <div class="actions">
        <span class="link" data-ltext="${esc(r.id)}">${esc(link || '链接待解析 · 仅在点击复制 / ' + (cloud ? '云下载' : '转存') + ' 时获取')}</span>
        ${canAdd() ? `<button class="btn sm ghost" data-res-copy="1" data-cloud="${cloud ? 1 : 0}" data-link="${esc(link)}" data-rid="${esc(r.id)}">${ICON.copy} ${kind === 'magnet' ? '复制磁力' : kind === 'ed2k' ? '复制电驴' : '复制'}</button>
        ${cloud
          ? `<button class="btn sm primary" data-offline="1" data-link="${esc(link)}" data-rid="${esc(r.id)}" data-desc="${esc(r.description || '')}" ${inlibAttrs}>${ICON.cloud} 115云下载</button>`
          : `<button class="btn sm primary" data-transfer="1" data-link="${esc(link)}" data-code="${esc(r.extraction_code || '')}" data-rid="${esc(r.id)}" data-desc="${esc(r.description || '')}" ${inlibAttrs}>${ICON.play} 转存并播放</button>`}` : `<span class="badge">当前账号没有添加/转存资源权限</span>`}
      </div>
    </div>`;
  }

  function applyResFilter(layers, kind, src) {
    kind = kind || layers.dataset.resKind || 'all';
    src = src || layers.dataset.resSrc || 'all';
    layers.dataset.resKind = kind;
    layers.dataset.resSrc = src;
    layers.querySelectorAll('.res-item[data-kind]').forEach((el) => {
      const k = el.dataset.kind;
      const okK = kind === 'all' || k === kind || (kind === 'cloud' && (k === 'magnet' || k === 'ed2k'));
      const okS = src === 'all' || (el.dataset.src || 'cue') === src;
      el.style.display = okK && okS ? '' : 'none';
    });
    layers.querySelectorAll('[data-res-filter]').forEach((b) => {
      const on = b.dataset.resFilter === kind;
      b.classList.toggle('active', on);
      b.classList.toggle('primary', on);
    });
    layers.querySelectorAll('[data-res-src]').forEach((b) => {
      const on = b.dataset.resSrc === src;
      b.classList.toggle('active', on);
      b.classList.toggle('primary', on);
    });
    layers.querySelectorAll('.cand').forEach((card) => {
      const items = card.querySelectorAll('.res-item[data-kind]');
      if (!items.length) return;
      let vis = 0;
      items.forEach((el) => { if (el.style.display !== 'none') vis++; });
      card.style.display = vis > 0 ? '' : 'none';
    });
  }

  // 已解析出的链接同步回当前弹层的所有按钮与展示文本，后续复制/转存直接复用。
  function syncResolvedLink(rid, link, code) {
    $('#layers').querySelectorAll(`[data-rid="${rid}"]`).forEach((el) => { el.dataset.link = link; if (code) el.dataset.code = code; });
    $('#layers').querySelectorAll(`[data-ltext="${rid}"]`).forEach((el) => { el.textContent = link; });
  }

  async function ensureCopyLink(btn) {
    let link = String(btn.dataset.link || '').trim();
    if (btn.dataset.cloud === '1' && !link.toLowerCase().startsWith('magnet:') && !link.toLowerCase().startsWith('ed2k://')) link = '';
    if (link) return { link, used: 0 };
    const res = await api('/api/resources/link', {
      method: 'POST',
      body: { resourceId: parseInt(btn.dataset.rid, 10) || 0, shareLink: '' },
    });
    if (!res.link) throw new Error('Cue 网关未返回有效磁力链接');
    syncResolvedLink(parseInt(btn.dataset.rid, 10) || 0, res.link, res.extractionCode || '');
    return { link: res.link, used: res.access || 0 };
  }

  async function openResourceDrawer(d) {
    document.body.style.overflow = 'hidden';
    const layers = $('#layers');
    layers.innerHTML = `<div class="backdrop" data-close="1"></div>
      <aside class="drawer" role="dialog" aria-label="115 与磁力资源">
        <div class="drawer-head">
          <div style="flex:1;min-width:0"><h3 style="margin:0">115 与磁力资源 · ${esc(d.title)}</h3>
          <div style="font-size:12px;color:var(--muted);margin-top:2px">${esc(d.year || '')} · 聚合检索：Cue 网关 / PanSou / BT 索引器，已按 TMDB 元数据校准相关度；仅点击复制 / 115云下载 时才解析真实磁力</div></div>
          <button class="icon-btn" data-close="1" title="关闭">${ICON.x}</button>
        </div>
        <div class="drawer-body" id="drawerBody">
          <div class="empty-state" style="padding:40px 16px;border:none;background:transparent"><div class="spinner" style="border-color:var(--border);border-top-color:var(--accent)"></div><div class="t">正在通过 Cue 网关检索磁力资源…</div><div class="d">先取资源引用，不在查找阶段预解析磁力</div></div>
        </div>
      </aside>`;
    layers.onclick = async (e) => {
      if (e.target.closest('[data-close]')) { closeLayers(); return; }
      const sl = e.target.closest('[data-res-src]');
      if (sl) { applyResFilter(layers, layers.dataset.resKind || 'all', sl.dataset.resSrc); return; }
      const fl = e.target.closest('[data-res-filter]');
      if (fl) { applyResFilter(layers, fl.dataset.resFilter, layers.dataset.resSrc || 'all'); return; }
      const cp = e.target.closest('[data-res-copy]');
      if (cp && !cp.disabled) {
        cp.disabled = true; const old = cp.innerHTML; cp.innerHTML = '获取中…';
        try {
          const { link, used } = await ensureCopyLink(cp);
          copyText(link, (cp.dataset.cloud === '1' ? '云下载链接已复制' : '分享链接已复制') + (used > 0 ? '（本次取链接 1 次）' : '（复用已解析链接）'));
        } catch (err) { toast(err.message || '获取链接失败', 'err', 4500); }
        finally { cp.disabled = false; cp.innerHTML = old; }
        return;
      }
      const tr = e.target.closest('[data-transfer]');
      if (tr && !tr.disabled) {
        if (tr.dataset.inlib === '1' && !confirm('避免重复转存提醒\n\n' + (tr.dataset.inlibNote || '该影片已在影视库中') + '\n\n确定仍要继续转存吗？')) return;
        doTransfer(tr, d); return;
      }
      const ol = e.target.closest('[data-offline]');
      if (ol && !ol.disabled) {
        if (ol.dataset.inlib === '1' && !confirm('避免重复推送提醒\n\n' + (ol.dataset.inlibNote || '该影片已在影视库中') + '\n\n确定仍要继续云下载吗？')) return;
        doOfflinePush(ol, d); return;
      }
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
        body.innerHTML = emptyState(ICON.search, 'Cue 网关暂未找到该片',
          '已按片名在 Cue 云端检索网关查询，没有找到匹配资源。可以换个关键词或稍后重试。',
          `<button class="btn" id="retryFind">${ICON.refresh} 重试</button>`);
        const rf = $('#retryFind'); if (rf) rf.addEventListener('click', () => openResourceDrawer(d));
        return;
      }
      const sum115 = res.candidates.reduce((a, c) => a + (c.total115 || 0), 0);
      const sumMag = res.candidates.reduce((a, c) => a + (c.totalMagnet || 0), 0);
      const sumEd2k = res.candidates.reduce((a, c) => a + (c.totalEd2k || 0), 0);
      const rq = res.requests || {};
      const used = (rq.search || 0) + (rq.resources || 0) + (rq.access || 0) + (rq.login || 0);
      const quotaText = res.cached
        ? '缓存命中 · 本次查找访问 Cue 网关 0 次（结果 5 分钟内复用）'
        : `本次查找访问 Cue 网关 ${used} 次：搜索 ${rq.search || 0} · 磁力解析 ${rq.access || 0}`;
      let html = `<div class="kv-line" style="flex-wrap:wrap;gap:8px;align-items:center">
        <span class="badge accent">${ICON.cloud} 命中 ${res.candidates.length} 个条目</span>
        <span class="badge ${sum115 ? 'ok' : ''}">115 分享 ${sum115} 条</span>
        <span class="badge ${sumMag ? 'warn' : ''}">磁力 ${sumMag} 条</span>
        <span class="badge ${sumEd2k ? 'warn' : ''}">电驴 ${sumEd2k} 条</span>
        <span class="badge ${res.cached ? 'ok' : 'blue'}" title="复制后再转存 / 云下载不会重复取链接">${ICON.shield} 查找取链接 0 次 · 已取链接缓存 30 分钟</span>
      </div>
      <div class="kv-line" style="flex-wrap:wrap;gap:6px;align-items:center;margin-bottom:12px">
        <button class="btn sm primary" data-res-filter="all">全部 (${sum115 + sumMag + sumEd2k})</button>
        <button class="btn sm" data-res-filter="115">仅 115 (${sum115})</button>
        <button class="btn sm" data-res-filter="magnet">仅磁力 (${sumMag})</button>
        <button class="btn sm" data-res-filter="ed2k">仅电驴 (${sumEd2k})</button>
        <button class="btn sm" data-res-filter="cloud">云下载 (${sumMag + sumEd2k})</button>
        <span style="font-size:11.5px;color:var(--muted);margin-left:auto">搜索词：<code>${esc(res.query || d.title)}</code></span>
      </div>`;
      // 来源分组：Cue / PanSou / BT 索引器（只显示有结果的来源）
      const srcCounts = { cue: 0, pansou: 0, bt: 0 };
      let srcTotal = 0;
      res.candidates.forEach((c) => (c.resources || []).forEach((r) => {
        const s = srcOfResource(r);
        if (srcCounts[s] !== undefined) { srcCounts[s]++; srcTotal++; }
      }));
      if (srcTotal > 0) {
        const srcBtns = [['all', `全部来源 (${srcTotal})`], ...Object.keys(srcCounts).filter((k) => srcCounts[k] > 0).map((k) => [k, `${SRC_LABELS[k]} (${srcCounts[k]})`])];
        html += `<div class="kv-line" style="flex-wrap:wrap;gap:6px;align-items:center;margin-bottom:12px">
          <span style="font-size:11.5px;color:var(--muted)">按来源：</span>
          ${srcBtns.map(([k, label], i) => `<button class="btn sm ${i === 0 ? 'primary' : ''}" data-res-src="${k}">${esc(label)}</button>`).join('')}
        </div>`;
      }
      html += `<div style="font-size:12px;color:var(--muted);margin:-6px 0 12px">${esc(quotaText)}</div>`;
      html += res.candidates.map((c) => {
        const m = c.movie;
        let resHtml;
        if (!c.checked) {
          resHtml = `<div style="padding:12px 14px;color:var(--muted);font-size:12.5px">本次未查询该条目的资源列表（每次查找只查询匹配度最高的一条）</div>`;
        } else if (c.resources && c.resources.length) {
          resHtml = c.resources.map((r) => resourceItemHTML(r, c)).join('');
        } else {
          resHtml = `<div style="padding:12px 14px;color:var(--muted);font-size:12.5px">该条目下暂无 115 或磁力资源${c.allCount ? `（共 ${c.allCount} 条其他网盘资源，已过滤）` : ''}</div>`;
        }
        const total = (c.total115 || 0) + (c.totalMagnet || 0);
        return `<div class="cand">
          <div class="cand-head">
            ${m.cover ? `<img src="${esc(m.cover)}" style="width:40px;height:56px;border-radius:7px;object-fit:cover;flex:none" alt="">` : ''}
            <div style="flex:1;min-width:0">
              <div class="ct">${esc(m.title)} ${m.release_year ? `<span style="color:var(--muted);font-weight:500">(${m.release_year})</span>` : ''}</div>
              <div style="font-size:11.5px;color:var(--muted)">Cue 网关 · ${candTypeLabel(m.movie_type)}${m.region ? ' · ' + esc(m.region) : ''} · 匹配度 ${Math.round(c.score)}</div>
            </div>
            <span class="badge ${total ? 'accent' : ''}">${total ? `${c.total115 || 0} 个115 · ${c.totalMagnet || 0} 磁力 · ${c.totalEd2k || 0} 电驴` : (c.checked ? '无可用资源' : '未查询')}</span>
          </div>
          ${resHtml}
        </div>`;
      }).join('');
      body.innerHTML = html;
    } catch (e) {
      body.innerHTML = emptyState(ICON.alert, '检索失败', e.message,
        `<button class="btn" data-goto="settings?tab=cue">${ICON.key} 检查 Cue 网关设置</button>`);
    }
  }

  function transferBodyFromBtn(btn, d) {
    return {
      shareLink: btn.dataset.link || '',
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
      originalTitle: d.original || '',
      overview: d.overview || '',
      year: parseInt(d.year || '0', 10) || 0,
      releaseDate: d.date || '',
      runtime: d.runtime || 0,
      genres: d.genres || [],
      countries: d.countries || [],
      genreIds: d.genreIds || [],
      originCountry: d.originCountry || [],
      originalLanguage: d.originalLanguage || '',
      vote: Number(d.vote) || 0,
      voteCount: Number(d.voteCount) || 0,
      popularity: Number(d.popularity) || 0,
    };
  }

  async function doTransfer(btn, d) {
    const old = btn.innerHTML;
    btn.disabled = true;
    btn.innerHTML = btn.dataset.link ? '转存中…' : '取链接并转存中…';
    try {
      const res = await api('/api/transfer', { method: 'POST', body: transferBodyFromBtn(btn, d) });
      showTransferResult(res, d);
    } catch (e) {
      toast(e.message, 'err', 5200);
      btn.disabled = false;
      btn.innerHTML = old;
    }
  }

  async function doOfflinePush(btn, d) {
    const old = btn.innerHTML;
    btn.disabled = true;
    btn.innerHTML = '推送 115 云下载…';
    try {
      const body = transferBodyFromBtn(btn, d);
      const lk = btn.dataset.link || '';
      body.magnet = lk.toLowerCase().startsWith('magnet:') ? lk : '';
      body.link = lk.toLowerCase().startsWith('ed2k://') ? lk : '';
      const res = await api('/api/offline/push', { method: 'POST', body });
      if (res.completed) {
        showTransferResult(res, d);
        return;
      }
      const mount = (S.boot && S.boot.mount) || 'MetaStream';
      $('#layers').innerHTML = `<div class="backdrop" data-close="1"></div>
        <div class="modal" role="dialog" aria-label="已推送 115 云下载">
          <div class="modal-head">
            <div style="width:36px;height:36px;border-radius:10px;display:grid;place-items:center;background:color-mix(in srgb,var(--accent) 16%,transparent);color:var(--accent);flex:none">${ICON.cloud}</div>
            <div style="flex:1;min-width:0"><h3>已推送到 115 云下载</h3>
            <div style="font-size:12px;color:var(--muted)">目标目录 <code>${esc(res.panPath || ('/' + mount + '/' + (res.folder || '')))}</code></div></div>
            <button class="icon-btn" data-close="1">${ICON.x}</button>
          </div>
          <div class="modal-body">
            <p style="margin:0 0 10px;line-height:1.7">${esc(res.message || '磁力已提交离线下载。')}</p>
            <p style="margin:0;font-size:12.5px;color:var(--muted);line-height:1.7">后台会持续跟踪该任务（重启服务不丢失、不受 20 分钟限制），115 云下载完成后会自动写入 STRM 并加入影视库。热门磁力通常秒下；非秒下资源也可稍后在 115 云下载查看进度。</p>
          </div>
          <div class="modal-foot"><button class="btn primary" data-close="1">知道了</button></div>
        </div>`;
      $('#layers').onclick = (e) => { if (e.target.closest('[data-close]')) closeLayers(); };
    } catch (e) {
      toast(e.message || '115 云下载推送失败', 'err', 5600);
      btn.disabled = false;
      btn.innerHTML = old;
    }
  }

  function showTransferResult(res, d) {
    loadLibraryStatus(true).catch(() => {});
    const items = res.items || [];
    const mount = (S.boot && S.boot.mount) || 'MetaStream';
    document.body.style.overflow = 'hidden';
    $('#layers').innerHTML = `<div class="backdrop" data-close="1"></div>
      <div class="modal" role="dialog" aria-label="转存结果">
        <div class="modal-head">
          <div style="width:36px;height:36px;border-radius:10px;display:grid;place-items:center;background:color-mix(in srgb,var(--ok) 16%,transparent);color:var(--ok);flex:none">${ICON.check}</div>
          <div style="flex:1;min-width:0"><h3>转存成功 · 已生成 STRM</h3>
          <div style="font-size:12px;color:var(--muted)">115 目录 <code>${esc(res.panPath || ('/' + mount + '/' + res.folder))}</code> · ${items.length} 个视频文件</div></div>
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
    const sctl = new AbortController();
    onLeave(() => sctl.abort());
    let res;
    try { res = await api('/api/search?q=' + encodeURIComponent(q), { signal: sctl.signal }); }
    catch (e) { if (e && e.name === 'AbortError') return; view.innerHTML = emptyState(ICON.alert, '搜索失败', e.message); return; }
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
    return p.audios.slice(0, 2).map((a) => `${a.codecName ? a.codecName.toUpperCase() : ((a.codecTag || 'AV3A').toUpperCase() + '(无解码器)')} ${a.channels || '?'} 声道${a.channelLayout ? ' (' + a.channelLayout + ')' : ''}`).join(' / ');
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
      if (String(auds[i].codecName || '').toLowerCase() === 'aac' && audioTrackDecodable(auds[i])) return i;
    }
    for (let i = 0; i < auds.length; i++) if (audioTrackDecodable(auds[i])) return i;
    return 0;
  }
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

  async function viewPlayer(view, r) {
    if (!canPlay()) { view.innerHTML = emptyState(ICON.lock, '当前账号不能播放', '访客账号仅可浏览影视库与发现页；如需播放请联系管理员调整账号权限。'); return; }
    const id = r.params.id;
    if (!id) { view.innerHTML = emptyState(ICON.alert, '参数缺失', '缺少播放 ID'); return; }
    view.classList.add('player-view');
    view.style.removeProperty('--player-art');
    onLeave(() => { view.classList.remove('player-view'); view.style.removeProperty('--player-art'); });
    view.innerHTML = `<div class="player-wrap"><div class="skeleton" style="height:440px;border-radius:16px"></div></div>`;
    let info = null, video = null, quality = (S.boot.play && S.boot.play.quality) || '1080';
    let timers = [], watchdog = null, autoNextTimer = null, encOverride = '';
    let streamKind = '', streamMode = '', pendingResume = 0;
    let directRetried = false, manualServer = false;
    let totalDuration = 0, seekBase = 0, dragging = false;
    let left = false, infoPoll = null, pollGen = 0;
    let silentTimer = null;
    onLeave(() => {
      left = true; pollGen++;
      if (infoPoll) { clearTimeout(infoPoll); infoPoll = null; }
      if (silentTimer) { clearTimeout(silentTimer); silentTimer = null; }
    });
    let audioIndex = 0, audioTouched = false, activeMenu = '';
    let subCtl = null, subDrawerCleanup = null;
    let rate = Number(localStorage.getItem('ms_rate') || 1) || 1;
    let colorFix = localStorage.getItem('ms_colorfix') === '1'; // 转码正色：HDR/广色域不直通，强制色调映射转码
    let playlistOpen = localStorage.getItem('ms_pl_open') === '1';
    let autoplay = localStorage.getItem('ms_autoplay') !== '0';
    let moviePlaylist = null;
    const RATES = [0.5, 0.75, 1, 1.25, 1.5, 2, 3];
    const clearWatchdog = () => { if (watchdog) { clearTimeout(watchdog); watchdog = null; } };
    const armWatchdog = (ms, fn) => { clearWatchdog(); watchdog = setTimeout(fn, ms); };
    const clearTimers = () => {
      clearWatchdog();
      if (autoNextTimer) { clearInterval(autoNextTimer); autoNextTimer = null; }
      timers.forEach((t) => clearInterval(t));
      timers = [];
    };
    // Fragmented MP4 piped to the browser reports duration=0 and cannot seek
    // beyond buffered data, so we track the real duration from ffprobe and the
    // offset of the current stream (-ss) ourselves.
    const displayTime = () => (streamKind === 'stream' ? seekBase : 0) + (video ? (video.currentTime || 0) : 0);
    // 直连/转发时浏览器原生 duration 可用；流式 fMP4 的 video.duration 只是
    // 已缓冲的一小段或 Infinity，必须忽略，否则进度条会显示错误时长。
    const nativeDuration = () => {
      if (streamKind === 'stream' || !video) return 0;
      const d = Number(video.duration);
      return isFinite(d) && d > 0 ? d : 0;
    };
    // 时长只接受有效正数：探测中/失败的 /info 响应（duration=0）绝不能把
    // 已知时长清成 --:--，否则进度条 max 会被压成 1 而无法拖动定位。
    const setDuration = (v) => { const d = Number(v) || 0; if (d > 0) totalDuration = d; return totalDuration; };
    const knownDuration = () => totalDuration || (info && Number(info.duration)) || nativeDuration() || 0;
    const qualityLabel = () => {
      const q = quality === 'original' ? ((info && info.probe && info.probe.video && info.probe.video.height >= 2000) ? '4K' : '原画') : (QLABEL[quality] || quality);
      return q;
    };
    const updateControls = () => {
      const seek = $('#pSeek'), label = $('#pTime'), btn = $('#pToggle');
      if (!video || !seek || !label) return;
      const dur = knownDuration();
      const pos = Math.min(displayTime(), dur || Infinity);
      // 时长可能是探测回填或浏览器原生 duration 后到的，随时校正可拖动范围
      const maxStr = String(Math.max(1, Math.floor(dur)));
      if (seek.max !== maxStr) seek.max = maxStr;
      if (!dragging) {
        const value = String(Math.floor(pos));
        if (seek.value !== value) seek.value = value;
      }
      const pct = (dur > 0 ? Math.min(100, (pos / dur) * 100) : 0).toFixed(3) + '%';
      if (seek.style.getPropertyValue('--pct') !== pct) seek.style.setProperty('--pct', pct);
      const timeText = fmtTime(pos) + ' / ' + (dur > 0 ? fmtTime(dur) : '--:--');
      if (label.textContent !== timeText) label.textContent = timeText;
      if (btn) {
        const state = video.paused ? 'paused' : 'playing';
        if (btn.dataset.playState !== state) { btn.dataset.playState = state; btn.innerHTML = video.paused ? ICON.play : ICON.pause; }
      }
      const qp = $('#pQuality2');
      if (qp) {
        const qt = '画质：' + qualityLabel() + ' · 点击切换';
        if (qp.title !== qt) qp.title = qt;
        qp.classList.toggle('active', quality !== 'original');
      }
      const rp = $('#pRate');
      if (rp) {
        const rt = '倍速：' + rate + 'x · 点击切换';
        if (rp.title !== rt) rp.title = rt;
        rp.classList.toggle('active', Number(rate) !== 1);
      }
      const pl = $('#plList .pl-item.active .pl-prog > i'); if (pl && dur > 0) pl.style.width = Math.min(100, (pos / dur) * 100) + '%';
    };
    let frameHandle = null, frameKind = '';
    const cancelFrameUpdates = () => {
      if (frameHandle === null || !video) return;
      try {
        if (frameKind === 'video' && video.cancelVideoFrameCallback) video.cancelVideoFrameCallback(frameHandle);
        else if (frameKind === 'raf') cancelAnimationFrame(frameHandle);
      } catch (e) {}
      frameHandle = null; frameKind = '';
    };
    const scheduleFrameUpdates = () => {
      if (left || !video || video.paused || video.ended || document.visibilityState === 'hidden' || frameHandle !== null) return;
      const onFrame = () => {
        frameHandle = null; frameKind = '';
        if (left || video.paused || document.visibilityState === 'hidden') return;
        updateControls();
        scheduleFrameUpdates();
      };
      if (video.requestVideoFrameCallback) { frameKind = 'video'; frameHandle = video.requestVideoFrameCallback(onFrame); }
      else if (window.requestAnimationFrame) { frameKind = 'raf'; frameHandle = requestAnimationFrame(onFrame); }
    };
    const onPlayerVisibility = () => {
      if (document.visibilityState === 'hidden') cancelFrameUpdates();
      else scheduleFrameUpdates();
    };
    onLeave(cancelFrameUpdates);
    document.addEventListener('visibilitychange', onPlayerVisibility);
    onLeave(() => document.removeEventListener('visibilitychange', onPlayerVisibility));
    let lastSavedPos = -1;
    const saveProgress = (beacon) => {
      if (!video || !info) return;
      const pos = Math.floor(displayTime());
      const dur = Math.floor(knownDuration());
      if (pos < 1 && !info.position) return;
      // Periodic saves only fire when progress actually moved; pause / page
      // hide force a beacon so the last position is never lost.
      if (!beacon && Math.abs(pos - lastSavedPos) < 2) return;
      lastSavedPos = pos;
      const payload = JSON.stringify({ pos, duration: dur });
      if (beacon && navigator.sendBeacon) {
        try { navigator.sendBeacon(`/api/library/${encodeURIComponent(id)}/progress`, new Blob([payload], { type: 'application/json' })); return; } catch (e) {}
      }
      fetch(`/api/library/${encodeURIComponent(id)}/progress`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: payload, keepalive: true }).catch(() => {});
    };
    const onPlayerHidden = () => { if (document.hidden) { try { saveProgress(true); } catch (e) {} } };
    document.addEventListener('visibilitychange', onPlayerHidden);
    onLeave(() => document.removeEventListener('visibilitychange', onPlayerHidden));
    onLeave(() => {
      clearTimers();
      if (info && info.iso && info.isoDirect !== true) cancelIsoCache();
      if (subDrawerCleanup) { try { subDrawerCleanup(); } catch (e) {} subDrawerCleanup = null; }
      if (subCtl) { try { subCtl.destroy(); } catch (e) {} subCtl = null; }
      closeLayers();
      if (video) {
        try { saveProgress(true); } catch (e) {}
        try { video.pause(); video.removeAttribute('src'); video.load(); } catch (e) {}
      }
    });
    window.addEventListener('beforeunload', () => saveProgress(true));

    async function loadInfo() {
      info = await api(`/api/play/${encodeURIComponent(id)}/info`);
      setDuration(info.duration);
      const rawArt = info.backdrop || info.poster || '';
      const artUrl = rawArt ? rawArt + (rawArt.includes('?') ? '&' : '?') + 'v=2' : '';
      const art = artUrl.replace(/'/g, '%27');
      view.style.setProperty('--player-art', art ? `url('${art}')` : 'none');
      render(art);
      if (info.probe && !audioTouched) audioIndex = preferredAudioIdx(info.probe, info.preferredAudioIndex);
      // 未探测过或探测暂时失败时都要回查（时长已知也要拿音轨列表与编码信息）。
      if (!info.iso && (knownDuration() <= 0 || !info.probe || info.probePending)) pollInfoDuration(0);
    }
    function clearSilentAudioCheck() {
      if (silentTimer) { clearTimeout(silentTimer); silentTimer = null; }
    }
    // 302 直连在 AC3/EAC3/DTS/TrueHD 下会出现“画面正常、currentTime 前进、error 为 null，
    // 但音频解码字节数为 0”的静默无声。用解码字节数实测当前设备是否真的解出了声音。
    function armSilentAudioCheck() {
      clearSilentAudioCheck();
      if (!video || streamKind !== 'direct') return;
      if (typeof video.webkitAudioDecodedByteCount !== 'number') return;
      let baseMediaTime = -1, ticks = 0;
      const sample = () => {
        silentTimer = null;
        if (left || !video || streamKind !== 'direct' || !video.src) return;
        if (video.muted || video.volume === 0 || video.seeking || video.readyState < 2) {
          if (++ticks < 20) silentTimer = setTimeout(sample, 1500);
          return;
        }
        const audioBytes = Number(video.webkitAudioDecodedByteCount) || 0;
        if (audioBytes > 512) { clearSilentAudioCheck(); return; }
        const curTime = Number(video.currentTime) || 0;
        if (baseMediaTime < 0) baseMediaTime = curTime;
        if ((curTime - baseMediaTime >= 1.5 && audioBytes === 0) || ++ticks >= 14) {
          clearSilentAudioCheck();
          const at = Math.max(0, Math.floor(curTime || pendingResume || 0));
          toast('当前浏览器无法解码原画音轨（有画面但无声），已切换转封装并转 AAC 音轨', 'info', 3200);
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
    // 远端 ffprobe 在后台跑，拿到时长/编码/音轨信息后回填进度条与播放策略，
    // 不阻塞起播请求。轮询只保留一条链，页面离开/画质切换后的旧响应不会覆盖状态。
    function pollInfoDuration(tries) {
      if (left || tries > 40) return;
      if (knownDuration() > 0 && info.probe) return;
      if (infoPoll) { clearTimeout(infoPoll); infoPoll = null; }
      const gen = pollGen;
      infoPoll = setTimeout(async () => {
        infoPoll = null;
        if (left || gen !== pollGen) return;
        if (knownDuration() > 0 && info.probe) return;
        try {
          const j = await api(`/api/play/${encodeURIComponent(id)}/info`);
          if (left || gen !== pollGen) return;
          const d = Number(j.duration) || 0;
          if (d > 0 || j.probe) {
            Object.assign(info, j);
            if (j.probe) info.probe = j.probe;
            if (d > 0) info.duration = d;
            setDuration(d);
            if (!audioTouched && info.probe) audioIndex = preferredAudioIdx(info.probe, info.preferredAudioIndex);
            const strat = $('#pStrategy');
            if (strat && j.reason) strat.textContent = j.reason;
            const badge = $('#pModeBadge');
            if (badge && j.mode === 'remux' && !(colorFix && j.toneMap)) { badge.textContent = j.toneMap ? (j.hdr || 'HDR') + ' 原画直通' : '无损转封装'; badge.className = 'badge ok'; }
            const vcell = view.querySelectorAll('.info-cell .v');
            if (vcell && vcell.length >= 3 && info.probe) {
              vcell[1].textContent = probeDesc(info.probe);
              vcell[2].textContent = audioDescOf(info.probe);
            }
            if (activeMenu === 'audio') openMenu(activeMenu);
            updateControls();
            if (j.probe && streamKind === 'direct' && video && typeof video.webkitAudioDecodedByteCount !== 'number' && needsAudioTranscodeNow(info.probe)) {
              startStreamWithMode(audioServerMode(), Math.max(0, Math.floor(displayTime())));
            }
            if (info.probe && knownDuration() > 0) return;
          }
        } catch (e) {}
        pollInfoDuration(tries + 1);
      }, tries < 8 ? 1200 : 3000);
    }
    function overlayHTML(kind, title, desc, extra = '') {
      const icon = kind === 'spin' ? `<div class="spinner"></div>` : kind === 'err' ? `<div style="width:44px;height:44px;color:#ff8a95">${ICON.alert}</div>` : '';
      return `${icon}<div class="po-title">${esc(title)}</div><div class="po-desc">${esc(desc)}</div>${extra}`;
    }
    function setOverlay(html) {
      const ov = $('#overlay'); if (!ov) return;
      if (!html) { ov.style.display = 'none'; ov.innerHTML = ''; } else { ov.style.display = 'flex'; ov.innerHTML = html; }
    }
    function setStrategy(label, cls, desc) {
      const b = $('#pModeBadge'), s = $('#pStrategy');
      if (b) { b.textContent = label; b.className = 'badge ' + (cls || 'accent'); }
      if (s && desc) s.textContent = desc;
    }
    function renderPlaylist() {
      const aside = $('#pPlaylist');
      if (!aside) return;
      let items = [];
      if (info.episodes && info.episodes.length > 1) {
        items = info.episodes.map((ep) => ({
          id: ep.id,
          title: (ep.label ? ep.label + ' · ' : '') + String(ep.fileName || '').replace(/\.[^.]+$/, ''),
          sub: ep.fileName || '', duration: ep.duration || 0, pos: ep.playPos || 0,
          thumb: info.poster || info.backdrop || '', active: ep.id === info.id,
        }));
      } else if (moviePlaylist) {
        items = moviePlaylist.map((it) => Object.assign({}, it, { active: it.id === info.id }));
      } else {
        items = [{ id: info.id, title: info.title, sub: info.fileName, duration: knownDuration(), pos: displayTime(), thumb: info.poster || info.backdrop || '', active: true }];
      }
      aside.innerHTML = `<div class="pl-head">
          <h3>播放列表 (${items.length})</h3>
          <label class="pl-switch" title="播完自动播放下一集/下一部"><span>连播</span><input type="checkbox" id="pAutoplay" ${autoplay ? 'checked' : ''}></label>
        </div>
        <div class="pl-list" id="plList">${items.map((it) => {
          const pct = it.duration > 0 && it.pos > 0 ? Math.min(100, Math.round((it.pos / it.duration) * 100)) : 0;
          return `<button class="pl-item ${it.active ? 'active' : ''}" data-pl-id="${esc(it.id)}" title="${esc(it.sub || it.title)}">
            <span class="pl-thumb">${it.thumb ? `<img src="${esc(it.thumb)}" loading="lazy" alt="">` : ''}</span>
            <span class="pl-info">
              <span class="pl-name">${esc(it.title)}</span>
              <span class="pl-meta">${[it.duration > 0 ? fmtTime(it.duration) : '', it.pos > 0 && it.duration > 0 ? '已看 ' + fmtTime(it.pos) : ''].filter(Boolean).join(' · ') || '待播放'}</span>
              ${pct > 0 ? `<span class="pl-prog"><i style="width:${pct}%"></i></span>` : ''}
            </span>
          </button>`;
        }).join('')}</div>`;
      const chk = $('#pAutoplay');
      if (chk) chk.onchange = (e) => { autoplay = e.target.checked; localStorage.setItem('ms_autoplay', autoplay ? '1' : '0'); toast(autoplay ? '已开启自动连播' : '已关闭自动连播', 'info', 1600); };
    }
    async function loadMoviePlaylist() {
      try {
        const data = await api('/api/library?type=movie&sort=added&pageSize=30');
        moviePlaylist = (data.items || []).map((it) => ({
          id: it.id, title: it.title, sub: it.fileName, duration: it.duration || 0, pos: it.playPos || 0,
          thumb: it.poster || it.backdrop || '',
        }));
        renderPlaylist();
      } catch (e) {}
    }
    function closeMenu() {
      activeMenu = '';
      const m = $('#pcMenu');
      if (m) { m.hidden = true; m.innerHTML = ''; }
    }
    function updateSubBtn() {
      const b = $('#pSubBtn');
      if (!b || !subCtl) return;
      const st = subCtl.state();
      b.classList.toggle('active', !!st.active);
      b.title = st.active ? ('当前字幕：' + st.label + ' · 点击更换或搜索字幕') : '字幕与在线字幕搜索（快捷键 C）';
    }
    function openSubtitleDrawer() {
      if (!subCtl || !window.MSSub) return;
      closeMenu();
      if (subDrawerCleanup) { try { subDrawerCleanup(); } catch (e) {} subDrawerCleanup = null; }
      document.body.style.overflow = 'hidden';
      const layers = $('#layers');
      layers.innerHTML = `<div class="backdrop" data-close="1"></div>
        <aside class="drawer" role="dialog" aria-label="字幕与在线搜索">
          <div class="drawer-head">
            <h3 style="margin:0">字幕 · 在线搜索与导入</h3>
            <span class="badge accent">支持 SRT / ASS / VTT</span>
            <button class="icon-btn" data-close="1" title="关闭">${ICON.x}</button>
          </div>
          <div class="drawer-body" id="subDrawerBody"></div>
        </aside>`;
      const closeSub = () => {
        if (subDrawerCleanup) { try { subDrawerCleanup(); } catch (e) {} subDrawerCleanup = null; }
        closeLayers();
      };
      layers.onclick = (e) => { if (e.target.closest('[data-close]')) closeSub(); };
      subDrawerCleanup = window.MSSub.mountPanel($('#subDrawerBody'), subCtl, {
        api,
        toast: (m, k) => toast(m, k),
        onApplied: updateSubBtn,
      });
      updateSubBtn();
    }
    function openMenu(kind) {
      const menu = $('#pcMenu');
      if (!menu || !video) return;
      if (activeMenu === kind) { closeMenu(); return; }
      activeMenu = kind;
      const row = (active, val, label, sub) => `<button data-mi="${esc(val)}" class="${active ? 'active' : ''}"><span>${label}</span>${sub ? `<small>${sub}</small>` : ''}</button>`;
      let html = '';
      if (kind === 'audio') {
        html = `<div class="pm-title">音轨</div>`;
        const auds = (info.probe && info.probe.audios) || [];
        if (!auds.length) html += `<div class="pm-empty">未检测到音轨信息</div>`;
        auds.forEach((a, i) => {
          const lab = [a.language, a.title].filter(Boolean).join(' · ') || ('音轨 ' + (i + 1));
          const codecLab = a.codecName ? a.codecName.toUpperCase() : ((a.codecTag || '未知编码').toUpperCase() + '（无解码器）');
          const sub = [codecLab, a.channels ? a.channels + ' 声道' : ''].filter(Boolean).join(' ');
          html += row(audioIndex === i, 'a:' + i, esc(lab), esc(sub));
        });
      } else if (kind === 'quality') {
        html = `<div class="pm-title">画质</div>` + ['original', '1080', '720', '480'].map((q) => row(quality === q, q, QLABEL[q] || q, '')).join('');
      } else if (kind === 'rate') {
        html = `<div class="pm-title">倍速</div>` + RATES.map((x) => row(rate === x, String(x), x + 'x', '')).join('');
      } else if (kind === 'version') {
        html = `<div class="pm-title">版本选择（${(info.versions || []).length} 个）</div>`;
        (info.versions || []).forEach((v) => {
          const bits = [v.resolution, v.disc, v.format, v.audio].filter(Boolean).join(' · ');
          html += row(v.id === info.id, 'v:' + v.id, esc(v.fileName), esc(bits + (v.size ? ' · ' + fmtSize(v.size) : '')));
        });
      }
      menu.innerHTML = html;
      menu.hidden = false;
    }
    function switchAudio() {
      const at = Math.max(0, Math.floor(displayTime()));
      if (streamKind === 'stream') {
        startStreamWithMode(streamMode === 'transcode' ? 'transcode' : 'remux', at);
      } else {
        startStreamWithMode(colorFix && info.toneMap ? 'transcode' : (info.mode === 'direct' || !info.mode ? 'remux' : info.mode), at);
      }
      const auds = (info.probe && info.probe.audios) || [];
      const a = auds[audioIndex];
      toast('已切换音轨' + (a ? '：' + [a.language, a.title].filter(Boolean).join(' · ') : ''), 'info', 2200);
    }
    async function takeShot() {
      if (!video) return;
      const t = displayTime();
      const name = `${String(info.title || 'frame').replace(/[\\/:*?"<>|]/g, '_')}_${fmtTime(t).replace(/:/g, '-')}.jpg`;
      const dl = (blob) => {
        const a = document.createElement('a');
        a.href = URL.createObjectURL(blob); a.download = name;
        document.body.appendChild(a); a.click(); a.remove();
        setTimeout(() => URL.revokeObjectURL(a.href), 4000);
      };
      // Same-origin stream/proxy can be captured directly; 302 CDN playback
      // taints the canvas so the server grabs the frame with ffmpeg instead.
      if (streamKind !== 'direct' && video.videoWidth) {
        try {
          const c = document.createElement('canvas');
          c.width = video.videoWidth; c.height = video.videoHeight;
          c.getContext('2d').drawImage(video, 0, 0, c.width, c.height);
          const blob = await new Promise((res) => c.toBlob(res, 'image/jpeg', 0.92));
          if (blob) { dl(blob); toast('截图已保存', 'ok', 1800); return; }
        } catch (e) {}
      }
      toast('正在截取当前画面…', 'info', 1500);
      try {
        const resp = await fetch(`/api/play/${encodeURIComponent(id)}/frame?t=${Math.floor(t)}&k=${Date.now()}`);
        if (!resp.ok) {
          const j = await resp.json().catch(() => ({}));
          throw new Error(j.error || ('HTTP ' + resp.status));
        }
        dl(await resp.blob());
        toast('截图已保存', 'ok', 1800);
      } catch (e) { toast('截图失败：' + e.message, 'err', 4000); }
    }
    async function togglePip() {
      try {
        if (document.pictureInPictureElement) { await document.exitPictureInPicture(); return; }
        if (video.requestPictureInPicture) await video.requestPictureInPicture();
        else toast('当前浏览器不支持画中画', 'info');
      } catch (e) { toast('画中画不可用：' + e.message, 'info', 2600); }
    }
    async function castVideo() {
      const remote = video && video.remote;
      if (remote && remote.state !== 'disconnected') {
        try { await remote.prompt(); return; } catch (e) {}
      }
      const u = streamKind === 'direct'
        ? external302URL(false)
        : (streamKind === 'proxy' ? location.origin + info.directUrl
          : location.origin + info.streamUrl + '?t=' + Math.floor(seekBase) + '&q=' + quality + '&mode=' + (streamMode || 'remux') + '&aidx=' + audioIndex);
      copyText(u, '当前浏览器不支持投屏，已复制播放地址');
    }
    // 播放列表侧栏高度与 16:9 舞台保持同步，避免侧栏内容把整行网格撑高
    function syncPlaylistHeight() {
      const body = $('#pBody'), stage = $('#pStage'), pl = $('#pPlaylist');
      if (!body || !stage || !pl) return;
      if (!body.classList.contains('pl-open') || window.matchMedia('(max-width: 980px)').matches) {
        pl.style.maxHeight = '';
        return;
      }
      const h = Math.round(stage.getBoundingClientRect().height);
      if (h > 0) pl.style.maxHeight = h + 'px';
    }
    function togglePlaylist() {
      playlistOpen = !playlistOpen;
      localStorage.setItem('ms_pl_open', playlistOpen ? '1' : '0');
      const body = $('#pBody'), btn = $('#pPl');
      if (body) body.classList.toggle('pl-open', playlistOpen);
      if (btn) btn.classList.toggle('active', playlistOpen);
      if (playlistOpen && !(info.episodes && info.episodes.length > 1) && !moviePlaylist) loadMoviePlaylist();
      requestAnimationFrame(syncPlaylistHeight);
    }

    function render(art) {
      const ep = info.season || info.episode ? `<span class="p-ep">S${String(info.season || 0).padStart(2, '0')}E${String(info.episode || 0).padStart(2, '0')}</span>` : '';
      view.innerHTML = `<div class="player-wrap fade-in">
        <div class="player-ambient" aria-hidden="true">${art ? `<img src="${art}" alt="">` : ''}</div>
        <div class="player-head">
          <button class="btn ghost sm" id="pBack">${ICON.arrowLeft} 返回</button>
          <div class="player-thumb">${info.poster ? `<img src="${esc(info.poster)}" alt="">` : ICON.film}</div>
          <div class="pt">
            <div class="p-eyebrow">正在播放 · 115 影视库</div>
            <h1>${esc(info.title)}${ep}</h1>
            <div class="pf">${esc(info.mediaType === 'tv' ? '剧集' : '电影')} · ${fmtSize(info.size)}${info.iso ? ' · 光盘镜像' : ''}</div>
          </div>
          <div class="player-badges">
            <span class="badge accent" id="pModeBadge">直连优先</span>
            ${info.hdr ? `<span class="badge warn">${esc(info.hdr)}${colorFix ? ' 转码正色' : ' 原画'}</span>` : ''}
            ${info.episodeCount ? `<span class="badge blue">第 ${(info.episodeIndex || 0) + 1} / ${info.episodeCount} 集</span>` : ''}
            ${info.versionCount > 1 ? `<span class="badge accent">${info.versionCount} 个版本 · 可切换</span>` : ''}
            ${!info.iso ? `<span class="badge">${esc(info.encoderLabel || ENC_LABEL[info.encoder] || info.encoder)} · 兜底</span>` : '<span class="badge warn">ISO</span>'}
          </div>
        </div>
        <div class="player-body ${playlistOpen ? 'pl-open' : ''}" id="pBody">
          <div class="player-stage" id="pStage">
            <video id="video" playsinline preload="metadata" referrerpolicy="no-referrer" ${art ? `poster="${esc(art)}"` : ''}></video>
            <div class="player-overlay" id="overlay"></div>
            <div class="player-controls" id="pControls">
              <div class="pc-menu" id="pcMenu" hidden></div>
              <div class="pc-progress">
                <input type="range" id="pSeek" min="0" max="${Math.max(1, Math.floor(knownDuration()))}" step="1" value="0" aria-label="播放进度">
                <span class="pc-time" id="pTime">00:00 / ${knownDuration() > 0 ? fmtTime(knownDuration()) : '--:--'}</span>
              </div>
              <div class="pc-row">
                <button class="pc-btn" id="pToggle" title="播放 / 暂停">${ICON.play}</button>
                ${info.prevId ? `<button class="pc-btn" id="pPrev" title="上一集">${ICON.arrowLeft}</button>` : ''}
                ${info.nextId ? `<button class="pc-btn" id="pNext" title="下一集">${ICON.arrowRight}</button>` : ''}
                <button class="pc-btn pc-volume" id="pMute" title="静音 / 取消静音">${ICON.audio}</button>
                <span class="pc-spacer"></span>
                <button class="pc-btn" id="pAudio" data-menu-btn="audio" title="音轨">${ICON.audio}</button>
                ${info.versionCount > 1 ? `<button class="pc-btn" id="pVersion" data-menu-btn="version" title="切换本片的其他版本（${info.versionCount} 个）">${ICON.layers}</button>` : ''}
                <button class="pc-btn" id="pSubBtn" title="字幕与在线字幕搜索（快捷键 C）">${ICON.cc}</button>
                <button class="pc-btn ${quality !== 'original' ? 'active' : ''}" id="pQuality2" data-menu-btn="quality" title="画质：${qualityLabel()} · 点击切换">${ICON.quality}</button>
                <button class="pc-btn ${Number(rate) !== 1 ? 'active' : ''}" id="pRate" data-menu-btn="rate" title="倍速：${rate}x · 点击切换">${ICON.speed}</button>
                ${info.toneMap && info.canRelay ? `<button class="pc-btn ${colorFix ? 'active' : ''}" id="pColor" title="${colorFix ? '当前：转码正色（HDR→SDR 色调映射）· 点击切回原画直通' : '当前：原画直通（不重新编码）· 点击切换转码正色'}">${ICON.palette}</button>` : ''}
                <button class="pc-btn" id="pShot" title="截图">${ICON.camera}</button>
                <button class="pc-btn" id="pPip" title="画中画">${ICON.pip}</button>
                <button class="pc-btn" id="pCast" title="投屏 / 复制播放地址">${ICON.cast}</button>
                <button class="pc-btn ${playlistOpen ? 'active' : ''}" id="pPl" title="播放列表">${ICON.list}</button>
                <button class="pc-btn" id="pFull" title="全屏">${ICON.fullscreen}</button>
              </div>
            </div>
          </div>
          <aside class="player-playlist" id="pPlaylist"></aside>
        </div>
        <div class="player-bar">
          <button class="btn sm" id="pRestart">${ICON.refresh} 从头播放</button>
          ${(info.episodes && info.episodes.length > 1) ? `<button class="btn sm" id="pPrevEp" ${info.prevId ? '' : 'disabled'}>${ICON.arrowLeft} 上一集</button>
            <button class="btn sm" id="pNextEp" ${info.nextId ? '' : 'disabled'}>下一集 ${ICON.arrowRight}</button>
            <button class="btn sm primary" id="pEpisodes">${ICON.list} 选集 (${info.episodeCount})</button>` : ''}
          <span class="spacer"></span>
          <button class="btn sm ghost" id="pCopy">${ICON.copy} 复制播放地址</button>
        </div>
        <div class="info-grid">
          <div class="info-cell" style="grid-column:span 2"><div class="k">播放策略</div><div class="v" id="pStrategy" style="font-weight:560;font-size:13px">${esc(info.reason || '')}</div></div>
          <div class="info-cell"><div class="k">视频流</div><div class="v">${esc(probeDesc(info.probe))}</div></div>
          <div class="info-cell"><div class="k">音频流</div><div class="v">${esc(audioDescOf(info.probe))}</div></div>
          <div class="info-cell"><div class="k">STRM 文件</div><div class="v" style="font-size:12px;font-weight:500;word-break:break-all">${info.strm ? esc(info.strm) : '未生成（可在影视库中补生成）'}</div></div>
        </div>
      </div>`;
      video = $('#video');
      if (window.MSSub) {
        subCtl = window.MSSub.create({
          itemId: id, video, api,
          getBase: () => (streamKind === 'stream' ? seekBase : 0),
          onChange: updateSubBtn,
        });
        subCtl.restore();
        updateSubBtn();
      }
      $('#pSubBtn').addEventListener('click', openSubtitleDrawer);
      const seek = $('#pSeek');
      $('#pBack').addEventListener('click', () => (history.length > 1 ? history.back() : go('library')));
      $('#pRestart').addEventListener('click', () => { encOverride = ''; seekTo(0); });
      if ($('#pPrev')) $('#pPrev').addEventListener('click', () => { if (info.prevId) go('play/' + info.prevId); });
      if ($('#pNext')) $('#pNext').addEventListener('click', () => { if (info.nextId) go('play/' + info.nextId); });
      if ($('#pPrevEp')) $('#pPrevEp').addEventListener('click', () => { if (info.prevId) go('play/' + info.prevId); });
      if ($('#pNextEp')) $('#pNextEp').addEventListener('click', () => { if (info.nextId) go('play/' + info.nextId); });
      if ($('#pEpisodes')) $('#pEpisodes').addEventListener('click', openEpisodeDrawer);
      $('#pMute').addEventListener('click', () => { if (video) { video.muted = !video.muted; toast(video.muted ? '已静音' : '已取消静音', 'info', 1300); } });
      $('#pCopy').addEventListener('click', () => {
        const u = streamKind === 'direct'
          ? external302URL(false)
          : (streamKind === 'proxy' ? location.origin + info.directUrl
            : location.origin + info.streamUrl + '?t=' + Math.floor(seekBase) + '&q=' + quality + '&mode=' + (streamMode || 'remux') + '&aidx=' + audioIndex + (encOverride ? '&enc=' + encOverride : ''));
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
      // feature buttons
      $$('[data-menu-btn]', view).forEach((b) => b.addEventListener('click', (e) => { e.stopPropagation(); openMenu(b.dataset.menuBtn); }));
      const menu = $('#pcMenu');
      menu.addEventListener('click', (e) => {
        const b = e.target.closest('[data-mi]');
        if (!b) return;
        const val = b.dataset.mi;
        if (activeMenu === 'audio') {
          const idx = Number(val.slice(2));
          closeMenu();
          if (idx === audioIndex) return;
          audioTouched = true;
          audioIndex = idx;
          switchAudio();
        } else if (activeMenu === 'quality') {
          quality = val;
          closeMenu();
          const at = Math.floor(displayTime());
          toast('画质已切换为 ' + qualityLabel() + '，从 ' + fmtTime(at) + ' 继续', 'info', 2000);
          // 换流前固定时长并立即重绘，避免重新起播期间进度条退回 --:-- / max=1
          if (knownDuration() > 0) setDuration(knownDuration());
          pollGen++;
          updateControls();
          if (manualServer && streamKind === 'stream') startStreamWithMode(streamMode || 'remux', at);
          else startPlayback(at);
          updateControls();
          if (!info.iso && knownDuration() <= 0) pollInfoDuration(0);
        } else if (activeMenu === 'rate') {
          rate = Number(val) || 1;
          localStorage.setItem('ms_rate', String(rate));
          closeMenu();
          if (video) video.playbackRate = rate;
          updateControls();
          toast('播放速度 ' + rate + 'x', 'info', 1400);
        } else if (activeMenu === 'version') {
          const vid = val.slice(2);
          closeMenu();
          if (vid && vid !== id) {
            const v = (info.versions || []).find((x) => x.id === vid);
            toast('切换版本：' + (v ? (v.fileName || v.resolution) : vid), 'info', 2200);
            go('play/' + vid);
          }
        }
      });
      $('#pShot').addEventListener('click', takeShot);
      $('#pPip').addEventListener('click', togglePip);
      $('#pCast').addEventListener('click', castVideo);
      $('#pPl').addEventListener('click', togglePlaylist);
      if ($('#pColor')) $('#pColor').addEventListener('click', () => {
        colorFix = !colorFix;
        localStorage.setItem('ms_colorfix', colorFix ? '1' : '0');
        const b = $('#pColor');
        if (b) { b.classList.toggle('active', colorFix); b.title = colorFix ? '当前：转码正色（HDR→SDR 色调映射）· 点击切回原画直通' : '当前：原画直通（不重新编码）· 点击切换转码正色'; }
        const at = Math.max(0, Math.floor(displayTime()));
        toast(colorFix ? '已切换为转码正色：' + (info.hdr || 'HDR') + ' 色调映射为 SDR BT.709' : '已切回原画直通（不重新编码）', 'info', 2400);
        startPlayback(at);
      });
      const onDocClick = (e) => { if (!e.target.closest('#pcMenu') && !e.target.closest('[data-menu-btn]')) closeMenu(); };
      document.addEventListener('click', onDocClick);
      onLeave(() => document.removeEventListener('click', onDocClick));
      seek.addEventListener('input', () => {
        dragging = true;
        const dur = knownDuration();
        $('#pTime').textContent = fmtTime(Number(seek.value)) + ' / ' + (dur > 0 ? fmtTime(dur) : '--:--');
        seek.style.setProperty('--pct', (dur > 0 ? (Number(seek.value) / dur) * 100 : 0) + '%');
      });
      seek.addEventListener('change', () => {
        dragging = false;
        seekTo(Number(seek.value));
      });
      const onKey = (e) => {
        if (e.target && /INPUT|SELECT|TEXTAREA/.test(e.target.tagName)) return;
        if (e.code === 'Space') { e.preventDefault(); $('#pToggle').click(); }
        else if (e.code === 'ArrowRight') { e.preventDefault(); seekTo(Math.min(knownDuration() || Infinity, displayTime() + 10)); }
        else if (e.code === 'ArrowLeft') { e.preventDefault(); seekTo(Math.max(0, displayTime() - 10)); }
        else if (e.key === 'f' || e.key === 'F') { $('#pFull').click(); }
        else if (e.key === 'm' || e.key === 'M') { $('#pMute').click(); }
        else if (e.key === 'c' || e.key === 'C') { openSubtitleDrawer(); }
      };
      window.addEventListener('keydown', onKey);
      onLeave(() => window.removeEventListener('keydown', onKey));
      video.addEventListener('loadedmetadata', () => {
        try { video.playbackRate = rate; } catch (e) {}
        // 直连/转发时浏览器在此给出真实时长，固化下来，之后降级为流式 fMP4 也不会丢
        if (knownDuration() > 0) setDuration(knownDuration());
        if ((streamKind === 'direct' || streamKind === 'proxy') && pendingResume > 0) {
          try { video.currentTime = pendingResume; } catch (e) {}
          pendingResume = 0;
        }
        updateControls();
      });
      video.addEventListener('loadeddata', () => { clearWatchdog(); if (streamKind !== 'stream') setOverlay(''); updateControls(); });
      video.addEventListener('canplay', () => { clearWatchdog(); if (streamKind !== 'stream') setOverlay(''); updateControls(); });
      video.addEventListener('playing', () => { clearWatchdog(); setOverlay(''); try { video.playbackRate = rate; } catch (e) {} updateControls(); scheduleFrameUpdates(); });
      video.addEventListener('play', () => { updateControls(); scheduleFrameUpdates(); });
      video.addEventListener('pause', () => { cancelFrameUpdates(); saveProgress(false); updateControls(); });
      video.addEventListener('timeupdate', () => { scheduleFrameUpdates(); if (video.paused || !video.requestVideoFrameCallback && !window.requestAnimationFrame) updateControls(); });
      video.addEventListener('waiting', () => {
        if (video && !video.paused && video.readyState < 3) {
          const desc = streamKind === 'direct' ? (info.toneMap ? `正在从 115 CDN 缓冲 ${info.hdr || 'HDR'} 原画数据…` : '正在从 115 CDN 缓冲数据…')
            : streamKind === 'proxy' ? '服务器正在转发 115 数据流…'
            : streamMode === 'remux' ? (info.toneMap ? `正在无损转封装 ${info.hdr || 'HDR'} 原画并传输…` : '正在无损转封装并传输…')
            : info.toneMap ? `正在将 ${info.hdr || 'HDR'} 色调映射为 SDR BT.709 并传输…` : '服务器正在转换并传输数据流（转码兜底）…';
          setOverlay(overlayHTML('spin', '缓冲中…', desc));
        }
      });
      video.addEventListener('error', () => { clearSilentAudioCheck(); onVideoError(); });
      video.addEventListener('seeking', () => { if (streamKind === 'direct') armSilentAudioCheck(); });
      video.addEventListener('volumechange', () => {
        if (video && !video.muted && video.volume > 0 && streamKind === 'direct' && silentTimer === null) armSilentAudioCheck();
      });
      video.addEventListener('ended', () => {
        saveProgress(false);
        updateControls();
        if (!autoplay) return;
        if (info.nextId) {
          const next = (info.episodes || []).find((x) => x.id === info.nextId);
          let left = 5;
          const showNext = () => setOverlay(`<div class="spinner"></div>
            <div class="po-title">本集播放完毕 · 即将播放下一集</div>
            <div class="po-desc">${esc(next ? next.label + ' · ' + next.fileName : info.title)} · ${left} 秒后自动开始</div>
            <div style="display:flex;gap:10px;flex-wrap:wrap;justify-content:center">
              <button class="btn primary" id="nextNow">${ICON.play} 立即播放</button>
              <button class="btn" id="nextCancel" style="background:rgba(255,255,255,.12);color:#fff;border-color:rgba(255,255,255,.25)">取消</button>
            </div>`);
          showNext();
          clearInterval(autoNextTimer);
          autoNextTimer = setInterval(() => {
            left--;
            if (left <= 0) { clearInterval(autoNextTimer); go('play/' + info.nextId); }
            else showNext();
          }, 1000);
          const now = $('#nextNow'), cancel = $('#nextCancel');
          if (now) now.addEventListener('click', () => { clearInterval(autoNextTimer); go('play/' + info.nextId); });
          if (cancel) cancel.addEventListener('click', () => { clearInterval(autoNextTimer); setOverlay(''); });
        } else if (moviePlaylist && moviePlaylist.length > 1) {
          const idx = moviePlaylist.findIndex((x) => x.id === info.id);
          const next = idx >= 0 ? moviePlaylist[idx + 1] : null;
          if (next) {
            toast('即将播放下一部：' + next.title, 'info', 2400);
            autoNextTimer = setTimeout(() => go('play/' + next.id), 2200);
          }
        }
      });
      const pAside = $('#pPlaylist');
      if (pAside) {
        pAside.onclick = (e) => {
          const b = e.target.closest('[data-pl-id]');
          if (b && b.dataset.plId !== info.id) go('play/' + b.dataset.plId);
        };
      }
      renderPlaylist();
      requestAnimationFrame(syncPlaylistHeight);
      if (window.ResizeObserver) {
        const ro = new ResizeObserver(syncPlaylistHeight);
        const st = $('#pStage');
        if (st) ro.observe(st);
        onLeave(() => ro.disconnect());
      }
      window.addEventListener('resize', syncPlaylistHeight);
      onLeave(() => window.removeEventListener('resize', syncPlaylistHeight));
      if (playlistOpen && !(info.episodes && info.episodes.length > 1)) loadMoviePlaylist();
    }

    function openEpisodeDrawer() {
      const eps = info.episodes || [];
      if (!eps.length) return;
      const groups = new Map();
      eps.forEach((ep) => {
        const s = ep.season || 0;
        if (!groups.has(s)) groups.set(s, []);
        groups.get(s).push(ep);
      });
      document.body.style.overflow = 'hidden';
      $('#layers').innerHTML = `<div class="backdrop" data-close="1"></div>
        <aside class="drawer" role="dialog" aria-label="选集">
          <div class="drawer-head">
            <h3>选集 · ${esc(info.title)}</h3>
            <span class="badge accent">共 ${eps.length} 集</span>
            <button class="icon-btn" data-close="1" title="关闭">${ICON.x}</button>
          </div>
          <div class="drawer-body">
            ${Array.from(groups.entries()).map(([season, list]) => `<section>
              <div class="fb-title" style="font-size:12px;letter-spacing:1px;color:var(--muted);margin:0 0 10px">第 ${season} 季 · ${list.length} 集</div>
              <div class="ep-grid">${list.map((ep) => `<button class="ep-btn ${ep.id === info.id ? 'active' : ''}" data-ep="${esc(ep.id)}" title="${esc(ep.fileName)}">
                <span class="ep-no">${esc(ep.label)}</span>
                <span class="ep-name">${esc(ep.fileName.replace(/\.[^.]+$/, ''))}</span>
              </button>`).join('')}</div>
            </section>`).join('')}
          </div>
          <div class="drawer-foot"><button class="btn" data-close="1">关闭</button></div>
        </aside>`;
      $('#layers').onclick = (e) => {
        if (e.target.closest('[data-close]')) { closeLayers(); return; }
        const b = e.target.closest('[data-ep]');
        if (b) { closeLayers(); if (b.dataset.ep !== info.id) go('play/' + b.dataset.ep); }
      };
    }

    // Seek to an absolute position in seconds. Direct / proxy use native HTTP
    // Range seeking (instant); streamed fMP4 restarts ffmpeg at -ss.
    function seekTo(sec) {
      if (!video || !info) return;
      if (knownDuration() <= 0) pollInfoDuration(0);
      const target = Math.max(0, Math.min(Number(sec) || 0, knownDuration() || Infinity));
      closeMenu();
      if (streamKind === 'direct' || streamKind === 'proxy') {
        try { video.currentTime = target; video.play().catch(() => {}); return; } catch (e) {}
      }
      if (Math.abs(target - displayTime()) < 2 && video.src) {
        video.play().catch(() => {});
        return;
      }
      setOverlay(overlayHTML('spin', '正在定位到 ' + fmtTime(target),
        streamMode === 'remux' ? '从该时间点无损转封装并起播…' : '从该时间点重新定位片源并起播…'));
      startStreamWithMode(streamMode || 'remux', target);
    }

    function external302URL(fresh) {
      if (!info) return '';
      try {
        const u = new URL(info.externalDirectUrl || info.directUrl, location.origin);
        if (fresh) u.searchParams.set('fresh', '1');
        return u.href;
      } catch (e) { return info.externalDirectUrl || (location.origin + info.directUrl); }
    }
    function openExternal302() {
      const u = external302URL(false);
      if (!u) return;
      if (/Android/i.test(navigator.userAgent) || window.MSApp) {
        const scheme = u.indexOf('https:') === 0 ? 'https' : 'http';
        const rest = u.replace(/^[a-z]+:\/\//i, '');
        try { window.location.href = 'intent://' + rest + '#Intent;scheme=' + scheme + ';type=video/*;end'; return; } catch (e) {}
      }
      try { window.open(u, '_blank', 'noopener'); } catch (e) { window.location.href = u; }
    }

    let directCheckSeq = 0;
    async function tryDirect(at, fresh) {
      if (info && info.canDirect === false) {
        toast('当前账号未开通 302 直连播放权限，请联系管理员在「账号管理」中开启', 'err', 4200);
        return;
      }
      const seq = ++directCheckSeq;
      manualServer = false;
      streamKind = 'direct';
      streamMode = '';
      seekBase = 0;
      if (subCtl) subCtl.syncBase();
      pendingResume = at;
      setStrategy('115 CDN 302 直连', 'ok', '302 跳转 115 CDN 原画：视频流直接发给浏览器，不经过服务器上传带宽');
      setOverlay(overlayHTML('spin', '正在验证 115 直连…', '正在通过服务端检查 115 登录状态并获取直链'));
      // Preflight with ?check=1: <video> hides HTTP status codes, so an expired
      // 115 cookie would otherwise surface as a misleading "codec unsupported".
      let checkErr = '', authErr = false;
      try {
        const res = await fetch(info.directUrl + '?check=1&k=' + Date.now() + (fresh ? '&fresh=1' : ''), { credentials: 'same-origin', cache: 'no-store' });
        let data = {};
        try { data = await res.json(); } catch (e) {}
        if (!res.ok) {
          authErr = data.code === 'pan115_login_required' || res.status === 401;
          checkErr = data.error || ('获取 115 直链失败（HTTP ' + res.status + '）');
        }
      } catch (e) {
        checkErr = '无法连接服务获取 115 直链：' + (e.message || e);
      }
      if (left || seq !== directCheckSeq) return;
      if (authErr) { showPan115LoginExpired(); return; }
      if (checkErr) { showDirectCheckError(checkErr, at); return; }
      setOverlay(overlayHTML('spin', '正在 302 跳转 115 直链…', '视频流由 115 CDN 直发本机，不经 NAS 中转'));
      armWatchdog(15000, () => onVideoError('timeout'));
      try { video.referrerPolicy = 'no-referrer'; } catch (e) {}
      video.src = info.directUrl + '?k=' + Date.now() + (fresh ? '&fresh=1' : '');
      video.load();
      try { video.playbackRate = rate; } catch (e) {}
      video.play().catch(() => {});
      updateControls();
      armSilentAudioCheck();
    }

    function showPan115LoginExpired() {
      clearWatchdog(); clearSilentAudioCheck();
      if (S.boot && S.boot.pan115) S.boot.pan115.authExpired = true;
      const sf = $('#sideFoot'); if (sf) sf.innerHTML = sidebarFootHTML();
      setStrategy('115 登录已失效', 'err', '服务端保存的 115 Cookie 已过期，无法获取 302 播放直链');
      const u = authUser() || {};
      const isAdmin = !!(u.isAdmin || u.role === 'admin');
      setOverlay(overlayHTML('err', '115 网盘登录已失效',
        '服务端保存的 115 Cookie 已过期（115 返回「请重新登录」），影视库所有影片都无法获取 302 直连地址。'
        + (isAdmin ? '请重新扫码登录或粘贴新的 Cookie，保存后立即恢复播放与转存。' : '请联系管理员在「系统设置 → 115 网盘」重新扫码登录后再试。'),
        `<div style="display:flex;gap:10px;flex-wrap:wrap;justify-content:center">
          ${isAdmin ? '<button class="btn primary" id="errGoPan115">去重新登录</button>' : ''}
          <button class="btn" id="errAuthRetry">重试</button>
        </div>`));
      const goBtn = $('#errGoPan115');
      if (goBtn) goBtn.addEventListener('click', () => go('settings?tab=pan115'));
      const retry = $('#errAuthRetry');
      if (retry) retry.addEventListener('click', () => startPlayback(pendingResume || 0));
    }

    function showDirectCheckError(msg, at) {
      clearWatchdog(); clearSilentAudioCheck();
      setStrategy('获取 115 直链失败', 'warn', '未开始播放，服务器未代传视频流');
      const relayOK = !!(info && info.canRelay);
      setOverlay(overlayHTML('err', '无法获取 115 直连地址', msg + ' 未开始播放，服务器未代传视频流。',
        `<div style="display:flex;gap:10px;flex-wrap:wrap;justify-content:center">
          <button class="btn primary" id="errRetryCheck">重试</button>
          ${relayOK ? '<button class="btn" id="errRemuxCheck">服务器转封装（耗 NAS 上行）</button>' : ''}
        </div>`));
      const r = $('#errRetryCheck'); if (r) r.addEventListener('click', () => startPlayback(at || 0));
      const m = $('#errRemuxCheck'); if (m) m.addEventListener('click', () => startStreamWithMode(colorFix && info.toneMap ? 'transcode' : 'remux', at || 0));
    }

    function tryProxy(at) {
      if (info && !info.canRelay) { toast('当前账号未开通 NAS 纯转发权限，无法使用服务器转发', 'err'); return; }
      clearSilentAudioCheck();
      streamKind = 'proxy';
      streamMode = '';
      seekBase = 0;
      if (subCtl) subCtl.syncBase();
      pendingResume = at;
      setStrategy('服务器转发', 'blue', '直链受浏览器或 CDN 限制时，由服务器携带 115 凭证转发原始数据流');
      setOverlay(overlayHTML('spin', '正在切换服务器转发…', '不转码，仅转发原始数据'));
      armWatchdog(10000, () => onVideoError('timeout'));
      video.src = info.proxyUrl + '?k=' + Date.now();
      video.load();
      try { video.playbackRate = rate; } catch (e) {}
      video.play().catch(() => {});
      updateControls();
    }

    function startStreamWithMode(mode, startAt) {
      if (info && !info.canRelay) { toast('当前账号未开通 NAS 纯转发权限，无法使用服务器转封装 / 转码，仅支持 302 直连', 'err', 4200); return; }
      manualServer = true;
      const at = Math.max(0, Math.floor(startAt || 0));
      clearWatchdog();
      streamMode = mode;
      streamKind = 'stream';
      seekBase = at;
      if (subCtl) subCtl.syncBase();
      pendingResume = 0;
      const tone = !!info.toneMap;
      const encName = encOverride === 'software' ? 'x264 软件编码' : (info.encoderLabel || info.encoder);
      const isRemux = mode === 'remux';
      setStrategy(isRemux
        ? (tone ? `${info.hdr || 'HDR'} 原画直通` : '无损转封装')
        : (tone ? `${info.hdr || 'HDR'} 色调映射` : (encOverride === 'software' ? '软件转码兜底' : '硬件转码兜底')),
        isRemux ? 'ok' : 'warn',
        isRemux ? (tone ? `${info.hdr || 'HDR'} 原画直通：仅无损转封装为 fMP4，不重新编码，秒开可拖进度` : '仅转换容器封装，不重新编码，画质无损、起播快')
          : tone ? `${info.hdr || 'HDR'} 片源经 GPU（libplacebo）色调映射转为 SDR BT.709；由 ${encName} 编码`
            : `浏览器无法直接解码，由 ${encName} 转码兜底`);
      clearSilentAudioCheck();
      const qs = new URLSearchParams({ t: String(at), q: quality, mode });
      if (encOverride) qs.set('enc', encOverride);
      qs.set('aidx', String(audioIndex));
      setOverlay(overlayHTML('spin', ((isRemux ? (tone ? '原画直通 · 无损转封装…' : '正在无损转封装…') : (tone ? 'HDR 色调映射处理中…' : '转码兜底起播中…')) + (at ? ' · ' + fmtTime(at) : '')),
        isRemux ? (tone ? '仅换封装不重新编码，秒开可拖进度' : '仅转换封装格式，秒开无损')
          : (tone ? `将 ${info.hdr || 'HDR'} 转换为标准 BT.709 SDR 色彩` : `由 ${encName} 加速`)));
      video.src = info.streamUrl + '?' + qs.toString() + '&k=' + Date.now();
      video.load();
      try { video.playbackRate = rate; } catch (e) {}
      video.play().catch(() => {});
      updateControls();
    }

    function startPlayback(startAt) {
      if (!video) return;
      const at = Math.max(0, Math.floor(startAt || 0));
      // 非 ISO 一律先试 302 原画直连，不再因 MKV / TrueHD 等预判直接转封装。
      // 只有用户开启「转码正色」或主动点软件编码兜底才直接跳过 302。
      const forceColor = colorFix && !!info.toneMap;
      manualServer = false;
      directRetried = false;
      if (forceColor) { startStreamWithMode('transcode', at); return; }
      // 个人默认播放方式为 NAS 纯转发且账号有权限时，跳过 302 直接走服务器转发。
      if (info.canRelay && info.playMode === 'relay' && !info.iso && !encOverride) { tryProxy(at); return; }
      if (!info.iso && !encOverride) {
        if (needsAudioTranscodeNow(info.probe)) {
          const ac = String((info.probe.audios[0] && info.probe.audios[0].codecName) || '特殊编码').toUpperCase();
          toast(`默认音轨 ${ac} 当前浏览器不支持解码，已切换无损转封装并转 AAC 音轨（视频原画不压缩）`, 'info', 3400);
          startStreamWithMode(audioServerMode(), at);
          return;
        }
        tryDirect(at, false);
        return;
      }
      startStreamWithMode(info.mode === 'direct' || !info.mode ? 'remux' : info.mode, at);
    }

    function onVideoError(reason) {
      clearWatchdog();
      clearSilentAudioCheck();
      if (!video || !info) return;
      const code = video.error ? video.error.code : 0;
      if (info.toneMap && streamKind === 'stream') {
        if (streamMode !== 'transcode') {
          toast('浏览器无法解码原画，自动切换 GPU 色调映射转码', 'info', 3000);
          startStreamWithMode('transcode', seekBase);
          return;
        }
        if (!encOverride && info.encoder !== 'software') {
          toast('HDR 色调映射硬件编码不可用，切换软件编码重试', 'info', 3200);
          encOverride = 'software';
          startStreamWithMode('transcode', seekBase);
          return;
        }
      }
      if (streamKind === 'direct') {
        const fallbackAt = pendingResume || video.currentTime || seekBase;
        // Chromium 对 403/直链异常有时报 code 4 而非 code 2：首次失败一律换新签名重试一次。
        if (!directRetried) {
          directRetried = true;
          toast('302 直链首次连接未成功，正在刷新签名重试（不经服务器中转）', 'info', 2600);
          tryDirect(fallbackAt, true);
          return;
        }
        if (info.autoFallback) {
          toast('302 直连失败，按设置回退服务器转封装 / 转码（将占用 NAS 上行）', 'info', 3000);
          startStreamWithMode(colorFix && info.toneMap ? 'transcode' : 'remux', fallbackAt);
          return;
        }
        const why = code === 4
          ? '115 302 直链已返回，但当前浏览器原生不支持该封装/编码（例如 MKV 容器或特殊音轨）。'
          : (reason === 'timeout' ? '连接 115 直链超时。' : '115 302 直链请求失败或被 CDN 拒绝。');
        setStrategy('302 未建立（未走服务器中转）', 'warn', '已停止自动回退，服务器不会代传视频流');
        const relayOK = !!info.canRelay;
        const hasExt = !!info.externalDirectUrl;
        const potBtn = relayOK && hasExt && /Windows/i.test(navigator.userAgent)
          ? `<a class="btn" href="potplayer://${esc(external302URL(false))}" style="text-decoration:none">PotPlayer 302 打开</a>` : '';
        setOverlay(overlayHTML('err', '302 直连未建立 · 已保护 NAS 上行带宽',
          esc(why) + (relayOK
            ? '<br>服务器没有接管视频流。推荐用外部播放器直接 302 播 115 原画；若坚持网页内看，可手动选服务器转封装。'
            : '<br>当前账号未开通 NAS 纯转发权限，服务器不会代传视频流；如需使用服务器转封装 / 转码请联系管理员开启权限。'),
          `<div style="display:flex;gap:10px;flex-wrap:wrap;justify-content:center">
            <button class="btn primary" id="errRetry">${ICON.refresh} 重试 302 直连</button>
            ${hasExt ? `<button class="btn" id="errExternal">外部播放器 302</button>${potBtn}<button class="btn" id="errCopy">复制 302 地址</button>` : ''}
            ${relayOK ? `<button class="btn" id="errRemux" style="background:rgba(255,255,255,.12);color:#fff;border-color:rgba(255,255,255,.25)">服务器转封装（耗 NAS 上行）</button>` : ''}
          </div>`));
        const bind = (id, fn) => { const el = $(id); if (el) el.addEventListener('click', fn); };
        bind('#errRetry', () => { encOverride = ''; startPlayback(fallbackAt); });
        bind('#errExternal', openExternal302);
        bind('#errCopy', () => copyText(external302URL(false), '已复制 302 播放地址（带访问密钥）'));
        bind('#errRemux', () => startStreamWithMode(colorFix && info.toneMap ? 'transcode' : 'remux', fallbackAt));
        return;
      }
      if (streamKind === 'proxy') {
        toast('服务器转发仍不可用，切换为无损转封装', 'info', 2600);
        startStreamWithMode(colorFix && info.toneMap ? 'transcode' : 'remux', pendingResume || video.currentTime || seekBase);
        return;
      }
      if (streamKind === 'stream' && streamMode === 'remux') {
        toast('浏览器仍不支持该编码，自动启用转码兜底', 'info', 3200);
        startStreamWithMode('transcode', seekBase);
        return;
      }
      if (streamKind === 'stream' && streamMode === 'transcode' && !encOverride && info.encoder !== 'software') {
        toast('硬件转码不可用，切换软件编码重试', 'info', 3200);
        encOverride = 'software';
        startStreamWithMode('transcode', seekBase);
        return;
      }
      const msg = encOverride === 'software'
        ? '转码失败：请确认 ffmpeg 已安装并支持 libx264，或查看服务端日志。'
        : '播放失败：可能是硬件编码器不可用、115 直链过期或 ffmpeg 未安装。';
      setOverlay(overlayHTML('err', '无法播放', msg + ' 文件：' + info.fileName,
        `<div style="display:flex;gap:10px;flex-wrap:wrap;justify-content:center">
          <button class="btn primary" id="errRetry">${ICON.refresh} 重试直连</button>
          <button class="btn" id="errSoftware" style="background:rgba(255,255,255,.12);color:#fff;border-color:rgba(255,255,255,.25)">用软件编码重试</button>
        </div>`));
      const r1 = $('#errRetry'), r2 = $('#errSoftware');
      if (r1) r1.addEventListener('click', () => { encOverride = ''; startPlayback(seekBase); });
      if (r2) r2.addEventListener('click', () => { encOverride = 'software'; startStreamWithMode('transcode', seekBase); });
    }

    function cancelIsoCache() {
      try {
        fetch(`/api/play/${encodeURIComponent(id)}/iso/cancel`, {
          method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}', keepalive: true,
        }).catch(() => {});
      } catch (e) {}
    }

    function showIsoCaching(st) {
      const pct = st.total > 0 ? Math.min(100, Math.round((st.downloaded / st.total) * 100)) : 0;
      setOverlay(`<div class="spinner"></div>
        <div class="po-title">正在准备 ISO 光盘镜像</div>
        <div class="po-desc">该 ISO 无法按需直通读取，已回退为缓存到服务器本地后播放（离开播放页会自动停止并清理）。已缓存 ${fmtSize(st.downloaded)}${st.total > 0 ? ' / ' + fmtSize(st.total) : ''}</div>
        <div class="progress"><i style="width:${pct}%"></i></div>
        <div class="po-desc" style="font-size:12px">${st.error ? esc(st.error) : pct + '%'}</div>`);
    }

    function beginIsoFlow() {
      // 正常 ISO 由服务器直接按需读取镜像内主视频流（isoDirect=true），无需缓存等待；
      // 仅当无法解析光盘结构时（isoDirect=false）才回退到整盘缓存流程。
      if (info.iso && info.isoDirect !== true) {
        showIsoCaching(info.isoState || {});
        // Kick off server-side caching by touching the stream endpoint (returns 202).
        fetch(info.streamUrl + '?t=0').catch(() => {});
        const t = setInterval(async () => {
          try {
            const j = await api(`/api/play/${encodeURIComponent(id)}/info`);
            if (j.isoDirect === true || (j.isoState && j.isoState.cached)) {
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
      if (info.position > 20 && (!knownDuration() || info.position < knownDuration() - 30)) {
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
  function openDialog(html) {
    const wrap = document.createElement('div');
    wrap.className = 'ms-modal';
    wrap.innerHTML = `<div class="ms-modal-card"><button class="ms-modal-x" data-close title="关闭">×</button>${html}</div>`;
    const close = () => { try { wrap.remove(); } catch (e) {} };
    wrap.addEventListener('click', (e) => { if (e.target === wrap || e.target.closest('[data-close]')) close(); });
    document.body.appendChild(wrap);
    return { el: wrap, close };
  }

  // 求片 / 追更订阅 dialog shared by the library page.
  async function openRequestDialog() {
    const dlg = openDialog(`<h3 class="ms-modal-title">求片 / 追更订阅</h3>
      <div class="field"><label>片名</label><input class="input" id="reqTitle" placeholder="输入电影或剧集名称" autocomplete="off"></div>
      <div class="form-grid">
        <div class="field"><label>类型</label><select class="select" id="reqType"><option value="movie">电影</option><option value="tv">电视剧</option></select></div>
        <div class="field"><label>年份（可选）</label><input class="input" id="reqYear" type="number" min="1900" max="2100" placeholder="2026"></div>
      </div>
      <div class="form-actions">
        <button class="btn primary" id="reqSubmit">${ICON.search} 提交求片</button>
        <button class="btn" id="reqSub">${ICON.download} 追更订阅</button>
        <span id="reqMsg" class="hint" style="flex-basis:100%"></span>
      </div>
      <hr class="hr">
      <div class="fb-title" style="font-size:11.5px;letter-spacing:1px;color:var(--muted);margin-bottom:8px">我的求片与订阅</div>
      <div id="reqPatrol" class="hint" style="margin-bottom:8px;display:flex;align-items:center;gap:8px;flex-wrap:wrap"></div>
      <div id="reqList" class="hint" style="max-height:260px;overflow:auto">加载中…</div>`);
    const q = (sel) => dlg.el.querySelector(sel);
    const say = (t) => { const el = q('#reqMsg'); if (el) el.textContent = t || ''; };
    const formBody = () => ({
      title: q('#reqTitle').value.trim(),
      mediaType: q('#reqType').value,
      year: Number(q('#reqYear').value) || 0,
    });
    const badgeOf = (st) => st === 'done' ? '<span class="badge ok">完成</span>' : st === 'failed' ? '<span class="badge err">失败</span>' : st === 'active' ? '<span class="badge accent">追更中</span>' : st === 'running' ? '<span class="badge accent">处理中</span>' : '<span class="badge">排队中</span>';
    const nextTxt = (x) => {
      if (x.status !== 'active' || !x.nextCheckAt) return '';
      const t = new Date(x.nextCheckAt).getTime();
      if (isNaN(t)) return '';
      const diff = t - Date.now();
      if (diff <= 0) return '待巡检';
      const m = Math.round(diff / 60000);
      return m >= 60 ? `${Math.round(m / 60)} 小时后` : `${Math.max(1, m)} 分钟后`;
    };
    const loadList = async () => {
      const box = q('#reqList');
      const patrol = q('#reqPatrol');
      try {
        const [rq, sb] = await Promise.all([api('/api/requests').catch(() => ({ requests: [] })), api('/api/subscriptions').catch(() => ({ subscriptions: [] }))]);
        const rows = [];
        (rq.requests || []).slice(0, 20).forEach((r) => rows.push(`<div class="kv-line" style="gap:8px;flex-wrap:wrap;padding:6px 0;border-bottom:1px solid var(--border)">
          <span class="badge">求片</span>${badgeOf(r.status)}<b>${esc(r.title)}</b><span class="hint">${r.mediaType === 'tv' ? '剧集' : '电影'}</span>
          <span class="hint" style="flex:1">${esc(r.message || '')}</span>
          <button class="btn sm" data-req-del="${r.id}" title="删除记录">×</button></div>`));
        (sb.subscriptions || []).slice(0, 20).forEach((x) => rows.push(`<div class="kv-line" style="gap:8px;flex-wrap:wrap;padding:6px 0;border-bottom:1px solid var(--border)">
          <span class="badge accent">订阅</span>${badgeOf(x.status)}<b>${esc(x.title)}</b><span class="hint">${x.mediaType === 'tv' ? '剧集' : '电影'}</span>
          ${nextTxt(x) ? `<span class="badge" title="按巡检频率自动检查更新">${esc(nextTxt(x))}巡检</span>` : ''}
          <span class="hint" style="flex:1">${esc(x.message || '')}</span>
          ${x.status === 'active' ? `<button class="btn sm" data-sub-check="${x.id}" title="立即巡检该订阅">立即巡检</button>` : ''}
          <button class="btn sm" data-sub-del="${x.id}" title="取消订阅">×</button></div>`));
        box.innerHTML = rows.length ? rows.join('') : '还没有求片或订阅。输入片名后点「提交求片」由服务端自动检索转存，或点「追更订阅」持续关注后续更新。';
        if (patrol) {
          const mins = Number(sb.intervalMinutes) || 360;
          const opts = [[15, '15 分钟'], [60, '1 小时'], [180, '3 小时'], [360, '6 小时'], [720, '12 小时'], [1440, '24 小时']];
          patrol.innerHTML = `<span>订阅巡检频率</span><select class="select" id="subInterval" style="display:inline-block;width:auto;padding:2px 8px;font-size:12px">${opts.map(([v, l]) => `<option value="${v}" ${mins === v ? 'selected' : ''}>${l}</option>`).join('')}</select>
            ${sb.isAdmin ? '<button class="btn sm" data-sub-check="0">立即巡检全部</button>' : ''}
            <span class="hint" style="margin:0">巡检会重新检索未完结的订阅，有更新自动转存入库</span>`;
          const iv = q('#subInterval');
          if (iv) iv.addEventListener('change', async () => {
            try {
              await api('/api/settings/subscription', { method: 'POST', body: { intervalMinutes: Number(iv.value) } });
              toast('巡检频率已保存', 'ok', 2000);
              await loadList();
            } catch (err) { toast(err.message, 'err'); }
          });
        }
      } catch (e) { box.innerHTML = esc(e.message); }
    };
    const submit = async (kind) => {
      const body = formBody();
      if (!body.title) { say('请先输入片名'); q('#reqTitle').focus(); return; }
      try {
        if (kind === 'sub') {
          await api('/api/subscriptions', { method: 'POST', body });
          toast(`已创建订阅：《${body.title}》，将按巡检频率自动检查更新`, 'ok', 3600);
        } else {
          await api('/api/requests', { method: 'POST', body });
          toast(`已提交求片：《${body.title}》，服务端正在检索`, 'ok', 3200);
        }
        q('#reqTitle').value = '';
        say('');
        await loadList();
      } catch (e) { say(e.message); }
    };
    q('#reqSubmit').addEventListener('click', () => submit('req'));
    q('#reqSub').addEventListener('click', () => submit('sub'));
    q('#reqList').addEventListener('click', async (e) => {
      const rq = e.target.closest('[data-req-del]');
      const sb = e.target.closest('[data-sub-del]');
      try {
        if (rq) await api('/api/requests/' + encodeURIComponent(rq.getAttribute('data-req-del')), { method: 'DELETE' });
        else if (sb) await api('/api/subscriptions/' + encodeURIComponent(sb.getAttribute('data-sub-del')), { method: 'DELETE' });
        else return;
        await loadList();
      } catch (err) { toast(err.message, 'err'); }
    });
    dlg.el.addEventListener('click', async (e) => {
      const chk = e.target.closest('[data-sub-check]');
      if (!chk) return;
      const id = Number(chk.getAttribute('data-sub-check')) || 0;
      chk.disabled = true;
      try {
        const r = await api('/api/subscriptions/check', { method: 'POST', body: { id } });
        toast(r.message || '已开始巡检', 'ok', 2400);
        setTimeout(loadList, 3000);
      } catch (err) { toast(err.message, 'err'); }
      chk.disabled = false;
    });
    await loadList();
  }

  const DEFAULT_LIB = () => ({
    type: 'all', cat: '', year: '', genre: '', region: '', rating: '', fav: '', sort: 'added', q: '', page: 1, pageSize: 24,
    total: 0, totalPages: 1, counts: { all: 0, movie: 0, tv: 0 },
    items: [], selected: new Set(), deletePan: true, strmDir: '', loading: false,
  });

  const LIB_CATS = [
    ['', '全部'], ['hot', '热门'], ['new', '最新'], ['top', '高分'], ['niche', '冷门佳片'],
    ['chinese', '华语'], ['western', '欧美'], ['korean', '韩国'], ['japanese', '日本'], ['anime', '动画'],
    ['comedy', '喜剧'], ['action', '动作'], ['romance', '爱情'], ['scifi', '科幻'], ['mystery', '悬疑'],
    ['crime', '犯罪'], ['horror', '恐怖'], ['drama', '剧情'], ['documentary', '纪录片'], ['short', '短片'],
  ];
  const LIB_GENRES = [
    ['', '全部类型'], ['action', '动作'], ['adventure', '冒险'], ['animation', '动画'], ['comedy', '喜剧'],
    ['crime', '犯罪'], ['documentary', '纪录片'], ['drama', '剧情'], ['family', '家庭'], ['fantasy', '奇幻'],
    ['history', '历史'], ['horror', '恐怖'], ['music', '音乐'], ['mystery', '悬疑'], ['romance', '爱情'],
    ['scifi', '科幻'], ['thriller', '惊悚'], ['war', '战争'], ['western', '西部'], ['short', '短片'],
  ];
  const LIB_REGIONS = [['', '全部地区'], ['chinese', '华语'], ['western', '欧美'], ['korean', '韩国'], ['japanese', '日本'], ['other', '其他']];
  const LIB_RATINGS = [['', '不限评分'], ['9', '9 分以上'], ['8', '8 分以上'], ['7', '7 分以上'], ['6', '6 分以上']];
  const LIB_SORTS = [['added', '最近添加'], ['added_asc', '最早添加'], ['popularity', '热度排序'], ['rating', '评分排序'], ['year', '最新上映'], ['title', '按片名'], ['size', '按大小'], ['played', '最近观看']];

  function libYearOptions() {
    const cur = new Date().getFullYear();
    const out = [['', '全部年度']];
    for (let y = cur; y >= cur - 10; y--) out.push([String(y), y + ' 年']);
    out.push(['2010s', '2010 - 2019']);
    out.push(['2000s', '2000 - 2009']);
    out.push(['older', '2009 年以前']);
    return out;
  }

  function pageButtons(cur, total) {
    const pages = [];
    const add = (p) => { if (p >= 1 && p <= total && !pages.includes(p)) pages.push(p); };
    add(1);
    for (let p = cur - 2; p <= cur + 2; p++) add(p);
    add(total);
    pages.sort((a, b) => a - b);
    let out = '', last = 0;
    for (const p of pages) {
      if (last && p - last > 1) out += `<span class="pg-gap">…</span>`;
      out += `<button class="pg-btn ${p === cur ? 'active' : ''}" data-page="${p}">${p}</button>`;
      last = p;
    }
    return out;
  }

  /* ============================================================
     观看记录 + 统计
     ============================================================ */
  async function viewHistory(view, r) {
    const fmtDur = (sec) => {
      sec = Math.max(0, Math.round(sec || 0));
      const h = Math.floor(sec / 3600), m = Math.floor((sec % 3600) / 60);
      if (h > 0) return `${h} 小时 ${m} 分`;
      if (m > 0) return `${m} 分钟`;
      return `${sec} 秒`;
    };
    const fmtWhen = (v) => {
      if (!v) return '';
      const d = new Date(v);
      if (isNaN(d.getTime())) return '';
      const now = new Date();
      const sameDay = d.toDateString() === now.toDateString();
      const pad = (n) => String(n).padStart(2, '0');
      return sameDay ? `今天 ${pad(d.getHours())}:${pad(d.getMinutes())}` : `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
    };
    view.innerHTML = `<div class="fade-in" id="histRoot">
      <div class="lib-head">
        <h2>观看记录</h2>
        <span class="badge accent" id="histCount">加载中…</span>
        <span style="flex:1"></span>
        <button class="btn sm danger" id="histClear">${ICON.trash} 清空记录</button>
      </div>
      <div id="histBody"><div class="skeleton" style="height:220px;border-radius:16px;margin-bottom:18px"></div>${skeletonCards(6)}</div>
    </div>`;
    let histItems = [];
    let offset = 0;
    const PAGE = 40;

    async function load(append = false) {
      const body = $('#histBody');
      try {
        const [st, hi] = await Promise.all([
          api('/api/stats'),
          api(`/api/history?limit=${PAGE}&offset=${offset}`),
        ]);
        const items = hi.items || [];
        histItems = append ? histItems.concat(items) : items;
        const total = hi.total || 0;
        const cards = [
          ['累计观看', fmtDur(st.totalSeconds || 0), ICON.clock],
          ['观看次数', `${st.totalPlays || 0} 次`, ICON.play],
          ['看过影片', `${st.itemCount || 0} 部（电影 ${st.movieCount || 0} · 剧集 ${st.tvCount || 0}）`, ICON.film],
          ['近 7 天', fmtDur(st.weekSeconds || 0), ICON.chart],
        ];
        const days = st.days || [];
        const maxDay = Math.max(1, ...days.map((d) => d.seconds || 0));
        const bars = days.map((d) => {
          const h = Math.max(2, Math.round(((d.seconds || 0) / maxDay) * 86));
          const dt = d.day ? d.day.slice(5) : '';
          return `<div class="hist-bar" title="${esc(d.day)} · ${esc(fmtDur(d.seconds))}"><i style="height:${h}%"></i><span>${esc(dt)}</span></div>`;
        }).join('');
        const top = (st.top || []).filter((t) => t.seconds > 0).slice(0, 8);
        const topHTML = top.length ? top.map((t, i) => `<div class="hist-top-row">
            <span class="hist-rank">${i + 1}</span>
            ${t.poster ? `<img class="hist-mini" src="${esc(imgProxy(t.poster))}" loading="lazy" alt="">` : `<span class="hist-mini ph">${ICON.film}</span>`}
            <span class="hist-top-title" title="${esc(t.title)}">${esc(t.title || '未知影片')}</span>
            <span class="hint">${esc(fmtDur(t.seconds))} · ${t.plays || 0} 次</span>
          </div>`).join('') : '<div class="hint">还没有观看数据，看过的内容会按实际播放时长统计在这里。</div>';
        const rows = histItems.map((it) => `<div class="hist-row" data-lib="${esc(it.libId)}">
            ${it.poster ? `<img class="hist-thumb" src="${esc(imgProxy(it.poster))}" loading="lazy" alt="">` : `<span class="hist-thumb ph">${ICON.film}</span>`}
            <div class="hist-info">
              <div class="hist-title" title="${esc(it.title)}">${esc(it.title || '未知影片')}</div>
              <div class="hist-sub">${esc(fmtWhen(it.at))} · 累计观看 ${esc(fmtDur(it.seconds))} · ${it.plays || 1} 次${it.mediaType === 'tv' ? ' · 剧集' : ''}</div>
            </div>
            <div class="hist-actions">
              ${canPlay() ? `<button class="btn sm primary" data-hist-play="${esc(it.libId)}">${ICON.play} 继续播放</button>` : ''}
              <button class="btn sm" data-hist-del="${esc(it.libId)}" title="从观看记录移除">移除</button>
            </div>
          </div>`).join('');
        body.innerHTML = `
          <div class="hist-stats">${cards.map(([k, v, ico]) => `<div class="hist-stat"><div class="hs-ico">${ico}</div><div><div class="hs-val">${esc(v)}</div><div class="hs-key">${esc(k)}</div></div></div>`).join('')}</div>
          <div class="hist-panels">
            <section class="hist-panel">
              <h3 class="section-title">近 30 天观看时长</h3>
              <div class="hist-bars">${bars}</div>
            </section>
            <section class="hist-panel">
              <h3 class="section-title">最常观看</h3>
              <div class="hist-top">${topHTML}</div>
            </section>
          </div>
          <section>
            <h3 class="section-title">观看明细 <span class="hint" style="font-weight:400">共 ${total} 部</span></h3>
            <div class="hist-list">${rows || `<div class="hint" style="padding:24px 0">暂无观看记录。开始播放影片后，这里会记录实际观看时长与续播进度。</div>`}</div>
            ${histItems.length < total ? `<div style="text-align:center;margin-top:14px"><button class="btn sm" id="histMore">加载更多</button></div>` : ''}
          </section>`;
        $('#histCount').textContent = `${total} 部`;
        const more = $('#histMore');
        if (more) more.addEventListener('click', () => { offset += PAGE; more.disabled = true; more.textContent = '加载中…'; load(true); });
      } catch (e) {
        body.innerHTML = emptyState(ICON.alert, '加载观看记录失败', e.message);
      }
    }

    $('#histClear').addEventListener('click', async () => {
      if (!confirm('确定清空全部观看记录与统计吗？续播进度不受影响。')) return;
      try { await api('/api/history', { method: 'DELETE' }); offset = 0; toast('观看记录已清空', 'ok', 2000); await load(); }
      catch (e) { toast(e.message, 'err'); }
    });
    $('#histBody').addEventListener('click', async (e) => {
      const play = e.target.closest('[data-hist-play]');
      if (play) { go('play/' + encodeURIComponent(play.getAttribute('data-hist-play'))); return; }
      const del = e.target.closest('[data-hist-del]');
      if (!del) return;
      try {
        await api('/api/history/' + encodeURIComponent(del.getAttribute('data-hist-del')), { method: 'DELETE' });
        offset = 0;
        await load();
      } catch (err) { toast(err.message, 'err'); }
    });
    await load();
  }

  async function viewLibrary(view) {
    if (!S.lib) S.lib = DEFAULT_LIB();
    const L = S.lib;
    let searchTimer = null, metaTimer = null, metaRetries = 0;

    view.innerHTML = `<div class="fade-in" id="libRoot">
      <div class="lib-head">
        <h2>影视库</h2>
        <span class="badge accent" id="libTotal"></span>
        <span class="kv-line" style="margin:0">STRM 目录 <code id="libStrmDir"></code></span>
        <span style="flex:1"></span>
        ${isAdmin() ? `<button class="btn sm" id="libMergeVersions" title="合并存量电影多版本的元数据（播放页可选择版本）">合并多版本</button>` : ''}
        <button class="btn sm" id="libRequestBtn" title="提交求片，或为电影 / 剧集创建追更订阅">${ICON.search} 求片 / 订阅</button>
        <button class="btn sm" id="libRefresh">${ICON.refresh} 刷新</button>
      </div>
      <div class="lib-layout">
        <aside class="filter-panel lib-filter" id="libFilter"></aside>
        <section class="lib-main">
          <div class="lib-toolbar">
            <div class="seg" id="libTypes"></div>
            <div class="lib-search">${ICON.search}<input id="libSearch" type="search" placeholder="搜索片名或文件名" autocomplete="off" value="${esc(L.q)}"></div>
            <span class="spacer" style="flex:1"></span>
            ${isAdmin() ? `<label class="lib-check-all"><input type="checkbox" id="libSelectAll"> 当页全选</label>
            <label class="lib-check-all" title="删除时同时把视频及其所在影片文件夹移入 115 网盘回收站"><input type="checkbox" id="libDeletePan" ${L.deletePan ? 'checked' : ''}> 联动删除网盘</label>
            <span class="lib-sel-count" id="libSelCount"></span>
            <button class="btn sm danger" id="libDeleteSel" disabled>${ICON.trash} 删除所选</button>` : ''}
          </div>
          <div id="libGridHost"></div>
          <div class="lib-pager" id="libPager"></div>
        </section>
      </div>
    </div>`;

    function selHTML(id, label, opts, val) {
      return `<div class="filter-row"><div class="fl">${label}</div><select class="select" id="${id}">${opts.map(([k, l]) => `<option value="${esc(k)}" ${String(k) === String(val) ? 'selected' : ''}>${esc(l)}</option>`).join('')}</select></div>`;
    }

    function renderFilter() {
      $('#libFilter').innerHTML = `
        <div class="filter-block">
          <div class="fb-title">分类</div>
          <div class="cat-list">${LIB_CATS.map(([k, l]) => `<button class="cat-item ${L.cat === k ? 'active' : ''}" data-lib-cat="${k}"><span>${l}</span><span class="arrow">${ICON.chevronRight}</span></button>`).join('')}</div>
        </div>
        <div class="filter-block">
          <div class="fb-title">筛选</div>
          ${selHTML('libYear', '年度', libYearOptions(), L.year)}
          ${selHTML('libGenre', '类型', LIB_GENRES, L.genre)}
          ${selHTML('libRegion', '地区', LIB_REGIONS, L.region)}
          ${selHTML('libRating', '评分', LIB_RATINGS, L.rating)}
          ${selHTML('libFav', '收藏', [['', '全部'], ['1', '仅收藏']], L.fav)}
          ${selHTML('libSort', '排序', LIB_SORTS, L.sort)}
          <button class="link-btn" id="libResetFilter">重置筛选</button>
        </div>`;
    }

    function paintSelection() {
      const sel = L.selected;
      $$('.lib-card', view).forEach((card) => card.classList.toggle('selected', sel.has(card.dataset.id)));
      $$('[data-select] input', view).forEach((cb) => { cb.checked = sel.has(cb.dataset.select); });
      const all = $('#libSelectAll');
      if (all) {
        const ids = L.items.map((x) => x.id);
        all.checked = ids.length > 0 && ids.every((id) => sel.has(id));
        all.indeterminate = !all.checked && ids.some((id) => sel.has(id));
      }
      const cnt = $('#libSelCount'), del = $('#libDeleteSel');
      if (cnt) cnt.textContent = sel.size ? `已选 ${sel.size} 项` : '';
      if (del) del.disabled = sel.size === 0;
    }

    function render() {
      const counts = L.counts || { all: 0, movie: 0, tv: 0 };
      const types = [['all', '全部', counts.all], ['movie', '电影', counts.movie], ['tv', '电视剧', counts.tv]];
      $('#libTypes').innerHTML = types.map(([k, label, n]) => `<button data-type="${k}" class="${L.type === k ? 'active' : ''}">${label} <small>${n || 0}</small></button>`).join('');
      $('#libTotal').textContent = `共 ${counts.all} 部`;
      $('#libStrmDir').textContent = L.strmDir || '未设置';
      const selAllEl = $('#libSelectAll');
      if (selAllEl) selAllEl.checked = false;
      renderFilter();
      const host = $('#libGridHost');
      if (!L.items.length) {
        host.innerHTML = emptyState(ICON.library,
          counts.all ? '当前筛选没有匹配的文件' : '影视库还是空的',
          counts.all ? '换个分类或清除筛选条件试试。' : '在「发现」页选择电影或电视剧，点击「查找 115 资源」，把 115 分享转存到自己的网盘后，文件与 .strm 就会出现在这里。',
          counts.all ? `<button class="btn" id="libResetFilter2">清除筛选</button>` : `<button class="btn primary" data-goto="discover">${ICON.compass} 去发现页</button>`);
        $('#libPager').innerHTML = '';
      } else {
        host.innerHTML = `<div class="lib-grid">${L.items.map((it) => {
          const isSeries = it.mediaType === 'tv' && it.episodeCount > 1;
          const pct = isSeries ? (it.seriesPct || 0) : (it.duration > 0 && it.playPos > 0 ? Math.min(100, Math.round((it.playPos / it.duration) * 100)) : 0);
          const art = it.poster || it.backdrop || '';
          const ep = it.season || it.episode ? `S${String(it.season || 0).padStart(2, '0')}E${String(it.episode || 0).padStart(2, '0')}` : '';
          const watchedTxt = isSeries ? `已看 ${it.watchedCount || 0}/${it.episodeCount} 集` : `已看 ${pct}%`;
          const sub = [it.year || '', fmtSize(it.size), isSeries ? `共 ${it.episodeCount} 集` : '', it.addedAt ? fmtDate(it.addedAt) : '', pct > 0 ? watchedTxt : ''].filter(Boolean).join(' · ');
          const progTitle = isSeries ? `已看 ${it.watchedCount || 0} / ${it.episodeCount} 集` : `已观看 ${fmtTime(it.playPos)} / ${fmtTime(it.duration)}`;
          const metaTags = [];
          if (it.vote > 0) metaTags.push(`<span class="lib-tag rate">★ ${Number(it.vote).toFixed(1)}</span>`);
          if (it.genres && it.genres.length) metaTags.push(`<span class="lib-tag">${esc(it.genres[0])}</span>`);
          return `<article class="lib-card ${L.selected.has(it.id) ? 'selected' : ''}" data-id="${esc(it.id)}">
            <div class="lib-cover" ${canPlay() ? `data-play="${esc(it.id)}"` : ''} title="${esc(it.fileName)}">
              ${art ? `<img src="${esc(art)}" loading="lazy" alt="${esc(it.title)}">` : `<div class="lib-cover-empty">${ICON.film}</div>`}
              <div class="lib-cover-shade"></div>
              <div class="lib-cover-top">
                <span class="lib-tag">${it.mediaType === 'tv' ? '剧集' : '电影'}</span>
                ${isSeries ? `<span class="lib-tag accent">共 ${it.episodeCount} 集</span>` : ep ? `<span class="lib-tag accent">${ep}</span>` : ''}
                ${it.versionCount > 1 ? `<span class="lib-tag accent">${it.versionCount} 个版本</span>` : ''}
                ${it.strmPath ? '<span class="lib-tag ok">STRM</span>' : '<span class="lib-tag warn">未生成</span>'}
                <button class="lib-fav ${it.favorite ? 'on' : ''}" data-fav="${esc(it.id)}" title="${it.favorite ? '取消收藏' : '收藏'}">${it.favorite ? '★' : '☆'}</button>
              </div>
              ${isAdmin() ? `<label class="lib-select" data-select="${esc(it.id)}" title="选择此${isSeries ? '剧集' : '文件'}"><input type="checkbox" ${L.selected.has(it.id) ? 'checked' : ''}></label>` : ''}
              ${canPlay() ? `<div class="lib-play-orb">${ICON.play}</div>` : ''}
              <div class="lib-cover-bottom">
                <div class="lib-title" title="${esc(it.title)}">${esc(it.title)}</div>
                ${metaTags.length ? `<div class="lib-metatags">${metaTags.join('')}</div>` : ''}
                <div class="lib-sub">${esc(sub)}</div>
              </div>
              ${pct > 0 ? `<div class="lib-progress" title="${esc(progTitle)}"><i style="width:${pct}%"></i></div>` : ''}
            </div>
            <div class="lib-actions">
              ${canPlay() ? `<button class="lib-btn primary" data-play="${esc(it.id)}">${ICON.play}<span>${isSeries ? '继续播放' : '播放'}</span></button>` : `<span class="badge" style="padding:7px 10px">访客仅浏览</span>`}
              ${isAdmin() ? `<button class="lib-btn" data-strm="${esc(it.id)}" title="${isSeries ? '生成 / 更新全剧 STRM' : '生成 / 更新 STRM'}">${ICON.download}</button>
              <button class="lib-btn" data-copy-path="${esc(it.strmPath || '')}" title="复制 STRM 路径">${ICON.copy}</button>
              <button class="lib-btn danger" data-del="${esc(it.id)}" title="${isSeries ? '从影视库移除整部剧集' : it.versionCount > 1 ? '从影视库移除全部 ' + it.versionCount + ' 个版本' : '从影视库移除'}">${ICON.trash}</button>` : ''}
            </div>
          </article>`;
        }).join('')}</div>`;
        $('#libPager').innerHTML = `<div class="pg-info">共 ${L.total} 条 · 第 ${L.page} / ${L.totalPages} 页</div>
          <div class="pg-btns">
            <button class="pg-btn" data-page="${L.page - 1}" ${L.page <= 1 ? 'disabled' : ''}>上一页</button>
            ${pageButtons(L.page, L.totalPages)}
            <button class="pg-btn" data-page="${L.page + 1}" ${L.page >= L.totalPages ? 'disabled' : ''}>下一页</button>
          </div>`;
      }
      paintSelection();
    }

    let libSeq = 0;
    let libCtl = null;
    async function load() {
      clearTimeout(metaTimer);
      const seq = ++libSeq;
      if (libCtl) { try { libCtl.abort(); } catch (e) {} }
      libCtl = typeof AbortController !== 'undefined' ? new AbortController() : null;
      L.loading = true;
      $('#libGridHost').innerHTML = `<div class="lib-grid">${Array.from({ length: Math.min(8, L.pageSize) }).map(() => `<div class="sk-card"><div class="skeleton sk-poster"></div><div class="skeleton sk-line"></div><div class="skeleton sk-line short"></div></div>`).join('')}</div>`;
      const qs = new URLSearchParams({ type: L.type, sort: L.sort, q: L.q, page: String(L.page), pageSize: String(L.pageSize) });
      ['cat', 'year', 'genre', 'region', 'rating', 'fav'].forEach((k) => { if (L[k]) qs.set(k, L[k]); });
      try {
        const data = await api('/api/library?' + qs.toString(), libCtl ? { signal: libCtl.signal } : {});
        if (seq !== libSeq) return;
        L.items = data.items || [];
        L.total = data.total || 0;
        L.page = data.page || 1;
        L.totalPages = data.totalPages || 1;
        L.counts = data.counts || L.counts;
        L.strmDir = data.strmDir || '';
        L.loading = false;
        render();
        // 后台正在补全 TMDB 元数据时自动刷新，让分类筛选尽快生效
        if (data.metaPending && metaRetries < 3) {
          metaRetries++;
          metaTimer = setTimeout(() => { if (view.querySelector('#libGridHost')) load(); }, 1800);
        } else if (!data.metaPending) {
          metaRetries = 0;
        }
      } catch (e) {
        if (seq !== libSeq || (e && e.name === 'AbortError')) return;
        L.loading = false;
        $('#libGridHost').innerHTML = emptyState(ICON.alert, '加载影视库失败', e.message);
      }
    }

    async function deleteIDs(ids, label) {
      if (!ids.length) return;
      const pan = L.deletePan;
      const msg = `确定删除${label}？\n\n• 本地影视库记录与对应 .strm 文件会被移除\n• ${pan ? '同时在 115 网盘中将视频及其影片文件夹移入回收站（该影片仍有其他版本/剧集保留时，只删除所选视频）' : '不删除 115 网盘中的原始视频'}\n\n此操作不可撤销。`;
      if (!confirm(msg)) return;
      try {
        const res = await api('/api/library/delete', { method: 'POST', body: { ids, deletePan: pan } });
        ids.forEach((id) => L.selected.delete(id));
        toast(`已删除 ${res.deleted} 个条目${pan ? '（含 115 网盘文件）' : ''}`, 'ok', 2800);
        if (L.items.length === ids.length && L.page > 1) L.page--;
        await load();
      } catch (err) { toast(err.message, 'err', 5200); }
    }

    const resetFilters = async () => {
      Object.assign(L, { type: 'all', cat: '', year: '', genre: '', region: '', rating: '', fav: '', sort: 'added', q: '', page: 1 });
      L.selected.clear();
      const inp = $('#libSearch'); if (inp) inp.value = '';
      render(); await load();
    };

    view.onclick = async (e) => {
      const rf = e.target.closest('#libRefresh');
      if (rf) { await load(); return; }
      const rb = e.target.closest('#libRequestBtn');
      if (rb) { openRequestDialog(); return; }
      const mv = e.target.closest('#libMergeVersions');
      if (mv) {
        mv.disabled = true;
        try {
          const res = await api('/api/library/merge-versions', { method: 'POST', body: {} });
          toast(res.message || '多版本已合并', 'ok', 4200);
          await load();
        } catch (err) { toast(err.message, 'err'); }
        mv.disabled = false;
        return;
      }
      const cat = e.target.closest('[data-lib-cat]');
      if (cat) {
        if (L.cat === cat.dataset.libCat) return;
        L.cat = cat.dataset.libCat; L.page = 1; L.selected.clear();
        renderFilter(); await load(); return;
      }
      const tp = e.target.closest('[data-type]');
      if (tp) {
        if (L.type === tp.dataset.type) return;
        L.type = tp.dataset.type; L.page = 1; L.selected.clear();
        render(); await load(); return;
      }
      const reset = e.target.closest('#libResetFilter, #libResetFilter2');
      if (reset) { await resetFilters(); return; }
      const pg = e.target.closest('[data-page]');
      if (pg && !pg.disabled) {
        const p = Number(pg.dataset.page);
        if (p === L.page || p < 1 || p > L.totalPages) return;
        L.page = p; L.selected.clear();
        render(); await load(); return;
      }
      const sel = e.target.closest('[data-select]');
      if (sel) {
        e.preventDefault();
        e.stopPropagation();
        const id = sel.dataset.select;
        if (L.selected.has(id)) L.selected.delete(id); else L.selected.add(id);
        paintSelection();
        return;
      }
      const cp = e.target.closest('[data-copy-path]');
      if (cp) { if (cp.dataset.copyPath) copyText(cp.dataset.copyPath, 'STRM 路径已复制'); else toast('尚未生成 STRM', 'info'); return; }
      const sm = e.target.closest('[data-strm]');
      if (sm) {
        const old = sm.innerHTML; sm.disabled = true; sm.innerHTML = '…';
        try {
          const res = await api(`/api/library/${encodeURIComponent(sm.dataset.strm)}/strm`, { method: 'POST' });
          toast(`STRM 已生成：${res.path}`, 'ok', 4200);
          const it = L.items.find((x) => x.id === sm.dataset.strm);
          if (it) it.strmPath = res.path;
          render();
        } catch (err) { toast(err.message, 'err'); sm.disabled = false; sm.innerHTML = old; }
        return;
      }
      const expand = (id) => {
        const it = L.items.find((x) => x.id === id);
        if (it && it.episodeIds && it.episodeIds.length > 1) {
          return { ids: it.episodeIds.slice(), series: it.episodeCount, title: it.title };
        }
        if (it && it.versionIds && it.versionIds.length > 1) {
          return { ids: it.versionIds.slice(), series: 0, title: it.title, versions: it.versionCount };
        }
        return { ids: [id], series: 0, title: it ? it.title : '' };
      };
        const del = e.target.closest('[data-del]');
        if (del) {
          const ex = expand(del.dataset.del);
          if (ex.series) await deleteIDs(ex.ids, `《${ex.title}》全 ${ex.series} 集（${ex.ids.length} 个文件）`);
          else if (ex.versions) await deleteIDs(ex.ids, `《${ex.title}》全部 ${ex.versions} 个版本（${ex.ids.length} 个文件）`);
          else await deleteIDs(ex.ids, '这 1 个文件');
          return;
        }
      const delSel = e.target.closest('#libDeleteSel');
      if (delSel) {
        const ids = [];
        let seriesCnt = 0;
        Array.from(L.selected).forEach((id) => {
          const ex = expand(id);
          if (ex.series) seriesCnt++;
          ex.ids.forEach((x) => { if (!ids.includes(x)) ids.push(x); });
        });
        const label = seriesCnt ? `选中的 ${L.selected.size} 项（含 ${seriesCnt} 部剧集，共 ${ids.length} 个文件）` : `选中的 ${ids.length} 个文件`;
        await deleteIDs(ids, label);
        return;
      }
      const fv = e.target.closest('[data-fav]');
      if (fv) {
        e.stopPropagation();
        const id = fv.dataset.fav;
        const it = L.items.find((x) => x.id === id);
        const next = !(it && it.favorite);
        try {
          await api('/api/library/' + encodeURIComponent(id) + '/favorite', { method: 'POST', body: { favorite: next } });
          if (it) it.favorite = next;
          fv.classList.toggle('on', next);
          fv.textContent = next ? '★' : '☆';
          fv.title = next ? '取消收藏' : '收藏';
          if (next) toast('已加入收藏', 'ok', 1600);
        } catch (err) { toast(err.message, 'err'); }
        return;
      }
      const pl = e.target.closest('[data-play]');
      if (pl) { go('play/' + pl.dataset.play); }
    };
    view.onchange = (e) => {
      const id = e.target.id;
      if (id === 'libSort') { L.sort = e.target.value; L.page = 1; L.selected.clear(); load(); }
      else if (id === 'libYear') { L.year = e.target.value; L.page = 1; L.selected.clear(); load(); }
      else if (id === 'libGenre') { L.genre = e.target.value; L.page = 1; L.selected.clear(); load(); }
      else if (id === 'libRegion') { L.region = e.target.value; L.page = 1; L.selected.clear(); load(); }
      else if (id === 'libRating') { L.rating = e.target.value; L.page = 1; L.selected.clear(); load(); }
      else if (id === 'libFav') { L.fav = e.target.value; L.page = 1; L.selected.clear(); load(); }
      else if (id === 'libDeletePan') { L.deletePan = e.target.checked; }
      else if (id === 'libSelectAll') {
        if (e.target.checked) L.items.forEach((it) => L.selected.add(it.id));
        else L.items.forEach((it) => L.selected.delete(it.id));
        paintSelection();
      }
    };
    view.oninput = (e) => {
      if (e.target.id === 'libSearch') {
        clearTimeout(searchTimer);
        searchTimer = setTimeout(() => {
          L.q = e.target.value.trim();
          L.page = 1; L.selected.clear();
          load();
        }, 320);
      }
    };
    onLeave(() => { libSeq++; if (libCtl) { try { libCtl.abort(); } catch (e) {} } clearTimeout(searchTimer); clearTimeout(metaTimer); view.onclick = null; view.onchange = null; view.oninput = null; });
    await load();
  }

  /* ============================================================
     Settings
     ============================================================ */
  const ACCENTS = ['#00c8a0', '#22b8cf', '#4c6ef5', '#7c5cff', '#e64980', '#ff7a45', '#f5b800', '#40c057'];

  function renderHW(hw) {
    if (!hw) return `<div class="kv-line">尚未检测</div>`;
    if (!hw.ffmpegOk) {
      return `<div class="empty-state" style="padding:28px 16px">${ICON.chip}<div class="t">${esc(hw.message || '未找到 ffmpeg')}</div>
        <div class="d">已内置 ffmpeg，出现此提示说明解压或执行失败。请检查数据目录的 bin 子目录是否可写，或查看服务端日志。</div></div>`;
    }
    const encKeys = [['nvenc', 'NVIDIA NVENC（独显）'], ['qsv', 'Intel Quick Sync（核显/Arc）'], ['vaapi', 'VAAPI（Intel/AMD 核显）'], ['amf', 'AMD AMF（独显/核显）'], ['videotoolbox', 'Apple VideoToolbox'], ['software', '软件编码 libx264']];
    const encs = hw.encoders || {};
    const gpus = hw.gpus || [];
    const driNodes = hw.driNodes || [];
    const isLinux = hw.platform === 'linux';
    return `
      <div class="kv-line"><span class="badge ok">${ICON.check} ffmpeg 可用</span><code>${esc(hw.ffmpegVersion || '')}</code><span style="word-break:break-all">${esc(hw.ffmpegPath || '')}</span></div>
      <div class="fb-title" style="font-size:11.5px;letter-spacing:1px;color:var(--muted);margin-bottom:8px">检测到的显卡（核显 / 独显）</div>
      ${gpus.length ? `<div class="hw-grid">${gpus.map((g) => `<div class="hw-card">
          <div class="hd"><span class="badge ${g.kind === '独显' ? 'blue' : 'accent'}">${esc(g.kind)}</span><span class="badge">${esc((g.vendor || '').toUpperCase())}</span></div>
          <div class="hn">${esc(g.name)}</div>
          <div style="font-size:12px;color:var(--muted)">${g.vram ? '显存 ' + fmtSize(g.vram) + ' · ' : ''}${g.driver ? '驱动 ' + esc(g.driver) : ''}</div>
        </div>`).join('')}</div>` : `<div class="kv-line">${isLinux ? '未检测到 Intel / AMD / NVIDIA 显卡（请检查核显驱动或容器权限）' : '未检测到显卡信息（驱动未上报）'}</div>`}
      ${isLinux ? (driNodes.length
        ? `<div class="kv-line" style="font-size:12px">DRI 渲染节点：${driNodes.map((n) => `<code>${esc(n)}</code>`).join(' ')}</div>`
        : `<div class="kv-line" style="font-size:12px;color:#e6a23c">${gpus.length ? '检测到核显但容器内没有 /dev/dri 渲染节点，QSV/VAAPI 无法使用。请在 docker-compose 中开启 devices: /dev/dri:/dev/dri 并重启容器。' : '容器内未发现 /dev/dri 渲染节点；若为 Docker 部署，请确认宿主机有 /dev/dri 并在 compose 中挂载 devices: /dev/dri:/dev/dri。'}</div>`) : ''}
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

  const DEFAULT_QR_CHANNELS = [
    { key: 'wechatmini', label: '微信小程序' },
    { key: 'alipaymini', label: '支付宝小程序' },
    { key: 'web', label: '网页版' },
    { key: 'android', label: '安卓 App' },
    { key: 'qandroid', label: '安卓极速版' },
    { key: 'ios', label: 'iPhone App' },
    { key: 'mac', label: 'macOS 客户端' },
    { key: 'linux', label: 'Linux 客户端' },
    { key: 'windows', label: 'Windows 客户端' },
    { key: 'tv', label: '电视端' },
  ];

  function qrChannelsHTML() {
    const chs = S.qrChannels || DEFAULT_QR_CHANNELS;
    const active = S.qrChannel || 'wechatmini';
    return chs.map((c) => `<button class="qr-ch ${c.key === active ? 'active' : ''}" data-channel="${esc(c.key)}" title="${esc(c.label)}">${esc(c.label)}</button>`).join('');
  }

  function qrBoxInnerHTML() {
    return `<div class="qr-frame" id="qrFrame"><div class="qr-ph">${ICON.qr}<br>选择上方渠道<br>获取登录二维码</div></div>
      <div class="qr-status">
        <div class="qs" id="qrStatus"><span class="dot"></span>等待获取二维码</div>
        <ol class="qr-steps">
          <li>用所选渠道扫一扫二维码（默认微信小程序）</li>
          <li>在手机上点击「允许 / 确认登录」</li>
          <li>登录成功后自动保存 Cookie，并隐藏此扫码区域</li>
        </ol>
        <div><button class="btn primary sm" id="btnQR">${ICON.qr} 获取登录二维码</button></div>
      </div>`;
  }

  function qrBoxHTML(has) {
    return `<div id="qrSection" ${has ? 'style="display:none"' : ''}>
      <div class="fb-title" style="font-size:11.5px;letter-spacing:1px;color:var(--muted);margin:4px 0 10px">选择扫码渠道（点击渠道即可获取对应二维码）</div>
      <div class="qr-channels" id="qrChannels">${qrChannelsHTML()}</div>
      <div class="qr-box" id="qrBox">${qrBoxInnerHTML()}</div>
    </div>
    ${has ? `<div class="form-actions" style="margin-top:10px"><button class="btn sm ghost" id="btnShowQR">${ICON.qr} 重新扫码 / 切换账号</button></div>` : ''}`;
  }

  function panBodyHTML() {
    const b = S.boot;
    const acc = b.pan115.account;
    const has = b.pan115.hasCookie;
    const expired = !!(b.pan115.hasCookie && b.pan115.authExpired);
    let html = '';
    if (expired) {
      html += `<div class="acc-card" style="border-color:color-mix(in srgb,var(--danger) 42%,var(--border));background:color-mix(in srgb,var(--danger) 9%,var(--panel));align-items:center">
        <div class="acc-avatar" style="background:color-mix(in srgb,var(--danger) 18%,transparent);color:var(--danger)">!</div>
        <div class="acc-main">
          <div class="acc-name" style="color:var(--danger)">115 网盘登录已失效</div>
          <div class="acc-sub">服务端保存的 115 Cookie 已过期（115 返回「请重新登录」），影视库所有影片都将无法获取 302 直连地址。请重新扫码登录或粘贴新的 Cookie，保存后立即恢复播放与转存。</div>
        </div>
      </div>`;
    }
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
    const qrExpanded = !has || expired;
    const qrTitle = !has ? '扫码登录 115 网盘' : (expired ? '115 登录已失效 · 重新扫码登录' : '重新扫码登录');
    html += `<div class="fb-title" style="font-size:11.5px;letter-spacing:1px;color:var(--muted);margin:4px 0 10px">${qrTitle}</div>` + qrBoxHTML(!qrExpanded);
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
    if (!isAdmin()) { renderProfileSettings(view); return; }
    const b = S.boot;
    const tab = r.params.tab || 'appearance';
    const tabs = [
      ['appearance', '外观皮肤', ICON.palette],
      ['pan115', '115 网盘', ICON.cloud],
      ['cue', 'Cue 检索网关', ICON.key],
      ['pansou', 'PanSou 资源', ICON.search],
      ['tmdb', 'TMDB 与代理', ICON.film],
      ['play', '播放与硬件加速', ICON.chip],
      ['dirs', '目录与分类', ICON.folder],
      ['indexers', 'BT 索引器', ICON.search],
      ['sieve', '内容筛选', ICON.shield],
      ['notify', '通知推送', ICON.alert],
      ['sync', '备份与同步', ICON.layers],
      ['autoplan', '自动计划转存', ICON.download],
      ['accounts', '账号管理', ICON.shield],
      ['security', '访问安全', ICON.shield],
      ['logs', '日志中心', ICON.list],
      ['about', '关于', ICON.info],
    ];
    const accData = await api('/api/accounts').catch(() => ({ users: [], selfId: '' }));
    const meta = S.meta || {};
    const tm = b.tmdb || {}, cueCfg = b.cue || {}, psCfg = b.pansou || {}, pl = b.play || {}, sv = b.sieve || {}, nf = b.notify || {};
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
          <hr class="hr">
          <div class="fb-title" style="font-size:11.5px;letter-spacing:1px;color:var(--muted);margin-bottom:9px">页面背景颜色</div>
          <div class="swatches" id="bgColors">
            ${BG_PRESETS.map(([v, label]) => `<button class="swatch ${v ? '' : 'bg-swatch-default'} ${((((S.ui && S.ui.bgColor) || '').toLowerCase()) === v) ? 'active' : ''}" data-bgcolor="${esc(v)}" style="${v ? 'background:' + v : ''}" title="${esc(label)}"></button>`).join('')}
            <label class="swatch custom" title="自定义背景颜色">
              ${ICON.palette}
              <input type="color" id="customBgColor" value="${esc((S.ui && S.ui.bgColor) || '#10141c')}">
            </label>
            <span class="badge" id="bgColorHex">${esc((((S.ui && S.ui.bgColor) || '').toUpperCase()) || '默认')}</span>
            <button class="btn sm" id="bgColorReset">恢复默认</button>
          </div>
          <div class="hint" style="margin-top:8px">背景色只改变页面底色，面板 / 输入框 / 顶栏会自动混出协调的同色系层次；选「默认」则使用当前明暗主题的默认底色。</div>
          <hr class="hr">
          <div class="fb-title" style="font-size:11.5px;letter-spacing:1px;color:var(--muted);margin-bottom:9px">自定义背景图 · 液态玻璃主题</div>
          <div class="bg-upload-row">
            <div class="bg-preview ${(S.ui && S.ui.bgImage) ? 'has' : ''}" id="bgPreview" style="${(S.ui && S.ui.bgImage) ? `background-image:url('/api/ui/background?v=${esc(S.ui.bgImage)}')` : ''}">${(S.ui && S.ui.bgImage) ? '' : '未设置背景图'}</div>
            <div style="flex:1;min-width:220px">
              <div style="display:flex;gap:8px;flex-wrap:wrap;align-items:center">
                <input type="file" id="bgFile" accept="image/jpeg,image/png,image/webp,image/gif" hidden>
                <button class="btn sm primary" id="bgUploadBtn">${ICON.image} ${(S.ui && S.ui.bgImage) ? '更换背景图' : '上传背景图'}</button>
                <button class="btn sm danger" id="bgRemoveBtn" ${(S.ui && S.ui.bgImage) ? '' : 'disabled'}>${ICON.trash} 移除背景图</button>
                <span id="bgGlassBadge">${(S.ui && S.ui.bgImage) ? `<span class="badge accent">${ICON.check} 液态玻璃已启用</span>` : ''}</span>
              </div>
              <div class="hint" style="margin-top:8px">支持 JPG / PNG / WebP / GIF，最大 12MB。上传后全站（桌面 · 手机 · TV）自动切换为液态玻璃主题：背景图固定铺满，侧栏、顶栏、卡片与表单变成半透明毛玻璃并带高光描边；移除后恢复普通皮肤。</div>
            </div>
          </div>
        </section>

        <!-- 115 -->
        <section class="pane ${tab === 'pan115' ? '' : 'hidden'}" data-pane="pan115">
          <div class="pane-head"><div class="ico">${ICON.cloud}</div><div><h3>115 网盘</h3><p>扫码登录后自动保存 Cookie，用于 115 分享转存与 302 直链播放。账号信息仅展示头像、昵称、容量与到期时间，不展示手机号。</p></div></div>
          <div id="panBody">${panBodyHTML()}</div>
        </section>

        <!-- BT 索引器（Prowlarr / Jackett / Torznab，数量不限） -->
        <section class="pane ${tab === 'indexers' ? '' : 'hidden'}" data-pane="indexers">
          <div class="pane-head"><div class="ico">${ICON.search}</div><div><h3>BT 索引器（可添加任意多个）</h3><p>Prowlarr、Jackett 以及任何 Torznab 格式的索引器都支持，<b>数量没有限制</b>：每填一组「名称 + Torznab 地址 + API Key」点一次保存，就是新增一条；保存后表单自动清空，可以继续添加下一个。检索时会并行查询所有已启用的索引器。Prowlarr 填形如 <code>http://主机:9696/1/api</code>，Jackett 填 <code>http://主机:9117/api/v2.0/indexers/all/results/torznab/api</code>。磁力结果走「115 云下载」入库，并自动经过内容筛选。只做检索聚合，不内置任何站点。</p></div></div>
          <div class="form-grid">
            <div class="field"><label>名称</label><input class="input" id="ixName" placeholder="例如 Prowlarr / Jackett / 某站点"></div>
            <div class="field"><label>Torznab 地址</label><input class="input" id="ixBase" placeholder="http://192.168.1.10:9696/1/api"></div>
            <div class="field"><label>API Key</label><input class="input" id="ixKey" placeholder="留空 = 保持已保存的 Key" autocomplete="off"></div>
          </div>
          <div class="form-actions">
            <button class="btn primary" id="btnIxAdd">${ICON.check} 保存索引器（新增一条）</button>
            <button class="btn" id="btnIxTest">${ICON.refresh} 测试上方填写的地址</button>
            <span id="ixResult"></span>
          </div>
          <hr class="hr">
          <div class="fb-title" style="font-size:12px;color:var(--muted);margin-bottom:8px">已添加的索引器 <span id="ixCount" class="badge"></span> <span class="hint" style="display:inline">每一条都会在检索时并行查询；可单独测试连接或临时停用。</span></div>
          <div id="ixList" class="hint">加载中…</div>
        </section>

        <!-- 通知推送 -->
        <section class="pane ${tab === 'notify' ? '' : 'hidden'}" data-pane="notify">
          <div class="pane-head"><div class="ico">${ICON.alert}</div><div><h3>通知推送</h3><p>把关键事件推送到手机或群聊：115 登录失效、转存完成 / 失败、求片与订阅结果、账号即将到期。支持通用 Webhook、Telegram Bot、Server酱 与 Bark。</p></div></div>
          <div class="form-grid">
            <div class="field" style="grid-column:1/-1">
              <label style="display:inline-flex;align-items:center;gap:8px;cursor:pointer;font-weight:500"><input type="checkbox" id="setNfEnabled" ${nf.enabled ? 'checked' : ''} style="width:16px;height:16px"> 启用通知推送</label>
            </div>
            <div class="field" style="grid-column:1/-1"><label>通用 Webhook 地址（可选）</label>
              <input class="input" id="setNfWebhook" value="${esc(nf.webhookUrl || '')}" placeholder="https://example.com/webhook（POST JSON：event / title / text）">
              <div class="hint">适合对接企业微信 / 飞书 / Bark 中转等任意接受 JSON POST 的服务。</div>
            </div>
            <div class="field"><label>Telegram Bot Token</label>
              <input class="input" id="setNfTgToken" type="password" value="" placeholder="${nf.hasTelegram ? '已保存，留空则不修改' : '可选'}" autocomplete="off"></div>
            <div class="field"><label>Telegram Chat ID</label>
              <input class="input" id="setNfTgChat" value="${esc(nf.telegramChat || '')}" placeholder="例如 123456789"></div>
            <div class="field"><label>Server酱 SendKey</label>
              <input class="input" id="setNfScKey" type="password" value="" placeholder="${nf.hasServerChan ? '已保存，留空则不修改' : '可选，sctapi.ftqq.com 的 SendKey'}" autocomplete="off">
              <div class="hint">会推送的事件：115 登录失效（每天最多提醒一次，直到重新扫码）、转存 / 云下载入库成功与失败、求片与订阅结果、账号即将到期。保存后点下方「发送测试通知」验证是否收到。</div>
            </div>
            <div class="field"><label>Bark 设备 Key（iOS 推送）</label>
              <input class="input" id="setNfBarkKey" type="password" value="" placeholder="${nf.hasBark ? '已保存，留空则不修改' : '可选，Bark App 中的设备 Key'}" autocomplete="off">
              <div class="hint">在 iOS 的 Bark App 首页复制设备 Key（形如 aBcDeFg12345），无需自建服务，直接走官方推送通道。</div>
            </div>
            <div class="field"><label>Bark 服务器地址（可选）</label>
              <input class="input" id="setNfBarkServer" value="${esc(nf.barkServer || '')}" placeholder="默认 https://api.day.app（自建 Bark 时填写你的地址）">
            </div>
          </div>
          <div class="form-actions">
            <button class="btn primary" id="btnNfSave">${ICON.check} 保存通知设置</button>
            <button class="btn" id="btnNfTest">${ICON.alert} 发送测试通知</button>
            <span id="nfResult"></span>
          </div>
          <hr class="hr">
          <div class="fb-title" style="font-size:12px;color:var(--muted);margin-bottom:8px">通知模板（参考 MoviePilot · 首行 = 推送标题，其余 = 正文，变量写 <code>{{变量名}}</code>）</div>
          <div class="form-grid">
            ${(nf.events || []).map((ev) => `
            <div class="field" style="grid-column:1/-1">
              <label style="display:flex;align-items:center;gap:8px;flex-wrap:wrap">${esc(ev.label)}
                <span class="hint" style="margin:0">可用变量：${esc(ev.vars)}</span>
                ${(nf.templates && nf.templates[ev.event] !== (nf.templateDefaults && nf.templateDefaults[ev.event])) ? '<span class="badge accent">已自定义</span>' : `<span class="badge">默认模板</span>`}
                <a href="javascript:void 0" data-nf-reset="${esc(ev.event)}" style="margin-left:auto;font-size:11.5px">恢复默认</a>
              </label>
              <textarea class="input" id="nfTpl-${esc(ev.event)}" rows="3" style="font-family:inherit;resize:vertical">${esc((nf.templates && nf.templates[ev.event]) || '')}</textarea>
            </div>`).join('')}
          </div>
          <div class="hint">变量不存在的位置会替换为空；改完记得点上方「保存通知设置」。</div>
        </section>

        <!-- 内容筛选（广告 / 小体积视频拦截） -->
        <section class="pane ${tab === 'sieve' ? '' : 'hidden'}" data-pane="sieve">
          <div class="pane-head"><div class="ico">${ICON.shield}</div><div><h3>内容筛选</h3><p>自动拦截混在分享、种子里的广告片、预告片与几 MB 的短视频：候选列表先按名称和体积过滤，转存前后再逐个文件检查；整包都是广告时直接拒绝转存并把文件移入 115 回收站，不占用影视库。</p></div></div>
          <div class="form-grid">
            <div class="field" style="grid-column:1/-1">
              <label style="display:inline-flex;align-items:center;gap:8px;cursor:pointer;font-weight:500"><input type="checkbox" id="setSieveEnabled" ${sv.enabled !== false ? 'checked' : ''} style="width:16px;height:16px"> 启用内容筛选（推荐）</label>
              <div class="hint">关闭后所有资源与文件都不再经过筛选。</div>
            </div>
            <div class="field"><label>筛选模式</label>
              <select class="select" id="setSieveMode">
                <option value="block" ${sv.mode !== 'mark' ? 'selected' : ''}>拦截（推荐：不进入网盘与影视库）</option>
                <option value="mark" ${sv.mode === 'mark' ? 'selected' : ''}>仅标记（只记录日志，不拦截）</option>
              </select>
              <div class="hint">先用「仅标记」观察几天，确认没有误伤后再切到「拦截」。</div>
            </div>
            <div class="field"><label>电影最小体积（MB）</label>
              <input class="input" id="setSieveMovieMB" type="number" min="10" max="102400" value="${esc(String(sv.movieMinMB || 300))}">
              <div class="hint">低于该体积的电影文件视为广告/样片，默认 300 MB。</div>
            </div>
            <div class="field"><label>单集最小体积（MB）</label>
              <input class="input" id="setSieveEpisodeMB" type="number" min="5" max="102400" value="${esc(String(sv.episodeMinMB || 60))}">
              <div class="hint">低于该体积的剧集文件视为广告/样片，默认 60 MB。</div>
            </div>
            <div class="field"><label>广告时长阈值（秒）</label>
              <input class="input" id="setSieveDur" type="number" min="5" max="3600" value="${esc(String(sv.minDurationSec || 60))}">
              <div class="hint">探测到的时长不超过该值、且体积低于阈值的条目，会在定时巡检时从影视库移除（不删 115 文件）。</div>
            </div>
            <div class="field" style="grid-column:1/-1"><label>自定义拦截关键词（每行或用逗号分隔）</label>
              <textarea class="input" id="setSieveKw" rows="3" placeholder="例如：预告, 花絮, 广告, sample, trailer">${esc((sv.keywords || []).join('\n'))}</textarea>
              <div class="hint">内置关键词已包含：预告 / 花絮 / 广告 / 彩蛋 / 混剪 / 抖音 / 快手 / 短视频 / 直播间 / sample / trailer / teaser / promo 等；英文关键词按整词匹配。</div>
            </div>
          </div>
          <div class="form-actions">
            <button class="btn primary" id="btnSieveSave">${ICON.check} 保存内容筛选</button>
            <span id="sieveResult"></span>
          </div>
        </section>

        <!-- Cue 检索网关 -->
        <section class="pane ${tab === 'cue' ? '' : 'hidden'}" data-pane="cue">
          <div class="pane-head"><div class="ico">${ICON.key}</div><div><h3>Cue 云端检索网关</h3><p>默认连接内置主备镜像（${esc(cueCfg.primary || 'https://cue-api.nyork.cn')} / ${esc(cueCfg.fallback || 'https://cue.mukicheung.com')}），主备故障自动切换，无需账号。查找阶段只取资源引用，点击复制或 115 云下载时才解析真实磁力（结果缓存 5 分钟、磁力缓存 30 分钟）。</p></div></div>
          <div class="form-grid">
            <div class="field"><label>自定义网关地址（可选，留空使用内置主备）</label><input class="input" id="setCueBase" value="${esc(cueCfg.baseUrl || '')}" placeholder="https://gateway.example"></div>
            <div class="field"><label>独立访问令牌（可选）</label>
              <div class="input-wrap"><input class="input" id="setCueToken" type="password" value="" placeholder="${cueCfg.hasToken ? '已保存，留空则不修改' : '公开网关无需令牌'}" autocomplete="off"><button class="reveal" data-reveal="setCueToken">${ICON.eye}</button></div>
              <div class="hint">${cueCfg.hasToken ? '已保存独立授权令牌' : '公开网关免令牌'}。令牌加密保存在本机，不从 Web API 返回；留空保存会清除令牌。</div>
            </div>
          </div>
          <div class="form-actions">
            <button class="btn primary" id="btnCueSave">${ICON.check} 保存网关</button>
            <span id="cueResult"></span>
          </div>
        </section>

        <!-- PanSou -->
        <section class="pane ${tab === 'pansou' ? '' : 'hidden'}" data-pane="pansou">
          <div class="pane-head"><div class="ico">${ICON.search}</div><div><h3>PanSou 资源搜索</h3><p>已内置公共盘搜 ${esc(psCfg.defaultBaseUrl || 'https://so.252035.xyz')}，无需配置即可使用；也可以填写自建或可用的 PanSou API 地址覆盖内置地址，或勾选禁用。与 Cue 网关并行查询，只取 115 分享链接；转存时打开分享链接，按 TMDB / 豆瓣条目精准匹配版本，优先 MKV、4K / 2K，匹配不到则跳过不保存。剧集按集号清点，残缺与未完结先入库并标记，后续只补缺集。</p></div></div>
          <div class="form-grid">
            <div class="field"><label>PanSou API 地址（留空使用内置）</label><input class="input" id="setPanSouBase" value="${esc(psCfg.baseUrl || '')}" placeholder="内置 ${esc(psCfg.defaultBaseUrl || 'https://so.252035.xyz')}，可填自建地址覆盖">
              <div class="hint">当前生效：${esc(psCfg.effectiveBaseUrl || '未启用（已禁用）')}${psCfg.baseUrl ? '（自定义）' : (psCfg.disabled ? '' : '（内置）')}。</div>
            </div>
            <div class="field"><label>访问令牌（可选，启用认证时填写）</label>
              <div class="input-wrap"><input class="input" id="setPanSouToken" type="password" value="" placeholder="${psCfg.hasToken ? '已保存，留空则不修改' : '未启用认证可留空'}" autocomplete="off"><button class="reveal" data-reveal="setPanSouToken">${ICON.eye}</button></div>
              <div class="hint">${psCfg.hasToken ? '已保存访问令牌' : '公开实例无需令牌'}。令牌不通过 Web API 返回；留空保存会清除令牌。</div>
            </div>
            <div class="field" style="grid-column:1/-1">
              <label style="display:inline-flex;align-items:center;gap:8px;cursor:pointer;font-weight:500"><input type="checkbox" id="setPanSouDisabled" ${psCfg.disabled ? 'checked' : ''} style="width:16px;height:16px"> 禁用 PanSou 搜索（不查询 115 分享链接）</label>
              <div class="hint">取消勾选且地址留空时使用内置地址；填写自定义地址后优先使用自定义地址；勾选禁用后两者都不生效。</div>
            </div>
          </div>
          <div class="form-actions">
            <button class="btn primary" id="btnPanSouSave">${ICON.check} 保存 PanSou</button>
            <button class="btn" id="btnPanSouTest">${ICON.refresh} 测试连接</button>
            <span id="panSouResult"></span>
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
          <div class="pane-head"><div class="ico">${ICON.chip}</div><div><h3>播放与硬件加速</h3><p>非 ISO 文件默认 302 跳转 115 CDN（视频流不经过服务器）；302 失败默认停在提示页，不会偷偷消耗 NAS 上行。ISO 镜像会先缓存到本地再播放。</p></div></div>
          <div style="display:flex;flex-direction:column;gap:12px">
            <div style="padding:14px 16px;border:1px solid var(--border);border-radius:12px;background:var(--panel-2)">
              <div style="font-weight:700;margin-bottom:10px">播放行为</div>
              <label style="display:flex;align-items:flex-start;gap:10px;cursor:pointer">
                <input type="checkbox" id="setPlDirectFallback" ${pl.directFallback ? 'checked' : ''} style="margin-top:4px;width:16px;height:16px">
                <span><b>302 直连失败时自动回退到服务器转封装 / 转码</b>
                  <span class="hint" style="display:block;margin-top:4px">默认关闭（推荐）：关闭时 302 失败只提示并可用外部播放器播放，不产生 NAS 上行流量；开启后浏览器播不了的 MKV 等会自动由服务器转封装/转码。</span>
                </span>
              </label>
            </div>
            <div style="padding:14px 16px;border:1px solid var(--border);border-radius:12px;background:var(--panel-2)">
              <div style="font-weight:700;margin-bottom:4px">转码与硬件加速</div>
              <div class="hint" style="margin-bottom:10px">已内置 ffmpeg / ffprobe（启动时自动解压到数据目录 bin，无需填写路径）。自动模式优先独显 NVENC，其次核显 QSV / AMF，不可用时自动回退。</div>
              <div class="form-grid">
                <div class="field"><label>硬件编码器</label><select class="select" id="setPlEncoder">
                  ${selOpt([['auto', '自动选择（推荐）'], ['nvenc', 'NVIDIA NVENC'], ['qsv', 'Intel Quick Sync (QSV)'], ['vaapi', 'VAAPI (Intel/AMD 核显)'], ['amf', 'AMD AMF'], ['videotoolbox', 'Apple VideoToolbox'], ['software', '软件编码 x264（兼容优先）']], pl.encoder || 'auto')}
                </select></div>
                <div class="field"><label>转码画质上限</label><select class="select" id="setPlQuality">
                  ${selOpt([['original', '原画（不缩放）'], ['1080', '1080P'], ['720', '720P'], ['480', '480P']], pl.quality || '1080')}
                </select></div>
              </div>
              <div class="form-actions" style="margin-top:12px">
                <button class="btn primary" id="btnPlSave">${ICON.check} 保存全部播放设置并重新检测</button>
                <button class="btn" id="btnHwRefresh">${ICON.refresh} 仅重新检测硬件</button>
              </div>
              <details style="margin-top:12px">
                <summary style="cursor:pointer;color:var(--muted);font-weight:600;font-size:12.5px">硬件加速检测结果（点击展开）</summary>
                <div id="hwPanel" style="margin-top:12px">${renderHW(pl.hwCache || b.hw)}</div>
              </details>
            </div>
            <div style="padding:14px 16px;border:1px solid var(--border);border-radius:12px;background:var(--panel-2)">
              <div style="font-weight:700;margin-bottom:10px">存储路径</div>
              <div class="form-grid">
                <div class="field"><label>STRM 输出目录</label><input class="input" id="setPlStrm" value="${esc(pl.strmDir || './data/strm')}"></div>
                <div class="field"><label>ISO 缓存目录</label><input class="input" id="setPlCache" value="${esc(pl.cacheDir || './data/cache')}"></div>
                <div class="field full"><label>对外访问地址（可选，用于写入 STRM）</label><input class="input" id="setPlPublic" value="${esc(pl.publicUrl || '')}" placeholder="例如 http://192.168.1.10:8080（留空则使用当前访问地址）"></div>
              </div>
            </div>
            <div style="padding:14px 16px;border:1px solid var(--border);border-radius:12px;background:var(--panel-2)">
              <div style="font-weight:700;margin-bottom:10px">在线字幕</div>
              <div class="form-grid">
                <div class="field full"><label>在线字幕搜索 API Key（OpenSubtitles）</label><input class="input" id="setPlSubKey" type="password" value="${esc(pl.subKey || '')}" placeholder="留空则使用本地上传 / 字幕链接导入（无需 Key）" autocomplete="off"><div class="hint">桌面 / 手机 / TV 共用此 Key；可在 opensubtitles.com 免费注册后在 API Consumers 页面生成。下载过的字幕缓存 6 小时。</div></div>
              </div>
            </div>
          </div>
        </section>

        <!-- 访问安全 -->
        <section class="pane ${tab === 'security' ? '' : 'hidden'}" data-pane="security">
          <div class="pane-head"><div class="ico">${ICON.shield}</div><div><h3>我的账号密码与播放方式</h3><p>修改当前登录管理员账号的密码；管理员改密后全部设备（含旧版单密码会话与 STRM 播放密钥）都会失效，需重新登录。其它账号由管理员在「账号管理」中重置密码。</p></div></div>
          <div class="form-grid">
            <div class="field"><label>当前密码</label>
              <div class="input-wrap"><input class="input" id="setPwOld" type="password" placeholder="输入当前访问密码" autocomplete="current-password"><button class="reveal" data-reveal="setPwOld">${ICON.eye}</button></div></div>
            <div></div>
            <div class="field"><label>新密码</label>
              <div class="input-wrap"><input class="input" id="setPwNew" type="password" placeholder="4–64 位新密码" autocomplete="new-password"><button class="reveal" data-reveal="setPwNew">${ICON.eye}</button></div></div>
            <div class="field"><label>确认新密码</label><input class="input" id="setPwNew2" type="password" placeholder="再次输入新密码" autocomplete="new-password"></div>
          </div>
          <div class="form-actions">
            <button class="btn primary" id="btnPwSave">${ICON.check} 修改访问密码</button>
            <button class="btn ghost" id="btnPwLogout">${ICON.logout} 退出当前登录</button>
            <span id="pwResult"></span>
          </div>
          <hr class="hr">
          <div class="fb-title" style="font-size:12.5px;font-weight:700;margin-bottom:8px">我的默认播放方式</div>
          <div class="form-grid">
            <div class="field full"><label>默认起播方式（仅影响当前登录账号）</label>
              <select class="select" id="setMyPlayMode">
                <option value="302" ${authUser().playMode !== 'relay' ? 'selected' : ''}>302 直连（推荐：视频流由 115 CDN 直发，不经过 NAS 上行）</option>
                <option value="relay" ${authUser().playMode === 'relay' ? 'selected' : ''}>NAS 纯转发（不走 302，视频流经 NAS 转发）</option>
              </select>
              <div class="hint">管理员账号始终允许两种方式；在播放器内仍可手动切换。NAS 纯转发会占用服务器上传带宽。</div>
            </div>
          </div>
          <div class="form-actions">
            <button class="btn sm primary" id="btnMyPlaySave">${ICON.check} 保存播放方式</button>
            <span id="myPlayResult"></span>
          </div>
          <hr class="hr">
          <div class="kv-line" style="margin-bottom:0">连续 5 次密码错误将临时锁定 30 秒；修改密码后其它已登录设备的会话会立即失效。</div>
        </section>

        <!-- 目录与分类 -->
        <section class="pane ${tab === 'dirs' ? '' : 'hidden'}" data-pane="dirs">
          <div class="pane-head"><div class="ico">${ICON.folder}</div><div><h3>网盘与 STRM 目录分类</h3><p>参考 MoviePilot 默认分类规则，把 115 分享转存、磁力云下载和 STRM 统一放进「电影 / 电视剧 → 二级分类 → 片名 (年份)」目录，不再全部堆在挂载根目录。</p></div></div>
          <div class="form-grid">
            <div class="field"><label>115 网盘挂载目录名（根目录下）</label><input class="input" id="setDirMount" value="${esc(b.mount || 'MetaStream')}" placeholder="MetaStream"><div class="hint">完整路径形如 /${esc(b.mount || 'MetaStream')}/电影/华语电影/片名 (年份)。修改名称会重新定位网盘文件夹。</div></div>
            <div class="field"><label>目录分类模式</label><select class="select" id="setDirMode">${selOpt([['moviepilot', 'MoviePilot 分类（推荐）'], ['flat', '平铺（仅放在挂载目录下）']], b.categoryMode || 'moviepilot')}</select></div>
          </div>
          <div class="form-actions">
            <button class="btn primary" id="btnDirSave">${ICON.check} 保存目录设置</button>
            <button class="btn" id="btnOrganizeStrm">${ICON.refresh} 一键整理现有 STRM 到分类目录</button>
            <span id="dirResult"></span>
          </div>
          <hr class="hr">
          <div class="kv-line">STRM 当前输出目录：<code>${esc(pl.strmDir || './data/strm')}</code>（可在「播放与硬件加速」页修改）</div>
          <div class="kv-line">电影路径：<code>/挂载目录/电影/动画电影|华语电影|外语电影/片名 (年份)/</code></div>
          <div class="kv-line">剧集路径：<code>/挂载目录/电视剧/国漫|日番|纪录片|儿童|综艺|国产剧|欧美剧|日韩剧|未分类/剧名 (年份)/</code></div>
          <div class="hint" style="margin-top:8px;line-height:1.8">STRM 同样按上述层级写入，剧集额外带 <code>Season 01</code> 子目录，方便 Emby / Jellyfin 刮削。新转存与补生成 STRM 立即按此规则执行；旧位置的 STRM 在重新生成或点击「一键整理」时会自动迁移并清理空文件夹。分类优先级与 MoviePilot <code>config/category.yaml</code> 一致：动画电影优先于华语/外语；剧集依次匹配国漫、日番、纪录片、儿童、综艺、国产剧、欧美剧、日韩剧，未命中归为「未分类」。</div>
        </section>

        <!-- 自动计划转存 -->
        <section class="pane ${tab === 'sync' ? '' : 'hidden'}" data-pane="sync">
          <div class="pane-head"><div class="ico">${ICON.layers}</div><div><h3>备份与同步</h3><p>把系统配置、影视库与追更订阅打包导出，换机器 / 重装后一键恢复；也可以连接 Trakt.tv，把看完的影片同步到 Trakt 观看记录。</p></div></div>
          <div class="fb-title" style="font-size:12px;color:var(--muted);margin-bottom:8px">一键备份 / 恢复</div>
          <div class="form-actions" style="margin-bottom:6px">
            <a class="btn primary" href="/api/backup/export" id="btnBackupExport">${ICON.download} 导出备份</a>
            <label class="btn" style="cursor:pointer">${ICON.up} 选择备份文件恢复<input type="file" id="backupFile" accept="application/json,.json" style="display:none"></label>
            <span id="backupResult" class="hint"></span>
          </div>
          <div class="hint">备份文件包含：系统配置（含 115 登录态、TMDB / Cue / PanSou / 索引器、通知与播放设置）、影视库记录、追更订阅。不包含账号密码与个人观看进度。恢复会整体替换现有配置与影视库，操作前请先导出一份当前备份。</div>
          <hr class="hr">
          <div class="fb-title" style="font-size:12px;color:var(--muted);margin-bottom:8px">Trakt.tv 观看记录同步</div>
          <div id="traktBox" class="hint">加载中…</div>
          <div class="form-grid" style="margin-top:8px">
            <div class="field"><label>Trakt Client ID</label>
              <input class="input" id="traktId" placeholder="在 trakt.tv/oauth/applications 创建应用后获得" autocomplete="off"></div>
            <div class="field"><label>Trakt Client Secret</label>
              <input class="input" id="traktSecret" type="password" value="" placeholder="留空则不修改" autocomplete="off"></div>
          </div>
          <div class="form-actions">
            <button class="btn" id="btnTraktSave">${ICON.check} 保存应用凭据</button>
            <button class="btn primary" id="btnTraktAuth">${ICON.link} 连接 Trakt 账号</button>
            <button class="btn" id="btnTraktSync">${ICON.up} 同步观看记录到 Trakt</button>
            <button class="btn danger" id="btnTraktDisconnect">断开</button>
            <span id="traktMsg" class="hint"></span>
          </div>
          <div id="traktDevice" class="hint" style="line-height:1.9"></div>
        </section>

        <section class="pane ${tab === 'autoplan' ? '' : 'hidden'}" data-pane="autoplan">
          <div class="pane-head"><div class="ico">${ICON.download}</div><div><h3>发现页自动计划转存</h3><p>用发现页的分类 / 年度 / 类型 / 地区 / 评分 / 排序等筛选建立自动规则，定时扫描并逐个转存；可配置秒级间隔与优先版本策略，降低上游请求频率。</p></div></div>
          <div id="autoPlanHost"></div>
        </section>

        <!-- 日志中心 -->
        <section class="pane ${tab === 'logs' ? '' : 'hidden'}" data-pane="logs">
          <div class="pane-head"><div class="ico">${ICON.list}</div><div><h3>企业级日志中心</h3><p>结构化记录 HTTP 请求、安全审计、Cue 网关访问、115 转存与播放事件；支持请求 ID 追踪、级别/模块筛选、敏感字段脱敏、JSONL 轮转与导出。</p></div></div>
          <div id="logCenterHost">${window.MSLogCenter ? window.MSLogCenter.html(false) : ''}</div>
        </section>

        <!-- 账号管理 -->
        <section class="pane ${tab === 'accounts' ? '' : 'hidden'}" data-pane="accounts">
          <div class="pane-head"><div class="ico">${ICON.shield}</div><div><h3>账号与权限管理</h3><p>三级角色：管理员可配置全部后台与账号；成员可浏览、播放，并按开关授权添加/转存资源与 NAS 纯转发；访客仅可浏览影视库与发现页，不能播放。所有账号共享同一份影视库、115 网盘与配置。</p></div></div>
          ${accountsPaneHTML(accData)}
        </section>

        <!-- 关于 -->
        <section class="pane ${tab === 'about' ? '' : 'hidden'}" data-pane="about">
          <div class="pane-head"><div class="ico">${ICON.info}</div><div><h3>关于 MetaStream</h3><p>软件版本、运行环境、SQLite 数据库与目录分类信息。</p></div></div>
          <div id="aboutContent"><div class="hint">正在加载版本与数据库信息…</div></div>
        </section>
      </div>
    </div>`;

    /* ----- tabs ----- */
    let stopLogCenter = null, stopAutoPlanCenter = null;
    if (window.MSLogCenter && $('#logCenterHost')) {
      stopLogCenter = window.MSLogCenter.mount($('#logCenterHost'), api, toast);
    }
    if (window.MSAutoPlan && $('#autoPlanHost')) {
      $('#autoPlanHost').innerHTML = window.MSAutoPlan.html(false);
      stopAutoPlanCenter = window.MSAutoPlan.mount($('#autoPlanHost'), api, toast, S.meta || {});
    }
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
    function syncAppearanceUI() {
      const cur = S.ui || {};
      const bgColor = (cur.bgColor || '').toLowerCase();
      const bgImage = cur.bgImage || '';
      const hex = $('#accentHex'); if (hex) hex.textContent = (cur.accent || '').toLowerCase();
      view.querySelectorAll('#accents .swatch[data-accent]').forEach((s) => s.classList.toggle('active', s.dataset.accent.toLowerCase() === (cur.accent || '').toLowerCase()));
      view.querySelectorAll('#bgColors [data-bgcolor]').forEach((b) => b.classList.toggle('active', (b.dataset.bgcolor || '').toLowerCase() === bgColor));
      const bgHex = $('#bgColorHex'); if (bgHex) bgHex.textContent = bgColor ? bgColor.toUpperCase() : '默认';
      const bgInput = $('#customBgColor'); if (bgInput && bgColor) bgInput.value = bgColor;
      const prev = $('#bgPreview');
      if (prev) {
        prev.classList.toggle('has', !!bgImage);
        prev.style.backgroundImage = bgImage ? `url('/api/ui/background?v=${encodeURIComponent(bgImage)}')` : '';
        prev.textContent = bgImage ? '' : '未设置背景图';
      }
      const rm = $('#bgRemoveBtn'); if (rm) rm.disabled = !bgImage;
      const up = $('#bgUploadBtn'); if (up) up.innerHTML = `${ICON.image} ${bgImage ? '更换背景图' : '上传背景图'}`;
      const badge = $('#bgGlassBadge');
      if (badge) badge.innerHTML = bgImage ? `<span class="badge accent">${ICON.check} 液态玻璃已启用</span>` : '';
      updateThemeIcon();
    }
    async function saveUI(ui) {
      try {
        await applyAndSaveUI(ui);
        syncAppearanceUI();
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
    view.querySelectorAll('#bgColors [data-bgcolor]').forEach((btn) => btn.addEventListener('click', () => {
      saveUI({ bgColor: btn.dataset.bgcolor || '' });
    }));
    const customBgColor = $('#customBgColor');
    if (customBgColor) {
      customBgColor.addEventListener('input', () => {
        applyUI({ bgColor: customBgColor.value });
        const hex = $('#bgColorHex'); if (hex) hex.textContent = customBgColor.value.toUpperCase();
      });
      customBgColor.addEventListener('change', () => { saveUI({ bgColor: customBgColor.value }); });
    }
    const bgColorReset = $('#bgColorReset');
    if (bgColorReset) bgColorReset.addEventListener('click', () => { saveUI({ bgColor: '' }); });
    const bgFile = $('#bgFile');
    const bgUploadBtn = $('#bgUploadBtn');
    if (bgUploadBtn && bgFile) {
      bgUploadBtn.addEventListener('click', () => bgFile.click());
      bgFile.addEventListener('change', async () => {
        const f = bgFile.files && bgFile.files[0];
        if (!f) return;
        bgUploadBtn.disabled = true;
        bgUploadBtn.textContent = '上传中…';
        try {
          await uploadBgImage(f);
          toast('背景图已上传，已切换为液态玻璃主题', 'ok');
        } catch (e) { toast(e.message || '上传失败', 'err'); }
        bgFile.value = '';
        bgUploadBtn.disabled = false;
        syncAppearanceUI();
      });
    }
    const bgRemoveBtn = $('#bgRemoveBtn');
    if (bgRemoveBtn) bgRemoveBtn.addEventListener('click', async () => {
      if (!(S.ui && S.ui.bgImage)) return;
      bgRemoveBtn.disabled = true;
      try {
        await removeBgImage();
        toast('已移除背景图，恢复正常皮肤', 'ok');
      } catch (e) { toast(e.message || '移除失败', 'err'); }
      syncAppearanceUI();
    });

    /* ----- 115 ----- */
    let qrActive = false, qrToken = 0;
    onLeave(() => { qrActive = false; qrToken++; });
    function paintChannels() {
      const box = $('#qrChannels');
      if (box) box.innerHTML = qrChannelsHTML();
    }
    // Load the full channel list from the server (and keep defaults as fallback).
    api('/api/115/qrcode/channels').then((res) => {
      if (res && Array.isArray(res.channels) && res.channels.length) {
        S.qrChannels = res.channels;
        paintChannels();
      }
    }).catch(() => {});
    function hideQRAfterLogin() {
      qrActive = false;
      qrToken++;
      const box = $('#qrBox');
      if (box) { box.innerHTML = ''; box.style.display = 'none'; }
      const sec = $('#qrSection');
      if (sec) sec.style.display = 'none';
    }
    function bindPan() {
      const body = $('#panBody');
      if (!body) return;
      body.onclick = async (e) => {
        const ch = e.target.closest('[data-channel]');
        if (ch) {
          S.qrChannel = ch.dataset.channel;
          paintChannels();
          startQR(S.qrChannel);
          return;
        }
        if (e.target.closest('#btnShowQR')) {
          const sec = $('#qrSection');
          if (sec) sec.style.display = '';
          const box = $('#qrBox');
          if (box && !box.innerHTML.trim()) box.innerHTML = qrBoxInnerHTML();
          toast('请选择扫码渠道并点击获取二维码', 'info', 2200);
          return;
        }
        const act = e.target.closest('[data-pan]');
        if (act) {
          const a = act.dataset.pan;
          if (a === 'refresh') {
            act.disabled = true;
            try {
              const res = await api('/api/115/account');
              S.boot.pan115.account = res.account;
              if (S.boot.pan115) S.boot.pan115.authExpired = res.stale ? !!res.authExpired : false;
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
            hideQRAfterLogin();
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
    async function startQR(app) {
      const my = ++qrToken;
      qrActive = false;
      const frame = $('#qrFrame'), status = $('#qrStatus'), btn = $('#btnQR');
      if (!frame || !status) return;
      const channel = app || S.qrChannel || 'wechatmini';
      S.qrChannel = channel;
      paintChannels();
      status.innerHTML = '<span class="dot"></span>正在获取二维码…';
      if (btn) btn.disabled = true;
      let s;
      try {
        s = await api('/api/115/qrcode/start', { method: 'POST', body: { app: channel } });
      } catch (err) {
        status.innerHTML = '<span class="dot bad"></span>' + esc(err.message);
        if (btn) btn.disabled = false;
        return;
      }
      if (my !== qrToken || !frame.isConnected) return;
      frame.innerHTML = `<img src="${esc(s.image)}&t=${Date.now()}" alt="115 登录二维码">`;
      status.innerHTML = '<span class="dot ok"></span>等待手机扫码…';
      if (btn) btn.disabled = false;
      qrActive = true;
      // 115 status API is a long-poll (up to ~30s): poll sequentially.
      while (qrActive && my === qrToken) {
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
          status.innerHTML = '<span class="dot ok"></span>登录成功，正在保存 Cookie 与账号信息…';
          await refreshBoot();
          hideQRAfterLogin();
          const body = $('#panBody');
          if (body) body.innerHTML = panBodyHTML();
          toast(res.cookieSaved ? '115 登录成功，Cookie 已保存' : '115 登录成功', 'ok', 2600);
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

    /* ----- Cue gateway ----- */
    async function saveCue() {
      const res = await api('/api/settings/cue', { method: 'POST', body: { baseUrl: $('#setCueBase').value.trim(), token: $('#setCueToken').value.trim() } });
      await refreshBoot();
      return res;
    }
    $('#btnCueSave').addEventListener('click', async () => {
      try {
        const res = await saveCue();
        $('#setCueToken').value = '';
        toast((res && res.message) || 'Cue 网关配置已保存', 'ok', 2800);
      } catch (e) { toast(e.message, 'err', 4000); }
    });

    /* ----- PanSou ----- */
    const panSouBody = () => ({ baseUrl: $('#setPanSouBase').value.trim(), token: $('#setPanSouToken').value.trim(), disabled: $('#setPanSouDisabled').checked });
    $('#btnPanSouSave').addEventListener('click', async () => {
      try {
        const res = await api('/api/settings/pansou', { method: 'POST', body: panSouBody() });
        await refreshBoot();
        $('#setPanSouToken').value = '';
        toast((res && res.message) || 'PanSou 配置已保存', 'ok', 2800);
      } catch (e) { toast(e.message, 'err', 4000); }
    });
    $('#btnPanSouTest').addEventListener('click', async () => {
      try {
        const res = await api('/api/settings/pansou/test', { method: 'POST', body: panSouBody() });
        toast((res && res.message) || 'PanSou 连接正常', 'ok', 2800);
      } catch (e) { toast(e.message, 'err', 4000); }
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
        encoder: $('#setPlEncoder').value, quality: $('#setPlQuality').value,
        strmDir: $('#setPlStrm').value.trim(), cacheDir: $('#setPlCache').value.trim(), publicUrl: $('#setPlPublic').value.trim(),
        directFallback: $('#setPlDirectFallback') ? $('#setPlDirectFallback').checked : false,
      };
      await api('/api/settings/play', { method: 'POST', body });
      if ($('#setPlSubKey')) await api('/api/subtitle/config', { method: 'POST', body: { apiKey: $('#setPlSubKey').value.trim() } });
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

    /* ----- BT indexers ----- */
    const ixPane = $('[data-pane="indexers"]');
    async function loadIndexers() {
      if (!ixPane) return;
      const box = ixPane.querySelector('#ixList');
      const count = ixPane.querySelector('#ixCount');
      try {
        const res = await api('/api/indexers');
        const list = res.indexers || [];
        if (count) count.textContent = list.length ? `${list.length} 个` : '';
        box.innerHTML = list.length ? list.map((ix) => `<div class="kv-line" style="gap:10px;flex-wrap:wrap;padding:8px 0;border-bottom:1px solid var(--border)">
          <span class="badge ${ix.enabled ? 'ok' : ''}">${ix.enabled ? '已启用' : '已停用'}</span>
          <b>${esc(ix.name)}</b><code style="word-break:break-all">${esc(ix.baseUrl)}</code>
          <span class="hint">${ix.hasKey ? '已保存 Key' : '无 Key'}</span>
          <span style="display:inline-flex;gap:6px;margin-left:auto">
            <button class="btn sm" data-ix-test="${esc(ix.id)}">测试</button>
            <button class="btn sm" data-ix-toggle="${esc(ix.id)}">${ix.enabled ? '停用' : '启用'}</button>
            <button class="btn sm danger" data-ix-del="${esc(ix.id)}">删除</button>
          </span></div>`).join('') : '<div class="hint">尚未添加索引器，添加后 BT 磁力结果会出现在查找结果里。可以添加任意多个：Prowlarr、Jackett、任意 Torznab 站点各加一条即可。</div>';
        box._ixList = list;
      } catch (e) { box.innerHTML = `<div class="hint">${esc(e.message)}</div>`; }
    }
    if (ixPane) {
      loadIndexers();
    }
    const ixAddBtn = $('#btnIxAdd');
    if (ixAddBtn) ixAddBtn.addEventListener('click', async () => {
      const box = $('#ixResult');
      try {
        const res = await api('/api/indexers', { method: 'POST', body: { name: $('#ixName').value.trim(), baseUrl: $('#ixBase').value.trim(), apiKey: $('#ixKey').value.trim() } });
        box.innerHTML = `<span class="test-result ok">已保存：${esc(res.indexer && res.indexer.name || '')}</span>`;
        $('#ixName').value = ''; $('#ixBase').value = ''; $('#ixKey').value = '';
        await loadIndexers();
      } catch (e) { box.innerHTML = `<span class="test-result err">${esc(e.message)}</span>`; }
    });
    const ixTestBtn = $('#btnIxTest');
    if (ixTestBtn) ixTestBtn.addEventListener('click', async (e) => {
      const btn = e.currentTarget;
      const box = $('#ixResult');
      btn.disabled = true;
      box.innerHTML = '<span class="test-result">正在测试连接…</span>';
      try {
        const res = await api('/api/indexers/test', { method: 'POST', body: { baseUrl: $('#ixBase').value.trim(), apiKey: $('#ixKey').value.trim() } });
        box.innerHTML = res.ok ? `<span class="test-result ok">${esc(res.message || '连接成功')}</span>` : `<span class="test-result err">${esc(res.error || '连接失败')}</span>`;
      } catch (err) { box.innerHTML = `<span class="test-result err">${esc(err.message)}</span>`; }
      btn.disabled = false;
    });
    if (ixPane) ixPane.addEventListener('click', async (e) => {
      const del = e.target.closest('[data-ix-del]');
      if (del) {
        if (!confirm('确定删除这个索引器？')) return;
        try { await api('/api/indexers/' + encodeURIComponent(del.getAttribute('data-ix-del')), { method: 'DELETE' }); await loadIndexers(); }
        catch (err) { toast(err.message, 'err'); }
        return;
      }
      const tbtn = e.target.closest('[data-ix-test]');
      if (tbtn) {
        const ix = ((ixPane.querySelector('#ixList') || {})._ixList || []).find((x) => x.id === tbtn.getAttribute('data-ix-test'));
        const box = $('#ixResult');
        tbtn.disabled = true;
        box.innerHTML = `<span class="test-result">正在测试 ${esc(ix ? ix.name : '')} …</span>`;
        try {
          const res = await api('/api/indexers/test', { method: 'POST', body: { id: ix && ix.id, baseUrl: ix && ix.baseUrl } });
          box.innerHTML = res.ok ? `<span class="test-result ok">${esc((ix ? ix.name + '：' : '') + (res.message || '连接成功'))}</span>` : `<span class="test-result err">${esc(res.error || '连接失败')}</span>`;
        } catch (err) { box.innerHTML = `<span class="test-result err">${esc(err.message)}</span>`; }
        tbtn.disabled = false;
        return;
      }
      const tog = e.target.closest('[data-ix-toggle]');
      if (tog) {
        const ix = ((ixPane.querySelector('#ixList') || {})._ixList || []).find((x) => x.id === tog.getAttribute('data-ix-toggle'));
        if (!ix) return;
        try {
          await api('/api/indexers', { method: 'POST', body: { id: ix.id, name: ix.name, baseUrl: ix.baseUrl, enabled: !ix.enabled } });
          await loadIndexers();
        } catch (err) { toast(err.message, 'err'); }
      }
    });

    /* ----- notifications ----- */
    const nfSaveBtn = $('#btnNfSave');
    if (nfSaveBtn) nfSaveBtn.addEventListener('click', async () => {
      const box = $('#nfResult');
      try {
        const templates = {};
        (nf.events || []).forEach((ev) => {
          const ta = $(`#nfTpl-${ev.event}`);
          if (ta) templates[ev.event] = ta.value;
        });
        const res = await api('/api/settings/notify', { method: 'POST', body: {
          enabled: $('#setNfEnabled').checked,
          webhookUrl: $('#setNfWebhook').value.trim(),
          telegramToken: $('#setNfTgToken').value.trim(),
          telegramChat: $('#setNfTgChat').value.trim(),
          serverChanKey: $('#setNfScKey').value.trim(),
          barkKey: $('#setNfBarkKey').value.trim(),
          barkServer: $('#setNfBarkServer').value.trim(),
          templates,
        } });
        if (res.notify) S.boot.notify = res.notify;
        $('#setNfTgToken').value = ''; $('#setNfScKey').value = ''; $('#setNfBarkKey').value = '';
        box.innerHTML = '<span class="test-result ok">已保存</span>';
        toast('通知设置已保存', 'ok', 2400);
      } catch (e) { box.innerHTML = `<span class="test-result err">${esc(e.message)}</span>`; }
    });
    const nfTestBtn = $('#btnNfTest');
    if (nfTestBtn) nfTestBtn.addEventListener('click', async () => {
      const box = $('#nfResult');
      try {
        const res = await api('/api/settings/notify/test', { method: 'POST', body: {} });
        box.innerHTML = res.ok ? `<span class="test-result ok">${esc(res.message || '已发送')}</span>` : `<span class="test-result err">${esc(res.error || '发送失败')}</span>`;
      } catch (e) { box.innerHTML = `<span class="test-result err">${esc(e.message)}</span>`; }
    });
    const nfPane = $('[data-pane="notify"]');
    if (nfPane) nfPane.addEventListener('click', (e) => {
      const rst = e.target.closest('[data-nf-reset]');
      if (!rst) return;
      const ev = rst.getAttribute('data-nf-reset');
      const ta = $(`#nfTpl-${ev}`);
      if (ta && nf.templateDefaults && nf.templateDefaults[ev] != null) {
        ta.value = nf.templateDefaults[ev];
        toast('已恢复默认模板，记得保存', 'ok', 2400);
      }
    });

    /* ----- backup restore & Trakt sync ----- */
    const backupFile = $('#backupFile');
    if (backupFile) backupFile.addEventListener('change', async (e) => {
      const f = e.target.files && e.target.files[0];
      const box = $('#backupResult');
      if (!f) return;
      if (!confirm(`确定用「${f.name}」恢复备份？\n\n现有配置与影视库会被备份内容整体替换，账号密码与个人观看进度不受影响。`)) { backupFile.value = ''; return; }
      box.textContent = '正在恢复…';
      try {
        const data = JSON.parse(await f.text());
        const res = await api('/api/backup/import', { method: 'POST', body: data });
        box.innerHTML = `<span class="test-result ok">${esc(res.message || '已恢复')}（影视库 ${res.library || 0} 条 · 订阅 ${res.subscriptions || 0} 条）</span>`;
        toast('备份已恢复，正在刷新…', 'ok', 2600);
        await refreshBoot();
      } catch (err) {
        box.innerHTML = `<span class="test-result err">恢复失败：${esc(err.message || String(err))}</span>`;
      }
      backupFile.value = '';
    });
    const traktBox = $('#traktBox');
    let traktPoll = null;
    const stopTraktPoll = () => { if (traktPoll) { clearTimeout(traktPoll); traktPoll = null; } };
    onLeave(stopTraktPoll);
    async function loadTrakt() {
      if (!traktBox) return;
      try {
        const st = await api('/api/trakt/status');
        $('#traktId').value = st.clientId || '';
        traktBox.innerHTML = st.connected
          ? `<span class="badge ok">已连接</span> 账号：<b>${esc(st.username || '（未知）')}</b>${st.expiresAt ? `<span class="hint"> · 令牌有效期至 ${esc(new Date(st.expiresAt * 1000).toLocaleString())}</span>` : ''}`
          : st.configured
            ? '<span class="badge warn">已配置应用凭据，尚未连接账号</span> 点击「连接 Trakt 账号」按提示在浏览器完成授权。'
            : '<span class="badge">未配置</span> 到 trakt.tv/oauth/applications 创建应用（Redirect URI 填 urn:ietf:wg:oauth:2.0:oob），把 Client ID / Secret 填到下方。';
      } catch (e) { traktBox.innerHTML = `<span class="test-result err">${esc(e.message)}</span>`; }
    }
    const btnTraktSave = $('#btnTraktSave');
    if (btnTraktSave) btnTraktSave.addEventListener('click', async () => {
      const msg = $('#traktMsg');
      try {
        await api('/api/trakt/config', { method: 'POST', body: { clientId: $('#traktId').value.trim(), clientSecret: $('#traktSecret').value.trim() } });
        $('#traktSecret').value = '';
        msg.textContent = '已保存应用凭据';
        await loadTrakt();
      } catch (e) { msg.textContent = e.message; }
    });
    const btnTraktAuth = $('#btnTraktAuth');
    if (btnTraktAuth) btnTraktAuth.addEventListener('click', async () => {
      const msg = $('#traktMsg'), dev = $('#traktDevice');
      stopTraktPoll();
      msg.textContent = '正在向 Trakt 申请设备码…';
      try {
        const res = await api('/api/trakt/device/start', { method: 'POST', body: {} });
        const d = res.device || {};
        dev.innerHTML = `请在浏览器打开 <a href="${esc(d.verification_url)}" target="_blank" rel="noreferrer"><b>${esc(d.verification_url)}</b></a> ，输入授权码 <b style="font-size:18px;letter-spacing:2px;color:var(--accent)">${esc(d.user_code)}</b>，完成后会自动连接。`;
        msg.textContent = '等待你在浏览器中确认授权…';
        const deadline = Date.now() + (Number(d.expires_in) || 600) * 1000;
        const interval = Math.max(5, Number(d.interval) || 5) * 1000;
        const tick = async () => {
          if (Date.now() > deadline) { msg.textContent = '授权码已过期，请重新点击「连接 Trakt 账号」'; return; }
          try {
            const r = await api('/api/trakt/device/poll', { method: 'POST', body: { deviceCode: d.device_code } });
            if (r && r.ok && !r.pending) {
              dev.innerHTML = '';
              msg.textContent = `连接成功：${r.username || ''}`;
              toast('Trakt 账号已连接', 'ok', 2800);
              await loadTrakt();
              return;
            }
          } catch (e) { msg.textContent = e.message; return; }
          traktPoll = setTimeout(tick, interval);
        };
        traktPoll = setTimeout(tick, interval);
      } catch (e) { msg.textContent = e.message; dev.innerHTML = ''; }
    });
    const btnTraktSync = $('#btnTraktSync');
    if (btnTraktSync) btnTraktSync.addEventListener('click', async (e) => {
      const btn = e.currentTarget, msg = $('#traktMsg');
      btn.disabled = true; msg.textContent = '正在同步…';
      try {
        const r = await api('/api/trakt/sync', { method: 'POST', body: {} });
        msg.textContent = r.message || '同步完成';
      } catch (err) { msg.textContent = err.message; }
      btn.disabled = false;
    });
    const btnTraktDisconnect = $('#btnTraktDisconnect');
    if (btnTraktDisconnect) btnTraktDisconnect.addEventListener('click', async () => {
      if (!confirm('确定断开 Trakt 账号？')) return;
      try {
        await api('/api/trakt/disconnect', { method: 'POST', body: {} });
        $('#traktMsg').textContent = '已断开';
        await loadTrakt();
      } catch (e) { $('#traktMsg').textContent = e.message; }
    });
    if (traktBox) loadTrakt();

    /* ----- content sieve ----- */
    const sieveSaveBtn = $('#btnSieveSave');
    if (sieveSaveBtn) sieveSaveBtn.addEventListener('click', async () => {
      try {
        const res = await api('/api/settings/sieve', {
          method: 'POST',
          body: {
            enabled: $('#setSieveEnabled').checked,
            mode: $('#setSieveMode').value,
            movieMinMB: Number($('#setSieveMovieMB').value) || 0,
            episodeMinMB: Number($('#setSieveEpisodeMB').value) || 0,
            minDurationSec: Number($('#setSieveDur').value) || 0,
            keywords: $('#setSieveKw').value.split(/[\n,，]/).map((x) => x.trim()).filter(Boolean),
          },
        });
        if (res.sieve) S.boot.sieve = res.sieve;
        $('#sieveResult').innerHTML = '<span class="test-result ok">已保存</span>';
        toast('内容筛选设置已保存', 'ok', 2600);
      } catch (e) { toast(e.message, 'err', 4200); }
    });

    /* ----- dirs & about ----- */
    $('#btnDirSave').addEventListener('click', async () => {
      try {
        const res = await api('/api/settings/library', { method: 'POST', body: { mount: $('#setDirMount').value.trim(), categoryMode: $('#setDirMode').value, strmDir: pl.strmDir } });
        await refreshBoot();
        $('#dirResult').innerHTML = `<span class="test-result ok">已保存：挂载目录 /${esc(res.mount)}</span>`;
        toast('目录与分类设置已保存，新转存立即生效', 'ok', 3000);
      } catch (e) { toast(e.message, 'err', 4200); }
    });
    $('#btnOrganizeStrm').addEventListener('click', async (e) => {
      const btn = e.currentTarget;
      btn.disabled = true;
      const old = btn.innerHTML;
      btn.innerHTML = '整理中…';
      try {
        const res = await api('/api/library/organize-strm', { method: 'POST', body: {} });
        $('#dirResult').innerHTML = `<span class="test-result ok">已整理 ${res.updated} 条 STRM → ${esc(res.root)}</span>`;
        toast(`已重新生成并分类 ${res.updated} 条 STRM`, 'ok', 3600);
      } catch (err) { toast(err.message, 'err', 4200); }
      btn.disabled = false; btn.innerHTML = old;
    });
    async function loadAbout() {
      const box = $('#aboutContent');
      if (!box) return;
      try {
        const [a, upd] = await Promise.all([
          api('/api/about'),
          api('/api/update').catch(() => null),
        ]);
        if (upd) { S.update = upd; paintUpdateBadge(); }
        const u = upd || {};
        const d = a.database || {};
        const cell = (k, v, sub) => `<div style="background:var(--panel-2);border:1px solid var(--border);border-radius:12px;padding:14px 16px"><div style="font-size:12px;color:var(--muted)">${esc(k)}</div><div style="font-size:17px;font-weight:700;margin-top:4px;word-break:break-all">${v}</div>${sub ? `<div style="font-size:12px;color:var(--muted);margin-top:5px;word-break:break-all;line-height:1.6">${sub}</div>` : ''}</div>`;
        const recRows = (a.recentTransfers || []).map((r) => `<div class="file-row" style="align-items:flex-start"><div style="flex:1;min-width:0"><div class="fn">${esc(r.title)} <span class="badge accent">${esc(r.category || (r.mediaType === 'tv' ? '电视剧' : '电影'))}</span></div><div class="fs" style="word-break:break-all">${esc(r.panPath || '')}</div></div><div style="font-size:12px;color:var(--muted);white-space:nowrap">${r.status === 'completed' ? '已完成' : r.status === 'failed' ? '失败' : '下载中'} · ${esc(String(r.createdAt || '').replace('T', ' ').slice(0, 19))}</div></div>`).join('');
        let updCard = '';
        if (upd) {
          const latest = u.latest || '';
          const checked = u.checkedAt ? String(u.checkedAt).replace('T', ' ').slice(0, 19) : '';
          const notes = u.notes ? `<div style="margin-top:10px;padding:12px 14px;background:var(--panel-2);border:1px solid var(--border);border-radius:12px;font-size:13px;line-height:1.75;white-space:pre-wrap;max-height:260px;overflow:auto">${esc(u.notes)}</div>` : '';
          updCard = `<div style="margin-bottom:16px;padding:16px 18px;border-radius:14px;border:1px solid ${u.hasUpdate ? 'var(--accent)' : 'var(--border)'};background:${u.hasUpdate ? 'color-mix(in srgb,var(--accent) 9%,var(--panel))' : 'var(--panel)'}">
            <div style="display:flex;align-items:center;gap:10px;flex-wrap:wrap">
              <div style="font-size:15px;font-weight:800">${u.hasUpdate ? `发现新版本 <span class="badge accent">${esc(latest)}</span>` : '版本已是最新'}</div>
              <span class="badge">当前 v${esc(a.version || '')}</span>
              ${checked ? `<span class="hint" style="margin:0">上次检查：${esc(checked)}</span>` : ''}
              ${u.publishedAt ? `<span class="hint" style="margin:0">发布于 ${esc(String(u.publishedAt).slice(0, 10))}</span>` : ''}
            </div>
            ${u.error ? `<div class="hint" style="color:var(--danger,#ff6b6b);margin-top:8px">检查失败：${esc(u.error)}</div>` : ''}
            ${notes}
            <div class="form-actions" style="margin-top:12px;align-items:center">
              ${u.hasUpdate && u.htmlUrl ? `<a class="btn primary" href="${esc(u.htmlUrl)}" target="_blank" rel="noreferrer">${ICON.download} 打开发布页下载</a>` : ''}
              <button class="btn" id="btnUpdateCheck">${ICON.refresh} 立即检查</button>
              <label style="display:inline-flex;align-items:center;gap:6px;font-size:12.5px;color:var(--muted);cursor:pointer"><input type="checkbox" id="chkUpdateAuto" ${u.checkEnabled ? 'checked' : ''} style="width:15px;height:15px"> 自动检查新版本（每 6 小时）</label>
            </div>
          </div>`;
        }
        box.innerHTML = `
          <div style="display:flex;align-items:center;gap:16px;padding:20px;background:var(--panel-2);border:1px solid var(--border);border-radius:14px;margin-bottom:16px">
            <div class="brand-mark" style="width:54px;height:54px;font-size:26px;border-radius:14px">M</div>
            <div style="flex:1;min-width:0"><div style="font-size:22px;font-weight:800">MetaStream <span class="badge accent" style="font-size:14px;padding:4px 10px">v${esc(a.version || '')}</span></div><div style="font-size:12.5px;color:var(--muted);margin-top:4px">115 网盘 302 影视中心 · MoviePilot 分类 · SQLite 数据库存储</div></div>
          </div>
          ${updCard}
          <div style="display:grid;grid-template-columns:repeat(auto-fit,minmax(230px,1fr));gap:12px">
            ${cell('软件版本', 'v' + esc(a.version || ''), esc((a.goVersion || '') + ' · ' + (a.platform || '')))}
            ${cell('SQLite 数据库', esc(d.engine || 'SQLite') + ' · ' + esc(d.journalMode || 'wal'), esc(d.path || '') + ' · ' + fmtSize(d.sizeBytes || 0))}
            ${cell('数据规模', (d.libraryCount || 0) + ' 部影片 · ' + (d.transferCount || 0) + ' 条转存记录', '配置、影视库与播放进度均保存在 SQLite（meta.db）中')}
            ${cell('目录与挂载', '/' + esc(a.mount || 'MetaStream'), (a.categoryMode === 'flat' ? '平铺目录' : 'MoviePilot 分类目录') + ' · STRM：' + esc(a.strmDir || ''))}
          </div>
          <div class="form-actions" style="margin-top:16px">
            <a class="btn primary" href="${esc(a.repo || '#')}" target="_blank" rel="noreferrer">${ICON.link} GitHub 项目主页</a>
            <a class="btn" href="${esc(a.moviePilot || '#')}" target="_blank" rel="noreferrer">${ICON.clapper} 分类规则参考 MoviePilot</a>
            <button class="btn" id="btnAboutRefresh">${ICON.refresh} 刷新信息</button>
          </div>
          <hr class="hr">
          <div class="fb-title" style="font-size:12.5px;font-weight:700;margin-bottom:8px">最近转存记录（存于 SQLite）</div>
          ${recRows || '<div class="hint">暂无转存记录</div>'}
          <hr class="hr">
          <div class="kv-line" style="margin-bottom:0">开源参考：分类规则基于 MoviePilot 默认 <code>category.yaml</code>。版本号在每次执行镜像打包/发布脚本时自动递增。</div>
        `;
        const rf = $('#btnAboutRefresh');
        if (rf) rf.addEventListener('click', loadAbout);
        const uc = $('#btnUpdateCheck');
        if (uc) uc.addEventListener('click', async () => {
          const old = uc.innerHTML;
          uc.disabled = true; uc.innerHTML = '检查中…';
          try {
            const res = await api('/api/update/check', { method: 'POST', body: {} });
            S.update = res; paintUpdateBadge();
            toast(res.hasUpdate ? `发现新版本 ${res.latest}` : (res.error ? '检查失败：' + res.error : '当前已是最新版本'), res.hasUpdate ? 'ok' : (res.error ? 'err' : 'info'), 3200);
            loadAbout();
          } catch (err) { toast(err.message, 'err'); uc.disabled = false; uc.innerHTML = old; }
        });
        const ua = $('#chkUpdateAuto');
        if (ua) ua.addEventListener('change', async () => {
          try {
            await api('/api/settings/update', { method: 'POST', body: { enabled: ua.checked } });
            toast(ua.checked ? '已开启自动检查新版本' : '已关闭自动检查新版本', 'ok', 2400);
          } catch (err) { ua.checked = !ua.checked; toast(err.message, 'err'); }
        });
      } catch (e) {
        box.innerHTML = `<div class="hint" style="color:var(--err,#ff6b6b)">加载关于信息失败：${esc(e.message)}</div>`;
      }
    }
    loadAbout();

    /* ----- security ----- */
    $('#btnPwSave').addEventListener('click', async () => {
      const oldPw = $('#setPwOld').value, newPw = $('#setPwNew').value, newPw2 = $('#setPwNew2').value;
      const box = $('#pwResult');
      if (newPw !== newPw2) { box.innerHTML = '<span class="test-result err">两次新密码不一致</span>'; return; }
      try {
        await api('/api/auth/password', { method: 'POST', body: { oldPassword: oldPw, newPassword: newPw } });
        $('#setPwOld').value = ''; $('#setPwNew').value = ''; $('#setPwNew2').value = '';
        box.innerHTML = '<span class="test-result ok">访问密码已修改</span>';
        toast('访问密码已修改，其它设备的登录已失效', 'ok', 3200);
      } catch (e) { box.innerHTML = `<span class="test-result err">${esc(e.message)}</span>`; }
    });
    $('#btnPwLogout').addEventListener('click', async () => {
      if (!confirm('确定退出当前登录？')) return;
      try { await api('/api/auth/logout', { method: 'POST', body: {} }); } catch (e) {}
      S.boot = null; S.auth = { configured: true, authenticated: false, user: null };
      leaveView();
      renderAuthScreen(false);
    });

    /* ----- own playback preference (admin) ----- */
    const myPlayBtn = $('#btnMyPlaySave');
    if (myPlayBtn) myPlayBtn.addEventListener('click', async () => {
      const box = $('#myPlayResult');
      try {
        const res = await api('/api/auth/prefs', { method: 'POST', body: { playMode: $('#setMyPlayMode').value } });
        if (res.user) S.auth.user = res.user;
        if (box) box.innerHTML = '<span class="test-result ok">已保存</span>';
        toast('默认播放方式已保存', 'ok', 2200);
      } catch (e) { if (box) box.innerHTML = `<span class="test-result err">${esc(e.message)}</span>`; toast(e.message, 'err'); }
    });

    /* ----- account management ----- */
    bindAccountsPane(view);

    onLeave(() => { view.onclick = null; if (stopLogCenter) stopLogCenter(); if (stopAutoPlanCenter) stopAutoPlanCenter(); });
  }

  /* ============================================================
     Accounts management & personal settings
     ============================================================ */
  const ACC_PAD2 = (n) => String(n).padStart(2, '0');
  const accDateVal = (v) => {
    const d = new Date(v);
    if (!v || isNaN(d.getTime()) || d.getFullYear() < 1971) return '';
    return `${d.getFullYear()}-${ACC_PAD2(d.getMonth() + 1)}-${ACC_PAD2(d.getDate())}`;
  };
  const accOneYearLater = () => {
    const d = new Date();
    d.setFullYear(d.getFullYear() + 1);
    return `${d.getFullYear()}-${ACC_PAD2(d.getMonth() + 1)}-${ACC_PAD2(d.getDate())}`;
  };

  function accSwitchHTML(cls, uid, checked, disabled, label, title) {
    return `<label class="ui-switch${disabled ? ' is-disabled' : ''}" title="${esc(title)}"><input type="checkbox" class="${cls}" data-uid="${esc(uid)}" ${checked ? 'checked' : ''} ${disabled ? 'disabled' : ''}><span class="ui-track"></span><span class="ui-text">${label}</span></label>`;
  }

  function accRowHTML(u) {
    const isAdminU = u.role === 'admin';
    const isGuest = u.role === 'guest';
    const canEdit = !u.isSelf && !isAdminU && !isGuest;
    const canPickMode = canEdit && u.allow302 && u.allowRelay;
    const initial = (u.username || '?').slice(0, 1).toUpperCase();
    const neverExp = !!(u.neverExpires || isAdminU);
    const lastSeen = u.lastLoginAt && !/^0001-/.test(String(u.lastLoginAt)) ? ' · 最近登录 ' + esc(fmtDate(u.lastLoginAt)) : ' · 从未登录';
    return `<div class="acc-row${u.disabled ? ' is-off' : ''}" data-uid="${esc(u.id)}">
      <div class="acc-row-top">
        <div class="acc-avatar">${esc(initial)}</div>
        <div class="acc-who">
          <div class="acc-name">${esc(u.username)}
            ${u.isSelf ? '<span class="badge accent">当前账号</span>' : ''}
            ${u.disabled ? '<span class="badge warn">已停用</span>' : ''}
            ${u.expired ? '<span class="badge danger">已到期</span>' : ''}
          </div>
          <div class="acc-meta">创建 ${esc(fmtDate(u.createdAt))}${lastSeen}</div>
        </div>
        <div class="acc-top-right">
          <span class="acc-label">角色</span>
          <select class="select acc-role" data-uid="${esc(u.id)}" data-role="${esc(u.role)}" ${u.isSelf ? 'disabled' : ''}>
            ${[['admin', '管理员'], ['member', '成员'], ['guest', '访客']].map(([k, l]) => `<option value="${k}" ${u.role === k ? 'selected' : ''}>${l}</option>`).join('')}
          </select>
        </div>
      </div>
      <div class="acc-row-mid">
        <div class="acc-perms">
          ${accSwitchHTML('acc-canadd', u.id, u.canAdd, !canEdit, '添加 / 转存', '成员可查找资源并转存 / 云下载；管理员恒允许；访客不可用')}
          ${accSwitchHTML('acc-allow302', u.id, u.allow302, !canEdit, '302 直连', '成员可经 115 CDN 302 直连播放；管理员恒允许；访客不可用')}
          ${accSwitchHTML('acc-relay', u.id, u.allowRelay, !canEdit, 'NAS 转发', '成员可经 NAS 转发播放（proxy / 转封装 / 转码）；管理员恒允许；访客不可用')}
        </div>
        ${neverExp
          ? '<span class="acc-never">' + ICON.check + ' 永不过期</span>'
          : `<span class="acc-exp"><span class="acc-label">到期</span><input type="date" class="input acc-exp" data-uid="${esc(u.id)}" value="${accDateVal(u.expireAt)}" ${u.isSelf ? 'disabled' : ''}></span>`}
        ${canPickMode ? `<select class="select acc-playmode" data-uid="${esc(u.id)}" title="默认起播方式">
            <option value="302" ${u.playMode !== 'relay' ? 'selected' : ''}>默认 302</option>
            <option value="relay" ${u.playMode === 'relay' ? 'selected' : ''}>默认 NAS 转发</option>
          </select>` : ''}
        <div class="acc-row-actions">
          <button class="btn sm" data-acc-pw="${esc(u.id)}">重置密码</button>
          ${u.isSelf ? '' : `<button class="btn sm" data-acc-toggle="${esc(u.id)}" data-disabled="${u.disabled ? 1 : 0}">${u.disabled ? '启用' : '停用'}</button>`}
          ${u.isSelf ? '' : `<button class="btn sm danger" data-acc-del="${esc(u.id)}" data-name="${esc(u.username)}">删除</button>`}
        </div>
      </div>
    </div>`;
  }

  function accountsRowsHTML(users) {
    return (users || []).map(accRowHTML).join('') || '<div class="hint">暂无账号</div>';
  }

  function accountsPaneHTML(data) {
    const oneYearLater = accOneYearLater();
    return `<div class="acc-new">
      <div class="acc-new-title">新建账号</div>
      <div class="acc-new-grid">
        <div class="field"><label>用户名</label><input class="input" id="accNewUser" placeholder="2–32 位字母/数字/中文" autocomplete="off"></div>
        <div class="field"><label>初始密码</label><input class="input" id="accNewPw" type="password" placeholder="4–64 位" autocomplete="new-password"></div>
        <div class="field"><label>角色</label><select class="select" id="accNewRole">
          <option value="member">成员（按下方开关授权）</option>
          <option value="guest">访客（仅浏览，不能播放）</option>
          <option value="admin">管理员（全部权限，永不过期）</option>
        </select></div>
        <div class="field" id="accNewExpireField"><label>到期时间</label><input class="input" id="accNewExpire" type="date" value="${oneYearLater}"></div>
        <div class="acc-new-hint" id="accNewExpireHint" style="display:none">管理员账号永不过期，无需设置到期时间</div>
      </div>
      <div class="acc-new-perms">
        ${[['accNewAdd', '允许添加 / 转存资源', '成员可查找资源并转存 / 云下载'], ['accNew302', '允许 302 直连播放', '成员可经 115 CDN 302 直连播放（观看必勾）'], ['accNewRelay', '允许 NAS 转发', '成员可经 NAS 转发播放（proxy / 转封装 / 转码）']].map(([id, label, title]) => `<label class="ui-switch" title="${title}"><input type="checkbox" id="${id}"${id === 'accNewAdd' ? ' checked' : ''}><span class="ui-track"></span><span class="ui-text">${label}</span></label>`).join('')}
        <span style="flex:1"></span>
        <button class="btn sm primary" id="accCreate">${ICON.check} 创建账号</button>
      </div>
      <div class="hint" style="margin-top:10px">管理员账号永不过期；成员与访客必须设置到期时间，到期后禁止登录且已有会话立即失效。成员必须在「允许 302 直连 / 允许 NAS 转发」中至少开启一项才能播放；管理员与访客权限固定。非管理员的播放方式在「个人设置」中只读显示。至少保留一个启用状态的管理员，且不能停用或删除当前登录账号。</div>
    </div>
    <div class="acc-rows" id="accRows">${accountsRowsHTML((data && data.users) || [])}</div>`;
  }

  function bindAccountsPane(view) {
    const pane = view.querySelector('[data-pane="accounts"]');
    if (!pane) return;
    let alive = true;
    onLeave(() => { alive = false; });
    const rowsHost = pane.querySelector('#accRows');
    const refresh = async () => {
      try {
        const data = await api('/api/accounts');
        if (!alive || !rowsHost || !rowsHost.isConnected) return;
        rowsHost.innerHTML = accountsRowsHTML(data.users || []);
      } catch (e) {}
    };
    const patch = async (id, body, okMsg) => {
      try {
        await api('/api/accounts/' + encodeURIComponent(id), { method: 'PATCH', body });
        toast(okMsg || '已保存', 'ok', 1800);
      } catch (e) {
        toast(e.message || '保存失败', 'err', 4200);
      }
      await refresh();
    };
    const newRole = pane.querySelector('#accNewRole');
    const newExp = pane.querySelector('#accNewExpire');
    const newExpField = pane.querySelector('#accNewExpireField');
    const newExpHint = pane.querySelector('#accNewExpireHint');
    const newPermEls = ['#accNewAdd', '#accNew302', '#accNewRelay'].map((s) => pane.querySelector(s));
    const syncNewForm = (roleChanged) => {
      const role = newRole ? newRole.value : 'member';
      const admin = role === 'admin';
      const guest = role === 'guest';
      if (newExpField) newExpField.style.display = admin ? 'none' : '';
      if (newExpHint) newExpHint.style.display = admin ? '' : 'none';
      newPermEls.forEach((el, i) => {
        if (!el) return;
        if (admin) { el.checked = true; el.disabled = true; }
        else if (guest) { el.checked = false; el.disabled = true; }
        else {
          el.disabled = false;
          if (roleChanged) el.checked = i === 0; // 成员默认仅开启「添加 / 转存」
        }
        const box = el.closest('.ui-switch');
        if (box) box.classList.toggle('is-disabled', el.disabled);
      });
    };
    if (newRole) newRole.addEventListener('change', () => syncNewForm(true));
    syncNewForm(false);
    const createBtn = pane.querySelector('#accCreate');
    if (createBtn) createBtn.addEventListener('click', async () => {
      const username = (pane.querySelector('#accNewUser').value || '').trim();
      const password = pane.querySelector('#accNewPw').value || '';
      const role = newRole ? newRole.value : 'member';
      const expireAt = newExp ? (newExp.value || '') : '';
      if (!username || !password) { toast('请填写用户名和初始密码', 'err'); return; }
      if (role !== 'admin' && !expireAt) { toast('请设置账号到期时间', 'err'); return; }
      const body = {
        username, password, role, canAdd: pane.querySelector('#accNewAdd').checked,
        allow302: pane.querySelector('#accNew302').checked, allowRelay: pane.querySelector('#accNewRelay').checked,
      };
      if (role !== 'admin') body.expireAt = expireAt;
      createBtn.disabled = true;
      try {
        await api('/api/accounts', { method: 'POST', body });
        toast('账号已创建：' + username, 'ok', 2400);
        pane.querySelector('#accNewUser').value = '';
        pane.querySelector('#accNewPw').value = '';
        await refresh();
      } catch (e) { toast(e.message || '创建失败', 'err', 4200); }
      createBtn.disabled = false;
    });
    pane.addEventListener('change', (e) => {
      const t = e.target;
      if (t.classList.contains('acc-role')) {
        const uid = t.dataset.uid;
        const prev = t.dataset.role || '';
        const next = t.value;
        t.dataset.role = next;
        if (prev === 'admin' && next !== 'admin') {
          const v = prompt('该账号将不再是管理员，请设置到期时间（YYYY-MM-DD）：', accOneYearLater());
          if (!v) { t.value = prev; t.dataset.role = prev; return; }
          patch(uid, { role: next, expireAt: v }, '角色已更新');
          return;
        }
        patch(uid, { role: next }, '角色已更新');
        return;
      }
      if (t.classList.contains('acc-canadd')) { patch(t.dataset.uid, { canAdd: t.checked }, '权限已更新'); return; }
      if (t.classList.contains('acc-allow302')) { patch(t.dataset.uid, { allow302: t.checked }, '权限已更新'); return; }
      if (t.classList.contains('acc-relay')) { patch(t.dataset.uid, { allowRelay: t.checked }, '权限已更新'); return; }
      if (t.classList.contains('acc-exp')) {
        if (!t.value) { toast('请设置账号到期时间', 'err'); refresh(); return; }
        patch(t.dataset.uid, { expireAt: t.value }, '到期时间已更新');
        return;
      }
      if (t.classList.contains('acc-playmode')) { patch(t.dataset.uid, { playMode: t.value }, '默认播放方式已更新'); }
    });
    pane.addEventListener('click', async (e) => {
      const pwBtn = e.target.closest('[data-acc-pw]');
      if (pwBtn) {
        const np = prompt('输入新密码（4–64 位）：');
        if (!np) return;
        await patch(pwBtn.dataset.accPw, { password: np }, '密码已重置，该账号其它登录已失效');
        return;
      }
      const tg = e.target.closest('[data-acc-toggle]');
      if (tg) { await patch(tg.dataset.accToggle, { disabled: tg.dataset.disabled !== '1' }, tg.dataset.disabled === '1' ? '账号已启用' : '账号已停用'); return; }
      const dl = e.target.closest('[data-acc-del]');
      if (dl) {
        if (!confirm('确定删除账号「' + (dl.dataset.name || '') + '」？该账号会立即失效，历史数据不受影响。')) return;
        try { await api('/api/accounts/' + encodeURIComponent(dl.dataset.accDel), { method: 'DELETE' }); toast('账号已删除', 'ok', 2200); }
        catch (err) { toast(err.message || '删除失败', 'err', 4200); }
        await refresh();
      }
    });
  }

  function renderProfileSettings(view) {
    const u = authUser();
    const bool = (v) => (v ? '是' : '否');
    view.innerHTML = `<div class="settings-layout fade-in">
      <aside class="settings-nav" id="setNav"><button data-tab="profile" class="active">${ICON.shield}<span>个人设置</span></button></aside>
      <div class="settings-panes">
        <section class="pane">
          <div class="pane-head"><div class="ico">${ICON.shield}</div><div><h3>我的账号</h3><p>当前登录账号与权限由管理员分配；后台配置仅管理员可见。</p></div></div>
          <div style="padding:14px;border:1px solid var(--border);border-radius:12px;background:var(--panel-2);margin-bottom:14px">
            <div style="font-weight:700;font-size:16px;margin-bottom:8px">${esc(u.username || '')} <span class="badge accent">${esc(ROLE_LABEL[u.role] || '')}</span></div>
            <div class="kv-line">浏览影视库与发现页：<b>${bool(true)}</b></div>
            <div class="kv-line">播放视频：<b>${u.canPlay ? '是' : '否（未授权播放）'}</b></div>
            <div class="kv-line">302 直连播放：<b>${u.canDirect ? '允许' : '不允许'}</b></div>
            <div class="kv-line">NAS 转发播放：<b>${u.canRelay ? '允许' : '不允许'}</b></div>
            <div class="kv-line">默认播放方式：<b>${u.playMode === 'relay' ? 'NAS 转发' : '302 直连'}</b></div>
            <div class="kv-line">添加 / 转存资源：<b>${u.canAdd ? '是' : '否'}</b></div>
            <div class="kv-line">账号到期时间：<b>${u.neverExpires ? '永不过期（管理员）' : (u.expireAt ? esc(fmtDate(u.expireAt)) : '—')}</b></div>
            <div class="kv-line" style="margin-bottom:0">后台配置与自动计划：<b>${u.isAdmin ? '是（管理员）' : '否（仅管理员可配置）'}</b></div>
          </div>
          <div style="padding:14px;border:1px solid var(--border);border-radius:12px;background:var(--panel-2);margin-bottom:14px">
            <div style="font-weight:700;margin-bottom:8px">播放权限（只读）</div>
            <div class="hint" style="line-height:1.8">播放权限与默认播放方式由管理员在「账号管理」中设置，普通账号不能自行修改。${u.canPlay ? '' : '当前账号尚未开通任何播放方式，请联系管理员开启「允许 302 直连」或「允许 NAS 转发」。'}</div>
          </div>
          <div style="padding:14px;border:1px solid var(--border);border-radius:12px;background:var(--panel-2)">
            <div style="font-weight:700;margin-bottom:8px">修改我的密码</div>
            <div class="form-grid">
              <div class="field"><label>当前密码</label><div class="input-wrap"><input class="input" id="pfPwOld" type="password" autocomplete="current-password"><button class="reveal" type="button" data-reveal="pfPwOld">${ICON.eye}</button></div></div><div></div>
              <div class="field"><label>新密码</label><div class="input-wrap"><input class="input" id="pfPwNew" type="password" placeholder="4–64 位新密码" autocomplete="new-password"><button class="reveal" type="button" data-reveal="pfPwNew">${ICON.eye}</button></div></div>
              <div class="field"><label>确认新密码</label><input class="input" id="pfPwNew2" type="password" autocomplete="new-password"></div>
            </div>
            <div class="form-actions">
              <button class="btn primary" id="pfPwSave">${ICON.check} 修改密码</button>
              <button class="btn ghost" id="pfLogout">${ICON.logout} 退出登录</button>
              <span id="pfPwResult"></span>
            </div>
            <div class="hint">修改密码后，其它设备上该账号的登录会失效；当前浏览器会保持登录。</div>
          </div>
        </section>
      </div>
    </div>`;
    view.querySelectorAll('[data-reveal]').forEach((b) => b.addEventListener('click', () => {
      const inp = document.getElementById(b.dataset.reveal);
      if (!inp) return;
      const show = inp.type === 'password';
      inp.type = show ? 'text' : 'password';
      b.innerHTML = show ? ICON.eyeOff : ICON.eye;
    }));
    view.querySelector('#pfPwSave').addEventListener('click', async () => {
      const oldPw = view.querySelector('#pfPwOld').value, np = view.querySelector('#pfPwNew').value, np2 = view.querySelector('#pfPwNew2').value;
      const box = view.querySelector('#pfPwResult');
      if (np !== np2) { box.innerHTML = '<span class="test-result err">两次新密码不一致</span>'; return; }
      try {
        const res = await api('/api/auth/password', { method: 'POST', body: { oldPassword: oldPw, newPassword: np } });
        if (res.user) S.auth.user = res.user;
        ['pfPwOld', 'pfPwNew', 'pfPwNew2'].forEach((id) => { const el = view.querySelector('#' + id); if (el) el.value = ''; });
        box.innerHTML = '<span class="test-result ok">密码已修改</span>';
        toast('密码已修改，其它设备上的该账号登录已失效', 'ok', 3000);
      } catch (e) { box.innerHTML = `<span class="test-result err">${esc(e.message)}</span>`; }
    });
    view.querySelector('#pfLogout').addEventListener('click', async () => {
      if (!confirm('确定退出当前登录？')) return;
      try { await api('/api/auth/logout', { method: 'POST', body: {} }); } catch (e) {}
      S.boot = null; S.auth = { configured: true, authenticated: false, user: null };
      leaveView();
      renderAuthScreen(true);
    });
  }

  /* ============================================================
     Auth gate & start
     ============================================================ */
  function onAuthRequired(setupRequired = false) {
    if (S.authScreen) return;
    leaveView();
    S.boot = null;
    S.auth = { configured: !setupRequired, authenticated: false };
    renderAuthScreen(!setupRequired);
  }

  function renderAuthScreen(expired = false) {
    const app = $('#app');
    const setup = !S.auth || !S.auth.configured;
    S.authScreen = true;
    app.innerHTML = `<div class="auth-page">
      <div class="auth-bg"></div>
      <div class="auth-card">
        <div class="auth-brand"><div class="brand-mark">M</div><div><div class="brand-name">MetaStream</div><div class="brand-sub" id="brandSub">115 影视 · v${esc((S.boot && S.boot.version) || '')}</div></div></div>
        <div class="auth-icon">${ICON.lock}</div>
        <h1>${setup ? '创建管理员账号' : '欢迎回来'}</h1>
        <p>${setup ? '首次使用需创建管理员账号，之后可在「账号管理」中为家人或朋友创建成员、访客账号并分配权限。' : (expired ? '登录状态已过期，请重新登录。' : '请输入账号与密码进入 MetaStream。')}</p>
        <form id="authForm" autocomplete="off">
          <div class="field"><label>${setup ? '管理员用户名' : '用户名'}</label>
            <input class="input" id="authUser" value="${setup ? 'admin' : ''}" placeholder="${setup ? '默认 admin' : '输入用户名'}" autocomplete="username">
          </div>
          <div class="field"><label>${setup ? '密码' : '密码'}</label>
            <div class="input-wrap"><input class="input" id="authPw" type="password" placeholder="${setup ? '设置 4–64 位密码' : '输入密码'}" autocomplete="${setup ? 'new-password' : 'current-password'}">
            <button class="reveal" type="button" id="authReveal">${ICON.eye}</button></div>
          </div>
          ${setup ? `<div class="field"><label>确认密码</label><input class="input" id="authPw2" type="password" placeholder="再次输入密码" autocomplete="new-password"></div>
          <div class="hint">首次创建的是管理员账号，永不过期；成员与访客账号由管理员在「账号与权限管理」中创建并设置到期时间。</div>` : ''}
          <div class="auth-err hidden" id="authErr"></div>
          <button class="btn primary lg" id="authSubmit" type="submit" style="width:100%;margin-top:6px">${setup ? '创建管理员并进入' : '登录'}</button>
        </form>
        <div class="auth-foot">${ICON.shield} ${setup ? '密码以 PBKDF2 加盐哈希保存在本地，会话签名有效期 30 天' : '账号由管理员在后台创建；会话 Cookie 有效期 30 天'}</div>
      </div>
    </div>`;
    const err = $('#authErr'), btn = $('#authSubmit'), pw = $('#authPw'), un = $('#authUser');
    $('#authReveal').addEventListener('click', (e) => {
      const show = pw.type === 'password';
      pw.type = show ? 'text' : 'password';
      e.currentTarget.innerHTML = show ? ICON.eyeOff : ICON.eye;
    });
    setTimeout(() => { (setup ? un : (un.value ? pw : un)).focus(); }, 80);
    $('#authForm').addEventListener('submit', async (e) => {
      e.preventDefault();
      const username = (un.value || '').trim();
      const val = pw.value;
      if (!username) { err.textContent = '请输入用户名'; err.classList.remove('hidden'); return; }
      if (!val) { err.textContent = '请输入密码'; err.classList.remove('hidden'); return; }
      if (setup) {
        const val2 = $('#authPw2').value;
        if (val !== val2) { err.textContent = '两次输入的密码不一致'; err.classList.remove('hidden'); return; }
      }
      btn.disabled = true; btn.textContent = setup ? '正在创建…' : '正在登录…';
      err.classList.add('hidden');
      try {
        const res = await api(setup ? '/api/auth/setup' : '/api/auth/login', { method: 'POST', body: setup ? { username, password: val } : { username, password: val } });
        S.authScreen = false;
        S.auth = { configured: true, authenticated: true, user: res.user || null };
        await bootApp();
      } catch (ex) {
        err.textContent = ex.message;
        err.classList.remove('hidden');
        btn.disabled = false;
        btn.textContent = setup ? '创建管理员并进入' : '登录';
        pw.select();
      }
    });
  }

  async function bootApp() {
    const app = $('#app');
    try {
      const [boot, meta] = await Promise.all([api('/api/bootstrap'), api('/api/meta')]);
      S.boot = boot; S.meta = meta;
      applyUI(boot.ui);
      scheduleSyncSystemBars();
      try {
        new MutationObserver(scheduleSyncSystemBars).observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme', 'class', 'data-device'] });
      } catch (e) {}
      renderShell();
      refreshUpdateNotice();
      window.addEventListener('hashchange', route);
      matchMedia('(prefers-color-scheme: dark)').addEventListener('change', () => {
        if (S.ui && S.ui.theme === 'system') applyUI(S.ui);
      });
      if (!location.hash || location.hash === '#' || location.hash === '#/') {
        const path = location.pathname.replace(/\/+$/, '');
        const ua = navigator.userAgent || '';
        let entry = '';
        if (path === '/tv') entry = 'tv';
        else if (path === '/m') entry = 'm';
        else if (/Android\s*TV|GoogleTV|Google TV|SMART-TV|SmartTV|Tizen|Web0S|webOS|BRAVIA|HUAWEI.?TV|MiTV|TV Bro|AFT[A-Z0-9]|HbbTV/i.test(ua)) entry = 'tv';
        else if (/Mobi|Android|iPhone|iPad|iPod/i.test(ua) && !/Windows NT/i.test(ua)) entry = 'm';
        const target = entry === 'tv' ? '#/tv' : entry === 'm' ? '#/m' : '#/discover';
        try { history.replaceState(null, '', location.pathname + location.search + target); }
        catch (e) { location.hash = target; }
      }
      await route();
    } catch (e) {
      app.innerHTML = `<div style="min-height:100vh;display:grid;place-items:center;padding:24px"><div class="empty-state" style="max-width:480px">${ICON.alert}<div class="t">无法连接后端服务</div><div class="d">${esc(e.message)}<br>请确认 meta.exe 正在运行，然后刷新页面。</div><button class="btn primary" onclick="location.reload()">重新加载</button></div></div>`;
    }
  }

  async function start() {
    const app = $('#app');
    app.innerHTML = `<div style="min-height:100vh;display:grid;place-items:center"><div style="display:flex;flex-direction:column;align-items:center;gap:14px"><div class="brand-mark" style="width:52px;height:52px;font-size:24px;border-radius:15px">M</div><div class="spinner"></div><div style="color:var(--muted);font-size:13px">正在加载 MetaStream…</div></div></div>`;
    try {
      S.auth = await api('/api/auth/status');
      if (S.auth && S.auth.ui) applyUI(S.auth.ui); // 登录页也跟随已保存的主题
      S.authScreen = false;
      if (!S.auth.configured) { renderAuthScreen(false); return; }
      if (!S.auth.authenticated) { renderAuthScreen(false); return; }
      await bootApp();
    } catch (e) {
      app.innerHTML = `<div style="min-height:100vh;display:grid;place-items:center;padding:24px"><div class="empty-state" style="max-width:480px">${ICON.alert}<div class="t">无法连接后端服务</div><div class="d">${esc(e.message)}<br>请确认 meta.exe 正在运行，然后刷新页面。</div><button class="btn primary" onclick="location.reload()">重新加载</button></div></div>`;
    }
  }

  /* ============================================================
     Shared API for device bundles (mobile.js / tv.js / player-core.js)
     ============================================================ */
  async function logoutToAuth() {
    try { await api('/api/auth/logout', { method: 'POST', body: {} }); } catch (e) {}
    S.boot = null; S.auth = { configured: true, authenticated: false, user: null }; S.authScreen = false;
    leaveView();
    renderAuthScreen(false);
  }

  window.MS = {
    shared: {
      api, esc, ICON, fmtTime, fmtSize, fmtDate, imgProxy, toast, copyText, go,
      emptyState, skeletonCards,
      onLeave: (fn) => onLeave(fn),
      S,
      get boot() { return S.boot; },
      applyUI, applyAndSaveUI, uploadBgImage, removeBgImage, BG_PRESETS, refreshBoot, tmdbConfigured, logout: logoutToAuth,
      MODE_LABEL, QLABEL, ENC_LABEL, candTypeLabel, probeDesc, audioDescOf,
    },
  };

  document.addEventListener('DOMContentLoaded', start);
})();
