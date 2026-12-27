package app.metastream.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Base64;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.URLUtil;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/**
 * MetaStream Android 壳：把服务器的手机版（/m）或 TV 版（/tv）装进 WebView。
 * 首次启动填写服务器地址；支持全屏视频、返回键历史、控制台调试、截图保存到相册。
 */
public class MainActivity extends Activity {
    private static final String PREFS = "metastream";
    private static final String KEY_SERVER = "server";
    /** 构建时写入：mobile（手机 /m）或 tv（电视 /tv） */
    private static final String APP_MODE = "mobile";
    /** 构建时写入的电脑局域网地址，可在应用内修改 */
    private static final String DEFAULT_SERVER = "http://192.168.31.178:8080";
    /** USB 调试时通过 adb reverse tcp:8080 tcp:8080 走这条通道 */
    private static final String FALLBACK_SERVER = "http://127.0.0.1:8080";

    private static final int BG = 0xFF0B0F14;
    private static final int PANEL = 0xFF141B24;
    private static final int BORDER = 0xFF2A3342;
    private static final int TEXT = 0xFFE6EDF3;
    private static final int MUTED = 0xFF8B98AB;
    private static final int ACCENT = 0xFF00C8A0;
    private static final int ACCENT_INK = 0xFF06231D;

    private FrameLayout root;
    private WebView web;
    private View setupView, errorView, loadingView;
    private TextView loadingText;
    private String base = "";
    private boolean fallbackTried = false;

    private View customView;
    private WebChromeClient.CustomViewCallback customViewCb;
    private FrameLayout fullscreenWrap;
    /** 状态栏 / 导航栏颜色，由网页按当前主题调用 setSystemBars 同步 */
    private int barColor = BG;
    private boolean barDarkIcons = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window w = getWindow();
        root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        setContentView(root);
        updateSystemUi();

