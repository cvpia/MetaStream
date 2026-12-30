package app.metastream.mobile;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Bundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import app.metastream.core.ApiException;
import app.metastream.core.Core;
import app.metastream.core.Fmt;
import app.metastream.core.Models;
import app.metastream.core.R;
import app.metastream.core.Ui;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 发现页：TMDB / 豆瓣、电影 / 剧集、分类、筛选、分页、自动转存进度与加入自动转存。 */
public class DiscoverFragment extends Fragment {
    private Core core;
    private final String D_source = "tmdb";
    private String source = "tmdb";
    private String type = "movie";
    private String category = "all";
    private String year = "", sort = "", genre = "", region = "", rating = "";
    private int page = 1, totalPages = 1, total = 0;
    private final List<Models.UnifiedItem> items = new ArrayList<>();
    private boolean loading = false;
    private String error = "", errorTitle = "";
    private boolean needsTmdb = false;
    private int reqId = 0;

    private LinearLayout rootBox;
    private LinearLayout catRow;
    private TextView sumText, filterBtn;
    private LinearLayout statusBox;
    private RecyclerView grid;
    private LinearLayout footer;
    private Adapter adapter;
    private boolean alive = true;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable apPoll;

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        core = Core.get();
        boolean tmdbReady = core.boot != null && core.boot.tmdb != null
                && ((core.boot.tmdb.apiKey != null && !core.boot.tmdb.apiKey.isEmpty()) || (core.boot.tmdb.accessToken != null && !core.boot.tmdb.accessToken.isEmpty()));
        if (core.isLocalMode() && !tmdbReady) {
            source = "douban";
            category = "hot";
        }
        rootBox = Widgets.vbox(requireContext());
        rootBox.setBackgroundColor(Widgets.bg());
        int pad = Widgets.dp(16);
        rootBox.setPadding(pad, Widgets.dp(4), pad, 0);
        buildHeader();
        statusBox = Widgets.vbox(requireContext());
        rootBox.addView(statusBox);
        grid = new RecyclerView(requireContext());
        grid.setLayoutManager(new GridLayoutManager(requireContext(), 3));
        grid.setClipToPadding(false);
        grid.setPadding(0, 0, 0, Widgets.dp(8));
        adapter = new Adapter();
        grid.setAdapter(adapter);
        rootBox.addView(grid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        footer = Widgets.vbox(requireContext());
        rootBox.addView(footer);
        return rootBox;
    }

    private void buildHeader() {
        Context ctx = requireContext();
        LinearLayout seg = Widgets.hbox(ctx);
        TextView tmdbChip = Widgets.chip(ctx, "TMDB", true, v -> setSource("tmdb"));
        TextView doubanChip = Widgets.chip(ctx, "豆瓣", false, v -> setSource("douban"));
        tmdbChip.setTag("src_tmdb");
        doubanChip.setTag("src_douban");
        seg.addView(tmdbChip);
        seg.addView(doubanChip);
        seg.addView(Widgets.spacer(ctx, 8));
        TextView movie = Widgets.chip(ctx, "电影", true, v -> setType("movie"));
        TextView tv = Widgets.chip(ctx, "剧集", false, v -> setType("tv"));
        movie.setTag("type_movie");
        tv.setTag("type_tv");
        seg.addView(movie);
        seg.addView(tv);
        rootBox.addView(seg);
        LinearLayout tools = Widgets.hbox(ctx);
        filterBtn = Widgets.chip(ctx, "筛选", false, v -> showFilterDialog());
        tools.addView(filterBtn);
        TextView ap = Widgets.chip(ctx, "加入自动转存", false, v -> addToAutoPlan());
        tools.addView(ap);
        rootBox.addView(tools);
        sumText = Widgets.hint(ctx, "");
        sumText.setSingleLine(true);
        sumText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sumText.setPadding(Widgets.dp(6), Widgets.dp(1), 0, Widgets.dp(3));
        rootBox.addView(sumText, Widgets.matchWrap());
        catRow = Widgets.hbox(ctx);
        rootBox.addView(Widgets.hscroll(ctx, catRow));
    }

