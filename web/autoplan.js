/* MetaStream 自动计划转存 — 桌面 / 手机 / TV 共用 */
(() => {
  'use strict';
  const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
  const fmtTime = (v) => {
    if (!v) return '—';
    const d = new Date(v);
    if (isNaN(d.getTime())) return String(v);
    const p = (n) => String(n).padStart(2, '0');
    return `${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`;
  };
  const catLabelOf = (meta, source, type, key) => {
    const list = (source === 'douban' ? (meta && meta.douban && meta.douban[type]) : (meta && meta.tmdb && meta.tmdb[type])) || [];
    const hit = list.find((x) => x.key === key);
    return hit ? hit.label : (key || '全部');
  };
  const optLabelOf = (opts, key) => {
    if (!key) return '不限';
    const hit = (opts || []).find((x) => String(x.key) === String(key));
    return hit ? hit.label : key;
  };
  const ruleDesc = (r, meta) => {
    const bits = [
      r.source === 'douban' ? '豆瓣' : 'TMDB',
      r.mediaType === 'tv' ? '剧集' : '电影',
      catLabelOf(meta, r.source, r.mediaType, r.category),
    ];
    if (r.year) bits.push(r.year + ' 年');
    if (r.genre) bits.push('类型 ' + optLabelOf(meta.genres && meta.genres[r.mediaType], r.genre));
    if (r.region) bits.push('地区 ' + optLabelOf(meta.regions, r.region));
    if (r.rating) bits.push(optLabelOf(meta.ratings, r.rating));
    if (r.sort) bits.push(optLabelOf(meta.sorts && meta.sorts[r.mediaType], r.sort));
    return bits.join(' · ');
  };
  const ACTION_LABEL = { transferred: '已转存', skipped: '跳过', failed: '失败', dryRun: '试运行' };
  const ACTION_COLOR = { transferred: '#00c8a0', skipped: '#8b98a9', failed: '#ff6b6b', dryRun: '#f5b800' };

  // 自动计划转存进度条（设置页与发现页共用）：运行中显示阶段、当前影片与百分比。
  function progressHTML(st) {
    if (!st || !st.running) return '';
    const stage = st.stage || '';
    const total = Number(st.total) || 0;
    const processed = Number(st.processed) || 0;
    const scanning = stage === 'scanning' || stage === '';
    const pct = total > 0 ? Math.max(0, Math.min(100, Math.round(processed / total * 100))) : 0;
    let head, sub;
    if (scanning) {
      const rt = Number(st.scanRuleTotal) || 0;
      const rs = Math.min(Number(st.scanRules) || 0, rt || Number.MAX_SAFE_INTEGER);
      head = `正在扫描发现列表${rt ? ` · 规则 ${rs}/${rt}` : ''}`;
      sub = `已发现 ${Number(st.queueLen) || 0} 部待处理影片` + (st.current ? ` · 正在读取：${st.current}` : '');
    } else {
      head = `正在自动转存 ${processed}/${total}`;
      sub = (st.current ? `当前：${st.current}` : '按候选队列顺序处理')
        + ` · 已转存 ${Number(st.transferred) || 0} · 跳过 ${Number(st.skipped) || 0} · 失败 ${Number(st.failed) || 0}`;
    }
    return `<div class="ap-watch">
      <div class="ap-watch-head"><b>${esc(head)}</b><span class="ap-watch-pct">${scanning ? '' : pct + '%'}</span></div>
      <div class="ap-pbar${scanning ? ' indet' : ''}"><i style="width:${scanning ? 38 : pct}%"></i></div>
      <div class="ap-watch-sub">${esc(sub)}</div>
    </div>`;
  }

  // 轮询 /api/autoplan/progress 并渲染进度条；返回停止函数。非管理员静默忽略。
  function watch(host, api, alive) {
    if (!host) return () => {};
    let stopped = false, busy = false, timer = null;
    const stop = () => { stopped = true; if (timer) { clearInterval(timer); timer = null; } };
    const tick = async () => {
      if (stopped || busy) return;
      if ((alive && !alive()) || !host.isConnected) { stop(); return; }
      busy = true;
      try {
        const st = await api('/api/autoplan/progress');
        if (!stopped) host.innerHTML = progressHTML(st);
      } catch (e) { /* 非管理员或网络异常：不打扰 */ }
      busy = false;
    };
    tick();
    timer = setInterval(tick, 2000);
    return stop;
  }

  function html(compact) {
    const pad = compact ? '10px' : '16px';
    return `<div class="ms-ap" style="display:flex;flex-direction:column;gap:12px;font-size:${compact ? '12.5px' : '13px'}">
      <div id="apProgress"></div>
      <div id="apStatus" style="display:grid;grid-template-columns:repeat(auto-fit,minmax(110px,1fr));gap:8px"></div>
      <div style="display:flex;flex-wrap:wrap;gap:8px;align-items:center;padding:${pad};background:var(--panel-2);border:1px solid var(--border);border-radius:12px">
        <label style="display:flex;gap:6px;align-items:center;font-weight:700"><input type="checkbox" id="apEnabled"> 启用自动计划转存</label>
        <span class="spacer" style="flex:1"></span>
        <button class="btn sm primary" id="apRun">立即执行</button>
        <button class="btn sm danger" id="apStop">停止</button>
        <button class="btn sm" id="apClearSeen" title="清空已跳过 / 已转存 / 失败冷却记忆，让这些影片下一轮重新参与扫描">清空跳过缓存</button>
        <button class="btn sm" id="apRefresh">刷新</button>
      </div>
      <div style="display:grid;grid-template-columns:repeat(auto-fit,minmax(280px,1fr));gap:12px">
        <div style="padding:${pad};background:var(--panel-2);border:1px solid var(--border);border-radius:12px">
          <div style="font-weight:700;margin-bottom:10px">防风控节奏与执行策略</div>
          <div id="apBasic"></div>
          <button class="btn sm primary" id="apSaveBasic" style="margin-top:10px">保存节奏设置</button>
        </div>
        <div style="padding:${pad};background:var(--panel-2);border:1px solid var(--border);border-radius:12px">
          <div style="font-weight:700;margin-bottom:10px">优先转存设置（分辨率 / 格式 / 原盘 / 音轨）</div>
          <div id="apPriority"></div>
          <button class="btn sm primary" id="apSavePriority" style="margin-top:10px">保存优先设置</button>
        </div>
      </div>
      <div style="padding:${pad};background:var(--panel-2);border:1px solid var(--border);border-radius:12px">
        <div style="display:flex;flex-wrap:wrap;gap:8px;align-items:center;justify-content:space-between;margin-bottom:10px">
          <div style="font-weight:700">自动转存规则</div>
          <button class="btn sm" id="apToggleNew">+ 新建规则</button>
        </div>
        <div id="apNewRule" style="display:none;padding:12px;margin-bottom:12px;background:var(--panel);border:1px solid var(--border);border-radius:10px"></div>
        <div id="apRules" style="display:flex;flex-direction:column;gap:6px"></div>
      </div>
      <div style="padding:${pad};background:var(--panel-2);border:1px solid var(--border);border-radius:12px">
        <div style="font-weight:700;margin-bottom:10px">最近执行记录</div>
        <div id="apHistory" style="display:flex;flex-direction:column;gap:4px;max-height:${compact ? '280px' : '360px'};overflow:auto"></div>
      </div>
    </div>`;
  }

  // Build a rule payload from the active Discover filter state, then POST it.
  async function addFromDiscover(api, toast, D, meta) {
    const rule = {
      source: D.source || 'tmdb',
      mediaType: D.type || 'movie',
      category: D.category || 'all',
      year: D.year || '',
      genre: D.genre || '',
      region: D.region || '',
      rating: D.rating || '',
      sort: D.sort || (D.source === 'douban' ? '' : 'popularity.desc'),
      maxItems: 0,
      enabled: true,
      autoName: true,
    };
    rule.name = [rule.source === 'douban' ? '豆瓣' : 'TMDB', rule.mediaType === 'tv' ? '剧集' : '电影',
      catLabelOf(meta, rule.source, rule.mediaType, rule.category), rule.year ? rule.year + ' 年' : '',
      rule.genre ? optLabelOf((meta.genres && meta.genres[rule.mediaType]) || [], rule.genre) : '',
      rule.region ? optLabelOf(meta.regions || [], rule.region) : '',
      rule.rating ? rule.rating + '分以上' : '']
      .filter(Boolean).join(' / ');
    try {
      const res = await api('/api/autoplan/rules', { method: 'POST', body: rule });
      const savedName = (res && res.rule && res.rule.name) || rule.name;
      toast && toast(res && res.replaced ? '筛选规则已更新：' + savedName : '已加入自动转存计划：' + savedName, 'ok');
      return res;
    } catch (e) {
      toast && toast(e.message || '加入自动转存失败', 'err');
      throw e;
    }
  }

  function mount(root, api, toast, meta) {
    if (!root) return () => {};
    const M = meta || {};
    const $ = (s) => root.querySelector(s);
    let alive = true, timer = null;
    let cfg = null;
    let basicDirty = false, prioDirty = false;
    let lastBasicSig = '', lastPrioSig = '';
    const basicSig = (c) => JSON.stringify([c.intervalSec, c.scanIntervalSec, c.maxPerRun, !!c.onlyMissing, !!c.dryRun]);
    const prioSig = (p) => JSON.stringify([!!p.enabled, p.resolution, p.minResolution, p.format, p.disc, p.audio, p.kind, !!p.prefer115]);

    const pairs = (rows) => (rows || []).map((x) => Array.isArray(x) ? x : [x.key, x.label]);
    // 当前值不在候选列表里时补一个同名选项，避免编辑旧规则时下拉框被重置成第一项
    // （例如年度超出最近 10 年、分类 key 已调整、豆瓣规则的空排序）。
    const opts = (rows, val) => {
      const list = pairs(rows).slice();
      const v = String(val ?? '');
      if (v !== '' && !list.some((x) => String(x[0]) === v)) list.unshift([v, v]);
      return list.map(([k, l]) => `<option value="${esc(k)}"${String(k) === v ? ' selected' : ''}>${esc(l)}</option>`).join('');
    };
    const sel = (id, label, rows, val) => `<div style="display:flex;flex-direction:column;gap:4px"><label style="color:var(--muted);font-size:11.5px">${label}</label><select class="select" id="${id}">${opts(rows, val)}</select></div>`;
    const num = (id, label, val, min, max) => `<div style="display:flex;flex-direction:column;gap:4px"><label style="color:var(--muted);font-size:11.5px">${label}</label><input class="input" id="${id}" type="number" min="${min}"${max ? ` max="${max}"` : ''} value="${esc(val)}"></div>`;

    const RES = [['any', '不限分辨率'], ['2160p', '4K / 2160P'], ['1080p', '1080P'], ['720p', '720P']];
    const FMT = [['any', '不限格式'], ['mkv', 'MKV'], ['mp4', 'MP4'], ['iso', 'ISO 原盘镜像'], ['ts', 'TS']];
    const DISC = [['any', '不限盘型'], ['原盘', '原盘 / ISO'], ['remux', 'REMUX'], ['web', 'WEB']];
    const AUDIO = [['any', '不限音轨'], ['atmos', '杜比全景声 Atmos'], ['truehd', 'TrueHD'], ['dts-hd', 'DTS-HD MA'], ['dts', 'DTS'], ['dd+', 'DD+ / EAC3'], ['ac3', 'AC3'], ['aac', 'AAC']];
    const KIND = [['any', '不限链接'], ['115', '115 直链'], ['magnet', '磁力'], ['ed2k', '电驴 ed2k'], ['cloud', '115 云下载']];

    function renderBasic(c) {
      $('#apBasic').innerHTML = `<div style="display:grid;grid-template-columns:repeat(auto-fit,minmax(140px,1fr));gap:10px">
        ${num('apInterval', '资源转存间隔（秒）', c.intervalSec, 1, 3600)}
        ${num('apScanInterval', '扫描间隔（秒）', c.scanIntervalSec, 30, 86400)}
        ${num('apMaxPerRun', '每轮最多转存部数（凑够即开转）', c.maxPerRun, 1, '')}
      </div>
      <div style="display:flex;gap:16px;flex-wrap:wrap;margin-top:10px">
        <label style="display:flex;gap:6px;align-items:center"><input type="checkbox" id="apDryRun" ${c.dryRun ? 'checked' : ''}> 试运行（不取链接、不转存）</label>
      </div>
      <div style="color:var(--muted);font-size:11.5px;margin-top:8px;line-height:1.7">扫描阶段只翻豆瓣 / TMDB 发现列表（不访问 Cue 网关），影视库已有、已转存、刚跳过（7 天内）或失败冷却中的影片会直接过滤；<b>一旦凑够「每轮最多转存部数」就立刻停止扫描、马上开始转存</b>，不会把所有规则几百页全扫一遍。每规则查询 Cue 网关不设单独条数上限（本轮最多查的就是凑到的这批候选，每部 1 次 search，不预解析磁力）。间隔作用于相邻两次网关资源访问之间；试运行不解析磁力、不写入跳过缓存。</div>`;
    }

    function renderPriority(p) {
      $('#apPriority').innerHTML = `<div style="display:grid;grid-template-columns:repeat(auto-fit,minmax(140px,1fr));gap:10px">
        ${sel('apPrioRes', '优先分辨率', RES, p.resolution)}
        ${sel('apPrioMinRes', '最低分辨率', RES, p.minResolution)}
        ${sel('apPrioFmt', '优先格式', FMT, p.format)}
        ${sel('apPrioDisc', '优先盘型', DISC, p.disc)}
        ${sel('apPrioAudio', '优先音轨', AUDIO, p.audio)}
        ${sel('apPrioKind', '优先链接类型', KIND, p.kind)}
      </div>
      <div style="display:flex;gap:16px;flex-wrap:wrap;margin-top:10px">
        <label style="display:flex;gap:6px;align-items:center"><input type="checkbox" id="apPrioEnabled" ${p.enabled ? 'checked' : ''}> 启用资源优先策略</label>
        <label style="display:flex;gap:6px;align-items:center"><input type="checkbox" id="apPrio115" ${p.prefer115 ? 'checked' : ''}> 同分时优先 115 直链</label>
      </div>`;
    }

    let editingIndex = -1;

    const sourceCats = (source, typ) => {
      if (source === 'douban') {
        const rows = [['all', '全部（综合）']].concat(((M.douban && M.douban[typ]) || []).map((x) => [x.key, x.label]));
        return rows;
      }
      const rows = ((M.tmdb && M.tmdb[typ]) || []).map((x) => [x.key, x.label]);
      return rows.length ? rows : [['all', '全部']];
    };

    function renderRuleForm(rule) {
      const r = rule || null;
      const src = r ? (r.source || 'tmdb') : 'tmdb';
      const typ = r ? (r.mediaType || 'movie') : 'movie';
      const cl = sourceCats(src, typ);
      // 保留规则原本保存的分类 key，即使它不在当前候选中（由 opts 自动补项）。
      const curCat = r && r.category ? r.category : 'all';
      const form = $('#apNewRule');
      form.innerHTML = `<div style="display:grid;grid-template-columns:repeat(auto-fit,minmax(140px,1fr));gap:10px">
        ${sel('apNSource', '数据来源', [['tmdb', 'TMDB'], ['douban', '豆瓣']], src)}
        ${sel('apNType', '媒体类型', [['movie', '电影'], ['tv', '电视剧']], typ)}
        ${sel('apNCat', '分类', cl, curCat)}
        ${sel('apNYear', '年度', M.years || [['', '全部年度']], r ? r.year : '')}
        ${sel('apNGenre', '类型', [['', '全部类型']].concat((M.genres && M.genres[typ]) || []), r ? r.genre : '')}
        ${sel('apNRegion', '地区', M.regions || [['', '全部地区']], r ? r.region : '')}
        ${sel('apNRating', '评分', M.ratings || [['', '不限评分']], r ? r.rating : '')}
        ${sel('apNSort', '排序', [['', '默认排序']].concat((M.sorts && M.sorts[typ]) || []), r ? r.sort : 'popularity.desc')}
        ${sel('apNKind', '链接类型', KIND, r ? r.kind : 'any')}
      </div>
      <div style="display:flex;gap:8px;align-items:center;margin-top:10px">
        <input class="input" id="apNName" style="flex:1;min-width:140px" placeholder="规则名称（留空自动生成）" value="${esc(r ? (r.name || '') : '')}">
        <button class="btn sm primary" id="apNCreate">${r ? '保存修改' : '添加规则'}</button>
        <button class="btn sm" id="apNCancel">取消</button>
      </div>`;
      const syncCats = (preset) => {
        const source = $('#apNSource').value;
        const t = $('#apNType').value;
        const c = $('#apNCat'), g = $('#apNGenre'), s = $('#apNSort');
        const p = preset || {};
        const nc = sourceCats(source, t);
        const wantCat = p.category && nc.some((x) => x[0] === p.category) ? p.category : 'all';
        c.innerHTML = opts(nc, wantCat);
        g.innerHTML = opts([['', '全部类型']].concat((M.genres && M.genres[t]) || []), p.genre || '');
        s.innerHTML = opts([['', '默认排序']].concat((M.sorts && M.sorts[t]) || []), p.sort || (source === 'douban' ? '' : 'popularity.desc'));
      };
      $('#apNType').onchange = () => syncCats(null);
      $('#apNSource').onchange = () => syncCats(null);
      $('#apNCancel').onclick = () => { form.style.display = 'none'; editingIndex = -1; };
      $('#apNCreate').onclick = async () => {
        const rule = {
          name: $('#apNName').value.trim(),
          enabled: true,
          source: $('#apNSource').value,
          mediaType: $('#apNType').value,
          category: $('#apNCat').value || 'all',
          year: $('#apNYear').value,
          genre: $('#apNGenre').value,
          region: $('#apNRegion').value,
          rating: $('#apNRating').value,
          sort: $('#apNSort').value,
          kind: $('#apNKind').value,
          maxItems: 0,
        };
        const editing = editingIndex >= 0 && cfg && (cfg.rules || [])[editingIndex];
        try {
          if (editing) {
            const old = cfg.rules[editingIndex];
            rule.enabled = old.enabled !== false;
            rule.id = old.id || '';
            const next = cfg.rules.slice();
            next[editingIndex] = rule;
            await api('/api/autoplan', { method: 'POST', body: { rules: next } });
            toast && toast('规则已更新', 'ok');
          } else {
            await api('/api/autoplan/rules', { method: 'POST', body: rule });
            toast && toast('规则已添加', 'ok');
          }
          editingIndex = -1;
          form.style.display = 'none';
          await load(false);
          renderRules(cfg);
        } catch (e) { toast && toast(e.message || (editing ? '保存规则失败' : '添加规则失败'), 'err'); }
      };
    }

    const kindLabel = (k) => (KIND.find((x) => x[0] === k) || [k, k])[1];

    function renderRules(c) {
      const rules = c.rules || [];
      $('#apRules').innerHTML = rules.length ? rules.map((r, i) => `<div style="display:flex;flex-wrap:wrap;gap:8px;align-items:center;padding:8px 10px;border:1px solid var(--border);border-radius:9px">
        <input type="checkbox" class="apREna" data-i="${i}" ${r.enabled ? 'checked' : ''} title="启用规则">
        <div style="flex:1;min-width:180px">
          <div style="font-weight:700">${esc(r.name || ruleDesc(r, M))}</div>
          <div style="color:var(--muted);font-size:11.5px">${esc(ruleDesc(r, M))}${r.kind && r.kind !== 'any' ? ' · 仅 ' + esc(kindLabel(r.kind)) : ''} · Cue 网关查询不限 · 失效资源自动换备选</div>
        </div>
        <button class="btn sm" data-edit="${i}">编辑</button>
        <button class="btn sm danger" data-del="${i}">删除</button>
      </div>`).join('') : '<div style="color:var(--muted);padding:12px 0">还没有规则。可在发现页设置筛选后点「加入自动转存」，或点上方「新建规则」。</div>';
      $('#apRules').querySelectorAll('[data-edit]').forEach((el) => {
        el.onclick = () => {
          const i = Number(el.dataset.edit);
          const r = (cfg.rules || [])[i];
          if (!r) return;
          editingIndex = i;
          renderRuleForm(r);
          const form = $('#apNewRule');
          form.style.display = 'block';
          if (form.scrollIntoView) form.scrollIntoView({ block: 'nearest' });
        };
      });
      $('#apRules').querySelectorAll('.apREna').forEach((el) => {
        el.onchange = async () => {
          const next = (cfg.rules || []).slice();
          next[Number(el.dataset.i)].enabled = el.checked;
          try { await api('/api/autoplan', { method: 'POST', body: { rules: next } }); await load(false); renderRules(cfg); }
          catch (e) { toast && toast(e.message || '保存失败', 'err'); }
        };
      });
      $('#apRules').querySelectorAll('[data-del]').forEach((el) => {
        el.onclick = async () => {
          const next = (cfg.rules || []).slice();
          next.splice(Number(el.dataset.del), 1);
          try { await api('/api/autoplan', { method: 'POST', body: { rules: next } }); toast && toast('规则已删除', 'ok'); await load(false); renderRules(cfg); }
          catch (e) { toast && toast(e.message || '删除失败', 'err'); }
        };
      });
    }

    function renderStatus(st, seenCount) {
      const prog = $('#apProgress');
      if (prog) prog.innerHTML = progressHTML(st);
      const cell = (k, v, color) => `<div style="padding:10px 12px;background:var(--panel-2);border:1px solid var(--border);border-radius:10px"><div style="color:var(--muted);font-size:11px">${esc(k)}</div><div style="font-size:16px;font-weight:700;margin-top:2px;${color ? 'color:' + color : ''}">${esc(v)}</div></div>`;
      $('#apStatus').innerHTML = [
        cell('运行状态', st.running ? '执行中' : '空闲', st.running ? '#00c8a0' : ''),
        cell('上次执行', fmtTime(st.lastRunAt)),
        cell('下次扫描', st.nextRunAt ? fmtTime(st.nextRunAt) : '随启用生效'),
        cell('本轮结果', st.lastResult || '尚未执行'),
        cell('本轮计数', `扫描 ${st.scanned || 0} · 转存 ${st.transferred || 0} · 跳过 ${st.skipped || 0} · 失败 ${st.failed || 0}`),
        cell('跳过缓存', (seenCount != null ? seenCount : 0) + ' 条'),
      ].join('');
      const hist = st.history || [];
      $('#apHistory').innerHTML = hist.length ? hist.map((h) => {
        const color = ACTION_COLOR[h.action] || 'var(--muted)';
        return `<div style="display:flex;flex-wrap:wrap;gap:8px;align-items:center;padding:6px 8px;border-bottom:1px solid var(--border)">
          <span style="color:var(--muted);font-family:monospace;font-size:11px">${esc(fmtTime(h.at))}</span>
          <span style="color:${color};font-weight:700;min-width:52px">${esc(ACTION_LABEL[h.action] || h.action)}</span>
          <span style="flex:1;min-width:110px">${esc(h.title || h.ruleName || '—')}</span>
          ${h.title && h.ruleName ? `<span style="color:var(--muted);font-size:11px;border:1px solid var(--border);border-radius:6px;padding:0 6px" title="触发该记录的规则">${esc(h.ruleName)}</span>` : ''}
          ${h.priority ? `<span style="color:var(--muted);font-size:11px">${esc(h.priority)}</span>` : ''}
          ${h.reason ? `<span style="color:var(--muted);font-size:11px">${esc(h.reason)}</span>` : ''}
        </div>`;
      }).join('') : '<div style="color:var(--muted)">暂无执行记录</div>';
    }

    // Track unsaved edits so background polling never wipes a form the user
    // is still filling in (basic + priority selects).
    const markDirty = (e) => {
      if (e.target.closest && e.target.closest('#apBasic')) basicDirty = true;
      if (e.target.closest && e.target.closest('#apPriority')) prioDirty = true;
    };
    root.addEventListener('change', markDirty);
    root.addEventListener('input', markDirty);

    async function load(full) {
      if (!alive || !root.isConnected) return;
      try {
        const data = await api('/api/autoplan');
        if (!alive || !data) return;
        cfg = data.config || {};
        $('#apEnabled').checked = !!cfg.enabled;
        if (full) {
          basicDirty = false;
          prioDirty = false;
          lastBasicSig = basicSig(cfg);
          lastPrioSig = prioSig(cfg.priority || {});
          renderBasic(cfg);
          renderPriority(cfg.priority || {});
          renderRules(cfg);
        } else {
          if (!basicDirty && basicSig(cfg) !== lastBasicSig) {
            lastBasicSig = basicSig(cfg);
            renderBasic(cfg);
          }
          if (!prioDirty && prioSig(cfg.priority || {}) !== lastPrioSig) {
            lastPrioSig = prioSig(cfg.priority || {});
            renderPriority(cfg.priority || {});
          }
        }
        renderStatus(data.status || {}, data.seenCount || 0);
      } catch (e) { toast && toast(e.message || '加载自动计划失败', 'err'); }
    }

    $('#apEnabled').onchange = async () => {
      try { await api('/api/autoplan', { method: 'POST', body: { enabled: $('#apEnabled').checked } }); toast && toast('自动计划已' + ($('#apEnabled').checked ? '启用' : '暂停'), 'ok'); await load(false); }
      catch (e) { toast && toast(e.message || '保存失败', 'err'); }
    };
    $('#apSaveBasic').onclick = async () => {
      const body = {
        intervalSec: Number($('#apInterval').value) || 60,
        scanIntervalSec: Number($('#apScanInterval').value) || 600,
        maxPerRun: Number($('#apMaxPerRun').value) || 3,
        onlyMissing: true,
        dryRun: $('#apDryRun').checked,
      };
      try { await api('/api/autoplan', { method: 'POST', body }); toast && toast('节奏设置已保存', 'ok'); await load(true); }
      catch (e) { toast && toast(e.message || '保存失败', 'err'); }
    };
    $('#apSavePriority').onclick = async () => {
      const body = { priority: {
        enabled: $('#apPrioEnabled').checked,
        resolution: $('#apPrioRes').value,
        minResolution: $('#apPrioMinRes').value,
        format: $('#apPrioFmt').value,
        disc: $('#apPrioDisc').value,
        audio: $('#apPrioAudio').value,
        kind: $('#apPrioKind').value,
        prefer115: $('#apPrio115').checked,
      } };
      try { await api('/api/autoplan', { method: 'POST', body }); toast && toast('优先转存设置已保存', 'ok'); await load(true); }
      catch (e) { toast && toast(e.message || '保存失败', 'err'); }
    };
    $('#apRun').onclick = async () => {
      try { const r = await api('/api/autoplan/run', { method: 'POST', body: {} }); toast && toast(r.message || '已开始执行', 'ok'); await load(false); }
      catch (e) { toast && toast(e.message || '启动失败', 'err'); }
    };
    $('#apStop').onclick = async () => {
      try { await api('/api/autoplan/stop', { method: 'POST', body: {} }); toast && toast('已发送停止指令', 'ok'); await load(false); }
      catch (e) { toast && toast(e.message || '停止失败', 'err'); }
    };
    $('#apClearSeen').onclick = async () => {
      try {
        const r = await api('/api/autoplan/seen/clear', { method: 'POST', body: {} });
        toast && toast(`已清空 ${r.cleared || 0} 条跳过缓存，下一轮会重新检查`, 'ok');
        await load(true);
      } catch (e) { toast && toast(e.message || '清空失败', 'err'); }
    };
    $('#apRefresh').onclick = () => load(true);
    $('#apToggleNew').onclick = () => {
      const form = $('#apNewRule');
      if (form.style.display === 'none') { editingIndex = -1; renderRuleForm(); form.style.display = 'block'; }
      else if (editingIndex >= 0) { editingIndex = -1; renderRuleForm(); }
      else { form.style.display = 'none'; }
    };

    timer = setInterval(() => { if (alive && root.isConnected && !document.hidden) load(false); }, 5000);
    load(true);
    return () => { alive = false; if (timer) clearInterval(timer); };
  }

  window.MSAutoPlan = { html, mount, addFromDiscover, watch, progressHTML };
})();
