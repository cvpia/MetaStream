package app.metastream.mobile;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;
import app.metastream.core.ApiException;
import app.metastream.core.AppLock;
import app.metastream.core.Core;
import app.metastream.core.Fmt;
import app.metastream.core.Models;
import app.metastream.core.R;
import app.metastream.core.Ui;

/** Single-activity shell: server setup / login / main tabs (发现, 影视库, 设置 + 搜索). */
public class MainActivity extends AppCompatActivity implements Host {
    private Core core;
    private FrameLayout root;
    private View mainShell;
    private LinearLayout topbar;
    private FrameLayout content;
    private LinearLayout bottomNav;
    private final int[] navIcons = {R.drawable.ic_compass, R.drawable.ic_library, R.drawable.ic_settings};
    private final String[] navLabels = {"发现", "影视库", "设置"};
    private final ImageView[] navIconViews = new ImageView[3];
    private final TextView[] navTextViews = new TextView[3];
    private int topInset = 0;
    private int bottomInset = 0;
    private int leftInset = 0;
    private int rightInset = 0;
    private int tabIndex = 0;
    private boolean searchOpen = false;
    private boolean authScreenVisible = false;
    private boolean loadingVisible = false;
    private int bootGen = 0;
    private final Runnable uiListener = this::onUiChanged;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        core = Core.get();
        core.addUiListener(uiListener);
        core.api.setOnUnauthorized(() -> core.main(() -> {
            if (mainShell != null) {
                mainShell = null;
                authScreenVisible = false;
                core.resetSession();
                showAuth(false);
                Ui.toast(this, "登录已失效，请重新登录");
            }
        }));
        root = new FrameLayout(this);
        setContentView(root);
        Widgets.applyRootBg(root);
        // Edge-to-edge: the shell itself runs to the very bottom of the screen; only the top bar
        // and the bottom nav consume the system-bar insets (so the nav bar background fills the
        // gesture area instead of leaving a gap under it).
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets b = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            topInset = b.top;
            bottomInset = b.bottom;
            leftInset = b.left;
            rightInset = b.right;
            applyInsetsToScreens();
            return insets;
        });
        ViewCompat.requestApplyInsets(root);
        applyIntentTab(getIntent());
        if (AppLock.isEnabled(this) && !AppLock.isUnlocked()) showAppLock();
        else bootFlow();
    }

    /** Device-local launch lock: password only (no biometric prompt). */
    private TextView lockErrorTv;

    private void showAppLock() {
        loadingVisible = false;
        authScreenVisible = true;
        mainShell = null;
        purgeFragments();
        root.removeAllViews();
        Widgets.applyRootBg(root);
        applySystemBars();
        LinearLayout box = Widgets.vbox(this);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = Widgets.dp(24);
        box.setPadding(pad, Widgets.dp(78), pad, pad);

        FrameLayout badge = new FrameLayout(this);
        badge.setBackground(Ui.circle(Ui.alpha(Widgets.accent(), 0.16f)));
        ImageView logo = new ImageView(this);
        logo.setImageResource(app.metastream.mobile.R.drawable.ic_launcher);
        FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(Widgets.dp(46), Widgets.dp(46), Gravity.CENTER);
        badge.addView(logo, llp);
        LinearLayout.LayoutParams blp0 = new LinearLayout.LayoutParams(Widgets.dp(82), Widgets.dp(82));
        box.addView(badge, blp0);

        TextView title = Widgets.tv(this, "MetaStream", 24, Widgets.text(), true);
        title.setPadding(0, Widgets.dp(16), 0, Widgets.dp(4));
        title.setGravity(Gravity.CENTER);
        box.addView(title);
        TextView sub = Widgets.tv(this, "应用已锁定，请输入解锁密码", 13.5f, Widgets.muted(), false);
        sub.setGravity(Gravity.CENTER);
        box.addView(sub);

        LinearLayout card = Widgets.card(this);
        Widgets.marginTop(card, 24);
        card.setPadding(Widgets.dp(18), Widgets.dp(18), Widgets.dp(18), Widgets.dp(18));
        card.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout row = Widgets.hbox(this);
        row.setBackground(Ui.roundRectStroke(this, Widgets.panel2(), Widgets.border(), 12, 1));
        row.setPadding(Widgets.dp(12), Widgets.dp(4), Widgets.dp(6), Widgets.dp(4));
        final EditText et = Widgets.password(this, "输入解锁密码", "");
        et.setBackground(null);
        et.setTextSize(16);
        et.setSingleLine(true);
        et.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        et.setPadding(Widgets.dp(2), Widgets.dp(10), Widgets.dp(2), Widgets.dp(10));
        row.addView(et, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView toggle = Widgets.tv(this, "显示", 13, Widgets.accent(), true);
        toggle.setPadding(Widgets.dp(10), Widgets.dp(8), Widgets.dp(10), Widgets.dp(8));
        toggle.setOnClickListener(v -> {
            boolean hidden = et.getTransformationMethod() != null;
            et.setTransformationMethod(hidden ? null : android.text.method.PasswordTransformationMethod.getInstance());
            toggle.setText(hidden ? "隐藏" : "显示");
            et.setSelection(et.getText() == null ? 0 : et.getText().length());
        });
        row.addView(toggle);
        row.setOnClickListener(v -> {
            et.requestFocus();
            showKeyboard(et);
        });
        card.addView(row);

        lockErrorTv = Widgets.tv(this, "", 12.5f, Widgets.DANGER, false);
        lockErrorTv.setVisibility(View.GONE);
        lockErrorTv.setPadding(Widgets.dp(2), Widgets.dp(8), 0, 0);
        card.addView(lockErrorTv);

        et.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                if (lockErrorTv != null && lockErrorTv.getVisibility() == View.VISIBLE) {
                    lockErrorTv.setVisibility(View.GONE);
                }
            }
        });
        et.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                tryUnlock(et);
                return true;
            }
            return false;
        });
        et.setOnClickListener(v -> {
            et.requestFocus();
            showKeyboard(et);
        });

        com.google.android.material.button.MaterialButton unlockBtn = Widgets.btn(this, "解锁", true, v -> tryUnlock(et));
        unlockBtn.setTextSize(15);
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Widgets.dp(46));
        ulp.topMargin = Widgets.dp(16);
        card.addView(unlockBtn, ulp);
        box.addView(card);

        TextView foot = Widgets.hint(this, "解锁密码只保存在本机。忘记密码可在系统设置中清除本应用数据（会同时清除本地配置与媒体库）。");
        foot.setGravity(Gravity.CENTER);
        foot.setPadding(Widgets.dp(6), Widgets.dp(14), Widgets.dp(6), 0);
        box.addView(foot);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.addView(box);
        root.addView(sv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        et.postDelayed(() -> {
            if (isFinishing() || isDestroyed()) return;
            et.requestFocus();
            showKeyboard(et);
        }, 260);
    }

    private void showKeyboard(EditText et) {
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(et, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        } catch (Throwable ignored) {
        }
    }

    private void tryUnlock(EditText et) {
        String pw = Ui.raw(et);
        if (pw.isEmpty()) {
            if (lockErrorTv != null) {
                lockErrorTv.setText("请输入解锁密码");
                lockErrorTv.setVisibility(View.VISIBLE);
            }
            et.requestFocus();
            showKeyboard(et);
            return;
        }
        if (AppLock.verify(this, pw)) {
            AppLock.setUnlocked(true);
            bootFlow();
        } else {
            if (lockErrorTv != null) {
                lockErrorTv.setText("解锁密码错误，请重新输入");
                lockErrorTv.setVisibility(View.VISIBLE);
            }
            et.setText("");
            et.requestFocus();
            showKeyboard(et);
        }
    }

    /** Locks immediately (used by the 访问安全 settings card) and shows the lock screen. */
    public void lockNow() {
        AppLock.setUnlocked(false);
        showAppLock();
    }

    private void applyInsetsToScreens() {
        if (root == null) return;
        if (mainShell != null && topbar != null && bottomNav != null) {
            root.setPadding(0, 0, 0, 0);
            topbar.setPadding(Widgets.dp(16), topInset + Widgets.dp(8), Widgets.dp(10), Widgets.dp(6));
            bottomNav.setPadding(leftInset, Widgets.dp(6), rightInset, bottomInset + Widgets.dp(6));
        } else {
            root.setPadding(leftInset, topInset, rightInset, bottomInset);
        }
    }

    private void applyIntentTab(Intent intent) {
        if (intent != null && "settings".equals(intent.getStringExtra("tab"))) tabIndex = 2;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && "settings".equals(intent.getStringExtra("tab"))) {
            if (mainShell != null) switchTab(2);
            else tabIndex = 2;
        }
    }

    @Override
    protected void onDestroy() {
        core.removeUiListener(uiListener);
        super.onDestroy();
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

    /** Removes all tab/search fragments so a rebuilt shell never reuses views bound to the old container. */
    private boolean purgeFragments() {
        try {
            FragmentManager fm = getSupportFragmentManager();
            FragmentTransaction tx = fm.beginTransaction();
            boolean any = false;
            for (String tag : new String[]{"discover", "library", "settings", "search"}) {
                Fragment f = fm.findFragmentByTag(tag);
                if (f != null) { tx.remove(f); any = true; }
            }
            if (any) tx.commitNowAllowingStateLoss();
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /** Theme / accent / background / glass changed: rebuild the shell and all tab fragments so
     *  every baked colour (cards, chips, headers) picks up the new skin immediately. */
    private void onUiChanged() {
        if (isFinishing() || isDestroyed()) return;
        applySystemBars();
        if (mainShell == null) return;
        int desired = Math.max(0, tabIndex);
        boolean wasSearch = searchOpen;
        if (!purgeFragments()) return;
        tabIndex = desired;
        searchOpen = false;
        showMain();
        if (wasSearch) openSearch();
    }

    // ------------------------------------------------------------------
    // Entry flow
    // ------------------------------------------------------------------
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
                    Ui.toast(MainActivity.this, "本地模式加载失败：" + Ui.errText(e));
                }
            });
            return;
        }
        if (mainShell == null) showLoading("正在连接服务器…");
        core.async(() -> {
            Models.AuthStatus st = core.refreshAuth();
            if (st == null || st.setupRequired || !st.configured) return st;
            if (st.authenticated) {
                core.ensureBoot();
                core.ensureMeta();
                try {
                    core.ensureLibStatus(false);
                } catch (ApiException ignored) {
                }
            }
            return st;
        }, new Core.Cb<Models.AuthStatus>() {
            @Override
            public void ok(Models.AuthStatus st) {
                if (gen != bootGen || isFinishing() || isDestroyed()) return;
                if (st != null && st.authenticated) {
                    showMain();
                } else if (st != null && (st.setupRequired || !st.configured)) {
                    showAuth(true);
                } else {
                    showAuth(false);
                }
            }

            @Override
            public void fail(ApiException e) {
                if (gen != bootGen || isFinishing() || isDestroyed()) return;
                showServerSetup(Ui.errText(e));
            }
        });
    }

    /** First-install choice: connect to this project's Go server, or run fully locally. */
    private void showModeChooser() {
        loadingVisible = false;
        authScreenVisible = true;
        mainShell = null;
        purgeFragments();
        root.removeAllViews();
        applyInsetsToScreens();
        Widgets.applyRootBg(root);
        applySystemBars();
        LinearLayout box = Widgets.vbox(this);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = Widgets.dp(22);
        box.setPadding(pad, Widgets.dp(40), pad, pad);
        ImageView logo = new ImageView(this);
        logo.setImageResource(app.metastream.mobile.R.drawable.ic_launcher);
        box.addView(logo, new LinearLayout.LayoutParams(Widgets.dp(68), Widgets.dp(68)));
        TextView title = Widgets.tv(this, "MetaStream", 24, Widgets.text(), true);
        title.setPadding(0, Widgets.dp(10), 0, Widgets.dp(4));
        box.addView(title);
        box.addView(Widgets.tv(this, "首次安装，请选择运行方式", 13.5f, Widgets.muted(), false));

        box.addView(ModeCards.build(this, core.isLocalMode(), false, local -> {
            core.setLocalMode(local);
            if (local) bootFlow();
            else showServerSetup(null);
        }));
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.addView(box);
        root.addView(sv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void showLoading(String text) {
        authScreenVisible = false;
        loadingVisible = true;
        mainShell = null;
        purgeFragments();
        root.removeAllViews();
        applyInsetsToScreens();
        Widgets.applyRootBg(root);
        LinearLayout box = Widgets.vbox(this);
        box.setGravity(Gravity.CENTER);
        android.widget.ProgressBar pb = new android.widget.ProgressBar(this);
        box.addView(pb);
        TextView t = Widgets.tv(this, text, 14, Widgets.muted(), false);
        LinearLayout.LayoutParams lp = Widgets.wrapWrap();
        lp.topMargin = Widgets.dp(14);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        t.setLayoutParams(lp);
        box.addView(t);
        root.addView(box, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    public void openServerSetup() {
        showServerSetup(null);
    }

    private void showServerSetup(String error) {
        loadingVisible = false;
        authScreenVisible = true;
        mainShell = null;
        purgeFragments();
        root.removeAllViews();
        applyInsetsToScreens();
        Widgets.applyRootBg(root);
        applySystemBars();
        LinearLayout box = Widgets.vbox(this);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = Widgets.dp(24);
        box.setPadding(pad, Widgets.dp(48), pad, pad);
        ImageView logo = new ImageView(this);
        logo.setImageResource(app.metastream.mobile.R.drawable.ic_launcher);
        box.addView(logo, new LinearLayout.LayoutParams(Widgets.dp(72), Widgets.dp(72)));
        TextView title = Widgets.tv(this, "MetaStream", 24, Widgets.text(), true);
        title.setPadding(0, Widgets.dp(10), 0, Widgets.dp(4));
        box.addView(title);
        TextView sub = Widgets.tv(this, "连接你的 MetaStream 媒体服务器", 13, Widgets.muted(), false);
        box.addView(sub);
        LinearLayout card = Widgets.card(this);
        Widgets.marginTop(card, 20);
        card.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(Widgets.label(this, "服务器地址"));
        EditText et = Widgets.input(this, "http://192.168.1.10:8080", core.api.hasSavedServer() ? core.api.getServer() : "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        card.addView(et);
        TextView hint = Widgets.hint(this, "请输入局域网或公网地址，例如 http://192.168.31.178:8080 或 https://media.example.com（自签名证书需开启下方开关）。手机需能访问该地址。");
        hint.setPadding(0, Widgets.dp(8), 0, Widgets.dp(8));
        card.addView(hint);
        card.addView(Widgets.switchRow(this, "信任自签名 HTTPS 证书",
                "服务器使用自签名证书 / 私有 CA 时开启（跳过证书校验，仅建议用于自建服务器与可信网络）",
                core.api.isInsecureTls(), v -> core.api.setInsecureTls(v)));
        if (error != null && !error.isEmpty()) {
            TextView err = Widgets.tv(this, error, 12.5f, Widgets.DANGER, false);
            err.setPadding(0, 0, 0, Widgets.dp(8));
            card.addView(err);
        }
        card.addView(Widgets.btn(this, "连接服务器", true, v -> {
            String raw = Ui.str(et);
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
        }));
        box.addView(card);
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.addView(box);
        root.addView(sv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void showAuth(boolean setup) {
        loadingVisible = false;
        authScreenVisible = true;
        mainShell = null;
        purgeFragments();
        root.removeAllViews();
        applyInsetsToScreens();
        Widgets.applyRootBg(root);
        applySystemBars();
        LinearLayout box = Widgets.vbox(this);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = Widgets.dp(24);
        box.setPadding(pad, Widgets.dp(52), pad, pad);
        ImageView logo = new ImageView(this);
        logo.setImageResource(app.metastream.mobile.R.drawable.ic_launcher);
        box.addView(logo, new LinearLayout.LayoutParams(Widgets.dp(68), Widgets.dp(68)));
        TextView title = Widgets.tv(this, "MetaStream", 24, Widgets.text(), true);
        title.setPadding(0, Widgets.dp(10), 0, Widgets.dp(2));
        box.addView(title);
        TextView sub = Widgets.tv(this, setup ? "首次使用，请创建管理员账号" : "登录以继续", 13, Widgets.muted(), false);
        box.addView(sub);
        LinearLayout card = Widgets.card(this);
        Widgets.marginTop(card, 18);
        card.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(Widgets.label(this, "用户名"));
        EditText user = Widgets.input(this, "用户名", "");
        card.addView(user);
        card.addView(Widgets.spacer(this, 8));
        card.addView(Widgets.label(this, "密码"));
        EditText pass = Widgets.password(this, "密码（4–64 位）", "");
        card.addView(pass);
        EditText pass2 = null;
        if (setup) {
            card.addView(Widgets.spacer(this, 8));
            card.addView(Widgets.label(this, "确认密码"));
            pass2 = Widgets.password(this, "再次输入密码", "");
            card.addView(pass2);
        }
        TextView err = Widgets.tv(this, "", 12.5f, Widgets.DANGER, false);
        err.setVisibility(View.GONE);
        err.setPadding(0, Widgets.dp(8), 0, 0);
        card.addView(err);
        card.addView(Widgets.spacer(this, 10));
        EditText finalPass2 = pass2;
        com.google.android.material.button.MaterialButton go = Widgets.btn(this, setup ? "创建管理员并登录" : "登录", true, null);
        go.setOnClickListener(v -> {
            String u = Ui.str(user);
            String p = Ui.raw(pass);
            if (u.isEmpty() || p.isEmpty()) {
                err.setText("请填写用户名和密码");
                err.setVisibility(View.VISIBLE);
                return;
            }
            if (setup && finalPass2 != null && !p.equals(Ui.raw(finalPass2))) {
                err.setText("两次输入的密码不一致");
                err.setVisibility(View.VISIBLE);
                return;
            }
            go.setEnabled(false);
            go.setText(setup ? "正在创建…" : "正在登录…");
            err.setVisibility(View.GONE);
            core.async(() -> setup ? core.setup(u, p) : core.login(u, p), new Core.Cb<Models.LoginResponse>() {
                @Override
                public void ok(Models.LoginResponse r) {
                    loadAfterLogin();
                }

                @Override
                public void fail(ApiException e) {
                    go.setEnabled(true);
                    go.setText(setup ? "创建管理员并登录" : "登录");
                    err.setText(Ui.errText(e));
                    err.setVisibility(View.VISIBLE);
                }
            });
        });
        card.addView(go);
        box.addView(card);
        TextView serverBtn = Widgets.tv(this, "服务器：" + core.api.getServer() + " · 点击修改", 12.5f, Widgets.accent(), true);
        serverBtn.setPadding(Widgets.dp(8), Widgets.dp(14), Widgets.dp(8), Widgets.dp(8));
        serverBtn.setOnClickListener(v -> showServerDialog());
        box.addView(serverBtn);
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.addView(box);
        root.addView(sv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    public void showServerDialog() {
        LinearLayout box = Widgets.vbox(this);
        int pad = Widgets.dp(20);
        box.setPadding(pad, Widgets.dp(8), pad, 0);
        EditText et = Widgets.input(this, "http://192.168.1.10:8080", core.api.getServer(), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        box.addView(et);
        new AlertDialog.Builder(this).setTitle("服务器地址").setView(box).setNegativeButton("取消", null)
                .setPositiveButton("保存", (d, w) -> {
                    try {
                        core.setServer(Ui.str(et));
                        bootFlow();
                    } catch (IllegalArgumentException ex) {
                        Ui.toast(this, ex.getMessage());
                    }
                }).show();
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
                Ui.toast(MainActivity.this, "加载配置失败：" + Ui.errText(e));
            }
        });
    }

    // ------------------------------------------------------------------
    // Main shell
    // ------------------------------------------------------------------
    private void showMain() {
        loadingVisible = false;
        authScreenVisible = false;
        purgeFragments();
        root.removeAllViews();
        Widgets.applyRootBg(root);
        applySystemBars();
        LinearLayout shell = Widgets.vbox(this);
        shell.setBackgroundColor(Widgets.bg());
        topbar = Widgets.hbox(this);
        topbar.setPadding(Widgets.dp(16), Widgets.dp(8), Widgets.dp(10), Widgets.dp(6));
        topbar.setBackgroundColor(Widgets.barBg());
        TextView t1 = Widgets.tv(this, "MetaStream", 21, Widgets.text(), true);
        topbar.addView(t1, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView scanBtn = Widgets.tapIcon(this, R.drawable.ic_scan, Widgets.text(), 24, 10);
        scanBtn.setContentDescription("扫一扫");
        scanBtn.setOnClickListener(v -> openScanner());
        topbar.addView(scanBtn);
        ImageView searchBtn = Widgets.tapIcon(this, R.drawable.ic_search, Widgets.text(), 26, 10);
        searchBtn.setOnClickListener(v -> openSearch());
        topbar.addView(searchBtn);
        shell.addView(topbar);
        View topLine = new View(this);
        topLine.setBackgroundColor(Widgets.border());
        shell.addView(topLine, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Widgets.dp(1))));
        content = new FrameLayout(this);
        content.setId(R.id.content);
        shell.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        bottomNav = Widgets.hbox(this);
        bottomNav.setBackgroundColor(Widgets.panel());
        bottomNav.setElevation(Widgets.glass() ? Widgets.dp(6) : 0);
        bottomNav.setPadding(0, Widgets.dp(6), 0, Widgets.dp(6));
        View navLine = new View(this);
        navLine.setBackgroundColor(Widgets.border());
        shell.addView(navLine, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Widgets.dp(1))));
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            LinearLayout item = Widgets.vbox(this);
            item.setGravity(Gravity.CENTER);
            item.setPadding(0, Widgets.dp(4), 0, Widgets.dp(4));
            ImageView ic = Widgets.icon(this, navIcons[i], Widgets.muted(), 24);
            TextView lb = Widgets.tv(this, navLabels[i], 11, Widgets.muted(), false);
            lb.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Widgets.dp(24), Widgets.dp(24));
            ilp.gravity = Gravity.CENTER_HORIZONTAL;
            item.addView(ic, ilp);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.gravity = Gravity.CENTER_HORIZONTAL;
            llp.topMargin = Widgets.dp(3);
            item.addView(lb, llp);
            item.setOnClickListener(v -> switchTab(idx));
            bottomNav.addView(item, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            navIconViews[i] = ic;
            navTextViews[i] = lb;
        }
        shell.addView(bottomNav, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(shell, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mainShell = shell;
        applyInsetsToScreens();
        searchOpen = false;
        int desired = Math.max(0, tabIndex);
        tabIndex = -1;
        switchTab(desired);
    }

    public String serverLine() {
        Models.UserView u = core.user();
        String role = u == null ? "" : Fmt.roleLabel(u.role);
        return core.api.getServer().replaceFirst("^https?://", "") + (role.isEmpty() ? "" : " · " + u.username + "（" + role + "）");
    }

    public void refreshTopbar() {
        // The title bar is intentionally minimal now (no server address / user line).
    }

    public void switchTab(int idx) {
        if (mainShell == null) return;
        if (idx == tabIndex && !searchOpen) return;
        if (searchOpen) {
            searchOpen = false;
            Fragment f = getSupportFragmentManager().findFragmentByTag("search");
            if (f != null) getSupportFragmentManager().beginTransaction().remove(f).commitAllowingStateLoss();
        }
        tabIndex = idx;
        for (int i = 0; i < 3; i++) {
            boolean on = i == idx;
            navIconViews[i].setColorFilter(on ? Widgets.accent() : Widgets.muted());
            navTextViews[i].setTextColor(on ? Widgets.accent() : Widgets.muted());
            navTextViews[i].setTypeface(null, on ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        }
        FragmentManager fm = getSupportFragmentManager();
        FragmentTransaction tx = fm.beginTransaction();
        String[] tags = {"discover", "library", "settings"};
        for (String tag : tags) {
            Fragment f = fm.findFragmentByTag(tag);
            if (f != null) tx.hide(f);
        }
        String tag = tags[idx];
        Fragment target = fm.findFragmentByTag(tag);
        boolean stale = target != null && (target.getView() == null || target.getView().getParent() != content);
        if (target == null || stale) {
            if (target != null) tx.remove(target);
            if (idx == 0) target = new DiscoverFragment();
            else if (idx == 1) target = new LibraryFragment();
            else target = new SettingsFragment();
            tx.add(R.id.content, target, tag);
        } else {
            tx.show(target);
        }
        tx.commitAllowingStateLoss();
    }

    @Override
    public void openSearch() {
        if (mainShell == null) return;
        if (searchOpen && getSupportFragmentManager().findFragmentByTag("search") != null) return;
        searchOpen = true;
        FragmentManager fm = getSupportFragmentManager();
        FragmentTransaction tx = fm.beginTransaction();
        for (String tag : new String[]{"discover", "library", "settings"}) {
            Fragment f = fm.findFragmentByTag(tag);
            if (f != null) tx.hide(f);
        }
        Fragment existing = fm.findFragmentByTag("search");
        if (existing != null) tx.remove(existing);
        tx.add(R.id.content, new SearchFragment(), "search");
        tx.commitAllowingStateLoss();
    }

    @Override
    public void closeSearch() {
        if (!searchOpen) return;
        searchOpen = false;
        Fragment f = getSupportFragmentManager().findFragmentByTag("search");
        if (f != null) getSupportFragmentManager().beginTransaction().remove(f).commitAllowingStateLoss();
        FragmentManager fm = getSupportFragmentManager();
        String[] tags = {"discover", "library", "settings"};
        Fragment cur = fm.findFragmentByTag(tags[Math.max(0, tabIndex)]);
        if (cur != null) fm.beginTransaction().show(cur).commitAllowingStateLoss();
    }

    @Override
    public void openDetail(String source, String type, String id) {
        Intent it = new Intent(this, DetailActivity.class);
        it.putExtra("source", source);
        it.putExtra("type", type);
        it.putExtra("id", id);
        startActivity(it);
    }

    @Override
    public boolean isAdmin() {
        return core.isAdmin();
    }

    /** Opens the QR scanner to authorize a TV login with this account. */
    public void openScanner() {
        try {
            startActivity(new Intent(this, ScanActivity.class));
        } catch (RuntimeException e) {
            Ui.toast(this, "无法打开扫码：" + e.getMessage());
        }
    }

    public void doLogout() {
        core.async(() -> {
            try {
                core.logout();
            } catch (ApiException ignored) {
            }
            return true;
        }, new Core.Cb<Boolean>() {
            @Override
            public void ok(Boolean v) {
                showAuth(false);
                Ui.toast(MainActivity.this, "已退出登录");
            }

            @Override
            public void fail(ApiException e) {
                showAuth(false);
            }
        });
    }

    @Override
    public void onBackPressed() {
        if (mainShell == null) {
            super.onBackPressed();
            return;
        }
        if (searchOpen) {
            closeSearch();
            return;
        }
        Fragment f = getSupportFragmentManager().findFragmentByTag("settings");
        if (tabIndex == 2 && f instanceof SettingsFragment && ((SettingsFragment) f).handleBack()) return;
        if (tabIndex != 0) {
            switchTab(0);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applySystemBars();
        if (mainShell != null) refreshTopbar();
    }

    public static void play(Context ctx, String id) {
        Intent it = new Intent(ctx, PlayerActivity.class);
        it.putExtra("id", id);
        ctx.startActivity(it);
    }
}
