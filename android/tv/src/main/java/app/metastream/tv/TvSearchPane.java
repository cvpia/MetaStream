package app.metastream.tv;

import android.app.Activity;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import app.metastream.core.ApiException;
import app.metastream.core.Core;
import app.metastream.core.Models;
import app.metastream.core.Ui;
import java.util.ArrayList;
import java.util.List;

/** TV 搜索页：TMDB + 豆瓣双来源搜索，结果以海报网格展示。 */
public class TvSearchPane {
    private final Activity act;
    private final TvHost host;
    private final Core core;
    private final LinearLayout root;
    private final EditText input;
    private final TextView searchBtn, statusTv;
    private final LinearLayout resultBox;
    private final ScrollView scroll;
    private final List<View> cards = new ArrayList<>();
    private boolean loading = false;
    private String lastQuery = "";
    private String error = "";
    private Models.SearchResponse data;
    private int reqId = 0;

    public TvSearchPane(Activity act, TvHost host) {
        this.act = act;
        this.host = host;
        this.core = Core.get();
        root = TvUi.vbox(act);
        root.setBackgroundColor(TvUi.BG);
        root.setPadding(TvUi.dp(18), TvUi.dp(10), TvUi.dp(18), 0);
        LinearLayout head = TvUi.hbox(act);
        head.addView(TvUi.titleCompact(act, "搜索"));
        head.addView(TvUi.gap(act, 12));
        input = TvUi.input(act, "输入片名、剧名或演员，按确定开始搜索", "", android.text.InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setImeActionLabel("搜索", EditorInfo.IME_ACTION_SEARCH);
        input.setOnEditorActionListener((v, actionId, event) -> {
            doSearch();
            return true;
        });
        head.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(TvUi.gap(act, 10));
        searchBtn = TvUi.btn(act, "搜索", true, v -> doSearch());
        head.addView(searchBtn);
        root.addView(head, TvUi.matchWrap());
        statusTv = TvUi.hint(act, "支持 TMDB 与豆瓣双来源，搜索结果可直接打开详情并查找 115 资源。");
        statusTv.setPadding(TvUi.dp(2), TvUi.dp(8), 0, TvUi.dp(2));
        root.addView(statusTv, TvUi.matchWrap());
        resultBox = TvUi.vbox(act);
        resultBox.setClipChildren(false);
        resultBox.setPadding(0, TvUi.dp(4), 0, TvUi.dp(28));
        scroll = new ScrollView(act);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        scroll.addView(resultBox, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    public View view() {
        return root;
    }

    public void requestInitialFocus() {
        input.post(input::requestFocus);
    }

    public void onShown() {
    }

    public void onHidden() {
    }

    public void onResume() {
    }

    public void onPause() {
    }

    private void doSearch() {
        String q = TvUi.str(input);
        if (q.isEmpty()) {
            Ui.toast(act, "请输入搜索关键词");
            input.requestFocus();
            return;
        }
        if (loading && q.equals(lastQuery)) return;
        loading = true;
        error = "";
        lastQuery = q;
        data = null;
        final int rid = ++reqId;
        render();
        core.async(() -> core.meta.search(q), new Core.Cb<Models.SearchResponse>() {
            @Override
            public void ok(Models.SearchResponse resp) {
                if (rid != reqId) return;
                loading = false;
                data = resp;
                if (resp != null) {
                    core.markInLibrary(resp.tmdb != null ? resp.tmdb.items : null);
                    core.markInLibrary(resp.douban != null ? resp.douban.items : null);
                }
                render();
            }

            @Override
            public void fail(ApiException e) {
                if (rid != reqId) return;
                loading = false;
                error = Ui.errText(e);
                render();
            }
        });
    }

    private void render() {
        cards.clear();
        resultBox.removeAllViews();
        if (loading) {
            statusTv.setText("正在搜索「" + lastQuery + "」…");
            LinearLayout l = TvUi.hbox(act);
            l.setGravity(Gravity.CENTER);
            l.setPadding(0, TvUi.dp(60), 0, 0);
            l.addView(new ProgressBar(act));
            TextView t = TvUi.hint(act, "正在同时查询 TMDB 与豆瓣…");
            t.setPadding(TvUi.dp(12), 0, 0, 0);
            l.addView(t);
            resultBox.addView(l, TvUi.matchWrap());
            return;
        }
        if (!error.isEmpty()) {
            statusTv.setText("搜索失败");
            LinearLayout box = TvUi.vbox(act);
            box.setPadding(0, TvUi.dp(48), 0, 0);
            box.setGravity(Gravity.CENTER_HORIZONTAL);
            box.addView(TvUi.heading(act, "搜索失败"));
            TextView m = TvUi.hint(act, error);
            m.setGravity(Gravity.CENTER);
            m.setPadding(0, TvUi.dp(6), 0, TvUi.dp(12));
            box.addView(m);
            box.addView(TvUi.btn(act, "重试", true, v -> doSearch()));
            resultBox.addView(box, TvUi.matchWrap());
            return;
        }
        if (data == null) {
            statusTv.setText("输入关键词并按「搜索」开始查找。");
            LinearLayout box = TvUi.vbox(act);
            box.setPadding(0, TvUi.dp(48), 0, 0);
            box.setGravity(Gravity.CENTER_HORIZONTAL);
            box.addView(TvUi.heading(act, "搜索影视资源"));
            TextView m = TvUi.hint(act, "在搜索框输入片名或剧名，按遥控器确定键或「搜索」按钮。\n结果来自 TMDB 与豆瓣，点选海报可进入详情页并查找 115 / 磁力 / 电驴资源。");
            m.setGravity(Gravity.CENTER);
            m.setLineSpacing(0, 1.4f);
            box.addView(m);
            resultBox.addView(box, TvUi.matchWrap());
            return;
        }
        int count = 0;
        StringBuilder st = new StringBuilder("搜索「").append(lastQuery).append("」");
        if (data.tmdb != null) count += data.tmdb.items == null ? 0 : data.tmdb.items.size();
        if (data.douban != null) count += data.douban.items == null ? 0 : data.douban.items.size();
        st.append(" · 共 ").append(count).append(" 条结果");
        statusTv.setText(st.toString());
        boolean any = false;
        if (core.isLocalMode()) {
            any |= addSection("搜索结果", data.tmdb);
        } else {
            any |= addSection("TMDB", data.tmdb);
            any |= addSection("豆瓣", data.douban);
        }
        if (!any) {
            LinearLayout box = TvUi.vbox(act);
            box.setPadding(0, TvUi.dp(48), 0, 0);
            box.setGravity(Gravity.CENTER_HORIZONTAL);
            box.addView(TvUi.heading(act, "没有找到相关内容"));
            box.addView(TvUi.hint(act, "换个关键词再试试，或者去「发现」页按分类浏览。"));
            resultBox.addView(box, TvUi.matchWrap());
        } else if (!cards.isEmpty()) {
            // keep focus productive after results arrive
            View first = cards.get(0);
            if (scroll.findFocus() == null) first.post(first::requestFocus);
        }
    }

    private boolean addSection(String label, Models.SearchSection section) {
        if (section == null) return false;
        List<Models.UnifiedItem> list = section.items == null ? new ArrayList<>() : section.items;
        boolean hasErr = section.error != null && !section.error.isEmpty();
        if (list.isEmpty() && !hasErr) return false;
        LinearLayout head = TvUi.hbox(act);
        head.setPadding(0, TvUi.dp(8), 0, TvUi.dp(2));
        head.addView(TvUi.heading(act, label));
        TextView cnt = TvUi.hint(act, "共 " + Math.max(section.total, list.size()) + " 条");
        cnt.setPadding(TvUi.dp(10), 0, 0, 0);
        head.addView(cnt);
        resultBox.addView(head, TvUi.matchWrap());
        if (hasErr) {
            TextView e = TvUi.tv(act, "该来源搜索失败：" + section.error, 13, TvUi.WARN, false);
            e.setPadding(0, TvUi.dp(4), 0, TvUi.dp(6));
            resultBox.addView(e, TvUi.matchWrap());
        }
        if (!list.isEmpty()) {
            final int cols = TvUi.gridCols(94, TvUi.paneReservedDp(), 7);
            final int posterH = TvUi.posterH(cols, TvUi.paneReservedDp());
            final List<Models.UnifiedItem> snapshot = new ArrayList<>(list);
            LinearLayout grid = TvUi.vbox(act);
            grid.setClipChildren(false);
            TvUi.addGrid(grid, snapshot, cols, (it, index) -> {
                View v = TvUi.posterCard(act, it, posterH, clicked -> host.openDetail(it.source, it.mediaType, String.valueOf(it.id)));
                cards.add(v);
                return v;
            });
            resultBox.addView(grid, TvUi.matchWrap());
        }
        return true;
    }
}