        String saved = prefs().getString(KEY_SERVER, "");
        if (TextUtils.isEmpty(saved)) showSetup(DEFAULT_SERVER);
        else loadServer(saved, false);
    }

    /* ---------------- 服务器地址与页面加载 ---------------- */

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private void loadServer(String url, boolean isFallback) {
        base = url;
        fallbackTried = isFallback;
        detach(errorView);
        detach(setupView);
        ensureWeb();
        web.setVisibility(View.VISIBLE);
        showLoading("正在连接 " + url + " …");
        web.loadUrl(url + (isTvApp() ? "/tv" : "/m"));
    }

    private boolean isTvApp() {
        return "tv".equals(APP_MODE);
    }

    private void onLoadFail(String reason) {
        if (!fallbackTried && !FALLBACK_SERVER.equals(base)) {
            loadServer(FALLBACK_SERVER, true);
            return;
        }
        hideLoading();
        if (web != null) web.setVisibility(View.GONE);
        // 回退地址也失败时，错误页展示并保留用户保存的服务器地址，便于直接重试 / 修改
        String saved = prefs().getString(KEY_SERVER, "");
        if (fallbackTried && !TextUtils.isEmpty(saved) && !saved.equals(base)) base = saved;
        showError(reason);
    }

    private void ensureWeb() {
        if (web != null) return;
        WebView.setWebContentsDebuggingEnabled(true);
        web = new WebView(this);
        web.setBackgroundColor(BG);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setLongClickable(false);
        web.setHapticFeedbackEnabled(false);
        web.setFocusable(true);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setJavaScriptCanOpenWindowsAutomatically(true);

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        web.addJavascriptInterface(new SaveBridge(), "MSApp");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                return handleUrl(req.getUrl() == null ? null : req.getUrl().toString());
            }

            @Override
            @SuppressWarnings("deprecation")
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                return handleUrl(url);
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                if (url != null && url.startsWith(base)) hideLoading();
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
                if (req != null && req.isForMainFrame()) {
                    onLoadFail(err == null || err.getDescription() == null ? "网络错误" : String.valueOf(err.getDescription()));
                }
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                customView = view;
                customViewCb = callback;
                if (fullscreenWrap == null) {
                    fullscreenWrap = new FrameLayout(MainActivity.this);
                    fullscreenWrap.setBackgroundColor(Color.BLACK);
                }
                fullscreenWrap.removeAllViews();
                fullscreenWrap.addView(view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                if (fullscreenWrap.getParent() == root) root.removeView(fullscreenWrap);
                root.addView(fullscreenWrap, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                web.setVisibility(View.GONE);
                fullscreenWrap.setKeepScreenOn(true);
                updateSystemUi();
            }

            @Override
            public void onHideCustomView() {
                exitCustomView();
            }
        });

        web.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent, String contentDisposition, String mimetype, long contentLength) {
                if (url == null || url.startsWith("blob:") || url.startsWith("data:")) {
                    toast("该文件请在电脑浏览器中保存");
                    return;
                }
                try {
                    String fn = URLUtil.guessFileName(url, contentDisposition, mimetype);
                    DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
                    r.setTitle(fn);
                    r.setMimeType(mimetype);
                    r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                    r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fn);
                    ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(r);
                    toast("开始下载：" + fn);
                } catch (Exception e) {
                    toast("下载失败：" + e.getMessage());
                }
            }
        });

        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private boolean handleUrl(String url) {
        if (url == null) return false;
        if (url.startsWith("http://") || url.startsWith("https://")) return false;
        try {
            if (url.startsWith("intent://") || url.startsWith("intent:")) {
                startActivity(Intent.parseUri(url, Intent.URI_INTENT_SCHEME));
            } else {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            }
        } catch (Exception ignored) {
        }
        return true;
    }

    /* ---------------- 全屏视频 ---------------- */

    private void updateSystemUi() {
        Window w = getWindow();
        View decor = w.getDecorView();
        if (customView != null) {
            w.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
            return;
        }
        w.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        int vis = View.SYSTEM_UI_FLAG_VISIBLE;
        if (barDarkIcons) {
            vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26) vis |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        decor.setSystemUiVisibility(vis);
        w.setStatusBarColor(barColor);
        w.setNavigationBarColor(barColor);
    }

    private void exitCustomView() {
        if (customView == null) return;
        if (fullscreenWrap != null) {
            fullscreenWrap.removeAllViews();
            fullscreenWrap.setKeepScreenOn(false);
            if (fullscreenWrap.getParent() == root) root.removeView(fullscreenWrap);
        }
        customView = null;
        updateSystemUi();
        if (web != null) web.setVisibility(View.VISIBLE);
        if (customViewCb != null) {
            try {
                customViewCb.onCustomViewHidden();
            } catch (Exception ignored) {
            }
            customViewCb = null;
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) updateSystemUi();
    }

    /* ---------------- 生命周期与返回键 ---------------- */

    @Override
    protected void onPause() {
        super.onPause();
        if (web != null) {
            web.evaluateJavascript("(function(){try{var v=document.querySelectorAll('video');for(var i=0;i<v.length;i++){if(!v[i].paused)v[i].pause();}}catch(e){}})()", null);
            web.onPause();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateSystemUi();
        if (web != null) {
            web.resumeTimers();
            web.onResume();
        }
    }

    @Override
    protected void onDestroy() {
        exitCustomView();
        if (web != null) {
            root.removeView(web);
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    /** TV 遥控器返回键和部分媒体键默认由 Activity 吞掉，这里转成网页键盘事件交给 tv.js 处理。 */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (isTvApp() && web != null && web.getVisibility() == View.VISIBLE && customView == null
                && (setupView == null || setupView.getParent() == null)
                && (errorView == null || errorView.getParent() == null)) {
            String key = tvRemoteKey(event.getKeyCode());
            if (key != null) {
                if (event.getAction() == KeyEvent.ACTION_UP && event.getRepeatCount() == 0) {
                    String js = "(function(){var e=new KeyboardEvent('keydown',{key:'" + key
                            + "',bubbles:true,cancelable:true});try{Object.defineProperty(e,'keyCode',{value:"
                            + event.getKeyCode() + "});}catch(x){}window.dispatchEvent(e);})()";
                    web.evaluateJavascript(js, null);
                }
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private String tvRemoteKey(int code) {
        switch (code) {
            case 4: case 461: case 10009: return "Escape";          // 返回键
            case 85: case 179: case 415: return "MediaPlayPause";  // 播放/暂停
            case 417: case 228: case 90: return "MediaFastForward";
            case 412: case 227: case 89: return "MediaRewind";
            case 409: case 87: case 427: return "MediaTrackNext";
            case 413: case 88: return "MediaTrackPrevious";
            case 82: case 93: return "ContextMenu";                // 菜单键
            default: return null;
        }
    }

    @Override
    public void onBackPressed() {
        if (customView != null) {
            exitCustomView();
            return;
        }
        if (isTvApp() && web != null && web.getVisibility() == View.VISIBLE
                && (setupView == null || setupView.getParent() == null)
                && (errorView == null || errorView.getParent() == null)) {
            web.evaluateJavascript("(function(){window.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',bubbles:true,cancelable:true}));})()", null);
            return;
        }
        if (setupView != null && setupView.getParent() == root) {
            new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("MetaStream")
                    .setMessage("还没有连接服务器，退出应用？")
                    .setPositiveButton("退出", (d, w) -> finish())
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        if (errorView != null && errorView.getParent() == root) {
            String saved = prefs().getString(KEY_SERVER, "");
            if (!TextUtils.isEmpty(saved) && !saved.equals(base)) loadServer(saved, false);
            else showSetup(base);
            return;
        }
        if (web != null && web.getVisibility() == View.VISIBLE && web.canGoBack()) {
            web.goBack();
            return;
        }
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("MetaStream")
                .setItems(new String[]{"刷新页面", "修改服务器地址", "退出应用"}, (d, which) -> {
                    if (which == 0) {
                        if (web != null) web.reload();
                    } else if (which == 1) {
                        showSetup(base);
                    } else {
                        finish();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /* ---------------- 首次启动：服务器地址设置 ---------------- */

    private void showSetup(String prefill) {
        resetBars();
        detach(setupView);
        detach(errorView);
        hideLoading();

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(28), dp(28), dp(28), dp(28));
        box.setLayoutParams(new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scroll.addView(box);

        TextView brand = new TextView(this);
        brand.setText("M");
        brand.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        brand.setTypeface(Typeface.DEFAULT_BOLD);
        brand.setTextColor(ACCENT_INK);
        brand.setGravity(Gravity.CENTER);
        brand.setBackground(roundRect(ACCENT, 0, 18));
        LinearLayout.LayoutParams brandLp = new LinearLayout.LayoutParams(dp(62), dp(62));
        brandLp.gravity = Gravity.CENTER_HORIZONTAL;
        box.addView(brand, brandLp);

        TextView title = new TextView(this);
        title.setText(isTvApp() ? "MetaStream TV" : "MetaStream");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(TEXT);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.topMargin = dp(18);
        box.addView(title, titleLp);

        TextView sub = new TextView(this);
        sub.setText("连接你的 MetaStream 服务器");
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        sub.setTextColor(MUTED);
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(6);
        box.addView(sub, subLp);

        TextView label = new TextView(this);
        label.setText("服务器地址");
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        label.setTextColor(MUTED);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        labelLp.topMargin = dp(34);
        labelLp.leftMargin = dp(2);
        box.addView(label, labelLp);

        final EditText input = new EditText(this);
        input.setText(prefill == null ? "" : prefill);
        input.setHint("http://192.168.31.178:8080");
        input.setTextColor(TEXT);
        input.setHintTextColor(0xFF5B6678);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        input.setTypeface(Typeface.MONOSPACE);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setImeOptions(EditorInfo.IME_ACTION_GO);
        input.setBackground(roundRect(PANEL, BORDER, 12));
        input.setPadding(dp(14), dp(13), dp(14), dp(13));
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        inputLp.topMargin = dp(8);
        box.addView(input, inputLp);

        Button btn = new Button(this);
        btn.setText("连接并进入");
        btn.setAllCaps(false);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setTextColor(ACCENT_INK);
        btn.setBackground(roundRect(ACCENT, 0, 12));
        btn.setStateListAnimator(null);
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        btnLp.topMargin = dp(16);
        box.addView(btn, btnLp);

        TextView tip = new TextView(this);
        tip.setText("手机与电脑连同一个 Wi-Fi，填电脑的局域网地址（一般形如 http://192.168.x.x:8080）。\n用 USB 连接并开启调试时，也可填 http://127.0.0.1:8080（需在电脑执行 adb reverse tcp:8080 tcp:8080）。\n进入后也可在「系统设置 → 服务器地址」里随时更换。");
        tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tip.setTextColor(MUTED);
        tip.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tipLp.topMargin = dp(20);
        box.addView(tip, tipLp);

        Runnable go = new Runnable() {
            @Override
            public void run() {
                String u = normalize(input.getText() == null ? "" : input.getText().toString());
                if (u == null) {
                    toast("请输入正确的服务器地址，例如 http://192.168.31.178:8080");
                    return;
                }
                prefs().edit().putString(KEY_SERVER, u).apply();
                hideKeyboard(input);
                loadServer(u, false);
            }
        };
        btn.setOnClickListener(v -> go.run());
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                go.run();
                return true;
            }
            return false;
        });

        setupView = scroll;
        root.addView(scroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        input.requestFocus();
        if (!isTvApp()) {
            input.postDelayed(() -> {
                try {
                    InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                    if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
                } catch (Exception ignored) {
                }
            }, 350);
        }
    }

    private String normalize(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) return null;
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://" + s;
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        try {
            Uri u = Uri.parse(s);
            if (u.getHost() == null || u.getHost().isEmpty()) return null;
            if (u.getPort() <= 0 && "http".equals(u.getScheme())) {
                // 没写端口时按 MetaStream 默认的 8080
                String path = u.getPath();
                return "http://" + u.getHost() + ":8080" + (path == null || "/".equals(path) ? "" : path);
            }
            return s;
        } catch (Exception e) {
            return null;
        }
    }

    /* ---------------- 加载中 / 错误页 ---------------- */

    private void showLoading(String text) {
        if (loadingView == null) {
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setGravity(Gravity.CENTER);
            box.setBackgroundColor(BG);
            ProgressBar pb = new ProgressBar(this);
            pb.setIndeterminate(true);
            pb.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(ACCENT));
            box.addView(pb, new LinearLayout.LayoutParams(dp(38), dp(38)));
            loadingText = new TextView(this);
            loadingText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            loadingText.setTextColor(MUTED);
            loadingText.setGravity(Gravity.CENTER);
            loadingText.setPadding(dp(24), dp(14), dp(24), 0);
            box.addView(loadingText, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            loadingView = box;
        }
        loadingText.setText(text);
        if (loadingView.getParent() != root) {
            root.addView(loadingView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        loadingView.setVisibility(View.VISIBLE);
        loadingView.bringToFront();
    }

    private void hideLoading() {
        if (loadingView != null) loadingView.setVisibility(View.GONE);
    }

    private void showError(String detail) {
        resetBars();
        detach(errorView);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(28), dp(28), dp(28), dp(28));
        box.setLayoutParams(new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scroll.addView(box);

        TextView t = new TextView(this);
        t.setText("无法连接到服务器");
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(TEXT);
        box.addView(t);

        TextView addr = new TextView(this);
        addr.setText(base + "\n" + (detail == null ? "" : detail));
        addr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        addr.setTextColor(MUTED);
        addr.setTypeface(Typeface.MONOSPACE);
        addr.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams addrLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        addrLp.topMargin = dp(10);
        box.addView(addr, addrLp);

        TextView tips = new TextView(this);
        tips.setText("请检查：\n1. 电脑上的 meta.exe 正在运行\n2. 手机与电脑在同一个 Wi-Fi 下\n3. 电脑防火墙放行 8080 端口（或服务以 :8080 监听）\n4. 电脑 IP 变了的话，在「修改地址」里改成新地址");
        tips.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tips.setTextColor(MUTED);
        tips.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams tipsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tipsLp.topMargin = dp(18);
        box.addView(tips, tipsLp);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(22);
        box.addView(row, rowLp);

        Button retry = new Button(this);
        retry.setText("重试");
        retry.setAllCaps(false);
        retry.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        retry.setTypeface(Typeface.DEFAULT_BOLD);
        retry.setTextColor(ACCENT_INK);
        retry.setBackground(roundRect(ACCENT, 0, 12));
        retry.setStateListAnimator(null);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        rlp.rightMargin = dp(6);
        row.addView(retry, rlp);
        retry.setOnClickListener(v -> loadServer(base, fallbackTried));

        Button edit = new Button(this);
        edit.setText("修改地址");
        edit.setAllCaps(false);
        edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        edit.setTextColor(TEXT);
        edit.setBackground(roundRect(PANEL, BORDER, 12));
        edit.setStateListAnimator(null);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        elp.leftMargin = dp(6);
        row.addView(edit, elp);
        edit.setOnClickListener(v -> showSetup(base));

        errorView = scroll;
        root.addView(scroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /* ---------------- 截图保存（JS 桥） ---------------- */

    private class SaveBridge {
        @JavascriptInterface
        public void saveImage(final String name, final String base64) {
            runOnUiThread(() -> {
                try {
                    String where = saveImageFile(name, base64);
                    toast("截图已保存到" + where);
                } catch (Exception e) {
                    toast("截图保存失败：" + e.getMessage());
                }
            });
        }

        @JavascriptInterface
        public void toastMsg(final String msg) {
            runOnUiThread(() -> toast(msg));
        }

        /** 网页按当前主题背景色同步状态栏 / 导航栏：color 为 #rrggbb，darkIcons 表示浅色背景需用深色图标 */
        @JavascriptInterface
        public void setSystemBars(final String color, final boolean darkIcons) {
            runOnUiThread(() -> {
                try {
                    barColor = Color.parseColor(color);
                    barDarkIcons = darkIcons;
                    updateSystemUi();
                } catch (Exception ignored) {
                }
            });
        }

        /** 当前连接的服务器地址（供「系统设置 → 服务器地址」展示） */
        @JavascriptInterface
        public String getServer() {
            String s = base;
            if (TextUtils.isEmpty(s)) s = prefs().getString(KEY_SERVER, DEFAULT_SERVER);
            return s;
        }

        /** 构建时写入的默认服务器地址（供「填入默认地址」使用） */
        @JavascriptInterface
        public String getDefaultServer() {
            return DEFAULT_SERVER;
        }

        @JavascriptInterface
        public boolean isTv() {
            return MainActivity.this.isTvApp();
        }

        /** TV 版根页面按返回时退出 App，而不是退回桌面网页版 */
        @JavascriptInterface
        public void finishApp() {
            runOnUiThread(() -> finish());
        }

        /**
         * 修改服务器地址：校验并规范化后保存，然后立即重新加载新地址。
         * 在桥线程同步校验，失败返回 false 让网页提示；校验通过再切回主线程加载页面。
         */
        @JavascriptInterface
        public boolean setServer(final String raw) {
            final String u = normalize(raw);
            if (u == null) return false;
            prefs().edit().putString(KEY_SERVER, u).apply();
            runOnUiThread(() -> loadServer(u, false));
            return true;
        }
    }

    private String saveImageFile(String name, String b64) throws Exception {
        if (TextUtils.isEmpty(b64)) throw new Exception("空图片数据");
        byte[] data = Base64.decode(b64, Base64.DEFAULT);
        String safe = TextUtils.isEmpty(name) ? ("MetaStream_" + System.currentTimeMillis() + ".jpg") : name.replaceAll("[\\\\/:*?\"<>|]", "_");
        String lower = safe.toLowerCase();
        if (!lower.endsWith(".jpg") && !lower.endsWith(".jpeg") && !lower.endsWith(".png")) safe += ".jpg";
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Images.Media.DISPLAY_NAME, safe);
            cv.put(MediaStore.Images.Media.MIME_TYPE, safe.toLowerCase().endsWith(".png") ? "image/png" : "image/jpeg");
            cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/MetaStream");
            cv.put(MediaStore.Images.Media.IS_PENDING, 1);
            ContentResolver cr = getContentResolver();
            Uri uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new Exception("无法创建相册文件");
            try (OutputStream os = cr.openOutputStream(uri)) {
                if (os == null) throw new Exception("无法写入相册文件");
                os.write(data);
            }
            cv.clear();
            cv.put(MediaStore.Images.Media.IS_PENDING, 0);
            cr.update(uri, cv, null, null);
            return "相册 / Pictures/MetaStream";
        }
        File dir = getExternalFilesDir(Environment.DIRECTORY_PICTURES);
        if (dir == null) dir = getFilesDir();
        if (!dir.exists()) dir.mkdirs();
        File f = new File(dir, safe);
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(data);
        }
        return f.getAbsolutePath();
    }

    /* ---------------- 小工具 ---------------- */

    /** 原生深色页面（设置 / 错误页）固定用深色栏，进入网页后由 setSystemBars 接管 */
    private void resetBars() {
        barColor = BG;
        barDarkIcons = false;
        updateSystemUi();
    }

    private int dp(float v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    private GradientDrawable roundRect(int fill, int stroke, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (stroke != 0) g.setStroke(dp(1), stroke);
        return g;
    }

    private void detach(View v) {
        if (v != null && v.getParent() == root) root.removeView(v);
    }

    private void hideKeyboard(View v) {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
        } catch (Exception ignored) {
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
