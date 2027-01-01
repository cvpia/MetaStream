package app.metastream.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Base64;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.fragment.app.Fragment;
import app.metastream.core.ApiClient;
import app.metastream.core.AppLock;
import app.metastream.core.ApiException;
import app.metastream.core.Core;
import app.metastream.core.Fmt;
import app.metastream.core.Models;
import app.metastream.core.R;
import app.metastream.core.Ui;
import com.google.android.material.button.MaterialButton;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Native settings for phone: admin gets all server panes (appearance, 115, Cue gateway, TMDB,
 * playback & HW accel, dirs, autoplan, accounts, security, logs, about, server address, local mode);
 * non-admin gets personal profile settings. Mirrors web device-shared + autoplan + logcenter.
 */
public class SettingsFragment extends Fragment {
    /** Optional pane to open when the settings tab is shown (set before navigating). */
    public static String pendingTab = null;

    private static final String[] TABS = {"appearance", "pan115", "cue", "pansou", "tmdb", "play", "dirs", "autoplan", "accounts", "security", "logs", "about", "server"};
    private static final String[] TAB_LABELS = {"外观皮肤", "115 网盘", "Cue 检索网关", "PanSou 搜索", "TMDB 与代理", "播放与 STRM", "目录分类", "自动转存", "账号管理", "访问安全", "日志中心", "关于", "运行模式"};

    private Core core;
    private MainActivity host;
    private Activity act;
    private boolean alive = true;
    private boolean attached = false;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private LinearLayout rootCol;
    private LinearLayout tabRow;
    private LinearLayout content;
    private String tab = "appearance";

    private ActivityResultLauncher<String[]> bgPicker;

    // ---------- appearance ----------
    private String appearanceAccentDraft = null;

    // ---------- 115 QR ----------
    private List<Models.QRChannel> qrChannels = null;
    private boolean qrChannelsLoading = false;
    private String qrChannel = "wechatmini";
    private String qrUid = "";
    private String qrImageUrl = "";
    private String qrStatusText = "";
    private int qrStatusKind = 0; // 0 neutral, 1 ok, 2 bad
    private boolean qrBusy = false;
    private boolean qrActive = false;
    private boolean qrExpired = false;
    private boolean qrShow = false;
    private String qrRenderedKey = "";
    private int qrGen = 0;
    private FrameLayout qrFrameBox;
    private TextView qrStatusTv;
    private MaterialButton qrStartBtn;
    /** 防止 renderTab / onResume 重复投递 qrTick 导致多条并发轮询链同时换票。 */
    private boolean qrTickInFlight = false;

    private final Runnable qrTick = new Runnable() {
        @Override
        public void run() {
            if (!attached || !qrActive || qrUid.isEmpty() || !"pan115".equals(tab)) {
                qrTickInFlight = false;
                return;
            }
            if (qrTickInFlight) {
                handler.postDelayed(qrTick, 600);
                return;
            }
            qrTickInFlight = true;
            final String uid = qrUid;
            final int gen = qrGen;
            core.async(() -> core.meta.qrStatus(uid), new Core.Cb<Models.QRStatus>() {
                @Override
                public void ok(Models.QRStatus r) {
                    qrTickInFlight = false;
                    if (gen != qrGen || !isAdded() || !attached) return;
                    if (!qrActive || qrUid.isEmpty()) return;
                    if (r == null) {
                        handler.postDelayed(qrTick, 1000);
                        return;
                    }
                    if (r.status == 0) {
                        qrStatusText = !isEmpty(r.msg) ? r.msg : "等待手机扫码…";
                        qrStatusKind = 0;
                        updateQrWidgets();
                        handler.postDelayed(qrTick, r.retry ? 1000 : 800);
                    } else if (r.status == 1) {
                        qrStatusText = "已扫码，请在手机 115 上点击「确认登录」";
                        qrStatusKind = 1;
                        updateQrWidgets();
                        handler.postDelayed(qrTick, 500);
                    } else if (r.status == 2 && r.done) {
                        qrActive = false;
                        qrUid = "";
                        qrBusy = false;
                        qrImageUrl = "";
                        qrStatusText = "登录成功，正在保存 Cookie 与账号信息…";
                        qrStatusKind = 1;
                        // 先乐观更新内存里的登录态：即使紧接着那次 /api/bootstrap 刷新失败或很慢，
                        // 界面也不会再闪回“尚未登录 115 网盘”。
                        if (core.boot != null && core.boot.pan115 != null) {
                            core.boot.pan115.hasCookie = true;
                            if (r.account != null) core.boot.pan115.account = r.account;
                        }
                        updateQrWidgets();
                        finishQrLogin();
                    } else if (r.status == -1 || r.status == -2) {
                        qrActive = false;
                        qrImageUrl = "";
                        qrExpired = true;
                        qrStatusText = !isEmpty(r.msg) ? r.msg : "二维码已失效，请重新获取";
                        qrStatusKind = 2;
                        updateQrWidgets();
                        if ("pan115".equals(tab)) renderTab();
                    } else {
                        qrStatusText = !isEmpty(r.msg) ? r.msg : "等待扫码…";
                        qrStatusKind = 0;
                        updateQrWidgets();
                        handler.postDelayed(qrTick, 800);
                    }
                }

                @Override
                public void fail(ApiException e) {
                    qrTickInFlight = false;
                    if (gen != qrGen || !isAdded()) return;
                    if (!qrActive) return;
                    qrStatusText = Ui.errText(e);
                    qrStatusKind = 2;
                    updateQrWidgets();
                    handler.postDelayed(qrTick, 1500);
                }
            });
        }
    };

    // ---------- profile ----------
    private String profileMode = "302";

    // ---------- tmdb ----------
    private String tmdbLang = "zh-CN";
    private String tmdbPingText = "";
    private TextView tmdbPingTv;

    // ---------- play ----------
    private boolean playDirectFallback = false;
    private String playEncoder = "auto";
    private String playQuality = "1080";
    private EditText plStrmEt, plCacheEt, plPublicEt, plSubKeyEt;

    // ---------- dirs ----------
    private String dirMode = "moviepilot";
    private String dirResultText = "";

    // ---------- autoplan ----------
    private Models.AutoPlanGet apGet = null;
    private Models.AutoPlanStatus apProgress = null;
    private boolean apLoading = false;
    private String apError = "";
    private boolean apShowForm = false;
    private int apEditIndex = -1;
    private String rfName = "", rfSource = "tmdb", rfType = "movie", rfCategory = "all", rfYear = "", rfGenre = "", rfRegion = "", rfRating = "", rfSort = "popularity.desc", rfKind = "any";
    private EditText rfNameEt;
    private LinearLayout apProgressBox, apHistoryBox;
    private Models.AutoPriority prioDraft = null;

    private final Runnable apPoll = new Runnable() {
        @Override
        public void run() {
            if (!attached || !"autoplan".equals(tab) || apGet == null) return;
            core.async(() -> core.meta.autoPlanProgress(), new Core.Cb<Models.AutoPlanStatus>() {
                @Override
                public void ok(Models.AutoPlanStatus st) {
                    if (st != null) {
                        apProgress = st;
                        updateApProgress(st);
                    }
                    if (attached && "autoplan".equals(tab)) handler.postDelayed(apPoll, 2000);
                }

                @Override
                public void fail(ApiException e) {
                    if (attached && "autoplan".equals(tab)) handler.postDelayed(apPoll, 4000);
                }
            });
        }
    };

    // ---------- accounts ----------
    private Models.AccountList accData = null;
    private boolean accLoading = false;
    private String accError = "";
    private String accNewRole = "member";
    private boolean accNewAdd = true, accNew302 = false, accNewRelay = false;
    private String accNewExpire = "";

    // ---------- logs ----------
    private Models.LogsResponse logsData = null;
    private boolean logLoading = false;
    private String logError = "";
    private String logLevel = "", logCat = "", logSince = "24h", logQ = "";
    private int logOffset = 0;
    private final int logLimit = 60;
    private EditText logQEt;
    private String cfgLevelDraft = null;
    private Boolean cfgConsoleDraft = null, cfgFileDraft = null;

