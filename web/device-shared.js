/* ============================================================
   MetaStream 设备端共享功能页（手机版 / TV 版共用）
   - 发现（TMDB / 豆瓣、分类、筛选、分页）
   - 搜索（TMDB + 豆瓣）
   - 详情（演员 / 推荐 / 查找 115 资源 / 转存并播放）
   - 系统设置（外观 / 115 扫码与 Cookie / Cue 网关 / TMDB / 播放与硬件 / 访问安全）
   - 图层管理（底部面板 / 右侧抽屉 / 居中对话框）、确认框、TV 输入框编辑
   ============================================================ */
(function () {
  'use strict';

  const sh = () => window.MS.shared;
  const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
  const ic = (n) => (sh().ICON && sh().ICON[n]) || '';
  const fmtSize = (b) => (sh() && sh().fmtSize ? sh().fmtSize(b) : String(b));
  const fmtTime = (s) => (sh() && sh().fmtTime ? sh().fmtTime(s) : String(s));
  const fmtDate = (v) => (sh() && sh().fmtDate ? sh().fmtDate(v) : (v ? String(v).slice(0, 10) : ''));
  const api = (url, opts) => sh().api(url, opts);
  const toast = (msg, kind, ms) => sh().toast(msg, kind || 'info', ms || 3000);
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

  /* 账号权限：设备端与桌面端共用同一份窗口状态（S.auth.user） */
  const authUser = () => (sh().S && sh().S.auth && sh().S.auth.user) || {};
  const isAdmin = () => authUser().role === 'admin';
  const canPlay = () => !!authUser().canPlay;
  const canAdd = () => !!authUser().canAdd;
  const canRelay = () => !!authUser().canRelay;
  const ROLE_TEXT = { admin: '管理员', member: '成员', guest: '访客' };

  const ACCENTS = ['#00c8a0', '#22b8cf', '#4c6ef5', '#7c5cff', '#e64980', '#ff7a45', '#f5b800', '#40c057'];
  const QLABEL = { original: '原画', '1080': '1080P', '720': '720P', '480': '480P' };
  const ENC_LABEL = { nvenc: 'NVIDIA NVENC', qsv: 'Intel QSV', amf: 'AMD AMF', videotoolbox: 'VideoToolbox', software: '软件编码 x264' };
  const candTypeLabel = (t) => ({ movie: '电影', tv: '剧集', anime: '动画', doc: '纪录', other: '其他' }[t] || t || '影片');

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

  const DEFAULT_QR_CHANNELS = [
    { key: 'wechatmini', label: '微信小程序' }, { key: 'alipaymini', label: '支付宝小程序' }, { key: 'web', label: '网页版' },
    { key: 'android', label: '安卓 App' }, { key: 'qandroid', label: '安卓极速版' }, { key: 'ios', label: 'iPhone App' },
    { key: 'mac', label: 'macOS 客户端' }, { key: 'linux', label: 'Linux 客户端' }, { key: 'windows', label: 'Windows 客户端' },
    { key: 'tv', label: '电视端' },
  ];

  function libYearOptions() {
    const cur = new Date().getFullYear();
    const out = [['', '全部年度']];
    for (let y = cur; y >= cur - 10; y--) out.push([String(y), y + ' 年']);
    out.push(['2010s', '2010 - 2019']);
    out.push(['2000s', '2000 - 2009']);
    out.push(['older', '2009 年以前']);
    return out;
  }
  function optLabel(list, key) {
    const it = (list || []).find((x) => String(x.key ?? x[0]) === String(key ?? ''));
    return it ? (it.label ?? it[1]) : '';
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

  /* ============================================================
     设备状态 / 头部 / 底部导航
     ============================================================ */
  function devState(kind) {
    const S = sh().S;
    if (!S.dev) S.dev = {};
    if (!S.dev[kind]) S.dev[kind] = {};
    return S.dev[kind];
  }

  // [data-navto] 全局跳转：按当前设备自动加 m/ 或 tv/ 前缀
  document.addEventListener('click', (e) => {
    const n = e.target.closest('[data-navto]');
    if (!n) return;
    const dev = document.documentElement.dataset.device;
    if (dev !== 'mobile' && dev !== 'tv') return;
    e.preventDefault();
    // 跳转前清掉残留的图层（面板 / 模态框）
    document.querySelectorAll('#layers .ds-layer').forEach((el) => el.remove());
    const prefix = dev === 'mobile' ? 'm/' : 'tv/';
    sh().go(prefix + (n.dataset.navto || ''));
  });

  function tvHeaderHTML(active) {
    const items = [['library', '影视库', 'library', ''], ['discover', '发现', 'compass', 'discover'], ['search', '搜索', 'search', 'search'], ['settings', '设置', 'settings', 'settings']];
    return `<header class="ds-tvhead">
      <div class="tv-brand"><span class="tv-logo">M</span><span class="tv-bname">MetaStream<em>TV</em></span></div>
      <nav class="ds-tvnav">${items.map(([k, label, ico, to]) => `<button class="ds-tvnav-btn ${active === k ? 'on' : ''}" data-tv-focus data-navto="${to}">${ic(ico)}<span>${label}</span></button>`).join('')}</nav>
      <div class="ds-tvhead-right"><div class="tv-clock" data-tv-clock></div></div>
    </header>`;
  }

  function mobileTabbarHTML(active) {
    const items = [['discover', '发现', 'compass', 'discover'], ['library', '影视库', 'library', ''], ['settings', '设置', 'settings', 'settings']];
    return `<nav class="ds-tabbar">${items.map(([k, label, ico, to]) => `<button class="ds-tab ${active === k ? 'on' : ''}" data-navto="${to}">${ic(ico)}<span>${esc(label)}</span></button>`).join('')}</nav>`;
  }

  function pageShell(dev, active, bodyHTML, opts) {
    opts = opts || {};
    if (dev.kind === 'tv') {
      return `<div class="ds ds-page ds-tv">
        <div class="ds-tvbg" aria-hidden="true"></div>
        ${tvHeaderHTML(active)}
        <div class="ds-tvbody">${bodyHTML}</div>
        <footer class="ds-tvfoot"><span>方向键 移动</span><i></i><span>OK 确认 / 输入</span><i></i><span>返回键 返回上级</span></footer>
      </div>`;
    }
    return `<div class="ds ds-page ds-m">
      <header class="ds-mhead">
        ${opts.back != null ? `<button class="ds-mhead-btn" data-navto="${esc(opts.back)}" aria-label="返回">${ic('arrowLeft')}</button>` : ''}
        <div class="ds-mhead-title">${esc(opts.title || 'MetaStream')}</div>
        <div class="ds-mhead-actions">${opts.actions || ''}</div>
      </header>
      <div class="ds-mbody">${bodyHTML}</div>
      ${opts.tab ? mobileTabbarHTML(opts.tab) : ''}
    </div>`;
  }

  /* ============================================================
     图层（面板 / 模态框 / 确认框）
     ============================================================ */
  function openLayer(dev, opts) {
    opts = opts || {};
    const host = document.getElementById('layers');
    const wrap = document.createElement('div');
    wrap.className = 'ds-layer ds-layer--' + (opts.variant || 'sheet') + ' ds-' + dev.kind;
    wrap.innerHTML = `<div class="ds-layer-mask"></div><div class="ds-layer-panel" role="dialog" aria-modal="true" tabindex="-1">${opts.html || ''}</div>`;
    host.appendChild(wrap);
    const panel = wrap.querySelector('.ds-layer-panel');
    let closed = false;
    const layer = {
      wrap, panel, dev,
      close() {
        if (closed) return;
        closed = true;
        dev.layerPop(wrap);
        wrap.remove();
        if (opts.onClose) { try { opts.onClose(); } catch (e) {} }
      },
      setHTML(html, focusSel) {
        panel.innerHTML = html;
        if (dev.kind === 'tv') dev.layerRefresh(wrap, focusSel);
      },
      isClosed: () => closed,
    };
    wrap.querySelector('.ds-layer-mask').addEventListener('click', () => { if (opts.dismiss !== false) layer.close(); });
    wrap.addEventListener('click', (e) => {
      if (e.target.closest('[data-layer-close]')) layer.close();
    });
    if (dev.kind === 'tv') dev.layerPush(wrap, layer.close, { onBack: opts.onBack, onKey: opts.onKey });
    if (opts.onMount) opts.onMount(layer);
    if (dev.kind === 'tv') dev.layerRefresh(wrap, opts.focusSel);
    return layer;
  }

  function confirmBox(dev, opts) {
    opts = opts || {};
    return new Promise((resolve) => {
      let done = false;
      const finish = (v) => { if (done) return; done = true; resolve(v); };
      const layer = openLayer(dev, {
        variant: 'modal',
        focusSel: opts.danger ? '[data-cf-no]' : '[data-cf-ok]',
        html: `<div class="ds-confirm">
          <div class="ds-confirm-ico ${opts.danger ? 'danger' : ''}">${ic(opts.danger ? 'alert' : 'info')}</div>
          <h3>${esc(opts.title || '确认操作')}</h3>
          <div class="ds-confirm-desc">${opts.html || esc(opts.desc || '')}</div>
          <div class="ds-confirm-btns">
            <button class="ds-btn ghost" ${dev.tf} data-cf-no>${esc(opts.cancel || '取消')}</button>
            <button class="ds-btn ${opts.danger ? 'danger' : 'primary'}" ${dev.tf} data-cf-ok>${esc(opts.ok || '确定')}</button>
          </div>
        </div>`,
        onClose: () => finish(false),
      });
      layer.panel.addEventListener('click', (e) => {
        if (e.target.closest('[data-cf-ok]')) { finish(true); layer.close(); }
        else if (e.target.closest('[data-cf-no]')) { finish(false); layer.close(); }
      });
    });
  }

  function emptyBox(icon, title, desc, action) {
    return `<div class="ds-empty">${ic(icon)}<div class="ds-empty-t">${esc(title)}</div><div class="ds-empty-d">${esc(desc || '')}</div>${action || ''}</div>`;
  }
  function skeletonGrid(n) {
    return `<div class="ds-grid">${Array.from({ length: n || 10 }).map(() => `<div class="ds-skel"><div class="skeleton ds-skel-poster"></div><div class="skeleton ds-skel-line"></div><div class="skeleton ds-skel-line short"></div></div>`).join('')}</div>`;
  }

  /* ============================================================
     发现
     ============================================================ */
  const DEFAULT_DISC = () => ({ source: 'tmdb', type: 'movie', category: 'all', year: '', sort: '', genre: '', region: '', rating: '', page: 1, items: [], totalPages: 1, total: 0, loading: false, error: '', errorTitle: '', needsTmdb: false, reqId: 0, loaded: false });

  function catListFor(meta, source, type) {
    const m = meta || {};
    if (source === 'douban') return (m.douban && m.douban[type]) || [];
    return (m.tmdb && m.tmdb[type]) || [];
  }

  function mediaCard(it, tf, from) {
    const href = `detail?source=${encodeURIComponent(it.source)}&type=${encodeURIComponent(it.mediaType)}&mid=${encodeURIComponent(it.id)}${from ? '&from=' + encodeURIComponent(from) : ''}`;
    const sub = [it.year || (it.date ? String(it.date).slice(0, 4) : ''), it.mediaType === 'tv' ? '剧集' : '电影', it.source === 'douban' ? '豆瓣' : 'TMDB'].filter(Boolean).join(' · ');
    const inlib = !!it.inLibrary;
    return `<button class="ds-mcard${inlib ? ' in-library' : ''}" ${tf} data-open="${esc(href)}"${inlib ? ' title="已入库影视库，无需重复转存"' : ''}>
      <span class="ds-mcard-poster">
        ${it.poster ? `<img src="${esc(it.poster)}" loading="lazy" alt="${esc(it.title)}">` : `<span class="ds-mcard-ph">${ic('film')}</span>`}
        ${it.vote > 0 ? `<span class="ds-mcard-rate">${ic('star')}${Number(it.vote).toFixed(1)}</span>` : ''}
        ${it.mediaType === 'tv' ? '<span class="ds-mcard-flag">剧集</span>' : ''}
        ${it.overview ? `<span class="ds-mcard-ov">${esc(it.overview)}</span>` : ''}
        ${inlib ? `<span class="ds-mcard-hover-tip">${ic('check')} 已入库影视库</span>` : ''}
      </span>
      <span class="ds-mcard-t">${esc(it.title)}</span>
      <span class="ds-mcard-s">${esc(sub)}</span>
      ${inlib ? `<span class="ds-lib-badge">${ic('check')} 已入库</span>` : ''}
    </button>`;
  }

  let dsLibStatus = null;
  function loadDsLibStatus() {
    return api('/api/library/status').then((st) => { dsLibStatus = st || {}; return dsLibStatus; });
  }
  function applyDsInLibFlags(items) {
    if (!dsLibStatus || !Array.isArray(items)) return items || [];
    const tmdbSet = new Set(dsLibStatus.tmdb || []);
    const yrSet = new Set(dsLibStatus.titleYears || []);
    const titleSet = new Set(dsLibStatus.titles || []);
    const normT = (s) => String(s || '').toLowerCase().replace(/[^0-9a-z\u4e00-\u9fa5]+/g, '');
    items.forEach((it) => {
      const mt = it.mediaType === 'tv' ? 'tv' : 'movie';
      if (it.source === 'tmdb' && it.id && tmdbSet.has(mt + ':' + it.id)) { it.inLibrary = true; return; }
      const nt = normT(it.title);
      if (!nt || !titleSet.has(nt)) return;
      it.inLibrary = it.year ? yrSet.has(nt + '|' + it.year) : true;
    });
    return items;
  }

  function discoverFilterFields(meta, D) {
    const m = meta || {};
    return [
      ['year', '年度', m.years || [{ key: '', label: '全部年度' }]],
      ['genre', '类型', [{ key: '', label: '全部类型' }].concat((m.genres && m.genres[D.type]) || [])],
      ['region', '地区', m.regions || [{ key: '', label: '全部地区' }]],
      ['rating', '评分', m.ratings || [{ key: '', label: '不限评分' }]],
      ['sort', '排序', (m.sorts && m.sorts[D.type]) || [{ key: '', label: '热度降序' }]],
    ];
  }

  async function viewDiscover(view, r, ctx, dev) {
    const st = devState(dev.kind);
    if (!st.disc) st.disc = DEFAULT_DISC();
    const D = st.disc;
    const meta = () => sh().S.meta || {};
    const tf = dev.tf || '';
    dev.setBack && dev.setBack(() => dev.go(''));
    let alive = true;

    const cats = () => catListFor(meta(), D.source, D.type);
    const catLabel = () => { const c = cats().find((x) => x.key === D.category); return c ? c.label : '全部'; };
    const curFields = () => discoverFilterFields(meta(), D);
    const filterCount = () => {
      let n = 0;
      ['year', 'genre', 'region', 'rating'].forEach((k) => { if (D[k]) n++; });
      if (D.sort) n++;
      return n;
    };

    function controlsHTML() {
      const items = D.items || [];
      return `<div class="ds-disc">
        <div class="ds-toolrow">
          <div class="ds-segmented">
            <button class="ds-seg ${D.type === 'movie' ? 'on' : ''}" ${tf} data-seg="type" data-val="movie">电影</button>
            <button class="ds-seg ${D.type === 'tv' ? 'on' : ''}" ${tf} data-seg="type" data-val="tv">电视剧</button>
          </div>
          <div class="ds-segmented">
            <button class="ds-seg ${D.source === 'tmdb' ? 'on' : ''}" ${tf} data-seg="source" data-val="tmdb">TMDB</button>
            <button class="ds-seg ${D.source === 'douban' ? 'on' : ''}" ${tf} data-seg="source" data-val="douban">豆瓣</button>
          </div>
        </div>
        <div class="ds-toolsrow">
          <button class="ds-chip accent ${filterCount() ? 'on' : ''}" ${tf} id="dsFilterBtn">${ic('settings')}<span>筛选${filterCount() ? ' · ' + filterCount() : ''}</span></button>
          <button class="ds-chip" ${tf} id="dsAutoPlanBtn">${ic('download')}<span>加入自动转存</span></button>
          <span class="ds-sum" id="dsSum"></span>
        </div>
        <div class="ds-catrow" id="dsCatRow">${cats().map((c) => `<button class="ds-chip ${D.category === c.key ? 'on' : ''}" ${tf} data-cat="${esc(c.key)}">${esc(c.label)}</button>`).join('')}</div>
        <div id="dsAutoPlanProgress"></div>
        <div id="dsGridHost"></div>
        <div id="dsMore"></div>
      </div>`;
    }

    function summaryText() {
      const parts = [`${D.source === 'douban' ? '豆瓣' : 'TMDB'} · ${D.type === 'movie' ? '电影' : '电视剧'} · ${catLabel()}`];
      {
        const fields = curFields();
        ['year', 'genre', 'rating', 'sort'].forEach((k) => {
          const f = fields.find((x) => x[0] === k);
          if (f && D[k]) {
            const lab = optLabel(f[2], D[k]);
            if (lab) parts.push((k === 'sort' ? '排序：' : '') + lab);
          }
        });
      }
      return parts.join(' / ');
    }

    function resultsHTML() {
      if (D.loading && !(D.items || []).length) return { grid: skeletonGrid(12), more: '' };
      if (D.error) {
        let action = '';
        if (D.needsTmdb) action = `<button class="ds-btn primary" data-navto="settings?tab=tmdb">${ic('key')} 去配置 TMDB</button><button class="ds-btn" id="dsUseDouban">改用豆瓣来源</button>`;
        else action = `<button class="ds-btn" id="dsRetry">${ic('refresh')} 重试</button>`;
        return { grid: emptyBox('alert', D.errorTitle || '加载失败', D.error, action), more: '' };
      }
      if (!(D.items || []).length) return { grid: emptyBox('film', '暂无内容', '换个分类或筛选条件试试。'), more: '' };
      const grid = `<div class="ds-grid">${D.items.map((it) => mediaCard(it, tf)).join('')}</div>`;
      let more = '';
      if (D.page < D.totalPages) more = `<div class="ds-more"><button class="ds-btn" ${tf} id="dsMoreBtn" ${D.loading ? 'disabled' : ''}>${D.loading ? '加载中…' : `加载更多（第 ${D.page + 1} / ${D.totalPages} 页）`}</button></div>`;
      else more = `<div class="ds-more-end">已加载全部 ${D.items.length} 条</div>`;
      return { grid, more };
    }

    let stopApWatch = null;
    function paint() {
      if (stopApWatch) { try { stopApWatch(); } catch (e) {} stopApWatch = null; }
      view.innerHTML = pageShell(dev, 'discover', controlsHTML(), {
        title: '发现', tab: 'discover',
        actions: `<button class="ds-mhead-btn" data-navto="search" aria-label="搜索">${ic('search')}</button>`,
      });
      if (isAdmin() && window.MSAutoPlan && window.MSAutoPlan.watch) {
        stopApWatch = window.MSAutoPlan.watch(view.querySelector('#dsAutoPlanProgress'), api, () => alive);
      }
      paintResults();
    }

    function paintResults() {
      const host = view.querySelector('#dsGridHost');
      if (!host) return;
      const r2 = resultsHTML();
      host.innerHTML = r2.grid;
      const more = view.querySelector('#dsMore');
      if (more) more.innerHTML = r2.more;
      const sum = view.querySelector('#dsSum');
      if (sum) sum.textContent = summaryText();
      const fb = view.querySelector('#dsFilterBtn');
      if (fb) {
        const n = filterCount();
        fb.classList.toggle('on', n > 0);
        fb.innerHTML = `${ic('settings')}<span>筛选${n ? ' · ' + n : ''}</span>`;
      }
    }

    async function load(reset) {
      if (D.loading && !reset) return;
      if (reset) { D.page = 1; D.items = []; D.error = ''; D.errorTitle = ''; D.needsTmdb = false; }
      if (D.source === 'tmdb' && !sh().tmdbConfigured()) {
        D.loading = false;
        D.error = 'TMDB 在国内网络需要先配置专用代理与 API Key（访问令牌）。配置完成后即可使用 TMDB 发现页；豆瓣来源可直接使用。';
        D.errorTitle = '尚未配置 TMDB';
        D.needsTmdb = true;
        D.loaded = true;
        paintResults();
        if (dev.kind === 'tv') dev.pageRefresh('#dsUseDouban');
        return;
      }
      D.loading = true;
      const rid = ++D.reqId;
      paintResults();
      const reqPage = reset ? 1 : D.page + 1;
      const qs = new URLSearchParams({ source: D.source, type: D.type, category: D.category, page: String(reqPage) });
      ['year', 'sort', 'genre', 'region', 'rating'].forEach((k) => { if (D[k]) qs.set(k, D[k]); });
      try {
        const data = await api('/api/discover?' + qs.toString());
        if (rid !== D.reqId || !alive) return;
        const fresh = applyDsInLibFlags(data.items || []);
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
        if (rid !== D.reqId || !alive) return;
        if (!reset && (D.items || []).length) {
          toast('加载第 ' + reqPage + ' 页失败：' + (e.message || String(e)), 'err', 3600);
        } else {
          D.error = e.message || String(e);
          D.errorTitle = '加载失败';
          if (/TMDB|代理|Key|令牌/i.test(D.error)) D.needsTmdb = true;
        }
      }
      D.loading = false;
      D.loaded = true;
      paintResults();
      if (dev.kind === 'tv') dev.pageRefresh(reset ? '#dsGridHost [data-tv-focus], #dsRetry, #dsUseDouban' : '#dsMoreBtn');
    }

    function resetAndLoad() {
      D.loading = false;
      D.reqId++;
      D.page = 1; D.items = []; D.error = '';
      paint();
      load(true);
      if (dev.kind === 'tv') dev.pageRefresh();
    }

    /* ----- 筛选面板 ----- */
    function openFilter() {
      const fields = curFields();
      const cur = (k) => fields.find((x) => x[0] === k);
      const tvBody = `<div class="ds-sheet-head"><b>筛选</b><span class="ds-sheet-sub">OK 选择 · 返回 关闭</span><button class="ds-icon-btn" data-layer-close aria-label="关闭">${ic('x')}</button></div>
        <div class="ds-list">
          ${fields.map(([k, label, opts]) => `<button class="ds-frow" ${tf} data-frow="${k}"><span>${esc(label)}</span><b data-fval="${k}">${esc(optLabel(opts, D[k]) || opts[0]?.label || '')}</b></button>`).join('')}
          <button class="ds-btn danger-ghost" ${tf} data-freset>${ic('refresh')} 重置筛选</button>
          <button class="ds-btn primary" ${tf} data-layer-close>完成</button>
        </div>`;
      const mBody = `<div class="ds-sheet-head"><b>筛选</b><button class="ds-icon-btn" data-layer-close aria-label="关闭">${ic('x')}</button></div>
        <div class="ds-form">
          ${fields.map(([k, label, opts]) => `<div class="ds-field"><label>${esc(label)}</label><select class="ds-input" data-f="${k}">${opts.map((o) => `<option value="${esc(o.key)}" ${String(o.key) === String(D[k]) ? 'selected' : ''}>${esc(o.label)}</option>`).join('')}</select></div>`).join('')}
        </div>
        <div class="ds-sheet-foot"><button class="ds-btn" data-freset>重置筛选</button><button class="ds-btn primary" data-layer-close>完成</button></div>`;
      const layer = openLayer(dev, { variant: 'sheet', html: dev.kind === 'tv' ? tvBody : mBody });
      layer.panel.addEventListener('change', (e) => {
        const sel = e.target.closest('[data-f]');
        if (!sel) return;
        D[sel.dataset.f] = sel.value;
        D.page = 1; D.items = []; D.error = ''; D.loading = false;
        paint();
        load(true);
      });
      layer.panel.addEventListener('click', async (e) => {
        if (e.target.closest('[data-freset]')) {
          ['year', 'sort', 'genre', 'region', 'rating'].forEach((k) => { D[k] = ''; });
          layer.close();
          resetAndLoad();
          return;
        }
        const row = e.target.closest('[data-frow]');
        if (row) {
          const key = row.dataset.frow;
          const f = cur(key);
          if (!f) return;
          const opts = f[2];
          const optHtml = `<div class="ds-sheet-head"><b>${esc(f[1])}</b><button class="ds-icon-btn" data-layer-close aria-label="关闭">${ic('x')}</button></div>
            <div class="ds-list">${opts.map((o) => `<button class="ds-opt ${String(D[key]) === String(o.key) ? 'on' : ''}" ${tf} data-fopt="${key}" data-val="${esc(o.key)}"><span>${esc(o.label)}</span>${String(D[key]) === String(o.key) ? ic('check') : ''}</button>`).join('')}</div>`;
          const sub = openLayer(dev, { variant: 'sheet', html: optHtml });
          sub.panel.addEventListener('click', (ev) => {
            const o = ev.target.closest('[data-fopt]');
            if (!o) return;
            D[o.dataset.fopt] = o.dataset.val;
            D.page = 1; D.items = []; D.error = ''; D.loading = false;
            sub.close();
            const valEl = layer.panel.querySelector(`[data-fval="${key}"]`);
            if (valEl) valEl.textContent = optLabel(opts, D[key]) || opts[0]?.label || '';
            paint();
            load(true);
          });
          return;
        }
      });
    }

    /* ----- 事件 ----- */
    const onClick = (e) => {
      const seg = e.target.closest('[data-seg]');
      if (seg) {
        const k = seg.dataset.seg, v = seg.dataset.val;
        if (D[k] === v) return;
        D[k] = v;
        if (k === 'type') { D.category = 'all'; D.genre = ''; D.year = ''; D.region = ''; D.rating = ''; }
        if (k === 'source') { D.category = v === 'douban' ? 'hot' : 'all'; D.year = D.sort = D.genre = D.region = D.rating = ''; }
        resetAndLoad();
        return;
      }
      const cat = e.target.closest('[data-cat]');
      if (cat) {
        if (D.category === cat.dataset.cat && D.loaded) return;
        D.category = cat.dataset.cat;
        resetAndLoad();
        return;
      }
      if (e.target.closest('#dsFilterBtn')) { openFilter(); return; }
      if (e.target.closest('#dsAutoPlanBtn')) {
        if (window.MSAutoPlan) window.MSAutoPlan.addFromDiscover(api, toast, D, meta()).catch(() => {});
        return;
      }
      const open = e.target.closest('[data-open]');
      if (open) { dev.go(open.dataset.open); return; }
      if (e.target.closest('#dsMoreBtn')) { load(false); return; }
      if (e.target.closest('#dsRetry')) { load(true); return; }
      const ud = e.target.closest('#dsUseDouban');
      if (ud) { D.source = 'douban'; D.category = 'hot'; D.year = D.sort = D.genre = D.region = D.rating = ''; resetAndLoad(); }
    };
    view.addEventListener('click', onClick);
    ctx.onLeave(() => { alive = false; if (stopApWatch) { try { stopApWatch(); } catch (e) {} stopApWatch = null; } view.removeEventListener('click', onClick); });

    paint();
    if (!D.loaded) await load(true);
    else if (D.error) paintResults();
    else if (!(D.items || []).length) await load(true);
    else { paintResults(); if (dev.kind === 'tv') dev.pageRefresh('#dsGridHost [data-tv-focus]'); }

    loadDsLibStatus().then(() => {
      applyDsInLibFlags(D.items);
      if (alive) paintResults();
    }).catch(() => {});
  }

  /* ============================================================
     搜索
     ============================================================ */
  async function viewSearch(view, r, ctx, dev) {
    const q = (r.params.q || '').trim();
    const tf = dev.tf || '';
    if (q) devState(dev.kind).lastSearch = q;
    dev.setBack && dev.setBack(() => dev.go('discover'));
    let alive = true;
    view.innerHTML = pageShell(dev, 'search', `<div class="ds-searchpage">
      <div class="ds-searchbar">
        <span class="ds-search-ico">${ic('search')}</span>
        <input class="ds-input" id="dsQ" type="search" value="${esc(q)}" placeholder="搜索电影、电视剧（TMDB + 豆瓣）" autocomplete="off" ${tf}>
        <button class="ds-btn primary" id="dsGo" ${tf}>搜索</button>
      </div>
      <div id="dsSearchRes"></div>
    </div>`, { title: '搜索', back: 'discover' });

    const input = view.querySelector('#dsQ');
    const resEl = view.querySelector('#dsSearchRes');

    function sec(title, cls, badge, data, err, hint) {
      const items = (data && data.items) || [];
      let inner;
      if (err) inner = emptyBox('alert', title + ' 不可用', err, hint || '');
      else if (!items.length) inner = emptyBox('search', title + ' 无结果', '换一个关键词试试。');
      else inner = `<div class="ds-grid">${items.map((it) => mediaCard(it, tf, 'search')).join('')}</div>`;
      return `<section class="ds-search-sec">
        <div class="ds-sec-head"><h2>${esc(title)}</h2><span class="ds-badge ${cls}">${badge}</span></div>
        ${inner}
      </section>`;
    }

    async function load(qq) {
      if (!qq) {
        resEl.innerHTML = emptyBox('search', '输入关键词开始搜索', '支持 TMDB（经代理）与豆瓣直连，两边结果会同时展示。');
        return;
      }
      resEl.innerHTML = skeletonGrid(8);
      let res;
      try { res = await api('/api/search?q=' + encodeURIComponent(qq)); }
      catch (e) { if (alive) resEl.innerHTML = emptyBox('alert', '搜索失败', e.message || String(e), `<button class="ds-btn" ${tf} id="dsRetrySearch">${ic('refresh')} 重试</button>`); return; }
      if (!alive) return;
      const tm = res.tmdb || {}, db = res.douban || {};
      resEl.innerHTML = sec('TMDB 结果', 'blue', 'TMDB', tm, tm.error, `<button class="ds-btn primary" data-navto="settings?tab=tmdb">配置 TMDB</button>`)
        + sec('豆瓣结果', 'warn', '豆瓣直连', db, db.error, '');
      if (dev.kind === 'tv') dev.pageRefresh('#dsSearchRes [data-tv-focus], #dsSearchRes .ds-btn');
    }

    function doSearch() {
      const v = (input.value || '').trim();
      if (!v) { toast('请输入搜索关键词', 'info'); return; }
      if (v === q) load(v);
      else dev.go('search?q=' + encodeURIComponent(v));
    }
    input.addEventListener('keydown', (e) => {
      if (e.key !== 'Enter') return;
      // TV 端按 OK 由遥控器框架弹出虚拟键盘，这里不拦截
      if (dev.kind === 'tv') return;
      e.preventDefault(); e.stopPropagation(); doSearch();
    });
    const onClick = (e) => {
      if (e.target.closest('#dsGo')) { doSearch(); return; }
      if (e.target.closest('#dsRetrySearch')) { load(q); return; }
    };
    view.addEventListener('click', onClick);
    ctx.onLeave(() => { alive = false; view.removeEventListener('click', onClick); });

    await load(q);
  }

  /* ============================================================
     详情
     ============================================================ */
  async function viewDetail(view, r, ctx, dev) {
    const source = r.params.source || 'tmdb', type = r.params.type || 'movie', id = r.params.mid || '';
    const lastQ = devState(dev.kind).lastSearch || '';
    const backTo = r.params.from === 'search' ? ('search' + (lastQ ? '?q=' + encodeURIComponent(lastQ) : '')) : 'discover';
    const tf = dev.tf || '';
    dev.setBack && dev.setBack(() => dev.go(backTo));
    let alive = true;
    if (!id) { view.innerHTML = pageShell(dev, 'discover', emptyBox('alert', '参数缺失', '缺少影片 ID'), { title: '详情', back: backTo }); return; }

    const goDetail = () => dev.go(`detail?source=${encodeURIComponent(source)}&type=${encodeURIComponent(type)}&mid=${encodeURIComponent(id)}`);
    const onClick = (e) => {
      const open = e.target.closest('[data-open]');
      if (open) { dev.go(open.dataset.open); return; }
      if (e.target.closest('#dsFind')) { if (d && canAdd()) openResourcePanel(d, dev, ctx); return; }
      if (e.target.closest('#dsRetryDetail')) { goDetail(); }
    };
    view.addEventListener('click', onClick);
    ctx.onLeave(() => { alive = false; view.removeEventListener('click', onClick); });

    view.innerHTML = pageShell(dev, 'discover', `<div class="ds-detail"><div class="skeleton" style="height:16em;border-radius:1em"></div>${skeletonGrid(6)}</div>`, { title: '详情', back: backTo });
    let d = null;
    try {
      d = await api(`/api/detail?source=${encodeURIComponent(source)}&type=${encodeURIComponent(type)}&id=${encodeURIComponent(id)}`);
    } catch (e) {
      if (!alive) return;
      const tmdbErr = /TMDB|代理|Key|令牌/i.test(e.message || '');
      view.innerHTML = pageShell(dev, 'discover', emptyBox('alert', '获取详情失败', e.message || String(e), tmdbErr
        ? `<button class="ds-btn primary" data-navto="settings?tab=tmdb">去配置 TMDB</button><button class="ds-btn" ${tf} data-navto="discover">返回发现页</button>`
        : `<button class="ds-btn primary" ${tf} id="dsRetryDetail">${ic('refresh')} 重试</button><button class="ds-btn" ${tf} data-navto="discover">返回发现页</button>`), { title: '详情', back: backTo });
      if (dev.kind === 'tv') dev.pageRefresh();
      return;
    }
    if (!alive) return;

    const metaBits = [];
    if (d.vote > 0) metaBits.push(`<span class="ds-badge rate">${ic('star')}${Number(d.vote).toFixed(1)}${d.voteCount ? ` · ${Number(d.voteCount).toLocaleString()} 人评价` : ''}</span>`);
    if (d.year) metaBits.push(`<span class="ds-badge">${esc(d.year)}</span>`);
    if (d.date && d.date !== d.year) metaBits.push(`<span class="ds-badge">${esc(d.date)}</span>`);
    if (d.runtime) metaBits.push(`<span class="ds-badge">${d.runtime} 分钟</span>`);
    if (d.episodes) metaBits.push(`<span class="ds-badge">共 ${d.episodes} 集</span>`);
    if (d.seasons && d.seasons.length) metaBits.push(`<span class="ds-badge">${d.seasons.length} 季</span>`);
    (d.countries || []).slice(0, 3).forEach((c) => metaBits.push(`<span class="ds-badge">${esc(c)}</span>`));
    (d.genres || []).forEach((g) => metaBits.push(`<span class="ds-badge accent">${esc(g)}</span>`));
    metaBits.push(`<span class="ds-badge ${d.source === 'douban' ? 'warn' : 'blue'}">${d.source === 'douban' ? '豆瓣' : 'TMDB'}</span>`);

    const art = d.backdrop || d.poster || '';
    let html = `<div class="ds-detail">
      <div class="ds-dhero" style="${art ? `background-image:url('${esc(art)}')` : ''}">
        <div class="ds-dhero-shade"></div>
        <div class="ds-dhero-in">
          <div class="ds-dposter">${d.poster ? `<img src="${esc(d.poster)}" alt="${esc(d.title)}">` : `<div class="ds-dposter-ph">${ic('film')}</div>`}</div>
          <div class="ds-dinfo">
            <h1>${esc(d.title)}</h1>
            ${d.original && d.original !== d.title ? `<div class="ds-dorig">${esc(d.original)}</div>` : ''}
            <div class="ds-dmeta">${metaBits.join('')}</div>
            ${d.tagline ? `<div class="ds-dtag">“${esc(d.tagline)}”</div>` : ''}
            <div class="ds-dov">${esc(d.overview || '暂无简介')}</div>
            ${(d.directors && d.directors.length) ? `<div class="ds-dorig">导演：${esc(d.directors.join(' / '))}</div>` : ''}
            <div class="ds-dactions">
              ${canAdd() ? `<button class="ds-btn primary lg" ${tf} id="dsFind">${ic('search')} 查找 115 资源</button>`
                : `<span class="ds-badge">${ic('shield')} 当前账号为${esc(ROLE_TEXT[authUser().role] || '浏览')}，未开通「添加资源」权限，仅可浏览</span>`}
            </div>
          </div>
        </div>
      </div>`;
    if (d.cast && d.cast.length) {
      html += `<section class="ds-dsec"><h3>演员阵容</h3><div class="ds-cast">${d.cast.map((c) => `<div class="ds-cast-item">
        <div class="ds-cast-av">${c.profile ? `<img src="${esc(c.profile)}" loading="lazy" alt="">` : esc((c.name || '?').slice(0, 1))}</div>
        <div class="ds-cast-n">${esc(c.name)}</div><div class="ds-cast-r">${esc(c.character || '')}</div></div>`).join('')}</div></section>`;
    }
    if (d.similar && d.similar.length) {
      html += `<section class="ds-dsec"><h3>相似推荐</h3><div class="ds-grid">${d.similar.map((it) => mediaCard(it, tf, r.params.from === 'search' ? 'search' : '')).join('')}</div></section>`;
    }
    html += `</div>`;
    view.innerHTML = pageShell(dev, 'discover', html, { title: '详情', back: backTo });
    if (dev.kind === 'tv') dev.pageRefresh(canAdd() ? '#dsFind' : undefined);
  }

  /* ============================================================
     115 资源面板 + 转存
     ============================================================ */
  function quotaText(res) {
    const rq = res.requests || {};
    const used = (rq.search || 0) + (rq.resources || 0) + (rq.access || 0) + (rq.login || 0);
    if (res.cached) return '缓存命中 · 本次访问 Cue 网关 0 次（结果 5 分钟内复用）';
    return `本次访问 Cue 网关 ${used} 次：搜索 ${rq.search || 0} · 磁力解析 ${rq.access || 0}`;
  }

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

  function resourceItemHTML(r, c, tf) {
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
    const p = r.priority;
    const pBits = p ? [p.resolution, p.disc, p.format, p.audio].filter(Boolean) : [];
    const kindLabel = kind === 'magnet' ? '磁力链接' : kind === 'ed2k' ? '电驴链接' : '115 网盘';
    return `<div class="ds-res${inlib ? ' in-library' : ''}" data-kind="${kind}">
      <div class="ds-res-tags">
        <span class="ds-badge ${cloud ? 'warn' : 'accent'}">${cloud ? ic('link') : ic('cloud')} ${kindLabel}</span>
        ${pBits.length ? `<span class="ds-badge blue">${ic('chip')} ${esc(pBits.join(' · '))}</span>` : ''}
        ${r.resource_type_display ? `<span class="ds-badge">${esc(r.resource_type_display)}</span>` : ''}
        ${r.file_size ? `<span class="ds-badge">${esc(r.file_size)}</span>` : ''}
        <span class="ds-badge blue">匹配度 ${Math.round(c.score)}</span>
        ${inlib ? `<span class="ds-badge ok">${ic('check')} ${r.in_library_exact ? '已入库' : '本片已入库'}</span>` : ''}
      </div>
      <div class="ds-res-desc">${esc(r.description || (kind === 'ed2k' ? '电驴 eD2k 资源，可推送 115 云下载' : cloud ? '磁力资源' : '115 分享资源'))}</div>
      <div class="ds-res-meta">${metaBits.join('')}</div>
      ${inlib ? `<div class="ds-inlib-tip">${ic('check')}<span>${esc(inlibNote)}</span></div>` : ''}
      <div class="ds-res-link" data-ltext="${esc(r.id)}">${esc(link || '链接待解析 · 点击按钮时才向 Cue 网关解析')}</div>
      <div class="ds-res-actions">
        ${canAdd() ? `<button class="ds-btn sm ghost" ${tf} data-res-copy="1" data-cloud="${cloud ? 1 : 0}" data-link="${esc(link)}" data-rid="${esc(r.id)}">${ic('copy')} ${kind === 'magnet' ? '复制磁力' : kind === 'ed2k' ? '复制电驴' : '复制'}</button>
        ${cloud
          ? `<button class="ds-btn sm primary" ${tf} data-offline="1" data-link="${esc(link)}" data-rid="${esc(r.id)}" data-desc="${esc(r.description || '')}" ${inlibAttrs}>${ic('cloud')} 115云下载</button>`
          : `<button class="ds-btn sm primary" ${tf} data-transfer="1" data-link="${esc(link)}" data-code="${esc(r.extraction_code || '')}" data-rid="${esc(r.id)}" data-desc="${esc(r.description || '')}" ${inlibAttrs}>${ic('play')} 转存并播放</button>`}`
          : `<span class="ds-dim" style="font-size:12px">当前账号未开通「添加资源」权限，仅可浏览</span>`}
      </div>
    </div>`;
  }

  function resourcesBodyHTML(res, d, tf) {
    const cands = res.candidates || [];
    const sum115 = cands.reduce((a, c) => a + (c.total115 || 0), 0);
    const sumMag = cands.reduce((a, c) => a + (c.totalMagnet || 0), 0);
    const sumEd2k = cands.reduce((a, c) => a + (c.totalEd2k || 0), 0);
    let html = `<div class="ds-quota" style="flex-wrap:wrap">
      <span class="ds-badge accent">${ic('cloud')} 命中 ${cands.length} 个条目</span>
      <span class="ds-badge ${sum115 ? 'ok' : ''}">115 分享 ${sum115}</span>
      <span class="ds-badge ${sumMag ? 'warn' : ''}">磁力 ${sumMag}</span>
      <span class="ds-badge ${sumEd2k ? 'warn' : ''}">电驴 ${sumEd2k}</span>
      <span class="ds-badge">${ic('shield')} ${esc(quotaText(res))}</span>
    </div>
    <div class="ds-quota" style="flex-wrap:wrap;gap:8px;margin-bottom:10px">
      <button class="ds-btn sm primary" ${tf} data-res-filter="all">全部 (${sum115 + sumMag + sumEd2k})</button>
      <button class="ds-btn sm" ${tf} data-res-filter="115">仅 115 (${sum115})</button>
      <button class="ds-btn sm" ${tf} data-res-filter="magnet">仅磁力 (${sumMag})</button>
      <button class="ds-btn sm" ${tf} data-res-filter="ed2k">仅电驴 (${sumEd2k})</button>
      <button class="ds-btn sm" ${tf} data-res-filter="cloud">云下载 (${sumMag + sumEd2k})</button>
      <span class="ds-dim" style="font-size:12px">防风控：查找 0 次取链接，已取链接缓存 30 分钟；先复制再转存不重复取链接</span>
    </div>`;
    html += cands.map((c) => {
      const m = c.movie;
      let resHtml;
      if (!c.checked) {
        resHtml = `<div class="ds-res-note">本次未查询该条目的资源列表（每次查找只查询匹配度最高的一条）</div>`;
      } else if (c.resources && c.resources.length) {
        resHtml = c.resources.map((r) => resourceItemHTML(r, c, tf)).join('');
      } else {
        resHtml = `<div class="ds-res-note">该条目下暂无 115 或磁力资源${c.allCount ? `（共 ${c.allCount} 条其他网盘资源，已过滤）` : ''}</div>`;
      }
      const total = (c.total115 || 0) + (c.totalMagnet || 0) + (c.totalEd2k || 0);
      return `<div class="ds-cand">
        <div class="ds-cand-head">
          ${m.cover ? `<img src="${esc(m.cover)}" class="ds-cand-cover" alt="">` : ''}
          <div class="ds-cand-main">
            <div class="ds-cand-t">${esc(m.title)} ${m.release_year ? `<em>(${m.release_year})</em>` : ''}</div>
            <div class="ds-cand-s">Cue 网关 · ${candTypeLabel(m.movie_type)}${m.region ? ' · ' + esc(m.region) : ''} · 匹配度 ${Math.round(c.score)}</div>
          </div>
          <span class="ds-badge ${total ? 'accent' : ''}">${total ? `${c.total115 || 0} 个115 · ${c.totalMagnet || 0} 磁力 · ${c.totalEd2k || 0} 电驴` : (c.checked ? '无可用资源' : '未查询')}</span>
        </div>
        ${resHtml}
      </div>`;
    }).join('');
    return html;
  }

  function applyDsResFilter(panel, kind) {
    panel.querySelectorAll('.ds-res[data-kind]').forEach((el) => {
      const k = el.dataset.kind;
      const ok = kind === 'all' || k === kind || (kind === 'cloud' && (k === 'magnet' || k === 'ed2k'));
      el.style.display = ok ? '' : 'none';
    });
    panel.querySelectorAll('[data-res-filter]').forEach((b) => {
      const on = b.dataset.resFilter === kind;
      b.classList.toggle('primary', on);
    });
    panel.querySelectorAll('.ds-cand').forEach((card) => {
      const items = card.querySelectorAll('.ds-res[data-kind]');
      if (!items.length) return;
      let vis = 0;
      items.forEach((el) => { if (el.style.display !== 'none') vis++; });
      card.style.display = vis > 0 ? '' : 'none';
    });
  }

  function syncDsResolvedLink(panel, rid, link, code) {
    panel.querySelectorAll(`[data-rid="${rid}"]`).forEach((el) => { el.dataset.link = link; if (code) el.dataset.code = code; });
    panel.querySelectorAll(`[data-ltext="${rid}"]`).forEach((el) => { el.textContent = link; });
  }

  function transferPayload(btn, d) {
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

  function showTransferResult(res, d, dev, ctx, parentLayer) {
    const items = res.items || [];
    const mount = (sh().boot && sh().boot.mount) || 'MetaStream';
    const tf = dev.tf || '';
    const html = `<div class="ds-sheet-head"><div class="ds-okico">${ic('check')}</div><div class="ds-sheet-title"><b>转存成功 · 已生成 STRM</b><span>115 目录 <code>${esc(res.panPath || ('/' + mount + '/' + res.folder))}</code> · ${items.length} 个视频文件</span></div><button class="ds-icon-btn" data-layer-close aria-label="关闭">${ic('x')}</button></div>
      <div class="ds-tbody">
        ${items.length ? items.map((it) => `<div class="ds-file">
          <div class="ds-file-ico">${ic('play')}</div>
          <div class="ds-file-main">
            <div class="ds-file-n">${esc(it.fileName)}</div>
            <div class="ds-file-s">${fmtSize(it.size)}${it.season || it.episode ? ` · S${String(it.season || 0).padStart(2, '0')}E${String(it.episode || 0).padStart(2, '0')}` : ''}${it.strmPath ? ' · STRM 已写入' : ''}</div>
            ${it.strmPath ? `<div class="ds-strm">${esc(it.strmPath)}</div>` : ''}
          </div>
          <button class="ds-btn sm primary" ${tf} data-play="${esc(it.id)}">${ic('play')} 播放</button>
        </div>`).join('') : `<div class="ds-note">转存完成，但分享中未发现可播放的视频文件。</div>`}
      </div>
      <div class="ds-sheet-foot">
        <button class="ds-btn ghost" ${tf} data-layer-close>稍后再看</button>
        ${items.length ? `<button class="ds-btn primary" ${tf} id="dsPlayFirst">${ic('play')} 立即播放</button>` : ''}
      </div>`;
    const layer = openLayer(dev, { variant: 'modal', html, focusSel: items.length ? '[data-play]' : '[data-layer-close]' });
    layer.panel.addEventListener('click', (e) => {
      const p = e.target.closest('[data-play]');
      let pid = '';
      if (p) pid = p.dataset.play;
      else if (e.target.closest('#dsPlayFirst') && items.length) pid = items[0].id;
      if (!pid) return;
      layer.close();
      if (parentLayer && !parentLayer.isClosed()) parentLayer.close();
      dev.go('play/' + encodeURIComponent(pid));
    });
  }

  async function doTransferUI(btn, d, dev, ctx, parentLayer) {
    const old = btn.innerHTML;
    btn.disabled = true;
    btn.innerHTML = btn.dataset.link ? '转存中…' : '取链接并转存中…';
    try {
      const res = await api('/api/transfer', { method: 'POST', body: transferPayload(btn, d) });
      showTransferResult(res, d, dev, ctx, parentLayer);
    } catch (e) {
      toast(e.message || '转存失败', 'err', 5200);
      btn.disabled = false;
      btn.innerHTML = old;
    }
  }

  async function doOfflinePushUI(btn, d, dev, ctx, parentLayer) {
    const tf = dev.tf || '';
    const old = btn.innerHTML;
    btn.disabled = true;
    btn.innerHTML = '推送云下载中…';
    try {
      const body = transferPayload(btn, d);
      const lk = btn.dataset.link || '';
      body.magnet = lk.toLowerCase().startsWith('magnet:') ? lk : '';
      body.link = lk.toLowerCase().startsWith('ed2k://') ? lk : '';
      const res = await api('/api/offline/push', { method: 'POST', body });
      if (res.completed) {
        showTransferResult(res, d, dev, ctx, parentLayer);
        return;
      }
      btn.disabled = false;
      btn.innerHTML = old;
      const mount = (sh().boot && sh().boot.mount) || 'MetaStream';
      const ml = openLayer(dev, {
        variant: 'modal',
        html: `<div class="ds-sheet-head"><div class="ds-okico">${ic('cloud')}</div><div class="ds-sheet-title"><b>已推送到 115 云下载</b><span>目标目录 <code>${esc(res.panPath || ('/' + mount + '/' + (res.folder || '')))}</code></span></div><button class="ds-icon-btn" data-layer-close aria-label="关闭">${ic('x')}</button></div>
          <div class="ds-tbody"><p style="line-height:1.7;margin:0 0 10px">${esc(res.message || '磁力已提交离线下载。')}</p><div class="ds-note">后台会持续自动跟踪（重启不丢失、不受 20 分钟限制），115 云下载完成后自动入库并生成 STRM。非秒下资源也可在 115 云下载查看进度。</div></div>
          <div class="ds-sheet-foot"><button class="ds-btn primary" ${tf} data-layer-close>知道了</button></div>`,
        focusSel: '[data-layer-close]',
      });
      void ml;
    } catch (e) {
      toast(e.message || '115 云下载推送失败', 'err', 5600);
      btn.disabled = false;
      btn.innerHTML = old;
    }
  }

  function openResourcePanel(d, dev, ctx) {
    if (!canAdd()) { toast('当前账号未开通「添加资源」权限，不能查找 / 转存资源', 'info', 3200); return; }
    const tf = dev.tf || '';
    const headHtml = `<div class="ds-sheet-head"><div class="ds-sheet-title"><b>115 / 磁力 / 电驴资源 · ${esc(d.title)}</b><span>${esc(d.year || '')} · Cue 云端检索网关列出 4K / 杜比视界 / 原盘等磁力资源；仅点击复制 / 115云下载 时解析真实磁力</span></div><button class="ds-icon-btn" data-layer-close aria-label="关闭">${ic('x')}</button></div>`;
    const loadingHtml = `${headHtml}<div class="ds-tbody"><div class="ds-loading"><span class="spinner"></span><div>正在通过 Cue 网关检索磁力资源…</div><div class="ds-dim">先取资源引用，不在查找阶段预解析磁力</div></div></div>`;
    const layer = openLayer(dev, {
      variant: 'panel',
      html: loadingHtml,
      focusSel: '[data-layer-close]',
    });

    async function run() {
      layer.setHTML(loadingHtml, '[data-layer-close]');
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
        if (layer.isClosed()) return;
        let body;
        if (!res.candidates || !res.candidates.length) {
          body = emptyBox('search', 'Cue 网关暂未找到该片', '已按片名在 Cue 云端检索网关查询，没有找到匹配资源。可以换个关键词或稍后重试。', `<button class="ds-btn" ${tf} data-retry-find>${ic('refresh')} 重试</button>`);
        } else {
          body = resourcesBodyHTML(res, d, tf);
        }
        layer.setHTML(`${headHtml}<div class="ds-tbody">${body}</div>`, '[data-offline], [data-transfer], .ds-btn.primary, [data-layer-close]');
      } catch (e) {
        if (layer.isClosed()) return;
        const action = `<button class="ds-btn" ${tf} data-retry-find>${ic('refresh')} 重试</button><button class="ds-btn" ${tf} data-navto="settings?tab=cue">${ic('key')} 检查 Cue 网关设置</button>`;
        layer.setHTML(`${headHtml}<div class="ds-tbody">${emptyBox('alert', '检索失败', e.message || String(e), action)}</div>`, '[data-retry-find]');
      }
    }

    layer.panel.addEventListener('click', async (e) => {
      if (e.target.closest('[data-retry-find]')) { run(); return; }
      const fl = e.target.closest('[data-res-filter]');
      if (fl) { applyDsResFilter(layer.panel, fl.dataset.resFilter); return; }
      const cp = e.target.closest('[data-res-copy]');
      if (cp && !cp.disabled) {
        cp.disabled = true; const old = cp.innerHTML; cp.innerHTML = '获取中…';
        try {
          let link = String(cp.dataset.link || '').trim();
          if (cp.dataset.cloud === '1' && !link.toLowerCase().startsWith('magnet:') && !link.toLowerCase().startsWith('ed2k://')) link = '';
          let used = 0;
          if (!link) {
            const r = await api('/api/resources/link', { method: 'POST', body: { resourceId: parseInt(cp.dataset.rid, 10) || 0 } });
            if (!r.link) throw new Error('Cue 网关未返回有效磁力链接');
            link = r.link; used = r.access || 0;
            syncDsResolvedLink(layer.panel, parseInt(cp.dataset.rid, 10) || 0, link, r.extractionCode || '');
          }
          ctx.copyText(link, (cp.dataset.cloud === '1' ? '云下载链接已复制' : '分享链接已复制') + (used > 0 ? '（本次取链接 1 次）' : ''));
        } catch (err) { toast(err.message || '获取链接失败', 'err', 4500); }
        finally { cp.disabled = false; cp.innerHTML = old; }
        return;
      }
      const tr = e.target.closest('[data-transfer]');
      if (tr && !tr.disabled) {
        if (tr.dataset.inlib === '1') {
          const ok = await confirmBox(dev, {
            title: '避免重复转存',
            desc: (tr.dataset.inlibNote || '该影片已在影视库中') + '。重复转存会占用网盘空间，确定仍要继续吗？',
            ok: '仍要转存', cancel: '取消',
          });
          if (!ok) return;
        }
        await doTransferUI(tr, d, dev, ctx, layer); return;
      }
      const ol = e.target.closest('[data-offline]');
      if (ol && !ol.disabled) {
        if (ol.dataset.inlib === '1') {
          const ok = await confirmBox(dev, {
            title: '避免重复推送云下载',
            desc: (ol.dataset.inlibNote || '该影片已在影视库中') + '。确定仍要继续推送云下载吗？',
            ok: '继续推送', cancel: '取消',
          });
          if (!ok) return;
        }
        await doOfflinePushUI(ol, d, dev, ctx, layer);
      }
    });

    run();
  }

  /* ============================================================
     系统设置
     ============================================================ */
  function renderHWHTML(hw) {
    if (!hw) return `<div class="ds-dim">尚未检测</div>`;
    if (!hw.ffmpegOk) {
      return `<div class="ds-note warn">${ic('chip')} <div><b>${esc(hw.message || '内置 ffmpeg 不可用')}</b><br>已内置 ffmpeg，出现此提示说明解压或执行失败。请检查数据目录的 bin 子目录是否可写，或查看服务端日志。</div></div>`;
    }
    const encKeys = [['nvenc', 'NVIDIA NVENC（独显）'], ['qsv', 'Intel Quick Sync（核显/Arc）'], ['amf', 'AMD AMF（独显/核显）'], ['videotoolbox', 'Apple VideoToolbox'], ['software', '软件编码 libx264']];
    const encs = hw.encoders || {};
    const gpus = hw.gpus || [];
    const driNodes = hw.driNodes || [];
    const isLinux = hw.platform === 'linux';
    return `<div class="ds-hwline"><span class="ds-badge ok">${ic('check')} ffmpeg 可用</span><code>${esc(hw.ffmpegVersion || '')}</code><span class="ds-dim ds-break">${esc(hw.ffmpegPath || '')}</span></div>
      <div class="ds-label">检测到的显卡（核显 / 独显）</div>
      ${gpus.length ? `<div class="ds-hwgrid">${gpus.map((g) => `<div class="ds-hwcard">
          <div class="ds-hwcard-top"><span class="ds-badge ${g.kind === '独显' ? 'blue' : 'accent'}">${esc(g.kind)}</span><span class="ds-badge">${esc((g.vendor || '').toUpperCase())}</span></div>
          <div class="ds-hwcard-n">${esc(g.name)}</div>
          <div class="ds-dim">${g.vram ? '显存 ' + fmtSize(g.vram) + ' · ' : ''}${g.driver ? '驱动 ' + esc(g.driver) : ''}</div>
        </div>`).join('')}</div>` : `<div class="ds-dim">${isLinux ? '未检测到 Intel / AMD / NVIDIA 显卡（请检查核显驱动或容器权限）' : '未检测到显卡信息（驱动未上报）'}</div>`}
      ${isLinux ? (driNodes.length
        ? `<div class="ds-dim">DRI 渲染节点：${driNodes.map((n) => `<code>${esc(n)}</code>`).join(' ')}</div>`
        : `<div class="ds-note warn">${ic('chip')} <div>${gpus.length ? '检测到核显但容器内没有 /dev/dri 渲染节点，QSV/VAAPI 无法使用。请在 docker-compose 中开启 devices: /dev/dri:/dev/dri 并重启容器。' : '容器内未发现 /dev/dri 渲染节点；若为 Docker 部署，请确认宿主机有 /dev/dri 并在 compose 中挂载 devices: /dev/dri:/dev/dri。'}</div></div>`) : ''}
      <div class="ds-label">硬件编码器实测</div>
      <div class="ds-enclist">${encKeys.map(([k, label]) => `<div class="ds-encitem">
          <span class="ds-encst ${encs[k] ? 'yes' : 'no'}">${encs[k] ? ic('check') : ic('x')}</span>
          <span>${label}</span>
          ${hw.recommended === k ? '<span class="ds-badge accent">推荐</span>' : ''}
        </div>`).join('')}</div>
      ${(hw.hwaccels && hw.hwaccels.length) ? `<div class="ds-dim" style="margin-top:.6em">ffmpeg 硬件加速方式：${hw.hwaccels.map((a) => `<code>${esc(a)}</code>`).join(' ')}</div>` : ''}`;
  }

  /* 非管理员：设备端「设置」只展示个人设置（权限总览 / 默认播放方式 / 修改密码 / 退出），后台配置全部隐藏 */
  async function viewProfileSettings(view, r, ctx, dev) {
    const tf = dev.tf || '';
    const u = authUser();
    dev.setBack && dev.setBack(() => dev.go(''));
    const badge = (on) => on ? `<span class="ds-badge ok">${ic('check')} 已开通</span>` : `<span class="ds-badge">未开通</span>`;
    const kv = (label, val) => `<div style="display:flex;justify-content:space-between;align-items:center;gap:10px;padding:9px 0;border-bottom:1px solid var(--border)"><span>${label}</span>${val}</div>`;
    view.innerHTML = pageShell(dev, 'settings', `<div class="ds-card">
        <div class="ds-card-head"><div class="ds-card-ico">${ic('shield')}</div><div><h3>${esc(u.username || '')} · ${esc(ROLE_TEXT[u.role] || u.role || '')}</h3><p>当前账号能做什么由管理员在电脑端「系统设置 → 账号管理」中配置；后台配置仅管理员可见。</p></div></div>
        ${kv('播放视频', badge(!!u.canPlay))}
        ${kv('发现页添加资源（查找 / 转存 / 115 云下载）', badge(!!u.canAdd))}
        ${kv('NAS 纯转发（服务器转发 / 转封装 / 转码）', badge(!!u.canRelay))}
      </div>
      <div class="ds-card">
        <div class="ds-card-head"><div class="ds-card-ico">${ic('play')}</div><div><h3>默认播放方式</h3><p>${u.canRelay ? '起播时优先走 115 CDN 302 直连，或由 NAS 纯转发视频流。' : '当前账号未开通 NAS 纯转发权限，固定使用 115 CDN 302 直连。'}</p></div></div>
        <div class="ds-form"><div class="ds-field"><label>播放方式</label>
          <select class="ds-input" id="dpPlayMode" ${u.canRelay ? '' : 'disabled'}>
            <option value="302" ${u.playMode !== 'relay' ? 'selected' : ''}>115 CDN 302 直连（推荐，不经 NAS 上传）</option>
            <option value="relay" ${u.playMode === 'relay' ? 'selected' : ''}>NAS 纯转发（不跳 302，由服务器转发原始流）</option>
          </select></div></div>
        <div class="ds-actions"><button class="ds-btn primary" id="dpPlaySave" ${u.canRelay ? '' : 'disabled'} ${tf}>${ic('check')} 保存默认播放方式</button></div>
      </div>
      <div class="ds-card">
        <div class="ds-card-head"><div class="ds-card-ico">${ic('lock')}</div><div><h3>修改密码</h3><p>修改后其它设备上该账号的登录会失效，当前设备保持登录。</p></div></div>
        <div class="ds-form">
          <div class="ds-field"><label>当前密码</label><input class="ds-input" id="dpPwOld" type="password" autocomplete="current-password" ${tf}></div>
          <div class="ds-field"><label>新密码（4–64 位）</label><input class="ds-input" id="dpPwNew" type="password" autocomplete="new-password" ${tf}></div>
          <div class="ds-field"><label>确认新密码</label><input class="ds-input" id="dpPwNew2" type="password" autocomplete="new-password" ${tf}></div>
        </div>
        <div class="ds-actions"><button class="ds-btn primary" id="dpPwSave" ${tf}>${ic('check')} 修改密码</button><button class="ds-btn" id="dpLogout" ${tf}>${ic('logout')} 退出登录</button></div>
      </div>`, { title: '个人设置', tab: 'settings' });
    const q = (sel) => view.querySelector(sel);
    const ps = q('#dpPlaySave');
    if (ps) ps.addEventListener('click', async () => {
      try {
        const res = await api('/api/auth/prefs', { method: 'POST', body: { playMode: q('#dpPlayMode').value } });
        if (res.user && sh().S && sh().S.auth) sh().S.auth.user = res.user;
        toast('默认播放方式已保存', 'ok', 2200);
      } catch (e) { toast(e.message || '保存失败', 'err', 3400); }
    });
    const pw = q('#dpPwSave');
    if (pw) pw.addEventListener('click', async () => {
      const oldPw = q('#dpPwOld').value, np = q('#dpPwNew').value, np2 = q('#dpPwNew2').value;
      if (!oldPw) { toast('请输入当前密码', 'info', 2600); return; }
      if (np !== np2) { toast('两次新密码不一致', 'err', 3000); return; }
      try {
        const res = await api('/api/auth/password', { method: 'POST', body: { oldPassword: oldPw, newPassword: np } });
        if (res.user && sh().S && sh().S.auth) sh().S.auth.user = res.user;
        ['dpPwOld', 'dpPwNew', 'dpPwNew2'].forEach((id) => { const el = q('#' + id); if (el) el.value = ''; });
        toast('密码已修改，其它设备上的该账号登录已失效', 'ok', 3000);
      } catch (e) { toast(e.message || '修改失败', 'err', 3600); }
    });
    const lo = q('#dpLogout');
    if (lo) lo.addEventListener('click', async () => {
      const ok = await confirmBox(dev, { title: '退出登录？', ok: '退出登录', danger: true, html: '<div>退出后需要重新输入账号与密码才能继续浏览。</div>' });
      if (!ok) return;
      if (ctx && ctx.logout) ctx.logout();
    });
    if (dev.kind === 'tv') dev.pageRefresh();
  }

  async function viewSettings(view, r, ctx, dev) {
    if (!isAdmin()) { await viewProfileSettings(view, r, ctx, dev); return; }
    /* Android 壳内（window.MSApp 提供 setServer）额外显示「服务器地址」，用于修改要连接的服务器 */
    const app = window.MSApp;
    const appMode = !!(app && typeof app.setServer === 'function');
    const curServer = (() => {
      try {
        if (appMode && typeof app.getServer === 'function') {
          const s = app.getServer();
          if (s) return String(s);
        }
      } catch (e) {}
      return location.origin || '';
    })();
    const tabs = [
      ...(appMode ? [['server', '服务器地址', 'server']] : []),
      ['appearance', '外观皮肤', 'palette'],
      ['pan115', '115 网盘', 'cloud'],
      ['cue', 'Cue 检索网关', 'key'],
      ['pansou', 'PanSou 资源', 'search'],
      ['tmdb', 'TMDB 与代理', 'film'],
      ['play', '播放与硬件加速', 'chip'],
      ['dirs', '目录分类', 'folder'],
      ['autoplan', '自动转存', 'download'],
      ['security', '访问安全', 'shield'],
      ['logs', '日志中心', 'list'],
      ['about', '关于', 'info'],
    ];
    let tab = tabs.some((t) => t[0] === r.params.tab) ? r.params.tab : 'appearance';
    const tf = dev.tf || '';
    let alive = true;
    const painted = {};
    const qr = { token: 0, active: false, busy: false, channel: 'wechatmini', channels: null, show: false, uid: '', image: '', statusText: '', statusKind: '', expired: false };
    dev.setBack && dev.setBack(() => dev.go(''));
    const boot = () => sh().boot || {};

    const paneEl = (k) => view.querySelector(`.ds-pane[data-pane="${k}"]`);

    /* ---------- 各面板 HTML ---------- */
    function paneHTML(k) {
      if (k === 'server') return serverHTML();
      if (k === 'appearance') return appearanceHTML();
      if (k === 'pan115') return panHTML();
      if (k === 'cue') return cueHTML();
      if (k === 'pansou') return panSouHTML();
      if (k === 'tmdb') return tmdbHTML();
      if (k === 'play') return playHTML();
      if (k === 'security') return securityHTML();
      if (k === 'dirs') return dirsHTML();
      if (k === 'autoplan') return `<div class="ds-card"><div class="ds-card-head"><div class="ds-card-ico">${ic('download')}</div><div><h3>发现页自动计划转存</h3><p>按发现页筛选规则自动扫描并转存，支持秒级间隔与优先版本策略。</p></div></div><div id="dsAutoPlanHost"></div></div>`;
      if (k === 'logs') return `<div class="ds-card"><div class="ds-card-head"><div class="ds-card-ico">${ic('list')}</div><div><h3>日志中心</h3><p>结构化日志、请求追踪、敏感字段脱敏与轮转文件。</p></div></div><div id="dsLogCenterHost"></div></div>`;
      if (k === 'about') return aboutShellHTML();
      return '';
    }

    function serverHTML() {
      const def = (() => {
        try { return appMode && typeof app.getDefaultServer === 'function' ? String(app.getDefaultServer() || '') : ''; } catch (e) { return ''; }
      })();
      return `<div class="ds-card">
        <div class="ds-card-head"><div class="ds-card-ico">${ic('server')}</div><div><h3>服务器地址</h3><p>修改手机要连接的 MetaStream 服务器。保存后会立即断开当前页面并重新连接新地址。</p></div></div>
        <div class="ds-label">当前正在连接</div>
        <div class="ds-srvcur" id="dsSrvCur">${esc(curServer)}</div>
        <div class="ds-form">
          <div class="ds-field"><label>新的服务器地址</label>
            <input class="ds-input" id="dsSrvInput" value="${esc(curServer)}" placeholder="http://192.168.31.178:8080" inputmode="url" autocapitalize="off" autocorrect="off" spellcheck="false" ${tf}>
            <div class="ds-hint">填写电脑或 NAS 的局域网地址，例如 http://192.168.31.178:8080；不写端口时自动补 8080。手机需与服务器在同一 Wi-Fi / 局域网内。</div>
          </div>
        </div>
        <div class="ds-actions"><button class="ds-btn primary" id="dsSrvSave" ${tf}>${ic('check')} 保存并重新连接</button>${def ? `<button class="ds-btn" id="dsSrvReset" ${tf}>${ic('refresh')} 填入默认地址</button>` : ''}</div>
        <hr class="ds-hr">
        <div class="ds-hint">切换服务器不会清空原服务器上的数据（访问密码、115 账号、影视库都在服务器端）；新服务器需要单独输入访问密码。用 USB 调试且已执行 adb reverse 时可填 http://127.0.0.1:8080。</div>
      </div>`;
    }

    function appearanceHTML() {
      const ui = sh().S.ui || boot().ui || { theme: 'dark', accent: '#00c8a0' };
      const theme = ui.theme || 'dark', accent = (ui.accent || '#00c8a0').toLowerCase();
      const bgColor = (ui.bgColor || '').toLowerCase();
      const bgImage = ui.bgImage || '';
      const bgPresets = sh().BG_PRESETS || [['', '默认']];
      return `<div class="ds-card">
        <div class="ds-card-head"><div class="ds-card-ico">${ic('palette')}</div><div><h3>皮肤与主题色</h3><p>选择界面明暗模式与主题色，设置会实时生效并保存在本地服务配置中。</p></div></div>
        <div class="ds-label">主题模式</div>
        <div class="ds-segmented ds-themeseg">
          ${[['dark', '深色', 'moon'], ['light', '浅色', 'sun'], ['system', '跟随系统', 'settings']].map(([key, label, ico]) => `<button class="ds-seg ${theme === key ? 'on' : ''}" ${tf} data-theme-set="${key}">${ic(ico)}<span>${label}</span></button>`).join('')}
        </div>
        <div class="ds-label">主题色</div>
        <div class="ds-swatches">
          ${ACCENTS.map((c) => `<button class="ds-swatch ${accent === c ? 'on' : ''}" ${tf} data-accent-set="${c}" style="background:${c}" aria-label="${c}"></button>`).join('')}
          <label class="ds-swatch ds-swatch-custom" title="自定义颜色">${ic('palette')}<input type="color" id="dsCustomAccent" value="${esc(accent)}" ${tf}></label>
          <span class="ds-hex" id="dsAccentHex">${esc(accent.toUpperCase())}</span>
        </div>
        <div class="ds-preview"><span class="ds-pv-btn">主按钮</span><span class="ds-pv-chip">强调标签</span><span class="ds-pv-chip dim">普通标签</span><span class="ds-dim">当前主题色实时预览，点击色块自动保存</span></div>
      </div>
      <div class="ds-card">
        <div class="ds-card-head"><div class="ds-card-ico">${ic('image')}</div><div><h3>背景颜色与自定义背景图</h3><p>可选页面背景底色；上传背景图后全站自动切换为液态玻璃主题（毛玻璃 + 背景图）。</p></div></div>
        <div class="ds-label">背景颜色</div>
        <div class="ds-swatches">
          ${bgPresets.map(([v, label]) => `<button class="ds-swatch ${bgColor === v ? 'on' : ''}" ${tf} data-bgcolor-set="${esc(v)}" style="${v ? 'background:' + v : 'background:linear-gradient(135deg,#0c0e13 50%,#f1f3f8 50%)'}" title="${esc(label)}" aria-label="${esc(label)}"></button>`).join('')}
          <label class="ds-swatch ds-swatch-custom" title="自定义背景颜色">${ic('palette')}<input type="color" id="dsCustomBgColor" value="${esc(bgColor || '#10141c')}" ${tf}></label>
          <span class="ds-hex" id="dsBgColorHex">${esc(bgColor ? bgColor.toUpperCase() : '默认')}</span>
        </div>
        <div class="ds-label" style="margin-top:14px">自定义背景图（液态玻璃）</div>
        <div class="ds-bg-row">
          <div class="ds-bg-preview ${bgImage ? 'has' : ''}" id="dsBgPreview" style="${bgImage ? `background-image:url('/api/ui/background?v=${esc(bgImage)}')` : ''}">${bgImage ? '' : '未设置'}</div>
          <div class="ds-bg-actions">
            <input type="file" id="dsBgFile" accept="image/jpeg,image/png,image/webp,image/gif" hidden>
            <button class="ds-btn primary" id="dsBgUpload" ${tf}>${ic('image')} ${bgImage ? '更换背景图' : '上传背景图'}</button>
            <button class="ds-btn" id="dsBgRemove" ${bgImage ? '' : 'disabled'} ${tf}>${ic('trash')} 移除背景图</button>
            ${bgImage ? `<span class="ds-badge accent">${ic('check')} 液态玻璃已启用</span>` : ''}
          </div>
        </div>
        <div class="ds-hint">支持 JPG / PNG / WebP / GIF，最大 12MB。上传后全站（桌面 · 手机 · TV）自动切换为液态玻璃主题；移除后恢复普通皮肤。</div>
      </div>`;
    }

    function qrFrameHTML() {
      if (qr.image) return `<img src="${esc(qr.image)}&t=${Date.now()}" alt="115 登录二维码">`;
      if (qr.busy) return `<div class="ds-qrph"><span class="spinner"></span></div>`;
      if (qr.expired) return `<div class="ds-qrph">${ic('qr')}<span>二维码已失效<br>请重新获取</span></div>`;
      return `<div class="ds-qrph">${ic('qr')}<span>选择上方渠道<br>点击「获取登录二维码」</span></div>`;
    }
    function channelsHTML() {
      const chs = qr.channels || DEFAULT_QR_CHANNELS;
      return chs.map((c) => `<button class="ds-chip ${c.key === qr.channel ? 'on' : ''}" ${tf} data-qr-ch="${esc(c.key)}" title="${esc(c.label)}">${esc(c.label)}</button>`).join('');
    }

    function panHTML() {
      const p = boot().pan115 || {};
      const acc = p.account, has = p.hasCookie;
      const expired = !!(has && p.authExpired);
      let accHtml = expired ? `<div class="ds-note" style="border-color:color-mix(in srgb,var(--danger) 42%,var(--border));background:color-mix(in srgb,var(--danger) 9%,var(--panel))">${ic('alert')} <div><b style="color:var(--danger)">115 网盘登录已失效</b><br>服务端保存的 Cookie 已过期（115 返回「请重新登录」），影视库所有影片都无法获取 302 直连地址。请在下方重新扫码登录或粘贴新的 Cookie，保存后立即恢复播放。</div></div>` : '';
      if (has) {
        if (acc) {
          const total = acc.spaceTotal || 0, use = acc.spaceUse || 0, remain = acc.spaceRemain || Math.max(0, total - use);
          const pct = total > 0 ? Math.min(100, Math.round((use / total) * 100)) : 0;
          const initial = esc((acc.userName || '1').slice(0, 1).toUpperCase());
          const vipLabel = acc.forever ? '永久 VIP' : (acc.vip ? 'VIP' + acc.vip : '普通用户');
          accHtml = `<div class="ds-acc">
            <div class="ds-acc-top">
              <div class="ds-acc-av">${acc.face ? `<img src="${esc(sh().imgProxy(acc.face))}" alt="">` : initial}</div>
              <div class="ds-acc-main">
                <div class="ds-acc-name">${esc(acc.userName || '115 用户')}
                  <span class="ds-badge ${acc.vip || acc.forever ? 'warn' : ''}">${esc(vipLabel)}</span>
                  <span class="ds-badge ok">${ic('check')} 已登录</span>
                </div>
                <div class="ds-dim">115 账号 UID ${esc(String(acc.userId || '—'))} · 为保护隐私，不展示手机号</div>
                <div class="ds-cap"><i style="width:${pct}%"></i></div>
                <div class="ds-cap-legend"><span>已用 ${fmtSize(use)} · 共 ${total ? fmtSize(total) : '未知'}</span><span>剩余 ${fmtSize(remain)} · ${pct}%</span></div>
              </div>
            </div>
            <div class="ds-acc-stats">
              <div><small>总容量</small><b>${total ? fmtSize(total) : '—'}</b></div>
              <div><small>已使用</small><b>${total ? fmtSize(use) : '—'}</b></div>
              <div><small>到期时间</small><b>${esc(expireText(acc))}</b></div>
            </div>
            <div class="ds-actions"><button class="ds-btn sm" ${tf} data-pan="refresh">${ic('refresh')} 刷新账号信息</button><button class="ds-btn sm danger" ${tf} data-pan="logout">${ic('trash')} 退出登录</button><span class="ds-dim">更新于 ${esc(fmtDate(acc.updatedAt))}</span></div>
          </div>`;
        } else {
          accHtml = `<div class="ds-note">${ic('cloud')} <div><b>已配置 115 Cookie</b><br>点击刷新可从 115 获取头像、昵称、容量与到期时间。</div></div>
            <div class="ds-actions"><button class="ds-btn sm" ${tf} data-pan="refresh">${ic('refresh')} 刷新账号信息</button><button class="ds-btn sm danger" ${tf} data-pan="logout">${ic('trash')} 退出登录</button></div>`;
        }
      } else {
        accHtml = `<div class="ds-note">${ic('cloud')} <div><b>尚未登录 115 网盘</b><br>扫码登录或粘贴 Cookie 后才能转存 115 分享链接并生成 STRM。</div></div>`;
      }
      const showQR = !has || qr.show || expired;
      return `<div class="ds-card">
          <div class="ds-card-head"><div class="ds-card-ico">${ic('cloud')}</div><div><h3>115 网盘</h3><p>扫码登录后自动保存 Cookie，用于 115 分享转存与 302 直链播放；账号信息仅展示头像、昵称、容量与到期时间，不展示手机号。</p></div></div>
          ${accHtml}
          ${has && !showQR ? `<div class="ds-actions"><button class="ds-btn sm" ${tf} data-qr-show="1">${ic('qr')} 重新扫码 / 切换账号</button></div>` : ''}
        </div>
        ${showQR ? `<div class="ds-card" id="dsQrCard">
          <div class="ds-card-head"><div class="ds-card-ico">${ic('qr')}</div><div><h3>扫码登录 115 网盘</h3><p>选择扫码渠道后获取登录二维码，用对应 App 扫一扫并确认登录。</p></div></div>
          <div class="ds-label">扫码渠道</div>
          <div class="ds-channels" id="dsQrChannels">${channelsHTML()}</div>
          <div class="ds-qrbox">
            <div class="ds-qrframe" id="dsQrFrame">${qrFrameHTML()}</div>
            <div class="ds-qrside">
              <div class="ds-qrstatus" id="dsQrStatus"><span class="dot ${qr.statusKind}"></span>${esc(qr.statusText || '选择渠道并点击「获取登录二维码」')}</div>
              <ol class="ds-steps"><li>用所选渠道扫一扫二维码（默认微信小程序）</li><li>在手机上点击「允许 / 确认登录」</li><li>登录成功后自动保存 Cookie 并刷新账号信息</li></ol>
              <button class="ds-btn primary" id="dsQrStart" ${tf} ${qr.busy ? 'disabled' : ''}>${ic('qr')} ${qr.busy ? '获取中…' : '获取登录二维码'}</button>
            </div>
          </div>
        </div>` : ''}
        <div class="ds-card">
          <div class="ds-card-head"><div class="ds-card-ico">${ic('key')}</div><div><h3>或手动填写 Cookie</h3><p>从已登录 115 的浏览器请求头中复制 Cookie（需包含 UID、CID、SEID，KID 可选）。当前状态：${has ? '已配置 Cookie' : '未配置'}。</p></div></div>
          <textarea class="ds-input ds-textarea" id="dsPanCookie" spellcheck="false" placeholder="UID=xxx; CID=xxx; SEID=xxx; KID=xxx" ${tf}></textarea>
          <div class="ds-actions"><button class="ds-btn primary" id="dsPanSave" ${tf}>${ic('check')} 保存并验证 Cookie</button></div>
        </div>`;
    }

    function cueHTML() {
      const cueCfg = boot().cue || {};
      return `<div class="ds-card">
        <div class="ds-card-head"><div class="ds-card-ico">${ic('key')}</div><div><h3>Cue 云端检索网关</h3><p>默认连接内置主备镜像（${esc(cueCfg.primary || 'https://cue-api.nyork.cn')} / ${esc(cueCfg.fallback || 'https://cue.mukicheung.com')}），主备故障自动切换，无需账号。查找阶段只取资源引用，点击复制或 115 云下载时才解析真实磁力。</p></div></div>
        <div class="ds-form">
          <div class="ds-field"><label>自定义网关地址（可选，留空使用内置主备）</label><input class="ds-input" id="dsCueBase" value="${esc(cueCfg.baseUrl || '')}" placeholder="https://gateway.example" ${tf}></div>
          <div class="ds-field"><label>独立访问令牌（可选）</label>
            <div class="ds-inputwrap"><input class="ds-input" id="dsCueToken" type="password" value="" placeholder="${cueCfg.hasToken ? '已保存，留空则不修改' : '公开网关无需令牌'}" autocomplete="off" ${tf}><button class="ds-reveal" type="button" ${tf} data-reveal="dsCueToken">${ic('eye')}</button></div>
            <div class="ds-hint">${cueCfg.hasToken ? '已保存独立授权令牌' : '公开网关免令牌'}。令牌加密保存在本机，不从 Web API 返回；留空保存会清除令牌。</div>
          </div>
        </div>
        <div class="ds-actions"><button class="ds-btn primary" id="dsCueSave" ${tf}>${ic('check')} 保存网关</button></div>
      </div>`;
    }

    function panSouHTML() {
      const psCfg = boot().pansou || {};
      const psDefault = psCfg.defaultBaseUrl || 'https://so.252035.xyz';
      return `<div class="ds-card">
        <div class="ds-card-head"><div class="ds-card-ico">${ic('search')}</div><div><h3>PanSou 资源搜索</h3><p>已内置公共盘搜 ${esc(psDefault)}，无需配置即可使用；也可以填写自建或可用的 PanSou API 地址覆盖内置地址，或勾选禁用。与 Cue 网关并行查询，只取 115 分享链接；转存时按 TMDB / 豆瓣条目精准匹配版本（优先 MKV、4K / 2K），匹配不到跳过；剧集按集号清点并只补缺集。</p></div></div>
        <div class="ds-form">
          <div class="ds-field"><label>PanSou API 地址（留空使用内置）</label><input class="ds-input" id="dsPanSouBase" value="${esc(psCfg.baseUrl || '')}" placeholder="内置 ${esc(psDefault)}，可填自建地址覆盖" ${tf}>
            <div class="ds-hint">当前生效：${esc(psCfg.effectiveBaseUrl || '未启用（已禁用）')}${psCfg.baseUrl ? '（自定义）' : (psCfg.disabled ? '' : '（内置）')}。</div>
          </div>
          <div class="ds-field"><label>访问令牌（可选）</label>
            <div class="ds-inputwrap"><input class="ds-input" id="dsPanSouToken" type="password" value="" placeholder="${psCfg.hasToken ? '已保存，留空则不修改' : '未启用认证可留空'}" autocomplete="off" ${tf}><button class="ds-reveal" type="button" ${tf} data-reveal="dsPanSouToken">${ic('eye')}</button></div>
            <div class="ds-hint">${psCfg.hasToken ? '已保存访问令牌' : '公开实例无需令牌'}。令牌不通过 Web API 返回；留空保存会清除令牌。</div>
          </div>
          <div class="ds-field" style="grid-column:1/-1">
            <label style="display:inline-flex;align-items:center;gap:8px;cursor:pointer"><input type="checkbox" id="dsPanSouDisabled" ${psCfg.disabled ? 'checked' : ''} ${tf} style="width:16px;height:16px"> 禁用 PanSou 搜索（不查询 115 分享链接）</label>
            <div class="ds-hint">取消勾选且地址留空时使用内置地址；填写自定义地址后优先使用自定义地址；勾选禁用后两者都不生效。</div>
          </div>
        </div>
        <div class="ds-actions"><button class="ds-btn primary" id="dsPanSouSave" ${tf}>${ic('check')} 保存 PanSou</button><button class="ds-btn" id="dsPanSouTest" ${tf}>${ic('refresh')} 测试连接</button></div>
      </div>`;
    }

    function selOpts(opts, val) {
      return opts.map(([v, l]) => `<option value="${v}" ${v === val ? 'selected' : ''}>${esc(l)}</option>`).join('');
    }
    function tmdbHTML() {
      const tm = boot().tmdb || {};
      return `<div class="ds-card">
        <div class="ds-card-head"><div class="ds-card-ico">${ic('film')}</div><div><h3>TMDB 与专属代理</h3><p>TMDB 接口与图片全部经过这里配置的代理访问；豆瓣来源不使用代理，直连抓取。</p></div></div>
        <div class="ds-form">
          <div class="ds-field"><label>TMDB API Key（v3）</label><div class="ds-inputwrap"><input class="ds-input" id="dsTmKey" type="password" value="${esc(tm.apiKey || '')}" placeholder="32 位 api_key" autocomplete="off" ${tf}><button class="ds-reveal" type="button" ${tf} data-reveal="dsTmKey">${ic('eye')}</button></div></div>
          <div class="ds-field"><label>TMDB 访问令牌（v4 Read Access Token，可选）</label><div class="ds-inputwrap"><input class="ds-input" id="dsTmToken" type="password" value="${esc(tm.accessToken || '')}" placeholder="填写后优先使用 Bearer 认证" autocomplete="off" ${tf}><button class="ds-reveal" type="button" ${tf} data-reveal="dsTmToken">${ic('eye')}</button></div></div>
          <div class="ds-field"><label>专属代理地址</label><input class="ds-input" id="dsTmProxy" value="${esc(tm.proxy || '')}" placeholder="http://127.0.0.1:7890（留空则直连）" ${tf}><div class="ds-hint">支持 HTTP/HTTPS 代理，例如 Clash / v2rayN 的本地端口。TMDB API 与图片请求都会经过此代理。</div></div>
          <div class="ds-field"><label>界面语言</label><select class="ds-input" id="dsTmLang" ${tf}>${selOpts([['zh-CN', '简体中文 zh-CN'], ['zh-TW', '繁体中文 zh-TW'], ['en-US', 'English en-US'], ['ja-JP', '日本語 ja-JP']], tm.language || 'zh-CN')}</select></div>
          <div class="ds-field"><label>API 地址</label><input class="ds-input" id="dsTmBase" value="${esc(tm.apiBase || 'https://api.themoviedb.org/3')}" placeholder="https://api.themoviedb.org/3" ${tf}></div>
          <div class="ds-field"><label>图片地址</label><input class="ds-input" id="dsTmImg" value="${esc(tm.imageBase || 'https://image.tmdb.org/t/p')}" placeholder="https://image.tmdb.org/t/p" ${tf}></div>
        </div>
        <div class="ds-actions"><button class="ds-btn primary" id="dsTmSave" ${tf}>${ic('check')} 保存配置</button><button class="ds-btn" id="dsTmPing" ${tf}>${ic('server')} 测试 Ping</button><span id="dsTmResult"></span></div>
      </div>`;
    }

    function playHTML() {
      const pl = boot().play || {};
      return `<div class="ds-card">
        <div class="ds-card-head"><div class="ds-card-ico">${ic('chip')}</div><div><h3>播放与硬件加速</h3><p>非 ISO 文件默认先 302 跳转 115 CDN；302 失败默认不自动回退到服务器中转/转码。</p></div></div>
        <div class="ds-label">播放行为</div>
        <label style="display:flex;align-items:flex-start;gap:8px;cursor:pointer;font-size:13px"><input type="checkbox" id="dsPlDirectFallback" ${pl.directFallback ? 'checked' : ''} ${tf} style="width:16px;height:16px;margin-top:2px"><span><b>302 失败自动回退服务器转封装 / 转码</b><span class="ds-hint" style="display:block;margin-top:4px">默认关闭：302 直连失败时只提示，可用外部播放器直接播 115 原画，或手动点击转封装兜底。开启后会占用 NAS 上行带宽。</span></span></label>
      </div>
      <div class="ds-card" style="margin-top:12px">
        <div class="ds-card-head"><div class="ds-card-ico">${ic('chip')}</div><div><h3>转码与硬件加速</h3><p>已内置 ffmpeg / ffprobe，无需填写路径；自动优先独显 NVENC，其次核显 QSV / AMF。</p></div></div>
        <div class="ds-form">
          <div class="ds-field"><label>硬件编码器</label><select class="ds-input" id="dsPlEncoder" ${tf}>${selOpts([['auto', '自动选择（推荐）'], ['nvenc', 'NVIDIA NVENC'], ['qsv', 'Intel Quick Sync (QSV)'], ['amf', 'AMD AMF'], ['videotoolbox', 'Apple VideoToolbox'], ['software', '软件编码 x264（兼容优先）']], pl.encoder || 'auto')}</select></div>
          <div class="ds-field"><label>转码画质上限</label><select class="ds-input" id="dsPlQuality" ${tf}>${selOpts([['original', '原画（不缩放）'], ['1080', '1080P'], ['720', '720P'], ['480', '480P']], pl.quality || '1080')}</select></div>
        </div>
        <details class="ds-details" style="margin-top:8px"><summary class="ds-label" style="cursor:pointer;margin:0">硬件加速检测结果（点击展开）</summary><div id="dsHwPanel" style="margin-top:8px">${renderHWHTML(pl.hwCache || boot().hw)}</div></details>
        <div class="ds-actions" style="margin-top:12px"><button class="ds-btn primary" id="dsPlSave" ${tf}>${ic('check')} 保存并重新检测</button><button class="ds-btn" id="dsHwRefresh" ${tf}>${ic('refresh')} 仅重新检测硬件</button></div>
      </div>
      <div class="ds-card" style="margin-top:12px">
        <div class="ds-card-head"><div class="ds-card-ico">${ic('folder')}</div><div><h3>存储路径与字幕</h3><p>STRM 输出目录、ISO 缓存目录与在线字幕搜索 Key（三端共用）。</p></div></div>
        <div class="ds-form">
          <div class="ds-field"><label>STRM 输出目录</label><input class="ds-input" id="dsPlStrm" value="${esc(pl.strmDir || './data/strm')}" ${tf}></div>
          <div class="ds-field"><label>ISO 缓存目录</label><input class="ds-input" id="dsPlCache" value="${esc(pl.cacheDir || './data/cache')}" ${tf}></div>
          <div class="ds-field" style="grid-column:1/-1"><label>对外访问地址（可选，用于写入 STRM）</label><input class="ds-input" id="dsPlPublic" value="${esc(pl.publicUrl || '')}" placeholder="例如 http://192.168.1.10:8080（留空则使用当前访问地址）" ${tf}></div>
          <div class="ds-field" style="grid-column:1/-1"><label>在线字幕搜索 API Key（OpenSubtitles）</label><input class="ds-input" id="dsPlSubKey" type="password" value="${esc(pl.subKey || '')}" placeholder="留空则用本地上传 / 字幕链接导入（无需 Key）" autocomplete="off" ${tf}><div class="ds-hint">可在 opensubtitles.com 免费注册后于 API Consumers 页面生成；下载过的字幕缓存 6 小时。</div></div>
        </div>
      </div>`;
    }

    function dirsHTML() {
      const mode = boot().categoryMode || 'moviepilot';
      const mount = boot().mount || 'MetaStream';
      const pl = boot().play || {};
      return `<div class="ds-card">
        <div class="ds-card-head"><div class="ds-card-ico">${ic('folder')}</div><div><h3>网盘与 STRM 目录分类</h3><p>参考 MoviePilot 默认规则，将转存、云下载和 STRM 放入 电影/电视剧 → 二级分类 → 片名 (年份) 目录。</p></div></div>
        <div class="ds-form">
          <div class="ds-field"><label>115 挂载目录名</label><input class="ds-input" id="dsDirMount" value="${esc(mount)}" placeholder="MetaStream" ${tf}><div class="ds-hint">位于网盘根目录下，例如 /MetaStream</div></div>
          <div class="ds-field"><label>分类模式</label><select class="ds-input" id="dsDirMode" ${tf}><option value="moviepilot" ${mode === 'moviepilot' ? 'selected' : ''}>MoviePilot 分类（推荐）</option><option value="flat" ${mode === 'flat' ? 'selected' : ''}>平铺（仅挂载目录）</option></select></div>
        </div>
        <div class="ds-actions"><button class="ds-btn primary" id="dsDirSave" ${tf}>${ic('check')} 保存目录设置</button><button class="ds-btn" id="dsOrganizeStrm" ${tf}>${ic('refresh')} 整理现有 STRM</button></div>
        <div id="dsDirResult" style="margin-top:8px"></div>
        <hr class="ds-hr">
        <div class="ds-note">电影：动画电影 / 华语电影 / 外语电影<br>剧集：国漫 / 日番 / 纪录片 / 儿童 / 综艺 / 国产剧 / 欧美剧 / 日韩剧 / 未分类<br>STRM 输出目录：<code>${esc(pl.strmDir || './data/strm')}</code>（剧集写入 Season XX 子目录；在「播放与硬件加速」中修改 STRM 目录）</div>
      </div>`;
    }

    function aboutShellHTML() {
      return `<div id="dsAboutBody"><div class="ds-card"><div class="ds-note">正在加载版本与数据库信息…</div></div></div>`;
    }

    async function loadAboutShared() {
      const box = view.querySelector('#dsAboutBody');
      if (!box) return;
      try {
        const a = await api('/api/about');
        const d = a.database || {};
        const item = (k, v) => `<div style="display:flex;justify-content:space-between;gap:12px;padding:8px 0;border-bottom:1px solid rgba(128,128,128,.14);font-size:13px"><span style="color:var(--muted,#888);flex:none">${k}</span><span style="text-align:right;word-break:break-all">${v}</span></div>`;
        box.innerHTML = `<div class="ds-card">
          <div class="ds-card-head"><div class="ds-card-ico">${ic('info')}</div><div><h3>MetaStream <span class="ds-badge ok">v${esc(a.version || '')}</span></h3><p>115 网盘 302 影视中心 · MoviePilot 分类 · SQLite 数据库</p></div></div>
          ${item('软件版本', '<b>v' + esc(a.version || '') + '</b>')}
          ${item('运行环境', esc((a.goVersion || '') + ' · ' + (a.platform || '')))}
          ${item('数据库引擎', esc(d.engine || 'SQLite') + ' · ' + esc(d.journalMode || 'WAL'))}
          ${item('数据库文件', '<code style="font-size:11px">' + esc(d.path || '') + '</code> · ' + fmtSize(d.sizeBytes || 0))}
          ${item('数据规模', (d.libraryCount || 0) + ' 部影片 · ' + (d.transferCount || 0) + ' 条转存记录')}
          ${item('网盘挂载目录', '/' + esc(a.mount || 'MetaStream') + (a.categoryMode === 'flat' ? '（平铺）' : '（分类）'))}
          ${item('STRM 目录', '<code style="font-size:11px">' + esc(a.strmDir || '') + '</code>')}
          <div class="ds-actions" style="margin-top:12px"><a class="ds-btn primary" href="${esc(a.repo || '#')}" target="_blank" rel="noreferrer">${ic('link')} GitHub 项目主页</a><button class="ds-btn" id="dsAboutRefresh" ${tf}>${ic('refresh')} 刷新</button></div>
        </div>`;
      } catch (e) {
        box.innerHTML = `<div class="ds-card"><div class="ds-note">加载失败：${esc(e.message)}</div></div>`;
      }
    }

    function pwInput(id, ph, ac) {
      return `<div class="ds-inputwrap"><input class="ds-input" id="${id}" type="password" placeholder="${esc(ph)}" autocomplete="${ac}" ${tf}><button class="ds-reveal" type="button" ${tf} data-reveal="${id}">${ic('eye')}</button></div>`;
    }
    function securityHTML() {
      return `<div class="ds-card">
        <div class="ds-card-head"><div class="ds-card-ico">${ic('shield')}</div><div><h3>访问密码与登录会话</h3><p>设置访问密码后，局域网内其他设备必须输入密码才能访问影视库、播放接口与设置。会话 Cookie 有效期 30 天。</p></div></div>
        <div class="ds-form">
          <div class="ds-field"><label>当前密码</label>${pwInput('dsPwOld', '输入当前访问密码', 'current-password')}</div>
          <div class="ds-field"><label>新密码</label>${pwInput('dsPwNew', '4–64 位新密码', 'new-password')}</div>
          <div class="ds-field"><label>确认新密码</label>${pwInput('dsPwNew2', '再次输入新密码', 'new-password')}</div>
        </div>
        <div class="ds-actions"><button class="ds-btn primary" id="dsPwSave" ${tf}>${ic('check')} 修改访问密码</button><button class="ds-btn ghost" id="dsAuthLogout" ${tf}>${ic('logout')} 退出当前登录</button><span id="dsPwResult"></span></div>
        <hr class="ds-hr">
        <div class="ds-hint">连续 5 次密码错误将临时锁定 30 秒；修改密码后其它已登录设备的会话会立即失效。退出登录后需重新输入访问密码才能进入。</div>
      </div>`;
    }

    /* ---------- 面板绘制 ---------- */
    function paneSelector(k) {
      if (k === 'appearance') return '[data-pane="appearance"] [data-theme-set].on';
      if (k === 'pan115') return '[data-pane="pan115"] [data-pan="refresh"], [data-pane="pan115"] [data-qr-ch].on, [data-pane="pan115"] #dsQrStart';
      if (k === 'tmdb') return '#dsTmSave';
      if (k === 'play') return '#dsPlSave';
      if (k === 'security') return '#dsPwSave';
      if (k === 'dirs') return '#dsDirSave';
      if (k === 'about') return '#dsAboutRefresh';
      return '';
    }
    let stopSharedPanes = null;
    ctx.onLeave(() => { if (stopSharedPanes) { stopSharedPanes(); stopSharedPanes = null; } });
    function mountShared(k) {
      if (stopSharedPanes) { stopSharedPanes(); stopSharedPanes = null; }
      const el = paneEl(k);
      if (!el || k === 'logs') return;
      if (k === 'autoplan' && window.MSAutoPlan) {
        const host = el.querySelector('#dsAutoPlanHost');
        if (host) {
          host.innerHTML = window.MSAutoPlan.html(true);
          stopSharedPanes = window.MSAutoPlan.mount(host, api, toast, (sh().S && sh().S.meta) || {});
        }
      }
    }
    function repaintPane(k, sel) {
      const el = paneEl(k);
      if (!el) return;
      el.innerHTML = paneHTML(k);
      painted[k] = true;
      if (k === 'about') loadAboutShared();
      if (k === 'logs' && window.MSLogCenter) {
        const host = el.querySelector('#dsLogCenterHost');
        if (host) {
          host.innerHTML = window.MSLogCenter.html(true);
          stopSharedPanes = window.MSLogCenter.mount(host, api, toast);
        }
      } else mountShared(k);
      if (dev.kind === 'tv') dev.pageRefresh(sel || paneSelector(k));
    }
    function paintPane(k) {
      const el = paneEl(k);
      if (!el) return;
      el.innerHTML = paneHTML(k);
      painted[k] = true;
      if (k === 'about') loadAboutShared();
      if (k === 'logs' && window.MSLogCenter) {
        const host = el.querySelector('#dsLogCenterHost');
        if (host) {
          host.innerHTML = window.MSLogCenter.html(true);
          stopSharedPanes = window.MSLogCenter.mount(host, api, toast);
        }
      } else mountShared(k);
    }

    view.innerHTML = pageShell(dev, 'settings', `<div class="ds-setwrap">
      <div class="ds-tabs" id="dsSetTabs">${tabs.map(([k, label, ico]) => `<button class="ds-tabbtn ${k === tab ? 'on' : ''}" ${tf} data-stab="${k}">${ic(ico)}<span>${esc(label)}</span></button>`).join('')}</div>
      <div class="ds-panes">${tabs.map(([k]) => `<section class="ds-pane" data-pane="${k}" ${k === tab ? '' : 'hidden'}></section>`).join('')}</div>
    </div>`, { title: '系统设置', tab: 'settings' });
    paintPane(tab);
    if (dev.kind === 'tv') dev.pageRefresh(`[data-pane="${tab}"] [data-tv-focus], [data-stab].on`);

    /* ---------- 115 扫码 ---------- */
    function paintQRDom() {
      const pane = paneEl('pan115');
      if (!pane) return;
      const chBox = pane.querySelector('#dsQrChannels');
      if (chBox) chBox.querySelectorAll('[data-qr-ch]').forEach((b) => b.classList.toggle('on', b.dataset.qrCh === qr.channel));
      const frame = pane.querySelector('#dsQrFrame');
      if (frame) frame.innerHTML = qrFrameHTML();
      const stEl = pane.querySelector('#dsQrStatus');
      if (stEl) stEl.innerHTML = `<span class="dot ${qr.statusKind}"></span>${esc(qr.statusText || '选择渠道并点击「获取登录二维码」')}`;
      const btn = pane.querySelector('#dsQrStart');
      if (btn) { btn.disabled = qr.busy; btn.innerHTML = `${ic('qr')} ${qr.busy ? '获取中…' : '获取登录二维码'}`; }
    }

    async function startQR(app) {
      if (!alive) return;
      const my = ++qr.token;
      qr.active = false;
      qr.channel = app || qr.channel || 'wechatmini';
      qr.busy = true; qr.expired = false; qr.image = ''; qr.statusText = '正在获取二维码…'; qr.statusKind = '';
      paintQRDom();
      let s;
      try {
        s = await api('/api/115/qrcode/start', { method: 'POST', body: { app: qr.channel } });
      } catch (err) {
        if (!alive || my !== qr.token) return;
        qr.busy = false; qr.statusText = err.message || '获取二维码失败'; qr.statusKind = 'bad';
        paintQRDom();
        return;
      }
      if (!alive || my !== qr.token) return;
      qr.busy = false; qr.active = true; qr.uid = s.uid; qr.image = s.image; qr.statusText = '等待手机扫码…'; qr.statusKind = 'ok';
      paintQRDom();
      while (qr.active && my === qr.token && alive) {
        let res;
        try {
          res = await api('/api/115/qrcode/status?uid=' + encodeURIComponent(s.uid));
        } catch (err) {
          if (!qr.active || my !== qr.token || !alive) break;
          qr.statusText = err.message || '等待扫码…'; qr.statusKind = 'bad';
          paintQRDom();
          await sleep(1500);
          continue;
        }
        if (!qr.active || my !== qr.token || !alive) break;
        if (res.status === 0) {
          qr.statusText = res.msg || '等待手机扫码…'; qr.statusKind = '';
          paintQRDom();
          await sleep(res.retry ? 800 : 200);
        } else if (res.status === 1) {
          qr.statusText = '已扫码，请在手机 115 上点击「确认登录」'; qr.statusKind = 'ok';
          paintQRDom();
          await sleep(200);
        } else if (res.status === 2 && res.done) {
          qr.active = false; qr.statusText = '登录成功，正在保存 Cookie 与账号信息…'; qr.statusKind = 'ok';
          paintQRDom();
          try { await sh().refreshBoot(); } catch (e) {}
          qr.show = false; qr.image = ''; qr.statusText = ''; qr.statusKind = '';
          if (alive) {
            repaintPane('pan115', '[data-pan="refresh"], [data-qr-ch]');
            toast(res.cookieSaved ? '115 登录成功，Cookie 已保存' : '115 登录成功', 'ok', 2600);
          }
          break;
        } else if (res.status === -1 || res.status === -2) {
          qr.active = false; qr.image = ''; qr.expired = true; qr.statusText = res.msg || '二维码已失效，请重新获取'; qr.statusKind = 'bad';
          paintQRDom();
        } else {
          qr.statusText = res.msg || '等待扫码…'; qr.statusKind = '';
          paintQRDom();
          await sleep(400);
        }
      }
    }

    /* ---------- 保存操作 ---------- */
    async function saveUI(ui) {
      try {
        const res = await sh().applyAndSaveUI(ui);
        if (sh().boot) sh().boot.ui = res.ui;
      } catch (e) { toast(e.message || '保存失败', 'err'); }
    }
    const val = (id) => { const el = view.querySelector('#' + id); return el ? String(el.value || '').trim() : ''; };
    const rawVal = (id) => { const el = view.querySelector('#' + id); return el ? String(el.value || '') : ''; };

    async function saveTMDB() {
      await api('/api/settings/tmdb', {
        method: 'POST',
        body: {
          apiKey: val('dsTmKey'), accessToken: val('dsTmToken'), proxy: val('dsTmProxy'),
          apiBase: val('dsTmBase'), imageBase: val('dsTmImg'), language: val('dsTmLang'),
        },
      });
      await sh().refreshBoot();
      const st = devState(dev.kind);
      if (st.disc) { st.disc.loaded = false; st.disc.items = []; st.disc.error = ''; }
    }

    async function savePlay() {
      const body = {
        encoder: val('dsPlEncoder') || 'auto', quality: val('dsPlQuality') || '1080',
        strmDir: val('dsPlStrm'), cacheDir: val('dsPlCache'), publicUrl: val('dsPlPublic'),
        directFallback: !!(view.querySelector('#dsPlDirectFallback') && view.querySelector('#dsPlDirectFallback').checked),
      };
      await api('/api/settings/play', { method: 'POST', body });
      const skEl = view.querySelector('#dsPlSubKey');
      if (skEl) await api('/api/subtitle/config', { method: 'POST', body: { apiKey: skEl.value.trim() } });
      await sh().refreshBoot();
    }

    async function refreshHW(btn) {
      const old = btn ? btn.innerHTML : '';
      if (btn) { btn.disabled = true; btn.innerHTML = '检测中…'; }
      try {
        const hw = await api('/api/hwaccel/refresh', { method: 'POST', body: {} });
        if (sh().boot) { sh().boot.hw = hw; if (sh().boot.play) sh().boot.play.hwCache = hw; }
        const hp = view.querySelector('#dsHwPanel');
        if (hp) hp.innerHTML = renderHWHTML(hw);
        if (hw.ffmpegOk) toast(`检测完成：推荐编码器 ${ENC_LABEL[hw.recommended] || hw.recommended}`, 'ok', 3200);
        else toast(hw.message || '未检测到可用的 ffmpeg', 'err', 4200);
      } catch (err) { toast(err.message || '检测失败', 'err'); }
      if (btn) { btn.disabled = false; btn.innerHTML = old; }
    }

    /* ---------- 事件 ---------- */
    const onClick = async (e) => {
      const tabBtn = e.target.closest('[data-stab]');
      if (tabBtn) {
        const k = tabBtn.dataset.stab;
        if (k === tab) return;
        tab = k;
        view.querySelectorAll('[data-stab]').forEach((b) => b.classList.toggle('on', b.dataset.stab === k));
        view.querySelectorAll('.ds-pane').forEach((p) => { p.hidden = p.dataset.pane !== k; });
        if (!painted[k]) paintPane(k);
        if (dev.kind === 'tv') dev.pageRefresh(`[data-pane="${k}"] [data-tv-focus]`);
        return;
      }
      const rev = e.target.closest('[data-reveal]');
      if (rev) {
        const inp = view.querySelector('#' + rev.dataset.reveal);
        if (inp) { const show = inp.type === 'password'; inp.type = show ? 'text' : 'password'; rev.innerHTML = show ? ic('eyeOff') : ic('eye'); }
        return;
      }
      const th = e.target.closest('[data-theme-set]');
      if (th) {
        const ui = sh().S.ui || boot().ui || {};
        await saveUI({ theme: th.dataset.themeSet, accent: ui.accent || '#00c8a0' });
        if (paneEl('appearance')) repaintPane('appearance', `[data-theme-set="${th.dataset.themeSet}"]`);
        return;
      }
      const ac = e.target.closest('[data-accent-set]');
      if (ac) {
        const ui = sh().S.ui || boot().ui || {};
        await saveUI({ theme: ui.theme || 'dark', accent: ac.dataset.accentSet });
        if (paneEl('appearance')) repaintPane('appearance', `[data-accent-set="${ac.dataset.accentSet}"]`);
        return;
      }
      const bgs = e.target.closest('[data-bgcolor-set]');
      if (bgs) {
        await saveUI({ bgColor: bgs.dataset.bgcolorSet || '' });
        if (paneEl('appearance')) repaintPane('appearance', '[data-bgcolor-set].on');
        return;
      }
      if (e.target.closest('#dsBgUpload')) {
        const f = view.querySelector('#dsBgFile');
        if (f) f.click();
        return;
      }
      if (e.target.closest('#dsBgRemove')) {
        const btn = e.target.closest('#dsBgRemove');
        if (btn) btn.disabled = true;
        try {
          await sh().removeBgImage();
          toast('已移除背景图，恢复正常皮肤', 'ok');
        } catch (err) { toast(err.message || '移除失败', 'err'); }
        if (paneEl('appearance')) repaintPane('appearance', '#dsBgRemove');
        return;
      }
      /* ----- 服务器地址（Android 应用内） ----- */
      const srvSave = e.target.closest('#dsSrvSave');
      if (srvSave) {
        if (!appMode) { toast('仅 Android 应用内支持修改服务器地址', 'err'); return; }
        const raw = rawVal('dsSrvInput').trim();
        if (!raw) { toast('请输入服务器地址，例如 http://192.168.31.178:8080', 'err'); return; }
        let ok = false;
        try { ok = app.setServer(raw); } catch (err) { ok = false; }
        if (!ok) { toast('地址格式不正确，例如 http://192.168.31.178:8080', 'err', 3600); return; }
        srvSave.disabled = true;
        srvSave.innerHTML = '正在重新连接…';
        toast('正在连接新的服务器…', 'ok', 2000);
        return;
      }
      const srvReset = e.target.closest('#dsSrvReset');
      if (srvReset) {
        let def = '';
        try { def = appMode && typeof app.getDefaultServer === 'function' ? String(app.getDefaultServer() || '') : ''; } catch (err) {}
        const inp = view.querySelector('#dsSrvInput');
        if (inp && def) { inp.value = def; inp.focus(); toast('已填入默认地址，点击「保存并重新连接」生效', 'info', 2600); }
        return;
      }
      /* ----- 115 ----- */
      const qch = e.target.closest('[data-qr-ch]');
      if (qch) { qr.channel = qch.dataset.qrCh; paintQRDom(); startQR(qr.channel); return; }
      if (e.target.closest('#dsQrStart')) { startQR(); return; }
      if (e.target.closest('[data-qr-show]')) { qr.show = true; qr.statusText = ''; qr.expired = false; repaintPane('pan115', '[data-qr-ch].on'); return; }
      const panBtn = e.target.closest('[data-pan]');
      if (panBtn) {
        const a = panBtn.dataset.pan;
        if (a === 'refresh') {
          panBtn.disabled = true;
          try {
            const res = await api('/api/115/account');
            if (sh().boot && sh().boot.pan115) {
              sh().boot.pan115.account = res.account;
              sh().boot.pan115.authExpired = res.stale ? !!res.authExpired : false;
            }
            if (res.stale) toast('115 信息刷新失败（已显示缓存）：' + res.warning, 'err', 5000);
            else toast('账号信息已更新', 'ok', 2200);
            repaintPane('pan115', '[data-pan="refresh"]');
          } catch (err) { toast(err.message || '刷新失败', 'err'); panBtn.disabled = false; }
          return;
        }
        if (a === 'logout') {
          const ok = await confirmBox(dev, { title: '退出 115 登录？', desc: '本地保存的 Cookie 与账号信息会被清除，需要重新扫码或填写 Cookie 才能继续使用 115 转存。', ok: '退出登录', danger: true });
          if (!ok) return;
          try {
            await api('/api/115/logout', { method: 'POST', body: {} });
            await sh().refreshBoot();
            qr.show = false; qr.image = ''; qr.active = false; qr.token++; qr.statusText = ''; qr.expired = false;
            if (paneEl('pan115')) repaintPane('pan115', '#dsQrStart, [data-pan="refresh"]');
            toast('已退出 115 登录', 'ok', 2200);
          } catch (err) { toast(err.message || '退出失败', 'err'); }
          return;
        }
      }
      const panSave = e.target.closest('#dsPanSave');
      if (panSave) {
        const cookie = rawVal('dsPanCookie').trim();
        if (!cookie) { toast('请先粘贴 Cookie', 'err'); return; }
        panSave.disabled = true; panSave.innerHTML = '验证中…';
        try {
          await api('/api/settings/pan115', { method: 'POST', body: { cookie } });
          await sh().refreshBoot();
          qr.show = false; qr.image = ''; qr.active = false; qr.token++; qr.statusText = '';
          repaintPane('pan115', '[data-pan="refresh"], #dsQrStart');
          toast('115 Cookie 验证成功，账号信息已更新', 'ok', 2600);
        } catch (err) {
          toast(err.message || 'Cookie 验证失败', 'err', 5000);
          panSave.disabled = false; panSave.innerHTML = `${ic('check')} 保存并验证 Cookie`;
        }
        return;
      }
      /* ----- Cue gateway ----- */
      const cueSave = e.target.closest('#dsCueSave');
      if (cueSave) {
        try {
          const res = await api('/api/settings/cue', { method: 'POST', body: { baseUrl: val('dsCueBase'), token: rawVal('dsCueToken') } });
          await sh().refreshBoot();
          const tok = view.querySelector('#dsCueToken');
          if (tok) tok.value = '';
          repaintPane('cue', '[data-pane="cue"] #dsCueSave');
          toast((res && res.message) || 'Cue 网关配置已保存', 'ok', 2800);
        } catch (err) { toast(err.message || '保存失败', 'err', 4000); }
        return;
      }
      /* ----- PanSou ----- */
      const panSouSave = e.target.closest('#dsPanSouSave');
      if (panSouSave) {
        try {
          const res = await api('/api/settings/pansou', { method: 'POST', body: { baseUrl: val('dsPanSouBase'), token: rawVal('dsPanSouToken'), disabled: !!(view.querySelector('#dsPanSouDisabled') && view.querySelector('#dsPanSouDisabled').checked) } });
          await sh().refreshBoot();
          const tok = view.querySelector('#dsPanSouToken');
          if (tok) tok.value = '';
          repaintPane('pansou', '[data-pane="pansou"] #dsPanSouSave');
          toast((res && res.message) || 'PanSou 配置已保存', 'ok', 2800);
        } catch (err) { toast(err.message || '保存失败', 'err', 4000); }
        return;
      }
      const panSouTest = e.target.closest('#dsPanSouTest');
      if (panSouTest) {
        try {
          const res = await api('/api/settings/pansou/test', { method: 'POST', body: { baseUrl: val('dsPanSouBase'), token: rawVal('dsPanSouToken'), disabled: !!(view.querySelector('#dsPanSouDisabled') && view.querySelector('#dsPanSouDisabled').checked) } });
          toast((res && res.message) || 'PanSou 连接正常', 'ok', 2800);
        } catch (err) { toast(err.message || '连接失败', 'err', 4000); }
        return;
      }
      /* ----- TMDB ----- */
      const tmSave = e.target.closest('#dsTmSave');
      if (tmSave) {
        try { await saveTMDB(); toast('TMDB 配置已保存', 'ok', 2200); } catch (err) { toast(err.message || '保存失败', 'err'); }
        return;
      }
      const tmPing = e.target.closest('#dsTmPing');
      if (tmPing) {
        const box = view.querySelector('#dsTmResult');
        tmPing.disabled = true;
        if (box) box.innerHTML = '<span class="ds-test">Ping 中…</span>';
        try {
          await saveTMDB();
          const res = await api('/api/tmdb/ping', { method: 'POST', body: {} });
          const proxyHint = (sh().boot && sh().boot.tmdb && sh().boot.tmdb.proxy) ? '' : '（未配置代理，国内通常不可达）';
          if (box) box.innerHTML = `<span class="ds-test ok">${ic('check')} ${esc(res.message || '连接成功')} · ${res.latencyMs} ms${proxyHint}</span>`;
        } catch (err) {
          if (box) box.innerHTML = `<span class="ds-test err">${ic('alert')} ${esc(err.message || String(err))}</span>`;
        }
        tmPing.disabled = false;
        return;
      }
      /* ----- 播放 ----- */
      const plSave = e.target.closest('#dsPlSave');
      if (plSave) {
        plSave.disabled = true;
        try {
          await savePlay();
          toast('播放设置已保存，正在重新检测硬件加速…', 'ok', 2600);
          await refreshHW(null);
        } catch (err) { toast(err.message || '保存失败', 'err', 5000); }
        plSave.disabled = false;
        return;
      }
      const hwBtn = e.target.closest('#dsHwRefresh');
      if (hwBtn) { await refreshHW(hwBtn); return; }
      /* ----- 目录与关于 ----- */
      const dsDirBtn = e.target.closest('#dsDirSave');
      if (dsDirBtn) {
        dsDirBtn.disabled = true;
        try {
          await api('/api/settings/library', { method: 'POST', body: { mount: val('dsDirMount'), categoryMode: val('dsDirMode') || 'moviepilot' } });
          await sh().refreshBoot();
          const resBox = view.querySelector('#dsDirResult');
          if (resBox) resBox.innerHTML = `<span class="ds-test ok">已保存：/${esc((sh().boot && sh().boot.mount) || 'MetaStream')}</span>`;
          toast('目录设置已保存', 'ok', 2400);
        } catch (err) { toast(err.message || '保存失败', 'err'); }
        dsDirBtn.disabled = false;
        return;
      }
      const dsOrgBtn = e.target.closest('#dsOrganizeStrm');
      if (dsOrgBtn) {
        dsOrgBtn.disabled = true;
        try {
          const res = await api('/api/library/organize-strm', { method: 'POST', body: {} });
          const resBox = view.querySelector('#dsDirResult');
          if (resBox) resBox.innerHTML = `<span class="ds-test ok">已整理 ${res.updated} 条 STRM</span>`;
          toast('STRM 已按分类目录整理完成', 'ok', 3000);
        } catch (err) { toast(err.message || '整理失败', 'err'); }
        dsOrgBtn.disabled = false;
        return;
      }
      if (e.target.closest('#dsAboutRefresh')) { loadAboutShared(); return; }
      /* ----- 安全 ----- */
      const pwSave = e.target.closest('#dsPwSave');
      if (pwSave) {
        const box = view.querySelector('#dsPwResult');
        const oldPw = rawVal('dsPwOld'), n1 = rawVal('dsPwNew'), n2 = rawVal('dsPwNew2');
        if (n1 !== n2) { if (box) box.innerHTML = '<span class="ds-test err">两次新密码不一致</span>'; return; }
        try {
          await api('/api/auth/password', { method: 'POST', body: { oldPassword: oldPw, newPassword: n1 } });
          ['dsPwOld', 'dsPwNew', 'dsPwNew2'].forEach((id) => { const el = view.querySelector('#' + id); if (el) el.value = ''; });
          if (box) box.innerHTML = '<span class="ds-test ok">访问密码已修改</span>';
          toast('访问密码已修改，其它设备的登录已失效', 'ok', 3200);
        } catch (err) { if (box) box.innerHTML = `<span class="ds-test err">${esc(err.message || String(err))}</span>`; }
        return;
      }
      if (e.target.closest('#dsAuthLogout')) {
        const ok = await confirmBox(dev, { title: '退出当前登录？', desc: '退出后需要重新输入访问密码才能进入 MetaStream。', ok: '退出登录', danger: true });
        if (ok) sh().logout();
      }
    };

    const onInput = (e) => {
      if (e.target && e.target.id === 'dsCustomAccent') {
        const ui = sh().S.ui || boot().ui || {};
        const accent = e.target.value;
        sh().applyUI({ theme: ui.theme || 'dark', accent });
        const hex = view.querySelector('#dsAccentHex');
        if (hex) hex.textContent = String(accent || '').toUpperCase();
      }
      if (e.target && e.target.id === 'dsCustomBgColor') {
        const bg = e.target.value;
        sh().applyUI({ bgColor: bg });
        const hex = view.querySelector('#dsBgColorHex');
        if (hex) hex.textContent = String(bg || '').toUpperCase();
      }
    };
    const onChange = async (e) => {
      if (e.target && e.target.id === 'dsCustomAccent') {
        const ui = sh().S.ui || boot().ui || {};
        const accent = e.target.value;
        await saveUI({ theme: ui.theme || 'dark', accent });
        if (paneEl('appearance')) repaintPane('appearance', '#dsCustomAccent');
      }
      if (e.target && e.target.id === 'dsCustomBgColor') {
        await saveUI({ bgColor: e.target.value });
        if (paneEl('appearance')) repaintPane('appearance', '#dsCustomBgColor');
      }
      if (e.target && e.target.id === 'dsBgFile') {
        const f = e.target.files && e.target.files[0];
        if (!f) return;
        const btn = view.querySelector('#dsBgUpload');
        if (btn) { btn.disabled = true; btn.textContent = '上传中…'; }
        try {
          await sh().uploadBgImage(f);
          toast('背景图已上传，已切换为液态玻璃主题', 'ok');
        } catch (err) { toast(err.message || '上传失败', 'err'); }
        if (paneEl('appearance')) repaintPane('appearance', '#dsBgRemove');
      }
    };
    view.addEventListener('click', onClick);
    view.addEventListener('input', onInput);
    view.addEventListener('change', onChange);

    // 拉取完整扫码渠道列表
    api('/api/115/qrcode/channels').then((res) => {
      if (!alive) return;
      if (res && Array.isArray(res.channels) && res.channels.length) {
        qr.channels = res.channels;
        const box = view.querySelector('#dsQrChannels');
        if (box) {
          box.innerHTML = channelsHTML();
          if (dev.kind === 'tv') dev.pageRefresh('[data-qr-ch].on');
        }
      }
    }).catch(() => {});

    ctx.onLeave(() => {
      alive = false;
      qr.token++;
      qr.active = false;
      view.removeEventListener('click', onClick);
      view.removeEventListener('input', onInput);
      view.removeEventListener('change', onChange);
    });
  }

  /* ============================================================
     影视库（分类 / 筛选 / 搜索 / 分页 / 播放 / STRM / 批量删除）
     ============================================================ */
  const pad2 = (n) => String(Number(n) || 0).padStart(2, '0');
  const DEFAULT_LIB = () => ({
    type: 'all', cat: '', year: '', genre: '', region: '', rating: '', sort: 'added', q: '', page: 1, pageSize: 24,
    total: 0, totalPages: 1, counts: { all: 0, movie: 0, tv: 0 }, items: [],
    selected: new Set(), deletePan: true, strmDir: '', loading: false, error: '', selectMode: false, reqId: 0, metaRetries: 0,
  });
  const optVal = (o) => (o && typeof o === 'object' ? (o.key ?? o[0]) : o);
  const optLab = (o) => (o && typeof o === 'object' ? (o.label ?? o[1]) : o);

  function libFilterFields() {
    return [
      ['year', '年度', libYearOptions()],
      ['genre', '类型', LIB_GENRES],
      ['region', '地区', LIB_REGIONS],
      ['rating', '评分', LIB_RATINGS],
      ['sort', '排序', LIB_SORTS],
    ];
  }

  function libCardHTML(it, tf, L) {
    const isSeries = it.mediaType === 'tv' && it.episodeCount > 1;
    const pct = isSeries ? (it.seriesPct || 0) : (it.duration > 0 && it.playPos > 0 ? Math.min(100, Math.round((it.playPos / it.duration) * 100)) : 0);
    const art = it.poster || it.backdrop || '';
    const ep = it.season || it.episode ? `S${pad2(it.season)}E${pad2(it.episode)}` : '';
    const watchedTxt = isSeries ? `已看 ${it.watchedCount || 0}/${it.episodeCount} 集` : `已看 ${pct}%`;
    const sub = [it.year || '', fmtSize(it.size), isSeries ? `共 ${it.episodeCount} 集` : '', it.addedAt ? fmtDate(it.addedAt) : '', pct > 0 ? watchedTxt : ''].filter(Boolean).join(' · ');
    const admin = isAdmin();
    const selMode = !!L.selectMode && admin;
    const sel = admin && L.selected.has(it.id);
    const hitAttr = selMode ? `data-lib-sel="${esc(it.id)}"` : (canPlay() ? `data-lib-play="${esc(it.id)}"` : `data-lib-noplay="1"`);
    const progTitle = canPlay()
      ? (isSeries ? `已看 ${it.watchedCount || 0} / ${it.episodeCount} 集` : `已观看 ${fmtTime(it.playPos)} / ${fmtTime(it.duration)}`)
      : '当前账号仅可浏览，不能播放';
    return `<article class="ds-lcard ${sel ? 'sel' : ''} ${selMode ? 'selecting' : ''}" data-id="${esc(it.id)}">
      <div class="ds-lcard-poster">
        <button class="ds-lcard-hit" ${tf} ${hitAttr} title="${esc(progTitle)}" aria-label="打开 ${esc(it.title)}">
          ${art ? `<img src="${esc(art)}" loading="lazy" alt="${esc(it.title)}">` : `<span class="ds-lcard-ph">${ic('film')}</span>`}
        </button>
        <div class="ds-lcard-tags">
          <span class="ds-badge">${it.mediaType === 'tv' ? '剧集' : '电影'}</span>
          ${isSeries ? `<span class="ds-badge accent">共 ${it.episodeCount} 集</span>` : ep ? `<span class="ds-badge accent">${ep}</span>` : ''}
          ${it.versionCount > 1 ? `<span class="ds-badge accent">${it.versionCount} 个版本</span>` : ''}
          <span class="ds-badge ${it.strmPath ? 'ok' : 'warn'}">${it.strmPath ? 'STRM' : '未生成'}</span>
        </div>
        ${selMode ? `<span class="ds-lcard-check">${sel ? ic('check') : ''}</span>` : ''}
        <div class="ds-lcard-bot">
          ${it.vote > 0 ? `<span class="ds-badge rate">${ic('star')}${Number(it.vote).toFixed(1)}</span>` : ''}
          ${it.genres && it.genres[0] ? `<span class="ds-badge">${esc(it.genres[0])}</span>` : ''}
        </div>
        ${pct > 0 ? `<div class="ds-lcard-prog"><i style="width:${pct}%"></i></div>` : ''}
      </div>
      <button class="ds-lcard-ops" ${tf} data-lib-ops="${esc(it.id)}" aria-label="更多操作">${ic('list')}</button>
      <div class="ds-lcard-t" title="${esc(it.title)}">${esc(it.title)}</div>
      <div class="ds-lcard-s">${esc(sub)}</div>
    </article>`;
  }

  async function viewLibrary(view, r, ctx, dev) {
    const st = devState(dev.kind);
    if (!st.lib) st.lib = DEFAULT_LIB();
    const L = st.lib;
    if (!L.selected) L.selected = new Set();
    const tf = dev.tf || '';
    let alive = true, searchTimer = null, metaTimer = null, focusAfterPaint = '';
    if (dev.setBack) dev.setBack(dev.kind === 'tv' && dev.exitToDesktop ? () => dev.exitToDesktop() : () => dev.go(''));

    const fields = () => libFilterFields();
    const filterCount = () => {
      let n = 0;
      ['year', 'genre', 'region', 'rating'].forEach((k) => { if (L[k]) n++; });
      if (L.sort && L.sort !== 'added') n++;
      return n;
    };
    const itemById = (id) => (L.items || []).find((x) => x.id === id);
    const expandOf = (it) => {
      if (it && it.episodeIds && it.episodeIds.length > 1) return { ids: it.episodeIds.slice(), series: it.episodeCount, title: it.title };
      if (it && it.versionIds && it.versionIds.length > 1) return { ids: it.versionIds.slice(), series: 0, versions: it.versionCount, title: it.title };
      return { ids: [it.id], series: 0, title: it ? it.title : '' };
    };

    function toolbarHTML() {
      const c = L.counts || {};
      const types = [['all', '全部', c.all], ['movie', '电影', c.movie], ['tv', '电视剧', c.tv]];
      return `<div class="ds-lib">
        <div class="ds-toolrow">
          <div class="ds-segmented">${types.map(([k, label, n]) => `<button class="ds-seg ${L.type === k ? 'on' : ''}" ${tf} data-lib-type="${k}">${label}<small>${n || 0}</small></button>`).join('')}</div>
          <div class="ds-libsearch"><span>${ic('search')}</span><input class="ds-input" id="dsLibQ" type="search" value="${esc(L.q)}" placeholder="搜索片名或文件名" autocomplete="off" ${tf}></div>
        </div>
        <div class="ds-toolsrow">
          <button class="ds-chip accent ${filterCount() ? 'on' : ''}" ${tf} id="dsLibFilter">${ic('settings')}<span>筛选${filterCount() ? ' · ' + filterCount() : ''}</span></button>
          ${isAdmin() ? `<button class="ds-chip ${L.selectMode ? 'on' : ''}" ${tf} id="dsLibSelMode">${ic('check')}<span>${L.selectMode ? '完成多选' : '多选'}</span></button>` : ''}
          <button class="ds-chip" ${tf} id="dsLibRefresh">${ic('refresh')}<span>刷新</span></button>
          <span class="ds-sum" id="dsLibSum"></span>
        </div>
        <div class="ds-catrow">${LIB_CATS.map(([k, l]) => `<button class="ds-chip ${L.cat === k ? 'on' : ''}" ${tf} data-lib-cat="${k}">${l}</button>`).join('')}</div>
        <div id="dsLibGrid"></div>
        <div id="dsLibMore"></div>
        <div id="dsLibSelBar"></div>
      </div>`;
    }

    function paintSelBar() {
      const bar = view.querySelector('#dsLibSelBar');
      if (!bar) return;
      if (!L.selectMode || !isAdmin()) { bar.innerHTML = ''; return; }
      const cnt = L.selected.size;
      const allSel = (L.items || []).length > 0 && L.items.every((it) => L.selected.has(it.id));
      bar.innerHTML = `<div class="ds-selbar">
        <button class="ds-btn sm" ${tf} id="dsLibAll">${allSel ? '取消当页全选' : '当页全选'}</button>
        <button class="ds-btn sm ${L.deletePan ? 'danger-ghost' : ''}" ${tf} id="dsLibPan">${L.deletePan ? ic('check') + ' ' : ''}联动删除网盘：${L.deletePan ? '开' : '关'}</button>
        <span class="ds-dim">已选 ${cnt} 项</span>
        <button class="ds-btn sm danger" ${tf} id="dsLibDel" ${cnt ? '' : 'disabled'}>${ic('trash')} 删除所选</button>
      </div>`;
    }

    function paintSelection() {
      view.querySelectorAll('.ds-lcard').forEach((card) => {
        const on = L.selected.has(card.dataset.id);
        card.classList.toggle('sel', on);
        const chk = card.querySelector('.ds-lcard-check');
        if (chk) chk.innerHTML = on ? ic('check') : '';
      });
      paintSelBar();
    }

    function paintResults(focusSel) {
      const host = view.querySelector('#dsLibGrid');
      if (!host) return;
      if (L.loading && !(L.items || []).length) host.innerHTML = skeletonGrid(12);
      else if (L.error) host.innerHTML = emptyBox('alert', '加载影视库失败', L.error, `<button class="ds-btn primary" ${tf} id="dsLibRetry">${ic('refresh')} 重试</button>`);
      else if (!(L.items || []).length) {
        const hasAny = L.counts && L.counts.all > 0;
        host.innerHTML = hasAny
          ? emptyBox('library', '当前筛选没有匹配的文件', '换个分类或调整筛选条件试试。', `<button class="ds-btn" ${tf} id="dsLibReset">${ic('refresh')} 清除筛选</button>`)
          : emptyBox('library', '影视库还是空的', '在「发现」页选择电影或电视剧，点击「查找 115 资源」，把 115 分享转存到自己的网盘后，文件与 .strm 就会出现在这里。', `<button class="ds-btn primary" ${tf} data-navto="discover">${ic('compass')} 去发现页</button>`);
      } else {
        host.innerHTML = `<div class="ds-libgrid">${L.items.map((it) => libCardHTML(it, tf, L)).join('')}</div>`;
      }
      const more = view.querySelector('#dsLibMore');
      if (more) {
        more.innerHTML = (L.items || []).length ? `<div class="ds-more ds-libpager">
          <button class="ds-btn sm" ${tf} data-lib-page="${L.page - 1}" ${L.page <= 1 ? 'disabled' : ''}>上一页</button>
          <span class="ds-pginfo">共 ${L.total} 条 · 第 ${L.page} / ${L.totalPages} 页</span>
          <button class="ds-btn sm" ${tf} data-lib-page="${L.page + 1}" ${L.page >= L.totalPages ? 'disabled' : ''}>下一页</button>
        </div>` : '';
      }
      const sum = view.querySelector('#dsLibSum');
      if (sum) sum.textContent = `共 ${(L.counts && L.counts.all) || 0} 部${L.strmDir ? ' · STRM 目录 ' + L.strmDir : ''}`;
      paintSelBar();
      if (dev.kind === 'tv') dev.pageRefresh(focusSel || (L.items && L.items.length ? '#dsLibGrid [data-tv-focus]' : '#dsLibRetry, #dsLibReset, [data-navto="discover"]'));
    }

    function paint() {
      view.innerHTML = pageShell(dev, 'library', toolbarHTML(), { title: '影视库', tab: 'library' });
      paintResults(focusAfterPaint || undefined);
      focusAfterPaint = '';
    }

    async function load() {
      clearTimeout(metaTimer);
      L.loading = true;
      L.error = '';
      const rid = ++L.reqId;
      if (!(L.items || []).length) paintResults();
      const qs = new URLSearchParams({ type: L.type, sort: L.sort, q: L.q, page: String(L.page), pageSize: String(L.pageSize) });
      ['cat', 'year', 'genre', 'region', 'rating'].forEach((k) => { if (L[k]) qs.set(k, L[k]); });
      try {
        const data = await api('/api/library?' + qs.toString());
        if (rid !== L.reqId || !alive) return;
        L.items = data.items || [];
        L.total = data.total || 0;
        L.page = data.page || 1;
        L.totalPages = data.totalPages || 1;
        L.counts = data.counts || L.counts;
        L.strmDir = data.strmDir || '';
        L.loading = false;
        paintResults();
        // 后台正在补全 TMDB 元数据时自动刷新，让分类 / 筛选尽快生效
        if (data.metaPending && L.metaRetries < 3) {
          L.metaRetries++;
          metaTimer = setTimeout(() => { if (alive && view.querySelector('#dsLibGrid')) load(); }, 1800);
        } else if (!data.metaPending) {
          L.metaRetries = 0;
        }
      } catch (e) {
        if (rid !== L.reqId || !alive) return;
        L.loading = false;
        L.error = e.message || String(e);
        paintResults();
      }
    }

    function resetAndLoad() {
      L.loading = false;
      L.reqId++;
      L.page = 1; L.items = []; L.error = '';
      paint();
      load();
    }

    async function makeStrm(it) {
      if (!isAdmin()) { toast('仅管理员可以生成 / 更新 STRM', 'info', 3000); return; }
      try {
        const res = await api(`/api/library/${encodeURIComponent(it.id)}/strm`, { method: 'POST' });
        toast(`STRM 已生成：${res.path}`, 'ok', 4200);
        it.strmPath = res.path;
        const safeId = String(it.id).replace(/["\\]/g, '');
        paintResults(dev.kind === 'tv' ? `[data-lib-ops="${safeId}"]` : undefined);
      } catch (err) { toast(err.message || '生成 STRM 失败', 'err', 4200); }
    }

    async function deleteIDS(ids, label) {
      if (!isAdmin()) { toast('仅管理员可以从影视库移除文件', 'info', 3000); return false; }
      if (!ids.length) return false;
      const pan = L.deletePan;
      const ok = await confirmBox(dev, {
        title: `删除${label}？`, ok: '删除', danger: true,
        html: `<ul class="ds-conf-list"><li>本地影视库记录与对应 .strm 文件会被移除</li><li>${pan ? '同时在 115 网盘中将视频及其影片文件夹移入回收站（该影片仍有其他版本/剧集保留时，只删除所选视频）' : '不删除 115 网盘中的原始视频'}</li><li>此操作不可撤销</li></ul>`,
      });
      if (!ok) return false;
      try {
        const res = await api('/api/library/delete', { method: 'POST', body: { ids, deletePan: pan } });
        ids.forEach((id) => L.selected.delete(id));
        toast(`已删除 ${res.deleted} 个条目${pan ? '（含 115 网盘文件）' : ''}`, 'ok', 2800);
        if (L.items.length === ids.length && L.page > 1) L.page--;
        L.items = [];
        paint();
        await load();
        return true;
      } catch (err) { toast(err.message || '删除失败', 'err', 5200); return false; }
    }

    function openFilter() {
      const flds = fields();
      const tvBody = `<div class="ds-sheet-head"><b>筛选</b><span class="ds-sheet-sub">OK 选择 · 返回 关闭</span><button class="ds-icon-btn" data-layer-close aria-label="关闭">${ic('x')}</button></div>
        <div class="ds-list">
          ${flds.map(([k, label, opts]) => `<button class="ds-frow" ${tf} data-frow="${k}"><span>${esc(label)}</span><b data-fval="${k}">${esc(optLabel(opts, L[k]) || optLab(opts[0]))}</b></button>`).join('')}
          <button class="ds-btn danger-ghost" ${tf} data-freset>${ic('refresh')} 重置筛选</button>
          <button class="ds-btn primary" ${tf} data-layer-close>完成</button>
        </div>`;
      const mBody = `<div class="ds-sheet-head"><b>筛选</b><button class="ds-icon-btn" data-layer-close aria-label="关闭">${ic('x')}</button></div>
        <div class="ds-form">
          ${flds.map(([k, label, opts]) => `<div class="ds-field"><label>${esc(label)}</label><select class="ds-input" data-lf="${k}">${opts.map((o) => `<option value="${esc(optVal(o))}" ${String(optVal(o)) === String(L[k]) ? 'selected' : ''}>${esc(optLab(o))}</option>`).join('')}</select></div>`).join('')}
        </div>
        <div class="ds-sheet-foot"><button class="ds-btn" data-freset>重置筛选</button><button class="ds-btn primary" data-layer-close>完成</button></div>`;
      const layer = openLayer(dev, { variant: 'sheet', html: dev.kind === 'tv' ? tvBody : mBody, focusSel: '[data-tv-focus]' });
      layer.panel.addEventListener('change', (e) => {
        const sel = e.target.closest('[data-lf]');
        if (!sel) return;
        L[sel.dataset.lf] = sel.value;
        L.page = 1; L.items = []; L.selected.clear(); L.loading = false;
        paint();
        load();
      });
      layer.panel.addEventListener('click', (e) => {
        if (e.target.closest('[data-freset]')) {
          ['year', 'genre', 'region', 'rating'].forEach((k) => { L[k] = ''; });
          L.sort = 'added';
          layer.close();
          L.selected.clear();
          focusAfterPaint = '#dsLibFilter';
          resetAndLoad();
          return;
        }
        const row = e.target.closest('[data-frow]');
        if (!row) return;
        const key = row.dataset.frow;
        const f = flds.find((x) => x[0] === key);
        if (!f) return;
        const opts = f[2];
        const optHtml = `<div class="ds-sheet-head"><b>${esc(f[1])}</b><button class="ds-icon-btn" data-layer-close aria-label="关闭">${ic('x')}</button></div>
          <div class="ds-list">${opts.map((o) => `<button class="ds-opt ${String(L[key]) === String(optVal(o)) ? 'on' : ''}" ${tf} data-lfopt="${key}" data-val="${esc(optVal(o))}"><span>${esc(optLab(o))}</span>${String(L[key]) === String(optVal(o)) ? ic('check') : ''}</button>`).join('')}</div>`;
        const sub = openLayer(dev, { variant: 'sheet', html: optHtml, focusSel: '[data-tv-focus]' });
        sub.panel.addEventListener('click', (ev) => {
          const o = ev.target.closest('[data-lfopt]');
          if (!o) return;
          L[o.dataset.lfopt] = o.dataset.val;
          L.page = 1; L.items = []; L.selected.clear(); L.loading = false;
          sub.close();
          layer.close();
          focusAfterPaint = '#dsLibFilter';
          paint();
          load();
        });
      });
    }

    function openOps(it) {
      const admin = isAdmin();
      const isSeries = it.mediaType === 'tv' && it.episodeCount > 1;
      const info = [it.year || '', fmtSize(it.size), isSeries ? `共 ${it.episodeCount} 集` : '', it.fileName].filter(Boolean).join(' · ');
      const ops = [];
      if (canPlay()) ops.push(`<button class="ds-opt" ${tf} data-op="play" data-id="${esc(it.id)}">${ic('play')}<span>${isSeries ? '继续播放' : '播放'}</span></button>`);
      if (admin) {
        ops.push(`<button class="ds-opt" ${tf} data-op="strm" data-id="${esc(it.id)}">${ic('download')}<span>${isSeries ? '生成 / 更新全剧 STRM' : '生成 / 更新 STRM'}</span></button>`);
        ops.push(`<button class="ds-opt" ${tf} data-op="copy" data-id="${esc(it.id)}">${ic('copy')}<span>${it.strmPath ? '复制 STRM 路径' : '尚未生成 STRM'}</span></button>`);
        ops.push(`<button class="ds-opt" ${tf} data-op="sel" data-id="${esc(it.id)}">${ic('check')}<span>${L.selected.has(it.id) ? '取消选择' : '选择此' + (isSeries ? '剧集' : '文件')}</span></button>`);
        ops.push(`<button class="ds-opt danger" ${tf} data-op="del" data-id="${esc(it.id)}">${ic('trash')}<span>从影视库移除</span></button>`);
      }
      if (!ops.length) ops.push(`<div class="ds-res-note" style="padding:10px 4px">当前账号为${esc(ROLE_TEXT[authUser().role] || '访客')}，仅可浏览影视库</div>`);
      const html = `<div class="ds-sheet-head"><div class="ds-sheet-title"><b>${esc(it.title)}</b><span>${esc(info)}</span></div><button class="ds-icon-btn" data-layer-close aria-label="关闭">${ic('x')}</button></div>
        <div class="ds-list">${ops.join('')}</div>
        <div class="ds-sheet-foot">${admin ? `<button class="ds-btn" ${tf} data-pan-toggle>${L.deletePan ? ic('check') + ' ' : ''}删除时联动移入 115 网盘回收站（视频及影片文件夹）：${L.deletePan ? '开' : '关'}</button>` : ''}<button class="ds-btn" data-layer-close>关闭</button></div>`;
      const layer = openLayer(dev, { variant: 'sheet', html, focusSel: '[data-tv-focus]' });
      layer.panel.addEventListener('click', async (e) => {
        const panBtn = e.target.closest('[data-pan-toggle]');
        if (panBtn) {
          L.deletePan = !L.deletePan;
          panBtn.innerHTML = `${L.deletePan ? ic('check') + ' ' : ''}删除时联动移入 115 网盘回收站（视频及影片文件夹）：${L.deletePan ? '开' : '关'}`;
          panBtn.classList.toggle('danger-ghost', L.deletePan);
          paintSelBar();
          return;
        }
        const b = e.target.closest('[data-op]');
        if (!b) return;
        const cur = itemById(b.dataset.id);
        if (!cur) { layer.close(); return; }
        const op = b.dataset.op;
        if (op === 'play') { layer.close(); dev.go('play/' + encodeURIComponent(cur.id)); return; }
        if (op === 'copy') {
          if (cur.strmPath) ctx.copyText(cur.strmPath, 'STRM 路径已复制'); else toast('尚未生成 STRM', 'info');
          layer.close();
          return;
        }
        if (op === 'sel') {
          if (L.selected.has(cur.id)) L.selected.delete(cur.id); else L.selected.add(cur.id);
          layer.close();
          if (!L.selectMode) {
            L.selectMode = true;
            focusAfterPaint = `[data-lib-ops="${String(cur.id).replace(/["\\]/g, '')}"]`;
            paint();
          } else paintSelection();
          return;
        }
        if (op === 'strm') { layer.close(); await makeStrm(cur); return; }
        if (op === 'del') {
          const ex = expandOf(cur);
          const label = ex.series ? `《${ex.title}》全 ${ex.series} 集（${ex.ids.length} 个文件）` : '这 1 个文件';
          layer.close();
          await deleteIDS(ex.ids, label);
        }
      });
    }

    const onClick = async (e) => {
      const seg = e.target.closest('[data-lib-type]');
      if (seg) {
        if (L.type === seg.dataset.libType) return;
        L.type = seg.dataset.libType; L.selected.clear();
        focusAfterPaint = `[data-lib-type="${L.type}"]`;
        resetAndLoad();
        return;
      }
      const cat = e.target.closest('[data-lib-cat]');
      if (cat) {
        if (L.cat === cat.dataset.libCat) return;
        L.cat = cat.dataset.libCat; L.selected.clear();
        focusAfterPaint = `[data-lib-cat="${L.cat}"]`;
        resetAndLoad();
        return;
      }
      if (e.target.closest('#dsLibFilter')) { openFilter(); return; }
      if (e.target.closest('#dsLibSelMode')) {
        if (!isAdmin()) { toast('仅管理员可以使用多选删除', 'info', 3000); return; }
        L.selectMode = !L.selectMode;
        if (!L.selectMode) L.selected.clear();
        focusAfterPaint = '#dsLibSelMode';
        paint();
        return;
      }
      if (e.target.closest('#dsLibRefresh')) { load(); return; }
      const pg = e.target.closest('[data-lib-page]');
      if (pg && !pg.disabled) {
        const p = Number(pg.dataset.libPage);
        if (p === L.page || p < 1 || p > L.totalPages) return;
        L.page = p; L.selected.clear(); L.items = []; L.loading = false;
        focusAfterPaint = `[data-lib-page="${p}"]`;
        paint();
        load();
        return;
      }
      if (e.target.closest('[data-lib-noplay]')) { toast('当前账号仅可浏览，不能播放视频', 'info', 3200); return; }
      const play = e.target.closest('[data-lib-play]');
      if (play) {
        if (!canPlay()) { toast('当前账号仅可浏览，不能播放视频', 'info', 3200); return; }
        dev.go('play/' + encodeURIComponent(play.dataset.libPlay));
        return;
      }
      const sel = e.target.closest('[data-lib-sel]');
      if (sel) {
        const id = sel.dataset.libSel;
        if (L.selected.has(id)) L.selected.delete(id); else L.selected.add(id);
        paintSelection();
        return;
      }
      const ops = e.target.closest('[data-lib-ops]');
      if (ops) { const it = itemById(ops.dataset.libOps); if (it) openOps(it); return; }
      if (e.target.closest('#dsLibAll')) {
        const items = L.items || [];
        const allSel = items.length > 0 && items.every((it) => L.selected.has(it.id));
        items.forEach((it) => { if (allSel) L.selected.delete(it.id); else L.selected.add(it.id); });
        paintSelection();
        return;
      }
      if (e.target.closest('#dsLibPan')) { if (!isAdmin()) return; L.deletePan = !L.deletePan; paintSelBar(); return; }
      if (e.target.closest('#dsLibDel')) {
        if (!isAdmin()) { toast('仅管理员可以从影视库移除文件', 'info', 3000); return; }
        const ids = [];
        let seriesCnt = 0;
        Array.from(L.selected).forEach((id) => {
          const it = itemById(id);
          if (!it) return;
          const ex = expandOf(it);
          if (ex.series) seriesCnt++;
          ex.ids.forEach((x) => { if (!ids.includes(x)) ids.push(x); });
        });
        if (!ids.length) { toast('请先选择要删除的文件', 'info'); return; }
        const label = seriesCnt ? `选中的 ${L.selected.size} 项（含 ${seriesCnt} 部剧集，共 ${ids.length} 个文件）` : `选中的 ${ids.length} 个文件`;
        await deleteIDS(ids, label);
        return;
      }
      if (e.target.closest('#dsLibRetry')) { load(); return; }
      if (e.target.closest('#dsLibReset')) {
        Object.assign(L, { type: 'all', cat: '', year: '', genre: '', region: '', rating: '', sort: 'added', q: '', page: 1 });
        L.selected.clear();
        focusAfterPaint = '#dsLibFilter';
        resetAndLoad();
      }
    };

    const onInput = (e) => {
      if (!e.target || e.target.id !== 'dsLibQ') return;
      clearTimeout(searchTimer);
      const v = e.target.value.trim();
      searchTimer = setTimeout(() => {
        if (!alive || L.q === v) return;
        L.q = v; L.page = 1; L.items = []; L.selected.clear(); L.loading = false;
        load();
      }, 320);
    };
    const onChange = (e) => {
      if (!e.target || e.target.id !== 'dsLibQ') return;
      clearTimeout(searchTimer);
      const v = e.target.value.trim();
      if (L.q === v) return;
      L.q = v; L.page = 1; L.items = []; L.selected.clear(); L.loading = false;
      load();
    };
    view.addEventListener('click', onClick);
    view.addEventListener('input', onInput);
    view.addEventListener('change', onChange);
    ctx.onLeave(() => {
      alive = false;
      clearTimeout(searchTimer); clearTimeout(metaTimer);
      view.removeEventListener('click', onClick);
      view.removeEventListener('input', onInput);
      view.removeEventListener('change', onChange);
    });

    paint();
    await load();
  }

  /* ============================================================
     播放器辅助：截图
     ============================================================ */
  async function takeShot(o, ctx) {
    const video = o.video, id = o.id, title = o.title || 'frame', kind = o.kind || '';
    const t = Number(o.pos) || 0;
    const name = `${String(title).replace(/[\\/:*?"<>|]/g, '_')}_${fmtTime(t).replace(/:/g, '-')}.jpg`;
    const dl = (blob) => {
      // Android 壳（WebView）里 blob 下载不可用，改走原生桥保存到相册
      const app = window.MSApp;
      if (app && typeof app.saveImage === 'function') {
        const fr = new FileReader();
        fr.onload = () => {
          try {
            const s = String(fr.result || '');
            app.saveImage(name, s.slice(s.indexOf(',') + 1));
          } catch (e) { toast('截图保存失败：' + (e.message || String(e)), 'err', 3500); }
        };
        fr.onerror = () => toast('截图保存失败', 'err', 3000);
        fr.readAsDataURL(blob);
        return;
      }
      const a = document.createElement('a');
      a.href = URL.createObjectURL(blob);
      a.download = name;
      document.body.appendChild(a);
      a.click();
      a.remove();
      setTimeout(() => URL.revokeObjectURL(a.href), 4000);
    };
    if (kind !== 'direct' && video && video.videoWidth) {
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
    } catch (e) { toast('截图失败：' + (e.message || String(e)), 'err', 4000); }
  }

  window.MSDevice = {
    ACCENTS, LIB_CATS, LIB_GENRES, LIB_REGIONS, LIB_RATINGS, LIB_SORTS, LIB_YEARS: libYearOptions, DEFAULT_QR_CHANNELS,
    QLABEL, ENC_LABEL, candTypeLabel, expireText, optLabel,
    confirm: confirmBox, openLayer, devState, takeShot,
    viewDiscover, viewSearch, viewDetail, viewLibrary, viewSettings, openResourcePanel,
  };
})();
