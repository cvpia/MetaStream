package app.metastream.tv;

import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import app.metastream.core.Core;
import app.metastream.core.Fmt;
import app.metastream.core.Models;
import app.metastream.core.R;
import app.metastream.core.Ui;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Native Android TV detail screen: remote-friendly hero info, cast, seasons, similar titles,
 * and the full 115 / magnet / ed2k resource panel (lazy link resolution, copy, transfer & play,
 * 115 cloud download) with a transfer-result overlay.
 */
public class TvDetailActivity extends AppCompatActivity {
    private Core core;
    private String source = "tmdb";
    private String type = "movie";
    private String id = "";
    private boolean alive = true;
    private String appliedThemeKey;

    private FrameLayout root;
    private LinearLayout topBar;
    private LinearLayout contentBox;
    private Models.Detail detail;
    private TextView findBtn;

    // resource sheet
    private FrameLayout sheetOverlay;
    private LinearLayout filterHost;
    private ScrollView sheetScroll;
    private LinearLayout sheetBody;
    private Models.FindResult findResult;
    private String filterKind = "all";
    private final Map<String, TextView> filterChips = new LinkedHashMap<>();
    private final List<CandUI> candUIs = new ArrayList<>();

    // transfer result modal
    private FrameLayout modalOverlay;

    private static class ResUI {
        Models.Resource r;
        Models.Candidate c;
        String kind = "115";
        String copyLabel = "复制";
        String actionLabel = "转存并播放";
        TextView linkView;
        TextView copyBtn;
        TextView actionBtn;
        LinearLayout box;
        boolean busy;
        boolean copying;
    }

    private static class CandUI {
        View card;
        final List<ResUI> resUIs = new ArrayList<>();
    }

    private static String safe(String s, String def) {
        return s == null || s.isEmpty() ? def : s;
    }

    private static boolean isEmpty(String s) {
        return s == null || s.trim().isEmpty();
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

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        core = Core.get();
        source = safe(getIntent().getStringExtra("source"), "tmdb");
        type = safe(getIntent().getStringExtra("type"), "movie");
        id = safe(getIntent().getStringExtra("id"), "");
        Ui.enterImmersive(this);
        TvUi.applyTheme();
        appliedThemeKey = TvUi.themeKey();
        root = new FrameLayout(this);
        TvUi.applyRootBg(root);
        setContentView(root);
        buildShell();
        loadDetail();
    }

    @Override
    protected void onResume() {
        super.onResume();
        TvUi.applyTheme();
        if (appliedThemeKey != null && !appliedThemeKey.equals(TvUi.themeKey())) recreate();
    }

