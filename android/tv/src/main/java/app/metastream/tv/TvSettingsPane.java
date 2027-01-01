package app.metastream.tv;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import app.metastream.core.ApiClient;
import app.metastream.core.ApiException;
import app.metastream.core.AppLock;
import app.metastream.core.Core;
import app.metastream.core.Fmt;
import app.metastream.core.Models;
import app.metastream.core.R;
import app.metastream.core.Ui;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import okhttp3.Request;
import okhttp3.Response;

/** TV 设置中心：左侧分类列表 + 右侧可遥控表单。管理员分类与普通账号 / 本地独立模式分别呈现。 */
public class TvSettingsPane {
    private final Activity act;
    private final TvHost host;
    private final Core core;
    private final LinearLayout root;
    private final LinearLayout catCol;
    private final LinearLayout catBox;
    private final LinearLayout contentBox;
    private final ScrollView contentScroll;
    private final Map<String, TextView> tabViews = new LinkedHashMap<>();
    private String tab = "";
    private boolean shown = false, wasPaused = false;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private static final String[] ADMIN_TABS = {"appearance", "pan115", "cue", "pansou", "tmdb", "play", "dirs", "autoplan", "accounts", "security", "logs", "about", "server"};
    private static final String[] ADMIN_LABELS = {"外观皮肤", "115 网盘", "Cue 检索网关", "PanSou 搜索", "TMDB 与代理", "播放与 STRM", "目录分类", "自动转存", "账号管理", "访问安全", "日志中心", "关于", "运行模式"};
    private static final String[] USER_TABS = {"profile"};
    private static final String[] USER_LABELS = {"个人设置"};

    // appearance drafts
    private String uiTheme, uiAccent, uiBgColor;
    private String bgStatusText = "";

    // 115 QR state
    private List<Models.QRChannel> qrChannels;
    private boolean qrChannelsLoaded = false;
    private String qrChannel = "wechatmini";
    private String qrUid = "", qrImageUrl = "", qrStatusText = "";
    private int qrStatusKind = 0;
    private boolean qrBusy = false, qrExpired = false, qrActive = false, qrShow = false;
    private int qrGen = 0;
    /** 防止重复投递 qrTick 造成多条并发轮询链同时换票。 */
    private boolean qrTickInFlight = false;
    private String qrRenderedKey = "";
    private FrameLayout qrFrameBox;
    private TextView qrStatusTv, qrStartBtn;

    // play tab inputs
    private EditText plStrmEt, plCacheEt, plPublicEt, plSubKeyEt;

    // dirs
    private String dirMode;
    private String dirResultText = "";

    // autoplan
    private Models.AutoPlanGet apGet;
    private Models.AutoPlanStatus apProgress;
    private boolean apLoading = false;
    private String apError = "";
    private Models.AutoPriority prioDraft;
    private boolean apShowForm = false;
    private int apEditIndex = -1;
    private String rfName = "", rfSource = "tmdb", rfType = "movie", rfCategory = "", rfYear = "", rfGenre = "", rfRegion = "", rfRating = "", rfSort = "", rfKind = "any";
    private boolean apOnlyMissingDraft = true, apDryRunDraft = false;
    private TextView apStatusTv, apDetailTv;
    private ProgressBar apBar;
    private Runnable apPoll;

    // accounts
    private Models.AccountList accounts;
    private boolean accLoading = false;
    private String accError = "";
    private String newUserDraft = "", newPwDraft = "", newRole = "member", newExpire = oneYearLater();
    private boolean newCanAdd = true, newCanDirect = false, newCanRelay = false;

    // logs
    private Models.LogsResponse logsData;
    private boolean logsLoading = false;
    private String logsError = "";
    private int logsOffset = 0, logsReqId = 0;
    private final int logLimit = 60;
    private String logLevel = "", logCategory = "", logSince = "24h", logQ = "";
    private static final String[] LOG_CATS = {"http", "audit", "cue", "transfer", "offline", "autoplan", "library", "play", "logs", "system"};

    // about
    private Models.About aboutData;
    private boolean aboutLoading = false;
    private Models.UpdateInfo updateInfo;
    private boolean updateLoading = false;
    private String aboutError = "";

