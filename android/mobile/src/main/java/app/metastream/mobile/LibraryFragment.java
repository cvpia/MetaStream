package app.metastream.mobile;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 影视库：分类、搜索、筛选、分页、续播进度、多选删除、补生成 STRM、多版本。 */
public class LibraryFragment extends Fragment {
    private Core core;
    private String type = "all", cat = "", year = "", genre = "", region = "", rating = "", sort = "added", q = "";
    private int page = 1, pageSize = 24, total = 0, totalPages = 1;
    private final List<Models.LibCard> items = new ArrayList<>();
    private Map<String, Integer> counts = new LinkedHashMap<>();
    private String strmDir = "";
    private boolean loading = false, alive = false, selectMode = false, deletePan = false, metaPending = false;
    private String error = "";
    private int reqId = 0;
    private final Set<String> selected = new HashSet<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable searchDebounce, metaTimer;

    private LinearLayout rootBox, catRow, selBar, footer;
    private EditText search;
    private TextView sumText, filterBtn;
    private RecyclerView grid;
    private Adapter adapter;
    private final Map<String, TextView> typeChips = new LinkedHashMap<>();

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

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        core = Core.get();
        Context ctx = requireContext();
        rootBox = Widgets.vbox(ctx);
        rootBox.setBackgroundColor(Widgets.bg());
        int pad = Widgets.dp(14);
        rootBox.setPadding(pad, Widgets.dp(4), pad, 0);
        // type segmented
        LinearLayout seg = Widgets.hbox(ctx);
        for (String[] t : new String[][]{{"all", "全部"}, {"movie", "电影"}, {"tv", "电视剧"}}) {
            TextView c = Widgets.chip(ctx, t[1], t[0].equals(type), v -> {
                type = t[0];
                paintTypes();
                resetAndLoad();
            });
            typeChips.put(t[0], c);
            seg.addView(c);
        }
        rootBox.addView(seg);
        // search
        search = Widgets.input(ctx, "搜索片名或文件名", q);
        search.setSingleLine(true);
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                String v = s.toString().trim();
                if (v.equals(q)) return;
                if (searchDebounce != null) handler.removeCallbacks(searchDebounce);
                searchDebounce = () -> {
                    q = v;
                    resetAndLoad();
                };
                handler.postDelayed(searchDebounce, 380);
            }
        });
        LinearLayout.LayoutParams slp = Widgets.matchWrap();
        slp.topMargin = Widgets.dp(4);
        rootBox.addView(search, slp);
        // tools
        LinearLayout tools = Widgets.hbox(ctx);
        filterBtn = Widgets.chip(ctx, "筛选", false, v -> openFilter());
        tools.addView(filterBtn);
        if (core.isAdmin()) {
            tools.addView(Widgets.chip(ctx, "多选", false, v -> {
                selectMode = !selectMode;
                if (!selectMode) selected.clear();
                paintTools();
                adapter.notifyDataSetChanged();
                paintSelBar();
            }));
        }
        tools.addView(Widgets.chip(ctx, "刷新", false, v -> refreshAll()));
        sumText = Widgets.hint(ctx, "");
        sumText.setPadding(Widgets.dp(6), 0, 0, 0);
        tools.addView(sumText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rootBox.addView(tools);
        catRow = Widgets.hbox(ctx);
        rootBox.addView(Widgets.hscroll(ctx, catRow));
        grid = new RecyclerView(ctx);
        grid.setLayoutManager(new GridLayoutManager(ctx, 3));
        grid.setClipToPadding(false);
        adapter = new Adapter();
        grid.setAdapter(adapter);
        rootBox.addView(grid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        selBar = Widgets.vbox(ctx);
        rootBox.addView(selBar);
        footer = Widgets.vbox(ctx);
        rootBox.addView(footer);
        paintTypes();
        paintCats();
        paintTools();
        return rootBox;
    }

    private void paintTypes() {
        Map<String, Integer> c = counts == null ? new LinkedHashMap<>() : counts;
        for (Map.Entry<String, TextView> e : typeChips.entrySet()) {
            String k = e.getKey();
            int n = c.getOrDefault(k, 0);
            setChipOn(e.getValue(), k.equals(type));
            e.getValue().setText((k.equals("all") ? "全部" : k.equals("movie") ? "电影" : "电视剧") + " " + n);
        }
    }

    private void setChipOn(TextView t, boolean on) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setCornerRadius(Widgets.dp(18));
        d.setColor(on ? Widgets.accent() : Widgets.panel2());
        if (!on) d.setStroke(Widgets.dp(1), Widgets.border());
        t.setBackground(d);
        t.setTextColor(on ? (Widgets.isDarkColor(Widgets.accent()) ? 0xFFFFFFFF : 0xFF06110E) : Widgets.text());
    }

    private void paintCats() {
        Context ctx = getContext();
        if (ctx == null) return;
        catRow.removeAllViews();
        for (String[] c : LIB_CATS) {
            catRow.addView(Widgets.chip(ctx, c[1], c[0].equals(cat), v -> {
                if (c[0].equals(cat)) return;
                cat = c[0];
                paintCats();
                resetAndLoad();
            }));
        }
    }

    private void paintTools() {
        int n = filterCount();
        filterBtn.setText(n > 0 ? "筛选 · " + n : "筛选");
        setChipOn(filterBtn, n > 0);
    }

    private int filterCount() {
        int n = 0;
        for (String s : new String[]{year, genre, region, rating}) if (s != null && !s.isEmpty()) n++;
        if (!"added".equals(sort)) n++;
        return n;
    }

    @Override
    public void onResume() {
        super.onResume();
        alive = true;
        resetAndLoad();
    }

    @Override
    public void onPause() {
        super.onPause();
        alive = false;
        if (searchDebounce != null) handler.removeCallbacks(searchDebounce);
        if (metaTimer != null) handler.removeCallbacks(metaTimer);
    }

    private void resetAndLoad() {
        page = 1;
        items.clear();
        selected.clear();
        load(true);
    }

    private void refreshAll() {
        core.async(() -> core.ensureLibStatus(true), new Core.Cb<Models.LibStatus>() {
            @Override
            public void ok(Models.LibStatus s) {
                resetAndLoad();
            }

            @Override
            public void fail(ApiException e) {
                resetAndLoad();
            }
        });
    }

    private void load(boolean reset) {
        if (!alive && reset) return;
        if (loading && !reset) return;
        loading = true;
        error = "";
        final int rid = ++reqId;
        final int reqPage = reset ? 1 : page;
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
        render();
        core.async(() -> core.meta.library(qm), new Core.Cb<Models.LibraryResponse>() {
            @Override
            public void ok(Models.LibraryResponse resp) {
                if (!alive || rid != reqId) return;
                loading = false;
                items.clear();
                if (resp.items != null) items.addAll(resp.items);
                total = resp.total;
                page = resp.page > 0 ? resp.page : reqPage;
                totalPages = Math.max(1, resp.totalPages);
                counts = resp.counts != null ? resp.counts : counts;
                strmDir = resp.strmDir != null ? resp.strmDir : "";
                error = "";
                paintTypes();
                render();
                // keep selection only for visible ids
                if (resp.metaPending && core.isAdmin()) {
                    metaPending = true;
                    scheduleMetaRefresh(rid);
                } else {
                    metaPending = false;
                }
            }

            @Override
            public void fail(ApiException e) {
                if (!alive || rid != reqId) return;
                loading = false;
                error = Ui.errText(e);
                render();
            }
        });
    }

    private void scheduleMetaRefresh(int rid) {
        if (metaTimer != null) handler.removeCallbacks(metaTimer);
        metaTimer = () -> {
            if (!alive || rid != reqId) return;
            load(true);
        };
        handler.postDelayed(metaTimer, 3200);
    }

    private void render() {
        Context ctx = getContext();
        if (ctx == null) return;
        adapter.notifyDataSetChanged();
        sumText.setText((counts != null && counts.getOrDefault("all", 0) > 0 ? "共 " + counts.get("all") + " 部" : "") + (strmDir.isEmpty() ? "" : " · STRM " + strmDir));
        footer.removeAllViews();
        if (loading && items.isEmpty()) {
            footer.addView(Widgets.loading(ctx));
            return;
        }
        if (!error.isEmpty() && items.isEmpty()) {
            LinearLayout box = Widgets.vbox(ctx);
            box.setGravity(Gravity.CENTER_HORIZONTAL);
            box.setPadding(0, Widgets.dp(30), 0, Widgets.dp(10));
            box.addView(Widgets.tv(ctx, "加载影视库失败", 15, Widgets.text(), true));
            box.addView(Widgets.hint(ctx, error));
            box.addView(Widgets.spacer(ctx, 10));
            box.addView(Widgets.btn(ctx, "重试", true, v -> load(true)));
            footer.addView(box);
            return;
        }
        if (items.isEmpty()) {
            LinearLayout box = Widgets.vbox(ctx);
            box.setGravity(Gravity.CENTER_HORIZONTAL);
            box.setPadding(Widgets.dp(10), Widgets.dp(36), Widgets.dp(10), Widgets.dp(10));
            boolean hasAny = counts != null && counts.getOrDefault("all", 0) > 0;
            box.addView(Widgets.tv(ctx, hasAny ? "当前筛选没有匹配的文件" : "影视库还是空的", 15, Widgets.text(), true));
            TextView h = Widgets.hint(ctx, hasAny ? "换个分类或调整筛选条件试试。" : "在「发现」页选择电影或电视剧，查找 115 资源并转存后，文件与 .strm 就会出现在这里。");
            h.setGravity(Gravity.CENTER);
            h.setPadding(0, Widgets.dp(6), 0, Widgets.dp(10));
            box.addView(h);
            if (hasAny) box.addView(Widgets.btn(ctx, "清除筛选", false, v -> resetFilters()));
            else box.addView(Widgets.btn(ctx, "去发现页", true, v -> {
                if (getActivity() instanceof MainActivity) ((MainActivity) getActivity()).switchTab(0);
            }));
            footer.addView(box);
        } else {
            LinearLayout pager = Widgets.hbox(ctx);
            pager.setPadding(0, Widgets.dp(8), 0, Widgets.dp(12));
            com.google.android.material.button.MaterialButton prev = Widgets.btn(ctx, "上一页", false, v -> {
                if (page > 1) {
                    page--;
                    load(false);
                }
            });
            prev.setEnabled(page > 1);
            com.google.android.material.button.MaterialButton next = Widgets.btn(ctx, "下一页", false, v -> {
                if (page < totalPages) {
                    page++;
                    load(false);
                }
            });
            next.setEnabled(page < totalPages);
            TextView info = Widgets.hint(ctx, "共 " + total + " 条 · 第 " + page + " / " + totalPages + " 页" + (metaPending ? " · 正在补全元数据…" : ""));
            info.setGravity(Gravity.CENTER);
            pager.addView(prev);
            pager.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            pager.addView(next);
            footer.addView(pager);
        }
        paintSelBar();
    }

    private void resetFilters() {
        cat = year = genre = region = rating = q = "";
        sort = "added";
        search.setText("");
        paintCats();
        paintTools();
        resetAndLoad();
    }

    // ---------------- filter dialog ----------------
    private void openFilter() {
        Context ctx = requireContext();
        final String[] tmp = {year, genre, region, rating, sort};
        String[][] fields = {LIB_GENRES[0], LIB_REGIONS[0], LIB_RATINGS[0], LIB_SORTS[0]};
        String[] labels = {"类型", "地区", "评分", "排序"};
        String[][] values = {LIB_GENRES[1], LIB_REGIONS[1], LIB_RATINGS[1], LIB_SORTS[1]};
        List<List<String[]>> options = new ArrayList<>();
        options.add(flatten(LIB_GENRES));
        options.add(flatten(LIB_REGIONS));
        options.add(flatten(LIB_RATINGS));
        options.add(flatten(LIB_SORTS));
        List<String[]> years = new ArrayList<>();
        years.add(new String[]{"", "全部年度"});
        int cur = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR);
        for (int y = cur; y >= cur - 10; y--) years.add(new String[]{String.valueOf(y), y + " 年"});
        years.add(new String[]{"older", (cur - 11) + " 年以前"});
        options.add(0, years);
        String[] fLabels = {"年度", "类型", "地区", "评分", "排序"};
        LinearLayout box = Widgets.vbox(ctx);
        int pad = Widgets.dp(18);
        box.setPadding(pad, Widgets.dp(6), pad, pad);
        Runnable[] paint = new Runnable[1];
        paint[0] = () -> {
            box.removeAllViews();
            for (int i = 0; i < options.size(); i++) {
                final int idx = i;
                TextView l = Widgets.label(ctx, fLabels[i]);
                l.setPadding(0, Widgets.dp(8), 0, Widgets.dp(2));
                box.addView(l);
                LinearLayout wrap = Widgets.vbox(ctx);
                LinearLayout line = Widgets.hbox(ctx);
                for (String[] o : options.get(i)) {
                    line.addView(Widgets.chip(ctx, o[1], o[0].equals(tmp[idx]), v -> {
                        tmp[idx] = o[0];
                        paint[0].run();
                    }));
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
        ScrollView sv = new ScrollView(ctx);
        sv.addView(box);
        AlertDialog dlg = new AlertDialog.Builder(ctx).setTitle("筛选").setView(sv)
                .setNegativeButton("重置", null).setNeutralButton("取消", null).setPositiveButton("应用", null).create();
        dlg.show();
        dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
            for (int i = 0; i < tmp.length; i++) tmp[i] = i == 4 ? "added" : "";
            paint[0].run();
        });
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            year = tmp[0];
            genre = tmp[1];
            region = tmp[2];
            rating = tmp[3];
            sort = tmp[4].isEmpty() ? "added" : tmp[4];
            dlg.dismiss();
            paintTools();
            resetAndLoad();
        });
    }

    private static List<String[]> flatten(String[][] src) {
        List<String[]> out = new ArrayList<>();
        for (String[] s : src) out.add(new String[]{s[0], s[1]});
        return out;
    }

    // ---------------- selection bar ----------------
    private void paintSelBar() {
        Context ctx = getContext();
        if (ctx == null) return;
        selBar.removeAllViews();
        if (!selectMode || !core.isAdmin()) return;
        LinearLayout bar = Widgets.hbox(ctx);
        bar.setBackground(Widgets.cardBg(ctx, 12));
        bar.setPadding(Widgets.dp(8), Widgets.dp(6), Widgets.dp(8), Widgets.dp(6));
        boolean allSel = !items.isEmpty() && items.stream().allMatch(it -> selected.contains(it.id));
        com.google.android.material.button.MaterialButton all = Widgets.btn(ctx, allSel ? "取消当页全选" : "当页全选", false, v -> {
            if (allSel) for (Models.LibCard it : items) selected.remove(it.id);
            else for (Models.LibCard it : items) selected.add(it.id);
            adapter.notifyDataSetChanged();
            paintSelBar();
        });
        bar.addView(all);
        TextView pan = Widgets.chip(ctx, deletePan ? "联动删网盘：开" : "联动删网盘：关", deletePan, v -> {
            deletePan = !deletePan;
            paintSelBar();
        });
        bar.addView(pan);
        TextView cnt = Widgets.hint(ctx, "已选 " + selected.size() + " 项");
        cnt.setPadding(Widgets.dp(6), 0, Widgets.dp(6), 0);
        bar.addView(cnt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        com.google.android.material.button.MaterialButton del = Widgets.dangerBtn(ctx, "删除所选", v -> confirmDeleteSelected());
        del.setEnabled(!selected.isEmpty());
        bar.addView(del);
        selBar.addView(bar, Widgets.matchWrap());
        Widgets.marginBottom(bar, 6);
    }

    private void confirmDeleteSelected() {
        if (selected.isEmpty()) return;
        String msg = "确定从影视库移除所选的 " + selected.size() + " 项？" + (deletePan ? "（联动删除网盘：开启，会同时将 115 网盘中的视频及影片文件夹移入回收站）" : "（仅移除本地记录与 STRM 文件，不影响 115 网盘）");
        Widgets.confirm(requireContext(), "删除所选", msg, "删除", () -> {
            List<String> ids = new ArrayList<>(selected);
            core.async(() -> core.meta.deleteLibraryBatch(ids, deletePan), new Core.Cb<com.google.gson.JsonObject>() {
                @Override
                public void ok(com.google.gson.JsonObject o) {
                    String m = o != null && o.has("message") ? o.get("message").getAsString() : "已删除";
                    Ui.toast(requireContext(), m);
                    selected.clear();
                    load(true);
                }

                @Override
                public void fail(ApiException e) {
                    Ui.toast(requireContext(), Ui.errText(e));
                }
            });
        });
    }

    // ---------------- per-item ops ----------------
    private void openOps(Models.LibCard it) {
        Context ctx = getContext();
        if (ctx == null) return;
        boolean admin = core.isAdmin();
        boolean canPlay = core.canPlay();
        boolean isSeries = "tv".equals(it.mediaType) && it.episodeCount > 1;
        String[] labels;
        if (canPlay && admin) labels = new String[]{"继续播放", "生成 / 更新 STRM", "复制 STRM 路径", selected.contains(it.id) ? "取消选择" : "选择此项", "从影视库移除"};
        else if (canPlay) labels = new String[]{"继续播放"};
        else if (admin) labels = new String[]{"生成 / 更新 STRM", "复制 STRM 路径", "从影视库移除"};
        else labels = new String[]{"关闭"};
        List<String> list = new ArrayList<>();
        for (String s : labels) list.add(s);
        AlertDialog dlg = new AlertDialog.Builder(ctx).setTitle(it.title + (it.year > 0 ? "（" + it.year + "）" : ""))
                .setItems(list.toArray(new String[0]), (d, which) -> {
                    String op = list.get(which);
                    if ("继续播放".equals(op)) MainActivity.play(ctx, it.id);
                    else if (op.startsWith("生成")) makeStrm(it);
                    else if (op.startsWith("复制")) {
                        if (it.strmPath != null && !it.strmPath.isEmpty()) copy(it.strmPath, "STRM 路径已复制");
                        else Ui.toast(ctx, "尚未生成 STRM");
                    } else if (op.startsWith("选择") || op.startsWith("取消选择")) {
                        if (!selectMode) selectMode = true;
                        if (selected.contains(it.id)) selected.remove(it.id);
                        else selected.add(it.id);
                        paintTools();
                        adapter.notifyDataSetChanged();
                        paintSelBar();
                    } else if (op.startsWith("从影视库")) {
                        String msg = "确定从影视库移除「" + it.title + "」？" + (isSeries ? "（会移除该剧集全部剧集，共 " + it.episodeCount + " 集）" : "") + (deletePan ? " 联动删除网盘：开启。" : " 仅移除本地记录。");
                        Widgets.confirm(ctx, "移除确认", msg, "移除", () -> {
                            List<String> ids = new ArrayList<>();
                            if (isSeries && it.episodeIds != null && !it.episodeIds.isEmpty()) ids.addAll(it.episodeIds);
                            else ids.add(it.id);
                            core.async(() -> core.meta.deleteLibraryBatch(ids, deletePan), new Core.Cb<com.google.gson.JsonObject>() {
                                @Override
                                public void ok(com.google.gson.JsonObject o) {
                                    Ui.toast(requireContext(), "已移除");
                                    load(true);
                                }

                                @Override
                                public void fail(ApiException e) {
                                    Ui.toast(requireContext(), Ui.errText(e));
                                }
                            });
                        });
                    }
                }).setNegativeButton("关闭", null).create();
        dlg.show();
    }

    private void makeStrm(Models.LibCard it) {
        core.async(() -> core.meta.makeStrm(it.id), new Core.Cb<com.google.gson.JsonObject>() {
            @Override
            public void ok(com.google.gson.JsonObject o) {
                String m = o != null && o.has("message") ? o.get("message").getAsString() : "STRM 已更新";
                Ui.toast(requireContext(), m);
                load(true);
            }

            @Override
            public void fail(ApiException e) {
                Ui.toast(requireContext(), Ui.errText(e));
            }
        });
    }

    private void copy(String text, String msg) {
        try {
            ClipboardManager cm = (ClipboardManager) requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("MetaStream", text));
            Ui.toast(requireContext(), msg);
        } catch (RuntimeException e) {
            Ui.toast(requireContext(), "复制失败");
        }
    }

    // ---------------- adapter ----------------
    private class Adapter extends RecyclerView.Adapter<Adapter.VH> {
        class VH extends RecyclerView.ViewHolder {
            FrameLayout card;
            ImageView poster;
            TextView badgeType, badgeEp, badgeVer, badgeStrm, badgeRate, badgeGenre, title, sub, check;
            ProgressBar prog;
            View progWrap;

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
            int itemW = (ctx.getResources().getDisplayMetrics().widthPixels - Widgets.dp(28) - Widgets.dp(16)) / 3;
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
            // tags top-left vertical
            LinearLayout tags = Widgets.vbox(ctx);
            LinearLayout tagRow1 = Widgets.hbox(ctx);
            vh.badgeType = smallBadge(ctx, "电影", 0xCC000000, 0xFFFFFFFF);
            vh.badgeEp = smallBadge(ctx, "", 0xDD0F7B5F, 0xFFFFFFFF);
            tagRow1.addView(vh.badgeType);
            tagRow1.addView(vh.badgeEp);
            tags.addView(tagRow1);
            LinearLayout tagRow2 = Widgets.hbox(ctx);
            vh.badgeVer = smallBadge(ctx, "", 0xDD3B5BDB, 0xFFFFFFFF);
            vh.badgeStrm = smallBadge(ctx, "", 0xCC8A5A00, 0xFFFFFFFF);
            tagRow2.addView(vh.badgeVer);
            tagRow2.addView(vh.badgeStrm);
            tags.addView(tagRow2);
            FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.gravity = Gravity.TOP | Gravity.START;
            tlp.setMargins(Widgets.dp(5), Widgets.dp(5), 0, 0);
            pw.addView(tags, tlp);
            // check
            vh.check = Widgets.tv(ctx, "", 12, 0xFFFFFFFF, true);
            vh.check.setGravity(Gravity.CENTER);
            vh.check.setBackground(Ui.roundRectStroke(ctx, 0x66000000, 0xFFFFFFFF, 9, 1.5f));
            vh.check.setVisibility(View.GONE);
            FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(Widgets.dp(24), Widgets.dp(24));
            clp.gravity = Gravity.TOP | Gravity.END;
            clp.setMargins(0, Widgets.dp(5), Widgets.dp(5), 0);
            pw.addView(vh.check, clp);
            // bottom badges
            LinearLayout bot = Widgets.hbox(ctx);
            vh.badgeRate = smallBadge(ctx, "", 0xCC000000, 0xFFFFFFFF);
            vh.badgeGenre = smallBadge(ctx, "", 0xAA000000, 0xFFFFFFFF);
            bot.addView(vh.badgeRate);
            bot.addView(vh.badgeGenre);
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.gravity = Gravity.BOTTOM | Gravity.START;
            blp.setMargins(Widgets.dp(5), 0, 0, Widgets.dp(7));
            pw.addView(bot, blp);
            // progress bar
            FrameLayout progWrap = new FrameLayout(ctx);
            progWrap.setBackgroundColor(0x55000000);
            ProgressBar pb = new ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal);
            pb.setMax(100);
            progWrap.addView(pb, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Widgets.dp(3), Gravity.BOTTOM));
            FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Widgets.dp(3));
            plp.gravity = Gravity.BOTTOM;
            pw.addView(progWrap, plp);
            vh.progWrap = progWrap;
            vh.prog = pb;
            inner.addView(pw);
            LinearLayout meta = Widgets.vbox(ctx);
            int mp = Widgets.dp(7);
            meta.setPadding(mp, Widgets.dp(5), mp, Widgets.dp(7));
            vh.title = Widgets.tv(ctx, "", 12.5f, Widgets.text(), true);
            vh.title.setMaxLines(1);
            vh.title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            vh.sub = Widgets.tv(ctx, "", 10.5f, Widgets.muted(), false);
            vh.sub.setMaxLines(2);
            meta.addView(vh.title);
            meta.addView(vh.sub);
            inner.addView(meta);
            card.addView(inner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return vh;
        }

        private TextView smallBadge(Context ctx, String text, int bg, int fg) {
            TextView t = Widgets.tv(ctx, text, 9.5f, fg, true);
            t.setBackground(Ui.roundRect(ctx, bg, 5));
            t.setPadding(Widgets.dp(4), Widgets.dp(1), Widgets.dp(4), Widgets.dp(1));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = Widgets.dp(3);
            lp.topMargin = Widgets.dp(3);
            t.setLayoutParams(lp);
            return t;
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int position) {
            Models.LibCard it = items.get(position);
            Ui.loadImage(h.poster, it.poster != null && !it.poster.isEmpty() ? it.poster : it.backdrop, R.drawable.bg_poster_placeholder);
            boolean isSeries = "tv".equals(it.mediaType) && it.episodeCount > 1;
            int pct = isSeries ? it.seriesPct : (it.duration > 0 && it.playPos > 0 ? (int) Math.min(100, Math.round(it.playPos / it.duration * 100)) : 0);
            h.badgeType.setText("tv".equals(it.mediaType) ? "剧集" : "电影");
            if (isSeries) {
                h.badgeEp.setVisibility(View.VISIBLE);
                h.badgeEp.setText("共 " + it.episodeCount + " 集");
            } else if (it.season > 0 || it.episode > 0) {
                h.badgeEp.setVisibility(View.VISIBLE);
                h.badgeEp.setText(String.format(java.util.Locale.US, "S%02dE%02d", it.season, it.episode));
            } else h.badgeEp.setVisibility(View.GONE);
            if (it.versionCount > 1) {
                h.badgeVer.setVisibility(View.VISIBLE);
                h.badgeVer.setText(it.versionCount + " 个版本");
            } else h.badgeVer.setVisibility(View.GONE);
            boolean hasStrm = it.strmPath != null && !it.strmPath.isEmpty();
            h.badgeStrm.setText(hasStrm ? "STRM" : "未生成");
            h.badgeStrm.setBackground(Ui.roundRect(getContext(), hasStrm ? 0xCC0F7B5F : 0xCC8A5A00, 5));
            boolean sel = selectMode && core.isAdmin() && selected.contains(it.id);
            h.check.setVisibility(selectMode && core.isAdmin() ? View.VISIBLE : View.GONE);
            h.check.setText(sel ? "✓" : "");
            h.check.setBackground(Ui.roundRectStroke(getContext(), sel ? Widgets.accent() : 0x66000000, sel ? Widgets.accent() : 0xFFFFFFFF, 9, 1.5f));
            if (it.vote > 0) {
                h.badgeRate.setVisibility(View.VISIBLE);
                h.badgeRate.setText(String.format(java.util.Locale.US, "★ %.1f", it.vote));
            } else h.badgeRate.setVisibility(View.GONE);
            if (it.genres != null && !it.genres.isEmpty()) {
                h.badgeGenre.setVisibility(View.VISIBLE);
                h.badgeGenre.setText(Fmt.genreLabel(it.genres.get(0)));
            } else h.badgeGenre.setVisibility(View.GONE);
            h.progWrap.setVisibility(pct > 0 ? View.VISIBLE : View.GONE);
            h.prog.setProgress(pct);
            h.prog.setProgressTintList(android.content.res.ColorStateList.valueOf(Widgets.accent()));
            h.title.setText(it.title != null && !it.title.isEmpty() ? it.title : it.fileName);
            List<String> parts = new ArrayList<>();
            if (it.year > 0) parts.add(String.valueOf(it.year));
            if (it.size > 0) parts.add(Fmt.fmtSize(it.size));
            if (isSeries) parts.add("共 " + it.episodeCount + " 集");
            if (it.addedAt != null && !it.addedAt.isEmpty()) parts.add(Fmt.fmtDate(it.addedAt));
            if (pct > 0) parts.add(isSeries ? "已看 " + it.watchedCount + "/" + it.episodeCount + " 集" : "已看 " + pct + "%");
            h.sub.setText(Fmt.joinNonEmpty(" · ", parts));
            h.card.setOnClickListener(v -> {
                if (selectMode && core.isAdmin()) {
                    if (selected.contains(it.id)) selected.remove(it.id);
                    else selected.add(it.id);
                    notifyItemChanged(h.getAdapterPosition());
                    paintSelBar();
                } else if (core.canPlay()) {
                    MainActivity.play(requireContext(), it.id);
                } else {
                    Ui.toast(requireContext(), "当前账号仅可浏览，不能播放");
                }
            });
            h.card.setOnLongClickListener(v -> {
                openOps(it);
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }
}
