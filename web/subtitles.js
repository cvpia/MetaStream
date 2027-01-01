/* ============================================================
   MetaStream 字幕核心（桌面 / 手机 / TV 三端共用）
   - 在线搜索：OpenSubtitles API（服务端代理与缓存）
   - 本地导入：支持 SRT / ASS / SSA / VTT（UTF-8 / GB18030 / UTF-16 自动识别）
   - 链接导入：支持字幕直链与 ZIP 压缩包
   - 播放对齐：fMP4 流重启（-ss）时自动换算字幕时间基准 + 手动延迟偏移
   ============================================================ */
(function () {
  'use strict';

  const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

  function b64ToU8(b64) {
    const bin = atob(String(b64 || ''));
    const u8 = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) u8[i] = bin.charCodeAt(i);
    return u8;
  }

  function decodeBytes(u8) {
    if (!(u8 instanceof Uint8Array)) u8 = new Uint8Array(u8 || 0);
    if (u8.length >= 2 && u8[0] === 0xFF && u8[1] === 0xFE) {
      try { return new TextDecoder('utf-16le').decode(u8.subarray(2)); } catch (e) {}
    }
    if (u8.length >= 2 && u8[0] === 0xFE && u8[1] === 0xFF) {
      try { return new TextDecoder('utf-16be').decode(u8.subarray(2)); } catch (e) {}
    }
    try { return new TextDecoder('utf-8', { fatal: true }).decode(u8); } catch (e) {}
    try { return new TextDecoder('gb18030').decode(u8); } catch (e) {}
    return new TextDecoder('utf-8').decode(u8);
  }

  function toSec(str) {
    if (!str) return 0;
    const m = String(str).trim().replace(',', '.').match(/(?:(\d+):)?(\d{1,2}):(\d{1,2})(?:\.(\d{1,3}))?/);
    if (!m) return 0;
    const h = m[1] ? Number(m[1]) : 0;
    const mm = Number(m[2]) || 0;
    const ss = Number(m[3]) || 0;
    let ms = m[4] || '0';
    // ASS centiseconds have 2 digits -> scale to ms; 1-digit tenths -> *100
    if (ms.length === 1) ms = ms + '00';
    else if (ms.length === 2) ms = ms + '0';
    return h * 3600 + mm * 60 + ss + Number(ms.slice(0, 3)) / 1000;
  }

  function fmtVttTime(s) {
    s = Math.max(0, Number(s) || 0);
    const h = Math.floor(s / 3600);
    const m = Math.floor((s % 3600) / 60);
    const ss = Math.floor(s % 60);
    const ms = Math.round((s - Math.floor(s)) * 1000);
    // handle rounding carry
    let extra = 0, msr = ms;
    if (msr >= 1000) { msr -= 1000; extra = 1; }
    const p2 = (n) => String(n).padStart(2, '0');
    return String(h).padStart(2, '0') + ':' + p2(m) + ':' + p2(ss + extra) + '.' + String(msr).padStart(3, '0');
  }

  function stripAssTags(t) {
    return String(t || '')
      .replace(/\{[^}]*\}/g, '')
      .replace(/\\N/g, '\n')
      .replace(/\\n/g, '\n')
      .replace(/\\h/g, ' ')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/[ \t]+\n/g, '\n')
      .trim();
  }

  function parseCues(raw, name) {
    raw = String(raw || '').replace(/\r\n/g, '\n').replace(/\r/g, '\n').replace(/^\uFEFF/, '');
    const ext = String(name || '').split('.').pop().toLowerCase();
    const isAss = ext === 'ass' || ext === 'ssa' || (/\[Events\]/i.test(raw) && /Dialogue:/.test(raw));
    const out = [];
    if (isAss) {
      const lines = raw.split('\n');
      let inEvents = false;
      let col = { start: 1, end: 2, text: 9 };
      for (const line of lines) {
        const t = line.trim();
        if (/^\[/.test(t)) { inEvents = /^\[Events\]/i.test(t); continue; }
        if (!inEvents) continue;
        if (/^Format\s*:/i.test(t)) {
          const cols = t.slice(t.indexOf(':') + 1).split(',').map((x) => x.trim().toLowerCase());
          const si = cols.indexOf('start'), ei = cols.indexOf('end'), ti = cols.indexOf('text');
          if (si >= 0) col.start = si;
          if (ei >= 0) col.end = ei;
          if (ti >= 0) col.text = ti;
          continue;
        }
        if (!/^Dialogue\s*:/i.test(t)) continue;
        const body = t.slice(t.indexOf(':') + 1);
        const parts = body.split(',');
        // Text is the last field; merge extra commas into it.
        const maxIdx = Math.max(col.start, col.end, col.text);
        while (parts.length <= maxIdx) parts.push('');
        if (col.text < parts.length - 1) {
          // merge trailing columns into text index only if text is last column
          const tail = parts.slice(col.text).join(',');
          parts.length = col.text + 1;
          parts[col.text] = tail;
        } else if (parts.length > maxIdx + 1 && col.text === maxIdx) {
          parts.length = col.text + 1;
        }
        const s = toSec(parts[col.start]), e = toSec(parts[col.end]);
        const text = stripAssTags(parts[col.text]);
        if (e > s && text) out.push({ s, e, text });
      }
    } else {
      const clean = raw.replace(/^WEBVTT[^\n]*\n/i, '');
      const blocks = clean.split(/\n\s*\n/);
      for (const b of blocks) {
        const lines = b.split('\n').map((x) => x.trimEnd());
        const li = lines.findIndex((l) => l.includes('-->'));
        if (li < 0) continue;
        const m = lines[li].match(/([0-9:.,\s]+?)\s*-->\s*([0-9:.,]+)/);
        if (!m) continue;
        const s = toSec(m[1]), e = toSec(m[2]);
        const text = lines.slice(li + 1).join('\n').replace(/&/g, '&amp;').replace(/</g, (ch, off, str) => {
          // keep safe basic styling tags in VTT; escape everything else
          const rest = str.slice(off);
          if (/^<\/?(i|b|u)>/i.test(rest)) return '<';
          return '&lt;';
        }).replace(/>/g, (ch, off, str) => ch).trim();
        if (e > s && text.trim()) out.push({ s, e, text });
      }
    }
    out.sort((a, b) => a.s - b.s);
    return out;
  }

  function buildVTT(cues, offset, base) {
    let out = 'WEBVTT\n\n';
    const shift = (Number(offset) || 0) - (Number(base) || 0);
    for (const c of cues) {
      let s = c.s + shift, e = c.e + shift;
      if (e < 0.05) continue;
      if (s < 0) s = 0;
      out += fmtVttTime(s) + ' --> ' + fmtVttTime(Math.max(s + 0.05, e)) + '\n' + c.text + '\n\n';
    }
    return out;
  }

  /* ---------- 播放器字幕控制器 ---------- */
  function create(opts) {
    const video = opts.video;
    const api = opts.api || ((u, o) => window.MS.shared.api(u, o));
    const storeKey = 'ms_sub_' + opts.itemId;
    let cues = [], rawText = '', fileName = '', label = '', offset = 0;
    let mode = ''; // '' (off) | 'file' (custom track) | 'embedded' (native track)
    let embIndex = -1;
    let trackEl = null, blobUrl = '', syncTimer = null, serverGen = 0;

    function loadSaved() {
      try { return JSON.parse(localStorage.getItem(storeKey) || 'null'); } catch (e) { return null; }
    }
    function save() {
      try {
        if (mode === 'file' && rawText) {
          localStorage.setItem(storeKey, JSON.stringify({ mode: 'file', raw: rawText.slice(0, 900000), name: fileName, label, offset }));
        } else if (mode === '') {
          localStorage.setItem(storeKey, JSON.stringify({ mode: 'off', offset }));
        }
      } catch (e) {}
    }
    function ensureTrack() {
      if (!trackEl || !trackEl.isConnected) {
        trackEl = document.createElement('track');
        trackEl.kind = 'subtitles';
        trackEl.srclang = 'zh';
        trackEl.label = label || '字幕';
        video.appendChild(trackEl);
      }
      return trackEl;
    }
    function disableNativeTracks() {
      try {
        const tls = video.textTracks;
        for (let i = 0; i < tls.length; i++) {
          const t = tls[i];
          if (trackEl && t === trackEl.track) continue;
          if (t.kind === 'subtitles' || t.kind === 'caption') t.mode = 'disabled';
        }
      } catch (e) {}
    }
    function refresh() {
      if (mode === 'file' && cues.length) {
        const base = opts.getBase ? (Number(opts.getBase()) || 0) : 0;
        const vtt = buildVTT(cues, offset, base);
        const url = URL.createObjectURL(new Blob([vtt], { type: 'text/vtt;charset=utf-8' }));
        const t = ensureTrack();
        disableNativeTracks();
        trackEl.setAttribute('src', url);
        trackEl.label = label || '字幕';
        const prev = blobUrl;
        blobUrl = url;
        try { t.track.mode = 'showing'; } catch (e) {}
        setTimeout(() => {
          try { if (trackEl && trackEl.track) trackEl.track.mode = 'showing'; } catch (e) {}
          if (prev && prev !== url) { try { URL.revokeObjectURL(prev); } catch (e) {} }
        }, 60);
      } else if (mode === 'embedded') {
        if (trackEl && trackEl.track) { try { trackEl.track.mode = 'disabled'; } catch (e) {} }
        let j = 0;
        try {
          const tls = video.textTracks;
          for (let i = 0; i < tls.length; i++) {
            const t = tls[i];
            if (trackEl && t === trackEl.track) continue;
            if (t.kind !== 'subtitles' && t.kind !== 'caption') continue;
            t.mode = j === embIndex ? 'showing' : 'disabled';
            j++;
          }
        } catch (e) {}
      } else {
        if (trackEl && trackEl.track) { try { trackEl.track.mode = 'disabled'; } catch (e) {} }
        disableNativeTracks();
      }
      notify();
    }
    function notify() {
      if (opts.onChange) { try { opts.onChange(state()); } catch (e) {} }
    }
    function state() {
      return { active: mode !== '', mode, label: mode === 'file' ? label : (mode === 'embedded' ? '内嵌字幕' : ''), offset, fileName };
    }
    function applyRaw(input, name, labelText) {
      const raw = typeof input === 'string' ? input : decodeBytes(input);
      const list = parseCues(raw, name);
      if (!list.length) throw new Error('未能解析字幕内容，请确认文件是 SRT / ASS / SSA / VTT 文本字幕');
      cues = list;
      rawText = raw;
      fileName = name || 'subtitle.srt';
      label = labelText || fileName;
      offset = 0;
      mode = 'file';
      save();
      refresh();
    }
    function restore() {
      const s = loadSaved();
      if (!s) return false;
      offset = Number(s.offset) || 0;
      if (s.mode === 'file' && s.raw) {
        try {
          const list = parseCues(s.raw, s.name || '');
          if (list.length) {
            cues = list; rawText = s.raw; fileName = s.name || ''; label = s.label || s.name || '字幕';
            mode = 'file';
            refresh();
            return true;
          }
        } catch (e) {}
      } else if (s.mode === 'off') {
        mode = '';
        disableNativeTracks();
        notify();
      }
      return false;
    }
    function embeddedList() {
      const out = [];
      try {
        const tls = video.textTracks;
        for (let i = 0; i < tls.length; i++) {
          const t = tls[i];
          if (trackEl && t === trackEl.track) continue;
          if (t.kind !== 'subtitles' && t.kind !== 'caption') continue;
          out.push({ index: out.length, label: t.label || t.language || ('字幕 ' + (out.length + 1)) });
        }
      } catch (e) {}
      return out;
    }

    video.addEventListener('loadedmetadata', () => {
      if (mode === 'file') refresh();
    });

    const ctl = {
      restore, applyRaw, state, embeddedList,
      async applyLocalFile(file) {
        if (!file) return;
        const buf = await file.arrayBuffer();
        applyRaw(new Uint8Array(buf), file.name, file.name);
      },
      async search(params) {
        const qs = new URLSearchParams();
        if (params && params.q) qs.set('q', params.q);
        if (params && params.lang) qs.set('lang', params.lang);
        if (params && params.mode) qs.set('mode', params.mode);
        return api('/api/play/' + encodeURIComponent(opts.itemId) + '/subtitles/search' + (qs.toString() ? '?' + qs.toString() : ''));
      },
      async download(fileId, labelText) {
        const res = await api('/api/subtitles/download', { method: 'POST', body: { fileId } });
        applyRaw(b64ToU8(res.data), res.fileName, labelText || res.fileName);
        return res;
      },
      async fetchUrl(url) {
        const res = await api('/api/subtitles/fetch-url', { method: 'POST', body: { url } });
        applyRaw(b64ToU8(res.data), res.fileName, res.fileName);
        return res;
      },
      useEmbedded(idx) {
        mode = 'embedded'; embIndex = Number(idx) || 0;
        refresh();
      },
      async serverTracks() {
        const res = await api('/api/play/' + encodeURIComponent(opts.itemId) + '/subtitles');
        return (res && res.tracks) || [];
      },
      // useServerTrack fetches the server-extracted WebVTT (polling while the
      // background extraction runs) and loads it through the same pipeline as
      // a local file, so time-shift / offset handling applies unchanged.
      async useServerTrack(idx, labelText, onProgress) {
        const base = '/api/play/' + encodeURIComponent(opts.itemId) + '/subtitles/' + Number(idx) + '/vtt';
        const gen = ++serverGen;
        for (;;) {
          const res = await fetch(base, { credentials: 'same-origin' });
          if (gen !== serverGen) return;
          if (res.status === 202) {
            const j = await res.json().catch(() => ({}));
            if (onProgress) onProgress(j.message || '字幕提取中…');
            await new Promise((r2) => setTimeout(r2, 3000));
            continue;
          }
          if (!res.ok) {
            const j = await res.json().catch(() => null);
            throw new Error((j && j.error) || ('字幕提取失败 (' + res.status + ')'));
          }
          const text = await res.text();
          applyRaw(text, labelText || ('内封字幕轨 ' + (Number(idx) + 1)), labelText);
          return;
        }
      },
      setOffset(v) {
        offset = Math.round((Number(v) || 0) * 10) / 10;
        refresh();
        save();
      },
      disable() {
        mode = ''; embIndex = -1;
        refresh();
        save();
      },
      syncBase() {
        if (mode !== 'file') return;
        clearTimeout(syncTimer);
        syncTimer = setTimeout(refresh, 150);
      },
      destroy() {
        clearTimeout(syncTimer);
        serverGen++; // cancel any pending server-track polling
        if (trackEl && trackEl.parentNode) trackEl.parentNode.removeChild(trackEl);
        if (blobUrl) { try { URL.revokeObjectURL(blobUrl); } catch (e) {} blobUrl = ''; }
      },
    };
    return ctl;
  }

  /* ---------- 通用字幕面板（桌面弹窗 / 手机 sheet / TV 抽屉挂载） ---------- */
  const LANGS = [
    ['zh-CN,zh-TW,en', '中文+英文'],
    ['zh-CN', '简体中文'],
    ['zh-TW', '繁體中文'],
    ['en', 'English'],
    ['all', '全部语言'],
  ];

  function mountPanel(root, ctl, cfg) {
    if (!root || !ctl) return () => {};
    cfg = cfg || {};
    const toast = cfg.toast || ((m, k) => {
      const sh = window.MS && window.MS.shared;
      if (sh && sh.toast) sh.toast(m, k || 'info');
    });
    const tv = !!cfg.tv;
    const apiFn = cfg.api || (window.MS && window.MS.shared && window.MS.shared.api);
    const tf = tv ? 'data-tv-focus tabindex="-1"' : '';
    const st = cfg.state || { q: '', lang: 'zh-CN,zh-TW,en', mode: 'auto', results: [], total: 0, keyConfigured: null, message: '', serverTracks: null };
    cfg.state = st;
    let searching = false, applyingFid = 0, mounted = true, extractingIdx = -1;

    function srvTrackLabel(t) {
      const bits = [];
      if (t.lang) bits.push(t.lang);
      if (t.title) bits.push(t.title);
      if (!bits.length && t.codec) bits.push(t.codec);
      return bits.join(' · ') || ('字幕轨 ' + (Number(t.index) + 1));
    }

    // Fetch the embedded-track listing once per panel session.
    if (st.serverTracks === undefined || st.serverTracks === null) {
      st.serverTracks = null;
      ctl.serverTracks().then((t) => {
        st.serverTracks = t || [];
        if (mounted && (st.serverTracks || []).length) render();
      }).catch(() => { st.serverTracks = []; });
    }

    function render() {
      if (!mounted) return;
      const cs = ctl.state();
      const emb = ctl.embeddedList();
      const offTxt = (cs.offset >= 0 ? '+' : '') + cs.offset.toFixed(1) + 's';
      root.innerHTML = `<div class="msub ${tv ? 'msub-tv' : ''}">
        <div class="msub-card">
          <div class="msub-nowline"><span>当前字幕</span><b data-msub-now>${esc(cs.active ? cs.label : '未开启')}</b></div>
          <div class="msub-offset">
            <span class="msub-dim">延迟偏移</span>
            <button class="msub-btn xs" ${tf} data-msub="step" data-d="-0.5">-0.5s</button>
            <button class="msub-btn xs" ${tf} data-msub="step" data-d="-5">-5s</button>
            <b class="msub-offval" data-msub-off>${offTxt}</b>
            <button class="msub-btn xs" ${tf} data-msub="step" data-d="0.5">+0.5s</button>
            <button class="msub-btn xs" ${tf} data-msub="step" data-d="5">+5s</button>
            <button class="msub-btn xs ghost" ${tf} data-msub="step" data-d="0">归零</button>
          </div>
          ${cs.active ? `<div class="msub-actions"><button class="msub-btn sm ghost" ${tf} data-msub="off">关闭字幕</button></div>` : ''}
          ${emb.length ? `<div class="msub-sec">内嵌字幕轨</div><div class="msub-chips">
            ${emb.map((t) => `<button class="msub-btn sm ${cs.mode === 'embedded' ? '' : 'ghost'}" ${tf} data-msub="emb" data-idx="${t.index}">${esc(t.label)}</button>`).join('')}
          </div>` : ''}
          ${(st.serverTracks && st.serverTracks.length) ? `<div class="msub-sec">内封字幕轨（服务器自动提取）</div><div class="msub-chips">
            ${st.serverTracks.map((t) => `<button class="msub-btn sm ${extractingIdx === t.index ? 'loading' : 'ghost'}" ${tf} data-msub="srvsub" data-idx="${t.index}" data-label="${esc(srvTrackLabel(t))}" ${!t.usable ? 'disabled title="图形字幕（PGS/VOB），无法提取为文本"' : ''}>${esc(srvTrackLabel(t))}${t.usable ? '' : ' · 图形'}</button>`).join('')}
          </div>` : ''}
        </div>

        ${tv ? `
        <div class="msub-sec">在线搜索字幕</div>
        <div class="msub-chips">
          ${[['auto', '智能匹配'], ['file', '按文件名'], ['title', '按片名']].map(([v, l]) => `<button class="msub-btn sm ${st.mode === v ? 'primary' : ''}" ${tf} data-msub="tvmode" data-m="${v}">${l}</button>`).join('')}
        </div>
        <div class="msub-chips">
          ${LANGS.map(([v, l]) => `<button class="msub-btn sm ${st.lang === v ? 'primary' : 'ghost'}" ${tf} data-msub="lang" data-l="${v}">${l}</button>`).join('')}
        </div>
        <div class="msub-actions"><button class="msub-btn primary" ${tf} data-msub="search">在线搜索</button></div>
        ` : `
        <div class="msub-sec">在线搜索字幕</div>
        <div class="msub-row">
          <input class="msub-input" data-msub-q type="search" placeholder="关键词（留空按当前影片自动匹配）" value="${esc(st.q)}">
          <select class="msub-select" data-msub-lang>${LANGS.map(([v, l]) => `<option value="${v}" ${st.lang === v ? 'selected' : ''}>${l}</option>`).join('')}</select>
        </div>
        <div class="msub-row">
          <select class="msub-select" data-msub-mode>
            <option value="auto" ${st.mode === 'auto' ? 'selected' : ''}>智能匹配（优先 TMDB + 集数）</option>
            <option value="file" ${st.mode === 'file' ? 'selected' : ''}>按当前文件名匹配</option>
            <option value="title" ${st.mode === 'title' ? 'selected' : ''}>按片名匹配</option>
          </select>
          <button class="msub-btn primary" ${tf} data-msub="search" ${searching ? 'disabled' : ''}>${searching ? '搜索中…' : '搜索'}</button>
        </div>`}
        ${st.message ? `<div class="msub-msg ${st.messageKind || ''}" data-msub-msg>${esc(st.message)}</div>` : `<div data-msub-msg></div>`}
        <div class="msub-results" data-msub-results></div>

        ${st.keyConfigured === false ? `
        <div class="msub-card keycard">
          <div class="msub-sec" style="margin-top:0">OpenSubtitles API Key</div>
          <div class="msub-dim">在线搜索使用 OpenSubtitles 免费接口，需要填入自己的 API Key（官网免费注册后在 API Consumers 页面生成）。也可直接使用下方的本地上传 / 字幕链接，无需 Key。</div>
          ${tv ? `<div class="msub-dim">请在电脑或手机浏览器中打开本片字幕面板填入 Key，保存后 TV 端即可直接搜索。</div>` : `
          <div class="msub-row">
            <input class="msub-input" data-msub-key type="password" placeholder="粘贴 OpenSubtitles API Key" autocomplete="off">
            <button class="msub-btn primary" ${tf} data-msub="savekey">保存 Key</button>
          </div>`}
        </div>` : ''}

        ${!tv ? `
        <div class="msub-sec">本地 / 链接导入（无需 API Key）</div>
        <div class="msub-row">
          <label class="msub-btn">选择字幕文件 (.srt/.ass/.vtt)<input type="file" accept=".srt,.ass,.ssa,.vtt,.txt" data-msub-file hidden></label>
        </div>
        <div class="msub-row">
          <input class="msub-input" data-msub-url type="url" placeholder="粘贴字幕文件或 ZIP 压缩包直链">
          <button class="msub-btn" ${tf} data-msub="url">加载</button>
        </div>` : ''}
      </div>`;
      paintResults();
    }

    function paintResults() {
      const box = root.querySelector('[data-msub-results]');
      if (!box) return;
      if (searching && !st.results.length) {
        box.innerHTML = `<div class="msub-dim" style="padding:10px 0">正在 OpenSubtitles 检索字幕…</div>`;
        return;
      }
      if (!st.results.length) {
        box.innerHTML = st.searched && st.keyConfigured !== false ? `<div class="msub-dim" style="padding:8px 0">没有找到匹配的字幕，试试「按片名」或「全部语言」，或手动输入关键词。</div>` : '';
        return;
      }
      box.innerHTML = st.results.map((r) => `<button class="msub-result" ${tf} data-msub="apply" data-fid="${r.fileId}" data-label="${esc((r.langLabel || '') + ' ' + (r.fileName || ''))}" ${applyingFid === r.fileId ? 'disabled' : ''}>
        <div class="r1"><b class="lang">${esc(r.langLabel || r.lang || '字幕')}</b><span class="nm">${esc(r.fileName || r.release || '')}</span></div>
        <div class="r2">下载 ${Number(r.downloads || 0).toLocaleString()}${r.ratings ? ' · 评分 ' + Number(r.ratings).toFixed(1) : ''}${r.fps ? ' · ' + Number(r.fps) + ' fps' : ''}${r.hd ? ' · HD' : ''}</div>
      </button>`).join('');
    }

    function setMsg(text, kind) {
      st.message = text || '';
      st.messageKind = kind || '';
      const el = root.querySelector('[data-msub-msg]');
      if (el) { el.className = text ? 'msub-msg ' + (kind || '') : ''; el.textContent = text || ''; }
    }

    function paintCurrent() {
      const cs = ctl.state();
      const n = root.querySelector('[data-msub-now]');
      if (n) n.textContent = cs.active ? cs.label : '未开启';
      const o = root.querySelector('[data-msub-off]');
      if (o) o.textContent = (cs.offset >= 0 ? '+' : '') + cs.offset.toFixed(1) + 's';
    }

    async function doSearch() {
      if (searching) return;
      const qEl = root.querySelector('[data-msub-q]');
      const lEl = root.querySelector('[data-msub-lang]');
      const mEl = root.querySelector('[data-msub-mode]');
      if (qEl) st.q = qEl.value;
      if (lEl) st.lang = lEl.value;
      if (mEl) st.mode = mEl.value;
      searching = true;
      setMsg('', '');
      render();
      try {
        const res = await ctl.search({ q: st.q, lang: st.lang, mode: st.mode });
        if (!mounted) return;
        st.results = res.results || [];
        st.total = res.total || 0;
        st.keyConfigured = res.keyConfigured !== false;
        st.searched = st.keyConfigured;
        setMsg(st.keyConfigured ? (st.results.length ? `找到 ${st.total} 条结果，显示前 ${st.results.length} 条` : '') : (res.message || '请填入 OpenSubtitles API Key'), st.keyConfigured ? 'ok' : 'warn');
      } catch (e) {
        if (!mounted) return;
        st.results = [];
        st.searched = true;
        setMsg(e.message || '搜索失败', 'err');
      } finally {
        searching = false;
        if (mounted) render();
      }
    }

    function onClick(e) {
      const b = e.target.closest('[data-msub]');
      if (!b || b.disabled) return;
      const act = b.dataset.msub;
      if (act === 'off') { ctl.disable(); render(); toast('已关闭字幕', 'info', 1500); return; }
      if (act === 'emb') { ctl.useEmbedded(Number(b.dataset.idx) || 0); render(); toast('已切换内嵌字幕', 'ok', 1500); return; }
      if (act === 'srvsub') {
        const idx = Number(b.dataset.idx) || 0;
        const label = b.dataset.label || '';
        extractingIdx = idx;
        setMsg('正在提取内封字幕，首次需要读取整个文件，请保持本页打开…', '');
        render();
        ctl.useServerTrack(idx, label, (m) => setMsg(m || '字幕提取中…', '')).then(() => {
          if (!mounted) return;
          extractingIdx = -1;
          setMsg('内封字幕已加载并自动记忆', 'ok');
          render();
          if (cfg.onApplied) { try { cfg.onApplied(ctl.state()); } catch (err) {} }
        }).catch((err) => {
          if (!mounted) return;
          extractingIdx = -1;
          setMsg(err.message || '内封字幕提取失败', 'err');
          render();
        });
        return;
      }
      if (act === 'step') {
        const d = Number(b.dataset.d) || 0;
        ctl.setOffset(d === 0 ? 0 : ctl.state().offset + d);
        paintCurrent();
        return;
      }
      if (act === 'search') { doSearch(); return; }
      if (act === 'tvmode') { st.mode = b.dataset.m || 'auto'; render(); doSearch(); return; }
      if (act === 'lang') { st.lang = b.dataset.l || 'zh-CN,zh-TW,en'; render(); doSearch(); return; }
      if (act === 'apply') {
        const fid = Number(b.dataset.fid) || 0;
        if (!fid) return;
        applyingFid = fid;
        b.classList.add('loading');
        setMsg('正在下载并加载字幕…', '');
        ctl.download(fid, b.dataset.label).then(() => {
          if (!mounted) return;
          applyingFid = 0;
          setMsg('字幕已加载并自动记忆，下次播放自动显示', 'ok');
          render();
          if (cfg.onApplied) { try { cfg.onApplied(ctl.state()); } catch (err) {} }
        }).catch((err) => {
          if (!mounted) return;
          applyingFid = 0;
          setMsg(err.message || '字幕下载失败', 'err');
          render();
        });
        return;
      }
      if (act === 'savekey') {
        const inp = root.querySelector('[data-msub-key]');
        const key = inp ? inp.value.trim() : '';
        if (!key) { toast('请先粘贴 API Key', 'err'); return; }
        b.disabled = true;
        apiFn('/api/subtitle/config', { method: 'POST', body: { apiKey: key } }).then(() => {
          st.keyConfigured = true;
          toast('OpenSubtitles API Key 已保存', 'ok');
          doSearch();
        }).catch((err) => {
          toast(err.message || '保存失败', 'err');
          b.disabled = false;
        });
        return;
      }
      if (act === 'url') {
        const inp = root.querySelector('[data-msub-url]');
        const u = inp ? inp.value.trim() : '';
        if (!u) { toast('请粘贴字幕链接', 'err'); return; }
        b.disabled = true;
        const old = b.textContent; b.textContent = '加载中…';
        ctl.fetchUrl(u).then(() => {
          if (!mounted) return;
          toast('字幕已加载', 'ok');
          render();
          if (cfg.onApplied) { try { cfg.onApplied(ctl.state()); } catch (err) {} }
        }).catch((err) => {
          if (!mounted) return;
          setMsg(err.message || '链接字幕加载失败', 'err');
          b.disabled = false; b.textContent = old;
        });
        return;
      }
    }

    function onChange(e) {
      const t = e.target;
      if (t.matches('[data-msub-lang]')) st.lang = t.value;
      if (t.matches('[data-msub-mode]')) st.mode = t.value;
      if (t.matches('[data-msub-file]') && t.files && t.files[0]) {
        ctl.applyLocalFile(t.files[0]).then(() => {
          if (!mounted) return;
          toast('已加载本地字幕：' + t.files[0].name, 'ok');
          render();
          if (cfg.onApplied) { try { cfg.onApplied(ctl.state()); } catch (err) {} }
        }).catch((err) => toast(err.message || '字幕读取失败', 'err', 4000));
      }
    }

    function onInput(e) {
      if (e.target && e.target.matches('[data-msub-q]')) st.q = e.target.value;
    }

    root.addEventListener('click', onClick);
    root.addEventListener('change', onChange);
    root.addEventListener('input', onInput);
    render();

    // Auto-search once when opening the panel so results appear immediately.
    if (cfg.autoSearch !== false && !st.searched && st.keyConfigured !== false) {
      ctl.search({ q: '', lang: st.lang, mode: 'auto' }).then((res) => {
        if (!mounted) return;
        st.results = res.results || [];
        st.total = res.total || 0;
        st.keyConfigured = res.keyConfigured !== false;
        st.searched = st.keyConfigured;
        if (!st.keyConfigured) setMsg(res.message || '', 'warn');
        render();
      }).catch((e) => { if (mounted) setMsg(e.message || '自动搜索失败，可手动重试', 'err'); });
    }

    return function cleanup() {
      mounted = false;
      root.removeEventListener('click', onClick);
      root.removeEventListener('change', onChange);
      root.removeEventListener('input', onInput);
    };
  }

  window.MSSub = { create, mountPanel, parseCues, buildVTT, decodeBytes, b64ToU8 };
})();