    @Override
    protected void onDestroy() {
        alive = false;
        super.onDestroy();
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

    // ------------------------------------------------------------------
    // Shell & detail loading
    // ------------------------------------------------------------------
    private void buildShell() {
        LinearLayout col = TvUi.vbox(this);
        topBar = TvUi.hbox(this);
        topBar.setPadding(TvUi.dp(28), TvUi.dp(14), TvUi.dp(28), TvUi.dp(4));
        TextView back = TvUi.btn(this, "← 返回", false, v -> finish());
        back.setTextSize(14);
        back.setMinHeight(TvUi.dp(40));
        topBar.addView(back);
        TextView crumb = TvUi.tv(this, "影片详情", 15, TvUi.MUTED, false);
        LinearLayout.LayoutParams clp = TvUi.wrapWrap();
        clp.leftMargin = TvUi.dp(14);
        crumb.setLayoutParams(clp);
        topBar.addView(crumb);
        col.addView(topBar, TvUi.matchWrap());

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        contentBox = TvUi.vbox(this);
        contentBox.setPadding(TvUi.dp(32), TvUi.dp(6), TvUi.dp(32), TvUi.dp(34));
        sv.addView(contentBox, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        col.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void blockBackground(boolean block) {
        int mode = block ? ViewGroup.FOCUS_BLOCK_DESCENDANTS : ViewGroup.FOCUS_BEFORE_DESCENDANTS;
        if (topBar != null) topBar.setDescendantFocusability(mode);
        if (contentBox != null) contentBox.setDescendantFocusability(mode);
    }

    private void loadDetail() {
        contentBox.removeAllViews();
        if (id.isEmpty()) {
            contentBox.addView(errorBox("参数缺失", "缺少影片 ID", false, null));
            return;
        }
        LinearLayout loading = TvUi.vbox(this);
        loading.setGravity(Gravity.CENTER_HORIZONTAL);
        loading.setPadding(0, TvUi.dp(80), 0, TvUi.dp(30));
        ProgressBar pb = new ProgressBar(this);
        pb.setIndeterminateTintList(ColorStateList.valueOf(TvUi.accent()));
        loading.addView(pb, new LinearLayout.LayoutParams(TvUi.dp(38), TvUi.dp(38)));
        TextView lt = TvUi.tv(this, "正在加载详情…", 15, TvUi.MUTED, false);
        lt.setPadding(0, TvUi.dp(14), 0, 0);
        loading.addView(lt);
        contentBox.addView(loading);
        core.async(() -> core.meta.detail(source, type, id), new Core.Cb<Models.Detail>() {
            @Override
            public void ok(Models.Detail d) {
                if (!alive) return;
                detail = d;
                renderDetail(d);
            }

            @Override
            public void fail(app.metastream.core.ApiException e) {
                if (!alive) return;
                String msg = Ui.errText(e);
                boolean tmdbErr = msg.matches(".*(TMDB|代理|Key|令牌).*");
                contentBox.removeAllViews();
                contentBox.addView(errorBox("获取详情失败", msg, tmdbErr, () -> loadDetail()));
            }
        });
    }

    private View errorBox(String title, String message, boolean tmdbErr, Runnable retry) {
        LinearLayout box = TvUi.vbox(this);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(TvUi.dp(20), TvUi.dp(70), TvUi.dp(20), TvUi.dp(20));
        box.addView(TvUi.icon(this, R.drawable.ic_film, TvUi.MUTED, 54));
        TextView t = TvUi.tv(this, title, 20, TvUi.TEXT, true);
        t.setPadding(0, TvUi.dp(14), 0, TvUi.dp(8));
        box.addView(t);
        TextView m = TvUi.tv(this, message == null ? "" : message, 15, TvUi.MUTED, false);
        m.setGravity(Gravity.CENTER);
        m.setMaxWidth(TvUi.dp(620));
        box.addView(m);
        LinearLayout btns = TvUi.hbox(this);
        btns.setGravity(Gravity.CENTER);
        btns.setPadding(0, TvUi.dp(20), 0, 0);
        TextView first = null;
        if (tmdbErr) {
            TextView go = TvUi.btn(this, "去配置 TMDB", true, v -> openSettingsTab("tmdb"));
            LinearLayout.LayoutParams lp = TvUi.wrapWrap();
            lp.rightMargin = TvUi.dp(12);
            btns.addView(go, lp);
            first = go;
        } else if (retry != null) {
            TextView r = TvUi.btn(this, "重试", true, v -> retry.run());
            LinearLayout.LayoutParams lp = TvUi.wrapWrap();
            lp.rightMargin = TvUi.dp(12);
            btns.addView(r, lp);
            first = r;
        }
        TextView back = TvUi.btn(this, "返回", !(tmdbErr || retry != null), v -> finish());
        btns.addView(back);
        if (first == null) first = back;
        box.addView(btns);
        final TextView ff = first;
        box.post(ff::requestFocus);
        return box;
    }

    // ------------------------------------------------------------------
    // Detail rendering
    // ------------------------------------------------------------------
    private void renderDetail(Models.Detail d) {
        contentBox.removeAllViews();
        int pad = TvUi.dp(4);

        // ---- hero with backdrop + poster + headline ----
        FrameLayout hero = new FrameLayout(this);
        int heroH = TvUi.dp(322);
        String art = !isEmpty(d.backdrop) ? d.backdrop : d.poster;
        ImageView bg = new ImageView(this);
        bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Ui.loadImage(bg, art, R.drawable.bg_poster_placeholder);
        hero.addView(bg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heroH));
        View scrim = new View(this);
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xF206090E, 0xC406090E, 0x7A06090E, 0x9906090E}));
        hero.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heroH));
        View fade = new View(this);
        fade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Ui.alpha(TvUi.BG, 0f), Ui.alpha(TvUi.BG, 0f), Ui.alpha(TvUi.BG, 0.92f)}));
        hero.addView(fade, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heroH));

        LinearLayout heroIn = TvUi.hbox(this);
        heroIn.setGravity(Gravity.CENTER_VERTICAL);
        heroIn.setPadding(TvUi.dp(18), TvUi.dp(22), TvUi.dp(18), TvUi.dp(18));
        FrameLayout posterBox = new FrameLayout(this);
        posterBox.setBackground(Ui.roundRectStroke(this, TvUi.PANEL2, TvUi.BORDER, 12, 1));
        posterBox.setClipToOutline(true);
        ImageView poster = new ImageView(this);
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        poster.setBackgroundResource(R.drawable.bg_poster_placeholder);
        if (!isEmpty(d.poster)) Ui.loadImage(poster, d.poster);
        posterBox.addView(poster, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        heroIn.addView(posterBox, new LinearLayout.LayoutParams(TvUi.dp(176), TvUi.dp(264)));

        LinearLayout info = TvUi.vbox(this);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ilp.leftMargin = TvUi.dp(26);
        info.setLayoutParams(ilp);
        TextView hTitle = TvUi.tv(this, isEmpty(d.title) ? "未命名" : d.title, 31, 0xFFFFFFFF, true);
        hTitle.setMaxLines(2);
        hTitle.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(hTitle);
        if (!isEmpty(d.originalTitle) && !d.originalTitle.equals(d.title)) {
            TextView orig = TvUi.tv(this, d.originalTitle, 16, 0xCCFFFFFF, false);
            orig.setPadding(0, TvUi.dp(3), 0, 0);
            orig.setMaxLines(1);
            orig.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(orig);
        }
        TvUi.Flow meta = TvUi.flow(this);
        meta.setPadding(0, TvUi.dp(10), 0, 0);
        if (d.vote > 0) {
            String rate = String.format(Locale.US, "★ %.1f", d.vote) + (d.voteCount > 0 ? " · " + d.voteCount + " 人评价" : "");
            TvUi.flowAdd(meta, TvUi.badge(this, rate, 0xFFF5B23E), 8, 8);
        }
        if (!isEmpty(d.year)) TvUi.flowAdd(meta, TvUi.badge(this, d.year, 0xFFFFFFFF), 8, 8);
        if (!isEmpty(d.date) && !d.date.equals(d.year)) TvUi.flowAdd(meta, TvUi.badge(this, d.date, 0xFFFFFFFF), 8, 8);
        if (d.runtime > 0) TvUi.flowAdd(meta, TvUi.badge(this, d.runtime + " 分钟", 0xFFFFFFFF), 8, 8);
        if (d.episodes > 0) TvUi.flowAdd(meta, TvUi.badge(this, "共 " + d.episodes + " 集", 0xFFFFFFFF), 8, 8);
        if (d.seasons != null && !d.seasons.isEmpty()) TvUi.flowAdd(meta, TvUi.badge(this, d.seasons.size() + " 季", 0xFFFFFFFF), 8, 8);
        if (d.countries != null) {
            int n = 0;
            for (String c : d.countries) {
                if (isEmpty(c)) continue;
                TvUi.flowAdd(meta, TvUi.badge(this, c, 0xFFFFFFFF), 8, 8);
                if (++n >= 3) break;
            }
        }
        if (d.genres != null) {
            for (String gn : d.genres) {
                if (!isEmpty(gn)) TvUi.flowAdd(meta, TvUi.badge(this, gn, TvUi.accent()), 8, 8);
            }
        }
        boolean douban = "douban".equals(d.source);
        TvUi.flowAdd(meta, TvUi.badge(this, douban ? "豆瓣" : "TMDB", douban ? 0xFFFFC777 : 0xFF9CC3FF), 8, 8);
        info.addView(meta);

        // ---- action row ----
        LinearLayout actions = TvUi.hbox(this);
        actions.setPadding(0, TvUi.dp(18), 0, 0);
        if (core.canAdd()) {
            findBtn = TvUi.btn(this, "查找 115 资源", true, v -> openResourceSheet());
            LinearLayout.LayoutParams flp = TvUi.wrapWrap();
            flp.rightMargin = TvUi.dp(12);
            actions.addView(findBtn, flp);
            TextView jy = TvUi.btn(this, "Cue 网关设置", false, v -> openSettingsTab("cue"));
            actions.addView(jy);
        } else {
            Models.UserView u = core.user();
            String role = u == null ? "访客" : Fmt.roleLabel(u.role);
            TextView tip = TvUi.hint(this, "当前账号为" + role + "，未开通「添加资源」权限，仅可浏览");
            actions.addView(tip);
        }
        info.addView(actions);
        heroIn.addView(info);
        hero.addView(heroIn, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heroH));
        contentBox.addView(hero, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heroH));

        LinearLayout body = TvUi.vbox(this);
        body.setPadding(pad, TvUi.dp(16), pad, 0);

        // ---- overview card ----
        LinearLayout ovCard = TvUi.card(this);
        if (!isEmpty(d.tagline)) {
            TextView tag = TvUi.tv(this, "“" + d.tagline + "”", 16, TvUi.accent(), false);
            tag.setTypeface(Typeface.DEFAULT, Typeface.ITALIC);
            tag.setPadding(0, 0, 0, TvUi.dp(10));
            ovCard.addView(tag);
        }
        TextView ov = TvUi.tv(this, isEmpty(d.overview) ? "暂无简介" : d.overview, 15.5f, TvUi.TEXT, false);
        ov.setLineSpacing(0, 1.38f);
        ovCard.addView(ov);
        if (d.directors != null && !d.directors.isEmpty()) {
            TextView dir = TvUi.tv(this, "导演：" + Fmt.joinNonEmpty(" / ", d.directors), 13.5f, TvUi.MUTED, false);
            dir.setPadding(0, TvUi.dp(12), 0, 0);
            ovCard.addView(dir);
        }
        if (!isEmpty(d.status)) {
            TextView st = TvUi.tv(this, "状态：" + d.status, 13.5f, TvUi.MUTED, false);
            st.setPadding(0, TvUi.dp(5), 0, 0);
            ovCard.addView(st);
        }
        body.addView(ovCard, TvUi.matchWrap());

        // ---- seasons (TV) ----
        if (d.seasons != null && !d.seasons.isEmpty()) {
            LinearLayout sc = TvUi.sectionCard(this, "季集信息", null);
            LinearLayout.LayoutParams slp = TvUi.matchWrap();
            slp.topMargin = TvUi.dp(14);
            sc.setLayoutParams(slp);
            for (Models.Season s : d.seasons) {
                LinearLayout row = TvUi.hbox(this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, TvUi.dp(6), 0, TvUi.dp(6));
                LinearLayout left = TvUi.vbox(this);
                String nm = "第 " + s.number + " 季" + (isEmpty(s.name) ? "" : " · " + s.name);
                left.addView(TvUi.tv(this, nm, 15.5f, TvUi.TEXT, true));
                if (!isEmpty(s.airDate)) left.addView(TvUi.tv(this, Fmt.fmtDate(s.airDate), 12.5f, TvUi.MUTED, false));
                if (!isEmpty(s.overview)) {
                    TextView so = TvUi.tv(this, s.overview, 12.5f, TvUi.MUTED, false);
                    so.setMaxLines(2);
                    so.setEllipsize(TextUtils.TruncateAt.END);
                    left.addView(so);
                }
                row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView cnt = TvUi.tv(this, s.episodes + " 集", 13.5f, TvUi.MUTED, false);
                row.addView(cnt);
                sc.addView(row);
            }
            body.addView(sc);
        }

        // ---- cast ----
        if (d.cast != null && !d.cast.isEmpty()) {
            TextView h = TvUi.heading(this, "演员阵容");
            h.setPadding(0, TvUi.dp(18), 0, TvUi.dp(6));
            body.addView(h);
            LinearLayout castRow = TvUi.hbox(this);
            castRow.setGravity(Gravity.TOP);
            for (Models.Cast c : d.cast) {
                LinearLayout item = TvUi.vbox(this);
                item.setGravity(Gravity.CENTER_HORIZONTAL);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(TvUi.dp(108), ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.rightMargin = TvUi.dp(12);
                item.setLayoutParams(lp);
                FrameLayout avBox = new FrameLayout(this);
                avBox.setBackground(Ui.circle(TvUi.PANEL2));
                avBox.setClipToOutline(true);
                if (!isEmpty(c.profile)) {
                    ImageView av = new ImageView(this);
                    av.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    Ui.loadImage(av, c.profile);
                    avBox.addView(av, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                } else {
                    String nm0 = c.name == null || c.name.isEmpty() ? "?" : c.name.substring(0, 1);
                    TextView ini = TvUi.tv(this, nm0, 22, TvUi.MUTED, true);
                    ini.setGravity(Gravity.CENTER);
                    avBox.addView(ini, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                }
                item.addView(avBox, new LinearLayout.LayoutParams(TvUi.dp(78), TvUi.dp(78)));
                TextView nm = TvUi.tv(this, c.name == null ? "" : c.name, 13.5f, TvUi.TEXT, true);
                nm.setGravity(Gravity.CENTER);
                nm.setMaxLines(1);
                nm.setEllipsize(TextUtils.TruncateAt.END);
                nm.setPadding(0, TvUi.dp(6), 0, 0);
                item.addView(nm, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                TextView chr = TvUi.tv(this, c.character == null ? "" : c.character, 12, TvUi.MUTED, false);
                chr.setGravity(Gravity.CENTER);
                chr.setMaxLines(1);
                chr.setEllipsize(TextUtils.TruncateAt.END);
                item.addView(chr, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                castRow.addView(item);
            }
            body.addView(TvUi.hscroll(this, castRow), TvUi.matchWrap());
        }

        // ---- similar ----
        if (d.similar != null && !d.similar.isEmpty()) {
            core.markInLibrary(d.similar);
            TextView h = TvUi.heading(this, "相似推荐");
            h.setPadding(0, TvUi.dp(20), 0, TvUi.dp(6));
            body.addView(h);
            LinearLayout grid = TvUi.vbox(this);
            int cols = TvUi.gridCols(106, 96, 7);
            int simPosterH = TvUi.posterH(cols, 96);
            TvUi.addGrid(grid, d.similar, cols, (it, index) -> TvUi.posterCard(TvDetailActivity.this, it, simPosterH, v -> openDetail(it)));
            body.addView(grid);
        }

        contentBox.addView(body, TvUi.matchWrap());

        contentBox.post(() -> {
            if (findBtn != null) findBtn.requestFocus();
            else {
                View f = TvUi.firstFocusable(contentBox);
                if (f != null) f.requestFocus();
            }
        });
    }

    private void openDetail(Models.UnifiedItem it) {
        Intent i2 = new Intent(this, TvDetailActivity.class);
        i2.putExtra("source", it.source);
        i2.putExtra("type", it.mediaType);
        i2.putExtra("id", String.valueOf(it.id));
        startActivity(i2);
    }

    // ------------------------------------------------------------------
    // Resource sheet
    // ------------------------------------------------------------------
    private int tmdbId() {
        if (!"tmdb".equals(source)) return 0;
        return parseIntSafe(id);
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
        filterChips.clear();
        View cf = root.findFocus();
        if (cf != null) cf.clearFocus();
        blockBackground(true);

        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(TvUi.SCRIM);
        scrim.setClickable(true);
        LinearLayout panel = TvUi.vbox(this);
        panel.setBackground(TvUi.round(TvUi.BG2, TvUi.BORDER, 18, 1));
        panel.setClickable(true);

        LinearLayout head = TvUi.hbox(this);
        head.setPadding(TvUi.dp(22), TvUi.dp(16), TvUi.dp(16), TvUi.dp(12));
        LinearLayout headText = TvUi.vbox(this);
        headText.addView(TvUi.tv(this, "115 / 磁力 / 电驴资源 · " + detail.title, 20, TvUi.TEXT, true));
        TextView sub = TvUi.hint(this, (isEmpty(detail.year) ? "" : detail.year + " · ")
                + "同时列出 115 分享、磁力与电驴链接；仅点击 复制 / 转存 / 115云下载 时取链接");
        sub.setPadding(0, TvUi.dp(3), 0, 0);
        headText.addView(sub);
        head.addView(headText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(TvUi.btn(this, "关闭", false, v -> closeSheet()));
        panel.addView(head);
        panel.addView(TvUi.divider(this));

        filterHost = TvUi.vbox(this);
        filterHost.setPadding(TvUi.dp(22), TvUi.dp(10), TvUi.dp(22), 0);
        panel.addView(filterHost, TvUi.matchWrap());

        sheetScroll = new ScrollView(this);
        sheetScroll.setVerticalScrollBarEnabled(false);
        sheetBody = TvUi.vbox(this);
        sheetBody.setPadding(TvUi.dp(22), TvUi.dp(10), TvUi.dp(22), TvUi.dp(20));
        sheetScroll.addView(sheetBody, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(sheetScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        int w = Math.min((int) (TvUi.screenW() * 0.84f), TvUi.dp(1240));
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER);
        plp.topMargin = TvUi.dp(18);
        plp.bottomMargin = TvUi.dp(18);
        scrim.addView(panel, plp);
        root.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        sheetOverlay = scrim;
        showSheetLoading();
        runFind();
    }

    private void closeSheet() {
        if (sheetOverlay == null) return;
        root.removeView(sheetOverlay);
        sheetOverlay = null;
        sheetBody = null;
        sheetScroll = null;
        filterHost = null;
        filterChips.clear();
        candUIs.clear();
        if (modalOverlay == null) blockBackground(false);
        root.post(this::refocusCurrent);
    }

    private void refocusCurrent() {
        if (root.findFocus() != null) return;
        if (modalOverlay != null) {
            View f = TvUi.firstFocusable(modalOverlay);
            if (f != null) f.requestFocus();
            return;
        }
        if (sheetOverlay != null) {
            View f = TvUi.firstFocusable(sheetBody);
            if (f != null) {
                f.requestFocus();
                return;
            }
            TextView c = filterChips.get(filterKind);
            if (c != null) c.requestFocus();
            return;
        }
        if (findBtn != null) findBtn.requestFocus();
    }

    private View loadingBox(String title, String desc) {
        LinearLayout box = TvUi.vbox(this);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(0, TvUi.dp(64), 0, TvUi.dp(30));
        ProgressBar pb = new ProgressBar(this);
        pb.setIndeterminateTintList(ColorStateList.valueOf(TvUi.accent()));
        box.addView(pb, new LinearLayout.LayoutParams(TvUi.dp(38), TvUi.dp(38)));
        TextView t = TvUi.tv(this, title, 17, TvUi.TEXT, true);
        t.setPadding(0, TvUi.dp(16), 0, TvUi.dp(5));
        box.addView(t);
        box.addView(TvUi.hint(this, desc));
        return box;
    }

    private void showSheetLoading() {
        if (sheetBody == null) return;
        filterHost.removeAllViews();
        filterChips.clear();
        sheetBody.removeAllViews();
        sheetBody.addView(loadingBox("正在通过 Cue 网关检索磁力资源…", "只调用 /v1/search 列出候选，不在查找阶段解析真实磁力"));
    }

    private void showSheetError(String message) {
        if (sheetBody == null) return;
        filterHost.removeAllViews();
        filterChips.clear();
        sheetBody.removeAllViews();
        boolean needKey = message.matches(".*(API Key|Cue|网关).*");
        LinearLayout box = TvUi.vbox(this);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(0, TvUi.dp(52), 0, TvUi.dp(30));
        box.addView(TvUi.icon(this, R.drawable.ic_film, TvUi.DANGER, 48));
        TextView t = TvUi.tv(this, "检索失败", 19, TvUi.TEXT, true);
        t.setPadding(0, TvUi.dp(14), 0, TvUi.dp(8));
        box.addView(t);
        TextView m = TvUi.tv(this, message, 14.5f, TvUi.MUTED, false);
        m.setGravity(Gravity.CENTER);
        m.setMaxWidth(TvUi.dp(640));
        box.addView(m);
        LinearLayout btns = TvUi.hbox(this);
        btns.setGravity(Gravity.CENTER);
        btns.setPadding(0, TvUi.dp(18), 0, 0);
        TextView first = null;
        if (needKey) {
            TextView go = TvUi.btn(this, "去配置 Cue 网关", true, v -> openSettingsTab("cue"));
            LinearLayout.LayoutParams lp = TvUi.wrapWrap();
            lp.rightMargin = TvUi.dp(12);
            btns.addView(go, lp);
            first = go;
        }
        TextView retry = TvUi.btn(this, "重试", !needKey, v -> {
            showSheetLoading();
            runFind();
        });
        LinearLayout.LayoutParams rlp = TvUi.wrapWrap();
        rlp.rightMargin = TvUi.dp(12);
        btns.addView(retry, rlp);
        if (first == null) first = retry;
        if (!needKey) {
            btns.addView(TvUi.btn(this, "检查设置", false, v -> openSettingsTab("cue")), rlp);
        }
        btns.addView(TvUi.btn(this, "关闭", false, v -> closeSheet()));
        box.addView(btns);
        sheetBody.addView(box);
        final TextView ff = first;
        ff.post(ff::requestFocus);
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
            public void fail(app.metastream.core.ApiException e) {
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
        TextView t = TvUi.tv(this, text, 12, fg, false);
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(TvUi.dp(7));
        d.setColor(bg);
        t.setBackground(d);
        t.setPadding(TvUi.dp(9), TvUi.dp(4), TvUi.dp(9), TvUi.dp(4));
        return t;
    }

    private void renderSheet() {
        if (sheetBody == null || filterHost == null) return;
        sheetBody.removeAllViews();
        filterHost.removeAllViews();
        filterChips.clear();
        candUIs.clear();
        Models.FindResult res = findResult;
        List<Models.Candidate> cands = res == null || res.candidates == null ? new ArrayList<>() : res.candidates;
        if (cands.isEmpty()) {
            LinearLayout box = TvUi.vbox(this);
            box.setGravity(Gravity.CENTER_HORIZONTAL);
            box.setPadding(0, TvUi.dp(54), 0, TvUi.dp(30));
            box.addView(TvUi.icon(this, R.drawable.ic_search, TvUi.MUTED, 48));
            TextView t = TvUi.tv(this, "Cue 网关未收录该片", 19, TvUi.TEXT, true);
            t.setPadding(0, TvUi.dp(14), 0, TvUi.dp(8));
            box.addView(t);
            TextView m = TvUi.tv(this, "已按片名与年份在 Cue 网关检索，没有找到匹配磁力资源。可以稍后重试，或检查自定义网关配置。", 14, TvUi.MUTED, false);
            m.setGravity(Gravity.CENTER);
            m.setMaxWidth(TvUi.dp(620));
            box.addView(m);
            LinearLayout btns = TvUi.hbox(this);
            btns.setGravity(Gravity.CENTER);
            btns.setPadding(0, TvUi.dp(18), 0, 0);
            TextView open = TvUi.btn(this, "检查 Cue 网关设置", true, v -> openSettingsTab("cue"));
            LinearLayout.LayoutParams olp = TvUi.wrapWrap();
            olp.rightMargin = TvUi.dp(12);
            btns.addView(open, olp);
            btns.addView(TvUi.btn(this, "关闭", false, v -> closeSheet()));
            box.addView(btns);
            sheetBody.addView(box);
            open.post(open::requestFocus);
            return;
        }
        int sum115 = 0, sumMag = 0, sumEd2k = 0;
        for (Models.Candidate c : cands) {
            sum115 += c.total115;
            sumMag += c.totalMagnet;
            sumEd2k += c.totalEd2k;
        }
        TvUi.Flow summary = TvUi.flow(this);
        summary.setPadding(0, TvUi.dp(2), 0, 0);
        TvUi.flowAdd(summary, TvUi.badge(this, "命中 " + cands.size() + " 个条目", TvUi.accent()), 8, 8);
        TvUi.flowAdd(summary, TvUi.badge(this, "115 分享 " + sum115, sum115 > 0 ? TvUi.OK : TvUi.MUTED), 8, 8);
        TvUi.flowAdd(summary, TvUi.badge(this, "磁力 " + sumMag, sumMag > 0 ? TvUi.WARN : TvUi.MUTED), 8, 8);
        TvUi.flowAdd(summary, TvUi.badge(this, "电驴 " + sumEd2k, sumEd2k > 0 ? TvUi.WARN : TvUi.MUTED), 8, 8);
        TvUi.flowAdd(summary, TvUi.badge(this, "配额 " + quotaText(res), TvUi.MUTED), 8, 8);
        filterHost.addView(summary);

        int total = sum115 + sumMag + sumEd2k;
        TvUi.Flow chipRow = TvUi.flow(this);
        chipRow.setPadding(0, TvUi.dp(2), 0, 0);
        addFilterChip(chipRow, "all", "全部 (" + total + ")");
        addFilterChip(chipRow, "115", "仅 115 (" + sum115 + ")");
        addFilterChip(chipRow, "magnet", "仅磁力 (" + sumMag + ")");
        addFilterChip(chipRow, "ed2k", "仅电驴 (" + sumEd2k + ")");
        addFilterChip(chipRow, "cloud", "云下载 (" + (sumMag + sumEd2k) + ")");
        filterHost.addView(chipRow);
        TextView note = TvUi.hint(this, "防风控：查找 0 次取链接，已取链接缓存 30 分钟；先复制再转存不重复取链接");
        note.setPadding(0, TvUi.dp(2), 0, 0);
        filterHost.addView(note);

        for (Models.Candidate c : cands) {
            View v = buildCandidate(c);
            if (v != null) sheetBody.addView(v);
        }

        if (TvUi.firstFocusable(sheetBody) == null) {
            focusFilter(filterKind);
        } else {
            sheetBody.post(() -> {
                if (sheetOverlay == null) return;
                if (root.findFocus() == null) {
                    View f = TvUi.firstFocusable(sheetBody);
                    if (f != null) f.requestFocus();
                }
            });
        }
    }

    private void addFilterChip(TvUi.Flow row, final String kind, String label) {
        boolean on = kind.equals(filterKind);
        TextView chip = TvUi.chip(this, label, on, v -> {
            if (kind.equals(filterKind)) return;
            filterKind = kind;
            renderSheet();
            focusFilter(kind);
        });
        filterChips.put(kind, chip);
        TvUi.flowAdd(row, chip, 8, 8);
    }

    private void focusFilter(String kind) {
        TextView c = filterChips.get(kind);
        if (c != null && c.requestFocus()) return;
        View f = TvUi.firstFocusable(sheetBody);
        if (f != null) f.requestFocus();
    }

    private boolean matchesFilter(String kind) {
        if ("all".equals(filterKind)) return true;
        if ("cloud".equals(filterKind)) return "magnet".equals(kind) || "ed2k".equals(kind);
        return filterKind.equals(kind);
    }

    private TextView noteText(String s) {
        TextView t = TvUi.tv(this, s, 13.5f, TvUi.MUTED, false);
        t.setPadding(0, TvUi.dp(4), 0, TvUi.dp(8));
        t.setLineSpacing(0, 1.3f);
        return t;
    }

    private View buildCandidate(Models.Candidate c) {
        Models.CueMovie m = c.movie == null ? new Models.CueMovie() : c.movie;
        LinearLayout card = TvUi.vbox(this);
        card.setBackground(TvUi.round(TvUi.PANEL, TvUi.BORDER, 14, 1));
        card.setPadding(TvUi.dp(14), TvUi.dp(12), TvUi.dp(14), TvUi.dp(6));
        LinearLayout.LayoutParams clp = TvUi.matchWrap();
        clp.bottomMargin = TvUi.dp(12);
        card.setLayoutParams(clp);
        CandUI cu = new CandUI();
        cu.card = card;

        LinearLayout head = TvUi.hbox(this);
        head.setGravity(Gravity.TOP);
        if (!isEmpty(m.cover)) {
            FrameLayout coverBox = new FrameLayout(this);
            coverBox.setBackground(Ui.roundRectStroke(this, TvUi.PANEL2, TvUi.BORDER, 8, 1));
            coverBox.setClipToOutline(true);
            ImageView cover = new ImageView(this);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.setBackgroundResource(R.drawable.bg_poster_placeholder);
            Ui.loadImage(cover, m.cover);
            coverBox.addView(cover, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(TvUi.dp(60), TvUi.dp(86));
            cl.rightMargin = TvUi.dp(14);
            head.addView(coverBox, cl);
        }
        LinearLayout main = TvUi.vbox(this);
        String t = m.title == null ? "" : m.title;
        TextView tvTitle = TvUi.tv(this, t + (m.releaseYear > 0 ? " (" + m.releaseYear + ")" : ""), 17, TvUi.TEXT, true);
        tvTitle.setMaxLines(2);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        main.addView(tvTitle);
        StringBuilder sb = new StringBuilder();
        sb.append("Cue 网关 #").append(m.id);
        if (!isEmpty(m.movieTypeDisplay)) sb.append(" · ").append(m.movieTypeDisplay);
        if (!isEmpty(m.region)) sb.append(" · ").append(m.region);
        sb.append(" · 匹配度 ").append(Math.round(c.score));
        TextView tvSub = TvUi.tv(this, sb.toString(), 12.5f, TvUi.MUTED, false);
        tvSub.setPadding(0, TvUi.dp(3), 0, 0);
        main.addView(tvSub);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mlp.rightMargin = TvUi.dp(12);
        head.addView(main, mlp);
        int ct = c.total115 + c.totalMagnet + c.totalEd2k;
        TextView count = sheetBadge(ct > 0 ? c.total115 + " 个115 · " + c.totalMagnet + " 磁力 · " + c.totalEd2k + " 电驴" : (c.checked ? "无可用资源" : "未查询"),
                ct > 0 ? TvUi.accent() : TvUi.MUTED, ct > 0 ? Ui.alpha(TvUi.accent(), 0.16f) : TvUi.PANEL2);
        head.addView(count);
        card.addView(head);

        LinearLayout bodyBox = TvUi.vbox(this);
        bodyBox.setPadding(0, TvUi.dp(8), 0, 0);
        card.addView(bodyBox);
        if (!c.checked) {
            bodyBox.addView(noteText("本次未查询该条目的资源列表（每次查找只查询匹配度最高的一条，以节省 Cue 网关查询）"));
        } else if (c.resources == null || c.resources.isEmpty()) {
            bodyBox.addView(noteText("该条目下暂无磁力资源"));
        } else {
            int vis = 0;
            for (Models.Resource r : c.resources) {
                if (r == null) continue;
                ResUI ru = buildResource(c, r);
                cu.resUIs.add(ru);
                boolean show = matchesFilter(ru.kind);
                ru.box.setVisibility(show ? View.VISIBLE : View.GONE);
                if (show) vis++;
                bodyBox.addView(ru.box);
            }
            if (vis == 0) return null;
        }
        candUIs.add(cu);
        return card;
    }

    private ResUI buildResource(Models.Candidate c, Models.Resource r) {
        ResUI ui = new ResUI();
        ui.r = r;
        ui.c = c;
        String kind = r.kind();
        ui.kind = kind;
        boolean cloud = !"115".equals(kind);
        LinearLayout box = TvUi.vbox(this);
        box.setBackground(TvUi.round(TvUi.PANEL2, TvUi.BORDER, 10, 1));
        box.setPadding(TvUi.dp(12), TvUi.dp(10), TvUi.dp(12), TvUi.dp(10));
        LinearLayout.LayoutParams blp = TvUi.matchWrap();
        blp.bottomMargin = TvUi.dp(10);
        ui.box = box;

        TvUi.Flow tags = TvUi.flow(this);
        String kindLabel = "magnet".equals(kind) ? "磁力链接" : "ed2k".equals(kind) ? "电驴链接" : "115 网盘";
        TvUi.flowAdd(tags, TvUi.badge(this, kindLabel, cloud ? TvUi.WARN : TvUi.accent()), 6, 6);
        Models.PriorityInfo p = r.priority;
        if (p != null) {
            List<String> pBits = new ArrayList<>();
            if (!isEmpty(p.resolution)) pBits.add(p.resolution);
            if (!isEmpty(p.disc)) pBits.add(p.disc);
            if (!isEmpty(p.format)) pBits.add(p.format);
            if (!isEmpty(p.audio)) pBits.add(p.audio);
            if (!pBits.isEmpty()) TvUi.flowAdd(tags, TvUi.badge(this, Fmt.joinNonEmpty(" · ", pBits), 0xFF6EA8FF), 6, 6);
        }
        if (!isEmpty(r.resourceTypeDisplay)) TvUi.flowAdd(tags, TvUi.badge(this, r.resourceTypeDisplay, TvUi.TEXT), 6, 6);
        if (!isEmpty(r.fileSize)) TvUi.flowAdd(tags, TvUi.badge(this, r.fileSize, TvUi.TEXT), 6, 6);
        TvUi.flowAdd(tags, TvUi.badge(this, "匹配度 " + Math.round(c.score), 0xFF6EA8FF), 6, 6);
        if (r.inLibrary) TvUi.flowAdd(tags, TvUi.badge(this, "✓ " + (r.inLibraryExact ? "已入库" : "本片已入库"), TvUi.OK), 6, 6);
        box.addView(tags);

        String desc = !isEmpty(r.description) ? r.description
                : "ed2k".equals(kind) ? "电驴 eD2k 资源，可推送 115 云下载" : cloud ? "磁力资源" : "115 分享资源";
        TextView tvDesc = TvUi.tv(this, desc, 14.5f, TvUi.TEXT, false);
        tvDesc.setPadding(0, TvUi.dp(4), 0, TvUi.dp(2));
        box.addView(tvDesc);

        List<String> metaBits = new ArrayList<>();
        if (!isEmpty(r.addedAt)) metaBits.add("收录 " + Fmt.fmtDate(r.addedAt));
        if (!isEmpty(r.addedBy)) metaBits.add("by " + r.addedBy);
        if (!isEmpty(r.extractionCode)) metaBits.add("提取码 " + r.extractionCode);
        if (!metaBits.isEmpty()) {
            TextView meta = TvUi.tv(this, Fmt.joinNonEmpty(" · ", metaBits), 12, TvUi.MUTED, false);
            meta.setPadding(0, TvUi.dp(2), 0, TvUi.dp(2));
            box.addView(meta);
        }

        if (r.inLibrary) {
            String inlibNote = isEmpty(r.inLibraryNote) ? "该影片已在影视库中，多版本会自动合并，可在播放页切换" : r.inLibraryNote;
            TextView tip = TvUi.tv(this, "✓ " + inlibNote, 12.5f, TvUi.OK, false);
            tip.setPadding(0, TvUi.dp(4), 0, TvUi.dp(2));
            box.addView(tip);
        }

        TextView linkView = TvUi.tv(this, isEmpty(r.shareLink) ? "磁力待解析 · 点击按钮时才向 Cue 网关申请" : r.shareLink, 12.5f, TvUi.MUTED, false);
        linkView.setPadding(0, TvUi.dp(6), 0, TvUi.dp(6));
        linkView.setTextIsSelectable(false);
        box.addView(linkView);
        ui.linkView = linkView;

        LinearLayout acts = TvUi.hbox(this);
        acts.setPadding(0, TvUi.dp(4), 0, 0);
        if (core.canAdd()) {
            ui.copyLabel = "magnet".equals(kind) ? "复制磁力" : "ed2k".equals(kind) ? "复制电驴" : "复制";
            ui.actionLabel = cloud ? "115云下载" : "转存并播放";
            TextView copy = TvUi.btn(this, ui.copyLabel, false, v -> onCopy(ui));
            copy.setTextSize(14);
            copy.setMinHeight(TvUi.dp(42));
            LinearLayout.LayoutParams crlp = TvUi.wrapWrap();
            crlp.rightMargin = TvUi.dp(12);
            acts.addView(copy, crlp);
            ui.copyBtn = copy;
            TextView act = TvUi.btn(this, ui.actionLabel, true, v -> {
                if (cloud) confirmInLib(ui, true, () -> doOfflinePush(ui));
                else confirmInLib(ui, false, () -> doTransfer(ui));
            });
            act.setTextSize(14);
            act.setMinHeight(TvUi.dp(42));
            acts.addView(act, TvUi.wrapWrap());
            ui.actionBtn = act;
        } else {
            acts.addView(TvUi.hint(this, "当前账号未开通「添加资源」权限，仅可浏览"));
        }
        box.addView(acts);
        return ui;
    }

    private void confirmInLib(final ResUI ui, final boolean offline, final Runnable go) {
        if (!ui.r.inLibrary) {
            go.run();
            return;
        }
        String note = isEmpty(ui.r.inLibraryNote) ? "该影片已在影视库中" : ui.r.inLibraryNote;
        String title = offline ? "避免重复推送云下载" : "避免重复转存";
        String msg = offline ? note + "。确定仍要继续推送云下载吗？" : note + "。重复转存会占用网盘空间，确定仍要继续吗？";
        Dialog dlg = TvUi.confirm(this, title, msg, offline ? "继续推送" : "仍要转存", go);
        dlg.setOnDismissListener(d -> root.post(this::refocusCurrent));
    }

    private void copyText(String s) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("MetaStream", s));
        } catch (RuntimeException ignored) {
        }
    }

    private String copyLabelOf(ResUI ui) {
        return copyLabelForKind(ui.kind);
    }

    private String actionLabelOf(ResUI ui) {
        return actionLabelForKind(ui.kind);
    }

    /** Copy button label for a resource kind ("115" share / "magnet" / "ed2k"), mirrors web resource cards. */
    static String copyLabelForKind(String kind) {
        return "magnet".equals(kind) ? "复制磁力" : "ed2k".equals(kind) ? "复制电驴" : "复制";
    }

    /** Primary action label: non-115 links are pushed to 115 cloud download, 115 shares are transferred. */
    static String actionLabelForKind(String kind) {
        return !"115".equals(kind) ? "115云下载" : "转存并播放";
    }

    private void restoreBtn(final TextView btn, final String label) {
        if (btn == null) return;
        btn.setText(label);
        TvUi.enable(btn, true);
        if (sheetOverlay != null && root.findFocus() == null) btn.requestFocus();
    }

    private void onCopy(final ResUI ui) {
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
        final TextView btn = ui.copyBtn;
        if (btn != null) {
            btn.setText("获取中…");
            TvUi.enable(btn, false);
        }
        final int rid = ui.r.id;
        core.async(() -> core.meta.resourceLink(rid), new Core.Cb<Models.LinkResponse>() {
            @Override
            public void ok(Models.LinkResponse r) {
                ui.copying = false;
                restoreBtn(btn, copyLabelOf(ui));
                if (r == null || r.link == null || r.link.trim().isEmpty()) {
                    Ui.toast(TvDetailActivity.this, "Cue 网关未返回有效磁力链接");
                    return;
                }
                ui.r.shareLink = r.link;
                if (!isEmpty(r.extractionCode)) ui.r.extractionCode = r.extractionCode;
                if (ui.linkView != null) ui.linkView.setText(r.link);
                copyText(r.link);
                Ui.toast(TvDetailActivity.this, (cloud ? "云下载链接已复制" : "分享链接已复制") + (r.access > 0 ? "（本次取链接 " + r.access + " 次）" : ""));
            }

            @Override
            public void fail(app.metastream.core.ApiException e) {
                ui.copying = false;
                restoreBtn(btn, copyLabelOf(ui));
                Ui.toast(TvDetailActivity.this, Ui.errText(e));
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
        final TextView btn = ui.actionBtn;
        String link = ui.r.shareLink == null ? "" : ui.r.shareLink.trim();
        btn.setText(link.isEmpty() ? "取链接并转存中…" : "转存中…");
        TvUi.enable(btn, false);
        final Models.TransferRequest req = transferPayload(ui.r, link, ui.r.extractionCode);
        core.async(() -> core.meta.transfer(req), new Core.Cb<Models.TransferResponse>() {
            @Override
            public void ok(Models.TransferResponse r) {
                ui.busy = false;
                restoreBtn(btn, actionLabelOf(ui));
                if (r == null) {
                    Ui.toast(TvDetailActivity.this, "转存失败");
                    return;
                }
                if (r.skipped) {
                    Dialog dlg = TvUi.info(TvDetailActivity.this, "已跳过转存",
                            isEmpty(r.message) ? "分享内没有与当前影片精确匹配的资源，已跳过保存。" : r.message);
                    dlg.setOnDismissListener(d -> root.post(TvDetailActivity.this::refocusCurrent));
                    return;
                }
                showTransferResult(r);
            }

            @Override
            public void fail(app.metastream.core.ApiException e) {
                ui.busy = false;
                restoreBtn(btn, actionLabelOf(ui));
                Ui.toast(TvDetailActivity.this, Ui.errText(e));
            }
        });
    }

    private void doOfflinePush(final ResUI ui) {
        if (ui.busy || ui.actionBtn == null) return;
        ui.busy = true;
        final TextView btn = ui.actionBtn;
        btn.setText("推送云下载中…");
        TvUi.enable(btn, false);
        String lk = ui.r.shareLink == null ? "" : ui.r.shareLink.trim();
        String low = lk.toLowerCase(Locale.ROOT);
        Models.TransferRequest req = transferPayload(ui.r, lk, ui.r.extractionCode);
        req.magnet = low.startsWith("magnet:") ? lk : "";
        req.link = low.startsWith("ed2k://") ? lk : "";
        core.async(() -> core.meta.offlinePush(req), new Core.Cb<Models.TransferResponse>() {
            @Override
            public void ok(Models.TransferResponse r) {
                ui.busy = false;
                restoreBtn(btn, actionLabelOf(ui));
                if (r == null) {
                    Ui.toast(TvDetailActivity.this, "115 云下载推送失败");
                    return;
                }
                if (r.completed) showTransferResult(r);
                else showOfflinePushed(r);
            }

            @Override
            public void fail(app.metastream.core.ApiException e) {
                ui.busy = false;
                restoreBtn(btn, actionLabelOf(ui));
                Ui.toast(TvDetailActivity.this, Ui.errText(e));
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
        Dialog dlg = TvUi.info(this, "已推送到 115 云下载", msg);
        dlg.setOnDismissListener(d -> root.post(this::refocusCurrent));
    }

    private void showTransferResult(final Models.TransferResponse res) {
        closeModal();
        if (sheetOverlay != null) {
            View cf = root.findFocus();
            if (cf != null) cf.clearFocus();
        }
        blockBackground(true);
        List<Models.TransferItem> items = res.items == null ? new ArrayList<>() : res.items;
        final FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(TvUi.SCRIM);
        overlay.setClickable(true);
        LinearLayout panel = TvUi.vbox(this);
        panel.setBackground(TvUi.round(TvUi.BG2, TvUi.BORDER, 18, 1));
        panel.setClickable(true);

        LinearLayout head = TvUi.hbox(this);
        head.setPadding(TvUi.dp(22), TvUi.dp(18), TvUi.dp(18), TvUi.dp(14));
        TextView okIco = TvUi.tv(this, "✓", 20, TvUi.OK, true);
        okIco.setGravity(Gravity.CENTER);
        okIco.setBackground(Ui.circle(Ui.alpha(TvUi.OK, 0.18f)));
        head.addView(okIco, new LinearLayout.LayoutParams(TvUi.dp(42), TvUi.dp(42)));
        LinearLayout ht = TvUi.vbox(this);
        LinearLayout.LayoutParams htlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        htlp.leftMargin = TvUi.dp(14);
        ht.setLayoutParams(htlp);
        ht.addView(TvUi.tv(this, "转存成功 · 已生成 STRM", 21, TvUi.TEXT, true));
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
        TextView subTv = TvUi.hint(this, sub);
        subTv.setPadding(0, TvUi.dp(3), 0, 0);
        ht.addView(subTv);
        head.addView(ht);
        head.addView(TvUi.btn(this, "关闭", false, v -> closeModal()));
        panel.addView(head);
        panel.addView(TvUi.divider(this));

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout list = TvUi.vbox(this);
        list.setPadding(TvUi.dp(22), TvUi.dp(12), TvUi.dp(22), TvUi.dp(10));
        TextView firstPlay = null;
        if (items.isEmpty()) {
            list.addView(TvUi.hint(this, "转存完成，但分享中未发现可播放的视频文件。"));
        } else {
            for (Models.TransferItem it : items) {
                LinearLayout row = TvUi.panel2(this);
                row.setPadding(TvUi.dp(12), TvUi.dp(10), TvUi.dp(12), TvUi.dp(10));
                LinearLayout.LayoutParams rlp = TvUi.matchWrap();
                rlp.bottomMargin = TvUi.dp(10);
                row.setLayoutParams(rlp);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout main = TvUi.vbox(this);
                TextView fn = TvUi.tv(this, it.fileName, 15, TvUi.TEXT, true);
                fn.setMaxLines(2);
                fn.setEllipsize(TextUtils.TruncateAt.END);
                main.addView(fn);
                StringBuilder sb = new StringBuilder(Fmt.fmtSize(it.size));
                if (it.season > 0 || it.episode > 0) sb.append(String.format(Locale.US, " · S%02dE%02d", it.season, it.episode));
                TextView s2 = TvUi.tv(this, sb.toString(), 12.5f, TvUi.MUTED, false);
                s2.setPadding(0, TvUi.dp(2), 0, 0);
                main.addView(s2);
                LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                mlp.rightMargin = TvUi.dp(12);
                row.addView(main, mlp);
                final String pid = it.id;
                TextView play = TvUi.btn(this, "播放", true, v -> {
                    closeModal();
                    closeSheet();
                    play(pid);
                });
                play.setTextSize(14);
                row.addView(play, TvUi.wrapWrap());
                if (firstPlay == null) firstPlay = play;
                list.addView(row);
            }
        }
        sv.addView(list, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        panel.addView(TvUi.divider(this));

        LinearLayout foot = TvUi.hbox(this);
        foot.setGravity(Gravity.END);
        foot.setPadding(TvUi.dp(22), TvUi.dp(14), TvUi.dp(22), TvUi.dp(16));
        TextView later = TvUi.btn(this, "稍后再看", false, v -> closeModal());
        foot.addView(later);
        TextView focusView = later;
        if (!items.isEmpty()) {
            final String firstId = items.get(0).id;
            TextView go = TvUi.btn(this, "立即播放", true, v -> {
                closeModal();
                closeSheet();
                play(firstId);
            });
            LinearLayout.LayoutParams glp = TvUi.wrapWrap();
            glp.leftMargin = TvUi.dp(12);
            foot.addView(go, glp);
            focusView = go;
        }
        panel.addView(foot);

        int w = Math.min((int) (TvUi.screenW() * 0.78f), TvUi.dp(1120));
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER);
        plp.topMargin = TvUi.dp(24);
        plp.bottomMargin = TvUi.dp(24);
        overlay.addView(panel, plp);
        root.addView(overlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        modalOverlay = overlay;
        final View ff = focusView;
        ff.post(ff::requestFocus);
    }

    private void closeModal() {
        if (modalOverlay == null) return;
        root.removeView(modalOverlay);
        modalOverlay = null;
        if (sheetOverlay == null) blockBackground(false);
        root.post(this::refocusCurrent);
    }

    // ------------------------------------------------------------------
    // Navigation helpers
    // ------------------------------------------------------------------
    private void play(String pid) {
        if (pid == null || pid.isEmpty()) return;
        if (!core.canPlay()) {
            Ui.toast(this, "当前账号没有播放权限");
            return;
        }
        Intent it = new Intent(this, TvPlayerActivity.class);
        it.putExtra("id", pid);
        startActivity(it);
    }

    private void openSettingsTab(String tab) {
        Intent it = new Intent(this, TvMainActivity.class);
        it.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        it.putExtra("tab", "settings");
        it.putExtra("pane", tab);
        startActivity(it);
        finish();
    }
}
