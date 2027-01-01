package app.metastream.tv;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import app.metastream.core.ApiException;
import app.metastream.core.AppLock;
import app.metastream.core.Core;
import app.metastream.core.Fmt;
import app.metastream.core.Models;
import app.metastream.core.QrCode;
import app.metastream.core.QrLogin;
import app.metastream.core.R;
import app.metastream.core.Ui;

/** Native Android TV shell: server setup, login, left nav rail and four panes (发现 / 影视库 / 搜索 / 设置). */
public class TvMainActivity extends AppCompatActivity implements TvHost {
    private Core core;
    private FrameLayout root;
    private View mainShell;
    private LinearLayout rail;
    private FrameLayout contentHost;
    private TextView railInfo;
    private final int[] navIcons = {R.drawable.ic_compass, R.drawable.ic_library, R.drawable.ic_search, R.drawable.ic_settings};
    private final String[] navLabels = {"发现", "影视库", "搜索", "设置"};
    private final LinearLayout[] navBtns = new LinearLayout[4];
    private final ImageView[] navIconViews = new ImageView[4];
    private final TextView[] navTextViews = new TextView[4];
    private final View[] navBars = new View[4];
    private int tabIndex = 0;
    private String appliedThemeKey;
    private String pendingSettingsTab;
    private TvDiscoverPane discoverPane;
    private TvLibraryPane libraryPane;
    private TvSearchPane searchPane;
    private TvSettingsPane settingsPane;
    private View currentPaneView;
    private int bootGen = 0;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable uiListener = this::onUiChanged;
    private ActivityResultLauncher<String[]> imagePicker;
    // TV QR-code login (phone app scans the code shown on the login screen).
    private int authGeneration = 0;
    private String qrToken;
    private TextView qrStatusView;
    private final Runnable qrPollRunnable = this::pollQrLogin;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        core = Core.get();
        core.addUiListener(uiListener);
        imagePicker = registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
            if (uri != null && settingsPane != null) settingsPane.onBackgroundImagePicked(uri);
        });
        core.api.setOnUnauthorized(() -> core.main(() -> {
            if (mainShell != null) {
                mainShell = null;
                resetPanes();
                core.resetSession();
                showAuth(false);
                Ui.toast(this, "登录已失效，请重新登录");
            }
        }));
        root = new FrameLayout(this);
        TvUi.applyTheme();
        TvUi.applyRootBg(root);
        setContentView(root);
        applyIntentTab(getIntent());
        if (AppLock.isEnabled(this) && !AppLock.isUnlocked()) showAppLock();
        else bootFlow();
    }

    /** Device-local launch lock on TV: password only, entered with the remote via the on-screen keypad. */
    private void showAppLock() {
        mainShell = null;
        resetPanes();
        resetAuthFlow();
        root.removeAllViews();
        TvUi.applyTheme();
        TvUi.applyRootBg(root);
        LinearLayout center = TvUi.vbox(this);
        center.setGravity(Gravity.CENTER);
        LinearLayout panel = TvUi.card(this);
        panel.setPadding(TvUi.dp(30), TvUi.dp(24), TvUi.dp(30), TvUi.dp(22));
        panel.setLayoutParams(new LinearLayout.LayoutParams(Math.min((int) (TvUi.screenW() * 0.7f), TvUi.dp(760)), ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout head = TvUi.hbox(this);
        ImageView logo = new ImageView(this);
        logo.setImageResource(app.metastream.tv.R.drawable.ic_launcher);
        head.addView(logo, new LinearLayout.LayoutParams(TvUi.dp(54), TvUi.dp(54)));
        LinearLayout ht = TvUi.vbox(this);
        ht.setPadding(TvUi.dp(14), 0, 0, 0);
        ht.addView(TvUi.tv(this, "MetaStream TV 已锁定", 26, TvUi.TEXT, true));
        ht.addView(TvUi.hint(this, "请用遥控器方向键选择下方键盘，按确定键输入解锁密码"));
        head.addView(ht);
        panel.addView(head);
        panel.addView(TvUi.vgap(this, 14));

        final StringBuilder pw = new StringBuilder();
        final TextView mask = TvUi.tv(this, "尚未输入密码", 20, TvUi.MUTED, true);
        mask.setGravity(Gravity.CENTER);
        mask.setPadding(TvUi.dp(12), TvUi.dp(12), TvUi.dp(12), TvUi.dp(12));
        mask.setBackground(Ui.roundRectStroke(this, TvUi.PANEL2, Ui.alpha(TvUi.MUTED, 0.35f), 12, 1));
        panel.addView(mask, TvUi.matchWrap());
        final TextView err = TvUi.tv(this, "", 15, 0xFFE5484D, false);
        err.setGravity(Gravity.CENTER);
        err.setPadding(0, TvUi.dp(8), 0, 0);
        panel.addView(err, TvUi.matchWrap());

        final Runnable refreshMask = () -> {
            if (pw.length() == 0) {
                mask.setText("尚未输入密码");
                mask.setTextColor(TvUi.MUTED);
            } else {
                StringBuilder dots = new StringBuilder();
                for (int i = 0; i < pw.length(); i++) dots.append("●");
                mask.setText(dots.toString());
                mask.setTextColor(TvUi.TEXT);
            }
        };
        final Runnable doUnlock = () -> {
            if (pw.length() == 0) {
                err.setText("请输入解锁密码");
                return;
            }
            if (AppLock.verify(this, pw.toString())) {
                AppLock.setUnlocked(true);
                bootFlow();
            } else {
                pw.setLength(0);
                refreshMask.run();
                err.setText("解锁密码错误，请重新输入");
            }
        };

        // 电视遥控器无法可靠唤起软键盘，使用屏幕键盘；包含数字与字母，支持任意密码。
        String[][] rows = {
                {"1", "2", "3", "4", "5", "6", "7"},
                {"8", "9", "0", "a", "b", "c", "d"},
                {"e", "f", "g", "h", "i", "j", "k"},
                {"l", "m", "n", "o", "p", "q", "r"},
                {"s", "t", "u", "v", "w", "x", "y"},
                {"z", "清空", "删除"}
        };
        LinearLayout pad = TvUi.vbox(this);
        pad.setGravity(Gravity.CENTER_HORIZONTAL);
        for (String[] rowKeys : rows) {
            LinearLayout row = TvUi.hbox(this);
            row.setGravity(Gravity.CENTER);
            for (final String k : rowKeys) {
                TextView b = TvUi.btn(this, k, false, v -> {
                    if ("清空".equals(k)) {
                        pw.setLength(0);
                    } else if ("删除".equals(k)) {
                        if (pw.length() > 0) pw.deleteCharAt(pw.length() - 1);
                    } else if (pw.length() < 64) {
                        pw.append(k);
                    }
                    err.setText("");
                    refreshMask.run();
                });
                int wide = k.length() > 1 ? TvUi.dp(128) : TvUi.dp(88);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(wide, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMargins(TvUi.dp(4), TvUi.dp(3), TvUi.dp(4), TvUi.dp(3));
                row.addView(b, lp);
            }
            panel.addView(row);
        }
        panel.addView(TvUi.vgap(this, 12));
        LinearLayout actions = TvUi.hbox(this);
        actions.setGravity(Gravity.CENTER);
        TextView unlock = TvUi.btn(this, "解锁", true, v -> doUnlock.run());
        unlock.setPadding(TvUi.dp(48), TvUi.dp(10), TvUi.dp(48), TvUi.dp(10));
        actions.addView(unlock);
        panel.addView(actions, TvUi.matchWrap());

        center.addView(panel);
        root.addView(TvUi.scroll(this, center), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        panel.post(() -> {
            View f = TvUi.firstFocusable(panel);
            if (f != null) f.requestFocus();
        });
    }

    /** Locks immediately (used by the 访问安全 settings card) and shows the lock screen. */
    @Override
    public void lockNow() {
        AppLock.setUnlocked(false);
        showAppLock();
    }

    private void applyIntentTab(Intent intent) {
        if (intent == null) return;
        if ("settings".equals(intent.getStringExtra("tab"))) {
            tabIndex = 3;
            pendingSettingsTab = intent.getStringExtra("pane");
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && "settings".equals(intent.getStringExtra("tab"))) {
            String pane = intent.getStringExtra("pane");
            if (mainShell != null) openSettings(pane);
            else {
                tabIndex = 3;
                pendingSettingsTab = pane;
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        TvUi.applyTheme();
        if (mainShell != null) {
            if (appliedThemeKey != null && !appliedThemeKey.equals(TvUi.themeKey())) {
                recreateForAppearance(tabIndex == 3 && settingsPane != null ? settingsPane.currentTab() : null);
                return;
            }
            if (tabIndex == 0 && discoverPane != null) discoverPane.onResume();
            else if (tabIndex == 1 && libraryPane != null) libraryPane.onResume();
            else if (tabIndex == 2 && searchPane != null) searchPane.onResume();
            else if (tabIndex == 3 && settingsPane != null) settingsPane.onResume();
            refreshChrome();
        } else if (qrToken != null && qrStatusView != null) {
            scheduleQrPoll();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(qrPollRunnable);
        if (discoverPane != null) discoverPane.onPause();
        if (libraryPane != null) libraryPane.onPause();
        if (settingsPane != null) settingsPane.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (settingsPane != null) settingsPane.onHidden();
        core.removeUiListener(uiListener);
        super.onDestroy();
    }

    private void onUiChanged() {
        if (mainShell != null) {
            if (appliedThemeKey != null && !appliedThemeKey.equals(TvUi.themeKey())) {
                recreateForAppearance(settingsPane != null && tabIndex == 3 ? settingsPane.currentTab() : null);
                return;
            }
            styleRail();
        }
    }

    /**
     * Rebuilds the whole TV shell after an appearance change (dark / light / accent / background /
     * liquid glass) and keeps the settings category the user was looking at.
     */
    public void recreateForAppearance(String pane) {
        Intent it = getIntent();
        if (it == null) {
            it = new Intent(this, TvMainActivity.class);
            setIntent(it);
        }
        if (pane != null && !pane.isEmpty()) {
            it.putExtra("tab", "settings");
            it.putExtra("pane", pane);
        } else {
            it.removeExtra("tab");
            it.removeExtra("pane");
        }
        recreate();
    }

    // ------------------------------------------------------------------
    // Boot / auth
    // ------------------------------------------------------------------
    /**
     * Drops every pane instance when the shell is rebuilt (theme change, mode switch, logout).
     * Pane views are still parented to the old content host; reusing them would throw on addView
     * or keep stale data from the previous runtime mode.
     */
    private void resetPanes() {
        if (settingsPane != null) {
            try {
                settingsPane.onHidden();
            } catch (RuntimeException ignored) {
            }
        }
        discoverPane = null;
        libraryPane = null;
        searchPane = null;
        settingsPane = null;
        currentPaneView = null;
    }

    public void bootFlow() {
        if (AppLock.isEnabled(this) && !AppLock.isUnlocked()) {
            showAppLock();
            return;
        }
        final int gen = ++bootGen;
        if (!core.api.hasModeChoice()) {
            showModeChooser();
            return;
        }
        if (core.isLocalMode()) {
            showLoading("正在加载本地独立模式…");
            core.async(() -> {
                core.refreshAuth();
                return core.refreshBoot();
            }, new Core.Cb<Models.Bootstrap>() {
                @Override
                public void ok(Models.Bootstrap b) {
                    if (gen != bootGen || isFinishing() || isDestroyed()) return;
                    showMain();
                }

                @Override
                public void fail(ApiException e) {
                    if (gen != bootGen || isFinishing() || isDestroyed()) return;
                    showMain();
                    Ui.toast(TvMainActivity.this, "本地模式加载失败：" + Ui.errText(e));
                }
            });
            return;
        }
        showLoading("正在连接服务器…");
        core.async(() -> {
            Models.AuthStatus st = core.refreshAuth();
            if (st == null || st.setupRequired || !st.configured) return st;
            if (st.authenticated) {
                core.ensureBoot();
                core.ensureMeta();
                try {
                    core.ensureLibStatus(true);
                } catch (ApiException ignored) {
                }
            }
            return st;
        }, new Core.Cb<Models.AuthStatus>() {
            @Override
            public void ok(Models.AuthStatus st) {
                if (gen != bootGen || isFinishing() || isDestroyed()) return;
                if (st != null && st.authenticated && core.user() != null) showMain();
                else if (st != null && (st.setupRequired || !st.configured)) showAuth(true);
                else showAuth(false);
            }

            @Override
            public void fail(ApiException e) {
                if (gen != bootGen || isFinishing() || isDestroyed()) return;
                showServerSetup(Ui.errText(e));
            }
        });
    }

    /** First-install choice on TV: connect to the Go server or run fully locally. */
    private void showModeChooser() {
        mainShell = null;
        resetPanes();
        resetAuthFlow();
        AppLock.cancelBiometric();
        root.removeAllViews();
        TvUi.applyTheme();
        TvUi.applyRootBg(root);
        LinearLayout center = TvUi.vbox(this);
        center.setGravity(Gravity.CENTER);
        LinearLayout panel = TvUi.card(this);
        panel.setPadding(TvUi.dp(30), TvUi.dp(26), TvUi.dp(30), TvUi.dp(24));
        panel.setLayoutParams(new LinearLayout.LayoutParams(Math.min((int) (TvUi.screenW() * 0.62f), TvUi.dp(660)), ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout head = TvUi.hbox(this);
        ImageView logo = new ImageView(this);
        logo.setImageResource(app.metastream.tv.R.drawable.ic_launcher);
        head.addView(logo, new LinearLayout.LayoutParams(TvUi.dp(56), TvUi.dp(56)));
        LinearLayout ht = TvUi.vbox(this);
        ht.setPadding(TvUi.dp(14), 0, 0, 0);
        ht.addView(TvUi.tv(this, "MetaStream TV", 28, TvUi.TEXT, true));
        ht.addView(TvUi.hint(this, "首次安装，请选择运行方式"));
        head.addView(ht);
        panel.addView(head);
        panel.addView(TvUi.vgap(this, 18));
        LinearLayout cards = TvModeCards.build(this, core.isLocalMode(), false, local -> {
            core.setLocalMode(local);
            if (local) bootFlow();
            else showServerSetup(null);
        });
        panel.addView(cards);
        center.addView(panel);
        root.addView(TvUi.scroll(this, center), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        View first = TvUi.firstFocusable(cards);
        if (first != null) first.post(first::requestFocus);
    }

    private void showLoading(String text) {
        mainShell = null;
        resetPanes();
        resetAuthFlow();
        root.removeAllViews();
        TvUi.applyTheme();
        TvUi.applyRootBg(root);
        LinearLayout box = TvUi.vbox(this);
        box.setGravity(Gravity.CENTER);
        ProgressBar pb = new ProgressBar(this);
        box.addView(pb);
        TextView t = TvUi.tv(this, text, 16, TvUi.MUTED, false);
        t.setPadding(0, TvUi.dp(16), 0, 0);
        box.addView(t);
        root.addView(box, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    public void openServerSetup() {
        showServerSetup(null);
    }

    private void showServerSetup(String error) {
        mainShell = null;
        resetPanes();
        resetAuthFlow();
        AppLock.cancelBiometric();
        root.removeAllViews();
        TvUi.applyTheme();
        TvUi.applyRootBg(root);
        LinearLayout center = TvUi.vbox(this);
        center.setGravity(Gravity.CENTER);
        LinearLayout panel = TvUi.card(this);
        panel.setPadding(TvUi.dp(30), TvUi.dp(26), TvUi.dp(30), TvUi.dp(24));
        panel.setLayoutParams(new LinearLayout.LayoutParams(Math.min((int) (TvUi.screenW() * 0.62f), TvUi.dp(660)), ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout head = TvUi.hbox(this);
        ImageView logo = new ImageView(this);
        logo.setImageResource(app.metastream.tv.R.drawable.ic_launcher);
        head.addView(logo, new LinearLayout.LayoutParams(TvUi.dp(56), TvUi.dp(56)));
        LinearLayout ht = TvUi.vbox(this);
        ht.setPadding(TvUi.dp(14), 0, 0, 0);
        ht.addView(TvUi.tv(this, "MetaStream TV", 28, TvUi.TEXT, true));
        ht.addView(TvUi.hint(this, "原生 Android TV 客户端 · 连接你的 MetaStream 媒体服务器"));
        head.addView(ht);
        panel.addView(head);
        panel.addView(TvUi.vgap(this, 18));
        panel.addView(TvUi.label(this, "服务器地址"));
        EditText et = TvUi.inputUri(this, "http://192.168.1.10:8080", core.api.hasSavedServer() ? core.api.getServer() : "");
        panel.addView(et);
        TextView hint = TvUi.hint(this, "请输入局域网或公网地址，例如 http://192.168.31.178:8080 或 https://media.example.com（自签名证书需开启下方开关）。电视需能访问该地址。");
        hint.setPadding(0, TvUi.dp(8), 0, TvUi.dp(4));
        panel.addView(hint);
        panel.addView(TvUi.switchChip(this, "信任自签名 HTTPS 证书", core.api.isInsecureTls(), true, v -> core.api.setInsecureTls(v)));
        if (error != null && !error.isEmpty()) {
            TextView err = TvUi.tv(this, error, 14, TvUi.DANGER, false);
            err.setPadding(0, TvUi.dp(4), 0, TvUi.dp(4));
            panel.addView(err);
        }
        panel.addView(TvUi.vgap(this, 10));
        LinearLayout actions = TvUi.hbox(this);
        TextView connect = TvUi.btn(this, "连接服务器", true, v -> {
            String raw = TvUi.str(et);
            if (raw.isEmpty()) {
                Ui.toast(this, "请输入服务器地址");
                return;
            }
            try {
                core.setServer(raw);
            } catch (IllegalArgumentException ex) {
                Ui.toast(this, ex.getMessage());
                return;
            }
            bootFlow();
        });
        actions.addView(connect, TvUi.wrapWrap());
        actions.addView(TvUi.gap(this, 10));
        actions.addView(TvUi.btn(this, "填入默认地址", false, v -> et.setText(BuildConfig.DEFAULT_SERVER)), TvUi.wrapWrap());
        panel.addView(actions);
        center.addView(panel);
        root.addView(TvUi.scroll(this, center), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        connect.post(connect::requestFocus);
    }

    private void showAuth(boolean setup) {
        mainShell = null;
        resetPanes();
        resetAuthFlow();
        AppLock.cancelBiometric();
        root.removeAllViews();
        TvUi.applyTheme();
        TvUi.applyRootBg(root);
        LinearLayout center = TvUi.vbox(this);
        center.setGravity(Gravity.CENTER);
        LinearLayout panel = TvUi.card(this);
        panel.setPadding(TvUi.dp(30), TvUi.dp(26), TvUi.dp(30), TvUi.dp(24));
        panel.setLayoutParams(new LinearLayout.LayoutParams(Math.min((int) (TvUi.screenW() * 0.55f), TvUi.dp(560)), ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout head = TvUi.hbox(this);
        ImageView logo = new ImageView(this);
        logo.setImageResource(app.metastream.tv.R.drawable.ic_launcher);
        head.addView(logo, new LinearLayout.LayoutParams(TvUi.dp(52), TvUi.dp(52)));
        LinearLayout ht = TvUi.vbox(this);
        ht.setPadding(TvUi.dp(12), 0, 0, 0);
        ht.addView(TvUi.tv(this, "MetaStream TV", 26, TvUi.TEXT, true));
        ht.addView(TvUi.hint(this, setup ? "首次使用，请创建管理员账号" : "登录以继续"));
        head.addView(ht);
        panel.addView(head);
        panel.addView(TvUi.vgap(this, 16));
        // --- account + password form ---
        LinearLayout formBox = TvUi.vbox(this);
        formBox.addView(TvUi.label(this, "用户名"));
        EditText user = TvUi.input(this, "用户名");
        formBox.addView(user);
        formBox.addView(TvUi.label(this, "密码"));
        EditText pass = TvUi.password(this, setup ? "密码（4–64 位）" : "密码", "");
        formBox.addView(pass);
        EditText pass2 = null;
        if (setup) {
            formBox.addView(TvUi.label(this, "确认密码"));
            pass2 = TvUi.password(this, "再次输入密码", "");
            formBox.addView(pass2);
        }
        TextView err = TvUi.tv(this, "", 14, TvUi.DANGER, false);
        err.setVisibility(View.GONE);
        err.setPadding(0, TvUi.dp(8), 0, 0);
        formBox.addView(err);
        formBox.addView(TvUi.vgap(this, 10));
        final EditText finalPass2 = pass2;
        final TextView go = TvUi.btn(this, setup ? "创建管理员并登录" : "登录", true, null);
        go.setOnClickListener(v -> {
            String u = TvUi.str(user);
            String p = TvUi.raw(pass);
            if (u.isEmpty() || p.isEmpty()) {
                err.setText("请填写用户名和密码");
                err.setVisibility(View.VISIBLE);
                return;
            }
            if (setup && finalPass2 != null && !p.equals(TvUi.raw(finalPass2))) {
                err.setText("两次输入的密码不一致");
                err.setVisibility(View.VISIBLE);
                return;
            }
            TvUi.enable(go, false);
            go.setText(setup ? "正在创建…" : "正在登录…");
            err.setVisibility(View.GONE);
            core.async(() -> setup ? core.setup(u, p) : core.login(u, p), new Core.Cb<Models.LoginResponse>() {
                @Override
                public void ok(Models.LoginResponse r) {
                    loadAfterLogin();
                }

                @Override
                public void fail(ApiException e) {
                    TvUi.enable(go, true);
                    go.setText(setup ? "创建管理员并登录" : "登录");
                    err.setText(Ui.errText(e));
                    err.setVisibility(View.VISIBLE);
                    go.requestFocus();
                }
            });
        });
        formBox.addView(go, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(formBox);
        // --- phone-scan QR login (only when an account already exists) ---
        final LinearLayout qrBox = TvUi.vbox(this);
        qrBox.setVisibility(View.GONE);
        qrBox.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout qrRow = TvUi.hbox(this);
        qrRow.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout qrFrame = new FrameLayout(this);
        qrFrame.setBackground(TvUi.round(0xFFFFFFFF, 0xFFD9E2EC, 10, 0));
        int qrPad = TvUi.dp(6);
        qrFrame.setPadding(qrPad, qrPad, qrPad, qrPad);
        final ImageView qrImage = new ImageView(this);
        qrImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrFrame.addView(qrImage, new FrameLayout.LayoutParams(TvUi.dp(122), TvUi.dp(122)));
        qrRow.addView(qrFrame);
        LinearLayout qrTexts = TvUi.vbox(this);
        qrTexts.setPadding(TvUi.dp(14), 0, 0, 0);
        qrTexts.addView(TvUi.tv(this, "手机扫码登录", 19, TvUi.TEXT, true));
        TextView qrHint = TvUi.hint(this, "1. 打开已登录的 MetaStream 手机 App\n2. 点击右上角「扫一扫」\n3. 扫描左侧二维码并在手机上确认");
        qrHint.setLineSpacing(0, 1.15f);
        qrHint.setPadding(0, TvUi.dp(4), 0, TvUi.dp(4));
        qrTexts.addView(qrHint);
        final TextView qrStatus = TvUi.tv(this, "", 13, TvUi.MUTED, false);
        qrStatus.setPadding(0, 0, 0, TvUi.dp(6));
        qrTexts.addView(qrStatus);
        final TextView refresh = TvUi.chipSmall(this, "刷新二维码", false, v -> { });
        refresh.setOnClickListener(v -> startQrLogin(qrImage, qrStatus));
        qrTexts.addView(refresh);
        qrRow.addView(qrTexts);
        qrBox.addView(qrRow);
        panel.addView(qrBox);
        if (!setup) {
            final TextView toggle = TvUi.btn(this, "手机 App 扫码登录", false, null);
            toggle.setOnClickListener(v -> {
                boolean toQr = formBox.getVisibility() == View.VISIBLE;
                formBox.setVisibility(toQr ? View.GONE : View.VISIBLE);
                qrBox.setVisibility(toQr ? View.VISIBLE : View.GONE);
                toggle.setText(toQr ? "使用账号密码登录" : "手机 App 扫码登录");
                err.setVisibility(View.GONE);
                if (toQr) {
                    startQrLogin(qrImage, qrStatus);
                    refresh.post(refresh::requestFocus);
                } else {
                    resetAuthFlow();
                    go.requestFocus();
                }
            });
            panel.addView(TvUi.vgap(this, 8));
            panel.addView(toggle, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        panel.addView(TvUi.vgap(this, 10));
        TextView serverBtn = TvUi.btn(this, "服务器：" + core.api.getServer() + " · 修改", false, v ->
                TvUi.prompt(this, "服务器地址", "http://192.168.1.10:8080", core.api.getServer(), false, val -> {
                    if (val == null || val.trim().isEmpty()) {
                        Ui.toast(this, "请输入服务器地址");
                        return;
                    }
                    try {
                        core.setServer(val.trim());
                        bootFlow();
                    } catch (IllegalArgumentException ex) {
                        Ui.toast(this, ex.getMessage());
                    }
                }));
        panel.addView(serverBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        center.addView(panel);
        root.addView(TvUi.scroll(this, center), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        (setup ? pass2 : pass).post((setup ? pass2 : pass)::requestFocus);
    }

    // ------------------------------------------------------------------
    // TV QR-code login (phone app scans the code shown on the TV)
    // ------------------------------------------------------------------
    private void resetAuthFlow() {
        authGeneration++;
        handler.removeCallbacks(qrPollRunnable);
        qrToken = null;
        qrStatusView = null;
    }

    private void startQrLogin(ImageView qrImage, TextView status) {
        resetAuthFlow();
        qrStatusView = status;
        qrImage.setImageDrawable(null);
        status.setTextColor(TvUi.MUTED);
        status.setText("正在生成二维码…");
        final int gen = authGeneration;
        core.async(() -> core.meta.qrLoginStart(), new Core.Cb<Models.QRLoginStart>() {
            @Override
            public void ok(Models.QRLoginStart r) {
                if (gen != authGeneration || mainShell != null) return;
                String token = r == null || r.token == null ? "" : r.token.trim();
                if (token.isEmpty()) {
                    status.setTextColor(TvUi.DANGER);
                    status.setText("生成二维码失败，请点击「刷新二维码」重试");
                    return;
                }
                String payload = r.payload == null || r.payload.isEmpty() ? QrLogin.payload(token) : r.payload;
                Bitmap bmp = QrCode.encode(payload, 480, 2);
                if (bmp == null) {
                    status.setTextColor(TvUi.DANGER);
                    status.setText("生成二维码失败，请点击「刷新二维码」重试");
                    return;
                }
                qrToken = token;
                qrImage.setImageBitmap(bmp);
                int secs = Math.max(3, r.expiresIn);
                status.setTextColor(TvUi.OK);
                status.setText("等待手机扫码确认…（" + secs + " 秒内有效）");
                scheduleQrPoll();
            }

            @Override
            public void fail(ApiException e) {
                if (gen != authGeneration || mainShell != null) return;
                status.setTextColor(TvUi.DANGER);
                status.setText("获取二维码失败：" + Ui.errText(e));
            }
        });
    }

    private void scheduleQrPoll() {
        handler.removeCallbacks(qrPollRunnable);
        if (qrToken != null && mainShell == null) handler.postDelayed(qrPollRunnable, 1500);
    }

    private void pollQrLogin() {
        final String token = qrToken;
        if (token == null || mainShell != null) return;
        final int gen = authGeneration;
        core.async(() -> core.meta.qrLoginStatus(token), new Core.Cb<Models.QRLoginStatus>() {
            @Override
            public void ok(Models.QRLoginStatus st) {
                if (gen != authGeneration || mainShell != null || !token.equals(qrToken)) return;
                String s = st == null || st.status == null ? "" : st.status;
                if ("approved".equals(s)) {
                    if (qrStatusView != null) {
                        qrStatusView.setTextColor(TvUi.OK);
                        qrStatusView.setText("手机已确认，正在登录…");
                    }
                    claimQrLogin(token, gen);
                } else if ("expired".equals(s)) {
                    qrToken = null;
                    if (qrStatusView != null) {
                        qrStatusView.setTextColor(TvUi.WARN);
                        qrStatusView.setText("二维码已过期，请点击「刷新二维码」重新获取");
                    }
                } else {
                    scheduleQrPoll();
                }
            }

            @Override
            public void fail(ApiException e) {
                if (gen != authGeneration || mainShell != null) return;
                scheduleQrPoll();
            }
        });
    }

    private void claimQrLogin(String token, int gen) {
        final TextView status = qrStatusView;
        core.async(() -> core.claimQrLogin(token), new Core.Cb<Models.LoginResponse>() {
            @Override
            public void ok(Models.LoginResponse r) {
                if (gen != authGeneration || mainShell != null) return;
                if (r != null && r.authenticated) {
                    resetAuthFlow();
                    loadAfterLogin();
                } else {
                    scheduleQrPoll();
                }
            }

            @Override
            public void fail(ApiException e) {
                if (gen != authGeneration || mainShell != null) return;
                qrToken = null;
                if (status != null) {
                    status.setTextColor(TvUi.DANGER);
                    status.setText("登录失败：" + Ui.errText(e) + "（点击「刷新二维码」重试）");
                }
            }
        });
    }

    private void loadAfterLogin() {
        showLoading("正在加载配置…");
        core.async(() -> {
            core.refreshBoot();
            core.ensureMeta();
            try {
                core.ensureLibStatus(true);
            } catch (ApiException ignored) {
            }
            return core.ensureBoot();
        }, new Core.Cb<Models.Bootstrap>() {
            @Override
            public void ok(Models.Bootstrap b) {
                showMain();
            }

            @Override
            public void fail(ApiException e) {
                showMain();
                Ui.toast(TvMainActivity.this, "加载配置失败：" + Ui.errText(e));
            }
        });
    }

    // ------------------------------------------------------------------
    // Main shell
    // ------------------------------------------------------------------
    private void showMain() {
        resetAuthFlow();
        resetPanes();
        root.removeAllViews();
        TvUi.applyTheme();
        TvUi.applyRootBg(root);
        LinearLayout shell = TvUi.hbox(this);
        shell.setBackgroundColor(TvUi.BG);
        // --- left rail ---
        boolean compact = TvUi.shortScreen();
        rail = TvUi.vbox(this);
        rail.setBackgroundColor(TvUi.BG2);
        rail.setPadding(TvUi.dp(compact ? 9 : 12), TvUi.dp(compact ? 8 : 18), TvUi.dp(compact ? 9 : 12), TvUi.dp(compact ? 8 : 14));
        LinearLayout brand = TvUi.hbox(this);
        brand.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(app.metastream.tv.R.drawable.ic_launcher);
        brand.addView(logo, new LinearLayout.LayoutParams(TvUi.dp(compact ? 26 : 38), TvUi.dp(compact ? 26 : 38)));
        LinearLayout bt = TvUi.vbox(this);
        bt.setPadding(TvUi.dp(compact ? 7 : 10), 0, 0, 0);
        TextView brandTitle = TvUi.tv(this, "MetaStream", compact ? 14 : 18, TvUi.TEXT, true);
        brandTitle.setSingleLine(true);
        if (compact) {
            brandTitle.setIncludeFontPadding(false);
            brandTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        }
        bt.addView(brandTitle);
        brand.addView(bt);
        rail.addView(brand);
        rail.addView(TvUi.vgap(this, compact ? 8 : 18));
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            LinearLayout item = TvUi.hbox(this);
            item.setFocusable(true);
            item.setClickable(true);
            int ip = compact ? 6 : 10;
            item.setPadding(TvUi.dp(ip), TvUi.dp(ip), TvUi.dp(ip), TvUi.dp(ip));
            View bar = new View(this);
            bar.setBackground(TvUi.round(TvUi.accent(), TvUi.accent(), 2, 0));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(TvUi.dp(4), TvUi.dp(compact ? 20 : 24));
            blp.rightMargin = TvUi.dp(compact ? 8 : 10);
            item.addView(bar, blp);
            ImageView ic = TvUi.icon(this, navIcons[i], TvUi.MUTED, compact ? 20 : 22);
            item.addView(ic);
            TextView lb = TvUi.tv(this, navLabels[i], compact ? 15 : 16, TvUi.MUTED, true);
            lb.setPadding(TvUi.dp(compact ? 9 : 12), 0, 0, 0);
            item.addView(lb);
            item.setBackground(TvUi.round(0x00000000, 0, 12, 0));
            item.setOnFocusChangeListener((v, has) -> {
                if (has) {
                    v.setBackground(TvUi.round(TvUi.PANEL2, TvUi.accent(), 12, 2));
                    TvUi.scale(v, 1.03f);
                } else {
                    v.setBackground(TvUi.round(0x00000000, 0, 12, 0));
                    TvUi.scale(v, 1f);
                }
                applyNavColors(idx, has);
            });
            item.setOnClickListener(v -> switchTab(idx));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp.bottomMargin = TvUi.dp(compact ? 3 : 6);
            rail.addView(item, ilp);
            navBtns[i] = item;
            navIconViews[i] = ic;
            navTextViews[i] = lb;
            navBars[i] = bar;
        }
        rail.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1f));
        railInfo = TvUi.tv(this, "", compact ? 10.5f : 11.5f, TvUi.MUTED, false);
        railInfo.setLineSpacing(0, compact ? 1.15f : 1.3f);
        railInfo.setPadding(TvUi.dp(6), 0, TvUi.dp(6), TvUi.dp(compact ? 3 : 6));
        rail.addView(railInfo, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView logoutBtn = TvUi.btn(this, "退出登录", false, v -> confirmLogout());
        logoutBtn.setTextSize(compact ? 12 : 13);
        logoutBtn.setMinHeight(TvUi.dp(compact ? 32 : 36));
        logoutBtn.setPadding(TvUi.dp(10), TvUi.dp(compact ? 4 : 6), TvUi.dp(10), TvUi.dp(compact ? 4 : 6));
        rail.addView(logoutBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        rail.setLayoutParams(new LinearLayout.LayoutParams(TvUi.dp(TvUi.railWidthDp()), ViewGroup.LayoutParams.MATCH_PARENT));
        shell.addView(rail);
        View railLine = new View(this);
        railLine.setBackgroundColor(TvUi.BORDER);
        shell.addView(railLine, new LinearLayout.LayoutParams(Math.max(1, TvUi.dp(1)), ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost = new FrameLayout(this);
        contentHost.setBackgroundColor(TvUi.BG);
        shell.addView(contentHost, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        root.addView(shell, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mainShell = shell;
        appliedThemeKey = TvUi.themeKey();
        currentPaneView = null;
        int desired = Math.max(0, Math.min(3, tabIndex));
        tabIndex = -1;
        refreshChrome();
        switchTab(desired);
    }

    private void applyNavColors(int idx, boolean focused) {
        boolean on = idx == tabIndex;
        int color = on ? TvUi.accent() : (focused ? TvUi.TEXT : TvUi.MUTED);
        if (navIconViews[idx] != null) navIconViews[idx].setColorFilter(color);
        if (navTextViews[idx] != null) navTextViews[idx].setTextColor(color);
        if (navBars[idx] != null) navBars[idx].setVisibility(on ? View.VISIBLE : View.INVISIBLE);
    }

    private void styleRail() {
        for (int i = 0; i < 4; i++) {
            if (navBtns[i] != null) applyNavColors(i, navBtns[i].isFocused());
        }
    }

    public void switchTab(int idx) {
        if (mainShell == null || contentHost == null) return;
        if (idx == tabIndex && currentPaneView != null) return;
        if (currentPaneView != null) {
            if (tabIndex == 0 && discoverPane != null) discoverPane.onHidden();
            else if (tabIndex == 1 && libraryPane != null) libraryPane.onHidden();
            else if (tabIndex == 2 && searchPane != null) searchPane.onHidden();
            else if (tabIndex == 3 && settingsPane != null) settingsPane.onHidden();
        }
        tabIndex = idx;
        View next;
        if (idx == 0) {
            if (discoverPane == null) discoverPane = new TvDiscoverPane(this, this);
            next = discoverPane.view();
            discoverPane.onShown();
        } else if (idx == 1) {
            if (libraryPane == null) libraryPane = new TvLibraryPane(this, this);
            next = libraryPane.view();
            libraryPane.onShown();
        } else if (idx == 2) {
            if (searchPane == null) searchPane = new TvSearchPane(this, this);
            next = searchPane.view();
            searchPane.onShown();
        } else {
            if (settingsPane == null) settingsPane = new TvSettingsPane(this, this);
            if (pendingSettingsTab != null) {
                settingsPane.selectTab(pendingSettingsTab);
                pendingSettingsTab = null;
            }
            next = settingsPane.view();
            settingsPane.onShown();
        }
        contentHost.removeAllViews();
        if (next.getParent() instanceof ViewGroup) ((ViewGroup) next.getParent()).removeView(next);
        contentHost.addView(next, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        currentPaneView = next;
        styleRail();
        next.post(() -> {
            if (idx == 0 && discoverPane != null) discoverPane.requestInitialFocus();
            else if (idx == 1 && libraryPane != null) libraryPane.requestInitialFocus();
            else if (idx == 2 && searchPane != null) searchPane.requestInitialFocus();
            else if (idx == 3 && settingsPane != null) settingsPane.requestInitialFocus();
        });
    }

    public void openSearch() {
        switchTab(2);
    }

    /** Called by panes/activities to jump directly into a settings category. */
    @Override
    public void openSettings(String pane) {
        if (mainShell == null) {
            pendingSettingsTab = pane;
            tabIndex = 3;
            return;
        }
        if (settingsPane == null) {
            settingsPane = new TvSettingsPane(this, this);
            // settingsPane will be attached on switchTab
        }
        pendingSettingsTab = pane;
        if (tabIndex == 3) {
            currentPaneView = null;
            switchTab(3);
        } else {
            switchTab(3);
        }
    }

    @Override
    public void refreshChrome() {
        if (railInfo == null) return;
        Models.UserView u = core.user();
        String role = u == null ? "" : " · " + u.username + "（" + Fmt.roleLabel(u.role) + "）";
        String server = core.isLocalMode() ? "本地独立模式" : core.api.getServer().replaceFirst("^https?://", "");
        railInfo.setText(server + (core.isLocalMode() ? "" : role) + "\n" + (core.boot != null ? "v" + core.boot.version : ""));
    }

    @Override
    public void toast(String msg) {
        if (msg != null) Ui.toast(this, msg);
    }

    @Override
    public boolean isAdmin() {
        return core.isAdmin();
    }

    @Override
    public void openDetail(String source, String type, String id) {
        Intent it = new Intent(this, TvDetailActivity.class);
        it.putExtra("source", source);
        it.putExtra("type", type);
        it.putExtra("id", id);
        startActivity(it);
    }

    @Override
    public void play(String id) {
        if (id == null || id.isEmpty()) return;
        if (!core.canPlay()) {
            Ui.toast(this, "当前账号没有播放权限");
            return;
        }
        Intent it = new Intent(this, TvPlayerActivity.class);
        it.putExtra("id", id);
        startActivity(it);
    }

    @Override
    public void logout() {
        doLogout();
    }

    private void confirmLogout() {
        TvUi.confirm(this, "退出登录", "确定要退出当前账号吗？", "退出登录", this::doLogout);
    }

    private void doLogout() {
        core.async(() -> {
            try {
                core.logout();
            } catch (ApiException ignored) {
            }
            return true;
        }, new Core.Cb<Boolean>() {
            @Override
            public void ok(Boolean x) {
                resetPanes();
                showAuth(false);
                Ui.toast(TvMainActivity.this, "已退出登录");
            }

            @Override
            public void fail(ApiException e) {
                showAuth(false);
            }
        });
    }

    @Override
    public void reconnect() {
        bootFlow();
    }

    public void pickBackgroundImage() {
        if (imagePicker != null) {
            try {
                imagePicker.launch(new String[]{"image/*"});
            } catch (RuntimeException e) {
                Ui.toast(this, "当前设备没有可用的文件选择器，可改用图片链接设置背景");
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getKeyCode() == KeyEvent.KEYCODE_MENU && mainShell != null) {
            if (settingsPane != null && tabIndex == 3) {
                settingsPane.onHidden();
            }
            return super.dispatchKeyEvent(event);
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onStart() {
        super.onStart();
        requestFocusWindow();
    }

    private void requestFocusWindow() {
        Window w = getWindow();
        if (w != null) w.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }
}
