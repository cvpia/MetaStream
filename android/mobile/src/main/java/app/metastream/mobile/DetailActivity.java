package app.metastream.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import app.metastream.core.ApiException;
import app.metastream.core.Core;
import app.metastream.core.Fmt;
import app.metastream.core.Models;
import app.metastream.core.MetaApi;
import app.metastream.core.R;
import app.metastream.core.Ui;
import com.google.android.material.button.MaterialButton;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Native detail page + 115 / magnet / ed2k resource panel + transfer & offline push flows. */
public class DetailActivity extends AppCompatActivity {
    private Core core;
    private String source = "tmdb";
    private String type = "movie";
    private String id = "";
    private boolean alive = true;
    private FrameLayout root;
    private LinearLayout contentBox;
    private Models.Detail detail;

    // resource bottom sheet
    private FrameLayout sheetOverlay;
    private LinearLayout sheetBody;
    private ScrollView sheetScroll;
    private Models.FindResult findResult;
    private String filterKind = "all";
    private final List<CandUI> candUIs = new ArrayList<>();
    // transfer result / modal overlay
    private FrameLayout modalOverlay;

    private static class ResUI {
        Models.Resource r;
        Models.Candidate c;
        String kind = "115";
        TextView linkView;
        MaterialButton copyBtn;
        MaterialButton actionBtn;
        LinearLayout box;
        boolean busy;
        boolean copying;
    }

    private static class CandUI {
        View card;
        final List<ResUI> resUIs = new ArrayList<>();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        core = Core.get();
        source = safe(getIntent().getStringExtra("source"), "tmdb");
        type = safe(getIntent().getStringExtra("type"), "movie");
        id = safe(getIntent().getStringExtra("id"), "");
        root = new FrameLayout(this);
        setContentView(root);
        Ui.applyInsets(root);
        Widgets.applyRootBg(root);
        applySystemBars();
        buildShell();
        loadDetail();
    }

    private static String safe(String s, String def) {
        return s == null || s.isEmpty() ? def : s;
    }

    private void applySystemBars() {
        Window w = getWindow();
        if (root != null) Widgets.applyRootBg(root);
        w.setStatusBarColor(Widgets.bg());
        w.setNavigationBarColor(Widgets.bg());
        WindowInsetsControllerCompat c = WindowCompat.getInsetsController(w, w.getDecorView());
        c.setAppearanceLightStatusBars(Widgets.light());
        c.setAppearanceLightNavigationBars(Widgets.light());
    }

    @Override
    protected void onResume() {
        super.onResume();
        applySystemBars();
    }

    @Override
    protected void onDestroy() {
        alive = false;
        super.onDestroy();
    }

