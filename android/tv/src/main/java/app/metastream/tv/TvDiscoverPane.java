package app.metastream.tv;

import android.app.Activity;
import android.app.Dialog;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import app.metastream.core.ApiException;
import app.metastream.core.Core;
import app.metastream.core.Models;
import app.metastream.core.Ui;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** TV 发现页：TMDB / 豆瓣、电影 / 剧集、分类、筛选、分页与加入自动转存。 */
public class TvDiscoverPane {
    private final Activity act;
    private final TvHost host;
    private final Core core;
    private final LinearLayout root;
    private final LinearLayout catRow;
    private final LinearLayout gridBox;
    private final LinearLayout footerBox;
    private final LinearLayout apBox;
    private final ScrollView bodyScroll;
    private final TextView sumText;
    private final TextView filterBtn;
    private final TextView srcTmdb, srcDouban, typeMovie, typeTv;
    private TextView apView;

    private String source = "tmdb";
    private String type = "movie";
    private String category = "all";
    private String year = "", sort = "", genre = "", region = "", rating = "";
    private int page = 1, totalPages = 1, total = 0;
    private final List<Models.UnifiedItem> items = new ArrayList<>();
    private final List<View> cards = new ArrayList<>();
    private final List<String> catKeys = new ArrayList<>();
    private final List<TextView> catChips = new ArrayList<>();
    private boolean loading = false, shown = false, metaLoading = false;
    private String error = "", errorTitle = "";
    private boolean needsTmdb = false;
    private int reqId = 0;
    private boolean resetScrollOnce = false;
    private int focusCardIndex = -1;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable apPoll;

