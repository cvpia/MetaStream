package app.metastream.mobile;

import android.content.Context;
import android.os.Bundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import app.metastream.core.ApiException;
import app.metastream.core.Core;
import app.metastream.core.Fmt;
import app.metastream.core.Models;
import app.metastream.core.Ui;

/** 搜索页：TMDB + 豆瓣 双来源结果。 */
public class SearchFragment extends Fragment {
    private Core core;
    private EditText input;
    private LinearLayout resultsBox;
    private boolean alive = true;
    private int reqId = 0;

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        core = Core.get();
        Context ctx = requireContext();
        LinearLayout root = Widgets.vbox(ctx);
        root.setBackgroundColor(Widgets.bg());
        int pad = Widgets.dp(14);
        root.setPadding(pad, Widgets.dp(6), pad, 0);
        LinearLayout bar = Widgets.hbox(ctx);
        ImageView back = Widgets.tapIcon(ctx, app.metastream.core.R.drawable.ic_back, Widgets.text(), 24, 8);
        back.setOnClickListener(v -> {
            if (getActivity() instanceof Host) ((Host) getActivity()).closeSearch();
        });
        bar.addView(back);
        input = Widgets.input(ctx, "搜索电影、电视剧…", "");
        input.setSingleLine(true);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setOnEditorActionListener((v, actionId, event) -> {
            doSearch();
            return true;
        });
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ilp.leftMargin = Widgets.dp(4);
        ilp.rightMargin = Widgets.dp(6);
        bar.addView(input, ilp);
        bar.addView(Widgets.btn(ctx, "搜索", true, v -> doSearch()));
        root.addView(bar);
        resultsBox = Widgets.vbox(ctx);
        resultsBox.setPadding(0, Widgets.dp(8), 0, Widgets.dp(24));
        ScrollView sv = Widgets.scroll(ctx, resultsBox);
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        paintHint("输入片名开始搜索，将同时检索 TMDB 与豆瓣。");
        return root;
    }

    @Override
    public void onDestroyView() {
        alive = false;
        super.onDestroyView();
    }

    private void paintHint(String text) {
        Context ctx = getContext();
        if (ctx == null) return;
        resultsBox.removeAllViews();
        TextView t = Widgets.hint(ctx, text);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, Widgets.dp(40), 0, 0);
        resultsBox.addView(t);
    }

    private void doSearch() {
        String q = Ui.str(input);
        if (q.isEmpty()) {
            Ui.toast(requireContext(), "请输入搜索关键词");
            return;
        }
        hideKeyboard();
        final int rid = ++reqId;
        resultsBox.removeAllViews();
        resultsBox.addView(Widgets.loading(requireContext()));
        core.async(() -> core.meta.search(q), new Core.Cb<Models.SearchResponse>() {
            @Override
            public void ok(Models.SearchResponse resp) {
                if (!alive || rid != reqId) return;
                render(resp);
            }

            @Override
            public void fail(ApiException e) {
                if (!alive || rid != reqId) return;
                paintHint("搜索失败：" + Ui.errText(e));
            }
        });
    }

    private void render(Models.SearchResponse resp) {
        Context ctx = getContext();
        if (ctx == null) return;
        resultsBox.removeAllViews();
        core.markInLibrary(resp.tmdb.items);
        core.markInLibrary(resp.douban.items);
        if (core.isLocalMode()) {
            section("搜索结果", resp.tmdb);
            return;
        }
        section("TMDB", resp.tmdb);
        section("豆瓣", resp.douban);
        if ((resp.tmdb.items == null || resp.tmdb.items.isEmpty()) && (resp.douban.items == null || resp.douban.items.isEmpty())) {
            TextView t = Widgets.hint(ctx, "没有找到匹配的影视作品。");
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, Widgets.dp(30), 0, 0);
            resultsBox.addView(t);
        }
    }

    private void section(String name, Models.SearchSection sec) {
        Context ctx = getContext();
        if (ctx == null || sec == null) return;
        LinearLayout card = Widgets.card(ctx);
        card.setPadding(Widgets.dp(12), Widgets.dp(10), Widgets.dp(12), Widgets.dp(8));
        LinearLayout head = Widgets.hbox(ctx);
        head.addView(Widgets.tv(ctx, name, 14, Widgets.text(), true));
        head.addView(Widgets.flex(ctx));
        head.addView(Widgets.hint(ctx, sec.items == null || sec.items.isEmpty() ? "" : "共 " + sec.total + " 条"));
        card.addView(head);
        if (sec.error != null && !sec.error.isEmpty() && (sec.items == null || sec.items.isEmpty())) {
            TextView e = Widgets.hint(ctx, sec.error);
            e.setPadding(0, Widgets.dp(6), 0, Widgets.dp(4));
            card.addView(e);
        }
        if (sec.items != null) {
            for (Models.UnifiedItem it : sec.items) {
                card.addView(row(ctx, it));
            }
        }
        resultsBox.addView(card);
    }

    private View row(Context ctx, Models.UnifiedItem it) {
        LinearLayout r = Widgets.hbox(ctx);
        r.setPadding(0, Widgets.dp(6), 0, Widgets.dp(6));
        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundResource(app.metastream.core.R.drawable.bg_poster_placeholder);
        Ui.loadImage(iv, it.poster, app.metastream.core.R.drawable.bg_poster_placeholder);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Widgets.dp(42), Widgets.dp(62));
        lp.rightMargin = Widgets.dp(10);
        r.addView(iv, lp);
        LinearLayout mid = Widgets.vbox(ctx);
        TextView title = Widgets.tv(ctx, it.title, 14, Widgets.text(), true);
        title.setMaxLines(1);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        mid.addView(title);
        String yr = it.year != null && !it.year.isEmpty() ? it.year : (it.date != null && it.date.length() >= 4 ? it.date.substring(0, 4) : "");
        String sub = Fmt.joinNonEmpty(" · ", java.util.Arrays.asList(yr, "tv".equals(it.mediaType) ? "剧集" : "电影",
                it.vote > 0 ? String.format(java.util.Locale.US, "★ %.1f", it.vote) : "", it.inLibrary ? "已入库" : ""));
        TextView s = Widgets.hint(ctx, sub);
        mid.addView(s);
        if (it.overview != null && !it.overview.isEmpty()) {
            TextView ov = Widgets.hint(ctx, it.overview);
            ov.setMaxLines(2);
            ov.setEllipsize(android.text.TextUtils.TruncateAt.END);
            mid.addView(ov);
        }
        r.addView(mid, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.setOnClickListener(v -> {
            if (getActivity() instanceof Host) ((Host) getActivity()).openDetail(it.source, it.mediaType, String.valueOf(it.id));
        });
        return r;
    }

    private void hideKeyboard() {
        try {
            InputMethodManager imm = (InputMethodManager) requireContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        alive = true;
    }

    @Override
    public void onPause() {
        super.onPause();
        alive = false;
    }
}