    private void buildShell() {
        LinearLayout col = Widgets.vbox(this);
        col.setBackgroundColor(Widgets.bg());
        LinearLayout top = Widgets.hbox(this);
        top.setPadding(Widgets.dp(8), Widgets.dp(8), Widgets.dp(12), Widgets.dp(8));
        top.setBackgroundColor(Widgets.barBg());
        ImageView back = Widgets.tapIcon(this, R.drawable.ic_back, Widgets.text(), 24, 10);
        back.setOnClickListener(v -> finish());
        top.addView(back);
        TextView title = Widgets.tv(this, "详情", 17, Widgets.text(), true);
        title.setPadding(Widgets.dp(6), 0, 0, 0);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        col.addView(top);
        View topLine = new View(this);
        topLine.setBackgroundColor(Widgets.border());
        col.addView(topLine, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Widgets.dp(1))));
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        contentBox = Widgets.vbox(this);
        sv.addView(contentBox);
        col.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void loadDetail() {
        contentBox.removeAllViews();
        contentBox.addView(Widgets.loading(this));
        if (id.isEmpty()) {
            contentBox.removeAllViews();
            contentBox.addView(emptyView("参数缺失", "缺少影片 ID", "返回", v -> finish()));
            return;
        }
        core.async(() -> core.meta.detail(source, type, id), new Core.Cb<Models.Detail>() {
            @Override
            public void ok(Models.Detail d) {
                if (!alive) return;
                detail = d;
                renderDetail(d);
            }

            @Override
            public void fail(ApiException e) {
                if (!alive) return;
                String msg = Ui.errText(e);
                boolean tmdbErr = msg.matches(".*(TMDB|代理|Key|令牌).*");
                contentBox.removeAllViews();
                LinearLayout box = Widgets.vbox(DetailActivity.this);
                box.setGravity(Gravity.CENTER_HORIZONTAL);
                box.setPadding(Widgets.dp(24), Widgets.dp(60), Widgets.dp(24), Widgets.dp(24));
                ImageView ic = Widgets.icon(DetailActivity.this, R.drawable.ic_film, Widgets.muted(), 44);
                box.addView(ic);
                TextView t = Widgets.tv(DetailActivity.this, "获取详情失败", 16, Widgets.text(), true);
                t.setPadding(0, Widgets.dp(12), 0, Widgets.dp(6));
                box.addView(t);
                TextView m = Widgets.tv(DetailActivity.this, msg, 13, Widgets.muted(), false);
                m.setGravity(Gravity.CENTER);
                box.addView(m);
                LinearLayout btns = Widgets.hbox(DetailActivity.this);
                btns.setPadding(0, Widgets.dp(16), 0, 0);
                if (tmdbErr) {
                    btns.addView(Widgets.btn(DetailActivity.this, "去配置 TMDB", true, v -> openSettingsTab("tmdb")));
                    btns.addView(Widgets.spacer(DetailActivity.this, 1));
                } else {
                    MaterialButton retry = Widgets.btn(DetailActivity.this, "重试", true, v -> loadDetail());
                    LinearLayout.LayoutParams rl = Widgets.wrapWrap();
                    rl.rightMargin = Widgets.dp(8);
                    retry.setLayoutParams(rl);
                    btns.addView(retry);
                }
                MaterialButton backBtn = Widgets.btn(DetailActivity.this, "返回", false, v -> finish());
                btns.addView(backBtn);
                box.addView(btns);
                contentBox.addView(box);
            }
        });
    }

    // ------------------------------------------------------------------
    // Detail rendering
    // ------------------------------------------------------------------
    private void renderDetail(Models.Detail d) {
        contentBox.removeAllViews();
        contentBox.setPadding(0, 0, 0, Widgets.dp(28));
        // ---- hero with backdrop + poster + headline ----
        FrameLayout hero = new FrameLayout(this);
        int heroH = Widgets.dp(252);
        String art = !isEmpty(d.backdrop) ? d.backdrop : d.poster;
        ImageView bg = new ImageView(this);
        bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Ui.loadImage(bg, art, R.drawable.bg_poster_placeholder);
        hero.addView(bg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heroH));
        View scrim = new View(this);
        GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x33000000, 0x770B1016, 0xF20B1016});
        scrim.setBackground(gd);
        hero.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heroH));
        LinearLayout heroIn = Widgets.hbox(this);
        heroIn.setGravity(Gravity.BOTTOM);
        heroIn.setPadding(Widgets.dp(14), Widgets.dp(20), Widgets.dp(14), Widgets.dp(12));
        FrameLayout posterBox = new FrameLayout(this);
        ImageView poster = new ImageView(this);
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        poster.setBackgroundResource(R.drawable.bg_poster_placeholder);
        poster.setClipToOutline(true);
        if (!isEmpty(d.poster)) Ui.loadImage(poster, d.poster);
        posterBox.addView(poster, new FrameLayout.LayoutParams(Widgets.dp(96), Widgets.dp(144)));
        heroIn.addView(posterBox, new LinearLayout.LayoutParams(Widgets.dp(96), Widgets.dp(144)));
        LinearLayout info = Widgets.vbox(this);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ilp.leftMargin = Widgets.dp(12);
        info.setLayoutParams(ilp);
        TextView hTitle = Widgets.tv(this, d.title, 20, Color.WHITE, true);
        hTitle.setMaxLines(2);
        hTitle.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(hTitle);
        if (!isEmpty(d.originalTitle) && !d.originalTitle.equals(d.title)) {
            TextView orig = Widgets.tv(this, d.originalTitle, 12.5f, 0xCCFFFFFF, false);
            orig.setPadding(0, Widgets.dp(2), 0, 0);
            info.addView(orig);
        }
        Widgets.Flow meta = new Widgets.Flow(this);
        meta.setPadding(0, Widgets.dp(6), 0, 0);
        if (d.vote > 0) {
            String rate = String.format(Locale.US, "★ %.1f", d.vote) + (d.voteCount > 0 ? " · " + d.voteCount + " 人评价" : "");
            meta.addView(heroBadge(rate, 0x33F5B800, 0xFFFFD166));
        }
        if (!isEmpty(d.year)) meta.addView(heroBadge(d.year, 0x26FFFFFF, Color.WHITE));
        if (!isEmpty(d.date) && !d.date.equals(d.year)) meta.addView(heroBadge(d.date, 0x26FFFFFF, Color.WHITE));
        if (d.runtime > 0) meta.addView(heroBadge(d.runtime + " 分钟", 0x26FFFFFF, Color.WHITE));
        if (d.episodes > 0) meta.addView(heroBadge("共 " + d.episodes + " 集", 0x26FFFFFF, Color.WHITE));
        if (d.seasons != null && !d.seasons.isEmpty()) meta.addView(heroBadge(d.seasons.size() + " 季", 0x26FFFFFF, Color.WHITE));
        if (d.countries != null) {
            int n = 0;
            for (String c : d.countries) {
                if (isEmpty(c)) continue;
                meta.addView(heroBadge(c, 0x26FFFFFF, Color.WHITE));
                if (++n >= 3) break;
            }
        }
        if (d.genres != null) {
            for (String gn : d.genres) {
                if (!isEmpty(gn)) meta.addView(heroBadge(gn, 0x33FFFFFF, Color.WHITE));
            }
        }
        meta.addView(heroBadge("douban".equals(d.source) ? "豆瓣" : "TMDB",
                "douban".equals(d.source) ? 0x33F5A524 : 0x334C9AFF,
                "douban".equals(d.source) ? 0xFFFFC777 : 0xFF9CC3FF));
        info.addView(meta);
        heroIn.addView(info);
        hero.addView(heroIn, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heroH));
        contentBox.addView(hero, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heroH));

        LinearLayout body = Widgets.vbox(this);
        int pad = Widgets.dp(14);
        body.setPadding(pad, Widgets.dp(12), pad, 0);

        // ---- action row ----
        LinearLayout actions = Widgets.hbox(this);
        if (core.canAdd()) {
            MaterialButton find = Widgets.btn(this, "查找 115 资源", true, v -> openResourceSheet());
            LinearLayout.LayoutParams flp = Widgets.wrapWrap();
            flp.rightMargin = Widgets.dp(8);
            find.setLayoutParams(flp);
            actions.addView(find);
            MaterialButton jy = Widgets.btn(this, "Cue 网关设置", false, v -> openSettingsTab("cue"));
            actions.addView(jy);
        } else {
            Models.UserView u = core.user();
            String role = u == null ? "访客" : Fmt.roleLabel(u.role);
            LinearLayout tip = Widgets.hbox(this);
            tip.setBackground(Ui.roundRectStroke(this, Widgets.panel(), Widgets.border(), 12, 1));
            tip.setPadding(Widgets.dp(12), Widgets.dp(10), Widgets.dp(12), Widgets.dp(10));
            TextView tt = Widgets.hint(this, "当前账号为" + role + "，未开通「添加资源」权限，仅可浏览");
            tip.addView(tt);
            actions.addView(tip, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        body.addView(actions);
        Widgets.marginBottom(actions, 10);

        // ---- overview card ----
        LinearLayout ovCard = Widgets.card(this);
        if (!isEmpty(d.tagline)) {
            TextView tag = Widgets.tv(this, "“" + d.tagline + "”", 13.5f, Widgets.accent(), false);
            tag.setTypeface(Typeface.DEFAULT, Typeface.ITALIC);
            tag.setPadding(0, 0, 0, Widgets.dp(8));
            ovCard.addView(tag);
        }
        TextView ov = Widgets.tv(this, isEmpty(d.overview) ? "暂无简介" : d.overview, 13, Widgets.text(), false);
        ov.setLineSpacing(0, 1.35f);
        ovCard.addView(ov);
        if (d.directors != null && !d.directors.isEmpty()) {
            TextView dir = Widgets.tv(this, "导演：" + Fmt.joinNonEmpty(" / ", d.directors), 12.5f, Widgets.muted(), false);
            dir.setPadding(0, Widgets.dp(10), 0, 0);
            ovCard.addView(dir);
        }
        if (!isEmpty(d.status)) {
            TextView st = Widgets.tv(this, "状态：" + d.status, 12.5f, Widgets.muted(), false);
            st.setPadding(0, Widgets.dp(4), 0, 0);
            ovCard.addView(st);
        }
        body.addView(ovCard);

        // ---- seasons (TV) ----
        if (d.seasons != null && !d.seasons.isEmpty()) {
            LinearLayout sc = Widgets.section(this, body, "季集信息", null);
            for (Models.Season s : d.seasons) {
                LinearLayout row = Widgets.row(this);
                LinearLayout left = Widgets.vbox(this);
                String nm = "第 " + s.number + " 季" + (isEmpty(s.name) ? "" : " · " + s.name);
                left.addView(Widgets.tv(this, nm, 13.5f, Widgets.text(), true));
                if (!isEmpty(s.airDate)) left.addView(Widgets.tv(this, Fmt.fmtDate(s.airDate), 11.5f, Widgets.muted(), false));
                if (!isEmpty(s.overview)) {
                    TextView so = Widgets.tv(this, s.overview, 11.5f, Widgets.muted(), false);
                    so.setMaxLines(2);
                    so.setEllipsize(TextUtils.TruncateAt.END);
                    left.addView(so);
                }
                row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView cnt = Widgets.tv(this, s.episodes + " 集", 12, Widgets.muted(), false);
                row.addView(cnt);
                sc.addView(row);
            }
        }

        // ---- cast ----
        if (d.cast != null && !d.cast.isEmpty()) {
            LinearLayout castCard = Widgets.vbox(this);
            castCard.setBackground(Widgets.cardBg(this, 14));
            int cp = Widgets.dp(14);
            castCard.setPadding(cp, cp, cp, Widgets.dp(8));
            LinearLayout.LayoutParams cclp = Widgets.matchWrap();
            cclp.bottomMargin = Widgets.dp(10);
            castCard.setLayoutParams(cclp);
            TextView h = Widgets.tv(this, "演员阵容", 15, Widgets.text(), true);
            h.setPadding(0, 0, 0, Widgets.dp(8));
            castCard.addView(h);
            LinearLayout castRow = Widgets.hbox(this);
            castRow.setGravity(Gravity.TOP);
            for (Models.Cast c : d.cast) {
                LinearLayout item = Widgets.vbox(this);
                item.setGravity(Gravity.CENTER_HORIZONTAL);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Widgets.dp(76), ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.rightMargin = Widgets.dp(8);
                item.setLayoutParams(lp);
                FrameLayout avBox = new FrameLayout(this);
                avBox.setBackground(Ui.circle(Widgets.panel2()));
                avBox.setClipToOutline(true);
                if (!isEmpty(c.profile)) {
                    ImageView av = new ImageView(this);
                    av.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    Ui.loadImage(av, c.profile);
                    avBox.addView(av, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                } else {
                    TextView ini = Widgets.tv(this, isEmpty(c.name) ? "?" : c.name.substring(0, 1), 18, Widgets.muted(), true);
                    ini.setGravity(Gravity.CENTER);
                    avBox.addView(ini, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                }
                item.addView(avBox, new LinearLayout.LayoutParams(Widgets.dp(56), Widgets.dp(56)));
                TextView nm = Widgets.tv(this, c.name, 11.5f, Widgets.text(), true);
                nm.setGravity(Gravity.CENTER);
                nm.setMaxLines(1);
                nm.setEllipsize(TextUtils.TruncateAt.END);
                nm.setPadding(0, Widgets.dp(4), 0, 0);
                item.addView(nm, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                TextView chr = Widgets.tv(this, c.character == null ? "" : c.character, 10.5f, Widgets.muted(), false);
                chr.setGravity(Gravity.CENTER);
                chr.setMaxLines(1);
                chr.setEllipsize(TextUtils.TruncateAt.END);
                item.addView(chr, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                castRow.addView(item);
            }
            HorizontalScrollView hs = Widgets.hscroll(this, castRow);
            castCard.addView(hs);
            body.addView(castCard);
        }

        // ---- similar ----
        if (d.similar != null && !d.similar.isEmpty()) {
            core.markInLibrary(d.similar);
            LinearLayout simCard = Widgets.vbox(this);
            simCard.setBackground(Widgets.cardBg(this, 14));
            int sp = Widgets.dp(14);
            simCard.setPadding(sp, sp, sp, Widgets.dp(2));
            TextView h = Widgets.tv(this, "相似推荐", 15, Widgets.text(), true);
            h.setPadding(0, 0, 0, Widgets.dp(8));
            simCard.addView(h);
            LinearLayout grid = Widgets.vbox(this);
            addSimilarGrid(grid, d.similar);
            simCard.addView(grid);
            body.addView(simCard);
        }
        contentBox.addView(body);
    }

    private TextView heroBadge(String text, int bgColor, int fgColor) {
        TextView t = Widgets.tv(this, text, 11, fgColor, false);
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(Widgets.dp(7));
        d.setColor(bgColor);
        t.setBackground(d);
        t.setPadding(Widgets.dp(7), Widgets.dp(3), Widgets.dp(7), Widgets.dp(3));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = Widgets.dp(5);
        lp.topMargin = Widgets.dp(4);
        t.setLayoutParams(lp);
        return t;
    }

    private void addSimilarGrid(LinearLayout parent, List<Models.UnifiedItem> items) {
        LinearLayout row = null;
        for (int i = 0; i < items.size(); i++) {
            final Models.UnifiedItem it = items.get(i);
            if (i % 3 == 0) {
                row = Widgets.hbox(this);
                row.setGravity(Gravity.TOP);
                row.setLayoutParams(Widgets.matchWrap());
                parent.addView(row);
            }
            LinearLayout cell = Widgets.vbox(this);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            clp.rightMargin = Widgets.dp(i % 3 == 2 ? 0 : 8);
            clp.bottomMargin = Widgets.dp(12);
            cell.setLayoutParams(clp);
            FrameLayout pf = new FrameLayout(this);
            int ph = Widgets.dp(150);
            ImageView img = new ImageView(this);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            img.setBackgroundResource(R.drawable.bg_poster_placeholder);
            img.setClipToOutline(true);
            Ui.loadImage(img, it.poster);
            pf.addView(img, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ph));
            if (it.vote > 0) {
                TextView rate = Widgets.tv(this, String.format(Locale.US, "★ %.1f", it.vote), 10, Color.WHITE, true);
                rate.setBackground(Ui.roundRect(this, 0xAA000000, 5));
                rate.setPadding(Widgets.dp(5), Widgets.dp(2), Widgets.dp(5), Widgets.dp(2));
                FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.gravity = Gravity.TOP | Gravity.START;
                rlp.leftMargin = Widgets.dp(4);
                rlp.topMargin = Widgets.dp(4);
                pf.addView(rate, rlp);
            }
            if (it.inLibrary) {
                TextView ink = Widgets.tv(this, "✓ 已入库", 10, Color.WHITE, true);
                ink.setBackground(Ui.roundRect(this, 0xCC1F7A4D, 5));
                ink.setPadding(Widgets.dp(5), Widgets.dp(2), Widgets.dp(5), Widgets.dp(2));
                FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                ilp.gravity = Gravity.BOTTOM | Gravity.END;
                ilp.rightMargin = Widgets.dp(4);
                ilp.bottomMargin = Widgets.dp(4);
                pf.addView(ink, ilp);
            }
            cell.addView(pf, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ph));
            TextView tt = Widgets.tv(this, it.title, 12, Widgets.text(), true);
            tt.setMaxLines(2);
            tt.setEllipsize(TextUtils.TruncateAt.END);
            tt.setPadding(0, Widgets.dp(6), 0, Widgets.dp(2));
            cell.addView(tt);
            String sub = !isEmpty(it.year) ? it.year : (it.date != null && it.date.length() >= 4 ? it.date.substring(0, 4) : "");
            String src = "douban".equals(it.source) ? "豆瓣" : "TMDB";
            cell.addView(Widgets.tv(this, (sub.isEmpty() ? "" : sub + " · ") + src, 10.5f, Widgets.muted(), false));
            final String s2 = it.source, t2 = it.mediaType, id2 = String.valueOf(it.id);
            cell.setOnClickListener(v -> {
                Intent i2 = new Intent(DetailActivity.this, DetailActivity.class);
                i2.putExtra("source", s2);
                i2.putExtra("type", t2);
                i2.putExtra("id", id2);
                startActivity(i2);
            });
            row.addView(cell);
        }
        // fill trailing empty cells so existing cells keep equal width
        if (row != null) {
            int count = row.getChildCount();
            for (int i = count; i < 3; i++) {
                View filler = new View(this);
                filler.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
                row.addView(filler);
            }
        }
    }

    // ------------------------------------------------------------------
    // Resource sheet
    // ------------------------------------------------------------------
    private static boolean isEmpty(String s) {
        return s == null || s.trim().isEmpty();
    }

    private int tmdbId() {
        if (!"tmdb".equals(source)) return 0;
        return parseIntSafe(id);
    }

    private static int parseIntSafe(String s) {
        if (s == null) return 0;
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int seasonEpisodes(Models.Detail d, int season) {
        if (d == null) return 0;
        if (d.seasons != null) {
            for (Models.Season s : d.seasons) {
                if (s != null && s.number == season && s.episodes > 0) return s.episodes;
            }
        }
        return d.episodes;
    }

    private void openResourceSheet() {
        if (!core.canAdd()) {
            Ui.toast(this, "当前账号未开通「添加资源」权限，不能查找 / 转存资源");
            return;
        }
        if (detail == null) return;
        filterKind = "all";
        findResult = null;
        candUIs.clear();
        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(0xCC000000);
        overlay.setOnClickListener(v -> closeSheet());
        LinearLayout panel = Widgets.vbox(this);
        panel.setBackground(Widgets.cardBg(this, 18));
        panel.setClickable(true);
        LinearLayout head = Widgets.hbox(this);
        head.setPadding(Widgets.dp(14), Widgets.dp(12), Widgets.dp(8), Widgets.dp(10));
        LinearLayout headText = Widgets.vbox(this);
        headText.addView(Widgets.tv(this, "115 / 磁力 / 电驴资源 · " + detail.title, 15, Widgets.text(), true));
        TextView sub = Widgets.hint(this, (isEmpty(detail.year) ? "" : detail.year + " · ") + "同时列出 115 分享、磁力与电驴链接；仅点击复制 / 转存 / 115云下载 时取链接");
        sub.setPadding(0, Widgets.dp(2), 0, 0);
        headText.addView(sub);
        head.addView(headText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView close = Widgets.tapIcon(this, R.drawable.ic_close, Widgets.muted(), 20, 9);
        close.setOnClickListener(v -> closeSheet());
        head.addView(close);
        panel.addView(head);
        View line = new View(this);
        line.setBackgroundColor(Widgets.border());
        panel.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Widgets.dp(1))));
        sheetScroll = new ScrollView(this);
        sheetBody = Widgets.vbox(this);
        sheetBody.setPadding(Widgets.dp(14), Widgets.dp(10), Widgets.dp(14), Widgets.dp(18));
        sheetScroll.addView(sheetBody);
        panel.addView(sheetScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        plp.topMargin = Widgets.dp(46);
        overlay.addView(panel, plp);
        root.addView(overlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        sheetOverlay = overlay;
        showSheetLoading("正在通过 Cue 网关检索磁力资源…", "只调用 /v1/search 列出候选，不在查找阶段解析真实磁力");
        runFind();
    }

    private void closeSheet() {
        if (sheetOverlay != null) {
            root.removeView(sheetOverlay);
            sheetOverlay = null;
            sheetBody = null;
            sheetScroll = null;
            candUIs.clear();
        }
    }

    private void showSheetLoading(String title, String desc) {
        if (sheetBody == null) return;
        sheetBody.removeAllViews();
        LinearLayout box = Widgets.vbox(this);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(0, Widgets.dp(48), 0, Widgets.dp(24));
        android.widget.ProgressBar pb = new android.widget.ProgressBar(this);
        box.addView(pb);
        TextView t = Widgets.tv(this, title, 14, Widgets.text(), true);
        t.setPadding(0, Widgets.dp(14), 0, Widgets.dp(4));
        box.addView(t);
        box.addView(Widgets.hint(this, desc));
        sheetBody.addView(box);
    }

    private void showSheetError(String message) {
        if (sheetBody == null) return;
        sheetBody.removeAllViews();
        boolean needKey = message.matches(".*(API Key|Cue|网关).*");
        LinearLayout box = Widgets.vbox(this);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(0, Widgets.dp(44), 0, Widgets.dp(24));
        box.addView(Widgets.icon(this, R.drawable.ic_film, Widgets.DANGER, 40));
        TextView t = Widgets.tv(this, "检索失败", 15, Widgets.text(), true);
        t.setPadding(0, Widgets.dp(12), 0, Widgets.dp(6));
        box.addView(t);
        TextView m = Widgets.tv(this, message, 12.5f, Widgets.muted(), false);
        m.setGravity(Gravity.CENTER);
        box.addView(m);
        LinearLayout btns = Widgets.hbox(this);
        btns.setGravity(Gravity.CENTER);
        btns.setPadding(0, Widgets.dp(14), 0, 0);
        if (needKey) {
            MaterialButton go = Widgets.btn(this, "去配置 Cue 网关", true, v -> openSettingsTab("cue"));
            LinearLayout.LayoutParams lp = Widgets.wrapWrap();
            lp.rightMargin = Widgets.dp(8);
            go.setLayoutParams(lp);
            btns.addView(go);
        }
        btns.addView(Widgets.btn(this, "重试", !needKey, v -> {
            showSheetLoading("正在通过 Cue 网关检索磁力资源…", "只调用 /v1/search 列出候选，不在查找阶段解析真实磁力");
            runFind();
        }));
        if (!needKey) {
            MaterialButton chk = Widgets.btn(this, "检查设置", false, v -> openSettingsTab("cue"));
            LinearLayout.LayoutParams lp = Widgets.wrapWrap();
            lp.leftMargin = Widgets.dp(8);
            chk.setLayoutParams(lp);
            btns.addView(chk);
        }
        box.addView(btns);
        sheetBody.addView(box);
    }

    private void runFind() {
        Models.Detail d = detail;
        if (d == null) return;
        final Models.FindResourcesRequest req = new Models.FindResourcesRequest(
                d.title == null ? "" : d.title, d.originalTitle == null ? "" : d.originalTitle,
                parseIntSafe(d.year != null ? d.year : (d.date != null && d.date.length() >= 4 ? d.date.substring(0, 4) : "")),
                tmdbId(), d.mediaType == null || d.mediaType.isEmpty() ? "movie" : d.mediaType);
        req.season = "tv".equals(req.mediaType) ? 1 : 0;
        req.sourceName = "tmdb".equals(d.source) ? "tmdb" : "local";
        core.async(() -> core.meta.findResources(req), new Core.Cb<Models.FindResult>() {
            @Override
            public void ok(Models.FindResult r) {
                if (!alive || sheetOverlay == null) return;
                findResult = r == null ? new Models.FindResult() : r;
                filterKind = "all";
                renderSheet();
                if (sheetScroll != null) sheetScroll.post(() -> sheetScroll.scrollTo(0, 0));
            }

            @Override
            public void fail(ApiException e) {
                if (!alive || sheetOverlay == null) return;
                showSheetError(Ui.errText(e));
            }
        });
    }

    private static String quotaText(Models.FindResult res) {
        Models.RequestStats rq = res == null || res.requests == null ? new Models.RequestStats() : res.requests;
        if (res != null && res.cached) return "缓存命中 · 本次查询 Cue 网关 0 次（结果 5 分钟内复用）";
        int used = rq.total();
        String s = "本次查询 Cue 网关 " + used + " 次：搜索 " + rq.search + " · 资源列表 " + rq.resources + " · 解析磁力 " + rq.access;
        if (rq.login > 0) s += " · 登录 " + rq.login;
        return s;
    }

    private TextView sheetBadge(String text, int fg, int bg) {
        TextView t = Widgets.tv(this, text, 11, fg, false);
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(Widgets.dp(7));
        d.setColor(bg);
        t.setBackground(d);
        t.setPadding(Widgets.dp(7), Widgets.dp(4), Widgets.dp(7), Widgets.dp(4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = Widgets.dp(5);
        lp.bottomMargin = Widgets.dp(5);
        t.setLayoutParams(lp);
        return t;
    }

    private TextView neutralBadge(String text) {
        return sheetBadge(text, Widgets.text(), Widgets.panel2());
    }

    private TextView accentBadge(String text) {
        return sheetBadge(text, Widgets.accent(), Ui.alpha(Widgets.accent(), 0.16f));
    }

    private TextView okBadge(String text) {
        return sheetBadge(text, Widgets.OK, Ui.alpha(Widgets.OK, 0.16f));
    }

    private TextView warnBadge(String text) {
        return sheetBadge(text, Widgets.WARN, Ui.alpha(Widgets.WARN, 0.16f));
    }

    private TextView blueBadge(String text) {
        return sheetBadge(text, 0xFF6EA8FF, 0x264C9AFF);
    }

    private void renderSheet() {
        if (sheetBody == null) return;
        sheetBody.removeAllViews();
        candUIs.clear();
        Models.FindResult res = findResult;
        List<Models.Candidate> cands = res == null || res.candidates == null ? new ArrayList<>() : res.candidates;
        if (cands.isEmpty()) {
            LinearLayout box = Widgets.vbox(this);
            box.setGravity(Gravity.CENTER_HORIZONTAL);
            box.setPadding(0, Widgets.dp(42), 0, Widgets.dp(20));
            box.addView(Widgets.icon(this, R.drawable.ic_search, Widgets.muted(), 40));
            TextView t = Widgets.tv(this, "Cue 网关未收录该片", 15, Widgets.text(), true);
            t.setPadding(0, Widgets.dp(12), 0, Widgets.dp(6));
            box.addView(t);
            TextView m = Widgets.tv(this, "已按片名与年份在 Cue 网关检索，没有找到匹配磁力资源。可以稍后重试，或检查自定义网关配置。", 12.5f, Widgets.muted(), false);
            m.setGravity(Gravity.CENTER);
            box.addView(m);
            MaterialButton open = Widgets.btn(this, "检查 Cue 网关设置", false, v -> openSettingsTab("cue"));
            LinearLayout.LayoutParams olp = Widgets.wrapWrap();
            olp.topMargin = Widgets.dp(14);
            open.setLayoutParams(olp);
            box.addView(open);
            sheetBody.addView(box);
            return;
        }
        int sum115 = 0, sumMag = 0, sumEd2k = 0;
        for (Models.Candidate c : cands) {
            sum115 += c.total115;
            sumMag += c.totalMagnet;
            sumEd2k += c.totalEd2k;
        }
        Widgets.Flow summary = new Widgets.Flow(this);
        summary.addView(accentBadge("命中 " + cands.size() + " 个条目"));
        summary.addView(sheetBadge("115 分享 " + sum115, sum115 > 0 ? Widgets.OK : Widgets.muted(), sum115 > 0 ? Ui.alpha(Widgets.OK, 0.16f) : Widgets.panel2()));
        summary.addView(sheetBadge("磁力 " + sumMag, sumMag > 0 ? Widgets.WARN : Widgets.muted(), sumMag > 0 ? Ui.alpha(Widgets.WARN, 0.16f) : Widgets.panel2()));
        summary.addView(sheetBadge("电驴 " + sumEd2k, sumEd2k > 0 ? Widgets.WARN : Widgets.muted(), sumEd2k > 0 ? Ui.alpha(Widgets.WARN, 0.16f) : Widgets.panel2()));
        summary.addView(neutralBadge("配额 " + quotaText(res)));
        sheetBody.addView(summary);

        // filter chips
        LinearLayout chipRow = Widgets.hbox(this);
        int total = sum115 + sumMag + sumEd2k;
        addFilterChip(chipRow, "all", "全部 (" + total + ")");
        addFilterChip(chipRow, "115", "仅 115 (" + sum115 + ")");
        addFilterChip(chipRow, "magnet", "仅磁力 (" + sumMag + ")");
        addFilterChip(chipRow, "ed2k", "仅电驴 (" + sumEd2k + ")");
        addFilterChip(chipRow, "cloud", "云下载 (" + (sumMag + sumEd2k) + ")");
        HorizontalScrollView hs = Widgets.hscroll(this, chipRow);
        sheetBody.addView(hs);
        TextView note = Widgets.hint(this, "防风控：查找 0 次取链接，已取链接缓存 30 分钟；先复制再转存不重复取链接");
        note.setPadding(0, Widgets.dp(2), 0, Widgets.dp(10));
        sheetBody.addView(note);

        for (Models.Candidate c : cands) {
            sheetBody.addView(buildCandidate(c));
        }
    }

    private void addFilterChip(LinearLayout row, String kind, String label) {
        boolean on = kind.equals(filterKind);
        TextView chip = Widgets.chip(this, label, on, v -> {
            if (kind.equals(filterKind)) return;
            filterKind = kind;
            renderSheet();
            if (sheetScroll != null) sheetScroll.post(() -> sheetScroll.scrollTo(0, 0));
        });
        row.addView(chip);
    }

    private View buildCandidate(Models.Candidate c) {
        Models.CueMovie m = c.movie == null ? new Models.CueMovie() : c.movie;
        LinearLayout card = Widgets.vbox(this);
        card.setBackground(Widgets.cardBg(this, 12));
        card.setPadding(Widgets.dp(10), Widgets.dp(10), Widgets.dp(10), Widgets.dp(4));
        LinearLayout.LayoutParams clp = Widgets.matchWrap();
        clp.bottomMargin = Widgets.dp(10);
        card.setLayoutParams(clp);
        CandUI cu = new CandUI();
        cu.card = card;
        LinearLayout head = Widgets.hbox(this);
        head.setGravity(Gravity.TOP);
        if (!isEmpty(m.cover)) {
            ImageView cover = new ImageView(this);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.setBackgroundResource(R.drawable.bg_poster_placeholder);
            cover.setClipToOutline(true);
            Ui.loadImage(cover, m.cover);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(Widgets.dp(46), Widgets.dp(66));
            cl.rightMargin = Widgets.dp(10);
            head.addView(cover, cl);
        }
        LinearLayout main = Widgets.vbox(this);
        String t = m.title == null ? "" : m.title;
        TextView tvTitle = Widgets.tv(this, t + (m.releaseYear > 0 ? " (" + m.releaseYear + ")" : ""), 13.5f, Widgets.text(), true);
        tvTitle.setMaxLines(2);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        main.addView(tvTitle);
        StringBuilder sb = new StringBuilder();
        sb.append("Cue 网关 #").append(m.id);
        if (!isEmpty(m.movieTypeDisplay)) sb.append(" · ").append(m.movieTypeDisplay);
        if (!isEmpty(m.region)) sb.append(" · ").append(m.region);
        sb.append(" · 匹配度 ").append(Math.round(c.score));
        TextView tvSub = Widgets.tv(this, sb.toString(), 11.5f, Widgets.muted(), false);
        tvSub.setPadding(0, Widgets.dp(2), 0, 0);
        main.addView(tvSub);
        head.addView(main, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        int ct = c.total115 + c.totalMagnet + c.totalEd2k;
        TextView count = sheetBadge(ct > 0 ? c.total115 + " 个115 · " + c.totalMagnet + " 磁力 · " + c.totalEd2k + " 电驴" : (c.checked ? "无可用资源" : "未查询"),
                ct > 0 ? Widgets.accent() : Widgets.muted(), ct > 0 ? Ui.alpha(Widgets.accent(), 0.16f) : Widgets.panel2());
        LinearLayout.LayoutParams cntLp = Widgets.wrapWrap();
        cntLp.leftMargin = Widgets.dp(6);
        count.setLayoutParams(cntLp);
        head.addView(count);
        card.addView(head);
        LinearLayout bodyBox = Widgets.vbox(this);
        bodyBox.setPadding(0, Widgets.dp(8), 0, 0);
        card.addView(bodyBox);
        if (!c.checked) {
            bodyBox.addView(noteText("本次未查询该条目的资源列表（每次查找只查询匹配度最高的一条，以节省 Cue 网关查询）"));
        } else if (c.resources == null || c.resources.isEmpty()) {
            bodyBox.addView(noteText("该条目下暂无磁力资源"));
        } else {
            for (Models.Resource r : c.resources) {
                if (r == null) continue;
                ResUI ru = buildResource(c, r);
                cu.resUIs.add(ru);
                bodyBox.addView(ru.box);
            }
        }
        candUIs.add(cu);
        // apply current filter
        if (!cu.resUIs.isEmpty()) {
            int vis = 0;
            for (ResUI ru : cu.resUIs) {
                boolean show = matchesFilter(ru.kind);
                ru.box.setVisibility(show ? View.VISIBLE : View.GONE);
                if (show) vis++;
            }
            card.setVisibility(vis > 0 ? View.VISIBLE : View.GONE);
        }
        return card;
    }

    private boolean matchesFilter(String kind) {
        if ("all".equals(filterKind)) return true;
        if ("cloud".equals(filterKind)) return "magnet".equals(kind) || "ed2k".equals(kind);
        return filterKind.equals(kind);
    }

    private TextView noteText(String s) {
        TextView t = Widgets.tv(this, s, 12, Widgets.muted(), false);
        t.setPadding(0, Widgets.dp(4), 0, Widgets.dp(8));
        t.setLineSpacing(0, 1.3f);
        return t;
    }

    private ResUI buildResource(Models.Candidate c, Models.Resource r) {
        ResUI ui = new ResUI();
        ui.r = r;
        ui.c = c;
        String kind = r.kind();
        ui.kind = kind;
        boolean cloud = !"115".equals(kind);
        LinearLayout box = Widgets.vbox(this);
        box.setBackground(Ui.roundRectStroke(this, Widgets.panel2(), Widgets.border(), 10, 1));
        box.setPadding(Widgets.dp(10), Widgets.dp(8), Widgets.dp(10), Widgets.dp(8));
        LinearLayout.LayoutParams blp = Widgets.matchWrap();
        blp.bottomMargin = Widgets.dp(8);
        box.setLayoutParams(blp);
        ui.box = box;

        Widgets.Flow tags = new Widgets.Flow(this);
        String kindLabel = "magnet".equals(kind) ? "磁力链接" : "ed2k".equals(kind) ? "电驴链接" : "115 网盘";
        tags.addView(cloud ? warnBadge(kindLabel) : accentBadge(kindLabel));
        Models.PriorityInfo p = r.priority;
        if (p != null) {
            List<String> pBits = new ArrayList<>();
            if (!isEmpty(p.resolution)) pBits.add(p.resolution);
            if (!isEmpty(p.disc)) pBits.add(p.disc);
            if (!isEmpty(p.format)) pBits.add(p.format);
            if (!isEmpty(p.audio)) pBits.add(p.audio);
            if (!pBits.isEmpty()) tags.addView(blueBadge(Fmt.joinNonEmpty(" · ", pBits)));
        }
        if (!isEmpty(r.resourceTypeDisplay)) tags.addView(neutralBadge(r.resourceTypeDisplay));
        if (!isEmpty(r.fileSize)) tags.addView(neutralBadge(r.fileSize));
        tags.addView(blueBadge("匹配度 " + Math.round(c.score)));
        if (r.inLibrary) tags.addView(okBadge("✓ " + (r.inLibraryExact ? "已入库" : "本片已入库")));
        box.addView(tags);

        String desc = !isEmpty(r.description) ? r.description
                : "ed2k".equals(kind) ? "电驴 eD2k 资源，可推送 115 云下载" : cloud ? "磁力资源" : "115 分享资源";
        TextView tvDesc = Widgets.tv(this, desc, 12.5f, Widgets.text(), false);
        tvDesc.setPadding(0, Widgets.dp(2), 0, Widgets.dp(2));
        box.addView(tvDesc);

        List<String> metaBits = new ArrayList<>();
        if (!isEmpty(r.addedAt)) metaBits.add("收录 " + Fmt.fmtDate(r.addedAt));
        if (!isEmpty(r.addedBy)) metaBits.add("by " + r.addedBy);
        if (!isEmpty(r.extractionCode)) metaBits.add("提取码 " + r.extractionCode);
        if (!metaBits.isEmpty()) {
            TextView meta = Widgets.tv(this, Fmt.joinNonEmpty(" · ", metaBits), 11, Widgets.muted(), false);
            meta.setPadding(0, Widgets.dp(2), 0, Widgets.dp(2));
            box.addView(meta);
        }

        if (r.inLibrary) {
            String inlibNote = isEmpty(r.inLibraryNote) ? "该影片已在影视库中，多版本会自动合并，可在播放页切换" : r.inLibraryNote;
            TextView tip = Widgets.tv(this, "✓ " + inlibNote, 11.5f, Widgets.OK, false);
            tip.setPadding(0, Widgets.dp(4), 0, Widgets.dp(2));
            box.addView(tip);
        }

        TextView linkView = Widgets.tv(this, isEmpty(r.shareLink) ? "磁力待解析 · 点击按钮时才向 Cue 网关申请" : r.shareLink, 11.5f, Widgets.muted(), false);
        linkView.setPadding(0, Widgets.dp(6), 0, Widgets.dp(6));
        linkView.setTextIsSelectable(true);
        box.addView(linkView);
        ui.linkView = linkView;

        LinearLayout acts = Widgets.hbox(this);
        if (core.canAdd()) {
            String copyLabel = "magnet".equals(kind) ? "复制磁力" : "ed2k".equals(kind) ? "复制电驴" : "复制";
            MaterialButton copy = Widgets.btn(this, copyLabel, false, v -> onCopy(ui));
            LinearLayout.LayoutParams crlp = Widgets.wrapWrap();
            crlp.rightMargin = Widgets.dp(8);
            copy.setLayoutParams(crlp);
            acts.addView(copy);
            ui.copyBtn = copy;
            MaterialButton act = Widgets.btn(this, cloud ? "115云下载" : "转存并播放", true, v -> {
                if (cloud) {
                    confirmInLib(ui, true, () -> doOfflinePush(ui));
                } else {
                    confirmInLib(ui, false, () -> doTransfer(ui));
                }
            });
            acts.addView(act);
            ui.actionBtn = act;
        } else {
            acts.addView(Widgets.hint(this, "当前账号未开通「添加资源」权限，仅可浏览"));
        }
        box.addView(acts);
        return ui;
    }

    private void confirmInLib(ResUI ui, boolean offline, Runnable go) {
        if (!ui.r.inLibrary) {
            go.run();
            return;
        }
        String note = isEmpty(ui.r.inLibraryNote) ? "该影片已在影视库中" : ui.r.inLibraryNote;
        String title = offline ? "避免重复推送云下载" : "避免重复转存";
        String msg = offline ? note + "。确定仍要继续推送云下载吗？" : note + "。重复转存会占用网盘空间，确定仍要继续吗？";
        new AlertDialog.Builder(this).setTitle(title).setMessage(msg).setNegativeButton("取消", null)
                .setPositiveButton(offline ? "继续推送" : "仍要转存", (d, w) -> go.run()).show();
    }

    private void copyText(String s) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("MetaStream", s));
        } catch (RuntimeException ignored) {
        }
    }

    private void onCopy(ResUI ui) {
        if (ui.copying) return;
        final boolean cloud = !"115".equals(ui.kind);
        String link = ui.r.shareLink == null ? "" : ui.r.shareLink.trim();
        if (cloud) {
            String low = link.toLowerCase(Locale.ROOT);
            if (!low.startsWith("magnet:") && !low.startsWith("ed2k://")) link = "";
        }
        if (!link.isEmpty()) {
            copyText(link);
            Ui.toast(this, cloud ? "云下载链接已复制" : "分享链接已复制");
            return;
        }
        ui.copying = true;
        final MaterialButton btn = ui.copyBtn;
        final String old = btn == null ? "" : btn.getText().toString();
        if (btn != null) {
            btn.setEnabled(false);
            btn.setText("获取中…");
        }
        final int rid = ui.r.id;
        core.async(() -> core.meta.resourceLink(rid), new Core.Cb<Models.LinkResponse>() {
            @Override
            public void ok(Models.LinkResponse r) {
                ui.copying = false;
                if (btn != null) {
                    btn.setEnabled(true);
                    btn.setText(old);
                }
                if (r == null || r.link == null || r.link.trim().isEmpty()) {
                    Ui.toast(DetailActivity.this, "Cue 网关未返回有效磁力链接");
                    return;
                }
                ui.r.shareLink = r.link;
                if (!isEmpty(r.extractionCode)) ui.r.extractionCode = r.extractionCode;
                if (ui.linkView != null) ui.linkView.setText(r.link);
                copyText(r.link);
                Ui.toast(DetailActivity.this, (cloud ? "云下载链接已复制" : "分享链接已复制") + (r.access > 0 ? "（本次取链接 " + r.access + " 次）" : ""));
            }

            @Override
            public void fail(ApiException e) {
                ui.copying = false;
                if (btn != null) {
                    btn.setEnabled(true);
                    btn.setText(old);
                }
                Ui.toast(DetailActivity.this, Ui.errText(e));
            }
        });
    }

    private Models.TransferRequest transferPayload(Models.Resource r, String link, String code) {
        Models.Detail d = detail;
        Models.TransferRequest req = new Models.TransferRequest();
        req.shareLink = link == null ? "" : link;
        req.receiveCode = code == null ? "" : code;
        req.title = d.title == null ? "" : d.title;
        req.poster = d.poster == null ? "" : d.poster;
        req.backdrop = d.backdrop == null ? "" : d.backdrop;
        req.mediaType = d.mediaType == null || d.mediaType.isEmpty() ? "movie" : d.mediaType;
        req.tmdbId = "tmdb".equals(d.source) ? parseIntSafe(d.id) : 0;
        req.season = "tv".equals(req.mediaType) ? 1 : 0;
        req.episode = 0;
        req.totalEpisodes = "tv".equals(req.mediaType) ? seasonEpisodes(d, req.season) : 0;
        req.sourceName = "tmdb".equals(d.source) ? "tmdb" : "local";
        req.resourceId = r.id;
        req.resourceDesc = r.description == null ? "" : r.description;
        req.originalTitle = d.originalTitle == null ? "" : d.originalTitle;
        req.overview = d.overview == null ? "" : d.overview;
        req.year = parseIntSafe(d.year);
        req.releaseDate = d.date == null ? "" : d.date;
        req.runtime = d.runtime;
        req.genres = d.genres == null ? new ArrayList<>() : d.genres;
        req.countries = d.countries == null ? new ArrayList<>() : d.countries;
        req.genreIds = d.genreIds == null ? new ArrayList<>() : d.genreIds;
        req.originCountry = d.originCountry == null ? new ArrayList<>() : d.originCountry;
        req.originalLanguage = d.originalLanguage == null ? "" : d.originalLanguage;
        req.vote = d.vote;
        req.voteCount = d.voteCount;
        req.popularity = d.popularity;
        return req;
    }

    private void doTransfer(final ResUI ui) {
        if (ui.busy || ui.actionBtn == null) return;
        ui.busy = true;
        final MaterialButton btn = ui.actionBtn;
        final String old = btn.getText().toString();
        String link = ui.r.shareLink == null ? "" : ui.r.shareLink.trim();
        btn.setEnabled(false);
        btn.setText(link.isEmpty() ? "取链接并转存中…" : "转存中…");
        final Models.TransferRequest req = transferPayload(ui.r, link, ui.r.extractionCode);
        core.async(() -> core.meta.transfer(req), new Core.Cb<Models.TransferResponse>() {
            @Override
            public void ok(Models.TransferResponse r) {
                ui.busy = false;
                btn.setEnabled(true);
                btn.setText(old);
                if (r == null) {
                    Ui.toast(DetailActivity.this, "转存失败");
                    return;
                }
                if (r.skipped) {
                    new AlertDialog.Builder(DetailActivity.this).setTitle("已跳过转存")
                            .setMessage(isEmpty(r.message) ? "分享内没有与当前影片精确匹配的资源，已跳过保存。" : r.message)
                            .setPositiveButton("知道了", null).show();
                    return;
                }
                showTransferResult(r);
            }

            @Override
            public void fail(ApiException e) {
                ui.busy = false;
                btn.setEnabled(true);
                btn.setText(old);
                Ui.toast(DetailActivity.this, Ui.errText(e));
            }
        });
    }

    private void doOfflinePush(final ResUI ui) {
        if (ui.busy || ui.actionBtn == null) return;
        ui.busy = true;
        final MaterialButton btn = ui.actionBtn;
        final String old = btn.getText().toString();
        btn.setEnabled(false);
        btn.setText("推送云下载中…");
        String lk = ui.r.shareLink == null ? "" : ui.r.shareLink.trim();
        String low = lk.toLowerCase(Locale.ROOT);
        Models.TransferRequest req = transferPayload(ui.r, lk, ui.r.extractionCode);
        req.magnet = low.startsWith("magnet:") ? lk : "";
        req.link = low.startsWith("ed2k://") ? lk : "";
        core.async(() -> core.meta.offlinePush(req), new Core.Cb<Models.TransferResponse>() {
            @Override
            public void ok(Models.TransferResponse r) {
                ui.busy = false;
                btn.setEnabled(true);
                btn.setText(old);
                if (r == null) {
                    Ui.toast(DetailActivity.this, "115 云下载推送失败");
                    return;
                }
                if (r.completed) showTransferResult(r);
                else showOfflinePushed(r);
            }

            @Override
            public void fail(ApiException e) {
                ui.busy = false;
                btn.setEnabled(true);
                btn.setText(old);
                Ui.toast(DetailActivity.this, Ui.errText(e));
            }
        });
    }

    private String mountName() {
        Models.Bootstrap b = core.boot;
        return b == null || isEmpty(b.mount) ? "MetaStream" : b.mount;
    }

    private void showOfflinePushed(Models.TransferResponse res) {
        String dir = !isEmpty(res.panPath) ? res.panPath : "/" + mountName() + "/" + (res.folder == null ? "" : res.folder);
        String msg = (isEmpty(res.message) ? "磁力已提交离线下载。" : res.message)
                + "\n\n目标目录：" + dir
                + "\n\n后台会持续自动跟踪（重启不丢失、不受 20 分钟限制），115 云下载完成后自动入库并生成 STRM。非秒下资源也可在 115 云下载查看进度。";
        new AlertDialog.Builder(this).setTitle("已推送到 115 云下载").setMessage(msg)
                .setPositiveButton("知道了", null).show();
    }

    private void showTransferResult(final Models.TransferResponse res) {
        closeModal();
        List<Models.TransferItem> items = res.items == null ? new ArrayList<>() : res.items;
        final FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(0xCC000000);
        overlay.setOnClickListener(v -> closeModal());
        LinearLayout panel = Widgets.vbox(this);
        panel.setBackground(Widgets.cardBg(this, 18));
        panel.setClickable(true);
        LinearLayout head = Widgets.hbox(this);
        head.setPadding(Widgets.dp(14), Widgets.dp(14), Widgets.dp(8), Widgets.dp(10));
        TextView okIco = Widgets.tv(this, "✓", 18, Widgets.OK, true);
        okIco.setGravity(Gravity.CENTER);
        okIco.setBackground(Ui.circle(Ui.alpha(Widgets.OK, 0.18f)));
        head.addView(okIco, new LinearLayout.LayoutParams(Widgets.dp(34), Widgets.dp(34)));
        LinearLayout ht = Widgets.vbox(this);
        LinearLayout.LayoutParams htlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        htlp.leftMargin = Widgets.dp(10);
        ht.setLayoutParams(htlp);
        ht.addView(Widgets.tv(this, "转存成功 · 已生成 STRM", 15, Widgets.text(), true));
        String dir = !isEmpty(res.panPath) ? res.panPath : "/" + mountName() + "/" + (res.folder == null ? "" : res.folder);
        String sub = "115 目录 " + dir + " · " + items.size() + " 个视频文件";
        if (res.seriesTotal > 0) {
            int cov = res.seriesCovered == null ? 0 : res.seriesCovered.size();
            sub += " · 已覆盖 " + cov + "/" + res.seriesTotal + " 集";
            if (res.missing != null && !res.missing.isEmpty()) {
                StringBuilder ms = new StringBuilder();
                for (int i = 0; i < res.missing.size() && i < 12; i++) {
                    if (i > 0) ms.append(",");
                    ms.append(res.missing.get(i));
                }
                if (res.missing.size() > 12) ms.append("…");
                sub += " · 待补 " + ms;
            }
        }
        TextView subTv = Widgets.hint(this, sub);
        subTv.setPadding(0, Widgets.dp(2), 0, 0);
        ht.addView(subTv);
        head.addView(ht);
        ImageView close = Widgets.tapIcon(this, R.drawable.ic_close, Widgets.muted(), 20, 9);
        close.setOnClickListener(v -> closeModal());
        head.addView(close);
        panel.addView(head);
        View line = new View(this);
        line.setBackgroundColor(Widgets.border());
        panel.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Widgets.dp(1))));
        ScrollView sv = new ScrollView(this);
        LinearLayout list = Widgets.vbox(this);
        list.setPadding(Widgets.dp(14), Widgets.dp(10), Widgets.dp(14), Widgets.dp(10));
        if (items.isEmpty()) {
            list.addView(Widgets.hint(this, "转存完成，但分享中未发现可播放的视频文件。"));
        } else {
            for (Models.TransferItem it : items) {
                LinearLayout row = Widgets.hbox(this);
                row.setGravity(Gravity.TOP);
                row.setPadding(0, Widgets.dp(6), 0, Widgets.dp(8));
                LinearLayout main = Widgets.vbox(this);
                TextView fn = Widgets.tv(this, it.fileName, 12.5f, Widgets.text(), true);
                fn.setMaxLines(2);
                fn.setEllipsize(TextUtils.TruncateAt.END);
                main.addView(fn);
                StringBuilder sb = new StringBuilder(Fmt.fmtSize(it.size));
                if (it.season > 0 || it.episode > 0) {
                    sb.append(String.format(Locale.US, " · S%02dE%02d", it.season, it.episode));
                }
                TextView s2 = Widgets.tv(this, sb.toString(), 11, Widgets.muted(), false);
                s2.setPadding(0, Widgets.dp(2), 0, 0);
                main.addView(s2);
                LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                mlp.rightMargin = Widgets.dp(8);
                row.addView(main, mlp);
                final String pid = it.id;
                row.addView(Widgets.btn(this, "播放", true, v -> {
                    closeModal();
                    closeSheet();
                    MainActivity.play(DetailActivity.this, pid);
                }));
                list.addView(row);
            }
        }
        sv.addView(list);
        panel.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout foot = Widgets.hbox(this);
        foot.setPadding(Widgets.dp(14), Widgets.dp(10), Widgets.dp(14), Widgets.dp(14));
        MaterialButton later = Widgets.btn(this, "稍后再看", false, v -> closeModal());
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        llp.rightMargin = Widgets.dp(8);
        later.setLayoutParams(llp);
        foot.addView(later);
        if (!items.isEmpty()) {
            final String firstId = items.get(0).id;
            MaterialButton go = Widgets.btn(this, "立即播放", true, v -> {
                closeModal();
                closeSheet();
                MainActivity.play(DetailActivity.this, firstId);
            });
            go.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            foot.addView(go);
        }
        panel.addView(foot);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        plp.topMargin = Widgets.dp(76);
        overlay.addView(panel, plp);
        root.addView(overlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        modalOverlay = overlay;
    }

    private void closeModal() {
        if (modalOverlay != null) {
            root.removeView(modalOverlay);
            modalOverlay = null;
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------
    private void openSettingsTab(String tab) {
        SettingsFragment.pendingTab = tab;
        Intent it = new Intent(this, MainActivity.class);
        it.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        it.putExtra("tab", "settings");
        startActivity(it);
        finish();
    }

    private View emptyView(String title, String msg, String btnText, View.OnClickListener click) {
        LinearLayout box = Widgets.vbox(this);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(Widgets.dp(24), Widgets.dp(60), Widgets.dp(24), Widgets.dp(24));
        ImageView ic = Widgets.icon(this, R.drawable.ic_film, Widgets.muted(), 44);
        box.addView(ic);
        TextView t = Widgets.tv(this, title, 16, Widgets.text(), true);
        t.setPadding(0, Widgets.dp(12), 0, Widgets.dp(6));
        box.addView(t);
        TextView m = Widgets.tv(this, msg, 13, Widgets.muted(), false);
        m.setGravity(Gravity.CENTER);
        box.addView(m);
        MaterialButton b = Widgets.btn(this, btnText, true, click);
        LinearLayout.LayoutParams lp = Widgets.wrapWrap();
        lp.topMargin = Widgets.dp(14);
        b.setLayoutParams(lp);
        box.addView(b);
        return box;
    }

    @Override
    public void onBackPressed() {
        if (modalOverlay != null) {
            closeModal();
            return;
        }
        if (sheetOverlay != null) {
            closeSheet();
            return;
        }
        super.onBackPressed();
    }
}