    public TvDiscoverPane(Activity act, TvHost host) {
        this.act = act;
        this.host = host;
        this.core = Core.get();
        root = TvUi.vbox(act);
        root.setBackgroundColor(TvUi.BG);
        root.setPadding(TvUi.dp(18), TvUi.dp(8), TvUi.dp(18), 0);

        LinearLayout head = TvUi.hbox(act);
        head.addView(TvUi.titleCompact(act, "发现"));
        head.addView(TvUi.gap(act, 12));
        boolean tmdbReady = core.boot != null && core.boot.tmdb != null
                && ((core.boot.tmdb.apiKey != null && !core.boot.tmdb.apiKey.isEmpty()) || (core.boot.tmdb.accessToken != null && !core.boot.tmdb.accessToken.isEmpty()));
        if (core.isLocalMode() && !tmdbReady) {
            source = "douban";
            category = "hot";
        }
        srcTmdb = TvUi.chipSmall(act, "TMDB", "tmdb".equals(source), v -> setSource("tmdb"));
        srcDouban = TvUi.chipSmall(act, "豆瓣", "douban".equals(source), v -> setSource("douban"));
        head.addView(srcTmdb);
        head.addView(TvUi.gap(act, 6));
        head.addView(srcDouban);
        head.addView(TvUi.gap(act, 14));
        typeMovie = TvUi.chipSmall(act, "电影", true, v -> setType("movie"));
        typeTv = TvUi.chipSmall(act, "剧集", false, v -> setType("tv"));
        head.addView(typeMovie);
        head.addView(TvUi.gap(act, 6));
        head.addView(typeTv);
        head.addView(new View(act), new LinearLayout.LayoutParams(0, 1, 1f));
        filterBtn = TvUi.chipSmall(act, "筛选", false, v -> showFilterDialog());
        head.addView(filterBtn);
        head.addView(TvUi.gap(act, 6));
        TextView apBtn = TvUi.chipSmall(act, "加入自动转存", false, v -> addToAutoPlan());
        head.addView(apBtn);
        root.addView(head, TvUi.matchWrap());

        LinearLayout sub = TvUi.hbox(act);
        sumText = TvUi.hint(act, "");
        sumText.setTextSize(11.5f);
        sub.addView(sumText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(sub, TvUi.matchWrap());

        catRow = TvUi.hbox(act);
        catRow.setPadding(0, TvUi.dp(4), 0, TvUi.dp(2));
        root.addView(TvUi.hscroll(act, catRow), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        apBox = TvUi.vbox(act);
        root.addView(apBox, TvUi.matchWrap());

        gridBox = TvUi.vbox(act);
        gridBox.setClipChildren(false);
        footerBox = TvUi.vbox(act);
        footerBox.setGravity(Gravity.CENTER_HORIZONTAL);
        footerBox.setPadding(0, TvUi.dp(4), 0, TvUi.dp(14));
        gridBox.addView(footerBox, TvUi.matchWrap());
        bodyScroll = new ScrollView(act);
        bodyScroll.setVerticalScrollBarEnabled(false);
        bodyScroll.setClipToPadding(false);
        bodyScroll.addView(gridBox, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        bodyScroll.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
            if (!loading && page < totalPages && !items.isEmpty() && gridBox.getHeight() > 0
                    && scrollY + v.getHeight() >= gridBox.getHeight() - TvUi.dp(90)) {
                load(false);
            }
        });
        root.addView(bodyScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        refreshSeg();
    }

    public View view() {
        return root;
    }

    public void requestInitialFocus() {
        TextView first = "douban".equals(source) ? srcDouban : srcTmdb;
        first.post(() -> {
            if (!first.requestFocus() && items.size() > 0 && !cards.isEmpty()) cards.get(0).requestFocus();
        });
    }

    public void onShown() {
        shown = true;
        ensureMetaAndLoad();
        startApPoll();
    }

    public void onHidden() {
        shown = false;
        stopApPoll();
    }

    public void onResume() {
        if (shown) startApPoll();
    }

    public void onPause() {
        stopApPoll();
    }

    private void ensureMetaAndLoad() {
        if (!shown) return;
        if (core.metaData != null) {
            paintCats();
            if (items.isEmpty() && !loading) load(true);
            return;
        }
        if (metaLoading) return;
        metaLoading = true;
        core.async(() -> core.ensureMeta(), new Core.Cb<Models.MetaData>() {
            @Override
            public void ok(Models.MetaData m) {
                metaLoading = false;
                if (!shown) return;
                paintCats();
                if (items.isEmpty() && !loading) load(true);
            }

            @Override
            public void fail(ApiException e) {
                metaLoading = false;
                if (!shown) return;
                errorTitle = "加载筛选项失败";
                error = Ui.errText(e);
                needsTmdb = false;
                render();
            }
        });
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

    private String catLabel() {
        for (Models.Option o : cats()) if (o.key.equals(category)) return o.label;
        return "全部";
    }

    private void paintCats() {
        List<Models.Option> list = cats();
        if (list.isEmpty()) {
            catRow.removeAllViews();
            catKeys.clear();
            catChips.clear();
            catRow.addView(TvUi.hint(act, core.metaData == null ? "正在加载分类…" : "该来源暂无分类"));
            return;
        }
        boolean found = false;
        for (Models.Option o : list) if (o.key.equals(category)) found = true;
        if (!found) {
            boolean hasAll = false;
            for (Models.Option o : list) if ("all".equals(o.key)) hasAll = true;
            category = hasAll ? "all" : list.get(0).key;
        }
        if (!catKeys.isEmpty() && catKeys.size() == list.size()) {
            // keep existing chip views only when the option keys are identical
            boolean same = true;
            for (int i = 0; i < list.size(); i++) {
                if (!catKeys.get(i).equals(list.get(i).key)) {
                    same = false;
                    break;
                }
            }
            if (same) {
                for (int i = 0; i < list.size(); i++) setCatChip(i, list.get(i).key.equals(category));
                return;
            }
        }
        catRow.removeAllViews();
        catKeys.clear();
        catChips.clear();
        for (final Models.Option o : list) {
            final int idx = catKeys.size();
            catKeys.add(o.key);
            TextView chip = TvUi.chipSmall(act, o.label, o.key.equals(category), v -> {
                if (o.key.equals(category)) return;
                category = o.key;
                for (int i = 0; i < catKeys.size(); i++) setCatChip(i, i == idx);
                resetAndLoad();
            });
            catChips.add(chip);
            LinearLayout.LayoutParams lp = TvUi.wrapWrap();
            lp.rightMargin = TvUi.dp(8);
            catRow.addView(chip, lp);
        }
    }

    private void setCatChip(int i, boolean on) {
        if (i >= 0 && i < catChips.size()) TvUi.setChip(catChips.get(i), on);
    }

    private int filterCount() {
        int n = 0;
        for (String s : new String[]{year, genre, region, rating, sort}) if (s != null && !s.isEmpty()) n++;
        return n;
    }

    private void refreshSeg() {
        TvUi.setChip(srcTmdb, "tmdb".equals(source));
        TvUi.setChip(srcDouban, "douban".equals(source));
        TvUi.setChip(typeMovie, "movie".equals(type));
        TvUi.setChip(typeTv, "tv".equals(type));
        int fc = filterCount();
        filterBtn.setText(fc > 0 ? "筛选 · " + fc : "筛选");
        TvUi.setChip(filterBtn, fc > 0);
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

    private void resetAndLoad() {
        page = 1;
        items.clear();
        cards.clear();
        focusCardIndex = -1;
        resetScrollOnce = true;
        load(true);
    }

    private void load(boolean reset) {
        if (loading && !reset) return;
        if (!shown && !reset) return;
        final boolean tmdbOk = core.boot != null && core.boot.tmdb != null
                && ((core.boot.tmdb.apiKey != null && !core.boot.tmdb.apiKey.isEmpty()) || (core.boot.tmdb.accessToken != null && !core.boot.tmdb.accessToken.isEmpty()));
        if ("tmdb".equals(source) && core.boot != null && core.boot.tmdb != null && !tmdbOk) {
            errorTitle = "尚未配置 TMDB";
            error = "TMDB 需要先配置 API Key（访问令牌），配置完成后即可使用发现页。";
            needsTmdb = true;
            loading = false;
            items.clear();
            render();
            return;
        }
        loading = true;
        error = "";
        errorTitle = "";
        needsTmdb = false;
        final int rid = ++reqId;
        final int reqPage = reset ? 1 : page + 1;
        final int prevCount = items.size();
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
                if (rid != reqId || !shown) return;
                loading = false;
                core.markInLibrary(resp.items);
                if (reset) items.clear();
                if (resp.items != null) {
                    Set<String> seen = new HashSet<>();
                    for (Models.UnifiedItem x : items) seen.add(x.key());
                    for (Models.UnifiedItem x : resp.items) if (seen.add(x.key())) items.add(x);
                }
                page = resp.page > 1 ? resp.page : reqPage;
                totalPages = Math.max(1, resp.totalPages);
                total = resp.total;
                if (!reset && prevCount < items.size()) focusCardIndex = prevCount;
                render();
            }

            @Override
            public void fail(ApiException e) {
                if (rid != reqId || !shown) return;
                loading = false;
                if (reset) {
                    items.clear();
                    cards.clear();
                }
                errorTitle = "加载失败";
                error = Ui.errText(e);
                needsTmdb = false;
                render();
            }
        });
    }

    private void render() {
        refreshSeg();
        if (!loading || !items.isEmpty()) {
            sumText.setText(items.isEmpty() ? "" : ("共 " + total + " 部 · 第 " + page + " / " + totalPages + " 页"));
        } else {
            sumText.setText("正在加载…");
        }
        // leave the catRow alone (chips live there); rebuild grid area
        gridBox.removeAllViews();
        cards.clear();
        if (loading && items.isEmpty()) {
            LinearLayout l = TvUi.hbox(act);
            l.setGravity(Gravity.CENTER);
            l.setPadding(0, TvUi.dp(60), 0, 0);
            l.addView(new ProgressBar(act));
            TextView t = TvUi.hint(act, "正在加载内容…");
            t.setPadding(TvUi.dp(12), 0, 0, 0);
            l.addView(t);
            gridBox.addView(l, TvUi.matchWrap());
            return;
        }
        if (items.isEmpty()) {
            LinearLayout box = TvUi.vbox(act);
            box.setGravity(Gravity.CENTER_HORIZONTAL);
            box.setPadding(0, TvUi.dp(54), 0, 0);
            if (!error.isEmpty()) {
                TextView h = TvUi.heading(act, errorTitle.isEmpty() ? "加载失败" : errorTitle);
                box.addView(h);
                TextView m = TvUi.hint(act, error);
                m.setGravity(Gravity.CENTER);
                m.setMaxWidth(TvUi.dp(640));
                m.setPadding(TvUi.dp(12), TvUi.dp(6), TvUi.dp(12), TvUi.dp(14));
                box.addView(m);
                LinearLayout acts = TvUi.hbox(act);
                if (needsTmdb && core.isAdmin()) {
                    acts.addView(TvUi.btn(act, "去配置 TMDB", true, v -> host.openSettings("tmdb")));
                } else if (core.metaData == null) {
                    acts.addView(TvUi.btn(act, "重试", true, v -> {
                        error = "";
                        errorTitle = "";
                        ensureMetaAndLoad();
                    }));
                } else {
                    acts.addView(TvUi.btn(act, "重试", true, v -> load(true)));
                }
                box.addView(acts);
            } else {
                box.addView(TvUi.heading(act, "暂无内容"));
                box.addView(TvUi.hint(act, "换个分类或调整筛选条件试试。"));
            }
            gridBox.addView(box, TvUi.matchWrap());
            return;
        }
        final int cols = TvUi.gridCols(94, TvUi.paneReservedDp(), 7);
        final int posterH = TvUi.posterH(cols, TvUi.paneReservedDp());
        final List<Models.UnifiedItem> snapshot = new ArrayList<>(items);
        TvUi.addGrid(gridBox, snapshot, cols, (it, index) -> {
            View v = TvUi.posterCard(act, it, posterH, clicked -> host.openDetail(it.source, it.mediaType, String.valueOf(it.id)));
            cards.add(v);
            return v;
        });
        gridBox.addView(footerBox, TvUi.matchWrap());
        footerBox.removeAllViews();
        if (loading) {
            LinearLayout l = TvUi.hbox(act);
            l.addView(new ProgressBar(act));
            TextView t = TvUi.hint(act, "加载中…");
            t.setPadding(TvUi.dp(10), 0, 0, 0);
            l.addView(t);
            footerBox.addView(l);
        } else if (page < totalPages) {
            TextView more = TvUi.btn(act, "加载更多（第 " + (page + 1) + " / " + totalPages + " 页）", false, v -> load(false));
            footerBox.addView(more);
        } else {
            footerBox.addView(TvUi.hint(act, "已加载全部 " + items.size() + " 条"));
        }
        if (resetScrollOnce) {
            resetScrollOnce = false;
            bodyScroll.post(() -> bodyScroll.scrollTo(0, 0));
        }
        if (focusCardIndex >= 0) {
            final int fi = Math.min(focusCardIndex, cards.size() - 1);
            focusCardIndex = -1;
            if (fi >= 0) {
                final View target = cards.get(fi);
                target.post(target::requestFocus);
            }
        }
    }

    // ---------------- filter dialog ----------------
    private static List<Models.Option> withAll(List<Models.Option> src, String allLabel) {
        List<Models.Option> out = new ArrayList<>();
        boolean hasEmpty = src != null && !src.isEmpty() && (src.get(0).key == null || src.get(0).key.isEmpty());
        if (!hasEmpty) out.add(new Models.Option("", allLabel));
        if (src != null) out.addAll(src);
        return out;
    }

    private void showFilterDialog() {
        Models.MetaData m = core.metaData;
        if (m == null) {
            Ui.toast(act, "筛选项还未加载");
            return;
        }
        final String[] tmp = {year, genre, region, rating, sort};
        final List<List<String>> gKeys = new ArrayList<>();
        final List<List<TextView>> gChips = new ArrayList<>();
        LinearLayout box = TvUi.vbox(act);
        box.setPadding(TvUi.dp(2), 0, TvUi.dp(2), TvUi.dp(2));
        List<String> labels = new ArrayList<>();
        List<List<Models.Option>> groups = new ArrayList<>();
        labels.add("年度");
        groups.add(withAll(m.years, "全部年度"));
        labels.add("类型");
        groups.add(withAll(m.genres == null ? null : m.genres.get(type), "全部类型"));
        labels.add("地区");
        groups.add(withAll(m.regions, "全部地区"));
        labels.add("评分");
        groups.add(withAll(m.ratings, "不限评分"));
        labels.add("排序");
        List<Models.Option> sorts = new ArrayList<>();
        sorts.add(new Models.Option("", "默认排序"));
        if (!"douban".equals(source) && m.sorts != null && m.sorts.get(type) != null) sorts.addAll(m.sorts.get(type));
        groups.add(sorts);
        for (int g = 0; g < labels.size(); g++) {
            final int gi = g;
            TextView lb = TvUi.label(act, labels.get(g));
            box.addView(lb);
            TvUi.Flow flow = TvUi.flow(act);
            List<String> keys = new ArrayList<>();
            List<TextView> chips = new ArrayList<>();
            for (final Models.Option o : groups.get(g)) {
                final int ci = keys.size();
                keys.add(o.key);
                TextView chip = TvUi.chipSmall(act, o.label, o.key.equals(tmp[g]), v -> {
                    tmp[gi] = o.key;
                    for (int k = 0; k < gChips.get(gi).size(); k++) TvUi.setChip(gChips.get(gi).get(k), k == ci);
                });
                chips.add(chip);
                TvUi.flowAdd(flow, chip, 8, 8);
            }
            gKeys.add(keys);
            gChips.add(chips);
            box.addView(flow, TvUi.matchWrap());
        }
        TextView reset = TvUi.btn(act, "重置筛选", false, v -> {
            for (int i = 0; i < tmp.length; i++) tmp[i] = "";
            for (int gi = 0; gi < gChips.size(); gi++) {
                List<TextView> list = gChips.get(gi);
                for (int k = 0; k < list.size(); k++) {
                    boolean on = gKeys.get(gi).get(k).isEmpty();
                    TvUi.setChip(list.get(k), on);
                }
            }
        });
        LinearLayout rr = TvUi.hbox(act);
        rr.setPadding(0, TvUi.dp(12), 0, 0);
        rr.addView(reset);
        box.addView(rr, TvUi.matchWrap());
        new TvUi.Builder(act, "筛选")
                .content(box)
                .negative("取消", null)
                .positive("应用", () -> {
                    year = tmp[0];
                    genre = tmp[1];
                    region = tmp[2];
                    rating = tmp[3];
                    sort = tmp[4];
                    refreshSeg();
                    resetAndLoad();
                }).show();
    }

    // ---------------- add to auto plan ----------------
    private void addToAutoPlan() {
        if (!core.isAdmin()) {
            Ui.toast(act, "仅管理员可加入自动转存计划");
            return;
        }
        final Models.AutoPlanRule rule = new Models.AutoPlanRule();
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
        core.async(() -> core.meta.addAutoPlanRule(rule), new Core.Cb<JsonObject>() {
            @Override
            public void ok(JsonObject o) {
                boolean replaced = o != null && o.has("replaced") && o.get("replaced").getAsBoolean();
                Ui.toast(act, replaced ? "筛选规则已更新（相同筛选自动替换）" : "已加入自动转存计划：" + rule.name);
                if (core.boot != null && core.boot.autoPlan != null && o != null && o.has("config")) {
                    try {
                        core.boot.autoPlan = core.api.gson.fromJson(o.get("config"), Models.AutoPlanConfig.class);
                    } catch (RuntimeException ignored) {
                    }
                }
            }

            @Override
            public void fail(ApiException e) {
                Ui.toast(act, Ui.errText(e));
            }
        });
    }

    // ---------------- auto plan progress ----------------
    private void startApPoll() {
        stopApPoll();
        if (!core.isAdmin()) return;
        apPoll = new Runnable() {
            @Override
            public void run() {
                if (!shown) return;
                core.async(() -> core.meta.autoPlanProgress(), new Core.Cb<Models.AutoPlanStatus>() {
                    @Override
                    public void ok(Models.AutoPlanStatus st) {
                        if (!shown) return;
                        renderApProgress(st);
                        handler.postDelayed(apPoll, st != null && st.running ? 1500 : 8000);
                    }

                    @Override
                    public void fail(ApiException e) {
                        if (shown) handler.postDelayed(apPoll, 15000);
                    }
                });
            }
        };
        handler.postDelayed(apPoll, 1400);
    }

    private void stopApPoll() {
        if (apPoll != null) handler.removeCallbacks(apPoll);
        apPoll = null;
    }

    private void renderApProgress(Models.AutoPlanStatus st) {
        boolean show = st != null && st.running && st.stage != null && !st.stage.isEmpty();
        if (!show) {
            apBox.removeAllViews();
            apView = null;
            return;
        }
        if (apView == null) {
            apBox.removeAllViews();
            apView = TvUi.tv(act, "", 13, TvUi.accent(), true);
            apView.setBackground(TvUi.round(Ui.alpha(TvUi.accent(), 0.14f), Ui.alpha(TvUi.accent(), 0.45f), 10, 1));
            apView.setPadding(TvUi.dp(12), TvUi.dp(7), TvUi.dp(12), TvUi.dp(7));
            LinearLayout.LayoutParams lp = TvUi.matchWrap();
            lp.topMargin = TvUi.dp(6);
            lp.bottomMargin = TvUi.dp(2);
            apBox.addView(apView, lp);
        }
        StringBuilder sb = new StringBuilder("自动转存进行中 · ").append(st.stage);
        if (st.current != null && !st.current.isEmpty()) sb.append(" · ").append(st.current);
        if (st.total > 0) sb.append(" · ").append(st.processed).append("/").append(st.total);
        if (st.transferred > 0) sb.append(" · 已转存 ").append(st.transferred);
        if (st.failed > 0) sb.append(" · 失败 ").append(st.failed);
        apView.setText(sb.toString());
    }
}