    public TvSettingsPane(Activity act, TvHost host) {
        this.act = act;
        this.host = host;
        this.core = Core.get();
        root = TvUi.hbox(act);
        root.setBackgroundColor(TvUi.BG);
        catCol = TvUi.vbox(act);
        catCol.setBackgroundColor(TvUi.BG2);
        catCol.setPadding(TvUi.dp(10), TvUi.dp(14), TvUi.dp(10), TvUi.dp(14));
        int catW = TvUi.shortScreen() ? 126 : 158;
        catCol.setLayoutParams(new LinearLayout.LayoutParams(TvUi.dp(catW), ViewGroup.LayoutParams.MATCH_PARENT));
        catBox = TvUi.vbox(act);
        catCol.addView(catBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        ScrollView catScroll = new ScrollView(act);
        catScroll.setVerticalScrollBarEnabled(false);
        catScroll.addView(catCol, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(catScroll, new LinearLayout.LayoutParams(TvUi.dp(catW), ViewGroup.LayoutParams.MATCH_PARENT));
        View line = new View(act);
        line.setBackgroundColor(TvUi.BORDER);
        root.addView(line, new LinearLayout.LayoutParams(Math.max(1, TvUi.dp(1)), ViewGroup.LayoutParams.MATCH_PARENT));
        contentBox = TvUi.vbox(act);
        contentBox.setPadding(TvUi.dp(20), TvUi.dp(14), TvUi.dp(22), TvUi.dp(30));
        contentScroll = new ScrollView(act);
        contentScroll.setVerticalScrollBarEnabled(false);
        contentScroll.setClipToPadding(false);
        contentScroll.addView(contentBox, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(contentScroll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        buildTabs();
        tab = core.isLocalMode() ? "appearance" : (core.isAdmin() ? "appearance" : "profile");
        styleTabs();
        renderCurrent(false);
    }

    public View view() {
        return root;
    }

    /** Currently selected settings category key (used to restore the page after a theme rebuild). */
    public String currentTab() {
        return tab;
    }

    // ------------------------------------------------------------------
    // Tabs & lifecycle
    // ------------------------------------------------------------------
    private void buildTabs() {
        catBox.removeAllViews();
        tabViews.clear();
        boolean local = core.isLocalMode();
        boolean admin = core.isAdmin();
        if (admin) {
            for (int i = 0; i < ADMIN_TABS.length; i++) {
                addTabView(ADMIN_TABS[i], ADMIN_LABELS[i]);
            }
        } else {
            for (int i = 0; i < USER_TABS.length; i++) addTabView(USER_TABS[i], USER_LABELS[i]);
        }
        if (!tabViews.containsKey(tab)) tab = local ? "appearance" : (admin ? "appearance" : "profile");
    }

    private void addTabView(final String key, String label) {
        TextView t = TvUi.tv(act, label, 14.5f, TvUi.TEXT, true);
        t.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        t.setPadding(TvUi.dp(12), TvUi.dp(11), TvUi.dp(8), TvUi.dp(11));
        t.setFocusable(true);
        t.setClickable(true);
        t.setOnClickListener(v -> {
            if (key.equals(tab)) {
                renderCurrent(true);
            } else {
                selectTab(key);
            }
        });
        t.setOnFocusChangeListener((v, has) -> {
            boolean active = key.equals(tab);
            styleTab(t, active, has);
            TvUi.scale(t, has ? 1.03f : 1f);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = TvUi.dp(4);
        catBox.addView(t, lp);
        tabViews.put(key, t);
    }

    private void styleTab(TextView t, boolean active, boolean focused) {
        if (active) {
            t.setBackground(TvUi.round(TvUi.accent(), focused ? TvUi.ring() : TvUi.accent(), 11, focused ? 2.5f : 0));
            t.setTextColor(TvUi.onAccent());
        } else {
            t.setBackground(TvUi.round(focused ? TvUi.PANEL2 : 0x00000000, focused ? TvUi.accent() : 0x00000000, 11, focused ? 2.5f : 0));
            t.setTextColor(focused ? TvUi.FOCUS_TEXT : TvUi.TEXT);
        }
    }

    private void styleTabs() {
        for (Map.Entry<String, TextView> e : tabViews.entrySet()) {
            styleTab(e.getValue(), e.getKey().equals(tab), e.getValue().isFocused());
        }
    }

    public void selectTab(String key) {
        if (!core.isLocalMode() && !core.isAdmin()) key = "profile";
        if (key == null || !tabViews.containsKey(key)) key = core.isLocalMode() ? "appearance" : (core.isAdmin() ? "appearance" : "profile");
        if ("pan115".equals(tab) && !"pan115".equals(key)) resetQr();
        if ("autoplan".equals(tab) && !"autoplan".equals(key)) stopApPoll();
        tab = key;
        styleTabs();
        renderCurrent(true);
    }

    public void onShown() {
        shown = true;
        if ("autoplan".equals(tab)) startApPoll();
        if ("pan115".equals(tab) && qrActive) handler.postDelayed(qrTick, 300);
    }

    public void onHidden() {
        shown = false;
        stopApPoll();
        handler.removeCallbacks(qrTick);
        resetQr();
        apShowForm = false;
    }

    public void onResume() {
        shown = true;
        if (wasPaused) {
            wasPaused = false;
            renderCurrent(true);
        }
    }

    public void onPause() {
        shown = false;
        wasPaused = true;
        stopApPoll();
        handler.removeCallbacks(qrTick);
    }

    public void requestInitialFocus() {
        TextView t = tabViews.get(tab);
        if (t != null) t.post(t::requestFocus);
    }

    private void renderCurrent(boolean focusContent) {
        stopApPoll();
        contentBox.removeAllViews();
        if (core.isLocalMode() || core.isAdmin()) buildTabsIfNeeded();
        String forTab = tab;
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
                case "autoplan": renderAutoplan(); break;
                case "accounts": renderLocalAccounts(); break;
                case "security": renderLocalSecurity(); break;
                case "logs": renderLocalLogs(); break;
                case "appearance":
                default: tab = "appearance"; renderAppearance(); break;
            }
        } else if (core.isAdmin()) switch (tab) {
            case "appearance": renderAppearance(); break;
            case "pan115": renderPan115(); break;
            case "cue": renderCue(); break;
            case "pansou": renderPansou(); break;
            case "tmdb": renderTmdb(); break;
            case "play": renderPlay(); break;
            case "dirs": renderDirs(); break;
            case "autoplan": renderAutoplan(); break;
            case "accounts": renderAccounts(); break;
            case "security": renderSecurity(); break;
            case "logs": renderLogs(); break;
            case "about": renderAbout(); break;
            case "server": renderServer(); break;
            default: renderProfile(); break;
        } else renderProfile();
        styleTabs();
        if ("autoplan".equals(tab)) startApPoll();
        if ("pan115".equals(tab) && qrActive) handler.postDelayed(qrTick, 300);
        if (focusContent) {
            contentBox.post(() -> {
                if (!shown || !forTab.equals(tab)) return;
                View f = TvUi.firstFocusable(contentBox);
                if (f != null) f.requestFocus();
            });
        }
    }

    private boolean tabsBuiltForAdmin = false;
    private boolean tabsBuiltForLocal = false;

    private void buildTabsIfNeeded() {
        if (tabsBuiltForAdmin == core.isAdmin() && tabsBuiltForLocal == core.isLocalMode()
                && tabViews.containsKey(tab)) return;
        tabsBuiltForAdmin = core.isAdmin();
        tabsBuiltForLocal = core.isLocalMode();
        buildTabs();
    }

    // ------------------------------------------------------------------
    // Shared helpers
    // ------------------------------------------------------------------
    private static boolean isEmpty(String s) {
        return s == null || s.trim().isEmpty();
    }

    private void toast(String msg) {
        if (msg != null) Ui.toast(act, msg);
    }

    private <T> void call(java.util.concurrent.Callable<T> work, Consumer<T> ok) {
        core.async(work, new Core.Cb<T>() {
            @Override
            public void ok(T v) {
                if (ok != null) ok.accept(v);
            }

            @Override
            public void fail(ApiException e) {
                toast(Ui.errText(e));
            }
        });
    }

    private LinearLayout card(String heading, String desc) {
        LinearLayout c = TvUi.sectionCard(act, heading, desc);
        LinearLayout.LayoutParams lp = TvUi.matchWrap();
        lp.bottomMargin = TvUi.dp(12);
        contentBox.addView(c, lp);
        return c;
    }

    private void field(LinearLayout parent, String label, EditText et) {
        parent.addView(TvUi.label(act, label));
        parent.addView(et, TvUi.matchWrap());
    }

    private void hint(LinearLayout parent, String text) {
        TextView h = TvUi.hint(act, text);
        h.setPadding(0, TvUi.dp(6), 0, 0);
        parent.addView(h, TvUi.matchWrap());
    }

    private void warn(ViewGroup parent, String text, int color) {
        TextView h = TvUi.tv(act, text, 13.5f, color, true);
        h.setPadding(0, TvUi.dp(6), 0, 0);
        parent.addView(h, TvUi.matchWrap());
    }

    private TvUi.Flow flow(LinearLayout parent) {
        TvUi.Flow f = TvUi.flow(act);
        LinearLayout.LayoutParams lp = TvUi.matchWrap();
        lp.topMargin = TvUi.dp(8);
        parent.addView(f, lp);
        return f;
    }

    private TextView addBtn(TvUi.Flow flow, String label, boolean primary, Runnable onClick) {
        TextView b = TvUi.btn(act, label, primary, v -> onClick.run());
        TvUi.flowAdd(flow, b, 8, 8);
        return b;
    }

    private void addBadge(TvUi.Flow flow, String text, int color) {
        TextView b = TvUi.badge(act, text, color);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, TvUi.dp(4), TvUi.dp(8), TvUi.dp(4));
        flow.addView(b, lp);
    }

    private void kv(LinearLayout parent, String k, String v) {
        LinearLayout row = TvUi.hbox(act);
        row.setPadding(0, TvUi.dp(4), 0, TvUi.dp(4));
        TextView kt = TvUi.tv(act, k, 13.5f, TvUi.MUTED, false);
        kt.setLayoutParams(new LinearLayout.LayoutParams(TvUi.dp(138), ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(kt);
        TextView vt = TvUi.tv(act, v == null || v.isEmpty() ? "—" : v, 14, TvUi.TEXT, false);
        vt.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(vt);
        parent.addView(row, TvUi.matchWrap());
    }

    private TextView choiceRow(LinearLayout parent, String label, String valueText, Runnable onClick) {
        LinearLayout row = TvUi.hbox(act);
        row.setPadding(0, TvUi.dp(4), 0, TvUi.dp(4));
        TextView l = TvUi.tv(act, label, 14, TvUi.MUTED, false);
        l.setLayoutParams(new LinearLayout.LayoutParams(TvUi.dp(138), ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(l);
        TextView v = TvUi.btn(act, valueText, false, x -> onClick.run());
        v.setTextSize(14);
        v.setMinHeight(TvUi.dp(36));
        v.setPadding(TvUi.dp(14), TvUi.dp(6), TvUi.dp(14), TvUi.dp(6));
        row.addView(v);
        parent.addView(row, TvUi.matchWrap());
        return v;
    }

    private static String[] optKeys(List<Models.Option> opts) {
        String[] out = new String[opts.size()];
        for (int i = 0; i < opts.size(); i++) out[i] = opts.get(i).key;
        return out;
    }

    private static String[] optLabels(List<Models.Option> opts) {
        String[] out = new String[opts.size()];
        for (int i = 0; i < opts.size(); i++) out[i] = opts.get(i).label;
        return out;
    }

    private static int indexOfKey(List<Models.Option> opts, String key) {
        for (int i = 0; i < opts.size(); i++) if (opts.get(i).key.equals(key)) return i;
        return 0;
    }

    private static String labelOfKey(List<Models.Option> opts, String key, String fallback) {
        for (Models.Option o : opts) if (o.key.equals(key)) return o.label;
        return fallback;
    }

    private static String labelOfTable(String[][] table, String key) {
        for (String[] row : table) if (row[0].equals(key)) return row[1];
        return key == null ? "" : key;
    }

    private static List<Models.Option> withEmpty(List<Models.Option> src, String emptyLabel) {
        List<Models.Option> out = new ArrayList<>();
        boolean hasEmpty = src != null && !src.isEmpty() && (src.get(0).key == null || src.get(0).key.isEmpty());
        if (!hasEmpty) out.add(new Models.Option("", emptyLabel));
        if (src != null) out.addAll(src);
        return out;
    }

    private static void onText(EditText et, Consumer<String> setter) {
        et.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                setter.accept(s == null ? "" : s.toString());
            }
        });
    }

    private static String oneYearLater() {
        Calendar c = Calendar.getInstance();
        c.add(Calendar.YEAR, 1);
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(c.getTime());
    }

    private static String dateOnly10(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        return s.length() >= 10 ? s.substring(0, 10) : s;
    }

    private class ChipGroup {
        final String[] keys;
        final TextView[] chips;
        String value;

        ChipGroup(TvUi.Flow flow, String[] keys, String[] labels, String value, Consumer<String> onChange) {
            this.keys = keys;
            this.value = value;
            chips = new TextView[keys.length];
            for (int i = 0; i < keys.length; i++) {
                final int idx = i;
                chips[i] = TvUi.chip(act, labels[i], keys[i].equals(value), v -> {
                    if (keys[idx].equals(this.value)) return;
                    this.value = keys[idx];
                    for (int j = 0; j < chips.length; j++) TvUi.setChip(chips[j], j == idx);
                    if (onChange != null) onChange.accept(this.value);
                });
                TvUi.flowAdd(flow, chips[i], 8, 8);
            }
        }
    }

    // ------------------------------------------------------------------
    // profile (non-admin) / server
    // ------------------------------------------------------------------
    private void renderProfile() {
        Models.UserView u = core.user();
        LinearLayout c1 = card("账号信息", "当前登录账号与权限总览（由管理员在「账号管理」中配置）。");
        if (u != null) {
            TvUi.Flow f = flow(c1);
            addBadge(f, u.username, TvUi.accent());
            addBadge(f, Fmt.roleLabel(u.role), TvUi.OK);
            addBadge(f, u.canPlay ? "允许播放视频" : "不可播放视频", u.canPlay ? TvUi.OK : TvUi.DANGER);
            addBadge(f, u.canAdd ? "可查找 / 添加资源" : "不可添加资源", u.canAdd ? TvUi.OK : TvUi.MUTED);
            addBadge(f, u.canDirect ? "302 直连" : "不可 302 直连", u.canDirect ? TvUi.OK : TvUi.MUTED);
            addBadge(f, u.canRelay ? "NAS 转发" : "不可 NAS 转发", u.canRelay ? TvUi.OK : TvUi.MUTED);
            addBadge(f, "到期：" + Fmt.expireText(u), u.expired ? TvUi.DANGER : TvUi.MUTED);
        } else {
            hint(c1, "登录状态已失效，请重新登录。");
        }

        LinearLayout c2 = card("默认播放方式", "302 直连：直接跳转 115 CDN 播放，不占用服务器带宽；NAS 转发：经服务器 proxy / 转封装 / 转码播放，需要管理员开通 NAS 转发权限。");
        if (u != null && u.canRelay) {
            String cur = "relay".equals(u.playMode) ? "relay" : "302";
            TvUi.Flow f = flow(c2);
            new ChipGroup(f, new String[]{"302", "relay"}, new String[]{"302 直连", "NAS 转发"}, cur, mode -> {
                call(() -> core.meta.setPlayMode(mode), usr -> {
                    if (usr != null && core.auth != null) core.auth.user = usr;
                    toast("默认播放方式已保存");
                    if ("profile".equals(tab) && shown) renderCurrent(true);
                });
            });
            hint(c2, "当前默认：" + Fmt.playModeLabel(u.playMode) + " · 保存后对所有设备上的该账号生效。");
        } else {
            warn(c2, "当前账号未开通 NAS 纯转发权限，仅可使用 302 直连播放。", TvUi.MUTED);
        }

        LinearLayout c3 = card("修改密码", "修改当前账号登录密码（4–64 位）。修改后其它设备上的该账号登录会全部失效。");
        EditText oldPw = TvUi.password(act, "当前密码", "");
        EditText newPw = TvUi.password(act, "新密码（4–64 位）", "");
        EditText newPw2 = TvUi.password(act, "确认新密码", "");
        field(c3, "当前密码", oldPw);
        field(c3, "新密码", newPw);
        field(c3, "确认新密码", newPw2);
        TvUi.Flow f3 = flow(c3);
        addBtn(f3, "修改密码", true, () -> {
            String o = TvUi.raw(oldPw), n = TvUi.raw(newPw), n2 = TvUi.raw(newPw2);
            if (o.isEmpty() || n.isEmpty()) {
                toast("请填写当前密码与新密码");
                return;
            }
            if (n.length() < 4 || n.length() > 64) {
                toast("新密码需为 4–64 位");
                return;
            }
            if (!n.equals(n2)) {
                toast("两次输入的新密码不一致");
                return;
            }
            call(() -> {
                core.meta.changePassword(o, n);
                return true;
            }, ok -> {
                oldPw.setText("");
                newPw.setText("");
                newPw2.setText("");
                toast("密码已修改，其它设备上的该账号登录已失效");
                contentBox.post(() -> oldPw.requestFocus());
            });
        });

        LinearLayout c4 = card("退出登录", "退出当前账号并清除本机登录状态。");
        TvUi.Flow f4 = flow(c4);
        addBtn(f4, "退出登录", false, () -> TvUi.confirm(act, "退出登录", "确定要退出当前账号吗？", "退出登录", host::logout));
    }

    private void chooseMode(boolean local) {
        if (local == core.isLocalMode()) return;
        if (local) {
            core.setLocalMode(true);
            toast("已切换为本地独立模式");
            if (host instanceof TvMainActivity) ((TvMainActivity) host).bootFlow();
            else host.reconnect();
        } else {
            core.setLocalMode(false);
            if (host instanceof TvMainActivity) ((TvMainActivity) host).openServerSetup();
            else host.reconnect();
        }
    }

    /** Local mode keeps the exact same tab list as server mode; server-only panes explain themselves. */
    private void renderServerFeature(String title, String desc) {
        LinearLayout c = card(title, desc);
        hint(c, "本地独立模式不连接 MetaStream 服务端，此项属于服务端配置；在「运行模式」切换为服务端媒体库后可在这里编辑。");
    }

    // ------------------------------------------------------------------
    // Local-mode 访问安全 / 账号管理 / 日志中心
    // ------------------------------------------------------------------
    private void renderLocalSecurity() {
        final boolean enabled = AppLock.isEnabled(act);
        LinearLayout c = card("启动锁", "本地独立模式的访问安全：启动 App 时需要输入这里设置的解锁密码；密码只保存在本机。");
        c.addView(TvUi.switchChip(act, "启用启动锁", enabled, true, v -> {
            if (!v) {
                AppLock.disable(act);
                toast("启动锁已关闭");
                renderCurrent(true);
            } else if (AppLock.setEnabled(act, true)) {
                toast("启动锁已开启");
                renderCurrent(true);
            } else {
                toast("请先在下方设置解锁密码（设置后自动启用）");
                renderCurrent(true);
            }
        }), TvUi.matchWrap());
        final EditText pw1 = TvUi.password(act, "4–64 位解锁密码（数字或字母）", "");
        final EditText pw2 = TvUi.password(act, "再次输入解锁密码", "");
        field(c, AppLock.hasPassword(act) ? "修改解锁密码 · 新密码" : "设置解锁密码", pw1);
        field(c, "确认密码", pw2);
        TvUi.Flow f = flow(c);
        addBtn(f, AppLock.hasPassword(act) ? "保存新密码" : "设置密码并启用", true, () -> {
            String a = TvUi.raw(pw1), b = TvUi.raw(pw2);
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
            renderCurrent(true);
        });
        if (AppLock.hasPassword(act)) {
            TvUi.Flow lf = flow(c);
            addBtn(lf, "立即锁定", false, host::lockNow);
        }
        hint(c, "解锁密码只保存在本机，不随服务端配置同步；忘记密码可在系统设置中清除本应用数据（会同时清除本地影视库与本地配置）。");
    }

    private void renderLocalAccounts() {
        final Models.UserView u = core.user();
        LinearLayout c = card("本机账号", "本地独立模式不连接 MetaStream 服务端，无需登录；当前设备只有一个本机管理员账号，拥有全部播放、检索、转存与设置权限。");
        kv(c, "用户名", u == null || isEmpty(u.username) ? "local" : u.username);
        kv(c, "角色", "本机管理员");
        kv(c, "播放视频", "✓ 已开通");
        kv(c, "发现页添加资源（查找 / 转存 / 115 云下载）", "✓ 已开通");
        kv(c, "115 CDN 302 直连播放", "✓ 已开通");
        LinearLayout c2 = card("访问保护", "本地模式没有服务端账号体系，使用 App 启动锁保护本机媒体库与配置。");
        kv(c2, "启动锁", AppLock.isEnabled(act) ? "✓ 已开启（密码解锁）" : "未开启");
        TvUi.Flow f = flow(c2);
        addBtn(f, "前往访问安全设置", true, () -> {
            tab = "security";
            styleTabs();
            renderCurrent(true);
        });
    }

    private void renderLocalLogs() {
        contentBox.removeAllViews();
        // 注意：card() 已经把卡片挂到 contentBox 上，不能再 addView（会抛「child already has a parent」导致闪退）。
        LinearLayout loading = card("日志中心", "查看本机独立模式的运行日志（登录、检索、转存、自动转存、播放）。");
        loading.addView(TvUi.hint(act, "正在加载日志…"), TvUi.matchWrap());
        core.async(() -> core.api.getJson("/api/local/logs", core.api != null ? ApiClient.map("limit", "200") : null), new Core.Cb<JsonObject>() {
            @Override
            public void ok(JsonObject r) {
                if (!shown || !"logs".equals(tab)) return;
                try {
                    renderLocalLogsWith(r);
                } catch (RuntimeException e) {
                    showLocalLogsError("渲染日志失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
                }
            }

            @Override
            public void fail(ApiException e) {
                if (!shown || !"logs".equals(tab)) return;
                showLocalLogsError("加载失败：" + Ui.errText(e));
            }
        });
    }

    private void showLocalLogsError(String msg) {
        contentBox.removeAllViews();
        LinearLayout c = card("日志中心", null);
        warn(c, msg, TvUi.DANGER);
        TvUi.Flow f = flow(c);
        addBtn(f, "重试", true, () -> renderLocalLogs());
    }

    private void renderLocalLogsWith(JsonObject r) {
        contentBox.removeAllViews();
        JsonArray items = r != null && r.has("items") && r.get("items").isJsonArray() ? r.getAsJsonArray("items") : new JsonArray();
        int total = items.size();
        try {
            total = r != null && r.has("total") ? r.get("total").getAsInt() : items.size();
        } catch (RuntimeException ignored) {
        }
        LinearLayout c = card("日志中心", "本机独立模式运行日志，保存在本机数据库中，最多保留 400 条。");
        kv(c, "日志总数", String.valueOf(total));
        TvUi.Flow fa = flow(c);
        addBtn(fa, "刷新", false, () -> renderLocalLogs());
        addBtn(fa, "清空日志", false, () -> TvUi.confirm(act, "清空日志", "确定清空本机的全部运行日志？", "清空", () -> {
            call(() -> {
                core.api.call("DELETE", "/api/local/logs", null, null);
                return true;
            }, ok -> {
                toast("日志已清空");
                renderLocalLogs();
            });
        }));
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
            LinearLayout row = card("", null);
            int color = "ERROR".equals(lvl) || "FATAL".equals(lvl) ? TvUi.DANGER : "WARN".equals(lvl) ? 0xFFE0A100 : TvUi.OK;
            LinearLayout top = TvUi.hbox(act);
            top.addView(TvUi.tv(act, lvl, 12, color, true));
            top.addView(TvUi.gap(act, 8));
            top.addView(TvUi.hint(act, time + " · " + cat));
            row.addView(top, TvUi.matchWrap());
            row.addView(TvUi.tv(act, msg, 13, TvUi.TEXT, false), TvUi.matchWrap());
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
        contentBox.addView(TvModeCards.build(act, local, true, this::chooseMode), TvUi.matchWrap());
        contentBox.addView(TvUi.vgap(act, 12));
        if (local) {
            LinearLayout note = card("运行模式 · 本地独立模式", "当前不连接服务器：本机直连 115、Cue 网关与 PanSou，SQLite 影视库与 STRM 文件保存在本机，影视库页展示的就是本地媒体库。");
            hint(note, "本地独立模式的全部设置都保存在本机：外观、115、Cue、PanSou、TMDB 与代理、播放与 STRM、目录分类、自动转存、账号、访问安全、日志均在本地生效；服务端地址与访问密钥在「播放与 STRM」中配置，只用于生成 .strm 的免库 302 播放地址。");
            return;
        }

        LinearLayout c = card("服务器地址", "切换 MetaStream 服务器地址；保存后会用新地址重新连接并刷新登录状态。");
        kv(c, "当前地址", core.api.getServer());
        EditText et = TvUi.inputUri(act, "http://192.168.1.10:8080", core.api.getServer());
        field(c, "新的服务器地址", et);
        TvUi.Flow f = flow(c);
        addBtn(f, "保存并重新连接", true, () -> {
            String raw = TvUi.str(et);
            if (raw.isEmpty()) {
                toast("请输入服务器地址");
                return;
            }
            try {
                core.setServer(raw);
            } catch (IllegalArgumentException ex) {
                toast(ex.getMessage());
                return;
            }
            host.reconnect();
        });
        addBtn(f, "填入默认地址", false, () -> {
            et.setText(BuildConfig.DEFAULT_SERVER);
            toast("已填入默认地址，点击「保存并重新连接」生效");
        });
        hint(c, "默认地址：" + BuildConfig.DEFAULT_SERVER + "（构建时可用 -PDEFAULT_SERVER=... 覆盖）。请输入局域网或公网地址，例如 http://192.168.31.178:8080 或 https://media.example.com。");
        c.addView(TvUi.switchChip(act, "信任自签名 HTTPS 证书", core.api.isInsecureTls(), true, v -> {
            core.api.setInsecureTls(v);
            toast(v ? "已开启：将信任该服务器的自签名 HTTPS 证书" : "已关闭：恢复系统证书校验");
        }));
        hint(c, "服务器使用自签名证书 / 私有 CA 时开启（跳过 HTTPS 证书校验，仅建议用于自建服务器与可信网络）。");
    }

    // ------------------------------------------------------------------
    // local-only mode: shared panes handle appearance / 115 / Cue / PanSou /
    // about / run mode; only play + STRM needs a local form.
    // ------------------------------------------------------------------
    private String localStr(JsonObject o, String key, String def) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return def;
        try {
            String v = o.get(key).getAsString();
            return v == null || v.isEmpty() ? def : v;
        } catch (RuntimeException e) {
            return def;
        }
    }

    private void renderLocalPlay() {
        contentBox.removeAllViews();
        contentBox.addView(TvUi.hint(act, "正在读取本地配置…"));
        call(() -> {
            try {
                return core.meta.localStatus();
            } catch (ApiException e) {
                return new JsonObject();
            }
        }, st -> {
            if (shown || core.isLocalMode()) renderLocalPlayWithStatus(st);
        });
    }

    private void renderLocalPlayWithStatus(JsonObject st) {
        contentBox.removeAllViews();
        LinearLayout strmCard = card("播放与 STRM · 本地独立模式", "本地生成的 .strm 写入服务端免库取链地址 GET /api/play/raw/direct?path=...&key=...，服务端无需在库中登记该条目，但需登录 115 且设置访问密钥。本地独立模式播放完全在本机完成：115 直链 302 直连原画，播放器优先硬件解码、内置 FFmpeg 软解兜底；硬件解码不支持的编码由内置 FFmpeg 在本机软解，不依赖服务端（不做降分辨率转码）。");
        EditText strmServer = TvUi.inputUri(act, "http://192.168.31.178:8080", localStr(st, "strmServer", core.api.getServer()));
        EditText strmKey = TvUi.password(act, "服务端访问密钥（key 参数）", localStr(st, "strmKey", ""));
        EditText strmDir = TvUi.input(act, "本机 STRM 保存目录", localStr(st, "strmDir", ""));
        EditText mount = TvUi.input(act, "MetaStream", localStr(st, "mount", "MetaStream"));
        field(strmCard, "服务端 302 地址", strmServer);
        field(strmCard, "访问密钥", strmKey);
        field(strmCard, "本机 STRM 目录", strmDir);
        field(strmCard, "115 挂载目录名", mount);
        hint(strmCard, "STRM 示例：" + localStr(st, "strmUrlSample", ""));
        addBtn(flow(strmCard), "保存本地配置", true, () -> {
            try {
                core.api.normalizeServer(TvUi.str(strmServer));
            } catch (IllegalArgumentException ex) {
                toast("服务端地址格式不正确");
                return;
            }
            call(() -> {
                Map<String, Object> b = new LinkedHashMap<>();
                b.put("strmServer", TvUi.str(strmServer));
                b.put("strmKey", TvUi.raw(strmKey));
                b.put("strmDir", TvUi.str(strmDir));
                b.put("mount", TvUi.str(mount));
                core.meta.localConfigure(b);
                core.refreshBoot();
                return true;
            }, ok -> toast("本地 STRM 配置已保存"));
        });

        LinearLayout libCard = card("本地影视库与 STRM", "离线任务完成后自动写入 STRM；也可手动同步 115 任务与重新生成 STRM。");
        LinearLayout libBox = TvUi.vbox(act);
        libCard.addView(libBox, TvUi.matchWrap());
        TvUi.Flow lf = flow(libCard);
        addBtn(lf, "同步 115 任务并生成 STRM", true, () -> doLocalSync(libBox));
        addBtn(lf, "重新生成 STRM", false, () -> call(core.meta::localStrm, r -> {
            toast("已重新生成 " + localStr(r, "done", "0") + " 个 STRM");
            doLocalSync(libBox);
        }));
        doLocalSync(libBox);
    }

    private void doLocalSync(LinearLayout box) {
        call(() -> {
            try {
                return core.meta.localSync();
            } catch (ApiException e) {
                JsonObject err = new JsonObject();
                err.addProperty("error", Ui.errText(e));
                return err;
            }
        }, r -> {
            box.removeAllViews();
            if (r != null && r.has("error")) {
                box.addView(TvUi.hint(act, "同步失败：" + localStr(r, "error", "")));
                return;
            }
            JsonArray arr = r != null && r.has("items") && r.get("items").isJsonArray() ? r.getAsJsonArray("items") : new JsonArray();
            if (arr.size() == 0) {
                box.addView(TvUi.hint(act, "本地库为空：在发现 / 搜索页查找资源并转存后会出现在这里。"));
                return;
            }
            int finished = 0;
            for (int i = 0; i < arr.size(); i++) {
                JsonObject it = arr.get(i).getAsJsonObject();
                boolean done = "finished".equals(localStr(it, "status", ""));
                if (done) finished++;
                box.addView(TvUi.tv(act, localStr(it, "title", "未命名") + " · " + (done ? "已完成 · STRM 已写入" : "离线下载中"), 14, TvUi.TEXT, false));
                String path = localStr(it, "strmPath", "");
                if (!path.isEmpty()) box.addView(TvUi.hint(act, path));
            }
            box.addView(TvUi.hint(act, "共 " + arr.size() + " 条，已完成 " + finished + " 条"));
        });
    }

    // ------------------------------------------------------------------
    // PanSou 115 share search (shared by server and local modes)
    // ------------------------------------------------------------------
    private void renderPansou() {
        Models.PanSouConfig ps = core.boot != null && core.boot.pansou != null ? core.boot.pansou : new Models.PanSouConfig();
        boolean local = core.isLocalMode();
        LinearLayout c = card("PanSou 115 分享搜索", "Cue 网关负责磁力候选，PanSou 并行检索 115 分享链接；转存 115 分享时会从分享内按片名、年份、版本与集号精准匹配，匹配不到就跳过不保存。");
        hint(c, "内置地址：" + (isEmpty(ps.defaultBaseUrl) ? "https://so.252035.xyz" : ps.defaultBaseUrl)
                + "\n当前生效：" + (isEmpty(ps.effectiveBaseUrl) ? "已禁用 / 未启用" : ps.effectiveBaseUrl)
                + "\n访问令牌：" + (ps.hasToken ? "已保存（下方留空保持不变）" : "未设置")
                + (local ? "\n配置保存在本机。" : "\n配置保存在服务端，手机 · TV · 网页三端共用。"));
        EditText base = TvUi.inputUri(act, "留空使用内置地址", ps.baseUrl == null ? "" : ps.baseUrl);
        EditText token = TvUi.password(act, ps.hasToken ? "已保存（留空保持不变）" : "可选访问令牌", "");
        field(c, "自定义 PanSou 地址（可选）", base);
        field(c, "访问令牌（可选）", token);
        final boolean[] disabledDraft = {ps.disabled};
        final boolean[] clearTokenDraft = {false};
        c.addView(TvUi.label(act, "搜索开关"));
        TvUi.Flow sf = flow(c);
        TvUi.flowAdd(sf, TvUi.switchChip(act, "禁用 PanSou 搜索", ps.disabled, true, v -> disabledDraft[0] = v), 8, 8);
        if (ps.hasToken) {
            TvUi.flowAdd(sf, TvUi.switchChip(act, "清除已保存令牌", false, true, v -> clearTokenDraft[0] = v), 8, 8);
        }
        hint(c, "开启禁用后只使用 Cue 网关检索，不再请求 PanSou 的 115 分享链接。访问令牌留空表示保持不变；仅在需要撤销令牌时打开「清除已保存令牌」。");
        TvUi.Flow f = flow(c);
        addBtn(f, "保存 PanSou 配置", true, () -> {
            String b = TvUi.str(base), t = TvUi.raw(token).trim();
            boolean dis = disabledDraft[0];
            boolean clear = clearTokenDraft[0];
            call(() -> core.meta.savePansou(b, t, dis, clear), r -> {
                String msg = r != null && r.has("message") && !r.get("message").isJsonNull() ? r.get("message").getAsString() : "PanSou 配置已保存";
                toast(msg);
                try {
                    core.refreshBoot();
                } catch (ApiException ignored) {
                }
                if (shown && "pansou".equals(tab)) renderCurrent(true);
            });
        });
        addBtn(f, "测试连接", false, () -> {
            String b = TvUi.str(base), t = TvUi.raw(token).trim();
            boolean dis = disabledDraft[0];
            toast("正在测试 PanSou 连接…");
            call(() -> core.meta.testPansou(b, t, dis), r -> {
                String msg = r != null && r.has("message") && !r.get("message").isJsonNull() ? r.get("message").getAsString() : "PanSou 连接正常";
                toast(msg);
            });
        });
    }

    // ------------------------------------------------------------------
    // appearance
    // ------------------------------------------------------------------
    private void ensureUiDrafts() {
        Models.UIState ui = core.ui();
        if (uiTheme == null) uiTheme = isEmpty(ui.theme) ? "dark" : ui.theme;
        if (uiAccent == null) uiAccent = isEmpty(ui.accent) ? "#00c8a0" : ui.accent;
        if (uiBgColor == null) uiBgColor = ui.bgColor == null ? "" : ui.bgColor;
    }

    private static final String[] BG_KEYS = {"", "#0b0d12", "#0a1626", "#071a16", "#160f26", "#1d1410", "#171a12", "#12161c"};
    private static final String[] BG_LABELS = {"默认", "午夜黑", "深海蓝", "墨绿", "紫夜", "暖棕", "森野", "石墨"};

    private class Swatch {
        final String hex;
        final TextView view;
        boolean selected;

        Swatch(String hex, boolean selected) {
            this.hex = hex;
            this.selected = selected;
            view = new TextView(act);
            view.setLayoutParams(new LinearLayout.LayoutParams(TvUi.dp(40), TvUi.dp(40)));
            view.setFocusable(true);
            view.setClickable(true);
            view.setOnFocusChangeListener((v, has) -> {
                paint(has);
                TvUi.scale(v, has ? 1.22f : 1f);
                v.setElevation(has ? TvUi.dp(6) : 0);
            });
            paint(false);
        }

        void paint(boolean focused) {
            int c;
            try {
                c = Color.parseColor(hex);
            } catch (RuntimeException e) {
                c = TvUi.accent();
            }
            int stroke = focused ? TvUi.ring() : (selected ? TvUi.ring() : Ui.alpha(TvUi.ring(), 0.55f));
            float sd = focused ? 3f : (selected ? 2.5f : 1f);
            view.setBackground(TvUi.oval(c, stroke, sd));
        }

        void setSelected(boolean s) {
            selected = s;
            paint(view.isFocused());
        }
    }

    private void renderAppearance() {
        ensureUiDrafts();
        Models.UIState curUi = core.ui();
        LinearLayout c1 = card("主题与主题色", "主题模式会保存到服务器并同步到三端；深色 / 浅色 / 跟随系统会立即应用到 TV 端界面（含液态玻璃与自定义背景色）。");
        c1.addView(TvUi.label(act, "主题模式"));
        TvUi.Flow tf = flow(c1);
        new ChipGroup(tf, new String[]{"dark", "light", "system"}, new String[]{"深色", "浅色", "跟随系统"}, uiTheme, v -> {
            uiTheme = v;
            // 主题模式是最常切换的选项：点选后立即保存并重建界面，无需再点「保存外观设置」
            saveUiDraft();
        });
        c1.addView(TvUi.label(act, "主题色"));
        final TextView accentLabel = TvUi.hint(act, "当前主题色：" + uiAccent);
        accentLabel.setPadding(0, TvUi.dp(2), 0, TvUi.dp(4));
        c1.addView(accentLabel);
        TvUi.Flow sf = TvUi.flow(act);
        LinearLayout.LayoutParams sfLp = TvUi.matchWrap();
        sfLp.topMargin = TvUi.dp(4);
        c1.addView(sf, sfLp);
        final List<Swatch> swatches = new ArrayList<>();
        for (final String hex : Core.ACCENTS) {
            final Swatch sw = new Swatch(hex, hex.equalsIgnoreCase(uiAccent));
            sw.view.setOnClickListener(v -> {
                uiAccent = hex;
                for (Swatch other : swatches) other.setSelected(other == sw);
                accentLabel.setText("当前主题色：" + uiAccent);
            });
            swatches.add(sw);
            TvUi.flowAdd(sf, sw.view, 10, 8);
        }
        TvUi.Flow af = flow(c1);
        addBtn(af, "自定义主题色", false, () -> TvUi.prompt(act, "自定义主题色", "#RRGGBB", uiAccent, false, val -> {
            String h = val == null ? "" : val.trim();
            if (!h.matches("^#[0-9a-fA-F]{6}$")) {
                toast("请输入正确的十六进制颜色，例如 #ff7a45");
                return;
            }
            uiAccent = h.toLowerCase(Locale.ROOT);
            for (Swatch other : swatches) other.setSelected(other.hex.equalsIgnoreCase(uiAccent));
            accentLabel.setText("当前主题色：" + uiAccent);
            toast("已应用自定义主题色，点击「保存外观设置」生效");
        }));
        hint(c1, "当前自定义主题色：" + uiAccent + "。");

        LinearLayout c2 = card("背景色", "用于液态玻璃与页面底色；留空恢复默认背景。");
        TvUi.Flow bf = flow(c2);
        new ChipGroup(bf, BG_KEYS, BG_LABELS, uiBgColor == null ? "" : uiBgColor, v -> uiBgColor = v);
        final TextView bgLabel = TvUi.hint(act, "当前背景色：" + (isEmpty(uiBgColor) ? "默认" : uiBgColor));
        bgLabel.setPadding(0, TvUi.dp(6), 0, 0);
        c2.addView(bgLabel);
        TvUi.Flow baf = flow(c2);
        addBtn(baf, "自定义背景色", false, () -> TvUi.prompt(act, "自定义背景色", "#RRGGBB（留空恢复默认）", uiBgColor == null ? "" : uiBgColor, false, val -> {
            String h = val == null ? "" : val.trim();
            if (!h.isEmpty() && !h.matches("^#[0-9a-fA-F]{6}$")) {
                toast("请输入正确的十六进制颜色，例如 #0b0d12，或留空恢复默认");
                return;
            }
            uiBgColor = h.toLowerCase(Locale.ROOT);
            bgLabel.setText("当前背景色：" + (isEmpty(uiBgColor) ? "默认" : uiBgColor));
            toast("已应用自定义背景色，点击「保存外观设置」生效");
        }));

        LinearLayout c3 = card("液态玻璃背景图", "上传背景图后启用液态玻璃主题；图片保存在服务器并下发给手机 / TV / 网页三端。支持从电视文件选择器上传，或直接输入图片链接由电视下载后上传。");
        boolean hasBg = !isEmpty(curUi.bgImage);
        FrameLayout preview = new FrameLayout(act);
        preview.setBackground(TvUi.round(TvUi.BG2, TvUi.BORDER, 12, 1));
        preview.setClipToOutline(true);
        int pwDp = 250, phDp = 141;
        if (hasBg) {
            ImageView iv = new ImageView(act);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            preview.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            Ui.loadImage(iv, "/api/ui/background?v=" + curUi.bgImage);
        } else {
            TextView ph = TvUi.hint(act, "未设置背景图");
            ph.setGravity(Gravity.CENTER);
            preview.addView(ph, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(TvUi.dp(pwDp), TvUi.dp(phDp));
        pLp.topMargin = TvUi.dp(8);
        c3.addView(preview, pLp);
        TvUi.Flow gf = flow(c3);
        addBadge(gf, hasBg ? "● 液态玻璃已启用" : "○ 尚未设置背景图", hasBg ? TvUi.OK : TvUi.MUTED);
        TvUi.Flow bf3 = flow(c3);
        addBtn(bf3, "选择图片并上传", true, () -> {
            if (act instanceof TvMainActivity) ((TvMainActivity) act).pickBackgroundImage();
            else toast("当前环境不支持选择图片");
        });
        addBtn(bf3, "从图片链接设置", false, () -> TvUi.prompt(act, "从图片链接设置背景", "https://example.com/bg.jpg", "", false, val -> {
            String url = val == null ? "" : val.trim();
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                toast("请输入以 http:// 或 https:// 开头的图片链接");
                return;
            }
            downloadAndUploadBg(url);
        }));
        TextView rmBtn = addBtn(bf3, "移除背景图", false, () -> TvUi.confirm(act, "移除背景图", "确定移除服务器上的液态玻璃背景图吗？", "移除", () ->
                call(() -> {
                    core.meta.deleteBackground();
                    core.refreshBoot();
                    return true;
                }, ok -> {
                    toast("已移除背景图，恢复正常皮肤");
                    renderCurrent(true);
                })));
        TvUi.enable(rmBtn, hasBg);
        if (!isEmpty(bgStatusText)) {
            TextView st = TvUi.tv(act, bgStatusText, 13, TvUi.accent(), true);
            st.setPadding(0, TvUi.dp(6), 0, 0);
            c3.addView(st);
        }
        hint(c3, "建议使用 1920×1080 或更高分辨率的 16:9 图片，单张不超过 12 MB。设置后如未立即显示，可退出重进本页刷新预览。");

        LinearLayout c4 = card("保存", "保存主题模式、主题色与背景色到服务器。");
        TvUi.Flow f4 = flow(c4);
        addBtn(f4, "保存外观设置", true, this::saveUiDraft);
    }

    private void saveUiDraft() {
        ensureUiDrafts();
        final String theme = uiTheme, accent = uiAccent, bgColor = uiBgColor;
        final String beforeKey = TvUi.themeKey();
        call(() -> {
            core.meta.saveUi(theme, accent, bgColor == null ? "" : bgColor, null);
            core.refreshBoot();
            return true;
        }, ok -> {
            TvUi.applyTheme();
            if (!beforeKey.equals(TvUi.themeKey())) {
                // 外观变化（深浅 / 主题色 / 背景 / 液态玻璃）：重建整个 TV 界面并停留在当前分类
                toast("外观设置已保存，正在应用新皮肤…");
                if (act instanceof TvMainActivity) ((TvMainActivity) act).recreateForAppearance(tab);
                else act.recreate();
                return;
            }
            toast("外观设置已保存");
            renderCurrent(true);
        });
    }

    private String readBgFileName(Uri uri) {
        String ext = ".jpg";
        String mime = act.getContentResolver().getType(uri);
        if ("image/png".equals(mime)) ext = ".png";
        else if ("image/webp".equals(mime)) ext = ".webp";
        return "bg_upload_" + System.currentTimeMillis() + ext;
    }

    public void onBackgroundImagePicked(Uri uri) {
        if (uri == null) return;
        bgStatusText = "正在读取所选图片…";
        renderCurrent(false);
        core.io(() -> {
            File tmp = new File(act.getCacheDir(), readBgFileName(uri));
            try (InputStream in = act.getContentResolver().openInputStream(uri); OutputStream out = new FileOutputStream(tmp)) {
                if (in == null) throw new IllegalStateException("无法读取所选图片");
                byte[] buf = new byte[32 * 1024];
                long total = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > 12L * 1024 * 1024) throw new IllegalStateException("图片超过 12 MB 限制");
                    out.write(buf, 0, n);
                }
            } catch (Exception e) {
                String msg = e instanceof ApiException ? Ui.errText((ApiException) e) : ApiClient.safeMessage(e);
                core.main(() -> {
                    bgStatusText = "";
                    toast("读取图片失败：" + msg);
                    if (shown && "appearance".equals(tab)) renderCurrent(false);
                });
                return;
            }
            uploadBgFile(tmp);
        });
    }

    private void downloadAndUploadBg(String url) {
        bgStatusText = "正在下载图片…";
        renderCurrent(false);
        core.io(() -> {
            File tmp = new File(act.getCacheDir(), "bg_url_" + System.currentTimeMillis() + ".jpg");
            try {
                Request req = new Request.Builder().url(url).header("User-Agent", Core.USER_AGENT).build();
                try (Response resp = core.api.okHttpClient().newCall(req).execute()) {
                    if (!resp.isSuccessful() || resp.body() == null) throw new IllegalStateException("下载失败 HTTP " + resp.code());
                    long len = resp.body().contentLength();
                    if (len > 12L * 1024 * 1024) throw new IllegalStateException("图片超过 12 MB 限制");
                    try (InputStream in = resp.body().byteStream(); OutputStream out = new FileOutputStream(tmp)) {
                        byte[] buf = new byte[32 * 1024];
                        long total = 0;
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            total += n;
                            if (total > 12L * 1024 * 1024) throw new IllegalStateException("图片超过 12 MB 限制");
                            out.write(buf, 0, n);
                        }
                    }
                }
            } catch (Exception e) {
                String msg = e instanceof ApiException ? Ui.errText((ApiException) e) : ApiClient.safeMessage(e);
                core.main(() -> {
                    bgStatusText = "";
                    toast("下载图片失败：" + msg);
                    if (shown && "appearance".equals(tab)) renderCurrent(false);
                });
                return;
            }
            uploadBgFile(tmp);
        });
    }

    private void uploadBgFile(File file) {
        core.main(() -> {
            bgStatusText = "正在上传背景图…";
            if (shown && "appearance".equals(tab)) renderCurrent(false);
        });
        try {
            Models.UIState ui = core.meta.uploadBackground(file);
            core.refreshBoot();
            core.main(() -> {
                bgStatusText = "";
                toast("背景图已上传，液态玻璃主题已启用");
                if (shown && "appearance".equals(tab)) renderCurrent(true);
            });
        } catch (ApiException e) {
            core.main(() -> {
                bgStatusText = "";
                toast("上传失败：" + Ui.errText(e));
                if (shown && "appearance".equals(tab)) renderCurrent(false);
            });
        } finally {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    // ------------------------------------------------------------------
    // pan115
    // ------------------------------------------------------------------
    private void resetQr() {
        handler.removeCallbacks(qrTick);
        qrGen++;
        qrActive = false;
        qrBusy = false;
        qrExpired = false;
        qrImageUrl = "";
        qrUid = "";
        qrStatusText = "";
        qrStatusKind = 0;
        qrShow = false;
        qrRenderedKey = "";
        qrFrameBox = null;
        qrStatusTv = null;
        qrStartBtn = null;
    }

    private void loadQrChannelsIfNeeded() {
        if (qrChannelsLoaded) return;
        qrChannelsLoaded = true;
        List<Models.QRChannel> def = new ArrayList<>();
        def.add(channel("wechatmini", "微信小程序"));
        def.add(channel("alipaymini", "支付宝小程序"));
        def.add(channel("web", "网页"));
        qrChannels = def;
        core.async(() -> core.meta.qrChannels(), new Core.Cb<Models.QRChannels>() {
            @Override
            public void ok(Models.QRChannels r) {
                if (r != null && r.channels != null && !r.channels.isEmpty()) {
                    qrChannels = r.channels;
                    if (shown && "pan115".equals(tab) && !qrActive) renderCurrent(true);
                }
            }

            @Override
            public void fail(ApiException e) {
            }
        });
    }

    private static Models.QRChannel channel(String key, String label) {
        Models.QRChannel c = new Models.QRChannel();
        c.key = key;
        c.label = label;
        return c;
    }

    private void renderPan115() {
        loadQrChannelsIfNeeded();
        Models.Pan115Info pan = core.boot != null ? core.boot.pan115 : null;
        boolean has = pan != null && pan.hasCookie;
        Models.Account115 acc = pan != null ? pan.account : null;

        if (has) {
            LinearLayout c = card("115 网盘账号", "已保存 115 Cookie。刷新可从 115 获取头像、昵称、容量与到期时间。");
            if (acc != null) {
                LinearLayout top = TvUi.hbox(act);
                if (!isEmpty(acc.face)) {
                    ImageView av = new ImageView(act);
                    av.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    av.setBackground(TvUi.oval(TvUi.PANEL2, TvUi.BORDER, 1));
                    av.setClipToOutline(true);
                    Ui.loadImage(av, acc.face);
                    top.addView(av, new LinearLayout.LayoutParams(TvUi.dp(56), TvUi.dp(56)));
                } else {
                    TextView av = TvUi.tv(act, !isEmpty(acc.userName) ? acc.userName.substring(0, 1) : "1", 22, TvUi.onAccent(), true);
                    av.setGravity(Gravity.CENTER);
                    av.setBackground(TvUi.oval(TvUi.accent(), 0, 0));
                    top.addView(av, new LinearLayout.LayoutParams(TvUi.dp(56), TvUi.dp(56)));
                }
                LinearLayout main = TvUi.vbox(act);
                main.setPadding(TvUi.dp(12), 0, 0, 0);
                LinearLayout nameRow = TvUi.hbox(act);
                nameRow.addView(TvUi.tv(act, isEmpty(acc.userName) ? "115 用户" : acc.userName, 18, TvUi.TEXT, true));
                nameRow.addView(TvUi.gap(act, 8));
                nameRow.addView(TvUi.badge(act, acc.vip > 0 ? "VIP " + acc.vip : "普通用户", acc.vip > 0 ? TvUi.WARN : TvUi.MUTED));
                nameRow.addView(TvUi.gap(act, 8));
                nameRow.addView(TvUi.badge(act, "✓ 已登录", TvUi.OK));
                main.addView(nameRow);
                TextView uid = TvUi.hint(act, "UID：" + (isEmpty(acc.userId) ? "—" : acc.userId));
                uid.setPadding(0, TvUi.dp(4), 0, TvUi.dp(6));
                main.addView(uid);
                long total = acc.spaceTotal, use = acc.spaceUse, remain = acc.spaceRemain > 0 ? acc.spaceRemain : Math.max(0, total - use);
                int pct = total > 0 ? (int) Math.min(100, Math.round(use * 100.0 / total)) : 0;
                ProgressBar cap = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
                cap.setMax(100);
                cap.setProgress(pct);
                cap.setProgressTintList(android.content.res.ColorStateList.valueOf(TvUi.accent()));
                cap.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Ui.alpha(TvUi.MUTED, 0.25f)));
                main.addView(cap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, TvUi.dp(10)));
                TextView capTxt = TvUi.hint(act, "已用 " + Fmt.fmtSize(use) + " · 共 " + (total > 0 ? Fmt.fmtSize(total) : "未知") + " · 剩余 " + Fmt.fmtSize(remain) + "（" + pct + "%）");
                capTxt.setPadding(0, TvUi.dp(4), 0, 0);
                main.addView(capTxt);
                top.addView(main, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                c.addView(top, TvUi.matchWrap());
                TvUi.Flow sf = flow(c);
                addBadge(sf, "总容量 " + (total > 0 ? Fmt.fmtSize(total) : "—"), TvUi.MUTED);
                addBadge(sf, "已使用 " + (total > 0 ? Fmt.fmtSize(use) : "—"), TvUi.MUTED);
                addBadge(sf, "到期时间 " + Fmt.expireText(acc), TvUi.MUTED);
                addBadge(sf, "更新于 " + (isEmpty(acc.updatedAt) ? "—" : Fmt.fmtDate(acc.updatedAt)), TvUi.MUTED);
            } else {
                warn(c, "已配置 115 Cookie，点击「刷新账号信息」可从 115 获取头像、昵称、容量与到期时间。", TvUi.WARN);
            }
            TvUi.Flow af = flow(c);
            addBtn(af, "刷新账号信息", true, this::refresh115);
            addBtn(af, "退出登录", false, () -> TvUi.confirm(act, "退出 115 登录", "确定退出 115 账号并清除服务器上保存的 Cookie 吗？", "退出登录", () ->
                    call(() -> {
                        core.meta.logout115();
                        core.refreshBoot();
                        return true;
                    }, ok -> {
                        qrShow = true;
                        toast("已退出 115 登录");
                        if (shown && "pan115".equals(tab)) renderCurrent(true);
                    })));
            if (acc != null) {
                addBtn(af, "重新扫码 / 切换账号", false, () -> {
                    qrShow = true;
                    renderCurrent(true);
                });
            }
        }

        if (!has || qrShow) {
            LinearLayout c = card("扫码登录 115 网盘", "使用 115 手机 App 或微信 / 支付宝小程序扫码；确认后自动保存 Cookie，无需手动复制。");
            String[] keys;
            String[] labels;
            List<Models.QRChannel> chans = qrChannels;
            if (chans == null || chans.isEmpty()) chans = new ArrayList<>();
            keys = new String[chans.size()];
            labels = new String[chans.size()];
            boolean valid = false;
            for (int i = 0; i < chans.size(); i++) {
                keys[i] = chans.get(i).key;
                labels[i] = chans.get(i).label;
                if (keys[i].equals(qrChannel)) valid = true;
            }
            if (!valid && keys.length > 0) qrChannel = keys[0];
            if (keys.length == 0) {
                keys = new String[]{"wechatmini"};
                labels = new String[]{"微信小程序"};
                qrChannel = "wechatmini";
            }
            c.addView(TvUi.label(act, "扫码渠道"));
            TvUi.Flow cf = flow(c);
            new ChipGroup(cf, keys, labels, qrChannel, v -> qrChannel = v);
            hint(c, "切换渠道后请重新点击「获取登录二维码」。");

            LinearLayout row = TvUi.hbox(act);
            row.setGravity(Gravity.TOP);
            row.setPadding(0, TvUi.dp(10), 0, 0);
            qrFrameBox = new FrameLayout(act);
            qrFrameBox.setBackground(TvUi.round(0xFFFFFFFF, TvUi.BORDER, 14, 1));
            qrRenderedKey = "";
            row.addView(qrFrameBox, new LinearLayout.LayoutParams(TvUi.dp(236), TvUi.dp(236)));
            LinearLayout side = TvUi.vbox(act);
            side.setPadding(TvUi.dp(18), 0, 0, 0);
            qrStatusTv = TvUi.tv(act, "", 15, TvUi.TEXT, true);
            side.addView(qrStatusTv, TvUi.matchWrap());
            TextView steps = TvUi.hint(act, "1. 打开 115 手机 App（或所选渠道的 App）扫一扫\n2. 扫描左侧二维码并在手机上确认登录\n3. 登录成功后自动保存 Cookie，无需手动操作");
            steps.setLineSpacing(0, 1.5f);
            steps.setPadding(0, TvUi.dp(8), 0, TvUi.dp(8));
            side.addView(steps, TvUi.matchWrap());
            qrStartBtn = TvUi.btn(act, "获取登录二维码", true, v -> startQr(qrChannel));
            side.addView(qrStartBtn, TvUi.wrapWrap());
            row.addView(side, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            c.addView(row, TvUi.matchWrap());
            updateQrWidgets();
        }

        LinearLayout cm = card("手动 Cookie", "扫码失败时，可从浏览器开发者工具复制 115 的 Cookie 粘贴到此处保存（留空不会清除现有配置）。");
        EditText ck = TvUi.multiline(act, "粘贴完整 115 Cookie", "");
        cm.addView(ck, TvUi.matchWrap());
        TvUi.Flow mf = flow(cm);
        addBtn(mf, "保存并验证 Cookie", false, () -> {
            String raw = TvUi.raw(ck);
            if (raw.trim().isEmpty()) {
                toast("请先粘贴 115 Cookie");
                return;
            }
            call(() -> {
                core.meta.savePanCookie(raw.trim());
                core.refreshBoot();
                return true;
            }, ok -> {
                toast("115 Cookie 已保存");
                if (shown && "pan115".equals(tab)) renderCurrent(true);
            });
        });
    }

    private void refresh115() {
        refresh115(false);
    }

    private void refresh115(boolean silent) {
        if (!silent) toast("正在从 115 获取账号信息…");
        call(core.meta::account115, r -> {
            if (r != null && r.account != null && core.boot != null && core.boot.pan115 != null) {
                core.boot.pan115.account = r.account;
                core.boot.pan115.hasCookie = true;
            }
            if (r != null && !isEmpty(r.warning)) toast(r.warning);
            else if (!silent) toast("账号信息已更新");
            if (shown && "pan115".equals(tab)) renderCurrent(true);
        });
    }

    private void updateQrWidgets() {
        if (qrStatusTv != null) {
            qrStatusTv.setText(isEmpty(qrStatusText) ? "选择渠道并点击「获取登录二维码」" : qrStatusText);
            qrStatusTv.setTextColor(qrStatusKind == 1 ? TvUi.OK : qrStatusKind == 2 ? TvUi.DANGER : TvUi.MUTED);
        }
        if (qrStartBtn != null) {
            TvUi.enable(qrStartBtn, !qrBusy);
            qrStartBtn.setText(qrBusy ? "获取中…" : (qrActive ? "刷新二维码" : "获取登录二维码"));
        }
        if (qrFrameBox != null) {
            // 只在二维码或占位状态变化时重建 ImageView，避免每次轮询重画造成闪烁。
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
                    lp.setMargins(TvUi.dp(8), TvUi.dp(8), TvUi.dp(8), TvUi.dp(8));
                    qrFrameBox.addView(iv, lp);
                    Ui.loadImage(iv, qrImageUrl);
                } else {
                    TextView ph = TvUi.tv(act, qrExpired ? "二维码已失效\n请重新获取" : qrBusy ? "正在获取二维码…" : "选择渠道后点击\n「获取登录二维码」", 14, 0xFF4A5568, false);
                    ph.setGravity(Gravity.CENTER);
                    qrFrameBox.addView(ph, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                }
            }
        }
    }

    private void startQr(String channel) {
        if (qrBusy) return;
        handler.removeCallbacks(qrTick);
        final int gen = ++qrGen;
        qrChannel = isEmpty(channel) ? "wechatmini" : channel;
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
                if (gen != qrGen) return;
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
                updateQrWidgets();
                handler.post(qrTick);
            }

            @Override
            public void fail(ApiException e) {
                if (gen != qrGen) return;
                qrBusy = false;
                qrStatusText = Ui.errText(e);
                qrStatusKind = 2;
                updateQrWidgets();
            }
        });
    }

    private final Runnable qrTick = new Runnable() {
        @Override
        public void run() {
            if (!qrActive || !shown || !"pan115".equals(tab) || isEmpty(qrUid)) return;
            if (qrTickInFlight) {
                handler.postDelayed(qrTick, 700);
                return;
            }
            qrTickInFlight = true;
            final int gen = qrGen;
            core.async(() -> core.meta.qrStatus(qrUid), new Core.Cb<Models.QRStatus>() {
                @Override
                public void ok(Models.QRStatus s) {
                    qrTickInFlight = false;
                    if (gen != qrGen || !qrActive) return;
                    if (s == null) {
                        handler.postDelayed(qrTick, 900);
                        return;
                    }
                    if (s.status == 2 || s.done) {
                        qrActive = false;
                        if (core.boot != null && core.boot.pan115 != null) {
                            core.boot.pan115.hasCookie = true;
                            if (s.account != null) core.boot.pan115.account = s.account;
                        }
                        qrStatusText = "登录成功，正在保存 Cookie…";
                        qrStatusKind = 1;
                        updateQrWidgets();
                        finishQrLogin(gen);
                    } else if (s.status == 1) {
                        qrStatusText = "已扫码，请在手机上确认登录";
                        qrStatusKind = 1;
                        updateQrWidgets();
                        handler.postDelayed(qrTick, 500);
                    } else if (s.status < 0) {
                        qrActive = false;
                        qrExpired = true;
                        qrImageUrl = "";
                        qrStatusText = !isEmpty(s.msg) ? s.msg : "二维码已失效，请重新获取";
                        qrStatusKind = 2;
                        updateQrWidgets();
                    } else {
                        qrStatusText = "等待手机扫码…";
                        qrStatusKind = 1;
                        updateQrWidgets();
                        handler.postDelayed(qrTick, s.retry ? 1000 : 800);
                    }
                }

                @Override
                public void fail(ApiException e) {
                    qrTickInFlight = false;
                    if (gen != qrGen || !qrActive) return;
                    qrStatusText = Ui.errText(e);
                    qrStatusKind = 2;
                    updateQrWidgets();
                    handler.postDelayed(qrTick, 1500);
                }
            });
        }
    };

    private void finishQrLogin(int gen) {
        core.async(() -> core.refreshBoot(), new Core.Cb<Models.Bootstrap>() {
            @Override
            public void ok(Models.Bootstrap b) {
                if (gen != qrGen) return;
                resetQr();
                toast("115 登录成功，Cookie 已保存");
                if (shown && "pan115".equals(tab)) renderCurrent(true);
                refresh115(true);
            }

            @Override
            public void fail(ApiException e) {
                if (gen != qrGen) return;
                toast("115 登录成功，但刷新配置失败：" + Ui.errText(e));
                qrStatusText = "登录成功，请返回刷新";
                qrStatusKind = 1;
                updateQrWidgets();
            }
        });
    }

    // ------------------------------------------------------------------
    // cue
    // ------------------------------------------------------------------
    // Cue cloud search gateway
    // ------------------------------------------------------------------
    private void renderCue() {
        Models.CueConfig cue = core.boot != null && core.boot.cue != null ? core.boot.cue : new Models.CueConfig();
        LinearLayout c = card("Cue 检索网关", "资源检索对接 Mukicheung/Cue 云端网关：POST /v1/search 列出磁力候选，点击「复制」或「115云下载」时才用 ref 调 POST /v1/resolve 换取真实 magnet:?xt=urn:btih。内置主备镜像自动故障切换，无需账号密码。");
        hint(c, "默认主网关：" + (isEmpty(cue.primary) ? app.metastream.core.CueGateway.PRIMARY : cue.primary)
                + "\n默认备用网关：" + (isEmpty(cue.fallback) ? app.metastream.core.CueGateway.FALLBACK : cue.fallback));
        EditText base = TvUi.inputUri(act, "留空使用内置主备网关", cue.baseUrl == null ? "" : cue.baseUrl);
        EditText token = TvUi.password(act, cue.hasToken ? "已保存，留空则不修改" : "可选 Bearer Token", "");
        field(c, "自定义网关地址（可选，HTTPS）", base);
        field(c, "访问令牌（可选）", token);
        TvUi.Flow f = flow(c);
        addBtn(f, "保存网关配置", true, () -> {
            String b = TvUi.str(base), t = TvUi.raw(token);
            call(() -> {
                core.meta.saveCue(b, t);
                core.refreshBoot();
                return true;
            }, ok -> {
                toast("Cue 网关配置已保存");
                if (shown && "cue".equals(tab)) renderCurrent(true);
            });
        });
        hint(c, "填写自定义 HTTPS 网关时优先使用该地址，不可用时自动回落到内置主备镜像；查找阶段只调用 /v1/search，不预取真实磁力。");
    }

    // ------------------------------------------------------------------
    // tmdb
    // ------------------------------------------------------------------
    private String tmdbLangDraft;
    private String tmdbPingText = "";

    private void renderTmdb() {
        Models.TMDBConfig tm = core.boot != null && core.boot.tmdb != null ? core.boot.tmdb : new Models.TMDBConfig();
        if (tmdbLangDraft == null || isEmpty(tmdbLangDraft)) tmdbLangDraft = isEmpty(tm.language) ? "zh-CN" : tm.language;
        LinearLayout c = card("TMDB 配置", "TMDB 用于发现页、详情页与自动转存规则；需要配置 API Key（v3）或访问令牌（v4 Read Access Token）之一。");
        EditText apiKey = TvUi.input(act, "TMDB API Key（v3）", tm.apiKey == null ? "" : tm.apiKey);
        EditText token = TvUi.input(act, "TMDB 访问令牌（v4 Read Access Token，可选）", tm.accessToken == null ? "" : tm.accessToken);
        EditText proxy = TvUi.inputUri(act, "例如 http://127.0.0.1:7890（留空直连）", tm.proxy == null ? "" : tm.proxy);
        field(c, "API Key（v3）", apiKey);
        field(c, "访问令牌（v4，可选）", token);
        field(c, "代理地址", proxy);
        c.addView(TvUi.label(act, "语言"));
        TvUi.Flow lf = flow(c);
        new ChipGroup(lf, new String[]{"zh-CN", "zh-TW", "en-US", "ja-JP"}, new String[]{"简体中文", "繁體中文", "English", "日本語"}, tmdbLangDraft, v -> tmdbLangDraft = v);
        EditText apiBase = TvUi.inputUri(act, "https://api.themoviedb.org/3", tm.apiBase == null ? "" : tm.apiBase);
        EditText imgBase = TvUi.inputUri(act, "https://image.tmdb.org/t/p", tm.imageBase == null ? "" : tm.imageBase);
        field(c, "API 基础地址（可选）", apiBase);
        field(c, "图片基础地址（可选）", imgBase);
        final TextView pingTv = TvUi.tv(act, tmdbPingText, 13.5f, tmdbPingText.startsWith("Ping 成功") ? TvUi.OK : TvUi.WARN, true);
        pingTv.setPadding(0, TvUi.dp(8), 0, 0);
        if (!isEmpty(tmdbPingText)) c.addView(pingTv, TvUi.matchWrap());
        TvUi.Flow f = flow(c);
        addBtn(f, "保存 TMDB 配置", true, () -> {
            Models.TMDBConfig cfg = new Models.TMDBConfig();
            cfg.apiKey = TvUi.str(apiKey);
            cfg.accessToken = TvUi.str(token);
            cfg.proxy = TvUi.str(proxy);
            cfg.language = tmdbLangDraft == null ? "zh-CN" : tmdbLangDraft;
            cfg.apiBase = TvUi.str(apiBase);
            cfg.imageBase = TvUi.str(imgBase);
            call(() -> {
                core.meta.saveTmdb(cfg);
                core.refreshBoot();
                return true;
            }, ok -> {
                tmdbPingText = "";
                toast("TMDB 配置已保存");
                if (shown && "tmdb".equals(tab)) renderCurrent(true);
            });
        });
        addBtn(f, "测试 Ping", false, () -> {
            pingTv.setText("正在测试 TMDB 连通性…");
            pingTv.setTextColor(TvUi.MUTED);
            call(core.meta::tmdbPing, r -> {
                if (r != null && r.ok) {
                    tmdbPingText = "Ping 成功 · " + r.latencyMs + " ms" + (!isEmpty(r.message) ? " · " + r.message : "");
                    pingTv.setTextColor(TvUi.OK);
                } else {
                    String reason = r == null ? "未知错误" : (!isEmpty(r.error) ? r.error : (!isEmpty(r.message) ? r.message : "未知错误"));
                    tmdbPingText = "Ping 失败：" + reason;
                    pingTv.setTextColor(TvUi.DANGER);
                }
                pingTv.setText(tmdbPingText);
                toast(tmdbPingText);
            });
        });
        hint(c, "保存后建议点击「测试 Ping」确认网络与 Key 有效；填写代理后所有 TMDB 请求会走代理。");
    }

    // ------------------------------------------------------------------
    // play & hwaccel
    // ------------------------------------------------------------------
    private void renderPlay() {
        if (core.isLocalMode()) {
            renderLocalPlay();
            return;
        }
        Models.PlayConfig pl = core.boot != null && core.boot.play != null ? core.boot.play : new Models.PlayConfig();
        final String[] encDraft = {isEmpty(pl.encoder) ? "auto" : pl.encoder};
        final String[] qualDraft = {isEmpty(pl.quality) ? "1080" : pl.quality};
        final boolean[] fallbackDraft = {pl.directFallback};

        LinearLayout c1 = card("播放行为", "非 ISO 文件默认先 302 跳转 115 CDN；302 失败默认不自动回退到服务器中转 / 转码。");
        TvUi.Flow f1 = flow(c1);
        TvUi.flowAdd(f1, TvUi.switchChip(act, "302 失败自动回退服务器转封装 / 转码", fallbackDraft[0], true, v -> fallbackDraft[0] = v), 8, 8);
        hint(c1, "默认关闭：302 直连失败时只提示，可用外部播放器直接播 115 原画，或手动点击转封装兜底。开启后会占用 NAS 上行带宽。");

        LinearLayout c2 = card("转码与硬件加速", "服务器已内置 ffmpeg / ffprobe，无需填写路径；自动优先独显 NVENC，其次核显 QSV / AMF。");
        c2.addView(TvUi.label(act, "硬件编码器"));
        TvUi.Flow ef = flow(c2);
        new ChipGroup(ef, new String[]{"auto", "nvenc", "qsv", "amf", "videotoolbox", "software"},
                new String[]{"自动选择（推荐）", "NVIDIA NVENC", "Intel Quick Sync (QSV)", "AMD AMF", "Apple VideoToolbox", "软件编码 x264"}, encDraft[0], v -> encDraft[0] = v);
        c2.addView(TvUi.label(act, "转码画质上限"));
        TvUi.Flow qf = flow(c2);
        new ChipGroup(qf, new String[]{"original", "1080", "720", "480"}, new String[]{"原画（不缩放）", "1080P", "720P", "480P"}, qualDraft[0], v -> qualDraft[0] = v);
        c2.addView(TvUi.label(act, "硬件加速检测结果"));
        Models.HWCache hw = pl.hwCache != null ? pl.hwCache : (core.boot != null ? core.boot.hw : null);
        renderHwInto(c2, hw);
        TvUi.Flow f2 = flow(c2);
        addBtn(f2, "保存并重新检测", true, () -> savePlay(encDraft[0], qualDraft[0], fallbackDraft[0], true));
        addBtn(f2, "仅重新检测硬件", false, this::refreshHw);

        LinearLayout c3 = card("存储路径与字幕", "STRM 输出目录、ISO 缓存目录与在线字幕搜索 Key（三端共用）。");
        plStrmEt = TvUi.input(act, "./data/strm", isEmpty(pl.strmDir) ? "./data/strm" : pl.strmDir);
        field(c3, "STRM 输出目录", plStrmEt);
        plCacheEt = TvUi.input(act, "./data/cache", isEmpty(pl.cacheDir) ? "./data/cache" : pl.cacheDir);
        field(c3, "ISO 缓存目录", plCacheEt);
        plPublicEt = TvUi.inputUri(act, "例如 http://192.168.1.10:8080（留空则使用当前访问地址）", pl.publicUrl == null ? "" : pl.publicUrl);
        field(c3, "对外访问地址（可选，用于写入 STRM）", plPublicEt);
        plSubKeyEt = TvUi.password(act, isEmpty(pl.subKey) ? "留空则用本地上传 / 字幕链接导入（无需 Key）" : "已保存，留空则不修改", "");
        field(c3, "在线字幕搜索 API Key（OpenSubtitles）", plSubKeyEt);
        hint(c3, "可在 opensubtitles.com 免费注册后于 API Consumers 页面生成；下载过的字幕缓存 6 小时。留空保存不会清除已保存的 Key。");
        TvUi.Flow f3 = flow(c3);
        addBtn(f3, "保存设置", true, () -> savePlay(encDraft[0], qualDraft[0], fallbackDraft[0], false));
    }

    private void renderHwInto(LinearLayout card, Models.HWCache hw) {
        if (hw == null) {
            hint(card, "尚未检测");
            return;
        }
        if (!hw.ffmpegOk) {
            warn(card, "内置 ffmpeg 不可用：" + (isEmpty(hw.message) ? "未知原因" : hw.message), TvUi.WARN);
            hint(card, "已内置 ffmpeg，出现此提示说明解压或执行失败。请检查数据目录的 bin 子目录是否可写，或查看服务端日志。");
            return;
        }
        TvUi.Flow bf = flow(card);
        addBadge(bf, "✓ ffmpeg 可用", TvUi.OK);
        if (!isEmpty(hw.ffmpegVersion)) addBadge(bf, hw.ffmpegVersion, TvUi.MUTED);
        if (!isEmpty(hw.ffmpegPath)) hint(card, "路径：" + hw.ffmpegPath);
        card.addView(TvUi.label(act, "检测到的显卡（核显 / 独显）"));
        List<Models.GPU> gpus = hw.gpus == null ? new ArrayList<>() : hw.gpus;
        boolean isLinux = "linux".equalsIgnoreCase(hw.platform);
        if (gpus.isEmpty()) {
            hint(card, isLinux ? "未检测到 Intel / AMD / NVIDIA 显卡（请检查核显驱动或容器权限）" : "未检测到显卡信息（驱动未上报）");
        } else {
            for (Models.GPU g : gpus) {
                LinearLayout gc = TvUi.panel2(act);
                LinearLayout.LayoutParams glp = TvUi.matchWrap();
                glp.bottomMargin = TvUi.dp(6);
                TvUi.Flow gf = TvUi.flow(act);
                addBadge(gf, isEmpty(g.kind) ? "显卡" : g.kind, "独显".equals(g.kind) ? TvUi.WARN : TvUi.MUTED);
                addBadge(gf, isEmpty(g.vendor) ? "未知厂商" : g.vendor.toUpperCase(Locale.ROOT), TvUi.MUTED);
                gc.addView(gf, TvUi.matchWrap());
                gc.addView(TvUi.tv(act, isEmpty(g.name) ? "未知显卡" : g.name, 14.5f, TvUi.TEXT, true));
                StringBuilder sb = new StringBuilder();
                if (g.vram > 0) sb.append("显存 ").append(Fmt.fmtSize(g.vram));
                if (!isEmpty(g.driver)) sb.append(sb.length() > 0 ? " · " : "").append("驱动 ").append(g.driver);
                if (sb.length() > 0) gc.addView(TvUi.hint(act, sb.toString()));
                card.addView(gc, glp);
            }
        }
        if (!isEmpty(hw.qsvDevice)) hint(card, "QSV 渲染设备：" + hw.qsvDevice);
        card.addView(TvUi.label(act, "硬件编码器实测"));
        String[][] encKeys = {{"nvenc", "NVIDIA NVENC（独显）"}, {"qsv", "Intel Quick Sync（核显 / Arc）"}, {"amf", "AMD AMF（独显 / 核显）"}, {"videotoolbox", "Apple VideoToolbox"}, {"software", "软件编码 libx264"}};
        for (String[] ek : encKeys) {
            boolean yes = hw.encoders != null && Boolean.TRUE.equals(hw.encoders.get(ek[0]));
            boolean rec = ek[0].equals(hw.recommended);
            LinearLayout row = TvUi.hbox(act);
            row.setPadding(0, TvUi.dp(4), 0, TvUi.dp(4));
            TextView st = TvUi.tv(act, yes ? "✓" : "✗", 15, yes ? TvUi.OK : TvUi.DANGER, true);
            st.setMinWidth(TvUi.dp(26));
            row.addView(st);
            row.addView(TvUi.tv(act, ek[1], 14, TvUi.TEXT, false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (rec) row.addView(TvUi.badge(act, "推荐", TvUi.accent()));
            card.addView(row, TvUi.matchWrap());
        }
        if (hw.hwaccels != null && !hw.hwaccels.isEmpty()) {
            StringBuilder sb = new StringBuilder("ffmpeg 硬件加速方式：");
            for (int i = 0; i < hw.hwaccels.size(); i++) {
                if (i > 0) sb.append(" ");
                sb.append(hw.hwaccels.get(i));
            }
            hint(card, sb.toString());
        }
        if (!isEmpty(hw.checkedAt)) hint(card, "检测时间：" + Fmt.fmtDateTime(hw.checkedAt));
    }

    private void savePlay(String encoder, String quality, boolean directFallback, boolean recheck) {
        final Map<String, Object> body = new LinkedHashMap<>();
        body.put("encoder", isEmpty(encoder) ? "auto" : encoder);
        body.put("quality", isEmpty(quality) ? "1080" : quality);
        body.put("strmDir", plStrmEt != null ? TvUi.str(plStrmEt) : "");
        body.put("cacheDir", plCacheEt != null ? TvUi.str(plCacheEt) : "");
        body.put("publicUrl", plPublicEt != null ? TvUi.str(plPublicEt) : "");
        body.put("directFallback", directFallback);
        final String subKey = plSubKeyEt != null ? TvUi.str(plSubKeyEt) : "";
        core.async(() -> {
            core.meta.savePlay(body);
            if (!subKey.isEmpty()) core.meta.saveSubtitleKey(subKey);
            Models.HWCache hw = recheck ? core.meta.hwaccelRefresh() : null;
            core.refreshBoot();
            if (hw != null && core.boot != null) {
                core.boot.hw = hw;
                if (core.boot.play != null) core.boot.play.hwCache = hw;
            }
            return hw;
        }, new Core.Cb<Models.HWCache>() {
            @Override
            public void ok(Models.HWCache hw) {
                if (hw == null) toast("播放设置已保存");
                else if (hw.ffmpegOk) toast("播放设置已保存 · 推荐编码器 " + Fmt.encoderLabel(hw.recommended));
                else toast("播放设置已保存 · " + (isEmpty(hw.message) ? "未检测到可用的 ffmpeg" : hw.message));
                if (shown && "play".equals(tab)) renderCurrent(true);
            }

            @Override
            public void fail(ApiException e) {
                toast("保存失败：" + Ui.errText(e));
            }
        });
    }

    private void refreshHw() {
        toast("正在检测硬件加速…");
        call(core.meta::hwaccelRefresh, hw -> {
            if (hw != null && core.boot != null) {
                core.boot.hw = hw;
                if (core.boot.play != null) core.boot.play.hwCache = hw;
                if (hw.ffmpegOk) toast("检测完成：推荐编码器 " + Fmt.encoderLabel(hw.recommended));
                else toast(isEmpty(hw.message) ? "未检测到可用的 ffmpeg" : hw.message);
            }
            if (shown && "play".equals(tab)) renderCurrent(true);
        });
    }

    // ------------------------------------------------------------------
    // dirs
    // ------------------------------------------------------------------
    private void renderDirs() {
        Models.Bootstrap b = core.boot;
        String mount = b == null || isEmpty(b.mount) ? "MetaStream" : b.mount;
        if (dirMode == null || dirMode.isEmpty()) dirMode = b != null && !isEmpty(b.categoryMode) ? b.categoryMode : "moviepilot";
        String strmDir = b != null && b.play != null && !isEmpty(b.play.strmDir) ? b.play.strmDir : "./data/strm";
        final String[] modeDraft = {dirMode};
        LinearLayout c = card("网盘与 STRM 目录分类", "参考 MoviePilot 默认规则，将转存、云下载和 STRM 放入 电影 / 电视剧 → 二级分类 → 片名 (年份) 目录。");
        EditText mountEt = TvUi.input(act, "MetaStream", mount);
        field(c, "115 挂载目录名", mountEt);
        hint(c, "位于网盘根目录下，例如 /" + mount + "。");
        c.addView(TvUi.label(act, "分类模式"));
        TvUi.Flow mf = flow(c);
        new ChipGroup(mf, new String[]{"moviepilot", "flat"}, new String[]{"MoviePilot 分类（推荐）", "平铺（仅挂载目录）"}, modeDraft[0], v -> {
            modeDraft[0] = v;
            dirMode = v;
        });
        if (!isEmpty(dirResultText)) {
            TextView rt = TvUi.tv(act, dirResultText, 13.5f, TvUi.OK, true);
            rt.setPadding(0, TvUi.dp(8), 0, 0);
            c.addView(rt, TvUi.matchWrap());
        }
        TvUi.Flow f = flow(c);
        addBtn(f, "保存目录设置", true, () -> {
            final String m = TvUi.str(mountEt), mode = modeDraft[0];
            call(() -> {
                core.meta.saveLibraryConfig(m, mode, null);
                core.refreshBoot();
                return true;
            }, ok -> {
                dirMode = mode;
                toast("目录设置已保存");
                if (shown && "dirs".equals(tab)) renderCurrent(true);
            });
        });
        addBtn(f, "整理现有 STRM", false, () -> call(core.meta::organizeStrm, r -> {
            int updated = r == null ? 0 : r.updated;
            String root = r == null || r.root == null ? "" : r.root;
            dirResultText = "已整理 " + updated + " 个 STRM 文件" + (isEmpty(root) ? "" : " · 根目录 " + root);
            toast(dirResultText);
            if (shown && "dirs".equals(tab)) renderCurrent(true);
        }));
        hint(c, "电影：动画电影 / 华语电影 / 外语电影\n剧集：国漫 / 日番 / 纪录片 / 儿童 / 综艺 / 国产剧 / 欧美剧 / 日韩剧 / 未分类\nSTRM 输出目录：" + strmDir + "（剧集写入 Season XX 子目录；在「播放与加速」中修改 STRM 目录）");
    }

    // ------------------------------------------------------------------
    // autoplan
    // ------------------------------------------------------------------
    private static final String[][] RES_OPTS = {{"any", "不限"}, {"2160p", "2160P 优先"}, {"1080p", "1080P 优先"}, {"720p", "720P 优先"}};
    private static final String[][] FMT_OPTS = {{"any", "不限"}, {"mkv", "MKV"}, {"mp4", "MP4"}, {"iso", "ISO"}, {"ts", "TS"}};
    private static final String[][] DISC_OPTS = {{"any", "不限"}, {"原盘", "原盘"}, {"remux", "Remux"}, {"web", "WEB"}};
    private static final String[][] AUDIO_OPTS = {{"any", "不限"}, {"atmos", "Atmos"}, {"truehd", "TrueHD"}, {"dts-hd", "DTS-HD"}, {"dts", "DTS"}, {"dd+", "DD+"}, {"ac3", "AC3"}, {"aac", "AAC"}};
    private static final String[][] KIND_OPTS = {{"any", "不限"}, {"115", "115 网盘"}, {"magnet", "磁力"}, {"ed2k", "电驴"}, {"cloud", "云下载"}};

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }

    private static Models.AutoPriority copyPriority(Models.AutoPriority p) {
        Models.AutoPriority c = new Models.AutoPriority();
        if (p == null) return c;
        c.enabled = p.enabled;
        c.resolution = isEmpty(p.resolution) ? "any" : p.resolution;
        c.minResolution = isEmpty(p.minResolution) ? "any" : p.minResolution;
        c.format = isEmpty(p.format) ? "any" : p.format;
        c.disc = isEmpty(p.disc) ? "any" : p.disc;
        c.audio = isEmpty(p.audio) ? "any" : p.audio;
        c.kind = isEmpty(p.kind) ? "any" : p.kind;
        c.prefer115 = p.prefer115;
        return c;
    }

    private void loadAutoPlan() {
        if (apLoading) return;
        apLoading = true;
        fetchAutoPlan();
    }

    private void fetchAutoPlan() {
        core.async(() -> core.meta.autoPlan(), new Core.Cb<Models.AutoPlanGet>() {
            @Override
            public void ok(Models.AutoPlanGet g) {
                apLoading = false;
                apError = "";
                apGet = g;
                if (g != null) {
                    apProgress = g.status;
                    prioDraft = copyPriority(g.config != null ? g.config.priority : null);
                    if (g.config != null) {
                        apOnlyMissingDraft = g.config.onlyMissing;
                        apDryRunDraft = g.config.dryRun;
                    }
                }
                if (shown && "autoplan".equals(tab)) renderCurrent(true);
            }

            @Override
            public void fail(ApiException e) {
                apLoading = false;
                apError = Ui.errText(e);
                if (shown && "autoplan".equals(tab)) renderCurrent(true);
            }
        });
    }

    private void saveAutoPlan(Map<String, Object> body, String okMsg) {
        call(() -> core.meta.saveAutoPlan(body), o -> {
            toast(okMsg);
            loadAutoPlan();
        });
    }

    private void startApPoll() {
        stopApPoll();
        if (!shown || !"autoplan".equals(tab) || !core.isAdmin() || apGet == null) return;
        apPoll = new Runnable() {
            @Override
            public void run() {
                if (!shown || !"autoplan".equals(tab)) return;
                core.async(() -> core.meta.autoPlanProgress(), new Core.Cb<Models.AutoPlanStatus>() {
                    @Override
                    public void ok(Models.AutoPlanStatus st) {
                        if (!shown || !"autoplan".equals(tab)) return;
                        if (st != null) {
                            apProgress = st;
                            if (apGet != null) apGet.status = st;
                            applyApProgress(st, apGet != null ? apGet.seenCount : 0);
                        }
                        handler.postDelayed(apPoll, st != null && st.running ? 1500 : 6000);
                    }

                    @Override
                    public void fail(ApiException e) {
                        if (shown && "autoplan".equals(tab)) handler.postDelayed(apPoll, 12000);
                    }
                });
            }
        };
        handler.postDelayed(apPoll, 1500);
    }

    private void stopApPoll() {
        if (apPoll != null) handler.removeCallbacks(apPoll);
        apPoll = null;
    }

    private void applyApProgress(Models.AutoPlanStatus st, int seenCount) {
        if (apStatusTv == null || apDetailTv == null || apBar == null) return;
        if (st == null) st = new Models.AutoPlanStatus();
        StringBuilder head = new StringBuilder(st.running ? "● 运行中" : "○ 空闲");
        if (!isEmpty(st.stage)) head.append(" · ").append(st.stage);
        if (!isEmpty(st.current)) head.append(" · ").append(st.current);
        if (st.total > 0) head.append(" · ").append(st.processed).append("/").append(st.total);
        apStatusTv.setText(head.toString());
        apStatusTv.setTextColor(st.running ? TvUi.accent() : TvUi.TEXT);
        if (st.total > 0) {
            apBar.setVisibility(View.VISIBLE);
            apBar.setProgress((int) Math.max(0, Math.min(100, Math.round(st.processed * 100.0 / st.total))));
        } else {
            apBar.setVisibility(View.GONE);
        }
        StringBuilder sb = new StringBuilder();
        sb.append("已扫描 ").append(st.scanned).append(" · 已转存 ").append(st.transferred).append(" · 跳过 ").append(st.skipped)
                .append(" · 失败 ").append(st.failed).append(" · 缓存跳过 ").append(st.cachedSkip).append(" · 队列 ").append(st.queueLen)
                .append(" · 跳过缓存 ").append(seenCount).append(" 条");
        sb.append("\n上次运行：").append(isEmpty(st.lastRunAt) ? "—" : Fmt.fmtDateTime(st.lastRunAt))
                .append("    下次计划：").append(isEmpty(st.nextRunAt) ? "—" : Fmt.fmtDateTime(st.nextRunAt));
        if (!isEmpty(st.lastResult)) sb.append("\n上次结果：").append(st.lastResult);
        apDetailTv.setText(sb.toString());
    }

    private List<Models.Option> sourceCats(String source, String type) {
        List<Models.Option> out = new ArrayList<>();
        Models.MetaData m = core.metaData;
        if (m == null) return out;
        if ("douban".equals(source)) {
            List<Models.DoubanCategory> l = m.douban == null ? null : m.douban.get(type);
            if (l != null) for (Models.DoubanCategory c : l) out.add(new Models.Option(c.key, c.label));
        } else {
            List<Models.Option> l = m.tmdb == null ? null : m.tmdb.get(type);
            if (l != null) out.addAll(l);
        }
        return out;
    }

    private String defaultCategory(String source, String type) {
        List<Models.Option> cats = sourceCats(source, type);
        if (cats.isEmpty()) return "all";
        for (Models.Option o : cats) if ("all".equals(o.key)) return "all";
        return cats.get(0).key;
    }

    private void pickOption(String title, String[][] table, String current, Consumer<String> onPick) {
        String[] labels = new String[table.length];
        int sel = 0;
        for (int i = 0; i < table.length; i++) {
            labels[i] = table[i][1];
            if (table[i][0].equals(current)) sel = i;
        }
        TvUi.choose(act, title, labels, sel, idx -> onPick.accept(table[idx][0]));
    }

    private void pickFromList(String title, List<Models.Option> opts, String current, Consumer<String> onPick) {
        if (opts.isEmpty()) {
            toast("暂无可选项");
            return;
        }
        String[] labels = optLabels(opts);
        TvUi.choose(act, title, labels, indexOfKey(opts, current), idx -> onPick.accept(opts.get(idx).key));
    }

    private String ruleDesc(Models.AutoPlanRule r) {
        List<String> parts = new ArrayList<>();
        parts.add("douban".equals(r.source) ? "豆瓣" : "TMDB");
        parts.add("tv".equals(r.mediaType) ? "电视剧" : "电影");
        List<Models.Option> cats = sourceCats(r.source, r.mediaType);
        String catLbl = cats.isEmpty() ? (isEmpty(r.category) || "all".equals(r.category) ? "全部" : r.category) : labelOfKey(cats, isEmpty(r.category) ? "all" : r.category, "全部");
        parts.add("分类 " + catLbl);
        if (!isEmpty(r.year)) parts.add("年份 " + r.year);
        Models.MetaData m = core.metaData;
        if (!isEmpty(r.genre)) {
            List<Models.Option> gs = m != null && m.genres != null && m.genres.get(r.mediaType) != null ? m.genres.get(r.mediaType) : new ArrayList<>();
            parts.add("类型 " + labelOfKey(gs, r.genre, r.genre));
        }
        if (!isEmpty(r.region)) {
            parts.add("地区 " + labelOfKey(m != null && m.regions != null ? m.regions : new ArrayList<>(), r.region, r.region));
        }
        if (!isEmpty(r.rating)) parts.add("评分 " + r.rating + " 分以上");
        if (!isEmpty(r.sort)) parts.add("排序 " + r.sort);
        if (!isEmpty(r.kind) && !"any".equals(r.kind)) parts.add("仅 " + labelOfTable(KIND_OPTS, r.kind));
        parts.add("Cue 网关查询不限");
        if (!r.enabled) parts.add("已停用");
        return Fmt.joinNonEmpty(" · ", parts);
    }

    private void resetRuleForm() {
        rfName = "";
        rfSource = "tmdb";
        rfType = "movie";
        rfCategory = defaultCategory("tmdb", "movie");
        rfYear = rfGenre = rfRegion = rfRating = rfSort = "";
        rfKind = "any";
    }

    private void startAddRule() {
        resetRuleForm();
        apShowForm = true;
        apEditIndex = -1;
        renderCurrent(true);
    }

    private void editRule(int idx) {
        if (apGet == null || apGet.config == null || apGet.config.rules == null || idx < 0 || idx >= apGet.config.rules.size()) return;
        Models.AutoPlanRule r = apGet.config.rules.get(idx);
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
        apShowForm = true;
        apEditIndex = idx;
        renderCurrent(true);
    }

    private void toggleRule(int idx, boolean enabled) {
        if (apGet == null || apGet.config == null || apGet.config.rules == null || idx < 0 || idx >= apGet.config.rules.size()) return;
        List<Models.AutoPlanRule> next = new ArrayList<>(apGet.config.rules);
        Models.AutoPlanRule target = next.get(idx);
        target.enabled = enabled;
        saveAutoPlan(mapOf("rules", next), enabled ? "规则已启用" : "规则已停用");
    }

    private void deleteRule(int idx) {
        if (apGet == null || apGet.config == null || apGet.config.rules == null || idx < 0 || idx >= apGet.config.rules.size()) return;
        List<Models.AutoPlanRule> next = new ArrayList<>();
        for (int i = 0; i < apGet.config.rules.size(); i++) if (i != idx) next.add(apGet.config.rules.get(i));
        saveAutoPlan(mapOf("rules", next), "规则已删除");
    }

    private void renderAutoplan() {
        if (apGet == null && apError.isEmpty() && !apLoading) {
            apLoading = true;
            fetchAutoPlan();
        }
        if (apGet == null) {
            LinearLayout c = card("自动转存", "按规则扫描 TMDB / 豆瓣，自动查找 115 / 磁力资源并转存到 115 网盘、生成 STRM。");
            if (!apError.isEmpty()) {
                warn(c, "加载失败：" + apError, TvUi.DANGER);
                TvUi.Flow f = flow(c);
                addBtn(f, "重试", true, () -> {
                    apError = "";
                    loadAutoPlan();
                });
            } else {
                LinearLayout l = TvUi.hbox(act);
                l.setPadding(0, TvUi.dp(10), 0, TvUi.dp(10));
                l.addView(new ProgressBar(act));
                TextView t = TvUi.hint(act, "正在加载自动转存配置…");
                t.setPadding(TvUi.dp(10), 0, 0, 0);
                l.addView(t);
                c.addView(l, TvUi.matchWrap());
            }
            return;
        }
        final Models.AutoPlanConfig cfg = apGet.config != null ? apGet.config : new Models.AutoPlanConfig();
        if (prioDraft == null) prioDraft = copyPriority(cfg.priority);

        // progress + controls
        LinearLayout cp = card("自动转存", "按规则扫描 TMDB / 豆瓣，自动查找 115 / 磁力资源并转存到 115 网盘、生成 STRM。");
        apStatusTv = TvUi.tv(act, "", 16.5f, TvUi.TEXT, true);
        cp.addView(apStatusTv, TvUi.matchWrap());
        apBar = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        apBar.setMax(100);
        apBar.setProgressTintList(android.content.res.ColorStateList.valueOf(TvUi.accent()));
        apBar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Ui.alpha(TvUi.MUTED, 0.25f)));
        LinearLayout.LayoutParams blp = TvUi.matchWrap();
        blp.topMargin = TvUi.dp(8);
        blp.bottomMargin = TvUi.dp(4);
        cp.addView(apBar, blp);
        apDetailTv = TvUi.hint(act, "");
        apDetailTv.setLineSpacing(0, 1.45f);
        cp.addView(apDetailTv, TvUi.matchWrap());
        applyApProgress(apProgress != null ? apProgress : apGet.status, apGet.seenCount);
        TvUi.Flow pf = flow(cp);
        TvUi.flowAdd(pf, TvUi.switchChip(act, "启用自动计划转存", cfg.enabled, true, v -> saveAutoPlan(mapOf("enabled", v), v ? "已启用自动计划转存" : "已停用自动计划转存")), 8, 8);
        addBtn(pf, "立即执行", true, () -> call(core.meta::runAutoPlan, o -> {
            toast("已触发自动转存");
            loadAutoPlan();
        }));
        addBtn(pf, "停止", false, () -> call(core.meta::stopAutoPlan, o -> {
            toast("已请求停止自动转存");
            loadAutoPlan();
        }));
        addBtn(pf, "清空跳过缓存", false, () -> call(core.meta::clearAutoPlanSeen, o -> {
            toast("已清空跳过缓存，下一轮重新扫描");
            loadAutoPlan();
        }));
        addBtn(pf, "刷新", false, this::loadAutoPlan);

        // rhythm
        LinearLayout cr = card("扫描节奏", "控制后台扫描频率与每轮处理上限；修改后点击保存。");
        final EditText intervalEt = TvUi.input(act, "60", String.valueOf(cfg.intervalSec), InputType.TYPE_CLASS_NUMBER);
        final EditText scanEt = TvUi.input(act, "600", String.valueOf(cfg.scanIntervalSec), InputType.TYPE_CLASS_NUMBER);
        final EditText maxEt = TvUi.input(act, "3", String.valueOf(cfg.maxPerRun), InputType.TYPE_CLASS_NUMBER);
        field(cr, "转存间隔秒数（1–3600）", intervalEt);
        field(cr, "扫描间隔秒数（30–86400）", scanEt);
        field(cr, "每轮最多转存部数（凑够即开转）", maxEt);
        TvUi.Flow rf = flow(cr);
        TvUi.flowAdd(rf, TvUi.switchChip(act, "仅转存缺失资源（onlyMissing）", apOnlyMissingDraft, true, v -> apOnlyMissingDraft = v), 8, 8);
        TvUi.flowAdd(rf, TvUi.switchChip(act, "试运行（dryRun，不实际转存）", apDryRunDraft, true, v -> apDryRunDraft = v), 8, 8);
        TvUi.Flow rf2 = flow(cr);
        addBtn(rf2, "保存节奏设置", true, () -> {
            int interval, scan, max;
            try {
                interval = parseIntStrict(TvUi.str(intervalEt));
                scan = parseIntStrict(TvUi.str(scanEt));
                max = parseIntStrict(TvUi.str(maxEt));
            } catch (NumberFormatException ex) {
                toast("请输入正确的数字");
                return;
            }
            if (interval < 1 || interval > 3600) {
                toast("转存间隔需为 1–3600 秒");
                return;
            }
            if (scan < 30 || scan > 86400) {
                toast("扫描间隔需为 30–86400 秒");
                return;
            }
            if (max < 1) {
                toast("每轮最多转存部数至少为 1");
                return;
            }
            saveAutoPlan(mapOf("intervalSec", interval, "scanIntervalSec", scan, "maxPerRun", max, "onlyMissing", apOnlyMissingDraft, "dryRun", apDryRunDraft), "节奏设置已保存");
        });

        // priority
        LinearLayout cpr = card("资源优先策略", "自动转存选择资源时优先匹配高分辨率、原盘 / Remux 与高规格音轨。");
        final TextView[] resBtn = new TextView[1];
        resBtn[0] = choiceRow(cpr, "分辨率优先", labelOfTable(RES_OPTS, prioDraft.resolution), () ->
                pickOption("分辨率优先", RES_OPTS, prioDraft.resolution, v -> {
                    prioDraft.resolution = v;
                    resBtn[0].setText(labelOfTable(RES_OPTS, v));
                }));
        final TextView[] fmtBtn = new TextView[1];
        fmtBtn[0] = choiceRow(cpr, "格式优先", labelOfTable(FMT_OPTS, prioDraft.format), () ->
                pickOption("格式优先", FMT_OPTS, prioDraft.format, v -> {
                    prioDraft.format = v;
                    fmtBtn[0].setText(labelOfTable(FMT_OPTS, v));
                }));
        final TextView[] discBtn = new TextView[1];
        discBtn[0] = choiceRow(cpr, "版本优先", labelOfTable(DISC_OPTS, prioDraft.disc), () ->
                pickOption("版本优先", DISC_OPTS, prioDraft.disc, v -> {
                    prioDraft.disc = v;
                    discBtn[0].setText(labelOfTable(DISC_OPTS, v));
                }));
        final TextView[] audioBtn = new TextView[1];
        audioBtn[0] = choiceRow(cpr, "音频优先", labelOfTable(AUDIO_OPTS, prioDraft.audio), () ->
                pickOption("音频优先", AUDIO_OPTS, prioDraft.audio, v -> {
                    prioDraft.audio = v;
                    audioBtn[0].setText(labelOfTable(AUDIO_OPTS, v));
                }));
        final TextView[] kindBtn = new TextView[1];
        kindBtn[0] = choiceRow(cpr, "资源类型", labelOfTable(KIND_OPTS, prioDraft.kind), () ->
                pickOption("资源类型", KIND_OPTS, prioDraft.kind, v -> {
                    prioDraft.kind = v;
                    kindBtn[0].setText(labelOfTable(KIND_OPTS, v));
                }));
        TvUi.Flow prf = flow(cpr);
        TvUi.flowAdd(prf, TvUi.switchChip(act, "启用优先策略", prioDraft.enabled, true, v -> prioDraft.enabled = v), 8, 8);
        TvUi.flowAdd(prf, TvUi.switchChip(act, "优先 115 网盘资源", prioDraft.prefer115, true, v -> prioDraft.prefer115 = v), 8, 8);
        addBtn(prf, "保存优先设置", true, () -> saveAutoPlan(mapOf("priority", prioDraft), "优先设置已保存"));

        // rules
        LinearLayout cru = card("转存规则", "每条规则定义来源、类型、分类与筛选条件；相同筛选的新规则会自动替换旧规则。");
        TvUi.Flow uf = flow(cru);
        addBtn(uf, apShowForm ? "收起规则表单" : "添加规则", true, () -> {
            if (apShowForm) {
                apShowForm = false;
                apEditIndex = -1;
                renderCurrent(true);
            } else startAddRule();
        });
        if (apShowForm) buildRuleForm(cru);
        final List<Models.AutoPlanRule> rules = cfg.rules == null ? new ArrayList<>() : cfg.rules;
        if (rules.isEmpty()) hint(cru, "还没有规则，点击「添加规则」创建第一条自动转存规则；也可以在「发现」页按当前筛选一键加入自动转存。");
        for (int i = 0; i < rules.size(); i++) {
            final int ri = i;
            final Models.AutoPlanRule r = rules.get(i);
            LinearLayout rc = TvUi.panel2(act);
            LinearLayout.LayoutParams rlp = TvUi.matchWrap();
            rlp.topMargin = TvUi.dp(8);
            cru.addView(rc, rlp);
            rc.addView(TvUi.tv(act, isEmpty(r.name) ? "未命名规则" : r.name, 15.5f, TvUi.TEXT, true), TvUi.matchWrap());
            TextView desc = TvUi.hint(act, ruleDesc(r));
            desc.setPadding(0, TvUi.dp(4), 0, TvUi.dp(4));
            rc.addView(desc, TvUi.matchWrap());
            TvUi.Flow rff = flow(rc);
            TvUi.flowAdd(rff, TvUi.switchChip(act, "启用", r.enabled, true, v -> toggleRule(ri, v)), 8, 8);
            addBtn(rff, "编辑", false, () -> editRule(ri));
            addBtn(rff, "删除", false, () -> TvUi.confirm(act, "删除规则", "确定删除规则「" + (isEmpty(r.name) ? "未命名规则" : r.name) + "」吗？", "删除", () -> deleteRule(ri)));
        }

        // history
        Models.AutoPlanStatus hs = apProgress != null && apProgress.history != null && !apProgress.history.isEmpty() ? apProgress : apGet.status;
        List<Models.AutoPlanHistoryItem> hist = hs != null && hs.history != null ? hs.history : new ArrayList<>();
        LinearLayout ch = card("执行记录", "最近自动转存动作（最多显示 25 条）。");
        if (hist.isEmpty()) hint(ch, "暂无执行记录。");
        int hn = Math.min(25, hist.size());
        for (int i = 0; i < hn; i++) {
            Models.AutoPlanHistoryItem h = hist.get(i);
            LinearLayout hr = TvUi.panel2(act);
            LinearLayout.LayoutParams hlp = TvUi.matchWrap();
            hlp.bottomMargin = TvUi.dp(6);
            ch.addView(hr, hlp);
            LinearLayout hh = TvUi.hbox(act);
            String action = isEmpty(h.action) ? "动作" : h.action;
            int ac = action.contains("失败") || action.toLowerCase(Locale.ROOT).contains("fail") || action.toLowerCase(Locale.ROOT).contains("error") ? TvUi.DANGER
                    : action.contains("跳过") || action.toLowerCase(Locale.ROOT).contains("skip") ? TvUi.MUTED : TvUi.OK;
            hh.addView(TvUi.badge(act, action, ac));
            hh.addView(TvUi.gap(act, 8));
            hh.addView(TvUi.tv(act, isEmpty(h.title) ? "—" : h.title, 14.5f, TvUi.TEXT, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            hr.addView(hh, TvUi.matchWrap());
            List<String> ps = new ArrayList<>();
            if (!isEmpty(h.ruleName)) ps.add("规则 " + h.ruleName);
            if (!isEmpty(h.kind)) ps.add("类型 " + h.kind);
            if (!isEmpty(h.priority)) ps.add("优先 " + h.priority);
            if (!isEmpty(h.at)) ps.add(Fmt.fmtDateTime(h.at));
            TextView meta = TvUi.hint(act, Fmt.joinNonEmpty(" · ", ps));
            meta.setPadding(0, TvUi.dp(4), 0, 0);
            if (meta.getText().length() > 0) hr.addView(meta, TvUi.matchWrap());
            if (!isEmpty(h.reason)) {
                TextView reason = TvUi.hint(act, h.reason);
                reason.setPadding(0, TvUi.dp(2), 0, 0);
                hr.addView(reason, TvUi.matchWrap());
            }
        }
    }

    private static int parseIntStrict(String s) {
        if (s == null || s.trim().isEmpty()) throw new NumberFormatException("empty");
        return Integer.parseInt(s.trim());
    }

    private static int parseIntDef(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (RuntimeException e) {
            return def;
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private String autoRuleName() {
        StringBuilder name = new StringBuilder();
        name.append("douban".equals(rfSource) ? "豆瓣" : "TMDB").append(" / ").append("tv".equals(rfType) ? "剧集" : "电影");
        List<Models.Option> cats = sourceCats(rfSource, rfType);
        name.append(" / ").append(cats.isEmpty() ? "全部" : labelOfKey(cats, rfCategory, "全部"));
        if (!isEmpty(rfYear)) name.append(" / ").append(rfYear);
        if (!isEmpty(rfRating)) name.append(" / ").append(rfRating).append("分以上");
        return name.toString();
    }

    private void buildRuleForm(LinearLayout card) {
        final LinearLayout form = TvUi.vbox(act);
        form.setBackground(TvUi.round(TvUi.BG2, TvUi.accent(), 12, 1.5f));
        form.setPadding(TvUi.dp(12), TvUi.dp(10), TvUi.dp(12), TvUi.dp(12));
        LinearLayout.LayoutParams flp = TvUi.matchWrap();
        flp.topMargin = TvUi.dp(8);
        card.addView(form, flp);
        form.addView(TvUi.tv(act, apEditIndex >= 0 ? "编辑规则" : "新建规则", 15.5f, TvUi.accent(), true), TvUi.matchWrap());
        final EditText nameEt = TvUi.input(act, "规则名称（留空将自动命名）", rfName);
        onText(nameEt, v -> rfName = v);
        field(form, "规则名称", nameEt);
        form.addView(TvUi.label(act, "来源"));
        TvUi.Flow sf = TvUi.flow(act);
        form.addView(sf, TvUi.matchWrap());
        new ChipGroup(sf, new String[]{"tmdb", "douban"}, new String[]{"TMDB", "豆瓣"}, rfSource, v -> {
            if (v.equals(rfSource)) return;
            rfSource = v;
            rfCategory = defaultCategory(v, rfType);
            rfYear = rfGenre = rfRegion = rfRating = rfSort = "";
            renderCurrent(true);
        });
        form.addView(TvUi.label(act, "类型"));
        TvUi.Flow tf = TvUi.flow(act);
        form.addView(tf, TvUi.matchWrap());
        new ChipGroup(tf, new String[]{"movie", "tv"}, new String[]{"电影", "电视剧"}, rfType, v -> {
            if (v.equals(rfType)) return;
            rfType = v;
            rfCategory = defaultCategory(rfSource, v);
            rfYear = rfGenre = rfRegion = rfRating = rfSort = "";
            renderCurrent(true);
        });
        List<Models.Option> cats = sourceCats(rfSource, rfType);
        if (cats.isEmpty()) {
            cats = new ArrayList<>();
            cats.add(new Models.Option("all", "全部"));
        } else {
            boolean hasCurrent = false;
            for (Models.Option o : cats) if (o.key.equals(rfCategory)) hasCurrent = true;
            if (!hasCurrent) rfCategory = cats.get(0).key;
        }
        final List<Models.Option> finalCats = cats;
        choiceRow(form, "分类", labelOfKey(finalCats, rfCategory, "全部"), () ->
                pickFromList("选择分类", finalCats, rfCategory, v -> {
                    rfCategory = v;
                    renderCurrent(true);
                }));
        Models.MetaData md = core.metaData;
        final List<Models.Option> years = withEmpty(md != null ? md.years : null, "不限");
        final List<Models.Option> genres = withEmpty(md != null && md.genres != null ? md.genres.get(rfType) : null, "不限类型");
        final List<Models.Option> regions = withEmpty(md != null ? md.regions : null, "不限地区");
        final List<Models.Option> ratings = withEmpty(md != null ? md.ratings : null, "不限评分");
        List<Models.Option> sortSrc = new ArrayList<>();
        if (!"douban".equals(rfSource) && md != null && md.sorts != null && md.sorts.get(rfType) != null) sortSrc.addAll(md.sorts.get(rfType));
        final List<Models.Option> sorts = withEmpty(sortSrc, "默认排序");
        final TextView[] yearBtn = new TextView[1];
        yearBtn[0] = choiceRow(form, "年份", labelOfKey(years, rfYear, "不限"), () ->
                pickFromList("年份", years, rfYear, v -> {
                    rfYear = v;
                    yearBtn[0].setText(labelOfKey(years, v, "不限"));
                }));
        final TextView[] genreBtn = new TextView[1];
        genreBtn[0] = choiceRow(form, "类型筛选", labelOfKey(genres, rfGenre, "不限类型"), () ->
                pickFromList("类型筛选", genres, rfGenre, v -> {
                    rfGenre = v;
                    genreBtn[0].setText(labelOfKey(genres, v, "不限类型"));
                }));
        final TextView[] regionBtn = new TextView[1];
        regionBtn[0] = choiceRow(form, "地区", labelOfKey(regions, rfRegion, "不限地区"), () ->
                pickFromList("地区", regions, rfRegion, v -> {
                    rfRegion = v;
                    regionBtn[0].setText(labelOfKey(regions, v, "不限地区"));
                }));
        final TextView[] ratingBtn = new TextView[1];
        ratingBtn[0] = choiceRow(form, "评分", labelOfKey(ratings, rfRating, "不限评分"), () ->
                pickFromList("评分", ratings, rfRating, v -> {
                    rfRating = v;
                    ratingBtn[0].setText(labelOfKey(ratings, v, "不限评分"));
                }));
        final TextView[] sortBtn = new TextView[1];
        sortBtn[0] = choiceRow(form, "排序", labelOfKey(sorts, rfSort, "默认排序"), () ->
                pickFromList("排序", sorts, rfSort, v -> {
                    rfSort = v;
                    sortBtn[0].setText(labelOfKey(sorts, v, "默认排序"));
                }));
        final TextView[] kindBtn = new TextView[1];
        kindBtn[0] = choiceRow(form, "资源类型", labelOfTable(KIND_OPTS, rfKind), () ->
                pickOption("资源类型", KIND_OPTS, rfKind, v -> {
                    rfKind = v;
                    kindBtn[0].setText(labelOfTable(KIND_OPTS, v));
                }));
        hint(form, "Cue 网关查询不设单规则条数上限：发现列表凑够「每轮最多转存部数」就立即开转。");
        TvUi.Flow rf = flow(form);
        addBtn(rf, apEditIndex >= 0 ? "保存修改" : "保存规则", true, this::saveRuleFromForm);
        addBtn(rf, "取消", false, () -> {
            apShowForm = false;
            apEditIndex = -1;
            renderCurrent(true);
        });
        hint(form, "筛选留空 / 不限表示不过滤；资源类型可限定只选 115 网盘、磁力、电驴或云下载资源。");
    }

    private void saveRuleFromForm() {
        String name = rfName == null ? "" : rfName.trim();
        if (name.isEmpty()) name = autoRuleName();
        final Models.AutoPlanRule rule = new Models.AutoPlanRule();
        rule.id = "";
        rule.enabled = true;
        rule.source = rfSource;
        rule.mediaType = rfType;
        rule.category = isEmpty(rfCategory) ? "all" : rfCategory;
        rule.year = rfYear == null ? "" : rfYear;
        rule.genre = rfGenre == null ? "" : rfGenre;
        rule.region = rfRegion == null ? "" : rfRegion;
        rule.rating = rfRating == null ? "" : rfRating;
        rule.sort = rfSort == null ? "" : rfSort;
        rule.kind = isEmpty(rfKind) ? "any" : rfKind;
        rule.maxItems = 0;
        rule.name = name;
        if (apEditIndex >= 0 && apGet != null && apGet.config != null && apGet.config.rules != null && apEditIndex < apGet.config.rules.size()) {
            final int ei = apEditIndex;
            Models.AutoPlanRule old = apGet.config.rules.get(ei);
            rule.id = old.id;
            rule.enabled = old.enabled;
            List<Models.AutoPlanRule> next = new ArrayList<>();
            for (int i = 0; i < apGet.config.rules.size(); i++) next.add(i == ei ? rule : apGet.config.rules.get(i));
            call(() -> core.meta.saveAutoPlan(mapOf("rules", next)), o -> {
                toast("规则已更新");
                apShowForm = false;
                apEditIndex = -1;
                loadAutoPlan();
            });
        } else {
            call(() -> core.meta.addAutoPlanRule(rule), o -> {
                boolean replaced = o != null && o.has("replaced") && o.get("replaced").getAsBoolean();
                toast(replaced ? "筛选规则已更新（相同筛选自动替换）" : "规则已添加：" + rule.name);
                apShowForm = false;
                apEditIndex = -1;
                loadAutoPlan();
            });
        }
    }

    // ------------------------------------------------------------------
    // accounts
    // ------------------------------------------------------------------
    private void loadAccounts() {
        if (accLoading) return;
        accLoading = true;
        accError = "";
        fetchAccounts();
    }

    private void fetchAccounts() {
        core.async(() -> core.meta.accounts(), new Core.Cb<Models.AccountList>() {
            @Override
            public void ok(Models.AccountList a) {
                accLoading = false;
                accError = "";
                accounts = a;
                if (shown && "accounts".equals(tab)) renderCurrent(true);
            }

            @Override
            public void fail(ApiException e) {
                accLoading = false;
                accError = Ui.errText(e);
                if (shown && "accounts".equals(tab)) renderCurrent(true);
            }
        });
    }

    private void patchAccount(String id, Map<String, Object> patch, String okMsg) {
        call(() -> core.meta.patchAccount(id, patch), o -> {
            toast(okMsg);
            loadAccounts();
        });
    }

    private void renderAccounts() {
        if (accounts == null && accError.isEmpty() && !accLoading) {
            accLoading = true;
            fetchAccounts();
        }
        LinearLayout c = card("新建账号", "无需邮箱 / 手机号；用户名 + 密码 + 权限即可。成员默认允许添加资源，302 直连 / NAS 转发按需开启；管理员全部权限、永不过期。");
        final EditText userEt = TvUi.input(act, "用户名", newUserDraft);
        onText(userEt, v -> newUserDraft = v);
        field(c, "用户名", userEt);
        final EditText pwEt = TvUi.password(act, "密码（4–64 位）", newPwDraft);
        onText(pwEt, v -> newPwDraft = v);
        field(c, "密码", pwEt);
        c.addView(TvUi.label(act, "角色"));
        TvUi.Flow rf = flow(c);
        new ChipGroup(rf, new String[]{"member", "guest", "admin"}, new String[]{"成员（按下方开关授权）", "访客（仅浏览，不能播放）", "管理员（全部权限，永不过期）"}, newRole, v -> {
            newRole = v;
            if ("admin".equals(v)) {
                newCanAdd = true;
                newCanDirect = true;
                newCanRelay = true;
            } else if ("guest".equals(v)) {
                newCanAdd = false;
                newCanDirect = false;
                newCanRelay = false;
            } else {
                newCanAdd = true;
                newCanDirect = false;
                newCanRelay = false;
                newExpire = oneYearLater();
            }
            renderCurrent(true);
        });
        if (!"admin".equals(newRole)) {
            final EditText expEt = TvUi.input(act, "YYYY-MM-DD", newExpire);
            onText(expEt, v -> newExpire = v);
            field(c, "到期日期（YYYY-MM-DD）", expEt);
            hint(c, "到期日当天结束后账号自动失效；可随时在下方列表中修改。");
        } else {
            warn(c, "管理员账号永不过期，全部权限恒定开启。", TvUi.OK);
        }
        final boolean permEditable = !"admin".equals(newRole) && !"guest".equals(newRole);
        TvUi.Flow pf = flow(c);
        TvUi.flowAdd(pf, TvUi.switchChip(act, "添加 / 转存", newCanAdd, permEditable, v -> newCanAdd = v), 8, 8);
        TvUi.flowAdd(pf, TvUi.switchChip(act, "302 直连播放", newCanDirect, permEditable, v -> newCanDirect = v), 8, 8);
        TvUi.flowAdd(pf, TvUi.switchChip(act, "NAS 转发", newCanRelay, permEditable, v -> newCanRelay = v), 8, 8);
        if (!permEditable) hint(c, "管理员恒为全部权限；访客仅浏览，所有权限关闭。");
        TvUi.Flow cf = flow(c);
        addBtn(cf, "创建账号", true, this::createAccountFromForm);
        hint(c, "用户名由服务端校验唯一性；密码长度 4–64 位。");

        LinearLayout cl = card("已有账号", "当前登录账号不可停用或删除；管理员恒为全部权限且永不过期。修改后立即生效。");
        if (!accError.isEmpty() && accounts == null) {
            warn(cl, "加载账号列表失败：" + accError, TvUi.DANGER);
            TvUi.Flow f = flow(cl);
            addBtn(f, "重试", true, this::loadAccounts);
        } else if (accounts == null) {
            LinearLayout l = TvUi.hbox(act);
            l.setPadding(0, TvUi.dp(8), 0, TvUi.dp(8));
            l.addView(new ProgressBar(act));
            TextView t = TvUi.hint(act, "正在加载账号列表…");
            t.setPadding(TvUi.dp(10), 0, 0, 0);
            l.addView(t);
            cl.addView(l, TvUi.matchWrap());
        } else {
            List<Models.UserView> users = accounts.users == null ? new ArrayList<>() : accounts.users;
            if (users.isEmpty()) hint(cl, "暂无账号。");
            for (final Models.UserView u : users) {
                LinearLayout uc = TvUi.panel2(act);
                LinearLayout.LayoutParams ulp = TvUi.matchWrap();
                ulp.bottomMargin = TvUi.dp(8);
                cl.addView(uc, ulp);
                final boolean isSelf = u.isSelf || (accounts.selfId != null && !accounts.selfId.isEmpty() && accounts.selfId.equals(u.id)) || (core.user() != null && core.user().id != null && core.user().id.equals(u.id));
                LinearLayout top = TvUi.hbox(act);
                top.addView(TvUi.tv(act, u.username == null ? "—" : u.username, 16, TvUi.TEXT, true));
                top.addView(TvUi.gap(act, 8));
                if (isSelf) top.addView(TvUi.badge(act, "当前登录", TvUi.accent()));
                top.addView(TvUi.gap(act, 6));
                top.addView(TvUi.badge(act, Fmt.roleLabel(u.role), u.isAdmin ? TvUi.WARN : TvUi.OK));
                if (u.disabled) {
                    top.addView(TvUi.gap(act, 6));
                    top.addView(TvUi.badge(act, "已停用", TvUi.DANGER));
                }
                if (u.expired) {
                    top.addView(TvUi.gap(act, 6));
                    top.addView(TvUi.badge(act, "已过期", TvUi.WARN));
                }
                uc.addView(top, TvUi.matchWrap());
                StringBuilder info = new StringBuilder();
                info.append("ID ").append(u.id);
                if (!isEmpty(u.createdAt)) info.append(" · 创建于 ").append(Fmt.fmtDate(u.createdAt));
                if (!isEmpty(u.lastLoginAt)) info.append(" · 最近登录 ").append(Fmt.fmtDateTime(u.lastLoginAt));
                TextView infoTv = TvUi.hint(act, info.toString());
                infoTv.setPadding(0, TvUi.dp(4), 0, TvUi.dp(4));
                uc.addView(infoTv, TvUi.matchWrap());
                List<String> stat = new ArrayList<>();
                stat.add("到期：" + Fmt.expireText(u));
                stat.add("默认播放：" + Fmt.playModeLabel(u.playMode));
                stat.add("302 直连：" + (u.canDirect ? "允许" : "不允许"));
                stat.add("NAS 转发：" + (u.canRelay ? "允许" : "不允许"));
                stat.add("添加资源：" + (u.canAdd ? "允许" : "不允许"));
                TextView statTv = TvUi.hint(act, Fmt.joinNonEmpty(" · ", stat));
                uc.addView(statTv, TvUi.matchWrap());
                final boolean fixedPerm = u.isAdmin || "guest".equals(u.role) || isSelf;
                TvUi.Flow pf2 = flow(uc);
                TvUi.flowAdd(pf2, TvUi.switchChip(act, "添加 / 转存", u.canAdd, !fixedPerm, v -> patchAccount(u.id, mapOf("canAdd", v), "权限已更新")), 8, 8);
                TvUi.flowAdd(pf2, TvUi.switchChip(act, "302 直连播放", u.canDirect, !fixedPerm, v -> patchAccount(u.id, mapOf("allow302", v), "权限已更新")), 8, 8);
                TvUi.flowAdd(pf2, TvUi.switchChip(act, "NAS 转发", u.canRelay, !fixedPerm, v -> patchAccount(u.id, mapOf("allowRelay", v), "权限已更新")), 8, 8);
                if (!fixedPerm) hint(uc, "开关修改后立即生效；管理员 / 访客 / 当前登录账号的权限开关不可修改。");
                TvUi.Flow af = flow(uc);
                if (!isSelf) {
                    addBtn(af, "修改角色", false, () -> changeRoleDialog(u));
                    if (!u.neverExpires) addBtn(af, "修改到期", false, () -> {
                        TvUi.prompt(act, "设置到期时间 · " + u.username, "YYYY-MM-DD", dateOnly10(u.expireAt), false, val -> {
                            String s = val == null ? "" : val.trim();
                            if (!s.matches("\\d{4}-\\d{2}-\\d{2}")) {
                                toast("请输入正确的到期时间（YYYY-MM-DD）");
                                return;
                            }
                            patchAccount(u.id, mapOf("expireAt", s), "到期时间已更新");
                        });
                    });
                    if (!u.isAdmin && !"guest".equals(u.role)) addBtn(af, "默认播放", false, () -> {
                        String[] labels = {"302 直连", "NAS 转发"};
                        TvUi.choose(act, "默认播放方式 · " + u.username, labels, "relay".equals(u.playMode) ? 1 : 0, idx -> {
                            String mode = idx == 1 ? "relay" : "302";
                            if (mode.equals(u.playMode)) return;
                            patchAccount(u.id, mapOf("playMode", mode), "默认播放方式已更新");
                        });
                    });
                    addBtn(af, "重置密码", false, () -> TvUi.prompt(act, "重置密码 · " + u.username, "新密码（4–64 位）", "", true, val -> {
                        String s = val == null ? "" : val;
                        if (s.length() < 4 || s.length() > 64) {
                            toast("密码需为 4–64 位");
                            return;
                        }
                        patchAccount(u.id, mapOf("password", s), "密码已重置");
                    }));
                    addBtn(af, u.disabled ? "启用账号" : "停用账号", false, () -> patchAccount(u.id, mapOf("disabled", !u.disabled), u.disabled ? "账号已启用" : "账号已停用"));
                    addBtn(af, "删除", false, () -> TvUi.confirm(act, "删除账号", "确定删除账号「" + u.username + "」吗？该账号将立即无法登录，历史会话失效。", "删除", () ->
                            call(() -> {
                                core.meta.deleteAccount(u.id);
                                return true;
                            }, o -> {
                                toast("账号已删除");
                                loadAccounts();
                            })));
                } else {
                    warn(af, "当前登录账号不可在此停用 / 删除；修改自己的密码请使用「访问安全」。", TvUi.MUTED);
                }
            }
        }
    }

    private void changeRoleDialog(Models.UserView u) {
        final String[] roles = {"member", "guest", "admin"};
        String[] labels = {"成员", "访客", "管理员"};
        int sel = 0;
        for (int i = 0; i < roles.length; i++) if (roles[i].equals(u.role)) sel = i;
        final int cur = sel;
        TvUi.choose(act, "修改角色 · " + u.username, labels, sel, idx -> {
            if (idx == cur) return;
            String role = roles[idx];
            if ("admin".equals(role)) {
                patchAccount(u.id, mapOf("role", "admin"), "角色已更新");
                return;
            }
            if (u.neverExpires || isEmpty(u.expireAt)) {
                TvUi.prompt(act, "设置到期时间", "YYYY-MM-DD", oneYearLater(), false, val -> {
                    String s = val == null ? "" : val.trim();
                    if (!s.matches("\\d{4}-\\d{2}-\\d{2}")) {
                        toast("请输入正确的到期时间（YYYY-MM-DD）");
                        return;
                    }
                    patchAccount(u.id, mapOf("role", role, "expireAt", s), "角色已更新");
                });
            } else {
                patchAccount(u.id, mapOf("role", role), "角色已更新");
            }
        });
    }

    private void createAccountFromForm() {
        String u = newUserDraft == null ? "" : newUserDraft.trim();
        String p = newPwDraft == null ? "" : newPwDraft;
        if (u.isEmpty()) {
            toast("请输入用户名");
            return;
        }
        if (p.length() < 4 || p.length() > 64) {
            toast("密码需为 4–64 位");
            return;
        }
        final Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", u);
        body.put("password", p);
        body.put("role", newRole);
        if ("admin".equals(newRole)) {
            body.put("canAdd", true);
            body.put("allow302", true);
            body.put("allowRelay", true);
        } else {
            String exp = newExpire == null ? "" : newExpire.trim();
            if (!exp.matches("\\d{4}-\\d{2}-\\d{2}")) {
                toast("请输入正确的到期日期（YYYY-MM-DD）");
                return;
            }
            if ("guest".equals(newRole)) {
                body.put("canAdd", false);
                body.put("allow302", false);
                body.put("allowRelay", false);
            } else {
                body.put("canAdd", newCanAdd);
                body.put("allow302", newCanDirect);
                body.put("allowRelay", newCanRelay);
            }
            body.put("expireAt", exp);
        }
        call(() -> core.meta.createAccount(body), o -> {
            toast("账号已创建：" + u);
            newUserDraft = "";
            newPwDraft = "";
            newRole = "member";
            newExpire = oneYearLater();
            newCanAdd = true;
            newCanDirect = false;
            newCanRelay = false;
            loadAccounts();
        });
    }

    // ------------------------------------------------------------------
    // security
    // ------------------------------------------------------------------
    private void renderSecurity() {
        LinearLayout c = card("修改访问密码", "修改当前管理员账号的登录密码；修改成功后其它设备上的该账号登录会立即失效。");
        final EditText oldPw = TvUi.password(act, "当前密码", "");
        final EditText newPw = TvUi.password(act, "新密码（4–64 位）", "");
        final EditText newPw2 = TvUi.password(act, "确认新密码", "");
        field(c, "当前密码", oldPw);
        field(c, "新密码", newPw);
        field(c, "确认新密码", newPw2);
        TvUi.Flow f = flow(c);
        addBtn(f, "修改密码", true, () -> {
            String o = TvUi.raw(oldPw), n = TvUi.raw(newPw), n2 = TvUi.raw(newPw2);
            if (o.isEmpty() || n.isEmpty()) {
                toast("请填写当前密码与新密码");
                return;
            }
            if (n.length() < 4 || n.length() > 64) {
                toast("新密码需为 4–64 位");
                return;
            }
            if (!n.equals(n2)) {
                toast("两次输入的新密码不一致");
                return;
            }
            call(() -> {
                core.meta.changePassword(o, n);
                return true;
            }, ok -> {
                oldPw.setText("");
                newPw.setText("");
                newPw2.setText("");
                toast("访问密码已修改，其它设备上的登录已失效");
                contentBox.post(() -> oldPw.requestFocus());
            });
        });
        hint(c, "密码长度 4–64 位；如忘记管理员密码，可在服务器上删除 data 目录下的账号数据库后重新初始化（会丢失账号配置）。");

        LinearLayout c2 = card("当前会话", "退出当前账号并清除本机保存的登录状态；下次进入需要重新登录。");
        TvUi.Flow f2 = flow(c2);
        addBtn(f2, "退出当前登录", false, () -> TvUi.confirm(act, "退出登录", "确定要退出当前账号吗？", "退出登录", host::logout));
        hint(c2, "提示：服务器地址修改入口在「服务器地址」分类；115 / Cue 网关 / TMDB 等配置修改后对所有客户端生效。");
    }

    // ------------------------------------------------------------------
    // logs
    // ------------------------------------------------------------------
    private void renderLogs() {
        if (logsData == null && logsError.isEmpty() && !logsLoading) {
            loadLogs(0);
        }
        if (logsData == null) {
            LinearLayout c = card("日志中心", "查看服务端运行日志（请求、鉴权、Cue 网关、转存、播放等）。");
            if (!logsError.isEmpty()) {
                warn(c, "加载日志失败：" + logsError, TvUi.DANGER);
                TvUi.Flow f = flow(c);
                addBtn(f, "重试", true, () -> {
                    logsError = "";
                    loadLogs(0);
                    renderCurrent(true);
                });
            } else {
                LinearLayout l = TvUi.hbox(act);
                l.setPadding(0, TvUi.dp(8), 0, TvUi.dp(8));
                l.addView(new ProgressBar(act));
                TextView t = TvUi.hint(act, "正在加载日志…");
                t.setPadding(TvUi.dp(10), 0, 0, 0);
                l.addView(t);
                c.addView(l, TvUi.matchWrap());
            }
            return;
        }
        Models.LogStats st = logsData.stats != null ? logsData.stats : new Models.LogStats();
        Models.LogFiles files = logsData.files != null ? logsData.files : new Models.LogFiles();
        Models.LogConfig cfg = logsData.config != null ? logsData.config : new Models.LogConfig();

        LinearLayout cs = card("日志统计", "当前筛选结果与服务端日志概览。");
        TvUi.Flow sf = flow(cs);
        addBadge(sf, "日志总数 " + st.total, TvUi.MUTED);
        addBadge(sf, "近 24h 错误 " + st.error24h, st.error24h > 0 ? TvUi.DANGER : TvUi.MUTED);
        addBadge(sf, "近 24h 请求 " + st.requests24h, TvUi.MUTED);
        addBadge(sf, "平均耗时 " + st.avgMs24h + " ms", TvUi.MUTED);
        addBadge(sf, "文件占用 " + Fmt.fmtSize(files.totalBytes) + " · " + files.fileCount + " 个", TvUi.MUTED);
        if (logsLoading) addBadge(sf, "加载中…", TvUi.accent());

        LinearLayout cf = card("筛选与操作", "按级别、模块、时间范围与关键词筛选日志；支持导出 JSONL、轮转与清理索引。");
        cf.addView(TvUi.label(act, "级别"));
        TvUi.Flow lf = flow(cf);
        new ChipGroup(lf, new String[]{"", "debug", "info", "warn", "error", "fatal"}, new String[]{"全部", "DEBUG", "INFO", "WARN", "ERROR", "FATAL"}, logLevel, v -> {
            logLevel = v;
            loadLogs(0);
        });
        cf.addView(TvUi.label(act, "时间范围"));
        TvUi.Flow tf = flow(cf);
        new ChipGroup(tf, new String[]{"1h", "24h", "168h", ""}, new String[]{"1 小时", "24 小时", "7 天", "全部"}, logSince, v -> {
            logSince = v;
            loadLogs(0);
        });
        List<Models.Option> catOpts = new ArrayList<>();
        catOpts.add(new Models.Option("", "全部模块"));
        List<String> catKeys = new ArrayList<>();
        for (String c : LOG_CATS) if (!catKeys.contains(c)) catKeys.add(c);
        if (st.byCategory != null) for (String k : st.byCategory.keySet()) if (!catKeys.contains(k)) catKeys.add(k);
        for (String k : catKeys) {
            int cnt = st.byCategory != null && st.byCategory.get(k) != null ? st.byCategory.get(k) : 0;
            catOpts.add(new Models.Option(k, k + "（" + cnt + "）"));
        }
        choiceRow(cf, "模块", logCategory.isEmpty() ? "全部模块" : logCategory, () ->
                pickFromList("选择模块", catOpts, logCategory, v -> {
                    logCategory = v;
                    loadLogs(0);
                }));
        cf.addView(TvUi.label(act, "关键词"));
        LinearLayout kr = TvUi.hbox(act);
        cf.addView(kr, TvUi.matchWrap());
        final EditText kwEt = TvUi.input(act, "搜索消息 / 路径 / requestId 等", logQ);
        kr.addView(kwEt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        kr.addView(TvUi.gap(act, 8));
        kr.addView(TvUi.btn(act, "搜索", true, v -> {
            logQ = TvUi.str(kwEt);
            loadLogs(0);
        }));
        kr.addView(TvUi.gap(act, 8));
        kr.addView(TvUi.btn(act, "清除筛选", false, v -> {
            logLevel = "";
            logCategory = "";
            logSince = "24h";
            logQ = "";
            loadLogs(0);
        }));
        TvUi.Flow af = flow(cf);
        addBtn(af, "刷新", false, () -> loadLogs(logsOffset));
        addBtn(af, "导出 JSONL", false, () -> exportLogs(null, null));
        addBtn(af, "轮转文件", false, this::rotateLogs);
        addBtn(af, "清空索引", false, () -> TvUi.confirm(act, "清空日志索引", "仅清空 SQLite 中的日志索引，不会删除磁盘上的轮转文件。确定继续？", "清空", () ->
                call(() -> {
                    core.meta.deleteLogs();
                    return true;
                }, ok -> {
                    toast("日志索引已清空");
                    logsOffset = 0;
                    loadLogs(0);
                })));
        hint(cf, "日志统计与分页基于 SQLite 索引；导出 JSONL 会下载当前筛选条件下的全部日志；轮转文件可在下方列表单独导出。");

        List<Models.LogRow> rows = logsData.items == null ? new ArrayList<>() : logsData.items;
        String range = rows.isEmpty() ? "0 条" : ((logsData.offset + 1) + "–" + (logsData.offset + rows.size()) + " 条");
        LinearLayout cl = card("日志记录", "共 " + logsData.total + " 条 · 当前第 " + range + (logsLoading ? " · 正在加载…" : "") + " · 点击任意日志查看完整字段与堆栈。");
        if (rows.isEmpty()) hint(cl, logsLoading ? "正在加载日志…" : "没有匹配的日志记录。");
        for (final Models.LogRow r : rows) {
            LinearLayout lr = buildLogRow(r);
            LinearLayout.LayoutParams llp = TvUi.matchWrap();
            llp.bottomMargin = TvUi.dp(6);
            cl.addView(lr, llp);
        }
        LinearLayout pager = TvUi.hbox(act);
        pager.setPadding(0, TvUi.dp(8), 0, 0);
        TextView prev = TvUi.btn(act, "上一页", false, v -> loadLogs(Math.max(0, logsOffset - logLimit)));
        TvUi.enable(prev, logsData.offset > 0 && !logsLoading);
        pager.addView(prev);
        TextView pinfo = TvUi.hint(act, "第 " + range + " / 共 " + logsData.total + " 条");
        pinfo.setGravity(Gravity.CENTER);
        pager.addView(pinfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView next = TvUi.btn(act, "下一页", false, v -> loadLogs(logsOffset + logLimit));
        TvUi.enable(next, logsData.offset + logLimit < logsData.total && !logsLoading);
        pager.addView(next);
        cl.addView(pager, TvUi.matchWrap());

        LinearLayout cc = card("日志配置与轮转文件", "配置服务端日志级别、落盘与保留策略，保存后立即生效。");
        final String[] cfgLevel = {isEmpty(cfg.level) ? "info" : cfg.level.toLowerCase(Locale.ROOT)};
        final boolean[] cfgConsole = {cfg.console};
        final boolean[] cfgFile = {cfg.file};
        cc.addView(TvUi.label(act, "日志级别"));
        TvUi.Flow lvf = flow(cc);
        new ChipGroup(lvf, new String[]{"debug", "info", "warn", "error"}, new String[]{"DEBUG", "INFO", "WARN", "ERROR"}, cfgLevel[0], v -> cfgLevel[0] = v);
        TvUi.Flow swf = flow(cc);
        TvUi.flowAdd(swf, TvUi.switchChip(act, "输出到控制台", cfgConsole[0], true, v -> cfgConsole[0] = v), 8, 8);
        TvUi.flowAdd(swf, TvUi.switchChip(act, "写入轮转文件", cfgFile[0], true, v -> cfgFile[0] = v), 8, 8);
        final EditText retainEt = TvUi.input(act, "30", String.valueOf(cfg.retainDays), InputType.TYPE_CLASS_NUMBER);
        final EditText mbEt = TvUi.input(act, "20", String.valueOf(cfg.maxFileMB), InputType.TYPE_CLASS_NUMBER);
        final EditText maxEt = TvUi.input(act, "20000", String.valueOf(cfg.maxRecords), InputType.TYPE_CLASS_NUMBER);
        field(cc, "保留天数（1–365）", retainEt);
        field(cc, "单文件上限 MB（1–500）", mbEt);
        field(cc, "最多条数（100–500000）", maxEt);
        TvUi.Flow cf2 = flow(cc);
        addBtn(cf2, "保存日志配置", true, () -> {
            int retain = clamp(parseIntDef(TvUi.str(retainEt), cfg.retainDays), 1, 365);
            int mb = clamp(parseIntDef(TvUi.str(mbEt), cfg.maxFileMB), 1, 500);
            int max = clamp(parseIntDef(TvUi.str(maxEt), cfg.maxRecords), 100, 500000);
            final Models.LogConfig ncfg = new Models.LogConfig();
            ncfg.level = cfgLevel[0];
            ncfg.console = cfgConsole[0];
            ncfg.file = cfgFile[0];
            ncfg.retainDays = retain;
            ncfg.maxFileMB = mb;
            ncfg.maxRecords = max;
            call(() -> core.meta.saveLogsConfig(ncfg), o -> {
                toast("日志配置已保存");
                loadLogs(0);
            });
        });
        cc.addView(TvUi.label(act, "轮转文件"));
        if (!files.enabled) {
            hint(cc, "文件日志未启用（「写入轮转文件」未开启）。");
        } else {
            hint(cc, "目录：" + (isEmpty(files.dir) ? "—" : files.dir) + " · 共 " + files.fileCount + " 个文件 · 占用 " + Fmt.fmtSize(files.totalBytes));
            List<Models.LogFileInfo> fl = files.files == null ? new ArrayList<>() : files.files;
            if (fl.isEmpty()) hint(cc, "暂无轮转文件。");
            for (final Models.LogFileInfo fi : fl) {
                LinearLayout fr = TvUi.hbox(act);
                fr.setPadding(0, TvUi.dp(4), 0, TvUi.dp(4));
                LinearLayout ft = TvUi.vbox(act);
                ft.addView(TvUi.tv(act, fi.name, 13.5f, TvUi.TEXT, true));
                ft.addView(TvUi.hint(act, Fmt.fmtSize(fi.size) + " · " + Fmt.fmtDateTime(fi.modifiedAt)));
                fr.addView(ft, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView eb = TvUi.btn(act, "导出", false, v -> exportLogs(fi.name, fi.name));
                eb.setTextSize(13);
                eb.setMinHeight(TvUi.dp(34));
                eb.setPadding(TvUi.dp(12), TvUi.dp(5), TvUi.dp(12), TvUi.dp(5));
                fr.addView(eb);
                cc.addView(fr, TvUi.matchWrap());
            }
        }
    }

    private static int levelColor(String level) {
        String l = level == null ? "" : level.toUpperCase(Locale.ROOT);
        if (l.contains("ERROR") || l.contains("FATAL")) return TvUi.DANGER;
        if (l.contains("WARN")) return TvUi.WARN;
        if (l.contains("DEBUG") || l.contains("TRACE")) return TvUi.MUTED;
        return TvUi.OK;
    }

    private static String formatLogTime(String raw) {
        if (isEmpty(raw)) return "";
        try {
            String f = Fmt.fmtDateTime(raw);
            return isEmpty(f) ? raw : f;
        } catch (RuntimeException e) {
            return raw;
        }
    }

    private LinearLayout buildLogRow(final Models.LogRow r) {
        LinearLayout row = TvUi.vbox(act);
        row.setBackground(TvUi.round(TvUi.PANEL2, TvUi.BORDER, 10, 1));
        row.setPadding(TvUi.dp(12), TvUi.dp(9), TvUi.dp(12), TvUi.dp(9));
        row.setFocusable(true);
        row.setClickable(true);
        LinearLayout head = TvUi.hbox(act);
        int lc = levelColor(r.level);
        head.addView(TvUi.badge(act, isEmpty(r.level) ? "INFO" : r.level.toUpperCase(Locale.ROOT), lc));
        head.addView(TvUi.gap(act, 6));
        if (!isEmpty(r.category)) head.addView(TvUi.badge(act, r.category, TvUi.accent()));
        head.addView(new View(act), new LinearLayout.LayoutParams(0, 1, 1f));
        head.addView(TvUi.hint(act, formatLogTime(r.time)));
        row.addView(head, TvUi.matchWrap());
        TextView msg = TvUi.tv(act, isEmpty(r.message) ? "(无消息)" : r.message, 14, TvUi.TEXT, false);
        msg.setMaxLines(3);
        msg.setEllipsize(android.text.TextUtils.TruncateAt.END);
        msg.setPadding(0, TvUi.dp(5), 0, TvUi.dp(2));
        row.addView(msg, TvUi.matchWrap());
        StringBuilder sub = new StringBuilder();
        if (!isEmpty(r.method) || !isEmpty(r.path)) {
            sub.append(isEmpty(r.method) ? "" : r.method + " ").append(r.path == null ? "" : r.path);
            if (r.status > 0) sub.append(" → ").append(r.status);
            if (r.durationMs > 0) sub.append(" · ").append(r.durationMs).append(" ms");
        }
        if (!isEmpty(r.error)) {
            if (sub.length() > 0) sub.append(" · ");
            sub.append("错误：").append(r.error);
        }
        if (sub.length() == 0) sub.append("点击查看详情");
        TextView subTv = TvUi.hint(act, sub.toString());
        subTv.setSingleLine(true);
        subTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(subTv, TvUi.matchWrap());
        row.setOnFocusChangeListener((v, has) -> {
            v.setBackground(TvUi.round(TvUi.PANEL2, has ? TvUi.accent() : TvUi.BORDER, 10, has ? 2f : 1f));
            TvUi.scale(v, has ? 1.012f : 1f);
        });
        row.setOnClickListener(v -> showLogDetail(r));
        return row;
    }

    private void showLogDetail(final Models.LogRow r) {
        LinearLayout box = TvUi.vbox(act);
        box.setPadding(TvUi.dp(2), TvUi.dp(2), TvUi.dp(2), TvUi.dp(2));
        box.addView(TvUi.tv(act, formatLogTime(r.time) + " · " + (isEmpty(r.level) ? "INFO" : r.level.toUpperCase(Locale.ROOT)) + (isEmpty(r.category) ? "" : " · " + r.category), 13.5f, TvUi.accent(), true), TvUi.matchWrap());
        TextView msg = TvUi.tv(act, r.message == null ? "" : r.message, 15.5f, TvUi.TEXT, true);
        msg.setPadding(0, TvUi.dp(6), 0, TvUi.dp(6));
        box.addView(msg, TvUi.matchWrap());
        List<String> meta = new ArrayList<>();
        if (!isEmpty(r.method) || !isEmpty(r.path)) meta.add((isEmpty(r.method) ? "" : r.method + " ") + (r.path == null ? "" : r.path));
        if (r.status > 0) meta.add("状态码 " + r.status);
        if (r.durationMs > 0) meta.add("耗时 " + r.durationMs + " ms");
        if (!isEmpty(r.ip)) meta.add("IP " + r.ip);
        if (!isEmpty(r.requestId)) meta.add("RequestID " + r.requestId);
        if (!meta.isEmpty()) {
            TextView mt = TvUi.tv(act, Fmt.joinNonEmpty(" · ", meta), 13.5f, TvUi.MUTED, false);
            mt.setPadding(0, 0, 0, TvUi.dp(6));
            box.addView(mt, TvUi.matchWrap());
        }
        if (!isEmpty(r.error)) {
            box.addView(TvUi.tv(act, "错误", 13.5f, TvUi.DANGER, true), TvUi.matchWrap());
            TextView ev = TvUi.tv(act, r.error, 13.5f, TvUi.DANGER, false);
            ev.setLineSpacing(0, 1.35f);
            ev.setPadding(0, TvUi.dp(2), 0, TvUi.dp(6));
            box.addView(ev, TvUi.matchWrap());
        }
        if (r.fields != null && !r.fields.isEmpty()) {
            box.addView(TvUi.tv(act, "字段（fields）", 13.5f, TvUi.MUTED, true), TvUi.matchWrap());
            String json;
            try {
                json = core.api.gson.toJson(r.fields);
            } catch (RuntimeException e) {
                json = String.valueOf(r.fields);
            }
            TextView fv = TvUi.tv(act, json, 13, TvUi.TEXT, false);
            fv.setLineSpacing(0, 1.35f);
            fv.setPadding(0, TvUi.dp(2), 0, TvUi.dp(6));
            box.addView(fv, TvUi.matchWrap());
        }
        if (!isEmpty(r.trace)) {
            box.addView(TvUi.tv(act, "堆栈（trace）", 13.5f, TvUi.MUTED, true), TvUi.matchWrap());
            TextView tv = TvUi.tv(act, r.trace, 12.5f, TvUi.TEXT, false);
            tv.setLineSpacing(0, 1.3f);
            tv.setPadding(0, TvUi.dp(2), 0, TvUi.dp(6));
            box.addView(tv, TvUi.matchWrap());
        }
        new TvUi.Builder(act, "日志详情").content(box).positive("关闭", null).show();
    }

    private void loadLogs(int offset) {
        logsLoading = true;
        final int rid = ++logsReqId;
        final int reqOffset = Math.max(0, offset);
        Map<String, String> q = new LinkedHashMap<>();
        q.put("limit", String.valueOf(logLimit));
        q.put("offset", String.valueOf(reqOffset));
        if (!isEmpty(logSince)) q.put("since", logSince);
        if (!isEmpty(logLevel)) q.put("level", logLevel);
        if (!isEmpty(logCategory)) q.put("category", logCategory);
        if (!isEmpty(logQ)) q.put("q", logQ);
        core.async(() -> core.meta.logs(q), new Core.Cb<Models.LogsResponse>() {
            @Override
            public void ok(Models.LogsResponse resp) {
                if (rid != logsReqId) return;
                logsLoading = false;
                logsData = resp;
                logsError = "";
                logsOffset = reqOffset;
                if (shown && "logs".equals(tab)) renderCurrent(true);
            }

            @Override
            public void fail(ApiException e) {
                if (rid != logsReqId) return;
                logsLoading = false;
                logsError = Ui.errText(e);
                if (shown && "logs".equals(tab)) renderCurrent(true);
            }
        });
    }

    private void exportLogs(String file, String filename) {
        File dir = new File(act.getExternalFilesDir(null), "exports");
        if (!dir.exists()) dir.mkdirs();
        String name = isEmpty(filename) ? "metastream-logs-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new java.util.Date()) + ".jsonl" : filename;
        final File out = new File(dir, name);
        final String url = core.meta.logsExportUrl(file);
        toast("正在导出…");
        core.io(() -> {
            try {
                core.api.downloadTo(url, out);
                core.main(() -> {
                    if (shown) toast("日志已导出：" + out.getAbsolutePath());
                });
            } catch (ApiException e) {
                core.main(() -> toast("导出失败：" + Ui.errText(e)));
            }
        });
    }

    private void rotateLogs() {
        call(core.meta::rotateLogs, o -> {
            toast("日志文件已轮转");
            loadLogs(logsOffset);
        });
    }

    // ------------------------------------------------------------------
    // about
    // ------------------------------------------------------------------
    private void renderAbout() {
        if (aboutData == null && aboutError.isEmpty() && !aboutLoading) {
            aboutLoading = true;
            fetchAbout();
        }
        LinearLayout c = card("关于 MetaStream", "115 网盘 302 影视中心 · MoviePilot 分类 · SQLite 数据库 · 原生 Android TV 客户端。");
        if (aboutData == null) {
            if (!aboutError.isEmpty()) {
                warn(c, "加载失败：" + aboutError, TvUi.DANGER);
                TvUi.Flow f = flow(c);
                addBtn(f, "重试", true, () -> {
                    aboutError = "";
                    aboutLoading = true;
                    fetchAbout();
                    renderCurrent(true);
                });
            } else {
                LinearLayout l = TvUi.hbox(act);
                l.setPadding(0, TvUi.dp(8), 0, TvUi.dp(8));
                l.addView(new ProgressBar(act));
                TextView t = TvUi.hint(act, "正在加载服务器信息…");
                t.setPadding(TvUi.dp(10), 0, 0, 0);
                l.addView(t);
                c.addView(l, TvUi.matchWrap());
            }
            return;
        }
        Models.About a = aboutData;
        c.addView(TvUi.tv(act, "MetaStream v" + (isEmpty(a.version) ? "—" : a.version), 23, TvUi.TEXT, true));
        TextView sub = TvUi.hint(act, "115 网盘 302 影视中心 · MoviePilot 分类 · SQLite 数据库");
        sub.setPadding(0, TvUi.dp(2), 0, TvUi.dp(8));
        c.addView(sub, TvUi.matchWrap());
        kv(c, "软件版本", a.version);
        String env = Fmt.joinNonEmpty(" · ", nonEmptyList(a.goVersion, a.platform));
        kv(c, "运行环境", env);
        Models.DatabaseStats db = a.database != null ? a.database : new Models.DatabaseStats();
        kv(c, "数据库引擎", (isEmpty(db.engine) ? "SQLite" : db.engine) + (isEmpty(db.journalMode) ? "" : "（" + db.journalMode + "）"));
        kv(c, "数据库文件", (isEmpty(db.path) ? "—" : db.path) + (db.sizeBytes > 0 ? "（" + Fmt.fmtSize(db.sizeBytes) + "）" : ""));
        kv(c, "数据规模", db.libraryCount + " 部影片 · " + db.transferCount + " 条转存记录");
        kv(c, "Schema 版本", String.valueOf(db.schemaVersion));
        kv(c, "网盘挂载目录", "/" + (isEmpty(a.mount) ? "MetaStream" : a.mount) + " · " + ("flat".equals(a.categoryMode) ? "平铺" : "MoviePilot 分类"));
        kv(c, "STRM 目录", a.strmDir);
        kv(c, "影视库数量", a.libraryCount + " 部");
        TvUi.Flow f = flow(c);
        addBtn(f, "GitHub 项目主页", false, () -> {
            String repo = isEmpty(a.repo) ? "https://github.com/cvpia/MetaStream" : a.repo;
            try {
                act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(repo)));
            } catch (RuntimeException e) {
                toast("无法打开浏览器，项目地址：" + repo);
            }
        });
        addBtn(f, "刷新", false, () -> {
            aboutData = null;
            aboutError = "";
            aboutLoading = true;
            fetchAbout();
            renderCurrent(true);
        });

        renderUpdateCard();

        LinearLayout ct = card("最近转存记录", "最近 10 条转存 / 云下载记录。");
        List<Models.TransferRecord> trs = a.recentTransfers == null ? new ArrayList<>() : a.recentTransfers;
        if (trs.isEmpty()) hint(ct, "暂无转存记录。");
        for (Models.TransferRecord t : trs) {
            LinearLayout tr = TvUi.panel2(act);
            LinearLayout.LayoutParams tlp = TvUi.matchWrap();
            tlp.bottomMargin = TvUi.dp(6);
            ct.addView(tr, tlp);
            LinearLayout top = TvUi.hbox(act);
            top.addView(TvUi.tv(act, isEmpty(t.title) ? "—" : t.title, 14.5f, TvUi.TEXT, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            String status = isEmpty(t.status) ? "—" : t.status;
            int sc = status.toLowerCase(Locale.ROOT).contains("fail") || status.contains("失败") ? TvUi.DANGER
                    : status.toLowerCase(Locale.ROOT).contains("pending") || status.toLowerCase(Locale.ROOT).contains("watch") || status.contains("等待") || status.contains("进行") ? TvUi.WARN : TvUi.OK;
            top.addView(TvUi.badge(act, status, sc));
            tr.addView(top, TvUi.matchWrap());
            List<String> parts = new ArrayList<>();
            if (!isEmpty(t.kind)) parts.add(t.kind);
            if (!isEmpty(t.category)) parts.add(t.category);
            if (t.itemCount > 0) parts.add(t.itemCount + " 个文件");
            if (!isEmpty(t.createdAt)) parts.add(Fmt.fmtDateTime(t.createdAt));
            TextView meta = TvUi.hint(act, Fmt.joinNonEmpty(" · ", parts));
            meta.setPadding(0, TvUi.dp(3), 0, 0);
            if (meta.getText().length() > 0) tr.addView(meta, TvUi.matchWrap());
            if (!isEmpty(t.panPath)) {
                TextView pp = TvUi.hint(act, "115 目录：" + t.panPath);
                pp.setPadding(0, TvUi.dp(2), 0, 0);
                tr.addView(pp, TvUi.matchWrap());
            }
            if (!isEmpty(t.message)) {
                TextView mm = TvUi.hint(act, t.message);
                mm.setPadding(0, TvUi.dp(2), 0, 0);
                tr.addView(mm, TvUi.matchWrap());
            }
        }
    }

    private static List<String> nonEmptyList(String... values) {
        List<String> out = new ArrayList<>();
        for (String v : values) if (!isEmpty(v)) out.add(v);
        return out;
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
                        if (shown && "about".equals(tab)) renderCurrent(true);
                    }

                    @Override
                    public void fail(ApiException e) {
                        updateLoading = false;
                        if (shown && "about".equals(tab)) renderCurrent(true);
                    }
                });
            }
            return;
        }
        Models.UpdateInfo u = updateInfo;
        String title = u.hasUpdate ? "发现新版本 " + (isEmpty(u.latest) ? "" : u.latest) : "版本已是最新";
        LinearLayout c = card("版本更新 · " + title, "服务端每 6 小时自动检测 GitHub Releases，也可手动立即检查。");
        kv(c, "当前版本", isEmpty(u.current) ? "—" : u.current);
        if (!isEmpty(u.latest)) kv(c, "最新版本", u.latest + (isEmpty(u.releaseName) ? "" : " · " + u.releaseName));
        if (!isEmpty(u.publishedAt)) kv(c, "发布时间", u.publishedAt);
        if (!isEmpty(u.checkedAt)) kv(c, "检查时间", Fmt.fmtDateTime(u.checkedAt));
        if (!isEmpty(u.error)) warn(c, "检查失败：" + u.error, TvUi.DANGER);
        if (!isEmpty(u.notes)) {
            String note = u.notes.length() > 1500 ? u.notes.substring(0, 1500) + "…" : u.notes;
            TextView n = TvUi.hint(act, note);
            n.setPadding(0, TvUi.dp(6), 0, TvUi.dp(6));
            c.addView(n, TvUi.matchWrap());
        }
        TvUi.Flow f = flow(c);
        if (u.hasUpdate) addBtn(f, "打开发布页下载", true, () -> openReleasePage(u));
        addBtn(f, "立即检查", !u.hasUpdate, this::checkUpdateNow);
        addBtn(f, "打开发布页", false, () -> openReleasePage(u));
    }

    private void openReleasePage(Models.UpdateInfo u) {
        String url = isEmpty(u.htmlUrl) ? "https://github.com/cvpia/MetaStream/releases" : u.htmlUrl;
        try {
            act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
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
                if (shown && "about".equals(tab)) renderCurrent(true);
            }

            @Override
            public void fail(ApiException e) {
                toast("检查失败：" + Ui.errText(e));
            }
        });
    }

    private void fetchAbout() {
        core.async(() -> core.meta.about(), new Core.Cb<Models.About>() {
            @Override
            public void ok(Models.About a) {
                aboutLoading = false;
                aboutError = "";
                aboutData = a;
                if (shown && "about".equals(tab)) renderCurrent(true);
            }

            @Override
            public void fail(ApiException e) {
                aboutLoading = false;
                aboutError = Ui.errText(e);
                if (shown && "about".equals(tab)) renderCurrent(true);
            }
        });
    }
}
