package app.metastream.tv;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import app.metastream.core.ApiException;
import app.metastream.core.Core;
import app.metastream.core.Fmt;
import app.metastream.core.Models;
import app.metastream.core.R;
import app.metastream.core.Ui;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** TV 影视库：分类/类型/排序/筛选/搜索、分页加载、续播进度、多选删除、STRM 与多版本。 */
public class TvLibraryPane {
    private final Activity act;
    private final TvHost host;
    private final Core core;
    private final LinearLayout root;
    private final LinearLayout catRow, selBox, gridBox, footerBox;
    private final TextView sumText, filterBtn, sortChip;
    private final TextView[] typeChips = new TextView[3];
    private final String[] typeKeys = {"all", "movie", "tv"};
    private final List<String> catKeys = new ArrayList<>();
    private final List<TextView> catChips = new ArrayList<>();
    private final List<View> cards = new ArrayList<>();
    private final ScrollView bodyScroll;

    private String type = "all", cat = "", year = "", genre = "", region = "", rating = "", sort = "added", q = "";
    private int page = 1;
    private final int pageSize = 48;
    private int total = 0, totalPages = 1;
    private final List<Models.LibCard> items = new ArrayList<>();
    private Map<String, Integer> counts = new LinkedHashMap<>();
    private String strmDir = "";
    private boolean loading = false, alive = false, selectMode = false, deletePan = false, metaPending = false;
    private String error = "";
    private int reqId = 0;
    private final Set<String> selected = new HashSet<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable metaTimer;
    private boolean resetScrollOnce = false;
    private int focusCardIndex = -1;
    private TextView selCountTv;
    private TextView selectToggle, refreshChip, organizeChip, mergeChip;

    private static final String[][] LIB_CATS = {
            {"", "全部"}, {"hot", "热门"}, {"new", "最新"}, {"top", "高分"}, {"niche", "冷门佳片"},
            {"chinese", "华语"}, {"western", "欧美"}, {"korean", "韩国"}, {"japanese", "日本"}, {"anime", "动画"},
            {"comedy", "喜剧"}, {"action", "动作"}, {"romance", "爱情"}, {"scifi", "科幻"}, {"mystery", "悬疑"},
            {"crime", "犯罪"}, {"horror", "恐怖"}, {"drama", "剧情"}, {"documentary", "纪录片"}, {"short", "短片"}};
    private static final String[][] LIB_GENRES = {
            {"", "全部类型"}, {"action", "动作"}, {"adventure", "冒险"}, {"animation", "动画"}, {"comedy", "喜剧"},
            {"crime", "犯罪"}, {"documentary", "纪录片"}, {"drama", "剧情"}, {"family", "家庭"}, {"fantasy", "奇幻"},
            {"history", "历史"}, {"horror", "恐怖"}, {"music", "音乐"}, {"mystery", "悬疑"}, {"romance", "爱情"},
            {"scifi", "科幻"}, {"thriller", "惊悚"}, {"war", "战争"}, {"western", "西部"}, {"short", "短片"}};
    private static final String[][] LIB_REGIONS = {{"", "全部地区"}, {"chinese", "华语"}, {"western", "欧美"}, {"korean", "韩国"}, {"japanese", "日本"}, {"other", "其他"}};
    private static final String[][] LIB_RATINGS = {{"", "不限评分"}, {"9", "9 分以上"}, {"8", "8 分以上"}, {"7", "7 分以上"}, {"6", "6 分以上"}};
    private static final String[][] LIB_SORTS = {{"added", "最近添加"}, {"added_asc", "最早添加"}, {"popularity", "热度排序"}, {"rating", "评分排序"}, {"year", "最新上映"}, {"title", "按片名"}, {"size", "按大小"}, {"played", "最近观看"}};