    // ---------- about ----------
    private Models.About aboutData = null;
    private boolean aboutLoading = false;
    private Models.UpdateInfo updateInfo = null;
    private boolean updateLoading = false;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        core = Core.get();
        bgPicker = registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
            if (uri != null) uploadBg(uri);
        });
    }

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        act = getActivity();
        host = act instanceof MainActivity ? (MainActivity) act : null;
        if (pendingTab != null) {
            tab = pendingTab;
            pendingTab = null;
        }
        if (!core.isLocalMode() && !core.isAdmin()) {
            tab = "profile";
        }
        rootCol = Widgets.vbox(act);
        rootCol.setBackgroundColor(Widgets.bg());
        rootCol.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (core.isLocalMode() || core.isAdmin()) {
            LinearLayout hdr = Widgets.vbox(act);
            hdr.setBackgroundColor(Widgets.barBg());
            LinearLayout head = Widgets.vbox(act);
            head.setPadding(Widgets.dp(16), Widgets.dp(12), Widgets.dp(16), Widgets.dp(4));
            head.addView(Widgets.tv(act, "系统设置", 18, Widgets.text(), true));
            head.addView(Widgets.hint(act, core.isLocalMode()
                    ? "本地独立模式 · 本机直连 115、Cue 与 PanSou，SQLite 影视库与 STRM 文件保存在本机"
                    : "所有配置保存在服务器端，手机 · TV · 网页三端共用"));
            hdr.addView(head);
            tabRow = Widgets.chipRow(act);
            tabRow.setPadding(Widgets.dp(12), Widgets.dp(4), Widgets.dp(12), Widgets.dp(4));
            HorizontalScrollView hs = Widgets.hscroll(act, tabRow);
            hdr.addView(hs, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            View div = new View(act);
            div.setBackgroundColor(Widgets.border());
            hdr.addView(div, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Widgets.dp(1))));
            rootCol.addView(hdr);
            rebuildTabs();
        }
        ScrollView sv = new ScrollView(act);
        sv.setFillViewport(true);
        content = Widgets.vbox(act);
        content.setPadding(Widgets.dp(14), Widgets.dp(8), Widgets.dp(14), Widgets.dp(30));
        sv.addView(content);
        rootCol.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        renderTab();
        return rootCol;
    }

    private void rebuildTabs() {
        if (tabRow == null) return;
        tabRow.removeAllViews();
        for (int i = 0; i < TABS.length; i++) {
            final String key = TABS[i];
            boolean on = key.equals(tab);
            TextView chip = Widgets.chip(act, TAB_LABELS[i], on, v -> {
                if (key.equals(tab)) return;
                onLeaveTab();
                tab = key;
                rebuildTabs();
                renderTab();
            });
            tabRow.addView(chip);
        }
    }

    private void onLeaveTab() {
        stopApPoll();
        if (!"pan115".equals(tab)) {
            handler.removeCallbacks(qrTick);
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        attached = true;
        if (core.isAdmin() && "autoplan".equals(tab) && apGet != null) startApPoll();
        if (core.isAdmin() && "pan115".equals(tab) && qrActive && !qrUid.isEmpty() && !qrTickInFlight) handler.post(qrTick);
    }

    @Override
    public void onPause() {
        attached = false;
        stopApPoll();
        handler.removeCallbacks(qrTick);
        super.onPause();
    }

    @Override
    public void onDestroyView() {
        alive = false;
        attached = false;
        handler.removeCallbacksAndMessages(null);
        qrGen++;
        qrActive = false;
        qrRenderedKey = "";
        super.onDestroyView();
    }

    /** Consumed by MainActivity back handling: returns true if we switched back to the first pane. */
    public boolean handleBack() {
        if (core == null || !core.isAdmin()) return false;
        if (!"appearance".equals(tab)) {
            onLeaveTab();
            tab = "appearance";
            rebuildTabs();
            renderTab();
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------
    // Shared tiny builders
    // ------------------------------------------------------------------
    private int dp(int v) {
        return Widgets.dp(v);
    }

    private void toast(String s) {
        if (core != null && s != null) core.toast(s);
    }

    private static boolean isEmpty(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static int parseIntSafe(String s, int def) {
        if (s == null) return def;
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private LinearLayout card(String heading, String desc) {
        return Widgets.section(act, content, heading, desc);
    }

    private void field(LinearLayout parent, String label, View input) {
        parent.addView(Widgets.label(act, label));
        parent.addView(input);
        parent.addView(Widgets.spacer(act, 7));
    }

    private Widgets.Flow actions(LinearLayout parent) {
        Widgets.Flow f = new Widgets.Flow(act);
        f.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        f.setPadding(0, dp(6), 0, 0);
        parent.addView(f);
        return f;
    }

    private Widgets.Flow flow(LinearLayout parent) {
        Widgets.Flow f = new Widgets.Flow(act);
        f.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        parent.addView(f);
        return f;
    }

    private MaterialButton flowBtn(Widgets.Flow f, String label, boolean primary, View.OnClickListener click) {
        MaterialButton b = Widgets.btn(act, label, primary, click);
        LinearLayout.LayoutParams lp = Widgets.wrapWrap();
        lp.rightMargin = dp(8);
        lp.bottomMargin = dp(8);
        b.setLayoutParams(lp);
        f.addView(b);
        return b;
    }

    private TextView flowChip(Widgets.Flow f, String label, boolean on, Runnable click) {
        TextView c = Widgets.chip(act, label, on, v -> click.run());
        f.addView(c);
        return c;
    }

    private void cardHint(LinearLayout card, String s) {
        TextView t = Widgets.hint(act, s);
        t.setPadding(0, dp(4), 0, dp(4));
        card.addView(t);
    }

    private void cardWarn(LinearLayout card, String s, int color) {
        TextView t = Widgets.tv(act, s, 12.5f, color, false);
        t.setPadding(dp(10), dp(9), dp(10), dp(9));
        t.setBackground(Ui.roundRectStroke(act, Ui.alpha(color, 0.10f), Ui.alpha(color, 0.35f), 10, 1));
        t.setLineSpacing(0, 1.3f);
        LinearLayout.LayoutParams lp = Widgets.matchWrap();
        lp.topMargin = dp(6);
        lp.bottomMargin = dp(6);
        t.setLayoutParams(lp);
        card.addView(t);
    }

    private void kvText(LinearLayout parent, String k, String v, int valueColor) {
        LinearLayout row = Widgets.hbox(act);
        row.setPadding(0, dp(6), 0, dp(6));
        row.addView(Widgets.tv(act, k, 13, Widgets.muted(), false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView val = Widgets.tv(act, v == null || v.isEmpty() ? "—" : v, 13, valueColor == 0 ? Widgets.text() : valueColor, true);
        val.setGravity(Gravity.END);
        row.addView(val);
        parent.addView(row);
    }

    private LinearLayout switchRow(String label, String desc, boolean checked, boolean enabled, java.util.function.Consumer<Boolean> onChange) {
        LinearLayout row = Widgets.hbox(act);
        row.setPadding(0, dp(6), 0, dp(6));
        LinearLayout texts = Widgets.vbox(act);
        texts.addView(Widgets.tv(act, label, 13.5f, enabled ? Widgets.text() : Widgets.muted(), false));
        if (!isEmpty(desc)) {
            TextView d = Widgets.hint(act, desc);
            d.setPadding(0, dp(2), 0, 0);
            texts.addView(d);
        }
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        SwitchCompat sw = new SwitchCompat(act);
        sw.setChecked(checked);
        sw.setEnabled(enabled);
        if (enabled) sw.setOnCheckedChangeListener((b, v) -> onChange.accept(v));
        LinearLayout.LayoutParams slp = Widgets.wrapWrap();
        slp.leftMargin = dp(8);
        row.addView(sw, slp);
        return row;
    }

    private static String[][] opts(List<Models.Option> list) {
        if (list == null) return new String[0][0];
        String[][] out = new String[list.size()][2];
        for (int i = 0; i < list.size(); i++) {
            Models.Option o = list.get(i);
            out[i][0] = o.key == null ? "" : o.key;
            out[i][1] = o.label == null || o.label.isEmpty() ? o.key : o.label;
        }
        return out;
    }

    private static String[][] prependOpt(String key, String label, String[][] rest) {
        String[][] out = new String[rest.length + 1][2];
        out[0][0] = key;
        out[0][1] = label;
        System.arraycopy(rest, 0, out, 1, rest.length);
        return out;
    }

    private static String optLabel(String[][] opts, String key) {
        String k = key == null ? "" : key;
        for (String[] o : opts) {
            if (o[0].equals(k)) return o[1];
        }
        return k.isEmpty() ? "—" : k;
    }

    private void chooseRow(LinearLayout parent, String label, String[][] opts, String value, java.util.function.Consumer<String> onPick) {
        LinearLayout row = Widgets.hbox(act);
        row.setPadding(0, dp(9), 0, dp(9));
        row.addView(Widgets.tv(act, label, 13, Widgets.muted(), false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView val = Widgets.tv(act, optLabel(opts, value) + "  ›", 13, Widgets.text(), true);
        val.setGravity(Gravity.END);
        row.addView(val);
        row.setOnClickListener(v -> {
            if (act == null) return;
            String cur = value == null ? "" : value;
            String[] labels = new String[opts.length];
            int sel = 0;
            for (int i = 0; i < opts.length; i++) {
                labels[i] = opts[i][1];
                if (opts[i][0].equals(cur)) sel = i;
            }
            Widgets.choose(act, label, labels, sel, idx -> onPick.accept(opts[idx][0]));
        });
        parent.addView(row);
        View div = new View(act);
        div.setBackgroundColor(Widgets.border());
        parent.addView(div, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
    }

    private void inputDialog(String title, String hint, String value, boolean password, java.util.function.Consumer<String> onOk) {
        if (act == null || !alive) return;
        EditText et = password ? Widgets.password(act, hint, value == null ? "" : value) : Widgets.input(act, hint, value == null ? "" : value);
        LinearLayout box = Widgets.vbox(act);
        int p = dp(20);
        box.setPadding(p, dp(8), p, 0);
        box.addView(et);
        new AlertDialog.Builder(act).setTitle(title).setView(box).setNegativeButton("取消", null)
                .setPositiveButton("确定", (d, w) -> onOk.accept(Ui.raw(et))).show();
    }

    private static String oneYearLater() {
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.YEAR, 1);
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.getTime());
    }

    private static String dateOnly10(String raw) {
        String s = Fmt.fmtDate(raw);
        if (s != null && s.length() >= 10) return s.substring(0, 10);
        return oneYearLater();
    }

    // ------------------------------------------------------------------
    // Tab dispatch
    // ------------------------------------------------------------------
    private void renderTab() {
        if (content == null || act == null) return;
        content.removeAllViews();
        qrFrameBox = null;
        qrStatusTv = null;
        qrStartBtn = null;
        tmdbPingTv = null;
        plStrmEt = plCacheEt = plPublicEt = plSubKeyEt = null;
        apProgressBox = null;
        apHistoryBox = null;
        rfNameEt = null;
        logQEt = null;
        if (core.isLocalMode()) {
            switch (tab) {
                case "pan115": renderPan115(); break;
                case "cue": renderCue(); break;
                case "pansou": renderPansou(); break;
                case "play": renderPlay(); break;
                case "about": renderAbout(); break;
                case "server": renderServer(); break;
                case "tmdb": renderTmdb(); break;
                case "dirs": renderDirs(); break;
                case "autoplan": renderAutoPlan(); break;
                case "accounts": renderLocalAccounts(); break;
                case "security": renderLocalSecurity(); break;
                case "logs": renderLocalLogs(); break;
                case "appearance":
                default: renderAppearance(); break;
            }
            return;
        }
        if (!core.isAdmin()) {
            renderProfile();
            return;
        }
        switch (tab) {
            case "appearance": renderAppearance(); break;
            case "pan115": renderPan115(); break;
            case "cue": renderCue(); break;
            case "pansou": renderPansou(); break;
            case "tmdb": renderTmdb(); break;
            case "play": renderPlay(); break;
            case "dirs": renderDirs(); break;
            case "autoplan": renderAutoPlan(); break;
            case "accounts": renderAccounts(); break;
            case "security": renderSecurity(); break;
            case "logs": renderLogs(); break;
            case "about": renderAbout(); break;
            case "server": renderServer(); break;
            default: renderAppearance(); break;
        }
    }

    // ------------------------------------------------------------------
    // Non-admin personal settings
    // ------------------------------------------------------------------
    private void renderProfile() {
        Models.UserView u = core.user();
        if (u == null) {
            content.addView(Widgets.hint(act, "未登录"));
            return;
        }
        profileMode = "relay".equals(u.playMode) ? "relay" : "302";
        LinearLayout c = card(u.username + " · " + Fmt.roleLabel(u.role), "当前账号能做什么由管理员在「账号管理」中配置；后台配置仅管理员可见。");
        kvText(c, "播放视频", u.canPlay ? "✓ 已开通" : "未开通", u.canPlay ? Widgets.OK : Widgets.muted());
        kvText(c, "发现页添加资源（查找 / 转存 / 115 云下载）", u.canAdd ? "✓ 已开通" : "未开通", u.canAdd ? Widgets.OK : Widgets.muted());
        kvText(c, "NAS 纯转发（服务器转发 / 转封装 / 转码）", u.canRelay ? "✓ 已开通" : "未开通", u.canRelay ? Widgets.OK : Widgets.muted());

        LinearLayout pc = card("默认播放方式", u.canRelay ? "起播时优先走 115 CDN 302 直连，或由 NAS 纯转发视频流。" : "当前账号未开通 NAS 纯转发权限，固定使用 115 CDN 302 直连。");
        pc.addView(Widgets.label(act, "播放方式"));
        Widgets.Flow f = flow(pc);
        flowChip(f, "115 CDN 302 直连（推荐，不经 NAS 上传）", "302".equals(profileMode), () -> {
            if (!u.canRelay) {
                toast("当前账号未开通 NAS 纯转发权限");
                return;
            }
            profileMode = "302";
            renderTab();
        });
        flowChip(f, "NAS 纯转发（不跳 302，由服务器转发原始流）", "relay".equals(profileMode), () -> {
            if (!u.canRelay) {
                toast("当前账号未开通 NAS 纯转发权限");
                return;
            }
            profileMode = "relay";
            renderTab();
        });
        Widgets.Flow pf = actions(pc);
        flowBtn(pf, "保存默认播放方式", true, v -> {
            if (!u.canRelay) {
                toast("当前账号未开通 NAS 纯转发权限");
                return;
            }
            final String mode = profileMode;
            core.async(() -> core.meta.setPlayMode(mode), new Core.Cb<Models.UserView>() {
                @Override
                public void ok(Models.UserView nv) {
                    if (nv != null && core.auth != null) core.auth.user = nv;
                    toast("默认播放方式已保存");
                    renderTab();
                }

                @Override
                public void fail(ApiException e) {
                    toast("保存失败：" + Ui.errText(e));
                }
            });
        });

        LinearLayout pwc = card("修改密码", "修改后其它设备上该账号的登录会失效，当前设备保持登录。");
        EditText oldPw = Widgets.password(act, "当前密码", "");
        EditText newPw = Widgets.password(act, "新密码（4–64 位）", "");
        EditText newPw2 = Widgets.password(act, "确认新密码", "");
        field(pwc, "当前密码", oldPw);
        field(pwc, "新密码（4–64 位）", newPw);
        field(pwc, "确认新密码", newPw2);
        Widgets.Flow wf = actions(pwc);
        flowBtn(wf, "修改密码", true, v -> {
            final String oldV = Ui.raw(oldPw), nv = Ui.raw(newPw), nv2 = Ui.raw(newPw2);
            if (oldV.isEmpty()) {
                toast("请输入当前密码");
                return;
            }
            if (nv.length() < 4 || nv.length() > 64) {
                toast("新密码长度需为 4–64 位");
                return;
            }
            if (!nv.equals(nv2)) {
                toast("两次新密码不一致");
                return;
            }
            core.async(() -> {
                core.meta.changePassword(oldV, nv);
                return true;
            }, new Core.Cb<Boolean>() {
                @Override
                public void ok(Boolean x) {
                    oldPw.setText("");
                    newPw.setText("");
                    newPw2.setText("");
                    toast("密码已修改，其它设备上的该账号登录已失效");
                }

                @Override
                public void fail(ApiException e) {
                    toast("修改失败：" + Ui.errText(e));
                }
            });
        });
        flowBtn(wf, "退出登录", false, v -> {
            if (act == null) return;
            new AlertDialog.Builder(act).setTitle("退出登录？").setMessage("退出后需要重新输入账号与密码才能继续浏览。")
                    .setNegativeButton("取消", null).setPositiveButton("退出登录", (d, w) -> {
                        if (host != null) host.doLogout();
                    }).show();
        });
        flowBtn(wf, "扫码登录 TV 端", false, v -> {
            if (act == null) return;
            try {
                act.startActivity(new Intent(act, ScanActivity.class));
            } catch (RuntimeException e) {
                toast("无法打开扫码：" + e.getMessage());
            }
        });
    }

    // ------------------------------------------------------------------
    // Server address
    // ------------------------------------------------------------------
    /** Local mode keeps the exact same tab list as server mode; server-only panes explain themselves. */
    private void renderServerFeature(String title, String desc) {
        LinearLayout c = card(title, desc);
        cardHint(c, "本地独立模式不连接 MetaStream 服务端，此项属于服务端配置；在「运行模式」切换为服务端媒体库后可在这里编辑。");
    }

    // ------------------------------------------------------------------
    // Local-mode 访问安全 / 账号管理 / 日志中心
    // ------------------------------------------------------------------
    private void renderLocalSecurity() {
        final boolean enabled = AppLock.isEnabled(act);
        LinearLayout c = card("启动锁", "本地独立模式的访问安全：启动 App 时需要输入这里设置的解锁密码；密码只保存在本机。");
        c.addView(switchRow("启用启动锁", "开启后每次启动 App 需要输入解锁密码；关闭后直接进入。", enabled, true, v -> {
            if (!v) {
                AppLock.disable(act);
                toast("启动锁已关闭");
                renderTab();
            } else if (AppLock.setEnabled(act, true)) {
                toast("启动锁已开启");
                renderTab();
            } else {
                toast("请先在下方设置解锁密码（设置后自动启用）");
                renderTab();
            }
        }));
        final EditText pw1 = Widgets.password(act, "4–64 位解锁密码（数字或字母）", "");
        final EditText pw2 = Widgets.password(act, "再次输入解锁密码", "");
        field(c, AppLock.hasPassword(act) ? "修改解锁密码 · 新密码" : "设置解锁密码", pw1);
        field(c, "确认密码", pw2);
        Widgets.Flow f = actions(c);
        flowBtn(f, AppLock.hasPassword(act) ? "保存新密码" : "设置密码并启用", true, v -> {
            String a = Ui.raw(pw1), b = Ui.raw(pw2);
            if (a.length() < 4 || a.length() > 64) {
                toast("解锁密码长度需为 4–64 位");
                return;
            }
            if (!a.equals(b)) {
                toast("两次输入的密码不一致");
                return;
            }
            AppLock.setPassword(act, a);
            pw1.setText("");
            pw2.setText("");
            toast("解锁密码已保存，启动锁已启用");
            renderTab();
        });
        if (AppLock.hasPassword(act)) {
            flowBtn(f, "立即验证并锁定", false, v -> {
                if (host != null) host.lockNow();
            });
        }
        cardHint(c, "解锁密码只保存在本机，不随服务端配置同步；忘记密码可在系统设置中清除本应用数据（会同时清除本地影视库与本地配置）。");
    }

    private void renderLocalAccounts() {
        final Models.UserView u = core.user();
        LinearLayout c = card("本机账号", "本地独立模式不连接 MetaStream 服务端，无需登录；当前设备只有一个本机管理员账号，拥有全部播放、检索、转存与设置权限。");
        kvText(c, "用户名", u == null || isEmpty(u.username) ? "local" : u.username, Widgets.text());
        kvText(c, "角色", "本机管理员", Widgets.text());
        kvText(c, "播放视频", "✓ 已开通", Widgets.OK);
        kvText(c, "发现页添加资源（查找 / 转存 / 115 云下载）", "✓ 已开通", Widgets.OK);
        kvText(c, "115 CDN 302 直连播放", "✓ 已开通", Widgets.OK);
        LinearLayout c2 = card("访问保护", "本地模式没有服务端账号体系，使用 App 启动锁保护本机媒体库与配置。");
        kvText(c2, "启动锁", AppLock.isEnabled(act) ? "✓ 已开启（密码解锁）" : "未开启", AppLock.isEnabled(act) ? Widgets.OK : Widgets.muted());
        Widgets.Flow f = actions(c2);
        flowBtn(f, "前往访问安全设置", true, v -> {
            tab = "security";
            rebuildTabs();
            renderTab();
        });
    }

    private void renderLocalLogs() {
        content.removeAllViews();
        content.addView(Widgets.loading(act));
        core.async(() -> core.api.getJson("/api/local/logs", ApiClient.map("limit", "200")), new Core.Cb<JsonObject>() {
            @Override
            public void ok(JsonObject r) {
                if (!alive || !"logs".equals(tab)) return;
                try {
                    renderLocalLogsWith(r);
                } catch (RuntimeException e) {
                    // 渲染日志绝不能让 App 闪退：任何异常都改成页面上的错误提示。
                    showLocalLogsError("渲染日志失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
                }
            }

            @Override
            public void fail(ApiException e) {
                if (!alive || !"logs".equals(tab)) return;
                showLocalLogsError("加载失败：" + Ui.errText(e));
            }
        });
    }

    private void showLocalLogsError(String msg) {
        content.removeAllViews();
        LinearLayout c = card("日志中心", "查看本机独立模式的运行日志（登录、检索、转存、自动转存、播放）。");
        cardWarn(c, msg, Widgets.DANGER);
        Widgets.Flow ef = actions(c);
        flowBtn(ef, "重试", true, v -> renderLocalLogs());
    }

    private void renderLocalLogsWith(JsonObject r) {
        content.removeAllViews();
        JsonArray items = r != null && r.has("items") && r.get("items").isJsonArray() ? r.getAsJsonArray("items") : new JsonArray();
        int total = 0;
        try {
            total = r != null && r.has("total") ? r.get("total").getAsInt() : items.size();
        } catch (RuntimeException ignored) {
            total = items.size();
        }
        // 注意：card() 已经把卡片挂到 content 上，不能再 content.addView(c)（会抛「child already has a parent」导致闪退）。
        LinearLayout c = card("日志中心", "本机独立模式运行日志，保存在本机数据库中，最多保留 400 条。");
        Widgets.Flow st = flow(c);
        st.addView(Widgets.chip(act, "日志总数 " + total, false, null));
        Widgets.Flow fa = actions(c);
        flowBtn(fa, "刷新", false, v -> renderLocalLogs());
        flowBtn(fa, "清空日志", false, v -> new AlertDialog.Builder(act).setTitle("清空日志").setMessage("确定清空本机的全部运行日志？")
                .setNegativeButton("取消", null).setPositiveButton("清空", (d, w) -> core.async(() -> {
                    core.api.call("DELETE", "/api/local/logs", null, null);
                    return true;
                }, new Core.Cb<Boolean>() {
                    @Override public void ok(Boolean x) { toast("日志已清空"); renderLocalLogs(); }
                    @Override public void fail(ApiException e) { toast("清空失败：" + Ui.errText(e)); }
                })).show());
        if (items.size() == 0) {
            card("暂无日志", "扫码登录 115、检索资源、转存或执行自动转存后，这里会记录运行日志。");
            return;
        }
        for (int i = 0; i < items.size(); i++) {
            if (!items.get(i).isJsonObject()) continue;
            JsonObject o = items.get(i).getAsJsonObject();
            String lvl = localO(o, "level", "INFO");
            String time = localO(o, "time", "");
            String cat = localO(o, "category", "system");
            String msg = localO(o, "message", "");
            LinearLayout row = Widgets.vbox(act);
            row.setBackground(Ui.roundRectStroke(act, Widgets.panel(), Widgets.border(), 10, 1));
            row.setPadding(dp(10), dp(8), dp(10), dp(8));
            LinearLayout.LayoutParams lp = Widgets.matchWrap();
            lp.bottomMargin = dp(8);
            row.setLayoutParams(lp);
            LinearLayout top = Widgets.hbox(act);
            TextView lt = Widgets.tv(act, lvl, 10.5f, "ERROR".equals(lvl) || "FATAL".equals(lvl) ? Widgets.DANGER : "WARN".equals(lvl) ? Widgets.WARN : Widgets.OK, true);
            top.addView(lt);
            top.addView(Widgets.hint(act, "  " + time + " · " + cat));
            row.addView(top);
            TextView mt = Widgets.tv(act, msg, 12.5f, Widgets.text(), false);
            mt.setPadding(0, dp(3), 0, 0);
            row.addView(mt);
            content.addView(row);
        }
    }

    private static String localO(JsonObject o, String key, String def) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return def;
        try {
            return o.get(key).getAsString();
        } catch (RuntimeException e) {
            return def;
        }
    }

    private void renderServer() {
        final boolean local = core.isLocalMode();
        content.addView(ModeCards.build(act, local, true, toLocal -> {
            if (toLocal == local) return;
            if (toLocal) {
                core.setLocalMode(true);
                toast("已切换为本地独立模式");
                if (host != null) host.bootFlow();
            } else {
                core.setLocalMode(false);
                if (host != null) host.openServerSetup();
            }
        }));
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(1, dp(14));
        View gapView = new View(act);
        gapView.setLayoutParams(gap);
        content.addView(gapView);

        if (local) {
            LinearLayout note = card("运行模式 · 本地独立模式", "当前不连接服务器：本机直连 115、Cue 网关与 PanSou，SQLite 影视库与 STRM 文件保存在本机，影视库页展示的就是本地媒体库。");
            cardHint(note, "本地独立模式的全部设置都保存在本机：外观、115、Cue、PanSou、TMDB 与代理、播放与 STRM、目录分类、自动转存、账号、访问安全、日志均在本地生效；服务端地址与访问密钥在「播放与 STRM」中配置，只用于生成 .strm 的免库 302 播放地址。");
            return;
        }

        LinearLayout c = card("服务器地址", "修改手机要连接的 MetaStream 服务器。保存后会立即断开当前页面并重新连接新地址。");
        c.addView(Widgets.label(act, "当前正在连接"));
        TextView cur = Widgets.tv(act, core.api.getServer(), 13.5f, Widgets.text(), true);
        cur.setPadding(dp(10), dp(10), dp(10), dp(10));
        cur.setBackground(Ui.roundRectStroke(act, Widgets.panel2(), Widgets.border(), 10, 1));
        c.addView(cur);
        c.addView(Widgets.spacer(act, 10));
        EditText et = Widgets.input(act, "http://192.168.31.178:8080", core.api.getServer(), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        field(c, "新的服务器地址", et);
        cardHint(c, "填写电脑或 NAS 的局域网地址，例如 http://192.168.31.178:8080，也支持 https:// 公网域名（自签名证书请开启下方开关）。手机需与服务器在同一 Wi-Fi / 局域网内。");
        c.addView(switchRow("信任自签名 HTTPS 证书",
                "服务器使用自签名证书 / 私有 CA 时开启（跳过 HTTPS 证书校验，仅建议用于自建服务器与可信网络）",
                core.api.isInsecureTls(), true, v -> {
                    core.api.setInsecureTls(v);
                    toast(v ? "已开启：将信任该服务器的自签名 HTTPS 证书" : "已关闭：恢复系统证书校验");
                }));
        Widgets.Flow f = actions(c);
        flowBtn(f, "保存并重新连接", true, v -> {
            String raw = Ui.str(et);
            if (raw.isEmpty()) {
                toast("请输入服务器地址，例如 http://192.168.31.178:8080");
                return;
            }
            try {
                core.setServer(raw);
            } catch (IllegalArgumentException ex) {
                toast("地址格式不正确，例如 http://192.168.31.178:8080");
                return;
            }
            toast("正在连接新的服务器…");
            if (host != null) host.bootFlow();
        });
        flowBtn(f, "填入默认地址", false, v -> {
            et.setText(BuildConfig.DEFAULT_SERVER);
            et.setSelection(et.getText().length());
        });
        cardHint(c, "切换服务器不会清空原服务器上的数据（访问密码、115 账号、影视库都在服务器端）；新服务器需要单独输入密码。");
    }

    // ------------------------------------------------------------------
    // Local-only mode: reuses the shared settings panes; only play/STRM and
    // PanSou need local-specific forms.
    // ------------------------------------------------------------------
    private void renderLocalPlay() {
        content.removeAllViews();
        content.addView(Widgets.hint(act, "正在读取本地配置…"));
        core.async(() -> {
            try {
                return core.meta.localStatus();
            } catch (ApiException e) {
                return new JsonObject();
            }
        }, new Core.Cb<JsonObject>() {
            @Override
            public void ok(JsonObject st) {
                if (alive) renderLocalPlayWithStatus(st);
            }

            @Override
            public void fail(ApiException e) {
                if (alive) renderLocalPlayWithStatus(new JsonObject());
            }
        });
    }

    private String localStr(JsonObject o, String key, String def) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return def;
        try {
            String v = o.get(key).getAsString();
            return v == null || v.isEmpty() ? def : v;
        } catch (RuntimeException e) {
            return def;
        }
    }

    private void renderLocalPlayWithStatus(JsonObject st) {
        content.removeAllViews();
        LinearLayout strmCard = card("STRM 302 地址与本地目录", "本地生成的 .strm 写入服务端免库取链地址 GET /api/play/raw/direct?path=...&key=...，服务端无需在库中登记该条目，但需登录 115 且设置访问密钥。本地独立模式播放完全在本机完成：115 直链 302 直连原画，播放器优先硬件解码、内置 FFmpeg 软解兜底；硬件解码不支持的编码由内置 FFmpeg 在本机软解，不依赖服务端（不做降分辨率转码）。");
        final EditText strmServer = Widgets.input(act, "http://192.168.31.178:8080", localStr(st, "strmServer", core.api.getServer()), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        field(strmCard, "服务端 302 地址", strmServer);
        final EditText strmKey = Widgets.password(act, "服务端访问密钥（key 参数）", localStr(st, "strmKey", ""));
        field(strmCard, "访问密钥", strmKey);
        final EditText strmDir = Widgets.input(act, "本机 STRM 保存目录", localStr(st, "strmDir", ""));
        field(strmCard, "本机 STRM 目录", strmDir);
        final EditText mount = Widgets.input(act, "MetaStream", localStr(st, "mount", "MetaStream"));
        field(strmCard, "115 挂载目录名", mount);
        cardHint(strmCard, "STRM 示例：" + localStr(st, "strmUrlSample", ""));
        flowBtn(actions(strmCard), "保存本地配置", true, v -> {
            try {
                core.api.normalizeServer(Ui.str(strmServer));
            } catch (IllegalArgumentException ex) {
                toast("服务端地址格式不正确");
                return;
            }
            core.async(() -> {
                Map<String, Object> b = new LinkedHashMap<>();
                b.put("strmServer", Ui.str(strmServer));
                b.put("strmKey", Ui.raw(strmKey));
                b.put("strmDir", Ui.str(strmDir));
                b.put("mount", Ui.str(mount));
                core.meta.localConfigure(b);
                core.refreshBoot();
                return true;
            }, new Core.Cb<Boolean>() {
                @Override public void ok(Boolean x) { toast("本地 STRM 配置已保存"); }
                @Override public void fail(ApiException e) { toast("保存失败：" + Ui.errText(e)); }
            });
        });

        LinearLayout libCard = card("本地影视库与 STRM", "离线任务完成后自动写入 STRM；也可手动同步 115 任务与重新生成 STRM。");
        final LinearLayout libBox = Widgets.vbox(act);
        libCard.addView(libBox);
        Widgets.Flow lf = actions(libCard);
        flowBtn(lf, "同步 115 任务并生成 STRM", true, v -> doLocalSync(libBox));
        flowBtn(lf, "重新生成 STRM", false, v -> core.async(() -> core.meta.localStrm(), new Core.Cb<JsonObject>() {
            @Override public void ok(JsonObject r) { toast("已重新生成 " + localStr(r, "done", "0") + " 个 STRM"); doLocalSync(libBox); }
            @Override public void fail(ApiException e) { toast(Ui.errText(e)); }
        }));
        doLocalSync(libBox);
    }

    private void doLocalSync(LinearLayout box) {
        core.async(() -> core.meta.localSync(), new Core.Cb<JsonObject>() {
            @Override
            public void ok(JsonObject r) {
                if (!alive) return;
                box.removeAllViews();
                JsonArray arr = r != null && r.has("items") && r.get("items").isJsonArray() ? r.getAsJsonArray("items") : new JsonArray();
                if (arr.size() == 0) {
                    box.addView(Widgets.hint(act, "本地库为空：在发现 / 搜索页查找资源并转存后会出现在这里。"));
                    return;
                }
                int finished = 0;
                for (int i = 0; i < arr.size(); i++) {
                    JsonObject it = arr.get(i).getAsJsonObject();
                    String status = "finished".equals(localStr(it, "status", "")) ? "已完成 · STRM 已写入" : "离线下载中";
                    if ("finished".equals(localStr(it, "status", ""))) finished++;
                    box.addView(Widgets.tv(act, localStr(it, "title", "未命名") + " · " + status, 12.5f, Widgets.text(), false));
                    String path = localStr(it, "strmPath", "");
                    if (!path.isEmpty()) box.addView(Widgets.hint(act, path));
                }
                box.addView(Widgets.hint(act, "共 " + arr.size() + " 条，已完成 " + finished + " 条"));
            }

            @Override
            public void fail(ApiException e) {
                if (!alive) return;
                box.removeAllViews();
                box.addView(Widgets.hint(act, "同步失败：" + Ui.errText(e)));
            }
        });
    }

    // ------------------------------------------------------------------
    // PanSou 115 share search (shared by server and local modes)
    // ------------------------------------------------------------------
    private void renderPansou() {
        Models.PanSouConfig ps = core.boot != null && core.boot.pansou != null ? core.boot.pansou : new Models.PanSouConfig();
        boolean local = core.isLocalMode();
        LinearLayout c = card("PanSou 115 分享搜索", "Cue 网关负责磁力候选，PanSou 并行检索 115 分享链接；转存 115 分享时会从分享内按片名、年份、版本与集号精准匹配，匹配不到就跳过不保存。");
        cardHint(c, "内置地址：" + (isEmpty(ps.defaultBaseUrl) ? "https://so.252035.xyz" : ps.defaultBaseUrl)
                + "\n当前生效：" + (isEmpty(ps.effectiveBaseUrl) ? "已禁用 / 未启用" : ps.effectiveBaseUrl)
                + "\n访问令牌：" + (ps.hasToken ? "已保存（下方留空保持不变）" : "未设置")
                + (local ? "\n配置保存在本机。" : "\n配置保存在服务端，手机 · TV · 网页三端共用。"));
        final EditText base = Widgets.input(act, "留空使用内置地址", ps.baseUrl == null ? "" : ps.baseUrl, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        field(c, "自定义 PanSou 地址（可选）", base);
        final EditText token = Widgets.password(act, ps.hasToken ? "已保存（留空保持不变）" : "可选访问令牌", "");
        field(c, "访问令牌（可选）", token);
        final boolean[] disabledDraft = {ps.disabled};
        c.addView(switchRow("禁用 PanSou 搜索", "开启后只使用 Cue 网关检索，不再请求 PanSou 的 115 分享链接。", ps.disabled, true, v -> disabledDraft[0] = v));
        final boolean[] clearTokenDraft = {false};
        if (ps.hasToken) {
            c.addView(switchRow("清除已保存的访问令牌", "仅在需要撤销令牌时开启；普通修改地址或开关请保持关闭。", false, true, v -> clearTokenDraft[0] = v));
        }
        Widgets.Flow f = actions(c);
        flowBtn(f, "保存 PanSou 配置", true, v -> {
            final String b = Ui.str(base), t = Ui.raw(token).trim();
            final boolean dis = disabledDraft[0];
            final boolean clear = clearTokenDraft[0];
            core.async(() -> core.meta.savePansou(b, t, dis, clear), new Core.Cb<JsonObject>() {
                @Override
                public void ok(JsonObject r) {
                    String msg = r != null && r.has("message") && !r.get("message").isJsonNull() ? r.get("message").getAsString() : "PanSou 配置已保存";
                    toast(msg);
                    try {
                        core.refreshBoot();
                    } catch (ApiException ignored) {
                    }
                    if ("pansou".equals(tab) && alive) renderTab();
                }

                @Override
                public void fail(ApiException e) {
                    toast("保存失败：" + Ui.errText(e));
                }
            });
        });
        flowBtn(f, "测试连接", false, v -> {
            final String b = Ui.str(base), t = Ui.raw(token).trim();
            final boolean dis = disabledDraft[0];
            toast("正在测试 PanSou 连接…");
            core.async(() -> core.meta.testPansou(b, t, dis), new Core.Cb<JsonObject>() {
                @Override
                public void ok(JsonObject r) {
                    String msg = r != null && r.has("message") && !r.get("message").isJsonNull() ? r.get("message").getAsString() : "PanSou 连接正常";
                    toast(msg);
                }

                @Override
                public void fail(ApiException e) {
                    toast("测试失败：" + Ui.errText(e));
                }
            });
        });
    }

    // ------------------------------------------------------------------
    // Appearance (theme, accent, bg color, liquid-glass bg image)
    // ------------------------------------------------------------------
    private void applyUi(Models.UIState ui) {
        if (ui == null) return;
        if (core.boot != null) core.boot.ui = ui;
        if (core.auth != null) core.auth.ui = ui;
        core.applyThemeMode();
        core.notifyUi();
    }

    private void saveUi(String theme, String accent, String bgColor, String bgImage, String okMsg) {
        Models.UIState cur = core.ui();
        final String th = theme != null ? theme : (cur.theme == null || cur.theme.isEmpty() ? "dark" : cur.theme);
        final String ac = accent != null ? accent : (cur.accent == null || cur.accent.isEmpty() ? "#00c8a0" : cur.accent);
        core.async(() -> core.meta.saveUi(th, ac, bgColor, bgImage), new Core.Cb<Models.UIState>() {
            @Override
            public void ok(Models.UIState ui) {
                applyUi(ui);
                if (okMsg != null) toast(okMsg);
                if ("appearance".equals(tab)) renderTab();
            }

            @Override
            public void fail(ApiException e) {
                toast("保存失败：" + Ui.errText(e));
            }
        });
    }

    private FrameLayout colorDot(String hex, boolean selected, Runnable onClick) {
        FrameLayout wrap = new FrameLayout(act);
        int size = dp(34);
        wrap.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        lp.rightMargin = dp(3);
        lp.bottomMargin = dp(3);
        wrap.setLayoutParams(lp);
        View dot = new View(act);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(Ui.parseColor(hex, 0xFF10141c));
        if (selected) d.setStroke(Math.max(2, dp(2)), Widgets.text());
        else if (Widgets.glass()) d.setStroke(Math.max(1, dp(1)), Widgets.glass() && Widgets.light() ? 0x66000000 : 0x66FFFFFF);
        dot.setBackground(d);
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        int pad = selected ? dp(4) : dp(2);
        dlp.setMargins(pad, pad, pad, pad);
        wrap.addView(dot, dlp);
        wrap.setOnClickListener(v -> onClick.run());
        return wrap;
    }

    private void renderAppearance() {
        Models.UIState ui = core.ui();
        final String theme = ui.theme == null || ui.theme.isEmpty() ? "dark" : ui.theme;
        final String accent = (ui.accent == null || ui.accent.isEmpty() ? "#00c8a0" : ui.accent).toLowerCase(Locale.ROOT);
        final String bgColor = ui.bgColor == null ? "" : ui.bgColor.toLowerCase(Locale.ROOT);
        final String bgImage = ui.bgImage == null ? "" : ui.bgImage;

        LinearLayout card = card("皮肤与主题色", "选择界面明暗模式与主题色，设置会实时生效并保存在本地服务配置中。");
        card.addView(Widgets.label(act, "主题模式"));
        Widgets.Flow tf = flow(card);
        String[][] themes = {{"dark", "深色"}, {"light", "浅色"}, {"system", "跟随系统"}};
        for (final String[] th : themes) {
            flowChip(tf, th[1], theme.equals(th[0]), () -> {
                if (th[0].equals(theme)) return;
                saveUi(th[0], null, null, null, "主题已切换为" + th[1]);
            });
        }
        card.addView(Widgets.divider(act));
        card.addView(Widgets.label(act, "主题色"));
        Widgets.Flow af = flow(card);
        for (final String cHex : Core.ACCENTS) {
            af.addView(colorDot(cHex, accent.equalsIgnoreCase(cHex), () -> {
                if (accent.equalsIgnoreCase(cHex)) return;
                saveUi(null, cHex, null, null, null);
            }));
        }
        TextView hexLabel = Widgets.tv(act, "当前主题色  " + accent.toUpperCase(Locale.ROOT), 12, Widgets.muted(), true);
        LinearLayout.LayoutParams hlp = Widgets.wrapWrap();
        hlp.topMargin = dp(4);
        hlp.bottomMargin = dp(6);
        hexLabel.setLayoutParams(hlp);
        hexLabel.setBackground(Ui.roundRect(act, Widgets.panel2(), 8));
        hexLabel.setPadding(dp(10), dp(5), dp(10), dp(5));
        card.addView(hexLabel);
        EditText customAccent = Widgets.input(act, "自定义主题色 #RRGGBB", accent, InputType.TYPE_CLASS_TEXT);
        field(card, "自定义颜色", customAccent);
        Widgets.Flow cf = actions(card);
        flowBtn(cf, "应用自定义主题色", false, v -> {
            String hex = Ui.str(customAccent).toLowerCase(Locale.ROOT);
            if (!hex.matches("^#[0-9a-f]{6}$")) {
                toast("请输入 #RRGGBB 格式的颜色，例如 #00c8a0");
                return;
            }
            saveUi(null, hex, null, null, "主题色已应用");
        });
        card.addView(Widgets.divider(act));

        LinearLayout bc = card("背景颜色与自定义背景图", "可选页面背景底色；上传背景图后全站自动切换为液态玻璃主题（毛玻璃 + 背景图）。");
        bc.addView(Widgets.label(act, "背景颜色"));
        Widgets.Flow bf = flow(bc);
        String[][] presets = {{"", "默认"}, {"#0b0d12", "午夜黑"}, {"#0a1626", "深海蓝"}, {"#071a16", "墨绿"}, {"#160f26", "紫夜"}, {"#1d1410", "暖棕"}, {"#171a12", "森野"}, {"#12161c", "石墨"}};
        for (final String[] pr : presets) {
            if (pr[0].isEmpty()) {
                flowChip(bf, "默认背景", bgColor.isEmpty(), () -> {
                    if (bgColor.isEmpty()) return;
                    saveUi(null, null, "", null, "背景颜色已恢复默认");
                });
            } else {
                bf.addView(colorDot(pr[0], pr[0].equals(bgColor), () -> {
                    if (pr[0].equals(bgColor)) return;
                    saveUi(null, null, pr[0], null, "背景色已设为" + pr[1]);
                }));
            }
        }
        TextView curBg = Widgets.tv(act, bgColor.isEmpty() ? "当前：默认背景色" : "当前：" + bgColor.toUpperCase(Locale.ROOT), 12, Widgets.muted(), true);
        curBg.setBackground(Ui.roundRect(act, Widgets.panel2(), 8));
        curBg.setPadding(dp(10), dp(5), dp(10), dp(5));
        LinearLayout.LayoutParams cblp = Widgets.wrapWrap();
        cblp.topMargin = dp(4);
        cblp.bottomMargin = dp(8);
        curBg.setLayoutParams(cblp);
        bc.addView(curBg);
        EditText customBg = Widgets.input(act, "自定义背景色 #RRGGBB", bgColor.isEmpty() ? "#10141c" : bgColor, InputType.TYPE_CLASS_TEXT);
        field(bc, "自定义背景颜色", customBg);
        Widgets.Flow cbf = actions(bc);
        flowBtn(cbf, "应用背景色", false, v -> {
            String hex = Ui.str(customBg).toLowerCase(Locale.ROOT);
            if (!hex.matches("^#[0-9a-f]{6}$")) {
                toast("请输入 #RRGGBB 格式的颜色，例如 #10141c");
                return;
            }
            saveUi(null, null, hex, null, "背景色已更新");
        });
        flowBtn(cbf, "恢复默认背景色", false, v -> {
            if (bgColor.isEmpty()) return;
            saveUi(null, null, "", null, "背景颜色已恢复默认");
        });

        bc.addView(Widgets.spacer(act, 6));
        bc.addView(Widgets.label(act, "自定义背景图（液态玻璃）"));
        LinearLayout bgRow = Widgets.hbox(act);
        bgRow.setGravity(Gravity.TOP);
        bgRow.setPadding(0, dp(8), 0, dp(8));
        FrameLayout preview = new FrameLayout(act);
        int pw = dp(104), ph = dp(136);
        preview.setBackground(Ui.roundRectStroke(act, Widgets.panel2(), Widgets.border(), 12, 1));
        preview.setClipToOutline(true);
        if (!bgImage.isEmpty()) {
            ImageView iv = new ImageView(act);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            Ui.loadImage(iv, "/api/ui/background?v=" + bgImage);
            preview.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            TextView no = Widgets.tv(act, "未设置", 12, Widgets.muted(), false);
            no.setGravity(Gravity.CENTER);
            preview.addView(no, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(pw, ph);
        plp.rightMargin = dp(12);
        bgRow.addView(preview, plp);
        LinearLayout bgCol = Widgets.vbox(act);
        bgCol.addView(Widgets.btn(act, bgImage.isEmpty() ? "上传背景图" : "更换背景图", true, v -> {
            try {
                bgPicker.launch(new String[]{"image/*"});
            } catch (RuntimeException e) {
                toast("无法打开图片选择器");
            }
        }));
        bgCol.addView(Widgets.spacer(act, 8));
        MaterialButton rm = Widgets.btn(act, "移除背景图", false, v -> removeBg());
        rm.setEnabled(!bgImage.isEmpty());
        rm.setAlpha(bgImage.isEmpty() ? 0.5f : 1f);
        bgCol.addView(rm);
        if (!bgImage.isEmpty()) {
            TextView on = Widgets.tv(act, "✓ 液态玻璃已启用", 12, Widgets.accent(), true);
            on.setBackground(Ui.roundRect(act, Ui.alpha(Widgets.accent(), 0.16f), 8));
            on.setPadding(dp(10), dp(5), dp(10), dp(5));
            LinearLayout.LayoutParams onlp = Widgets.wrapWrap();
            onlp.topMargin = dp(10);
            bgCol.addView(on, onlp);
        }
        bgRow.addView(bgCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bc.addView(bgRow);
        cardHint(bc, "支持 JPG / PNG / WebP / GIF，最大 12MB。上传后全站（桌面 · 手机 · TV）自动切换为液态玻璃主题；移除后恢复普通皮肤。");
    }

    private void uploadBg(Uri uri) {
        if (act == null) return;
        toast("正在上传背景图…");
        core.io(() -> {
            File tmp = null;
            try {
                String mime = act.getContentResolver().getType(uri);
                String ext = ".jpg";
                if (mime != null) {
                    if (mime.contains("png")) ext = ".png";
                    else if (mime.contains("webp")) ext = ".webp";
                    else if (mime.contains("gif")) ext = ".gif";
                }
                InputStream in = act.getContentResolver().openInputStream(uri);
                if (in == null) throw new java.io.IOException("无法读取图片");
                tmp = new File(core.app.getCacheDir(), "bg_upload_" + System.currentTimeMillis() + ext);
                long total = 0;
                byte[] buf = new byte[16 * 1024];
                try (InputStream is = in; FileOutputStream os = new FileOutputStream(tmp)) {
                    int n;
                    while ((n = is.read(buf)) > 0) {
                        total += n;
                        if (total > 12L * 1024 * 1024) throw new java.io.IOException("图片超过 12MB 限制");
                        os.write(buf, 0, n);
                    }
                }
                final File file = tmp;
                core.main(() -> core.async(() -> core.meta.uploadBackground(file), new Core.Cb<Models.UIState>() {
                    @Override
                    public void ok(Models.UIState ui) {
                        //noinspection ResultOfMethodCallIgnored
                        try { file.delete(); } catch (RuntimeException ignored) {}
                        applyUi(ui);
                        toast("背景图已上传，液态玻璃主题已启用");
                        if ("appearance".equals(tab)) renderTab();
                    }

                    @Override
                    public void fail(ApiException e) {
                        try { file.delete(); } catch (RuntimeException ignored) {}
                        toast("上传失败：" + Ui.errText(e));
                    }
                }));
            } catch (Exception e) {
                if (tmp != null) {
                    try { tmp.delete(); } catch (RuntimeException ignored) {}
                }
                final String msg = ApiClient.safeMessage(e);
                core.toast("上传失败：" + msg);
            }
        });
    }

    private void removeBg() {
        core.async(() -> core.meta.deleteBackground(), new Core.Cb<Models.UIState>() {
            @Override
            public void ok(Models.UIState ui) {
                if (ui != null) applyUi(ui);
                else {
                    Models.UIState cur = core.ui();
                    Models.UIState n = new Models.UIState();
                    n.theme = cur.theme;
                    n.accent = cur.accent;
                    n.bgColor = cur.bgColor;
                    n.bgImage = "";
                    applyUi(n);
                }
                toast("已移除背景图，恢复正常皮肤");
                if ("appearance".equals(tab)) renderTab();
            }

            @Override
            public void fail(ApiException e) {
                toast("移除失败：" + Ui.errText(e));
            }
        });
    }

    // ------------------------------------------------------------------
    // 115 pan
    // ------------------------------------------------------------------
    private void loadQrChannels() {
        if (qrChannels != null || qrChannelsLoading) return;
        qrChannelsLoading = true;
        core.async(() -> core.meta.qrChannels(), new Core.Cb<Models.QRChannels>() {
            @Override
            public void ok(Models.QRChannels r) {
                qrChannelsLoading = false;
                if (r != null && r.channels != null && !r.channels.isEmpty()) {
                    qrChannels = r.channels;
                    if ("pan115".equals(tab) && alive) renderTab();
                }
            }

            @Override
            public void fail(ApiException e) {
                qrChannelsLoading = false;
            }
        });
    }

    private void updateQrWidgets() {
        if (qrStatusTv != null) {
            qrStatusTv.setText(isEmpty(qrStatusText) ? "选择渠道并点击「获取登录二维码」" : qrStatusText);
            qrStatusTv.setTextColor(qrStatusKind == 1 ? Widgets.OK : qrStatusKind == 2 ? Widgets.DANGER : Widgets.muted());
        }
        if (qrStartBtn != null) {
            qrStartBtn.setEnabled(!qrBusy);
            qrStartBtn.setText(qrBusy ? "获取中…" : (qrActive ? "刷新二维码" : "获取登录二维码"));
        }
        if (qrFrameBox != null) {
            // 只在二维码本身或占位状态变化时重建 ImageView，避免每次轮询都重画导致二维码闪烁。
            String key = !isEmpty(qrImageUrl)
                    ? "img:" + qrImageUrl
                    : qrExpired ? "expired" : qrBusy ? "busy" : "idle";
            if (!key.equals(qrRenderedKey)) {
                qrRenderedKey = key;
                qrFrameBox.removeAllViews();
                if (!isEmpty(qrImageUrl)) {
                    ImageView iv = new ImageView(act);
                    iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                    lp.setMargins(dp(8), dp(8), dp(8), dp(8));
                    qrFrameBox.addView(iv, lp);
                    Ui.loadImage(iv, qrImageUrl);
                } else {
                    TextView ph = Widgets.tv(act, qrExpired ? "二维码已失效\n请重新获取" : qrBusy ? "正在获取二维码…" : "选择渠道后点击\n「获取登录二维码」", 12.5f, 0xFF5D6B7A, false);
                    ph.setGravity(Gravity.CENTER);
                    qrFrameBox.addView(ph, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                }
            }
        }
    }

    private void startQr(String channel) {
        if (qrBusy || act == null) return;
        handler.removeCallbacks(qrTick);
        final int gen = ++qrGen;
        qrChannel = channel == null || channel.isEmpty() ? "wechatmini" : channel;
        qrActive = false;
        qrBusy = true;
        qrExpired = false;
        qrTickInFlight = false;
        qrImageUrl = "";
        qrUid = "";
        qrStatusText = "正在获取二维码…";
        qrStatusKind = 0;
        updateQrWidgets();
        core.async(() -> core.meta.qrStart(qrChannel), new Core.Cb<Models.QRStart>() {
            @Override
            public void ok(Models.QRStart s) {
                if (gen != qrGen || !isAdded() || !alive) return;
                qrBusy = false;
                if (s == null || isEmpty(s.uid)) {
                    qrStatusText = "获取二维码失败";
                    qrStatusKind = 2;
                    updateQrWidgets();
                    return;
                }
                if (s.channels != null && !s.channels.isEmpty()) qrChannels = s.channels;
                qrUid = s.uid;
                qrImageUrl = s.image == null ? "" : s.image;
                qrStatusText = "等待手机扫码…";
                qrStatusKind = 1;
                qrActive = true;
                if ("pan115".equals(tab)) renderTab();
                handler.post(qrTick);
            }

            @Override
            public void fail(ApiException e) {
                if (gen != qrGen || !isAdded()) return;
                qrBusy = false;
                qrStatusText = Ui.errText(e);
                qrStatusKind = 2;
                updateQrWidgets();
            }
        });
    }

    private void finishQrLogin() {
        core.async(() -> core.refreshBoot(), new Core.Cb<Models.Bootstrap>() {
            @Override
            public void ok(Models.Bootstrap b) {
                qrShow = false;
                qrStatusText = "";
                qrStatusKind = 0;
                toast("115 登录成功，Cookie 已保存");
                if ("pan115".equals(tab) && alive) renderTab();
                // 顺手把头像 / 容量 / VIP 拉回来，登录后直接显示完整账号卡片。
                refresh115Account(true);
            }

            @Override
            public void fail(ApiException e) {
                qrShow = false;
                toast("115 登录成功");
                if ("pan115".equals(tab) && alive) renderTab();
                refresh115Account(true);
            }
        });
    }

    private void refresh115Account() {
        refresh115Account(false);
    }

    private void refresh115Account(final boolean silent) {
        core.async(() -> core.meta.account115(), new Core.Cb<Models.AccountResponse>() {
            @Override
            public void ok(Models.AccountResponse r) {
                if (core.boot != null && core.boot.pan115 != null) {
                    if (r != null && r.account != null) {
                        core.boot.pan115.account = r.account;
                        core.boot.pan115.hasCookie = true;
                    }
                }
                if (r != null && !isEmpty(r.warning)) toast(r.warning);
                else if (!silent) toast("账号信息已更新");
                if ("pan115".equals(tab) && alive) renderTab();
            }

            @Override
            public void fail(ApiException e) {
                if (!silent) toast("刷新失败：" + Ui.errText(e));
            }
        });
    }

    private void logout115() {
        if (act == null) return;
        new AlertDialog.Builder(act).setTitle("退出 115 登录？").setMessage("退出后将无法转存 115 分享链接与 302 直连播放，直到重新登录。")
                .setNegativeButton("取消", null).setPositiveButton("退出登录", (d, w) -> core.async(() -> {
                    core.meta.logout115();
                    return true;
                }, new Core.Cb<Boolean>() {
                    @Override
                    public void ok(Boolean v) {
                        if (core.boot != null && core.boot.pan115 != null) {
                            core.boot.pan115.hasCookie = false;
                            core.boot.pan115.cookie = "";
                            core.boot.pan115.account = null;
                        }
                        qrShow = true;
                        toast("已退出 115 登录");
                        if ("pan115".equals(tab) && alive) renderTab();
                    }

                    @Override
                    public void fail(ApiException e) {
                        toast("退出失败：" + Ui.errText(e));
                    }
                })).show();
    }

    private void renderPan115() {
        Models.Pan115Info pan = core.boot != null && core.boot.pan115 != null ? core.boot.pan115 : new Models.Pan115Info();
        final boolean has = pan.hasCookie;
        final Models.Account115 acc = pan.account;
        LinearLayout c = card("115 网盘", "扫码登录后自动保存 Cookie，用于 115 分享转存与 302 直链播放；账号信息仅展示头像、昵称、容量与到期时间，不展示手机号。");
        if (has) {
            if (acc != null) {
                LinearLayout top = Widgets.hbox(act);
                top.setGravity(Gravity.TOP);
                FrameLayout avBox = new FrameLayout(act);
                avBox.setBackground(Ui.circle(Widgets.panel2()));
                avBox.setClipToOutline(true);
                if (!isEmpty(acc.face)) {
                    ImageView av = new ImageView(act);
                    av.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    Ui.loadImage(av, acc.face);
                    avBox.addView(av, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                } else {
                    TextView ini = Widgets.tv(act, isEmpty(acc.userName) ? "1" : acc.userName.substring(0, 1).toUpperCase(Locale.ROOT), 18, Widgets.muted(), true);
                    ini.setGravity(Gravity.CENTER);
                    avBox.addView(ini, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                }
                LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(dp(52), dp(52));
                al.rightMargin = dp(12);
                top.addView(avBox, al);
                LinearLayout main = Widgets.vbox(act);
                String vipLabel = acc.forever ? "永久 VIP" : (acc.vip > 0 ? "VIP" + acc.vip : "普通用户");
                TextView name = Widgets.tv(act, (isEmpty(acc.userName) ? "115 用户" : acc.userName) + "  ·  " + vipLabel + "  ·  ✓ 已登录", 14, Widgets.text(), true);
                main.addView(name);
                TextView uidTv = Widgets.hint(act, "115 账号 UID " + (isEmpty(acc.userId) ? "—" : acc.userId) + " · 为保护隐私，不展示手机号");
                uidTv.setPadding(0, dp(2), 0, dp(8));
                main.addView(uidTv);
                long total = acc.spaceTotal, use = acc.spaceUse, remain = acc.spaceRemain > 0 ? acc.spaceRemain : Math.max(0, total - use);
                int pct = total > 0 ? (int) Math.min(100, Math.round(use * 100.0 / total)) : 0;
                ProgressBar cap = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
                cap.setMax(100);
                cap.setProgress(pct);
                cap.setProgressTintList(android.content.res.ColorStateList.valueOf(Widgets.accent()));
                cap.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Ui.alpha(Widgets.muted(), 0.25f)));
                main.addView(cap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10)));
                TextView capTxt = Widgets.hint(act, "已用 " + Fmt.fmtSize(use) + " · 共 " + (total > 0 ? Fmt.fmtSize(total) : "未知") + " · 剩余 " + Fmt.fmtSize(remain) + "（" + pct + "%）");
                capTxt.setPadding(0, dp(4), 0, 4);
                main.addView(capTxt);
                top.addView(main, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                c.addView(top);
                Widgets.Flow st = flow(c);
                st.setPadding(0, dp(6), 0, 0);
                flowChip(st, "总容量 " + (total > 0 ? Fmt.fmtSize(total) : "—"), false, () -> {});
                flowChip(st, "已使用 " + (total > 0 ? Fmt.fmtSize(use) : "—"), false, () -> {});
                flowChip(st, "到期时间 " + Fmt.expireText(acc), false, () -> {});
                flowChip(st, "更新于 " + (isEmpty(acc.updatedAt) ? "—" : Fmt.fmtDate(acc.updatedAt)), false, () -> {});
                Widgets.Flow af = actions(c);
                flowBtn(af, "刷新账号信息", false, v -> refresh115Account());
                flowBtn(af, "退出登录", false, v -> logout115());
            } else {
                cardWarn(c, "已配置 115 Cookie。点击刷新可从 115 获取头像、昵称、容量与到期时间。", Widgets.muted());
                Widgets.Flow af = actions(c);
                flowBtn(af, "刷新账号信息", false, v -> refresh115Account());
                flowBtn(af, "退出登录", false, v -> logout115());
            }
        } else {
            cardWarn(c, "尚未登录 115 网盘。扫码登录或粘贴 Cookie 后才能转存 115 分享链接并生成 STRM。", Widgets.WARN);
        }
        if (has) {
            Widgets.Flow sf = actions(c);
            flowBtn(sf, qrShow ? "收起扫码登录" : "重新扫码 / 切换账号", false, v -> {
                qrShow = !qrShow;
                renderTab();
            });
        }
        boolean showQR = !has || qrShow;
        if (showQR) {
            loadQrChannels();
            LinearLayout qc = card("扫码登录 115 网盘", "选择扫码渠道后获取登录二维码，用对应 App 扫一扫并确认登录。");
            qc.addView(Widgets.label(act, "扫码渠道"));
            Widgets.Flow chf = flow(qc);
            List<Models.QRChannel> chs = qrChannels;
            if (chs == null || chs.isEmpty()) {
                chs = new ArrayList<>();
                chs.add(newChannel("wechatmini", "微信小程序"));
                chs.add(newChannel("alipaymini", "支付宝小程序"));
                chs.add(newChannel("web", "网页"));
            }
            for (final Models.QRChannel ch : chs) {
                flowChip(chf, ch.label == null || ch.label.isEmpty() ? ch.key : ch.label, ch.key.equals(qrChannel), () -> {
                    qrChannel = ch.key;
                    renderTab();
                });
            }
            LinearLayout qrRow = Widgets.hbox(act);
            qrRow.setGravity(Gravity.TOP);
            qrFrameBox = new FrameLayout(act);
            qrFrameBox.setBackground(Ui.roundRect(act, 0xFFFFFFFF, 12));
            qrRenderedKey = "";
            int qs = dp(168);
            LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(qs, qs);
            qlp.rightMargin = dp(12);
            qrRow.addView(qrFrameBox, qlp);
            LinearLayout side = Widgets.vbox(act);
            qrStatusTv = Widgets.tv(act, "", 12.5f, Widgets.muted(), false);
            side.addView(qrStatusTv);
            TextView steps = Widgets.hint(act, "1. 用 115 手机 App（或所选渠道的 App）扫一扫二维码\n2. 在手机上点击「允许 / 确认登录」\n3. 登录成功后自动保存 Cookie 并刷新账号信息");
            steps.setPadding(0, dp(8), 0, dp(10));
            side.addView(steps);
            qrStartBtn = Widgets.btn(act, "获取登录二维码", true, v -> startQr(qrChannel));
            side.addView(qrStartBtn);
            qrRow.addView(side, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            qc.addView(qrRow);
            updateQrWidgets();
        }
        LinearLayout mc = card("或手动填写 Cookie", "从已登录 115 的浏览器请求头中复制 Cookie（需包含 UID、CID、SEID，KID 可选）。当前状态：" + (has ? "已配置 Cookie" : "未配置 Cookie") + "。");
        EditText cookieIn = Widgets.input(act, "UID=xxx; CID=xxx; SEID=xxx; KID=xxx", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        cookieIn.setSingleLine(false);
        cookieIn.setGravity(Gravity.TOP | Gravity.START);
        cookieIn.setMinLines(3);
        cookieIn.setMaxLines(6);
        mc.addView(cookieIn);
        Widgets.Flow mf = actions(mc);
        flowBtn(mf, "保存并验证 Cookie", true, v -> {
            final String ck = Ui.raw(cookieIn).trim();
            if (ck.isEmpty()) {
                toast("请粘贴 115 Cookie");
                return;
            }
            core.async(() -> {
                core.meta.savePanCookie(ck);
                core.refreshBoot();
                return true;
            }, new Core.Cb<Boolean>() {
                @Override
                public void ok(Boolean x) {
                    qrShow = false;
                    toast("115 Cookie 已保存");
                    if ("pan115".equals(tab) && alive) renderTab();
                }

                @Override
                public void fail(ApiException e) {
                    toast("保存失败：" + Ui.errText(e));
                }
            });
        });
    }

    private static Models.QRChannel newChannel(String key, String label) {
        Models.QRChannel c = new Models.QRChannel();
        c.key = key;
        c.label = label;
        return c;
    }

    // ------------------------------------------------------------------
    // Cue cloud search gateway
    // ------------------------------------------------------------------
    private void renderCue() {
        Models.CueConfig cue = core.boot != null && core.boot.cue != null ? core.boot.cue : new Models.CueConfig();
        LinearLayout c = card("Cue 检索网关", "资源检索对接 Mukicheung/Cue 云端网关：POST /v1/search 列出磁力候选，点击「复制」或「115云下载」时才用 ref 调 POST /v1/resolve 换取真实 magnet:?xt=urn:btih。内置主备镜像自动故障切换，无需账号密码。");
        cardHint(c, "默认主网关：" + (isEmpty(cue.primary) ? app.metastream.core.CueGateway.PRIMARY : cue.primary)
                + "\n默认备用网关：" + (isEmpty(cue.fallback) ? app.metastream.core.CueGateway.FALLBACK : cue.fallback));
        final EditText base = Widgets.input(act, "留空使用内置主备网关", cue.baseUrl == null ? "" : cue.baseUrl, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        field(c, "自定义网关地址（可选，HTTPS）", base);
        final EditText token = Widgets.password(act, cue.hasToken ? "已保存，留空则不修改" : "可选 Bearer Token", "");
        field(c, "访问令牌（可选）", token);
        cardHint(c, "填写自定义 HTTPS 网关时优先使用该地址，不可用时自动回落到内置主备镜像；查找阶段只调用 /v1/search，不预取真实磁力。");
        Widgets.Flow f = actions(c);
        flowBtn(f, "保存网关配置", true, v -> {
            final String b = Ui.str(base), t = Ui.raw(token);
            core.async(() -> {
                core.meta.saveCue(b, t);
                core.refreshBoot();
                return true;
            }, new Core.Cb<Boolean>() {
                @Override
                public void ok(Boolean x) {
                    toast("Cue 网关配置已保存");
                    if ("cue".equals(tab) && alive) renderTab();
                }

                @Override
                public void fail(ApiException e) {
                    toast("保存失败：" + Ui.errText(e));
                }
            });
        });
    }

    // ------------------------------------------------------------------
    // TMDB
    // ------------------------------------------------------------------
    private void renderTmdb() {
        Models.TMDBConfig tm = core.boot != null && core.boot.tmdb != null ? core.boot.tmdb : new Models.TMDBConfig();
        if (tmdbLang == null || tmdbLang.isEmpty()) tmdbLang = isEmpty(tm.language) ? "zh-CN" : tm.language;
        LinearLayout c = card("TMDB 与专属代理", "TMDB 接口与图片全部经过这里配置的代理访问；豆瓣来源不使用代理，直连抓取。");
        final EditText key = Widgets.password(act, "32 位 api_key", tm.apiKey == null ? "" : tm.apiKey);
        field(c, "TMDB API Key（v3）", key);
        final EditText token = Widgets.password(act, "填写后优先使用 Bearer 认证", tm.accessToken == null ? "" : tm.accessToken);
        field(c, "TMDB 访问令牌（v4 Read Access Token，可选）", token);
        final EditText proxy = Widgets.input(act, "http://127.0.0.1:7890（留空则直连）", tm.proxy == null ? "" : tm.proxy, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        field(c, "专属代理地址", proxy);
        cardHint(c, "支持 HTTP/HTTPS 代理，例如 Clash / v2rayN 的本地端口。TMDB API 与图片请求都会经过此代理。");
        c.addView(Widgets.label(act, "界面语言"));
        Widgets.Flow lf = flow(c);
        String[][] langs = {{"zh-CN", "简体中文 zh-CN"}, {"zh-TW", "繁体中文 zh-TW"}, {"en-US", "English en-US"}, {"ja-JP", "日本語 ja-JP"}};
        for (final String[] l : langs) {
            flowChip(lf, l[1], l[0].equals(tmdbLang), () -> {
                tmdbLang = l[0];
                renderTab();
            });
        }
        final EditText apiBase = Widgets.input(act, "https://api.themoviedb.org/3", tm.apiBase == null ? "" : tm.apiBase, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        field(c, "API 地址", apiBase);
        final EditText imgBase = Widgets.input(act, "https://image.tmdb.org/t/p", tm.imageBase == null ? "" : tm.imageBase, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        field(c, "图片地址", imgBase);
        tmdbPingTv = Widgets.tv(act, tmdbPingText, 12.5f, tmdbPingText.startsWith("Ping 成功") ? Widgets.OK : tmdbPingText.startsWith("Ping 失败") ? Widgets.DANGER : Widgets.muted(), false);
        tmdbPingTv.setPadding(dp(4), dp(4), 0, dp(4));
        c.addView(tmdbPingTv);
        Widgets.Flow f = actions(c);
        flowBtn(f, "保存配置", true, v -> {
            final Models.TMDBConfig cfg = new Models.TMDBConfig();
            cfg.apiKey = Ui.str(key);
            cfg.accessToken = Ui.str(token);
            cfg.proxy = Ui.str(proxy);
            cfg.apiBase = Ui.str(apiBase);
            cfg.imageBase = Ui.str(imgBase);
            cfg.language = tmdbLang;
            core.async(() -> {
                core.meta.saveTmdb(cfg);
                core.refreshBoot();
                return true;
            }, new Core.Cb<Boolean>() {
                @Override
                public void ok(Boolean x) {
                    toast("TMDB 配置已保存");
                    tmdbPingText = "";
                    if ("tmdb".equals(tab) && alive) renderTab();
                }

                @Override
                public void fail(ApiException e) {
                    toast("保存失败：" + Ui.errText(e));
                }
            });
        });
        flowBtn(f, "测试 Ping", false, v -> {
            if (tmdbPingTv != null) {
                tmdbPingTv.setText("正在测试 TMDB 连接…");
                tmdbPingTv.setTextColor(Widgets.muted());
            }
            core.async(() -> core.meta.tmdbPing(), new Core.Cb<Models.TMDBCheck>() {
                @Override
                public void ok(Models.TMDBCheck r) {
                    if (r == null) {
                        tmdbPingText = "Ping 失败：服务器未返回结果";
                    } else if (r.ok) {
                        tmdbPingText = "Ping 成功 · " + r.latencyMs + " ms" + (isEmpty(r.message) ? "" : " · " + r.message);
                    } else {
                        tmdbPingText = "Ping 失败：" + (!isEmpty(r.error) ? r.error : (!isEmpty(r.message) ? r.message : "未知错误"));
                    }
                    if (tmdbPingTv != null) {
                        tmdbPingTv.setText(tmdbPingText);
                        tmdbPingTv.setTextColor(tmdbPingText.startsWith("Ping 成功") ? Widgets.OK : Widgets.DANGER);
                    }
                    toast(tmdbPingText);
                }

                @Override
                public void fail(ApiException e) {
                    tmdbPingText = "Ping 失败：" + Ui.errText(e);
                    if (tmdbPingTv != null) {
                        tmdbPingTv.setText(tmdbPingText);
                        tmdbPingTv.setTextColor(Widgets.DANGER);
                    }
                    toast(tmdbPingText);
                }
            });
        });
    }

    // ------------------------------------------------------------------
    // Playback & hardware acceleration
    // ------------------------------------------------------------------
    private void renderHwInto(LinearLayout card, Models.HWCache hw) {
        if (hw == null) {
            cardHint(card, "尚未检测");
            return;
        }
        if (!hw.ffmpegOk) {
            cardWarn(card, "内置 ffmpeg 不可用：" + (isEmpty(hw.message) ? "未知原因" : hw.message) + "\n已内置 ffmpeg，出现此提示说明解压或执行失败。请检查数据目录的 bin 子目录是否可写，或查看服务端日志。", Widgets.WARN);
            return;
        }
        Widgets.Flow bf = flow(card);
        bf.setPadding(0, dp(2), 0, dp(4));
        flowChip(bf, "✓ ffmpeg 可用", true, () -> {});
        if (!isEmpty(hw.ffmpegVersion)) flowChip(bf, hw.ffmpegVersion, false, () -> {});
        if (!isEmpty(hw.ffmpegPath)) cardHint(card, "路径：" + hw.ffmpegPath);
        card.addView(Widgets.label(act, "检测到的显卡（核显 / 独显）"));
        List<Models.GPU> gpus = hw.gpus == null ? new ArrayList<>() : hw.gpus;
        boolean isLinux = "linux".equalsIgnoreCase(hw.platform);
        if (gpus.isEmpty()) {
            cardHint(card, isLinux ? "未检测到 Intel / AMD / NVIDIA 显卡（请检查核显驱动或容器权限）" : "未检测到显卡信息（驱动未上报）");
        } else {
            for (Models.GPU g : gpus) {
                LinearLayout gc = Widgets.vbox(act);
                gc.setBackground(Ui.roundRectStroke(act, Widgets.panel2(), Widgets.border(), 10, 1));
                gc.setPadding(dp(10), dp(8), dp(10), dp(8));
                LinearLayout.LayoutParams glp = Widgets.matchWrap();
                glp.bottomMargin = dp(6);
                gc.setLayoutParams(glp);
                Widgets.Flow gf = flow(gc);
                flowChip(gf, isEmpty(g.kind) ? "显卡" : g.kind, "独显".equals(g.kind), () -> {});
                flowChip(gf, (isEmpty(g.vendor) ? "未知厂商" : g.vendor.toUpperCase(Locale.ROOT)), false, () -> {});
                gc.addView(Widgets.tv(act, isEmpty(g.name) ? "未知显卡" : g.name, 13, Widgets.text(), true));
                StringBuilder sb = new StringBuilder();
                if (g.vram > 0) sb.append("显存 ").append(Fmt.fmtSize(g.vram));
                if (!isEmpty(g.driver)) sb.append(sb.length() > 0 ? " · " : "").append("驱动 ").append(g.driver);
                if (sb.length() > 0) gc.addView(Widgets.hint(act, sb.toString()));
                card.addView(gc);
            }
        }
        if (!isEmpty(hw.qsvDevice)) cardHint(card, "QSV 渲染设备：" + hw.qsvDevice);
        card.addView(Widgets.label(act, "硬件编码器实测"));
        String[][] encKeys = {{"nvenc", "NVIDIA NVENC（独显）"}, {"qsv", "Intel Quick Sync（核显/Arc）"}, {"amf", "AMD AMF（独显/核显）"}, {"videotoolbox", "Apple VideoToolbox"}, {"software", "软件编码 libx264"}};
        for (String[] ek : encKeys) {
            boolean yes = hw.encoders != null && Boolean.TRUE.equals(hw.encoders.get(ek[0]));
            boolean rec = ek[0].equals(hw.recommended);
            LinearLayout row = Widgets.hbox(act);
            row.setPadding(0, dp(5), 0, dp(5));
            TextView st = Widgets.tv(act, yes ? "✓" : "✗", 14, yes ? Widgets.OK : Widgets.DANGER, true);
            st.setMinWidth(dp(24));
            row.addView(st);
            row.addView(Widgets.tv(act, ek[1], 13, Widgets.text(), false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (rec) row.addView(Widgets.chip(act, "推荐", true, null));
            card.addView(row);
        }
        if (hw.hwaccels != null && !hw.hwaccels.isEmpty()) {
            StringBuilder sb = new StringBuilder("ffmpeg 硬件加速方式：");
            for (int i = 0; i < hw.hwaccels.size(); i++) {
                if (i > 0) sb.append(" ");
                sb.append(hw.hwaccels.get(i));
            }
            cardHint(card, sb.toString());
        }
        if (!isEmpty(hw.checkedAt)) cardHint(card, "检测时间：" + Fmt.fmtDateTime(hw.checkedAt));
    }

    private void renderPlay() {
        if (core.isLocalMode()) {
            renderLocalPlay();
            return;
        }
        Models.PlayConfig pl = core.boot != null && core.boot.play != null ? core.boot.play : new Models.PlayConfig();
        if (playEncoder == null || playEncoder.isEmpty()) playEncoder = isEmpty(pl.encoder) ? "auto" : pl.encoder;
        if (playQuality == null || playQuality.isEmpty()) playQuality = isEmpty(pl.quality) ? "1080" : pl.quality;

        LinearLayout c1 = card("播放行为", "非 ISO 文件默认先 302 跳转 115 CDN；302 失败默认不自动回退到服务器中转/转码。");
        c1.addView(switchRow("302 失败自动回退服务器转封装 / 转码", "默认关闭：302 直连失败时只提示，可用外部播放器直接播 115 原画，或手动点击转封装兜底。开启后会占用 NAS 上行带宽。", playDirectFallback, true, v -> playDirectFallback = v));

        LinearLayout c2 = card("转码与硬件加速", "已内置 ffmpeg / ffprobe，无需填写路径；自动优先独显 NVENC，其次核显 QSV / AMF。");
        c2.addView(Widgets.label(act, "硬件编码器"));
        Widgets.Flow ef = flow(c2);
        String[][] encs = {{"auto", "自动选择（推荐）"}, {"nvenc", "NVIDIA NVENC"}, {"qsv", "Intel Quick Sync (QSV)"}, {"amf", "AMD AMF"}, {"videotoolbox", "Apple VideoToolbox"}, {"software", "软件编码 x264（兼容优先）"}};
        for (final String[] e : encs) {
            flowChip(ef, e[1], e[0].equals(playEncoder), () -> {
                playEncoder = e[0];
                renderTab();
            });
        }
        c2.addView(Widgets.label(act, "转码画质上限"));
        Widgets.Flow qf = flow(c2);
        String[][] qs = {{"original", "原画（不缩放）"}, {"1080", "1080P"}, {"720", "720P"}, {"480", "480P"}};
        for (final String[] q : qs) {
            flowChip(qf, q[1], q[0].equals(playQuality), () -> {
                playQuality = q[0];
                renderTab();
            });
        }
        c2.addView(Widgets.spacer(act, 6));
        c2.addView(Widgets.label(act, "硬件加速检测结果"));
        Models.HWCache hw = pl.hwCache != null ? pl.hwCache : (core.boot != null ? core.boot.hw : null);
        renderHwInto(c2, hw);
        Widgets.Flow f2 = actions(c2);
        flowBtn(f2, "保存并重新检测", true, v -> savePlaySettings());
        flowBtn(f2, "仅重新检测硬件", false, v -> refreshHw());

        LinearLayout c3 = card("存储路径与字幕", "STRM 输出目录、ISO 缓存目录与在线字幕搜索 Key（三端共用）。");
        plStrmEt = Widgets.input(act, "./data/strm", isEmpty(pl.strmDir) ? "./data/strm" : pl.strmDir);
        field(c3, "STRM 输出目录", plStrmEt);
        plCacheEt = Widgets.input(act, "./data/cache", isEmpty(pl.cacheDir) ? "./data/cache" : pl.cacheDir);
        field(c3, "ISO 缓存目录", plCacheEt);
        plPublicEt = Widgets.input(act, "例如 http://192.168.1.10:8080（留空则使用当前访问地址）", pl.publicUrl == null ? "" : pl.publicUrl, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        field(c3, "对外访问地址（可选，用于写入 STRM）", plPublicEt);
        plSubKeyEt = Widgets.password(act, "留空则用本地上传 / 字幕链接导入（无需 Key）", pl.subKey == null ? "" : pl.subKey);
        field(c3, "在线字幕搜索 API Key（OpenSubtitles）", plSubKeyEt);
        cardHint(c3, "可在 opensubtitles.com 免费注册后于 API Consumers 页面生成；下载过的字幕缓存 6 小时。");
        Widgets.Flow f3 = actions(c3);
        flowBtn(f3, "保存设置", true, v -> savePlaySettings());
    }

    private void savePlaySettings() {
        if (act == null) return;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("encoder", isEmpty(playEncoder) ? "auto" : playEncoder);
        body.put("quality", isEmpty(playQuality) ? "1080" : playQuality);
        body.put("strmDir", plStrmEt != null ? Ui.str(plStrmEt) : "");
        body.put("cacheDir", plCacheEt != null ? Ui.str(plCacheEt) : "");
        body.put("publicUrl", plPublicEt != null ? Ui.str(plPublicEt) : "");
        body.put("directFallback", playDirectFallback);
        final String subKey = plSubKeyEt != null ? Ui.str(plSubKeyEt) : null;
        core.async(() -> {
            core.meta.savePlay(body);
            if (subKey != null) core.meta.saveSubtitleKey(subKey);
            core.refreshBoot();
            return true;
        }, new Core.Cb<Boolean>() {
            @Override
            public void ok(Boolean x) {
                toast("播放设置已保存");
                if ("play".equals(tab) && alive) renderTab();
            }

            @Override
            public void fail(ApiException e) {
                toast("保存失败：" + Ui.errText(e));
            }
        });
    }

    private void refreshHw() {
        toast("正在检测硬件加速…");
        core.async(() -> core.meta.hwaccelRefresh(), new Core.Cb<Models.HWCache>() {
            @Override
            public void ok(Models.HWCache hw) {
                if (hw != null && core.boot != null) {
                    core.boot.hw = hw;
                    if (core.boot.play != null) core.boot.play.hwCache = hw;
                    if (hw.ffmpegOk) toast("检测完成：推荐编码器 " + Fmt.encoderLabel(hw.recommended));
                    else toast(isEmpty(hw.message) ? "未检测到可用的 ffmpeg" : hw.message);
                }
                if ("play".equals(tab) && alive) renderTab();
            }

            @Override
            public void fail(ApiException e) {
                toast("检测失败：" + Ui.errText(e));
            }
        });
    }

    // ------------------------------------------------------------------
    // Dirs & categories
    // ------------------------------------------------------------------
    private void renderDirs() {
        Models.Bootstrap b = core.boot;
        String mount = b == null || isEmpty(b.mount) ? "MetaStream" : b.mount;
        if (dirMode == null || dirMode.isEmpty()) dirMode = b != null && !isEmpty(b.categoryMode) ? b.categoryMode : "moviepilot";
        String strmDir = b != null && b.play != null && !isEmpty(b.play.strmDir) ? b.play.strmDir : "./data/strm";
        LinearLayout c = card("网盘与 STRM 目录分类", "参考 MoviePilot 默认规则，将转存、云下载和 STRM 放入 电影/电视剧 → 二级分类 → 片名 (年份) 目录。");
        final EditText mountEt = Widgets.input(act, "MetaStream", mount);
        field(c, "115 挂载目录名", mountEt);
        cardHint(c, "位于网盘根目录下，例如 /" + mount);
        c.addView(Widgets.label(act, "分类模式"));
        Widgets.Flow mf = flow(c);
        flowChip(mf, "MoviePilot 分类（推荐）", "moviepilot".equals(dirMode), () -> {
            dirMode = "moviepilot";
            renderTab();
        });
        flowChip(mf, "平铺（仅挂载目录）", "flat".equals(dirMode), () -> {
            dirMode = "flat";
            renderTab();
        });
        if (!isEmpty(dirResultText)) {
            TextView rt = Widgets.tv(act, dirResultText, 12.5f, Widgets.OK, true);
            rt.setPadding(0, dp(8), 0, 0);
            c.addView(rt);
        }
        Widgets.Flow f = actions(c);
        flowBtn(f, "保存目录设置", true, v -> {
            final String m = Ui.str(mountEt);
            final String mode = dirMode;
            core.async(() -> {
                core.meta.saveLibraryConfig(m, mode, null);
                core.refreshBoot();
                return true;
            }, new Core.Cb<Boolean>() {
                @Override
                public void ok(Boolean x) {
                    toast("目录设置已保存");
                    if ("dirs".equals(tab) && alive) renderTab();
                }

                @Override
                public void fail(ApiException e) {
                    toast("保存失败：" + Ui.errText(e));
                }
            });
        });
        flowBtn(f, "整理现有 STRM", false, v -> core.async(() -> core.meta.organizeStrm(), new Core.Cb<Models.OrganizeResult>() {
            @Override
            public void ok(Models.OrganizeResult r) {
                int updated = r == null ? 0 : r.updated;
                String root = r == null || r.root == null ? "" : r.root;
                dirResultText = "已整理 " + updated + " 个 STRM 文件" + (isEmpty(root) ? "" : " · 根目录 " + root);
                toast(dirResultText);
                if ("dirs".equals(tab) && alive) renderTab();
            }

            @Override
            public void fail(ApiException e) {
                toast("整理失败：" + Ui.errText(e));
            }
        }));
        cardHint(c, "电影：动画电影 / 华语电影 / 外语电影\n剧集：国漫 / 日番 / 纪录片 / 儿童 / 综艺 / 国产剧 / 欧美剧 / 日韩剧 / 未分类\nSTRM 输出目录：" + strmDir + "（剧集写入 Season XX 子目录；在「播放与加速」中修改 STRM 目录）");
    }

    // ------------------------------------------------------------------
    // Auto plan
    // ------------------------------------------------------------------
    private void startApPoll() {
        handler.removeCallbacks(apPoll);
        if (attached && "autoplan".equals(tab) && apGet != null) handler.postDelayed(apPoll, 1800);
    }

    private void stopApPoll() {
        handler.removeCallbacks(apPoll);
    }

    private static Models.AutoPriority copyPriority(Models.AutoPriority p) {
        Models.AutoPriority c = new Models.AutoPriority();
        if (p == null) return c;
        c.enabled = p.enabled;
        c.resolution = p.resolution;
        c.minResolution = p.minResolution;
        c.format = p.format;
        c.disc = p.disc;
        c.audio = p.audio;
        c.kind = p.kind;
        c.prefer115 = p.prefer115;
        return c;
    }

    private void loadAutoPlan(final boolean initial) {
        if (apLoading) return;
        apLoading = true;
        apError = "";
        if (initial && "autoplan".equals(tab) && alive) renderTab();
        core.async(() -> core.meta.autoPlan(), new Core.Cb<Models.AutoPlanGet>() {
            @Override
            public void ok(Models.AutoPlanGet r) {
                apLoading = false;
                if (r != null) {
                    apGet = r;
                    apProgress = r.status;
                    if (r.config != null) {
                        if (core.boot != null) core.boot.autoPlan = r.config;
                        if (prioDraft == null) prioDraft = copyPriority(r.config.priority);
                    }
                }
                if ("autoplan".equals(tab) && alive) {
                    renderTab();
                    startApPoll();
                }
            }

            @Override
            public void fail(ApiException e) {
                apLoading = false;
                apError = Ui.errText(e);
                if ("autoplan".equals(tab) && alive) renderTab();
            }
        });
    }

    private void updateApProgress(Models.AutoPlanStatus st) {
        if (apProgressBox != null && act != null) {
            apProgressBox.removeAllViews();
            StringBuilder line = new StringBuilder();
            if (st.running) {
                line.append("自动转存进行中");
                if (!isEmpty(st.stage)) line.append(" · ").append(st.stage);
                if (!isEmpty(st.current)) line.append(" · ").append(st.current);
                if (st.total > 0) line.append(" · ").append(st.processed).append("/").append(st.total);
            } else {
                line.append("当前空闲");
                if (!isEmpty(st.lastResult)) line.append(" · ").append(st.lastResult);
            }
            TextView lt = Widgets.tv(act, line.toString(), 13.5f, st.running ? Widgets.accent() : Widgets.text(), true);
            lt.setLineSpacing(0, 1.25f);
            apProgressBox.addView(lt);
            if (st.running) {
                ProgressBar pb = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
                pb.setMax(100);
                pb.setProgress(st.total > 0 ? (int) Math.min(100, Math.round(st.processed * 100.0 / st.total)) : 0);
                pb.setProgressTintList(android.content.res.ColorStateList.valueOf(Widgets.accent()));
                pb.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Ui.alpha(Widgets.muted(), 0.25f)));
                LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10));
                plp.topMargin = dp(8);
                apProgressBox.addView(pb, plp);
            }
            Widgets.Flow sf = flow(apProgressBox);
            sf.setPadding(0, dp(8), 0, 0);
            flowChip(sf, "已扫描 " + st.scanned, false, () -> {});
            flowChip(sf, "已转存 " + st.transferred, st.transferred > 0, () -> {});
            flowChip(sf, "跳过 " + st.skipped, false, () -> {});
            flowChip(sf, "失败 " + st.failed, st.failed > 0, () -> {});
            flowChip(sf, "缓存跳过 " + st.cachedSkip, false, () -> {});
            flowChip(sf, "待处理 " + st.queueLen, false, () -> {});
            if (apGet != null) flowChip(sf, "跳过缓存 " + apGet.seenCount + " 条", false, () -> {});
            StringBuilder times = new StringBuilder();
            if (!isEmpty(st.lastRunAt)) times.append("上次运行：").append(Fmt.fmtDateTime(st.lastRunAt));
            if (!isEmpty(st.nextRunAt)) times.append(times.length() > 0 ? " · " : "").append("下次计划：").append(Fmt.fmtDateTime(st.nextRunAt));
            if (times.length() > 0) {
                TextView tt = Widgets.hint(act, times.toString());
                tt.setPadding(0, dp(4), 0, dp(2));
                apProgressBox.addView(tt);
            }
        }
        if (apHistoryBox != null && act != null) {
            apHistoryBox.removeAllViews();
            List<Models.AutoPlanHistoryItem> hist = st.history == null ? new ArrayList<>() : st.history;
            if (hist.isEmpty()) {
                apHistoryBox.addView(Widgets.hint(act, "暂无执行记录"));
            } else {
                int shown = 0;
                for (Models.AutoPlanHistoryItem h : hist) {
                    if (shown >= 25) break;
                    shown++;
                    LinearLayout hc = Widgets.card(act);
                    hc.setPadding(dp(10), dp(8), dp(10), dp(8));
                    String actLabel = "transferred".equals(h.action) || "transferred".equals(h.action) ? "已转存" : h.action;
                    LinearLayout top = Widgets.hbox(act);
                    top.addView(Widgets.tv(act, isEmpty(h.title) ? "（无标题）" : h.title, 12.5f, Widgets.text(), true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    String badge = !isEmpty(h.action) ? h.action : "记录";
                    TextView bt = Widgets.tv(act, badge, 10.5f, Widgets.accent(), true);
                    bt.setBackground(Ui.roundRect(act, Ui.alpha(Widgets.accent(), 0.15f), 6));
                    bt.setPadding(dp(6), dp(2), dp(6), dp(2));
                    top.addView(bt);
                    hc.addView(top);
                    StringBuilder sb = new StringBuilder();
                    if (!isEmpty(h.ruleName)) sb.append("规则 ").append(h.ruleName);
                    if (!isEmpty(h.kind)) sb.append(sb.length() > 0 ? " · " : "").append(h.kind);
                    if (!isEmpty(h.priority)) sb.append(sb.length() > 0 ? " · " : "").append(h.priority);
                    if (!isEmpty(h.at)) sb.append(sb.length() > 0 ? " · " : "").append(Fmt.fmtDateTime(h.at));
                    if (sb.length() > 0) {
                        TextView sub = Widgets.hint(act, sb.toString());
                        sub.setPadding(0, dp(2), 0, 0);
                        hc.addView(sub);
                    }
                    if (!isEmpty(h.reason)) {
                        TextView rs = Widgets.tv(act, h.reason, 11.5f, Widgets.muted(), false);
                        rs.setPadding(0, dp(2), 0, 0);
                        hc.addView(rs);
                    }
                    apHistoryBox.addView(hc);
                }
            }
        }
    }

    private void saveAutoPlan(Map<String, Object> body, String okMsg) {
        core.async(() -> core.meta.saveAutoPlan(body), new Core.Cb<JsonObject>() {
            @Override
            public void ok(JsonObject o) {
                if (!isEmpty(okMsg)) toast(okMsg);
                loadAutoPlan(false);
            }

            @Override
            public void fail(ApiException e) {
                toast("保存失败：" + Ui.errText(e));
            }
        });
    }

    private void fillRuleForm(Models.AutoPlanRule r) {
        if (r == null) {
            rfName = "";
            rfSource = "tmdb";
            rfType = "movie";
            rfCategory = "all";
            rfYear = "";
            rfGenre = "";
            rfRegion = "";
            rfRating = "";
            rfSort = "popularity.desc";
            rfKind = "any";
        } else {
            rfName = r.name == null ? "" : r.name;
            rfSource = isEmpty(r.source) ? "tmdb" : r.source;
            rfType = isEmpty(r.mediaType) ? "movie" : r.mediaType;
            rfCategory = isEmpty(r.category) ? "all" : r.category;
            rfYear = r.year == null ? "" : r.year;
            rfGenre = r.genre == null ? "" : r.genre;
            rfRegion = r.region == null ? "" : r.region;
            rfRating = r.rating == null ? "" : r.rating;
            rfSort = r.sort == null ? "" : r.sort;
            rfKind = isEmpty(r.kind) ? "any" : r.kind;
        }
    }

    private void syncRuleFormInputs() {
        if (rfNameEt != null) rfName = Ui.str(rfNameEt);
    }

    private String[][] sourceCats(String source, String type) {
        Models.MetaData M = core.metaData;
        if ("douban".equals(source)) {
            List<String[]> rows = new ArrayList<>();
            rows.add(new String[]{"all", "全部（综合）"});
            if (M != null && M.douban != null) {
                List<Models.DoubanCategory> list = M.douban.get(type);
                if (list != null) {
                    for (Models.DoubanCategory c : list) rows.add(new String[]{c.key == null ? "" : c.key, isEmpty(c.label) ? c.key : c.label});
                }
            }
            return rows.toArray(new String[0][2]);
        }
        if (M != null && M.tmdb != null) {
            String[][] arr = opts(M.tmdb.get(type));
            if (arr.length > 0) return arr;
        }
        return new String[][]{{"all", "全部"}};
    }

    private String ruleDesc(Models.AutoPlanRule r) {
        String[][] cats = sourceCats(r.source, r.mediaType);
        StringBuilder sb = new StringBuilder();
        sb.append("douban".equals(r.source) ? "豆瓣" : "TMDB");
        sb.append(" / ").append("tv".equals(r.mediaType) ? "电视剧" : "电影");
        sb.append(" / ").append(optLabel(cats, r.category));
        if (!isEmpty(r.year)) sb.append(" / ").append(r.year);
        if (!isEmpty(r.genre)) sb.append(" / ").append(Fmt.genreLabel(r.genre));
        if (!isEmpty(r.region)) sb.append(" / ").append(r.region);
        if (!isEmpty(r.rating)) sb.append(" / ").append(r.rating);
        if (!isEmpty(r.sort)) {
            String[][] sorts = core.metaData != null && core.metaData.sorts != null ? opts(core.metaData.sorts.get(r.mediaType)) : new String[0][0];
            sb.append(" / ").append(optLabel(sorts, r.sort));
        }
        return sb.toString();
    }

    private void renderAutoPlan() {
        if (apGet == null || apGet.config == null) {
            if (!apLoading && isEmpty(apError)) loadAutoPlan(true);
            if (!isEmpty(apError)) {
                LinearLayout ec = card("自动计划转存", null);
                cardWarn(ec, "加载失败：" + apError, Widgets.DANGER);
                Widgets.Flow ef = actions(ec);
                flowBtn(ef, "重试", true, v -> {
                    apError = "";
                    loadAutoPlan(true);
                });
            } else {
                content.addView(Widgets.loading(act));
            }
            return;
        }
        final Models.AutoPlanConfig cfg = apGet.config;
        final Models.AutoPlanStatus st = apProgress != null ? apProgress : apGet.status;

        // progress / status
        LinearLayout pc = card("自动计划转存", "按发现页筛选规则自动扫描并转存，支持秒级间隔与优先版本策略。");
        apProgressBox = Widgets.vbox(act);
        pc.addView(apProgressBox);
        updateApProgress(st);
        pc.addView(switchRow("启用自动计划转存", "关闭后不会自动扫描发现页；手动「立即执行」仍可使用。", cfg.enabled, true, v -> {
            cfg.enabled = v;
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("enabled", v);
            saveAutoPlan(body, v ? "已开启自动计划转存" : "已关闭自动计划转存");
        }));
        Widgets.Flow cf = actions(pc);
        flowBtn(cf, "立即执行", true, v -> core.async(() -> core.meta.runAutoPlan(), new Core.Cb<JsonObject>() {
            @Override
            public void ok(JsonObject o) {
                toast("已触发自动转存");
                handler.postDelayed(apPoll, 600);
            }

            @Override
            public void fail(ApiException e) {
                toast("启动失败：" + Ui.errText(e));
            }
        }));
        flowBtn(cf, "停止", false, v -> core.async(() -> core.meta.stopAutoPlan(), new Core.Cb<JsonObject>() {
            @Override
            public void ok(JsonObject o) {
                toast("已请求停止自动转存");
            }

            @Override
            public void fail(ApiException e) {
                toast("停止失败：" + Ui.errText(e));
            }
        }));
        flowBtn(cf, "清空跳过缓存", false, v -> core.async(() -> core.meta.clearAutoPlanSeen(), new Core.Cb<JsonObject>() {
            @Override
            public void ok(JsonObject o) {
                toast("已清空跳过缓存，下一轮重新扫描");
                loadAutoPlan(false);
            }

            @Override
            public void fail(ApiException e) {
                toast("操作失败：" + Ui.errText(e));
            }
        }));
        flowBtn(cf, "刷新", false, v -> loadAutoPlan(false));

        // rhythm settings
        LinearLayout bc = card("扫描节奏", "扫描阶段只翻豆瓣 / TMDB 发现列表（不访问 Cue 网关），影视库已有、已转存或冷却中的影片直接过滤；候选一旦凑够「每轮最多转存部数」就立刻停止扫描、开始转存。每规则查询 Cue 网关不设单独上限，间隔作用于相邻两次网关访问之间。");
        final EditText intervalEt = Widgets.number(act, "1–3600", String.valueOf(cfg.intervalSec));
        field(bc, "资源转存间隔（秒）", intervalEt);
        final EditText scanEt = Widgets.number(act, "30–86400", String.valueOf(cfg.scanIntervalSec));
        field(bc, "扫描间隔（秒）", scanEt);
        final EditText maxEt = Widgets.number(act, "每轮最多转存数", String.valueOf(cfg.maxPerRun));
        field(bc, "每轮最多转存部数（凑够即开转）", maxEt);
        final boolean[] onlyMissing = {cfg.onlyMissing};
        bc.addView(switchRow("仅转存影视库中不存在的影片", "已在库的影片在扫描阶段直接跳过，不占用 Cue 网关查询次数。", cfg.onlyMissing, true, v -> onlyMissing[0] = v));
        final boolean[] dryRun = {cfg.dryRun};
        bc.addView(switchRow("试运行（不取链接、不转存）", "仅扫描并记录候选，不申请真实链接、不写入跳过缓存。", cfg.dryRun, true, v -> dryRun[0] = v));
        Widgets.Flow bf = actions(bc);
        flowBtn(bf, "保存节奏设置", true, v -> {
            int iv = parseIntSafe(Ui.str(intervalEt), cfg.intervalSec);
            int sv = parseIntSafe(Ui.str(scanEt), cfg.scanIntervalSec);
            int mv = parseIntSafe(Ui.str(maxEt), cfg.maxPerRun);
            if (iv < 1 || iv > 3600) {
                toast("资源转存间隔需为 1–3600 秒");
                return;
            }
            if (sv < 30 || sv > 86400) {
                toast("扫描间隔需为 30–86400 秒");
                return;
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("intervalSec", iv);
            body.put("scanIntervalSec", sv);
            body.put("maxPerRun", Math.max(1, mv));
            body.put("onlyMissing", onlyMissing[0]);
            body.put("dryRun", dryRun[0]);
            saveAutoPlan(body, "节奏设置已保存");
        });

        // priority
        final Models.AutoPriority p = prioDraft != null ? prioDraft : copyPriority(cfg.priority);
        prioDraft = p;
        LinearLayout prc = card("资源优先策略", "同一影片命中多个资源时按优先策略择优转存。");
        String[][] RES = {{"any", "不限分辨率"}, {"2160p", "4K / 2160P"}, {"1080p", "1080P"}, {"720p", "720P"}};
        String[][] FMT = {{"any", "不限格式"}, {"mkv", "MKV"}, {"mp4", "MP4"}, {"iso", "ISO 原盘镜像"}, {"ts", "TS"}};
        String[][] DISC = {{"any", "不限盘型"}, {"原盘", "原盘 / ISO"}, {"remux", "REMUX"}, {"web", "WEB"}};
        String[][] AUDIO = {{"any", "不限音轨"}, {"atmos", "杜比全景声 Atmos"}, {"truehd", "TrueHD"}, {"dts-hd", "DTS-HD MA"}, {"dts", "DTS"}, {"dd+", "DD+ / EAC3"}, {"ac3", "AC3"}, {"aac", "AAC"}};
        String[][] KIND = {{"any", "不限链接"}, {"115", "115 直链"}, {"magnet", "磁力"}, {"ed2k", "电驴 ed2k"}, {"cloud", "115 云下载"}};
        chooseRow(prc, "优先分辨率", RES, p.resolution, key -> {
            p.resolution = key;
            renderTab();
        });
        chooseRow(prc, "最低分辨率", RES, p.minResolution, key -> {
            p.minResolution = key;
            renderTab();
        });
        chooseRow(prc, "优先格式", FMT, p.format, key -> {
            p.format = key;
            renderTab();
        });
        chooseRow(prc, "优先盘型", DISC, p.disc, key -> {
            p.disc = key;
            renderTab();
        });
        chooseRow(prc, "优先音轨", AUDIO, p.audio, key -> {
            p.audio = key;
            renderTab();
        });
        chooseRow(prc, "优先链接类型", KIND, p.kind, key -> {
            p.kind = key;
            renderTab();
        });
        prc.addView(switchRow("启用资源优先策略", null, p.enabled, true, v -> p.enabled = v));
        prc.addView(switchRow("同分时优先 115 直链", null, p.prefer115, true, v -> p.prefer115 = v));
        Widgets.Flow pf = actions(prc);
        flowBtn(pf, "保存优先设置", true, v -> {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("priority", p);
            saveAutoPlan(body, "优先设置已保存");
        });

        // rules
        LinearLayout rc = card("转存规则（" + (cfg.rules == null ? 0 : cfg.rules.size()) + "）", "规则可按数据来源、分类、年度、类型、地区、评分与排序筛选发现页内容；重复筛选会自动替换已有规则。");
        Widgets.Flow rf = actions(rc);
        flowBtn(rf, apShowForm ? "收起规则表单" : "+ 新建规则", false, v -> {
            if (apShowForm) {
                apShowForm = false;
                apEditIndex = -1;
            } else {
                fillRuleForm(null);
                apShowForm = true;
                apEditIndex = -1;
            }
            renderTab();
        });
        if (apShowForm) {
            LinearLayout form = Widgets.vbox(act);
            form.setBackground(Ui.roundRectStroke(act, Widgets.panel2(), Widgets.border(), 12, 1));
            form.setPadding(dp(12), dp(10), dp(12), dp(8));
            LinearLayout.LayoutParams flp = Widgets.matchWrap();
            flp.bottomMargin = dp(10);
            form.setLayoutParams(flp);
            rc.addView(form);
            form.addView(Widgets.label(act, "规则名称（留空自动生成）"));
            rfNameEt = Widgets.input(act, "规则名称", rfName);
            form.addView(rfNameEt);
            form.addView(Widgets.spacer(act, 6));
            chooseRow(form, "数据来源", new String[][]{{"tmdb", "TMDB"}, {"douban", "豆瓣"}}, rfSource, key -> {
                syncRuleFormInputs();
                rfSource = key;
                rfCategory = "all";
                rfGenre = "";
                rfYear = "";
                rfRegion = "";
                rfRating = "";
                rfSort = "douban".equals(rfSource) ? "" : "popularity.desc";
                renderTab();
            });
            chooseRow(form, "媒体类型", new String[][]{{"movie", "电影"}, {"tv", "电视剧"}}, rfType, key -> {
                syncRuleFormInputs();
                rfType = key;
                rfCategory = "all";
                rfGenre = "";
                rfSort = "douban".equals(rfSource) ? "" : "popularity.desc";
                String[][] nc = sourceCats(rfSource, rfType);
                boolean ok = false;
                for (String[] o : nc) if (o[0].equals("all")) ok = true;
                if (!ok && nc.length > 0) rfCategory = nc[0][0];
                renderTab();
            });
            String[][] catOpts = sourceCats(rfSource, rfType);
            chooseRow(form, "分类", catOpts, rfCategory, key -> {
                syncRuleFormInputs();
                rfCategory = key;
                renderTab();
            });
            Models.MetaData M = core.metaData;
            String[][] yearOpts = M != null && M.years != null && !M.years.isEmpty() ? prependOpt("", "全部年度", opts(M.years)) : new String[][]{{"", "全部年度"}};
            chooseRow(form, "年度", yearOpts, rfYear, key -> {
                syncRuleFormInputs();
                rfYear = key;
                renderTab();
            });
            String[][] genreOpts = prependOpt("", "全部类型", M != null && M.genres != null ? opts(M.genres.get(rfType)) : new String[0][0]);
            chooseRow(form, "类型", genreOpts, rfGenre, key -> {
                syncRuleFormInputs();
                rfGenre = key;
                renderTab();
            });
            String[][] regionOpts = M != null && M.regions != null && !M.regions.isEmpty() ? prependOpt("", "全部地区", opts(M.regions)) : new String[][]{{"", "全部地区"}};
            chooseRow(form, "地区", regionOpts, rfRegion, key -> {
                syncRuleFormInputs();
                rfRegion = key;
                renderTab();
            });
            String[][] ratingOpts = M != null && M.ratings != null && !M.ratings.isEmpty() ? prependOpt("", "不限评分", opts(M.ratings)) : new String[][]{{"", "不限评分"}};
            chooseRow(form, "评分", ratingOpts, rfRating, key -> {
                syncRuleFormInputs();
                rfRating = key;
                renderTab();
            });
            String[][] sortOpts = M != null && M.sorts != null && M.sorts.get(rfType) != null && !M.sorts.get(rfType).isEmpty()
                    ? opts(M.sorts.get(rfType)) : new String[][]{{"popularity.desc", "热度降序"}};
            chooseRow(form, "排序", sortOpts, rfSort, key -> {
                syncRuleFormInputs();
                rfSort = key;
                renderTab();
            });
            chooseRow(form, "链接类型", KIND, rfKind, key -> {
                syncRuleFormInputs();
                rfKind = key;
                renderTab();
            });
            form.addView(Widgets.hint(act, "Cue 网关查询不设单规则条数上限：发现列表凑够「每轮最多转存部数」就立即开转。"));
            form.addView(Widgets.spacer(act, 8));
            Widgets.Flow ff = actions(form);
            final boolean editing = apEditIndex >= 0 && cfg.rules != null && apEditIndex < cfg.rules.size();
            flowBtn(ff, editing ? "保存修改" : "添加规则", true, v -> {
                syncRuleFormInputs();
                Models.AutoPlanRule rule = new Models.AutoPlanRule();
                rule.name = rfName;
                rule.enabled = true;
                rule.source = rfSource;
                rule.mediaType = rfType;
                rule.category = rfCategory;
                rule.year = rfYear;
                rule.genre = rfGenre;
                rule.region = rfRegion;
                rule.rating = rfRating;
                rule.sort = rfSort;
                rule.kind = rfKind;
                rule.maxItems = 0;
                if (editing) {
                    Models.AutoPlanRule old = cfg.rules.get(apEditIndex);
                    rule.id = old.id == null ? "" : old.id;
                    rule.enabled = old.enabled;
                    List<Models.AutoPlanRule> next = new ArrayList<>(cfg.rules);
                    next.set(apEditIndex, rule);
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("rules", next);
                    core.async(() -> core.meta.saveAutoPlan(body), new Core.Cb<JsonObject>() {
                        @Override
                        public void ok(JsonObject o) {
                            toast("规则已更新");
                            apShowForm = false;
                            apEditIndex = -1;
                            loadAutoPlan(false);
                        }

                        @Override
                        public void fail(ApiException e) {
                            toast("保存规则失败：" + Ui.errText(e));
                        }
                    });
                } else {
                    core.async(() -> core.meta.addAutoPlanRule(rule), new Core.Cb<JsonObject>() {
                        @Override
                        public void ok(JsonObject o) {
                            boolean replaced = o != null && o.has("replaced") && o.get("replaced").getAsBoolean();
                            toast(replaced ? "筛选规则已更新（相同筛选自动替换）" : "规则已添加");
                            apShowForm = false;
                            apEditIndex = -1;
                            loadAutoPlan(false);
                        }

                        @Override
                        public void fail(ApiException e) {
                            toast("添加规则失败：" + Ui.errText(e));
                        }
                    });
                }
            });
            flowBtn(ff, "取消", false, v -> {
                apShowForm = false;
                apEditIndex = -1;
                renderTab();
            });
        }
        List<Models.AutoPlanRule> rules = cfg.rules == null ? new ArrayList<>() : cfg.rules;
        if (rules.isEmpty()) {
            cardHint(rc, "还没有规则。可在发现页设置筛选后点「加入自动转存」，或点上方「新建规则」。");
        } else {
            for (int i = 0; i < rules.size(); i++) {
                final int idx = i;
                final Models.AutoPlanRule r = rules.get(i);
                LinearLayout item = Widgets.vbox(act);
                item.setBackground(Ui.roundRectStroke(act, Widgets.panel2(), Widgets.border(), 10, 1));
                item.setPadding(dp(10), dp(8), dp(10), dp(4));
                LinearLayout.LayoutParams ilp = Widgets.matchWrap();
                ilp.bottomMargin = dp(8);
                item.setLayoutParams(ilp);
                LinearLayout top = Widgets.hbox(act);
                top.setGravity(Gravity.TOP);
                SwitchCompat sw = new SwitchCompat(act);
                sw.setChecked(r.enabled);
                sw.setOnCheckedChangeListener((b, checked) -> {
                    List<Models.AutoPlanRule> next = new ArrayList<>(cfg.rules);
                    next.get(idx).enabled = checked;
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("rules", next);
                    saveAutoPlan(body, "规则已更新");
                });
                LinearLayout.LayoutParams swlp = Widgets.wrapWrap();
                swlp.rightMargin = dp(8);
                top.addView(sw, swlp);
                LinearLayout texts = Widgets.vbox(act);
                String nm = isEmpty(r.name) ? ruleDesc(r) : r.name;
                texts.addView(Widgets.tv(act, nm, 13, Widgets.text(), true));
                String sub = ruleDesc(r) + (!isEmpty(r.kind) && !"any".equals(r.kind) ? " · 仅 " + optLabel(KIND, r.kind) : "") + " · Cue 网关查询不限";
                TextView subTv = Widgets.hint(act, sub);
                subTv.setPadding(0, dp(2), 0, 0);
                texts.addView(subTv);
                top.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                item.addView(top);
                Widgets.Flow rf2 = actions(item);
                flowBtn(rf2, "编辑", false, v -> {
                    fillRuleForm(r);
                    apShowForm = true;
                    apEditIndex = idx;
                    renderTab();
                });
                flowBtn(rf2, "删除", false, v -> {
                    List<Models.AutoPlanRule> next = new ArrayList<>(cfg.rules);
                    next.remove(idx);
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("rules", next);
                    core.async(() -> core.meta.saveAutoPlan(body), new Core.Cb<JsonObject>() {
                        @Override
                        public void ok(JsonObject o) {
                            toast("规则已删除");
                            loadAutoPlan(false);
                        }

                        @Override
                        public void fail(ApiException e) {
                            toast("删除失败：" + Ui.errText(e));
                        }
                    });
                });
                rc.addView(item);
            }
        }

        // history
        LinearLayout hc = card("执行记录", null);
        apHistoryBox = Widgets.vbox(act);
        hc.addView(apHistoryBox);
        updateApProgress(st);
    }

    // ------------------------------------------------------------------
    // Accounts (admin)
    // ------------------------------------------------------------------
    private void loadAccounts() {
        if (accLoading) return;
        accLoading = true;
        accError = "";
        core.async(() -> core.meta.accounts(), new Core.Cb<Models.AccountList>() {
            @Override
            public void ok(Models.AccountList r) {
                accLoading = false;
                accData = r == null ? new Models.AccountList() : r;
                if ("accounts".equals(tab) && alive) renderTab();
            }

            @Override
            public void fail(ApiException e) {
                accLoading = false;
                accError = Ui.errText(e);
                if ("accounts".equals(tab) && alive) renderTab();
            }
        });
    }

    private void patchAccount(String id, Map<String, Object> patch, String okMsg) {
        core.async(() -> core.meta.patchAccount(id, patch), new Core.Cb<JsonObject>() {
            @Override
            public void ok(JsonObject o) {
                toast(okMsg == null ? "已保存" : okMsg);
                loadAccounts();
            }

            @Override
            public void fail(ApiException e) {
                toast("保存失败：" + Ui.errText(e));
                loadAccounts();
            }
        });
    }

    private void renderAccounts() {
        Models.UserView self = core.user();
        if (accData == null) {
            if (!accLoading) loadAccounts();
            if (!isEmpty(accError)) {
                LinearLayout ec = card("账号管理", null);
                cardWarn(ec, "加载失败：" + accError, Widgets.DANGER);
                Widgets.Flow ef = actions(ec);
                flowBtn(ef, "重试", true, v -> loadAccounts());
            } else {
                content.addView(Widgets.loading(act));
            }
            return;
        }
        if (isEmpty(accNewExpire)) accNewExpire = oneYearLater();
        LinearLayout nc = card("新建账号", null);
        final EditText newUser = Widgets.input(act, "2–32 位字母/数字/中文", "");
        field(nc, "用户名", newUser);
        final EditText newPw = Widgets.password(act, "4–64 位", "");
        field(nc, "初始密码", newPw);
        nc.addView(Widgets.label(act, "角色"));
        Widgets.Flow roleF = flow(nc);
        String[][] roles = {{"member", "成员（按下方开关授权）"}, {"guest", "访客（仅浏览，不能播放）"}, {"admin", "管理员（全部权限，永不过期）"}};
        for (final String[] rl : roles) {
            flowChip(roleF, rl[1], rl[0].equals(accNewRole), () -> {
                accNewRole = rl[0];
                if ("admin".equals(accNewRole)) {
                    accNewAdd = true;
                    accNew302 = true;
                    accNewRelay = true;
                } else if ("guest".equals(accNewRole)) {
                    accNewAdd = false;
                    accNew302 = false;
                    accNewRelay = false;
                } else {
                    accNewAdd = true;
                    accNew302 = false;
                    accNewRelay = false;
                }
                accNewExpire = oneYearLater();
                renderTab();
            });
        }
        final EditText expireEt;
        if (!"admin".equals(accNewRole)) {
            expireEt = Widgets.input(act, "YYYY-MM-DD", accNewExpire, InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_DATE);
            field(nc, "到期时间（YYYY-MM-DD）", expireEt);
        } else {
            expireEt = null;
            TextView noExp = Widgets.tv(act, "管理员账号永不过期，无需设置到期时间", 12.5f, Widgets.muted(), false);
            noExp.setPadding(0, dp(4), 0, dp(8));
            nc.addView(noExp);
        }
        final boolean adminRole = "admin".equals(accNewRole), guestRole = "guest".equals(accNewRole);
        final boolean[] newPerms = {accNewAdd, accNew302, accNewRelay};
        nc.addView(switchRow("允许添加 / 转存资源", "成员可查找资源并转存 / 云下载", newPerms[0], !adminRole && !guestRole, v -> newPerms[0] = v));
        nc.addView(switchRow("允许 302 直连播放", "成员可经 115 CDN 302 直连播放（观看必勾）", newPerms[1], !adminRole && !guestRole, v -> newPerms[1] = v));
        nc.addView(switchRow("允许 NAS 转发", "成员可经 NAS 转发播放（proxy / 转封装 / 转码）", newPerms[2], !adminRole && !guestRole, v -> newPerms[2] = v));
        Widgets.Flow nf = actions(nc);
        flowBtn(nf, "创建账号", true, v -> {
            final String un = Ui.str(newUser), pw = Ui.raw(newPw);
            if (un.isEmpty() || pw.isEmpty()) {
                toast("请填写用户名和初始密码");
                return;
            }
            if (!"admin".equals(accNewRole)) {
                String ex = expireEt == null ? "" : Ui.str(expireEt);
                if (expireEt != null && !ex.matches("\\d{4}-\\d{2}-\\d{2}")) {
                    toast("请输入正确的到期时间（YYYY-MM-DD）");
                    return;
                }
                accNewExpire = ex;
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("username", un);
            body.put("password", pw);
            body.put("role", accNewRole);
            if ("admin".equals(accNewRole)) {
                body.put("canAdd", true);
                body.put("allow302", true);
                body.put("allowRelay", true);
            } else {
                body.put("canAdd", newPerms[0]);
                body.put("allow302", newPerms[1]);
                body.put("allowRelay", newPerms[2]);
                body.put("expireAt", accNewExpire);
            }
            core.async(() -> core.meta.createAccount(body), new Core.Cb<JsonObject>() {
                @Override
                public void ok(JsonObject o) {
                    toast("账号已创建：" + un);
                    accNewExpire = "";
                    accNewRole = "member";
                    accNewAdd = true;
                    accNew302 = false;
                    accNewRelay = false;
                    loadAccounts();
                }

                @Override
                public void fail(ApiException e) {
                    toast("创建失败：" + Ui.errText(e));
                }
            });
        });
        cardHint(nc, "管理员账号永不过期；成员与访客必须设置到期时间，到期后禁止登录且已有会话立即失效。成员必须在「允许 302 直连 / 允许 NAS 转发」中至少开启一项才能播放；管理员与访客权限固定。至少保留一个启用状态的管理员，且不能停用或删除当前登录账号。");

        LinearLayout lc = card("已有账号（" + (accData.users == null ? 0 : accData.users.size()) + "）", null);
        List<Models.UserView> users = accData.users == null ? new ArrayList<>() : accData.users;
        if (users.isEmpty()) cardHint(lc, "暂无账号");
        String selfId = self != null && self.id != null ? self.id : accData.selfId;
        for (final Models.UserView u : users) {
            final boolean isSelf = u.isSelf || (selfId != null && selfId.equals(u.id));
            LinearLayout uc = Widgets.vbox(act);
            uc.setBackground(Ui.roundRectStroke(act, Widgets.panel2(), Widgets.border(), 12, 1));
            uc.setPadding(dp(12), dp(10), dp(12), dp(6));
            LinearLayout.LayoutParams ulp = Widgets.matchWrap();
            ulp.bottomMargin = dp(10);
            uc.setLayoutParams(ulp);
            LinearLayout top = Widgets.hbox(act);
            top.setGravity(Gravity.TOP);
            LinearLayout info = Widgets.vbox(act);
            info.addView(Widgets.tv(act, u.username == null ? "账号" : u.username, 14, Widgets.text(), true));
            StringBuilder sub = new StringBuilder();
            sub.append("角色 ").append(Fmt.roleLabel(u.role));
            sub.append(" · 默认 ").append(Fmt.playModeLabel(u.playMode));
            sub.append(" · 到期 ").append(Fmt.expireText(u));
            if (u.disabled) sub.append(" · 已停用");
            if (u.expired) sub.append(" · 已过期");
            TextView subTv = Widgets.hint(act, sub.toString());
            subTv.setPadding(0, dp(2), 0, 0);
            info.addView(subTv);
            StringBuilder sub2 = new StringBuilder();
            sub2.append("ID ").append(u.id == null ? "—" : u.id);
            if (!isEmpty(u.createdAt)) sub2.append(" · 创建 ").append(Fmt.fmtDate(u.createdAt));
            if (!isEmpty(u.lastLoginAt)) sub2.append(" · 最近登录 ").append(Fmt.fmtDateTime(u.lastLoginAt));
            TextView sub2Tv = Widgets.hint(act, sub2.toString());
            sub2Tv.setPadding(0, dp(2), 0, 0);
            info.addView(sub2Tv);
            top.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Widgets.Flow tags = flow(top);
            tags.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            tags.addView(Widgets.chip(act, isSelf ? "当前登录" : Fmt.roleLabel(u.role), isSelf || u.isAdmin, null));
            if (u.disabled) tags.addView(Widgets.chip(act, "已停用", false, null));
            uc.addView(top);
            final boolean roleEditable = !isSelf && !(self != null && "admin".equals(self.role) && "admin".equals(u.role) && isSelf);
            // role switch
            chooseRow(uc, "角色", new String[][]{{"member", "成员"}, {"guest", "访客"}, {"admin", "管理员"}}, u.role, key -> {
                if (key.equals(u.role)) return;
                Map<String, Object> patch = new LinkedHashMap<>();
                patch.put("role", key);
                if (!"admin".equals(key)) {
                    final String defExp = !isEmpty(u.expireAt) && !u.neverExpires ? dateOnly10(u.expireAt) : oneYearLater();
                    if (u.neverExpires || isEmpty(u.expireAt)) {
                        inputDialog("设置到期时间", "YYYY-MM-DD", defExp, false, val -> {
                            if (val == null || !val.trim().matches("\\d{4}-\\d{2}-\\d{2}")) {
                                toast("请输入正确的到期时间（YYYY-MM-DD）");
                                loadAccounts();
                                return;
                            }
                            patch.put("expireAt", val.trim());
                            patchAccount(u.id, patch, "角色已更新");
                        });
                        return;
                    }
                    patch.put("expireAt", defExp);
                }
                patchAccount(u.id, patch, "角色已更新");
            });
            final boolean fixedPerm = u.isAdmin || "guest".equals(u.role) || isSelf;
            uc.addView(switchRow("添加 / 转存", "成员可查找资源并转存 / 云下载；管理员恒允许；访客不可用", u.canAdd, !fixedPerm, v -> {
                Map<String, Object> patch = new LinkedHashMap<>();
                patch.put("canAdd", v);
                patchAccount(u.id, patch, "权限已更新");
            }));
            final boolean fixed302 = u.isAdmin || "guest".equals(u.role) || isSelf;
            uc.addView(switchRow("302 直连播放", "成员可经 115 CDN 302 直连播放；管理员恒允许；访客不可用", u.canDirect, !fixed302, v -> {
                Map<String, Object> patch = new LinkedHashMap<>();
                patch.put("allow302", v);
                patchAccount(u.id, patch, "权限已更新");
            }));
            final boolean fixedRelay = u.isAdmin || "guest".equals(u.role) || isSelf;
            uc.addView(switchRow("NAS 转发", "成员可经 NAS 转发播放（proxy / 转封装 / 转码）；管理员恒允许；访客不可用", u.canRelay, !fixedRelay, v -> {
                Map<String, Object> patch = new LinkedHashMap<>();
                patch.put("allowRelay", v);
                patchAccount(u.id, patch, "权限已更新");
            }));
            if (!u.neverExpires) {
                LinearLayout expRow = Widgets.hbox(act);
                expRow.setPadding(0, dp(6), 0, dp(6));
                expRow.addView(Widgets.tv(act, "到期时间：" + Fmt.expireText(u), 12.5f, Widgets.muted(), false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                if (!isSelf) {
                    MaterialButton expBtn = Widgets.btn(act, "修改", false, v -> inputDialog("设置到期时间", "YYYY-MM-DD", dateOnly10(u.expireAt), false, val -> {
                        if (val == null || !val.trim().matches("\\d{4}-\\d{2}-\\d{2}")) {
                            toast("请输入正确的到期时间（YYYY-MM-DD）");
                            return;
                        }
                        Map<String, Object> patch = new LinkedHashMap<>();
                        patch.put("expireAt", val.trim());
                        patchAccount(u.id, patch, "到期时间已更新");
                    }));
                    expRow.addView(expBtn);
                }
                uc.addView(expRow);
            }
            if (!u.isAdmin && !"guest".equals(u.role)) {
                chooseRow(uc, "默认播放方式", new String[][]{{"302", "115 CDN 302 直连"}, {"relay", "NAS 纯转发"}}, u.playMode, key -> {
                    if (key.equals(u.playMode)) return;
                    Map<String, Object> patch = new LinkedHashMap<>();
                    patch.put("playMode", key);
                    patchAccount(u.id, patch, "默认播放方式已更新");
                });
            }
            Widgets.Flow af = actions(uc);
            flowBtn(af, "重置密码", false, v -> inputDialog("重置密码（4–64 位）", "新密码", "", true, val -> {
                String pw = val == null ? "" : val;
                if (pw.length() < 4 || pw.length() > 64) {
                    toast("密码长度需为 4–64 位");
                    return;
                }
                Map<String, Object> patch = new LinkedHashMap<>();
                patch.put("password", pw);
                patchAccount(u.id, patch, "密码已重置，该账号其它登录已失效");
            }));
            if (!isSelf) {
                flowBtn(af, u.disabled ? "启用" : "停用", false, v -> {
                    Map<String, Object> patch = new LinkedHashMap<>();
                    patch.put("disabled", !u.disabled);
                    patchAccount(u.id, patch, u.disabled ? "账号已启用" : "账号已停用");
                });
                flowBtn(af, "删除", false, v -> {
                    if (act == null) return;
                    new AlertDialog.Builder(act).setTitle("删除账号").setMessage("确定删除账号「" + (u.username == null ? "" : u.username) + "」？该账号会立即失效，历史数据不受影响。")
                            .setNegativeButton("取消", null).setPositiveButton("删除", (d, w) -> core.async(() -> {
                                core.meta.deleteAccount(u.id);
                                return true;
                            }, new Core.Cb<Boolean>() {
                                @Override
                                public void ok(Boolean x) {
                                    toast("账号已删除");
                                    loadAccounts();
                                }

                                @Override
                                public void fail(ApiException e) {
                                    toast("删除失败：" + Ui.errText(e));
                                    loadAccounts();
                                }
                            })).show();
                });
            }
            lc.addView(uc);
        }
    }

    // ------------------------------------------------------------------
    // Security
    // ------------------------------------------------------------------
    private void renderSecurity() {
        LinearLayout c = card("访问密码与登录会话", "设置访问密码后，局域网内其他设备必须输入密码才能访问影视库、播放接口与设置。会话 Cookie 有效期 30 天。");
        final EditText oldPw = Widgets.password(act, "输入当前访问密码", "");
        final EditText newPw = Widgets.password(act, "4–64 位新密码", "");
        final EditText newPw2 = Widgets.password(act, "再次输入新密码", "");
        field(c, "当前密码", oldPw);
        field(c, "新密码", newPw);
        field(c, "确认新密码", newPw2);
        Widgets.Flow f = actions(c);
        flowBtn(f, "修改访问密码", true, v -> {
            final String oldV = Ui.raw(oldPw), nv = Ui.raw(newPw), nv2 = Ui.raw(newPw2);
            if (oldV.isEmpty()) {
                toast("请输入当前密码");
                return;
            }
            if (nv.length() < 4 || nv.length() > 64) {
                toast("新密码长度需为 4–64 位");
                return;
            }
            if (!nv.equals(nv2)) {
                toast("两次新密码不一致");
                return;
            }
            core.async(() -> {
                core.meta.changePassword(oldV, nv);
                return true;
            }, new Core.Cb<Boolean>() {
                @Override
                public void ok(Boolean x) {
                    oldPw.setText("");
                    newPw.setText("");
                    newPw2.setText("");
                    toast("访问密码已修改，其它设备上的登录已失效");
                }

                @Override
                public void fail(ApiException e) {
                    toast("修改失败：" + Ui.errText(e));
                }
            });
        });
        flowBtn(f, "退出当前登录", false, v -> {
            if (act == null) return;
            new AlertDialog.Builder(act).setTitle("退出当前登录？").setMessage("退出后需重新输入访问密码才能进入。")
                    .setNegativeButton("取消", null).setPositiveButton("退出登录", (d, w) -> {
                        if (host != null) host.doLogout();
                    }).show();
        });
        cardHint(c, "连续 5 次密码错误将临时锁定 30 秒；修改密码后其它已登录设备的会话会立即失效。退出登录后需重新输入访问密码才能进入。");
    }

    // ------------------------------------------------------------------
    // Logs
    // ------------------------------------------------------------------
    private void captureLogQ() {
        if (logQEt != null) logQ = Ui.str(logQEt);
    }

    private void loadLogs() {
        if (logLoading) return;
        logLoading = true;
        logError = "";
        Map<String, String> q = new LinkedHashMap<>();
        q.put("limit", String.valueOf(logLimit));
        q.put("offset", String.valueOf(logOffset));
        if (!isEmpty(logSince)) q.put("since", logSince);
        if (!isEmpty(logLevel)) q.put("level", logLevel);
        if (!isEmpty(logCat)) q.put("category", logCat);
        if (!isEmpty(logQ)) q.put("q", logQ);
        core.async(() -> core.meta.logs(q), new Core.Cb<Models.LogsResponse>() {
            @Override
            public void ok(Models.LogsResponse r) {
                logLoading = false;
                logsData = r == null ? new Models.LogsResponse() : r;
                cfgLevelDraft = null;
                cfgConsoleDraft = null;
                cfgFileDraft = null;
                if ("logs".equals(tab) && alive) renderTab();
            }

            @Override
            public void fail(ApiException e) {
                logLoading = false;
                logError = Ui.errText(e);
                if ("logs".equals(tab) && alive) renderTab();
            }
        });
    }

    private void showLogDetail(Models.LogRow r) {
        if (act == null) return;
        StringBuilder sb = new StringBuilder();
        if (!isEmpty(r.time)) sb.append("时间：").append(Fmt.fmtDateTime(r.time)).append("（").append(r.time).append("）\n");
        sb.append("级别：").append(r.level).append(" · 模块：").append(r.category).append(" · #").append(r.id).append('\n');
        if (!isEmpty(r.message)) sb.append("消息：").append(r.message).append('\n');
        if (!isEmpty(r.method) || !isEmpty(r.path)) {
            sb.append("请求：").append(r.method == null ? "" : r.method).append(' ').append(r.path == null ? "" : r.path);
            if (r.status > 0) sb.append(" → HTTP ").append(r.status);
            if (r.durationMs > 0) sb.append(" · ").append(r.durationMs).append(" ms");
            sb.append('\n');
        }
        if (!isEmpty(r.ip)) sb.append("IP：").append(r.ip).append('\n');
        if (!isEmpty(r.requestId)) sb.append("RequestId：").append(r.requestId).append('\n');
        if (r.fields != null && !r.fields.isEmpty()) {
            try {
                sb.append("字段：").append(core.api.gson.toJson(r.fields)).append('\n');
            } catch (RuntimeException ignored) {
            }
        }
        if (!isEmpty(r.error)) sb.append("错误：").append(r.error).append('\n');
        if (!isEmpty(r.trace)) sb.append("堆栈：\n").append(r.trace);
        TextView tv = Widgets.tv(act, sb.toString().trim(), 12.5f, Widgets.text(), false);
        tv.setTextIsSelectable(true);
        tv.setLineSpacing(0, 1.25f);
        int p = dp(18);
        ScrollView sv = new ScrollView(act);
        tv.setPadding(p, dp(8), p, 0);
        sv.addView(tv);
        new AlertDialog.Builder(act).setTitle("日志详情").setView(sv).setPositiveButton("关闭", null).show();
    }

    private void renderLogs() {
        if (logsData == null) {
            if (!logLoading && isEmpty(logError)) loadLogs();
            if (!isEmpty(logError)) {
                LinearLayout ec = card("日志中心", null);
                cardWarn(ec, "加载失败：" + logError, Widgets.DANGER);
                Widgets.Flow ef = actions(ec);
                flowBtn(ef, "重试", true, v -> {
                    logError = "";
                    loadLogs();
                });
            } else {
                content.addView(Widgets.loading(act));
            }
            return;
        }
        final Models.LogsResponse d = logsData;
        Models.LogStats st = d.stats == null ? new Models.LogStats() : d.stats;
        Models.LogFiles files = d.files == null ? new Models.LogFiles() : d.files;
        Models.LogConfig cfg = d.config == null ? new Models.LogConfig() : d.config;
        if (cfgLevelDraft == null) cfgLevelDraft = isEmpty(cfg.level) ? "info" : cfg.level;
        if (cfgConsoleDraft == null) cfgConsoleDraft = cfg.console;
        if (cfgFileDraft == null) cfgFileDraft = cfg.file;

        LinearLayout sc = card("日志中心", "结构化日志、请求追踪、敏感字段脱敏与轮转文件。");
        Widgets.Flow stf = flow(sc);
        stf.addView(Widgets.chip(act, "日志总数 " + st.total, false, null));
        stf.addView(Widgets.chip(act, "近 24h 错误 " + st.error24h, st.error24h > 0, null));
        stf.addView(Widgets.chip(act, "近 24h 请求 " + st.requests24h, false, null));
        stf.addView(Widgets.chip(act, "平均耗时 " + st.avgMs24h + " ms", false, null));
        stf.addView(Widgets.chip(act, "文件占用 " + Fmt.fmtSize(files.totalBytes), false, null));
        stf.addView(Widgets.chip(act, "文件数 " + files.fileCount, false, null));

        LinearLayout fc = card("筛选与操作", null);
        fc.addView(Widgets.label(act, "级别"));
        LinearLayout lvRow = Widgets.chipRow(act);
        String[][] lvOpts = {{"", "全部"}, {"DEBUG", "DEBUG"}, {"INFO", "INFO"}, {"WARN", "WARN"}, {"ERROR", "ERROR"}, {"FATAL", "FATAL"}};
        for (final String[] lo : lvOpts) {
            lvRow.addView(Widgets.chip(act, lo[1], logLevel.equals(lo[0]), v -> {
                captureLogQ();
                logLevel = lo[0];
                logOffset = 0;
                loadLogs();
            }));
        }
        fc.addView(Widgets.hscroll(act, lvRow));
        fc.addView(Widgets.label(act, "模块"));
        LinearLayout catRow = Widgets.chipRow(act);
        List<String> cats = new ArrayList<>(Arrays.asList("http", "audit", "cue", "transfer", "offline", "autoplan", "library", "play", "logs", "system", "legacy", "panic"));
        if (st.byCategory != null) {
            for (String k : st.byCategory.keySet()) if (!cats.contains(k)) cats.add(k);
        }
        catRow.addView(Widgets.chip(act, "全部", logCat.isEmpty(), v -> {
            captureLogQ();
            logCat = "";
            logOffset = 0;
            loadLogs();
        }));
        for (final String c : cats) {
            Integer cnt = st.byCategory == null ? null : st.byCategory.get(c);
            if (cnt == null && !Arrays.asList("http", "audit", "cue", "transfer", "offline", "autoplan", "library", "play", "logs", "system").contains(c)) continue;
            String label = c + (cnt != null && cnt > 0 ? " (" + cnt + ")" : "");
            catRow.addView(Widgets.chip(act, label, c.equals(logCat), v -> {
                captureLogQ();
                logCat = c;
                logOffset = 0;
                loadLogs();
            }));
        }
        fc.addView(Widgets.hscroll(act, catRow));
        fc.addView(Widgets.label(act, "时间范围"));
        LinearLayout sinceRow = Widgets.chipRow(act);
        String[][] sinceOpts = {{"1h", "最近 1 小时"}, {"24h", "最近 24 小时"}, {"168h", "最近 7 天"}, {"", "全部时间"}};
        for (final String[] so : sinceOpts) {
            sinceRow.addView(Widgets.chip(act, so[1], logSince.equals(so[0]), v -> {
                captureLogQ();
                logSince = so[0];
                logOffset = 0;
                loadLogs();
            }));
        }
        fc.addView(Widgets.hscroll(act, sinceRow));
        logQEt = Widgets.input(act, "搜索消息 / 路径 / 字段 / 错误…", logQ);
        field(fc, "关键词", logQEt);
        Widgets.Flow fa = actions(fc);
        flowBtn(fa, "搜索", true, v -> {
            captureLogQ();
            logOffset = 0;
            loadLogs();
        });
        flowBtn(fa, "刷新", false, v -> {
            captureLogQ();
            loadLogs();
        });
        flowBtn(fa, "导出 JSONL", false, v -> saveLogExport(null, null));
        flowBtn(fa, "轮转文件", false, v -> core.async(() -> core.meta.rotateLogs(), new Core.Cb<JsonObject>() {
            @Override
            public void ok(JsonObject o) {
                toast("日志文件已轮转");
                loadLogs();
            }

            @Override
            public void fail(ApiException e) {
                toast("轮转失败：" + Ui.errText(e));
            }
        }));
        flowBtn(fa, "清空索引", false, v -> {
            if (act == null) return;
            new AlertDialog.Builder(act).setTitle("清空日志索引").setMessage("确定清空 SQLite 中的日志索引？轮转文件不受影响。")
                    .setNegativeButton("取消", null).setPositiveButton("清空", (dlg, w) -> core.async(() -> {
                        core.meta.deleteLogs();
                        return true;
                    }, new Core.Cb<Boolean>() {
                        @Override
                        public void ok(Boolean x) {
                            toast("日志索引已清空");
                            logOffset = 0;
                            loadLogs();
                        }

                        @Override
                        public void fail(ApiException e) {
                            toast("清空失败：" + Ui.errText(e));
                        }
                    })).show();
        });

        if (!isEmpty(logError)) cardWarn(fc, "加载失败：" + logError, Widgets.DANGER);

        LinearLayout list = Widgets.vbox(act);
        List<Models.LogRow> rows = d.items == null ? new ArrayList<>() : d.items;
        if (rows.isEmpty()) {
            // card() 已挂到 content 上，不能再 addView。
            LinearLayout emptyCard = card("日志记录", null);
            cardHint(emptyCard, logLoading ? "正在加载…" : "没有匹配的日志记录");
        } else {
            for (Models.LogRow r : rows) {
                LinearLayout row = Widgets.vbox(act);
                row.setBackground(Ui.roundRectStroke(act, Widgets.panel(), Widgets.border(), 10, 1));
                row.setPadding(dp(10), dp(8), dp(10), dp(8));
                LinearLayout.LayoutParams rlp = Widgets.matchWrap();
                rlp.bottomMargin = dp(6);
                row.setLayoutParams(rlp);
                LinearLayout top = Widgets.hbox(act);
                String lv = r.level == null ? "" : r.level.toUpperCase(Locale.ROOT);
                int lvColor = lv.startsWith("E") || lv.startsWith("F") ? Widgets.DANGER : lv.startsWith("W") ? Widgets.WARN : lv.startsWith("D") ? Widgets.muted() : Widgets.OK;
                TextView lvTv = Widgets.tv(act, lv.isEmpty() ? "LOG" : lv, 10.5f, lvColor, true);
                lvTv.setBackground(Ui.roundRect(act, Ui.alpha(lvColor, 0.16f), 5));
                lvTv.setPadding(dp(5), dp(2), dp(5), dp(2));
                top.addView(lvTv);
                String cat = r.category == null ? "" : r.category;
                if (!cat.isEmpty()) {
                    TextView ct = Widgets.tv(act, cat, 10.5f, Widgets.muted(), false);
                    ct.setPadding(dp(6), 0, 0, 0);
                    top.addView(ct);
                }
                top.addView(Widgets.flex(act));
                top.addView(Widgets.tv(act, isEmpty(r.time) ? "" : Fmt.fmtDateTime(r.time), 10.5f, Widgets.muted(), false));
                row.addView(top);
                TextView msg = Widgets.tv(act, isEmpty(r.message) ? "(无消息)" : r.message, 12.5f, Widgets.text(), false);
                msg.setPadding(0, dp(4), 0, dp(2));
                msg.setMaxLines(3);
                msg.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(msg);
                StringBuilder sb = new StringBuilder();
                if (!isEmpty(r.method) || !isEmpty(r.path)) {
                    sb.append(r.method == null ? "" : r.method).append(' ').append(r.path == null ? "" : r.path);
                    if (r.status > 0) sb.append(" → ").append(r.status);
                    if (r.durationMs > 0) sb.append(" · ").append(r.durationMs).append("ms");
                }
                if (!isEmpty(r.error)) sb.append(sb.length() > 0 ? " · " : "").append("错误：").append(r.error);
                if (sb.length() > 0) {
                    TextView sub = Widgets.hint(act, sb.toString());
                    sub.setPadding(0, dp(2), 0, 0);
                    sub.setMaxLines(2);
                    sub.setEllipsize(TextUtils.TruncateAt.END);
                    row.addView(sub);
                }
                row.setOnClickListener(v -> showLogDetail(r));
                list.addView(row);
            }
            content.addView(list);
        }
        LinearLayout pager = Widgets.hbox(act);
        pager.setPadding(0, dp(6), 0, dp(6));
        MaterialButton prev = Widgets.btn(act, "上一页", false, v -> {
            captureLogQ();
            logOffset = Math.max(0, logOffset - logLimit);
            loadLogs();
        });
        prev.setEnabled(logOffset > 0);
        prev.setAlpha(logOffset > 0 ? 1f : 0.45f);
        pager.addView(prev);
        int from = d.total <= 0 ? 0 : logOffset + 1;
        int to = Math.min(d.total, logOffset + rows.size());
        TextView pt = Widgets.tv(act, "第 " + from + "–" + to + " 条 / 共 " + d.total + " 条" + (logLoading ? " · 加载中…" : ""), 12, Widgets.muted(), false);
        pt.setGravity(Gravity.CENTER);
        pager.addView(pt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        MaterialButton next = Widgets.btn(act, "下一页", false, v -> {
            captureLogQ();
            logOffset = logOffset + logLimit;
            loadLogs();
        });
        next.setEnabled(logOffset + logLimit < d.total);
        next.setAlpha(logOffset + logLimit < d.total ? 1f : 0.45f);
        pager.addView(next);
        content.addView(pager);

        // config & files
        LinearLayout cf = card("日志配置与轮转文件", "调整记录级别、轮转与保留策略；文件位于服务器数据目录。");
        cf.addView(Widgets.label(act, "记录级别"));
        Widgets.Flow lvf = flow(cf);
        String[][] cfgLv = {{"debug", "DEBUG（最详细）"}, {"info", "INFO（推荐）"}, {"warn", "WARN"}, {"error", "ERROR"}};
        for (final String[] cl : cfgLv) {
            flowChip(lvf, cl[1], cl[0].equals(cfgLevelDraft), () -> {
                cfgLevelDraft = cl[0];
                renderTab();
            });
        }
        cf.addView(switchRow("输出到控制台", null, cfgConsoleDraft, true, v -> cfgConsoleDraft = v));
        cf.addView(switchRow("写入轮转文件", null, cfgFileDraft, true, v -> cfgFileDraft = v));
        final EditText retainEt = Widgets.number(act, "1–365", String.valueOf(cfg.retainDays));
        field(cf, "文件保留天数", retainEt);
        final EditText mbEt = Widgets.number(act, "1–500", String.valueOf(cfg.maxFileMB));
        field(cf, "单文件轮转上限（MB）", mbEt);
        final EditText rowsEt = Widgets.number(act, "100–500000", String.valueOf(cfg.maxRecords));
        field(cf, "SQLite 最多保留条数", rowsEt);
        Widgets.Flow cfBtn = actions(cf);
        flowBtn(cfBtn, "保存日志配置", true, v -> {
            Models.LogConfig ncfg = new Models.LogConfig();
            ncfg.level = cfgLevelDraft;
            ncfg.console = cfgConsoleDraft;
            ncfg.file = cfgFileDraft;
            ncfg.retainDays = Math.max(1, Math.min(365, parseIntSafe(Ui.str(retainEt), cfg.retainDays)));
            ncfg.maxFileMB = Math.max(1, Math.min(500, parseIntSafe(Ui.str(mbEt), cfg.maxFileMB)));
            ncfg.maxRecords = Math.max(100, Math.min(500000, parseIntSafe(Ui.str(rowsEt), cfg.maxRecords)));
            core.async(() -> core.meta.saveLogsConfig(ncfg), new Core.Cb<JsonObject>() {
                @Override
                public void ok(JsonObject o) {
                    toast("日志配置已保存");
                    loadLogs();
                }

                @Override
                public void fail(ApiException e) {
                    toast("保存失败：" + Ui.errText(e));
                }
            });
        });
        cf.addView(Widgets.spacer(act, 8));
        cf.addView(Widgets.label(act, "轮转文件"));
        if (!isEmpty(files.dir)) cardHint(cf, "目录：" + files.dir + " · 文件日志" + (files.enabled ? "已启用" : "未启用") + " · 共 " + files.fileCount + " 个 · " + Fmt.fmtSize(files.totalBytes));
        List<Models.LogFileInfo> fl = files.files == null ? new ArrayList<>() : files.files;
        if (fl.isEmpty()) {
            cardHint(cf, "暂无轮转文件");
        } else {
            for (final Models.LogFileInfo fi : fl) {
                LinearLayout row = Widgets.hbox(act);
                row.setPadding(0, dp(7), 0, dp(7));
                LinearLayout info = Widgets.vbox(act);
                info.addView(Widgets.tv(act, fi.name, 12.5f, Widgets.text(), false));
                info.addView(Widgets.hint(act, Fmt.fmtSize(fi.size) + (isEmpty(fi.modifiedAt) ? "" : " · " + Fmt.fmtDateTime(fi.modifiedAt))));
                row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                MaterialButton dl = Widgets.btn(act, "导出", false, v -> saveLogExport(fi.name, fi.name));
                row.addView(dl);
                cf.addView(row);
            }
        }
    }

    /** 服务端 GitHub 版本检测结果：有更新时高亮提示，可打开发布页或立即检查。 */
    private void renderUpdateCard() {
        if (updateInfo == null) {
            if (!updateLoading) {
                updateLoading = true;
                core.async(() -> core.meta.updateInfo(), new Core.Cb<Models.UpdateInfo>() {
                    @Override
                    public void ok(Models.UpdateInfo u) {
                        updateLoading = false;
                        updateInfo = u;
                        if ("about".equals(tab) && alive) renderTab();
                    }

                    @Override
                    public void fail(ApiException e) {
                        updateLoading = false;
                        if ("about".equals(tab) && alive) renderTab();
                    }
                });
            }
            return;
        }
        final Models.UpdateInfo u = updateInfo;
        String title = u.hasUpdate ? "发现新版本 " + (isEmpty(u.latest) ? "" : u.latest) : "版本已是最新";
        String desc = "当前 v" + (isEmpty(u.current) ? "—" : u.current)
                + (isEmpty(u.publishedAt) ? "" : " · 发布于 " + u.publishedAt)
                + (isEmpty(u.checkedAt) ? "" : " · 检查于 " + Fmt.fmtDateTime(u.checkedAt));
        LinearLayout c = card("版本更新 · " + title, desc);
        if (!isEmpty(u.error)) cardWarn(c, "检查失败：" + u.error, Widgets.DANGER);
        if (!isEmpty(u.latest)) {
            kvText(c, "最新版本", u.latest + (isEmpty(u.releaseName) ? "" : "（" + u.releaseName + "）"), 0);
        }
        if (!isEmpty(u.notes)) {
            String note = u.notes.length() > 1500 ? u.notes.substring(0, 1500) + "…" : u.notes;
            TextView n = Widgets.tv(act, note, 12.5f, Widgets.muted(), false);
            n.setPadding(0, dp(6), 0, dp(6));
            n.setLineSpacing(dp(3), 1f);
            c.addView(n);
        }
        Widgets.Flow f = actions(c);
        if (u.hasUpdate) {
            flowBtn(f, "打开发布页下载", true, v -> openReleasePage(u));
        }
        flowBtn(f, "立即检查", !u.hasUpdate, v -> checkUpdateNow());
        flowBtn(f, "打开发布页", false, v -> openReleasePage(u));
    }

    private void openReleasePage(Models.UpdateInfo u) {
        String url = isEmpty(u.htmlUrl) ? "https://github.com/cvpia/MetaStream/releases" : u.htmlUrl;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (RuntimeException e) {
            toast("无法打开浏览器，发布页：" + url);
        }
    }

    private void checkUpdateNow() {
        toast("正在检查新版本…");
        core.async(() -> core.meta.checkUpdate(), new Core.Cb<Models.UpdateInfo>() {
            @Override
            public void ok(Models.UpdateInfo u) {
                updateInfo = u;
                if (u != null && u.hasUpdate) toast("发现新版本 " + (isEmpty(u.latest) ? "" : u.latest));
                else if (u != null && !isEmpty(u.error)) toast("检查失败：" + u.error);
                else toast("当前已是最新版本");
                if ("about".equals(tab) && alive) renderTab();
            }

            @Override
            public void fail(ApiException e) {
                toast("检查失败：" + Ui.errText(e));
            }
        });
    }

    private void saveLogExport(final String file, String fileName) {
        final String name;
        if (!isEmpty(fileName)) name = fileName;
        else name = "metastream-logs-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new java.util.Date()) + ".jsonl";
        toast("正在导出日志…");
        core.io(() -> {
            try {
                File dir = core.app.getExternalFilesDir(null);
                if (dir == null) dir = core.app.getFilesDir();
                File out = new File(new File(dir, "exports"), name);
                core.api.downloadTo(core.meta.logsExportUrl(file), out);
                core.toast("日志已导出：" + out.getAbsolutePath());
            } catch (ApiException e) {
                core.toast("导出失败：" + Ui.errText(e));
            } catch (RuntimeException e) {
                core.toast("导出失败：" + ApiClient.safeMessage(e));
            }
        });
    }

    // ------------------------------------------------------------------
    // About
    // ------------------------------------------------------------------
    private void renderAbout() {
        if (aboutData == null) {
            if (!aboutLoading) {
                aboutLoading = true;
                core.async(() -> core.meta.about(), new Core.Cb<Models.About>() {
                    @Override
                    public void ok(Models.About a) {
                        aboutLoading = false;
                        aboutData = a;
                        if ("about".equals(tab) && alive) renderTab();
                    }

                    @Override
                    public void fail(ApiException e) {
                        aboutLoading = false;
                        if ("about".equals(tab) && alive) {
                            LinearLayout ec = card("关于", null);
                            cardWarn(ec, "加载失败：" + Ui.errText(e), Widgets.DANGER);
                            Widgets.Flow ef = actions(ec);
                            flowBtn(ef, "重试", true, v -> renderTab());
                        }
                    }
                });
            }
            if (aboutData == null) {
                content.addView(Widgets.loading(act));
                return;
            }
        }
        final Models.About a = aboutData;
        Models.DatabaseStats db = a.database == null ? new Models.DatabaseStats() : a.database;
        LinearLayout c = card("MetaStream v" + (a.version == null ? "" : a.version), "115 网盘 302 影视中心 · MoviePilot 分类 · SQLite 数据库");
        kvText(c, "软件版本", "v" + (isEmpty(a.version) ? "—" : a.version), 0);
        kvText(c, "运行环境", (isEmpty(a.goVersion) ? "" : a.goVersion) + " · " + (isEmpty(a.platform) ? "" : a.platform), 0);
        kvText(c, "数据库引擎", (isEmpty(db.engine) ? "SQLite" : db.engine) + " · " + (isEmpty(db.journalMode) ? "WAL" : db.journalMode), 0);
        kvText(c, "数据库文件", (isEmpty(db.path) ? "—" : db.path) + " · " + Fmt.fmtSize(db.sizeBytes), 0);
        kvText(c, "数据规模", db.libraryCount + " 部影片 · " + db.transferCount + " 条转存记录", 0);
        kvText(c, "Schema 版本", String.valueOf(db.schemaVersion), 0);
        kvText(c, "网盘挂载目录", "/" + (isEmpty(a.mount) ? "MetaStream" : a.mount) + ("flat".equals(a.categoryMode) ? "（平铺）" : "（分类）"), 0);
        kvText(c, "STRM 目录", isEmpty(a.strmDir) ? "—" : a.strmDir, 0);
        kvText(c, "影视库数量", String.valueOf(a.libraryCount), 0);
        Widgets.Flow f = actions(c);
        flowBtn(f, "GitHub 项目主页", true, v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(isEmpty(a.repo) ? "https://github.com/cvpia/MetaStream" : a.repo)));
            } catch (RuntimeException e) {
                toast("无法打开浏览器");
            }
        });
        flowBtn(f, "刷新", false, v -> {
            aboutData = null;
            renderTab();
        });

        renderUpdateCard();

        LinearLayout tc = card("最近转存记录", null);
        List<Models.TransferRecord> recs = a.recentTransfers == null ? new ArrayList<>() : a.recentTransfers;
        if (recs.isEmpty()) {
            cardHint(tc, "暂无转存记录");
        } else {
            for (Models.TransferRecord t : recs) {
                LinearLayout item = Widgets.vbox(act);
                item.setBackground(Ui.roundRectStroke(act, Widgets.panel2(), Widgets.border(), 10, 1));
                item.setPadding(dp(10), dp(8), dp(10), dp(8));
                LinearLayout.LayoutParams ilp = Widgets.matchWrap();
                ilp.bottomMargin = dp(6);
                item.setLayoutParams(ilp);
                LinearLayout top = Widgets.hbox(act);
                top.addView(Widgets.tv(act, isEmpty(t.title) ? "（无标题）" : t.title, 12.5f, Widgets.text(), true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                String st = isEmpty(t.status) ? "" : t.status;
                if (!st.isEmpty()) {
                    TextView bt = Widgets.tv(act, st, 10.5f, Widgets.accent(), true);
                    bt.setBackground(Ui.roundRect(act, Ui.alpha(Widgets.accent(), 0.15f), 6));
                    bt.setPadding(dp(6), dp(2), dp(6), dp(2));
                    top.addView(bt);
                }
                item.addView(top);
                StringBuilder sb = new StringBuilder();
                if (!isEmpty(t.kind)) sb.append(t.kind);
                if (!isEmpty(t.category)) sb.append(sb.length() > 0 ? " · " : "").append(t.category);
                if (t.itemCount > 0) sb.append(sb.length() > 0 ? " · " : "").append(t.itemCount).append(" 个文件");
                if (!isEmpty(t.createdAt)) sb.append(sb.length() > 0 ? " · " : "").append(Fmt.fmtDateTime(t.createdAt));
                if (sb.length() > 0) {
                    TextView sub = Widgets.hint(act, sb.toString());
                    sub.setPadding(0, dp(2), 0, 0);
                    item.addView(sub);
                }
                if (!isEmpty(t.panPath)) {
                    TextView pp = Widgets.tv(act, "115 目录 " + t.panPath, 11.5f, Widgets.muted(), false);
                    pp.setPadding(0, dp(2), 0, 0);
                    item.addView(pp);
                }
                if (!isEmpty(t.message)) {
                    TextView mm = Widgets.tv(act, t.message, 11.5f, Widgets.muted(), false);
                    mm.setPadding(0, dp(2), 0, 0);
                    item.addView(mm);
                }
                tc.addView(item);
            }
        }
    }
}
