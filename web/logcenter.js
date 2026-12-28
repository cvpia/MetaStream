/* MetaStream 日志中心 — 桌面 / 手机 / TV 共用 */
(() => {
  'use strict';
  const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
  const LV_COLOR = { DEBUG: '#8b98a9', INFO: '#00c8a0', WARN: '#f5b800', ERROR: '#ff6b6b', FATAL: '#d6336c' };
  const fmtSize = (b) => {
    b = Number(b) || 0;
    if (b <= 0) return '0 B';
    const u = ['B', 'KB', 'MB', 'GB'];
    let i = 0, v = b;
    while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
    return (i === 0 ? v : v.toFixed(1)) + ' ' + u[i];
  };
  const fmtTime = (v) => {
    if (!v) return '';
    const d = new Date(v);
    if (isNaN(d.getTime())) return String(v);
    const p = (n) => String(n).padStart(2, '0');
    return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`;
  };

  function html(compact) {
    const pad = compact ? '10px' : '16px';
    return `<div class="ms-logc" style="display:flex;flex-direction:column;gap:12px;font-size:${compact ? '12.5px' : '13px'}">
      <div id="msLogStats" style="display:grid;grid-template-columns:repeat(auto-fit,minmax(110px,1fr));gap:8px"></div>
      <div style="display:flex;flex-wrap:wrap;gap:8px;align-items:center;padding:${pad};background:var(--panel-2);border:1px solid var(--border);border-radius:12px">
        <select id="msLogLevel" class="select" style="width:auto;min-width:96px"><option value="">全部级别</option><option>DEBUG</option><option>INFO</option><option>WARN</option><option>ERROR</option><option>FATAL</option></select>
        <select id="msLogCat" class="select" style="width:auto;min-width:110px"><option value="">全部模块</option></select>
        <select id="msLogSince" class="select" style="width:auto;min-width:96px"><option value="1h">最近 1 小时</option><option value="24h" selected>最近 24 小时</option><option value="7d">最近 7 天</option><option value="">全部时间</option></select>
        <input id="msLogQ" class="input" style="flex:1;min-width:140px" placeholder="搜索消息 / 路径 / 字段 / 错误…">
        <button class="btn sm primary" id="msLogRefresh">刷新</button>
        <button class="btn sm" id="msLogExport">导出 JSONL</button>
        <button class="btn sm" id="msLogRotate">轮转文件</button>
        <button class="btn sm danger" id="msLogClear">清空索引</button>
      </div>
      <div id="msLogRows" style="display:flex;flex-direction:column;gap:4px;max-height:${compact ? '420px' : '520px'};overflow:auto"></div>
      <div id="msLogPager" style="display:flex;gap:8px;align-items:center;justify-content:flex-end"></div>
      <details style="padding:${pad};background:var(--panel-2);border:1px solid var(--border);border-radius:12px">
        <summary style="cursor:pointer;font-weight:700">日志配置与轮转文件</summary>
        <div id="msLogConfig" style="margin-top:12px"></div>
        <div id="msLogFiles" style="margin-top:14px"></div>
      </details>
    </div>`;
  }

  function mount(root, api, toast) {
    if (!root) return () => {};
    const $ = (s) => root.querySelector(s);
    let offset = 0, limit = 60, timer = null, alive = true, lastCfg = null;
    const cats = ['http', 'audit', 'jying', 'transfer', 'offline', 'autoplan', 'library', 'play', 'logs', 'system', 'legacy', 'panic'];

    function renderStats(data) {
      const st = (data && data.stats) || {};
      const files = (data && data.files) || {};
      const cell = (k, v, color) => `<div style="padding:10px 12px;background:var(--panel-2);border:1px solid var(--border);border-radius:10px"><div style="color:var(--muted);font-size:11px">${esc(k)}</div><div style="font-size:17px;font-weight:700;margin-top:2px;${color ? 'color:' + color : ''}">${esc(v)}</div></div>`;
      $('#msLogStats').innerHTML = [
        cell('日志总数', st.total || 0),
        cell('近 24h 错误', st.error24h || 0, (st.error24h || 0) > 0 ? LV_COLOR.ERROR : ''),
        cell('近 24h 请求', st.requests24h || 0),
        cell('平均耗时', (st.avgMs24h || 0) + ' ms'),
        cell('文件占用', fmtSize(files.totalBytes || 0)),
      ].join('');
      const catSel = $('#msLogCat');
      const all = cats.slice();
      Object.keys(st.byCategory || {}).forEach((c) => { if (!all.includes(c)) all.push(c); });
      const cur = catSel.value;
      catSel.innerHTML = '<option value="">全部模块</option>' + all.map((c) => `<option value="${esc(c)}" ${c === cur ? 'selected' : ''}>${esc(c)}${st.byCategory && st.byCategory[c] ? ' (' + st.byCategory[c] + ')' : ''}</option>`).join('');
      if (data && data.config) renderConfig(data.config, files);
    }

    function renderConfig(cfg, files) {
      lastCfg = cfg;
      const sel = (id, label, opts, val) => `<div style="display:flex;flex-direction:column;gap:4px"><label style="color:var(--muted);font-size:11.5px">${label}</label><select class="select" id="${id}">${opts.map(([k, l]) => `<option value="${k}" ${String(k) === String(val) ? 'selected' : ''}>${l}</option>`).join('')}</select></div>`;
      const num = (id, label, val, min, max) => `<div style="display:flex;flex-direction:column;gap:4px"><label style="color:var(--muted);font-size:11.5px">${label}</label><input class="input" id="${id}" type="number" min="${min}" max="${max}" value="${esc(val)}"></div>`;
      $('#msLogConfig').innerHTML = `<div style="display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));gap:10px">
        ${sel('msCfgLevel', '记录级别', [['debug', 'DEBUG（最详细）'], ['info', 'INFO（推荐）'], ['warn', 'WARN'], ['error', 'ERROR']], cfg.level)}
        ${num('msCfgRetain', '文件保留天数', cfg.retainDays, 1, 365)}
        ${num('msCfgMB', '单文件轮转上限 (MB)', cfg.maxFileMB, 1, 500)}
        ${num('msCfgRows', 'SQLite 最多保留条数', cfg.maxRecords, 100, 500000)}
      </div>
      <div style="display:flex;gap:16px;flex-wrap:wrap;margin-top:10px">
        <label style="display:flex;gap:6px;align-items:center"><input type="checkbox" id="msCfgConsole" ${cfg.console ? 'checked' : ''}> 控制台输出</label>
        <label style="display:flex;gap:6px;align-items:center"><input type="checkbox" id="msCfgFile" ${cfg.file ? 'checked' : ''}> 写入轮转 JSONL 文件</label>
        <button class="btn sm primary" id="msCfgSave">保存日志配置</button>
      </div>
      <div style="font-size:11.5px;color:var(--muted);margin-top:8px">敏感字段（密码 / Cookie / Token / API Key / 访问票据 / 密钥）自动脱敏为 ***；支持按大小与日期轮转、gzip 压缩和过期清理。</div>`;
      const fl = (files && files.files) || [];
      $('#msLogFiles').innerHTML = `<div style="font-size:12px;font-weight:700;margin-bottom:6px">轮转文件（${esc(files && files.dir || '未启用')}）</div>` +
        (fl.length ? fl.map((f) => `<div style="display:flex;gap:8px;align-items:center;padding:5px 0;border-bottom:1px solid var(--border)"><code style="flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis">${esc(f.name)}</code><span style="color:var(--muted)">${fmtSize(f.size)}</span><a class="btn sm ghost" href="/api/logs/export?file=${encodeURIComponent(f.name)}" target="_blank" rel="noreferrer">下载</a></div>`).join('') : '<div style="color:var(--muted)">暂无日志文件</div>');
      const save = $('#msCfgSave');
      if (save) save.onclick = async () => {
        try {
          const body = {
            level: $('#msCfgLevel').value, console: $('#msCfgConsole').checked, file: $('#msCfgFile').checked,
            retainDays: Number($('#msCfgRetain').value) || 30, maxFileMB: Number($('#msCfgMB').value) || 20,
            maxRecords: Number($('#msCfgRows').value) || 20000,
          };
          await api('/api/logs/config', { method: 'POST', body });
          toast && toast('日志配置已保存', 'ok');
          await load();
        } catch (e) { toast && toast(e.message || '保存失败', 'err'); }
      };
    }

    function renderRows(items) {
      const host = $('#msLogRows');
      if (!items || !items.length) {
        host.innerHTML = '<div style="padding:28px;text-align:center;color:var(--muted);border:1px dashed var(--border);border-radius:10px">当前筛选下没有日志记录</div>';
        return;
      }
      host.innerHTML = items.map((r) => {
        const color = LV_COLOR[r.level] || LV_COLOR.INFO;
        const badges = [
          `<span style="display:inline-block;padding:1px 6px;border-radius:5px;font-size:10.5px;font-weight:700;color:${color};background:color-mix(in srgb,${color} 16%,transparent)">${esc(r.level)}</span>`,
          `<span style="color:var(--muted)">[${esc(r.category)}]</span>`,
        ];
        if (r.method) badges.push(`<code>${esc(r.method)} ${esc(r.path || '')}</code>`);
        if (r.status) badges.push(`<span style="color:${r.status >= 500 ? LV_COLOR.ERROR : r.status >= 400 ? LV_COLOR.WARN : 'var(--muted)'}">${r.status}</span>`);
        if (r.durationMs) badges.push(`<span style="color:var(--muted)">${r.durationMs}ms</span>`);
        if (r.requestId) badges.push(`<span style="color:var(--muted);font-family:monospace">#${esc(r.requestId)}</span>`);
        const detail = [];
        if (r.error) detail.push(`<div style="color:${LV_COLOR.ERROR};margin-top:4px;white-space:pre-wrap">错误：${esc(r.error)}</div>`);
        if (r.trace) detail.push(`<pre style="margin:6px 0 0;max-height:220px;overflow:auto;font-size:11px;color:var(--muted);white-space:pre-wrap">${esc(r.trace)}</pre>`);
        if (r.fields && Object.keys(r.fields).length) detail.push(`<pre style="margin:6px 0 0;font-size:11px;color:var(--muted);white-space:pre-wrap">${esc(JSON.stringify(r.fields, null, 2))}</pre>`);
        return `<details style="padding:8px 10px;background:var(--panel-2);border:1px solid var(--border);border-radius:8px">
          <summary style="cursor:pointer;display:flex;flex-wrap:wrap;gap:7px;align-items:center;list-style:none">
            <span style="color:var(--muted);font-family:monospace;font-size:11.5px">${esc(fmtTime(r.time))}</span>
            ${badges.join('')}
            <span style="flex:1;min-width:120px;word-break:break-word">${esc(r.message)}</span>
          </summary>
          ${detail.length ? detail.join('') : '<div style="color:var(--muted);font-size:11px;margin-top:5px">无附加字段</div>'}
        </details>`;
      }).join('');
    }

    async function load() {
      if (!alive) return;
      const qs = new URLSearchParams({ limit: String(limit), offset: String(offset) });
      if ($('#msLogLevel').value) qs.set('level', $('#msLogLevel').value);
      if ($('#msLogCat').value) qs.set('category', $('#msLogCat').value);
      if ($('#msLogSince').value) qs.set('since', $('#msLogSince').value);
      if ($('#msLogQ').value.trim()) qs.set('q', $('#msLogQ').value.trim());
      try {
        const data = await api('/api/logs?' + qs.toString());
        if (!alive) return;
        renderStats(data);
        renderRows(data.items || []);
        const total = data.total || 0;
        $('#msLogPager').innerHTML = `<span style="color:var(--muted)">共 ${total} 条 · 第 ${Math.floor(offset / limit) + 1} 页</span>
          <button class="btn sm" id="msLogPrev" ${offset <= 0 ? 'disabled' : ''}>上一页</button>
          <button class="btn sm" id="msLogNext" ${offset + limit >= total ? 'disabled' : ''}>下一页</button>`;
        const prev = $('#msLogPrev'), next = $('#msLogNext');
        if (prev) prev.onclick = () => { offset = Math.max(0, offset - limit); load(); };
        if (next) next.onclick = () => { offset += limit; load(); };
      } catch (e) { toast && toast(e.message || '加载日志失败', 'err'); }
    }

    const debounce = (fn, ms) => { let t; return () => { clearTimeout(t); t = setTimeout(fn, ms); }; };
    ['#msLogLevel', '#msLogCat', '#msLogSince'].forEach((s) => { $(s).onchange = () => { offset = 0; load(); }; });
    $('#msLogQ').oninput = debounce(() => { offset = 0; load(); }, 300);
    $('#msLogRefresh').onclick = () => load();
    $('#msLogExport').onclick = () => { window.open('/api/logs/export', '_blank'); };
    $('#msLogRotate').onclick = async () => {
      try { await api('/api/logs/rotate', { method: 'POST', body: {} }); toast && toast('日志已轮转', 'ok'); await load(); }
      catch (e) { toast && toast(e.message, 'err'); }
    };
    $('#msLogClear').onclick = async () => {
      if (!confirm('确定清空 SQLite 中的日志索引？（磁盘上的轮转文件不受影响）')) return;
      try { await api('/api/logs', { method: 'DELETE' }); toast && toast('日志索引已清空', 'ok'); await load(); }
      catch (e) { toast && toast(e.message, 'err'); }
    };
    timer = setInterval(() => { if (alive && root.isConnected && !document.hidden) load(); }, 10000);
    load();
    return () => { alive = false; if (timer) clearInterval(timer); };
  }

  window.MSLogCenter = { html, mount };
})();