    private void refreshSeg() {
        View root = rootBox;
        setChipOn(root.findViewWithTag("src_tmdb"), "tmdb".equals(source));
        setChipOn(root.findViewWithTag("src_douban"), "douban".equals(source));
        setChipOn(root.findViewWithTag("type_movie"), "movie".equals(type));
        setChipOn(root.findViewWithTag("type_tv"), "tv".equals(type));
        filterBtn.setText(filterCount() > 0 ? "筛选 · " + filterCount() : "筛选");
        setChipOn(filterBtn, filterCount() > 0);
    }

    private void setChipOn(View v, boolean on) {
        if (!(v instanceof TextView)) return;
        TextView t = (TextView) v;
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setCornerRadius(Widgets.dp(18));
        d.setColor(on ? Widgets.accent() : Widgets.panel2());
        if (!on) d.setStroke(Widgets.dp(1), Widgets.border());
        t.setBackground(d);
        t.setTextColor(on ? (Widgets.isDarkColor(Widgets.accent()) ? 0xFFFFFFFF : 0xFF06110E) : Widgets.text());
    }

    private List<Models.Option> cats() {
        List<Models.Option> out = new ArrayList<>();
        Models.MetaData m = core.metaData;
        if (m == null) return out;
        if ("douban".equals(source)) {
            Map<String, List<Models.DoubanCategory>> db = m.douban;
            List<Models.DoubanCategory> list = db == null ? null : db.get(type);
            if (list != null) for (Models.DoubanCategory c : list) out.add(new Models.Option(c.key, c.label));
        } else {
            Map<String, List<Models.Option>> tm = m.tmdb;
            List<Models.Option> list = tm == null ? null : tm.get(type);
            if (list != null) out.addAll(list);
        }
        return out;
    }

    private int filterCount() {
        int n = 0;
        for (String s : new String[]{year, genre, region, rating, sort}) if (s != null && !s.isEmpty()) n++;
        return n;
    }

    private String catLabel() {
        for (Models.Option o : cats()) if (o.key.equals(category)) return o.label;
        return "全部";
    }

    private void setSource(String s) {
        if (s.equals(source)) return;
        source = s;
        category = "douban".equals(s) ? "hot" : "all";
        year = sort = genre = region = rating = "";
        paintCats();
        refreshSeg();
        resetAndLoad();
    }

    private void setType(String t) {
        if (t.equals(type)) return;
        type = t;
        category = "all";
        year = genre = region = rating = "";
        paintCats();
        refreshSeg();
        resetAndLoad();
    }