    public TvLibraryPane(Activity act, TvHost host) {
        this.act = act;
        this.host = host;
        this.core = Core.get();
        root = TvUi.vbox(act);
        root.setBackgroundColor(TvUi.BG);
        root.setPadding(TvUi.dp(18), TvUi.dp(8), TvUi.dp(18), 0);

        // row 1: title + type chips + admin actions
        LinearLayout row1 = TvUi.hbox(act);
        row1.addView(TvUi.titleCompact(act, "影视库"));
        row1.addView(TvUi.gap(act, 10));
        for (int i = 0; i < typeKeys.length; i++) {
            final String k = typeKeys[i];
            final int idx = i;
            TextView chip = TvUi.chipSmall(act, i == 0 ? "全部" : (i == 1 ? "电影" : "电视剧"), k.equals(type), v -> {
                if (k.equals(type)) return;
                type = k;
                paintTypes();
                resetAndLoad();
                TvUi.setChip(typeChips[idx], true);
            });
            typeChips[i] = chip;
            LinearLayout.LayoutParams lp = TvUi.wrapWrap();
            lp.rightMargin = TvUi.dp(6);
            row1.addView(chip, lp);
        }
        row1.addView(new View(act), new LinearLayout.LayoutParams(0, 1, 1f));
        if (core.isAdmin()) {
            selectToggle = TvUi.chipSmall(act, "多选管理", false, v -> {
                selectMode = !selectMode;
                if (!selectMode) selected.clear();
                paintTools();
                paintSelBar();
                renderGrid();
            });
            row1.addView(selectToggle, TvUi.wrapWrap());
            row1.addView(TvUi.gap(act, 6));
            refreshChip = TvUi.chipSmall(act, "刷新", false, v -> refreshAll());
            row1.addView(refreshChip);
        }
        root.addView(row1, TvUi.matchWrap());

        // row 2: tools
        LinearLayout row2 = TvUi.hbox(act);
        row2.setPadding(0, TvUi.dp(5), 0, 0);
        sortChip = TvUi.chipSmall(act, "排序：最近添加", false, v -> pickSort());
        row2.addView(sortChip, TvUi.wrapWrap());
        row2.addView(TvUi.gap(act, 6));
        filterBtn = TvUi.chipSmall(act, "筛选", false, v -> showFilterDialog());
        row2.addView(filterBtn, TvUi.wrapWrap());
        row2.addView(TvUi.gap(act, 6));
        row2.addView(TvUi.chipSmall(act, "片库搜索", false, v -> promptSearch()), TvUi.wrapWrap());
        if (core.isAdmin()) {
            row2.addView(TvUi.gap(act, 6));
            organizeChip = TvUi.chipSmall(act, "整理 STRM", false, v -> organizeStrm());
            row2.addView(organizeChip, TvUi.wrapWrap());
            row2.addView(TvUi.gap(act, 6));
            mergeChip = TvUi.chipSmall(act, "合并多版本", false, v -> mergeVersions());
            row2.addView(mergeChip);
        }
        root.addView(row2, TvUi.matchWrap());

        // row 3: categories
        catRow = TvUi.hbox(act);
        catRow.setPadding(0, TvUi.dp(4), 0, TvUi.dp(2));
        for (final String[] c : LIB_CATS) {
            final int idx = catKeys.size();
            catKeys.add(c[0]);
            TextView chip = TvUi.chipSmall(act, c[1], c[0].equals(cat), v -> {
                if (c[0].equals(cat)) return;
                cat = c[0];
                for (int i = 0; i < catKeys.size(); i++) TvUi.setChip(catChips.get(i), catKeys.get(i).equals(cat));
                resetAndLoad();
            });
            catChips.add(chip);
            LinearLayout.LayoutParams lp = TvUi.wrapWrap();
            lp.rightMargin = TvUi.dp(6);
            catRow.addView(chip, lp);
        }
        root.addView(TvUi.hscroll(act, catRow), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        sumText = TvUi.hint(act, "");
        sumText.setTextSize(11.5f);
        sumText.setPadding(TvUi.dp(2), TvUi.dp(2), 0, 0);
        root.addView(sumText, TvUi.matchWrap());

        selBox = TvUi.vbox(act);
        root.addView(selBox, TvUi.matchWrap());

        gridBox = TvUi.vbox(act);
        gridBox.setClipChildren(false);
        footerBox = TvUi.vbox(act);
        footerBox.setGravity(Gravity.CENTER_HORIZONTAL);
        footerBox.setPadding(0, TvUi.dp(4), 0, TvUi.dp(12));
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
        paintTypes();
        paintTools();
    }

    public View view() {
        return root;
    }

    public void requestInitialFocus() {
        typeChips[0].post(() -> {
            if (!typeChips[0].requestFocus() && !cards.isEmpty()) cards.get(0).requestFocus();
        });
    }

    public void onShown() {
        alive = true;
        paintTypes();
        paintTools();
        paintSelBar();
        resetAndLoad();
    }

    public void onHidden() {
        alive = false;
        cancelTimers();
    }

    public void onResume() {
        alive = true;
        resetAndLoad();
    }

    public void onPause() {
        alive = false;
        cancelTimers();
    }

    private void cancelTimers() {
        if (metaTimer != null) handler.removeCallbacks(metaTimer);
        metaTimer = null;
    }

    private void paintTypes() {
        Map<String, Integer> c = counts == null ? new LinkedHashMap<>() : counts;
        for (int i = 0; i < typeKeys.length; i++) {
            String k = typeKeys[i];
            int n = c.getOrDefault(k, 0);
            String label = (i == 0 ? "全部" : i == 1 ? "电影" : "电视剧") + " " + n;
            typeChips[i].setText(label);
            TvUi.setChip(typeChips[i], k.equals(type));
        }
    }

    private int filterCount() {
        int n = 0;
        for (String s : new String[]{year, genre, region, rating}) if (s != null && !s.isEmpty()) n++;
        if (!"added".equals(sort)) n++;
        return n;
    }

    private static String labelOf(String[][] table, String key) {
        for (String[] row : table) if (row[0].equals(key)) return row[1];
        return key;
    }

    private void paintTools() {
        int n = filterCount();
        filterBtn.setText(n > 0 ? "筛选 · " + n : "筛选");
        TvUi.setChip(filterBtn, n > 0);
        sortChip.setText("排序：" + labelOf(LIB_SORTS, sort));
        if (selectToggle != null) TvUi.setChip(selectToggle, selectMode);
    }

    private void paintSelBar() {
        selBox.removeAllViews();
        selCountTv = null;
        if (!selectMode) {
            if (!q.isEmpty()) {
                LinearLayout qr = TvUi.hbox(act);
                qr.setPadding(0, TvUi.dp(2), 0, TvUi.dp(4));
                TextView qTv = TvUi.badge(act, "搜索：" + q, TvUi.accent());
                qr.addView(qTv);
                qr.addView(TvUi.gap(act, 8));
                qr.addView(TvUi.btn(act, "清除关键词", false, v -> {
                    q = "";
                    resetAndLoad();
                }));
                selBox.addView(qr, TvUi.matchWrap());
            }
            return;
        }
        if (!core.isAdmin()) return;
        TvUi.Flow flow = TvUi.flow(act);
        boolean allSel = !items.isEmpty() && selected.containsAll(idsOf(items));
        TextView all = TvUi.btn(act, allSel ? "取消当页全选" : "当页全选", false, v -> {
            if (allSel) for (Models.LibCard it : items) selected.remove(it.id);
            else for (Models.LibCard it : items) selected.add(it.id);
            paintSelBar();
            renderGrid();
        });
        all.setTextSize(13.5f);
        all.setMinHeight(TvUi.dp(36));
        TvUi.flowAdd(flow, all, 8, 8);
        TextView pan = TvUi.switchChip(act, "联动删网盘", deletePan, true, val -> deletePan = val);
        TvUi.flowAdd(flow, pan, 8, 8);
        selCountTv = TvUi.tv(act, "已选 " + selected.size() + " 项", 14, TvUi.TEXT, true);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(TvUi.dp(8), 0, TvUi.dp(12), TvUi.dp(8));
        selCountTv.setLayoutParams(clp);
        flow.addView(selCountTv);
        TextView del = TvUi.btn(act, "删除所选", false, v -> confirmDeleteSelected());
        del.setTextSize(13.5f);
        del.setMinHeight(TvUi.dp(36));
        TvUi.enable(del, !selected.isEmpty());
        TvUi.flowAdd(flow, del, 8, 8);
        TextView exit = TvUi.btn(act, "退出多选", false, v -> {
            selectMode = false;
            selected.clear();
            paintTools();
            paintSelBar();
            renderGrid();
        });
        exit.setTextSize(13.5f);
        exit.setMinHeight(TvUi.dp(36));
        TvUi.flowAdd(flow, exit, 8, 8);
        selBox.addView(flow, TvUi.matchWrap());
        selBox.addView(TvUi.hint(act, "多选模式：点选海报勾选 / 取消；可配合远程「菜单」键管理单个影片。"), TvUi.matchWrap());
    }

    private static List<String> idsOf(List<Models.LibCard> list) {
        List<String> out = new ArrayList<>();
        for (Models.LibCard it : list) out.add(it.id);
        return out;
    }

    private void paintQueryBanner() {
        if (selectMode) return;
        // keyword banner is embedded in selBox when not in select mode
    }

    private void resetAndLoad() {
        page = 1;
        focusCardIndex = -1;
        resetScrollOnce = true;
        load(true);
    }

    private void refreshAll() {
        core.async(() -> core.ensureLibStatus(true), new Core.Cb<Models.LibStatus>() {
            @Override
            public void ok(Models.LibStatus s) {
                if (alive) resetAndLoad();
            }

            @Override
            public void fail(ApiException e) {
                if (alive) resetAndLoad();
            }
        });
    }

    private void load(boolean reset) {
        if (loading && !reset) return;
        if (!alive && !reset) return;
        loading = true;
        error = "";
        final int rid = ++reqId;
        final int reqPage = reset ? 1 : page + 1;
        final int prevCount = items.size();
        Map<String, String> qm = new LinkedHashMap<>();
        qm.put("type", type);
        qm.put("sort", sort);
        qm.put("q", q);
        qm.put("page", String.valueOf(reqPage));
        qm.put("pageSize", String.valueOf(pageSize));
        if (!cat.isEmpty()) qm.put("cat", cat);
        if (!year.isEmpty()) qm.put("year", year);
        if (!genre.isEmpty()) qm.put("genre", genre);
        if (!region.isEmpty()) qm.put("region", region);
        if (!rating.isEmpty()) qm.put("rating", rating);
        renderGrid();
        core.async(() -> core.meta.library(qm), new Core.Cb<Models.LibraryResponse>() {
            @Override
            public void ok(Models.LibraryResponse resp) {
                if (!alive || rid != reqId) return;
                loading = false;
                if (reset) items.clear();
                if (resp.items != null) items.addAll(resp.items);
                total = resp.total;
                page = resp.page > 1 ? resp.page : reqPage;
                totalPages = Math.max(1, resp.totalPages);
                if (resp.counts != null) counts = resp.counts;
                strmDir = resp.strmDir != null ? resp.strmDir : "";
                error = "";
                paintTypes();
                if (!selectMode) paintSelBar();
                else paintSelBar();
                if (!reset && prevCount < items.size()) focusCardIndex = prevCount;
                if (resp.metaPending && core.isAdmin()) {
                    metaPending = true;
                    scheduleMetaRefresh(rid);
                } else {
                    metaPending = false;
                }
                renderGrid();
            }

            @Override
            public void fail(ApiException e) {
                if (!alive || rid != reqId) return;
                loading = false;
                error = Ui.errText(e);
                if (reset) {
                    items.clear();
                    cards.clear();
                }
                renderGrid();
            }
        });
    }

    private void scheduleMetaRefresh(int rid) {
        cancelTimers();
        metaTimer = () -> {
            if (!alive || rid != reqId) return;
            load(true);
        };
        handler.postDelayed(metaTimer, 3200);
    }

    private void renderGrid() {
        int focusIdx = -1;
        for (int i = 0; i < cards.size(); i++) if (cards.get(i).hasFocus()) focusIdx = i;
        if (focusCardIndex >= 0) {
            focusIdx = focusCardIndex;
            focusCardIndex = -1;
        }
        gridBox.removeAllViews();
        cards.clear();
        // status line
        StringBuilder sb = new StringBuilder();
        if (counts != null && counts.getOrDefault("all", 0) > 0) sb.append("共 ").append(counts.get("all")).append(" 部");
        if (!strmDir.isEmpty()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("STRM ").append(strmDir);
        }
        if (metaPending) sb.append(" · 正在补全元数据…");
        if (!q.isEmpty()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("关键词「").append(q).append("」");
        }
        sumText.setText(sb.toString());

        if (loading && items.isEmpty()) {
            LinearLayout l = TvUi.hbox(act);
            l.setGravity(Gravity.CENTER);
            l.setPadding(0, TvUi.dp(60), 0, 0);
            l.addView(new ProgressBar(act));
            TextView t = TvUi.hint(act, "正在加载影视库…");
            t.setPadding(TvUi.dp(12), 0, 0, 0);
            l.addView(t);
            gridBox.addView(l, TvUi.matchWrap());
            return;
        }
        if (items.isEmpty()) {
            LinearLayout box = TvUi.vbox(act);
            box.setGravity(Gravity.CENTER_HORIZONTAL);
            box.setPadding(0, TvUi.dp(50), 0, 0);
            if (!error.isEmpty()) {
                box.addView(TvUi.heading(act, "加载影视库失败"));
                TextView m = TvUi.hint(act, error);
                m.setGravity(Gravity.CENTER);
                m.setPadding(0, TvUi.dp(6), 0, TvUi.dp(12));
                box.addView(m);
                box.addView(TvUi.btn(act, "重试", true, v -> load(true)));
            } else {
                boolean hasAny = counts != null && counts.getOrDefault("all", 0) > 0;
                box.addView(TvUi.heading(act, hasAny ? "当前筛选没有匹配的文件" : "影视库还是空的"));
                TextView h = TvUi.hint(act, hasAny ? "换个分类或调整筛选条件试试。" : "在「发现」页选择电影或电视剧，查找 115 资源并转存后，文件与 .strm 就会出现在这里。");
                h.setGravity(Gravity.CENTER);
                h.setPadding(0, TvUi.dp(6), 0, TvUi.dp(12));
                box.addView(h);
                if (hasAny) {
                    box.addView(TvUi.btn(act, "清除筛选", false, v -> resetFilters()));
                } else if (core.isAdmin()) {
                    box.addView(TvUi.btn(act, "去发现页", true, v -> {
                        // switch handled by host via settings? direct tab switch lives in activity
                        if (act instanceof TvMainActivity) ((TvMainActivity) act).switchTab(0);
                    }));
                }
            }
            gridBox.addView(box, TvUi.matchWrap());
            return;
        }
        final int cols = TvUi.gridCols(94, TvUi.paneReservedDp(), 7);
        final int posterH = TvUi.posterH(cols, TvUi.paneReservedDp());
        final List<Models.LibCard> snapshot = new ArrayList<>(items);
        TvUi.addGrid(gridBox, snapshot, cols, (it, index) -> {
            View v = buildCard(it, index, posterH);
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
            final int prevCount = items.size();
            TextView more = TvUi.btn(act, "加载更多（第 " + (page + 1) + " / " + totalPages + " 页）", false, v -> {
                focusCardIndex = prevCount;
                load(false);
            });
            footerBox.addView(more);
        } else {
            footerBox.addView(TvUi.hint(act, "共 " + total + " 条 · 已加载全部"));
        }
        if (resetScrollOnce) {
            resetScrollOnce = false;
            bodyScroll.post(() -> bodyScroll.scrollTo(0, 0));
        }
        if (focusIdx >= 0 && focusIdx < cards.size()) {
            final View target = cards.get(focusIdx);
            target.post(target::requestFocus);
        }
    }

    private View buildCard(Models.LibCard it, int index, int posterH) {
        FrameLayout card = new FrameLayout(act);
        card.setBackground(TvUi.round(TvUi.PANEL, 0, 12, 0));
        card.setClipToOutline(true);
        card.setFocusable(true);
        card.setClickable(true);
        LinearLayout inner = TvUi.vbox(act);
        FrameLayout pw = new FrameLayout(act);
        ImageView iv = new ImageView(act);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundResource(R.drawable.bg_poster_placeholder);
        pw.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, posterH));
        Ui.loadImage(iv, it.poster != null && !it.poster.isEmpty() ? it.poster : it.backdrop);
        boolean isSeries = "tv".equals(it.mediaType) && it.episodeCount > 1;
        int pct = isSeries ? it.seriesPct : (it.duration > 0 && it.playPos > 0 ? (int) Math.min(100, Math.round(it.playPos / it.duration * 100)) : 0);

        // top-left: type + episode badge
        LinearLayout tags = TvUi.hbox(act);
        TextView bType = smallBadge(act, "tv".equals(it.mediaType) ? "剧集" : "电影", 0xCC000000, 0xFFFFFFFF);
        tags.addView(bType);
        if (isSeries) {
            tags.addView(smallBadge(act, "共 " + it.episodeCount + " 集", 0xDD0F7B5F, 0xFFFFFFFF));
        } else if (it.season > 0 || it.episode > 0) {
            tags.addView(smallBadge(act, String.format(Locale.US, "S%02dE%02d", it.season, it.episode), 0xDD0F7B5F, 0xFFFFFFFF));
        }
        if (it.versionCount > 1) tags.addView(smallBadge(act, it.versionCount + " 个版本", 0xDD3B5BDB, 0xFFFFFFFF));
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        tlp.setMargins(TvUi.dp(5), TvUi.dp(5), 0, 0);
        pw.addView(tags, tlp);

        // top-right: selection check
        boolean sel = selectMode && core.isAdmin() && selected.contains(it.id);
        if (selectMode && core.isAdmin()) {
            TextView check = TvUi.tv(act, sel ? "✓" : "", 14, 0xFFFFFFFF, true);
            check.setGravity(Gravity.CENTER);
            check.setBackground(TvUi.round(sel ? TvUi.accent() : 0x66000000, sel ? TvUi.accent() : 0xFFFFFFFF, 10, 1.5f));
            FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(TvUi.dp(28), TvUi.dp(28), Gravity.TOP | Gravity.END);
            clp.setMargins(0, TvUi.dp(5), TvUi.dp(5), 0);
            pw.addView(check, clp);
        }

        // bottom-left: rating + genre
        LinearLayout bot = TvUi.hbox(act);
        if (it.vote > 0) bot.addView(smallBadge(act, String.format(Locale.US, "★ %.1f", it.vote), 0xCC000000, 0xFFFFFFFF));
        if (it.genres != null && !it.genres.isEmpty()) bot.addView(smallBadge(act, Fmt.genreLabel(it.genres.get(0)), 0xAA000000, 0xFFFFFFFF));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
        blp.setMargins(TvUi.dp(5), 0, 0, TvUi.dp(7));
        pw.addView(bot, blp);

        // bottom progress bar
        if (pct > 0) {
            ProgressBar pb = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
            pb.setMax(100);
            pb.setProgress(pct);
            pb.setProgressTintList(android.content.res.ColorStateList.valueOf(TvUi.accent()));
            pb.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x66000000));
            FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, TvUi.dp(4), Gravity.BOTTOM);
            pw.addView(pb, plp);
        }
        inner.addView(pw, TvUi.matchWrap());
        LinearLayout meta = TvUi.vbox(act);
        meta.setPadding(TvUi.dp(7), TvUi.dp(4), TvUi.dp(7), TvUi.dp(5));
        TextView title = TvUi.tv(act, it.title != null && !it.title.isEmpty() ? it.title : it.fileName, 12.5f, TvUi.TEXT, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        meta.addView(title);
        List<String> parts = new ArrayList<>();
        if (it.year > 0) parts.add(String.valueOf(it.year));
        if (it.size > 0) parts.add(Fmt.fmtSize(it.size));
        if (isSeries) parts.add("共 " + it.episodeCount + " 集");
        boolean hasStrm = it.strmPath != null && !it.strmPath.isEmpty();
        parts.add(hasStrm ? "STRM 已生成" : "未生成 STRM");
        if (pct > 0) parts.add(isSeries ? "已看 " + it.watchedCount + "/" + it.episodeCount + " 集" : "已看 " + pct + "%");
        TextView sub = TvUi.hint(act, Fmt.joinNonEmpty(" · ", parts));
        sub.setTextSize(11f);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        meta.addView(sub);
        inner.addView(meta, TvUi.matchWrap());
        card.addView(inner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View border = new View(act);
        border.setBackground(TvUi.round(0x00000000, TvUi.accent(), 12, 2.5f));
        border.setVisibility(View.INVISIBLE);
        card.addView(border, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        card.setOnFocusChangeListener((v, has) -> {
            border.setVisibility(has ? View.VISIBLE : View.INVISIBLE);
            TvUi.focusGlow(v, has);
        });
        card.setOnClickListener(v -> {
            if (selectMode && core.isAdmin()) {
                if (selected.contains(it.id)) selected.remove(it.id);
                else selected.add(it.id);
                if (selCountTv != null) selCountTv.setText("已选 " + selected.size() + " 项");
                renderGridForSelection(index);
            } else if (core.canPlay()) {
                host.play(it.id);
            } else {
                Ui.toast(act, "当前账号仅可浏览，不能播放");
            }
        });
        card.setOnLongClickListener(v -> {
            openOps(it);
            return true;
        });
        card.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_MENU && event.getAction() == KeyEvent.ACTION_UP) {
                openOps(it);
                return true;
            }
            return false;
        });
        return card;
    }

    /** Rebuilds the grid after a selection toggle while keeping focus on the toggled card. */
    private void renderGridForSelection(int index) {
        focusCardIndex = index;
        paintSelBar();
        renderGrid();
    }

    private static TextView smallBadge(Context ctx, String text, int bg, int fg) {
        TextView t = TvUi.tv(ctx, text, 10f, fg, true);
        t.setSingleLine(true);
        t.setBackground(TvUi.round(bg, 0, 5, 0));
        t.setPadding(TvUi.dp(4), TvUi.dp(1), TvUi.dp(4), TvUi.dp(1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = TvUi.dp(4);
        t.setLayoutParams(lp);
        return t;
    }

    // ---------------- tools ----------------
    private void pickSort() {
        int sel = 0;
        for (int i = 0; i < LIB_SORTS.length; i++) if (LIB_SORTS[i][0].equals(sort)) sel = i;
        String[] labels = new String[LIB_SORTS.length];
        for (int i = 0; i < LIB_SORTS.length; i++) labels[i] = LIB_SORTS[i][1];
        TvUi.choose(act, "排序方式", labels, sel, idx -> {
            String k = LIB_SORTS[idx][0];
            if (k.equals(sort)) return;
            sort = k;
            paintTools();
            resetAndLoad();
        });
    }

    private void promptSearch() {
        TvUi.prompt(act, "片库搜索", "输入片名或文件名关键词（留空清除）", q, false, val -> {
            q = val == null ? "" : val.trim();
            resetAndLoad();
        });
    }

    private void resetFilters() {
        year = genre = region = rating = "";
        cat = "";
        sort = "added";
        q = "";
        for (int i = 0; i < catKeys.size(); i++) TvUi.setChip(catChips.get(i), catKeys.get(i).equals(cat));
        paintTools();
        resetAndLoad();
    }

    private void showFilterDialog() {
        final String[] tmp = {year, genre, region, rating};
        final String[][][] tables = {buildYears(), LIB_GENRES, LIB_REGIONS, LIB_RATINGS};
        final String[] labels = {"年度", "类型", "地区", "评分"};
        final List<List<TextView>> gChips = new ArrayList<>();
        LinearLayout box = TvUi.vbox(act);
        for (int g = 0; g < labels.length; g++) {
            final int gi = g;
            box.addView(TvUi.label(act, labels[g]));
            TvUi.Flow flow = TvUi.flow(act);
            List<TextView> chips = new ArrayList<>();
            for (final String[] o : tables[g]) {
                final int ci = chips.size();
                TextView chip = TvUi.chipSmall(act, o[1], o[0].equals(tmp[g]), v -> {
                    tmp[gi] = o[0];
                    for (int k = 0; k < gChips.get(gi).size(); k++) TvUi.setChip(gChips.get(gi).get(k), k == ci);
                });
                chips.add(chip);
                TvUi.flowAdd(flow, chip, 8, 8);
            }
            gChips.add(chips);
            box.addView(flow, TvUi.matchWrap());
        }
        TextView reset = TvUi.btn(act, "重置筛选", false, v -> {
            for (int i = 0; i < tmp.length; i++) tmp[i] = "";
            for (int gi = 0; gi < gChips.size(); gi++) {
                List<TextView> list = gChips.get(gi);
                for (int k = 0; k < list.size(); k++) TvUi.setChip(list.get(k), tables[gi][k][0].isEmpty());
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
                    paintTools();
                    resetAndLoad();
                }).show();
    }

    private static String[][] buildYears() {
        List<String[]> list = new ArrayList<>();
        list.add(new String[]{"", "全部年度"});
        int cur = Calendar.getInstance().get(Calendar.YEAR);
        for (int y = cur; y >= cur - 10; y--) list.add(new String[]{String.valueOf(y), y + " 年"});
        list.add(new String[]{"older", (cur - 11) + " 年以前"});
        return list.toArray(new String[0][]);
    }

    private void organizeStrm() {
        Ui.toast(act, "正在整理现有 STRM…");
        core.async(() -> core.meta.organizeStrm(), new Core.Cb<Models.OrganizeResult>() {
            @Override
            public void ok(Models.OrganizeResult r) {
                if (!alive) return;
                int updated = r == null ? 0 : r.updated;
                String root = r == null || r.root == null ? "" : r.root;
                Ui.toast(act, "已整理 " + updated + " 个 STRM 文件" + (root.isEmpty() ? "" : " · 根目录 " + root));
                resetAndLoad();
            }

            @Override
            public void fail(ApiException e) {
                Ui.toast(act, "整理失败：" + Ui.errText(e));
            }
        });
    }

    private void mergeVersions() {
        Ui.toast(act, "正在合并多版本…");
        core.async(() -> core.meta.mergeVersions(), new Core.Cb<JsonObject>() {
            @Override
            public void ok(JsonObject o) {
                if (!alive) return;
                String m = o != null && o.has("message") ? o.get("message").getAsString() : "多版本合并完成";
                Ui.toast(act, m);
                resetAndLoad();
            }

            @Override
            public void fail(ApiException e) {
                Ui.toast(act, "合并失败：" + Ui.errText(e));
            }
        });
    }

    private void openOps(Models.LibCard it) {
        boolean admin = core.isAdmin();
        boolean canPlay = core.canPlay();
        boolean isSeries = "tv".equals(it.mediaType) && it.episodeCount > 1;
        List<String> list = new ArrayList<>();
        if (canPlay) list.add("继续播放");
        if (admin) {
            list.add("生成 / 更新 STRM");
            list.add("复制 STRM 路径");
            list.add("从影视库移除");
        }
        if (list.isEmpty()) {
            list.add("当前账号仅可浏览，无法播放或管理");
        }
        String title = (it.title == null || it.title.isEmpty() ? it.fileName : it.title) + (it.year > 0 ? "（" + it.year + "）" : "");
        TvUi.choose(act, title, list.toArray(new String[0]), 0, idx -> {
            String op = list.get(idx);
            if ("继续播放".equals(op)) {
                if (canPlay) host.play(it.id);
            } else if (op.startsWith("生成")) {
                makeStrm(it);
            } else if (op.startsWith("复制")) {
                if (it.strmPath != null && !it.strmPath.isEmpty()) copy(it.strmPath, "STRM 路径已复制");
                else Ui.toast(act, "尚未生成 STRM");
            } else if (op.startsWith("从影视库")) {
                String msg = "确定从影视库移除「" + (it.title == null || it.title.isEmpty() ? it.fileName : it.title) + "」？"
                        + (isSeries ? "（会移除该剧集全部剧集，共 " + it.episodeCount + " 集）" : "")
                        + (deletePan ? " 联动删除网盘：开启。" : " 仅移除本地记录，不影响 115 网盘。");
                TvUi.confirm(act, "移除确认", msg, "移除", () -> {
                    List<String> ids = new ArrayList<>();
                    if (isSeries && it.episodeIds != null && !it.episodeIds.isEmpty()) ids.addAll(it.episodeIds);
                    else ids.add(it.id);
                    core.async(() -> core.meta.deleteLibraryBatch(ids, deletePan), new Core.Cb<JsonObject>() {
                        @Override
                        public void ok(JsonObject o) {
                            Ui.toast(act, "已移除");
                            resetAndLoad();
                        }

                        @Override
                        public void fail(ApiException e) {
                            Ui.toast(act, Ui.errText(e));
                        }
                    });
                });
            }
        });
    }

    private void makeStrm(Models.LibCard it) {
        core.async(() -> core.meta.makeStrm(it.id), new Core.Cb<JsonObject>() {
            @Override
            public void ok(JsonObject o) {
                String m = o != null && o.has("message") ? o.get("message").getAsString() : "STRM 已更新";
                Ui.toast(act, m);
                resetAndLoad();
            }

            @Override
            public void fail(ApiException e) {
                Ui.toast(act, Ui.errText(e));
            }
        });
    }

    private void copy(String text, String msg) {
        try {
            ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("MetaStream", text));
            Ui.toast(act, msg);
        } catch (RuntimeException e) {
            Ui.toast(act, "复制失败");
        }
    }

    private void confirmDeleteSelected() {
        if (selected.isEmpty()) return;
        String msg = "确定从影视库移除所选的 " + selected.size() + " 项？"
                + (deletePan ? "（联动删除网盘：开启，会同时将 115 网盘中的视频及影片文件夹移入回收站）" : "（仅移除本地记录与 STRM 文件，不影响 115 网盘）");
        TvUi.confirm(act, "删除所选", msg, "删除", () -> {
            final List<String> ids = new ArrayList<>(selected);
            core.async(() -> core.meta.deleteLibraryBatch(ids, deletePan), new Core.Cb<JsonObject>() {
                @Override
                public void ok(JsonObject o) {
                    String m = o != null && o.has("message") ? o.get("message").getAsString() : "已删除";
                    Ui.toast(act, m);
                    selected.clear();
                    load(true);
                }

                @Override
                public void fail(ApiException e) {
                    Ui.toast(act, Ui.errText(e));
                }
            });
        });
    }
}