    private void paintCats() {
        Context ctx = requireContext();
        catRow.removeAllViews();
        for (Models.Option o : cats()) {
            boolean on = o.key.equals(category);
            catRow.addView(Widgets.chip(ctx, o.label, on, v -> {
                if (o.key.equals(category)) return;
                category = o.key;
                paintCats();
                resetAndLoad();
            }));
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        alive = true;
        if (core.metaData == null) {
            core.async(() -> core.ensureMeta(), new Core.Cb<Models.MetaData>() {
                @Override
                public void ok(Models.MetaData m) {
                    if (!alive) return;
                    paintCats();
                    load(true);
                }

                @Override
                public void fail(ApiException e) {
                    if (!alive) return;
                    errorTitle = "加载筛选项失败";
                    error = Ui.errText(e);
                    render();
                }
            });
        } else {
            if (catRow.getChildCount() == 0) paintCats();
            if (items.isEmpty() && !loading) load(true);
        }
        refreshSeg();
        startApPoll();
    }

    @Override
    public void onPause() {
        super.onPause();
        alive = false;
        stopApPoll();
    }

    private void resetAndLoad() {
        page = 1;
        items.clear();
        error = "";
        errorTitle = "";
        needsTmdb = false;
        load(true);
    }

    private void load(boolean reset) {
        if (loading && !reset) return;
        final boolean tmdbConfigured = core.boot != null && core.boot.tmdb != null
                && ((core.boot.tmdb.apiKey != null && !core.boot.tmdb.apiKey.isEmpty()) || (core.boot.tmdb.accessToken != null && !core.boot.tmdb.accessToken.isEmpty()));
        if ("tmdb".equals(source) && core.boot != null && core.boot.tmdb != null && !tmdbConfigured) {
            error = "TMDB 需要先配置 API Key（访问令牌），配置完成后即可使用发现页。";
            errorTitle = "尚未配置 TMDB";
            needsTmdb = true;
            loading = false;
            render();
            return;
        }
        loading = true;
        final int rid = ++reqId;
        final int reqPage = reset ? 1 : page + 1;
        render();
        Map<String, String> q = new LinkedHashMap<>();
        q.put("source", source);
        q.put("type", type);
        q.put("category", category);
        q.put("page", String.valueOf(reqPage));
        if (!year.isEmpty()) q.put("year", year);
        if (!sort.isEmpty()) q.put("sort", sort);
        if (!genre.isEmpty()) q.put("genre", genre);
        if (!region.isEmpty()) q.put("region", region);
        if (!rating.isEmpty()) q.put("rating", rating);
        core.async(() -> core.meta.discover(q), new Core.Cb<Models.DiscoverResponse>() {
            @Override
            public void ok(Models.DiscoverResponse resp) {
                if (!alive || rid != reqId) return;
                loading = false;
                core.markInLibrary(resp.items);
                if (reset) items.clear();
                if (resp.items != null) {
                    java.util.Set<String> seen = new java.util.HashSet<>();
                    for (Models.UnifiedItem x : items) seen.add(x.key());
                    for (Models.UnifiedItem x : resp.items) {
                        if (seen.add(x.key())) items.add(x);
                    }
                }
                page = resp.page > 0 ? resp.page : reqPage;
                totalPages = Math.max(1, resp.totalPages);
                total = resp.total > 0 ? resp.total : items.size();
                error = "";
                render();
            }

            @Override
            public void fail(ApiException e) {
                if (!alive || rid != reqId) return;
                loading = false;
                needsTmdb = e.getMessage() != null && (e.getMessage().contains("TMDB") || e.getMessage().contains("令牌"));
                errorTitle = needsTmdb ? "TMDB 配置有误" : "加载失败";
                error = Ui.errText(e);
                render();
            }
        });
    }

    private void render() {
        if (rootBox == null) return;
        refreshSeg();
        sumText.setText(("douban".equals(source) ? "豆瓣" : "TMDB") + " · " + ("tv".equals(type) ? "电视剧" : "电影") + " · " + catLabel() + (total > 0 ? " · 共 " + total + " 条" : ""));
        adapter.notifyDataSetChanged();
        footer.removeAllViews();
        statusBox.removeAllViews();
        Context ctx = getContext();
        if (ctx == null) return;
        if (loading && items.isEmpty()) {
            statusBox.addView(Widgets.loading(ctx));
            return;
        }
        if (!error.isEmpty() && items.isEmpty()) {
            LinearLayout box = Widgets.vbox(ctx);
            box.setGravity(Gravity.CENTER_HORIZONTAL);
            box.setPadding(0, Widgets.dp(48), 0, 0);
            box.addView(Widgets.tv(ctx, errorTitle, 16, Widgets.text(), true));
            TextView m = Widgets.hint(ctx, error);
            m.setGravity(Gravity.CENTER);
            m.setPadding(Widgets.dp(12), Widgets.dp(8), Widgets.dp(12), Widgets.dp(14));
            box.addView(m);
            if (needsTmdb && core.isAdmin()) {
                LinearLayout acts = Widgets.hbox(ctx);
                acts.addView(Widgets.btn(ctx, "去配置 TMDB", true, v -> {
                    if (getActivity() instanceof MainActivity) {
                        SettingsFragment.pendingTab = "tmdb";
                        ((MainActivity) getActivity()).switchTab(2);
                    }
                }));
                box.addView(acts);
            } else {
                box.addView(Widgets.btn(ctx, "重试", true, v -> load(true)));
            }
            statusBox.addView(box);
            return;
        }
        if (items.isEmpty()) {
            LinearLayout box = Widgets.vbox(ctx);
            box.setGravity(Gravity.CENTER_HORIZONTAL);
            box.setPadding(0, Widgets.dp(48), 0, 0);
            box.addView(Widgets.tv(ctx, "暂无内容", 16, Widgets.text(), true));
            box.addView(Widgets.hint(ctx, "换个分类或筛选条件试试。"));
            statusBox.addView(box);
            return;
        }
        if (page < totalPages) {
            com.google.android.material.button.MaterialButton more = Widgets.btn(ctx, loading ? "加载中…" : "加载更多（第 " + (page + 1) + " / " + totalPages + " 页）", false, null);
            more.setEnabled(!loading);
            more.setOnClickListener(v -> load(false));
            footer.addView(more, Widgets.matchWrap());
        } else {
            TextView end = Widgets.hint(ctx, "已加载全部 " + items.size() + " 条");
            end.setGravity(Gravity.CENTER);
            end.setPadding(0, Widgets.dp(10), 0, Widgets.dp(16));
            footer.addView(end);
        }
    }

    // ---------------- filters ----------------
    private void showFilterDialog() {
        Context ctx = requireContext();
        Models.MetaData m = core.metaData;
        if (m == null) return;
        final String[] tmp = {year, genre, region, rating, sort};
        LinearLayout box = Widgets.vbox(ctx);
        int pad = Widgets.dp(18);
        box.setPadding(pad, Widgets.dp(6), pad, pad);
        Runnable[] paint = new Runnable[1];
        paint[0] = () -> {
            box.removeAllViews();
            List<Object[]> fields = new ArrayList<>();
            fields.add(new Object[]{"年度", m.years});
            List<Models.Option> genres = new ArrayList<>();
            genres.add(new Models.Option("", "全部类型"));
            if (m.genres != null && m.genres.get(type) != null) genres.addAll(m.genres.get(type));
            fields.add(new Object[]{"类型", genres});
            fields.add(new Object[]{"地区", m.regions});
            fields.add(new Object[]{"评分", m.ratings});
            List<Models.Option> sorts = new ArrayList<>();
            sorts.add(new Models.Option("", "默认排序"));
            if (m.sorts != null && m.sorts.get(type) != null) sorts.addAll(m.sorts.get(type));
            fields.add(new Object[]{"排序", "douban".equals(source) ? sorts.subList(0, 1) : sorts});
            for (int i = 0; i < fields.size(); i++) {
                final int idx = i;
                String label = (String) fields.get(i)[0];
                @SuppressWarnings("unchecked") List<Models.Option> opts = (List<Models.Option>) fields.get(i)[1];
                if (opts == null) continue;
                TextView l = Widgets.label(ctx, label);
                l.setPadding(0, Widgets.dp(8), 0, Widgets.dp(2));
                box.addView(l);
                LinearLayout wrap = Widgets.vbox(ctx);
                LinearLayout line = Widgets.hbox(ctx);
                for (Models.Option o : opts) {
                    TextView chip = Widgets.chip(ctx, o.label, o.key.equals(tmp[idx]), v -> {
                        tmp[idx] = o.key;
                        paint[0].run();
                    });
                    line.addView(chip);
                    if (line.getChildCount() >= 4) {
                        wrap.addView(line);
                        line = Widgets.hbox(ctx);
                    }
                }
                if (line.getChildCount() > 0) wrap.addView(line);
                box.addView(wrap);
            }
        };
        paint[0].run();
        android.widget.ScrollView sv = new android.widget.ScrollView(ctx);
        sv.addView(box);
        AlertDialog dlg = new AlertDialog.Builder(ctx).setTitle("筛选")
                .setView(sv)
                .setNegativeButton("重置", null)
                .setNeutralButton("取消", null)
                .setPositiveButton("应用", null).create();
        dlg.show();
        dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
            tmp[0] = tmp[1] = tmp[2] = tmp[3] = tmp[4] = "";
            paint[0].run();
        });
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            year = tmp[0];
            genre = tmp[1];
            region = tmp[2];
            rating = tmp[3];
            sort = tmp[4];
            dlg.dismiss();
            resetAndLoad();
        });
    }

    private void addToAutoPlan() {
        if (!core.isAdmin()) {
            Ui.toast(requireContext(), "仅管理员可加入自动转存计划");
            return;
        }
        Models.AutoPlanRule rule = new Models.AutoPlanRule();
        rule.source = source;
        rule.mediaType = type;
        rule.category = category;
        rule.year = year;
        rule.genre = genre;
        rule.region = region;
        rule.rating = rating;
        rule.sort = !sort.isEmpty() ? sort : ("douban".equals(source) ? "" : "popularity.desc");
        rule.maxItems = 0;
        rule.enabled = true;
        StringBuilder name = new StringBuilder();
        name.append("douban".equals(source) ? "豆瓣" : "TMDB").append(" / ").append("tv".equals(type) ? "剧集" : "电影").append(" / ").append(catLabel());
        if (!year.isEmpty()) name.append(" / ").append(year);
        if (!rating.isEmpty()) name.append(" / ").append(rating).append("分以上");
        rule.name = name.toString();
        core.async(() -> core.meta.addAutoPlanRule(rule), new Core.Cb<com.google.gson.JsonObject>() {
            @Override
            public void ok(com.google.gson.JsonObject o) {
                boolean replaced = o != null && o.has("replaced") && o.get("replaced").getAsBoolean();
                Ui.toast(requireContext(), replaced ? "筛选规则已更新" : "已加入自动转存计划：" + rule.name);
                if (core.boot != null && core.boot.autoPlan != null && o != null && o.has("config")) {
                    try {
                        core.boot.autoPlan = core.api.gson.fromJson(o.get("config"), Models.AutoPlanConfig.class);
                    } catch (RuntimeException ignored) {
                    }
                }
            }

            @Override
            public void fail(ApiException e) {
                Ui.toast(requireContext(), Ui.errText(e));
            }
        });
    }

    // ---------------- auto plan progress polling ----------------
    private void startApPoll() {
        stopApPoll();
        if (!core.isAdmin()) return;
        apPoll = new Runnable() {
            @Override
            public void run() {
                if (!alive) return;
                core.async(() -> core.meta.autoPlanProgress(), new Core.Cb<Models.AutoPlanStatus>() {
                    @Override
                    public void ok(Models.AutoPlanStatus st) {
                        if (!alive) return;
                        renderApProgress(st);
                        handler.postDelayed(apPoll, st != null && st.running ? 1500 : 8000);
                    }

                    @Override
                    public void fail(ApiException e) {
                        if (alive) handler.postDelayed(apPoll, 15000);
                    }
                });
            }
        };
        handler.postDelayed(apPoll, 1200);
    }

    private void stopApPoll() {
        if (apPoll != null) handler.removeCallbacks(apPoll);
        apPoll = null;
    }

    private TextView apView;

    private void renderApProgress(Models.AutoPlanStatus st) {
        if (rootBox == null) return;
        Context ctx = getContext();
        if (ctx == null || st == null) return;
        boolean show = st.running && !"".equals(st.stage == null ? "" : st.stage);
        if (!show) {
            if (apView != null) apView.setVisibility(View.GONE);
            return;
        }
        if (apView == null) {
            apView = Widgets.tv(ctx, "", 11.5f, Widgets.accent(), true);
            apView.setBackground(Ui.roundRectStroke(ctx, Ui.alpha(Widgets.accent(), 0.12f), Ui.alpha(Widgets.accent(), 0.4f), 10, 1));
            apView.setPadding(Widgets.dp(10), Widgets.dp(6), Widgets.dp(10), Widgets.dp(6));
            rootBox.addView(apView, 1);
        }
        apView.setVisibility(View.VISIBLE);
        StringBuilder sb = new StringBuilder("自动转存进行中");
        if (st.stage != null && !st.stage.isEmpty()) sb.append(" · ").append(st.stage);
        if (st.current != null && !st.current.isEmpty()) sb.append(" · ").append(st.current);
        if (st.total > 0) sb.append(" · ").append(st.processed).append("/").append(st.total);
        if (st.transferred > 0) sb.append(" · 已转存 ").append(st.transferred);
        if (st.failed > 0) sb.append(" · 失败 ").append(st.failed);
        apView.setText(sb.toString());
    }

    // ---------------- adapter ----------------
    private class Adapter extends RecyclerView.Adapter<Adapter.VH> {
        class VH extends RecyclerView.ViewHolder {
            FrameLayout card;
            ImageView poster;
            TextView rate, flag, inlib, title, sub;

            VH(View v) {
                super(v);
                card = (FrameLayout) v;
            }
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context ctx = parent.getContext();
            FrameLayout card = new FrameLayout(ctx);
            int itemW = (ctx.getResources().getDisplayMetrics().widthPixels - Widgets.dp(32) - Widgets.dp(16)) / 3;
            int posterH = (int) (itemW * 1.48f);
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(itemW, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, Widgets.dp(4), Widgets.dp(8), Widgets.dp(8));
            card.setLayoutParams(lp);
            card.setBackground(Widgets.cardBg(ctx, 10));
            card.setClipToOutline(true);
            VH vh = new VH(card);
            LinearLayout inner = Widgets.vbox(ctx);
            FrameLayout pw = new FrameLayout(ctx);
            ImageView iv = new ImageView(ctx);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setBackgroundResource(R.drawable.bg_poster_placeholder);
            pw.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, posterH));
            vh.poster = iv;
            TextView rate = Widgets.tv(ctx, "", 10.5f, 0xFFFFFFFF, true);
            rate.setBackground(Ui.roundRect(ctx, 0xAA000000, 6));
            rate.setPadding(Widgets.dp(5), Widgets.dp(1), Widgets.dp(5), Widgets.dp(1));
            FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.gravity = Gravity.BOTTOM | Gravity.START;
            rlp.setMargins(Widgets.dp(5), 0, 0, Widgets.dp(5));
            pw.addView(rate, rlp);
            vh.rate = rate;
            TextView flag = Widgets.tv(ctx, "剧集", 10, 0xFFFFFFFF, true);
            flag.setBackground(Ui.roundRect(ctx, Ui.alpha(Widgets.accent(), 0.92f), 5));
            flag.setPadding(Widgets.dp(5), Widgets.dp(1), Widgets.dp(5), Widgets.dp(1));
            FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            flp.gravity = Gravity.TOP | Gravity.END;
            flp.setMargins(0, Widgets.dp(5), Widgets.dp(5), 0);
            pw.addView(flag, flp);
            vh.flag = flag;
            TextView inlib = Widgets.tv(ctx, "✓ 已入库", 10, 0xFFFFFFFF, true);
            inlib.setBackground(Ui.roundRect(ctx, 0xCC0F7B5F, 5));
            inlib.setPadding(Widgets.dp(5), Widgets.dp(1), Widgets.dp(5), Widgets.dp(1));
            FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp.gravity = Gravity.BOTTOM | Gravity.END;
            ilp.setMargins(0, 0, Widgets.dp(5), Widgets.dp(5));
            pw.addView(inlib, ilp);
            vh.inlib = inlib;
            inner.addView(pw);
            LinearLayout meta = Widgets.vbox(ctx);
            int mp = Widgets.dp(7);
            meta.setPadding(mp, Widgets.dp(5), mp, Widgets.dp(7));
            TextView title = Widgets.tv(ctx, "", 12.5f, Widgets.text(), true);
            title.setMaxLines(1);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            TextView sub = Widgets.tv(ctx, "", 10.5f, Widgets.muted(), false);
            sub.setMaxLines(1);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            meta.addView(title);
            meta.addView(sub);
            inner.addView(meta);
            card.addView(inner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            vh.title = title;
            vh.sub = sub;
            return vh;
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int position) {
            Models.UnifiedItem it = items.get(position);
            Ui.loadImage(h.poster, it.poster, R.drawable.bg_poster_placeholder);
            if (it.vote > 0) {
                h.rate.setVisibility(View.VISIBLE);
                h.rate.setText("★ " + String.format(java.util.Locale.US, "%.1f", it.vote));
            } else {
                h.rate.setVisibility(View.GONE);
            }
            h.flag.setVisibility("tv".equals(it.mediaType) ? View.VISIBLE : View.GONE);
            h.inlib.setVisibility(it.inLibrary ? View.VISIBLE : View.GONE);
            h.title.setText(it.title);
            String yr = it.year != null && !it.year.isEmpty() ? it.year : (it.date != null && it.date.length() >= 4 ? it.date.substring(0, 4) : "");
            h.sub.setText(Fmt.joinNonEmpty(" · ", java.util.Arrays.asList(yr, "douban".equals(it.source) ? "豆瓣" : "TMDB")));
            // 入库样式：标题变绿
            h.title.setTextColor(it.inLibrary ? (Widgets.light() ? 0xFF0B7A5C : 0xFF5EE0B8) : Widgets.text());
            h.card.setOnClickListener(v -> {
                if (getActivity() instanceof Host) ((Host) getActivity()).openDetail(it.source, it.mediaType, String.valueOf(it.id));
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }

}
