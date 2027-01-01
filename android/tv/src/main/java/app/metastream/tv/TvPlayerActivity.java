package app.metastream.tv;

import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import app.metastream.core.ApiClient;
import app.metastream.core.ApiException;
import app.metastream.core.Core;
import app.metastream.core.Fmt;
import app.metastream.core.Models;
import app.metastream.core.PlayerController;
import app.metastream.core.PlayerPrefs;
import app.metastream.core.PlayerView;
import app.metastream.core.R;
import app.metastream.core.SubtitleCtl;
import app.metastream.core.Ui;
import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Native Android TV player: FSPlayer (ijkplayer + FFmpeg 8, MediaCodec hardware decoding,
 * Blu-ray ISO / BDMV, ASS/PGS subtitles), D-pad OSD with step seeking,
 * hardware media keys, episodes / versions picker, subtitle panel (embedded / OpenSubtitles / URL / local),
 * settings panel, fatal recovery / ISO cache overlays, next-episode countdown, screenshots and remote help.
 */
public class TvPlayerActivity extends AppCompatActivity {
    private Core core;
    private String currentId;
    private PlayerController controller;
    private boolean alive = true;
    private final Handler handler = new Handler(Looper.getMainLooper());

    // surfaces
    private FrameLayout root;
    private PlayerView playerView;
    private TextView subtitleOverlay;
    private FrameLayout.LayoutParams subLp;
    private LinearLayout topBar;
    private LinearLayout bottomBar;
    private LinearLayout btnBox;
    private TextView tvToast;
    private TextView titleTv;
    private TextView stateTv;
    private TextView curTimeTv;
    private TextView totalTimeTv;
    private SeekBar seekBar;
    private OsdButton btnPrev, btnPlay, btnNext, btnRate, btnQuality, btnAudio, btnSubs, btnPick, btnInfo, btnSettings, btnExit;

    /**
     * Remote-friendly icon button used by the player OSD, mirroring the phone player's icon bar:
     * 28dp vector icon + short caption (current value for rate / quality) with an accent focus ring.
     */
    private class OsdButton {
        final LinearLayout box;
        final ImageView icon;
        final TextView label;
        boolean on;
        boolean enabled = true;

        OsdButton(int resId, String text, Runnable action) {
            box = TvUi.vbox(TvPlayerActivity.this);
            box.setGravity(Gravity.CENTER_HORIZONTAL);
            box.setFocusable(true);
            box.setClickable(true);
            box.setPadding(TvUi.dp(11), TvUi.dp(6), TvUi.dp(11), TvUi.dp(5));
            icon = new ImageView(TvPlayerActivity.this);
            icon.setImageResource(resId);
            box.addView(icon, new LinearLayout.LayoutParams(TvUi.dp(28), TvUi.dp(28)));
            label = new TextView(TvPlayerActivity.this);
            label.setText(text);
            label.setTextSize(10.5f);
            label.setSingleLine(true);
            label.setGravity(Gravity.CENTER);
            label.setPadding(0, TvUi.dp(3), 0, 0);
            box.addView(label);
            box.setOnFocusChangeListener((v, has) -> {
                styleOsd(this, has);
                TvUi.scale(v, has ? 1.10f : 1f);
            });
            box.setOnClickListener(v -> action.run());
            LinearLayout.LayoutParams lp = TvUi.wrapWrap();
            lp.rightMargin = TvUi.dp(3);
            box.setLayoutParams(lp);
            styleOsd(this, false);
        }

        void setIcon(int res) {
            if (resId != res) {
                resId = res;
                icon.setImageResource(res);
            }
        }

        int resId;

        void setLabel(String s) {
            if (s != null && !s.equals(label.getText().toString())) label.setText(s);
        }

        void setActive(boolean active) {
            if (on == active) return;
            on = active;
            styleOsd(this, box.isFocused());
        }

        void setEnabled(boolean e) {
            enabled = e;
            box.setEnabled(e);
            box.setFocusable(e);
            box.setAlpha(e ? 1f : 0.32f);
        }
    }

    private void styleOsd(OsdButton b, boolean focused) {
        int fill = b.on ? Ui.alpha(TvUi.accent(), focused ? 0.34f : 0.20f) : (focused ? TvUi.PANEL2 : 0x33000000);
        int stroke = focused ? 0xFFFFFFFF : (b.on ? TvUi.accent() : 0x33FFFFFF);
        b.box.setBackground(TvUi.round(fill, stroke, 14, focused ? 2.5f : (b.on ? 1.5f : 0)));
        b.icon.setColorFilter(b.on ? TvUi.accent() : 0xFFFFFFFF);
        b.label.setTextColor(b.on ? TvUi.accent() : (focused ? 0xFFFFFFFF : 0xCCFFFFFF));
    }
    private FrameLayout bufferLayer;
    private ProgressBar bufferPb;
    private TextView bufferTitle;
    private TextView bufferDesc;
    private FrameLayout blockLayer;
    private LinearLayout blockBody;
    private ProgressBar isoBar;
    private TextView isoText;
    private FrameLayout nextOverlay;

    // drawer (settings / pick / subs)
    private FrameLayout drawerScrim;
    private LinearLayout drawerPanel;
    private LinearLayout drawerBody;
    private ScrollView drawerScroll;
    private TextView drawerTitle;
    private TextView drawerClose;
    private String drawerType = "";

    // playback state
    private Models.PlayInfo info;
    private String stateKind = "";
    private String stateMode = "";
    private String stateLabel = "";
    private double posNow = 0;
    private double durNow = 0;
    private boolean playingNow = false;
    private boolean seeking = false;
    private boolean osdVisible = false;
    private boolean osdAutoShown = false;
    private boolean wasPlayingBeforePause = false;
    private String blockMode = null; // null | "fatal" | "iso"
    private float zoomNow = 1f;
    private int videoW = 16, videoH = 9;
    private int consumedDownKey = 0;

    // next episode countdown
    private Runnable countdownRun;
    private int countdownLeft = 0;
    private Models.Episode countdownEp;
    private boolean countdownAuto = false;
    private TextView countdownTv;

    // subtitles state
    private Boolean subKeyConfigured = null;
    private List<Models.SubResult> subResults = null;
    // server-extracted embedded subtitle tracks: null = not started, FALSE = loading, TRUE = loaded
    private Boolean srvSubTracksLoaded = null;
    private List<Models.SubTrack> srvSubTracks = null;
    private int srvExtractingIdx = -1;
    private String subMessage = "";
    private boolean subSearching = false;
    private String subQuery = "";
    private String subLang = "";
    private String subMode = "";
    private String subUrl = "";
    private boolean subAutoTried = false;

    // pick playlist
    private List<Models.LibCard> playlist = null;
    private boolean playlistLoading = false;

    private androidx.activity.result.ActivityResultLauncher<String[]> docPicker;

    private final Runnable toastHide = () -> {
        if (tvToast != null) tvToast.setVisibility(View.GONE);
    };

    private final Runnable hideOsdRun = new Runnable() {
        @Override
        public void run() {
            if (!osdVisible || blockMode != null || drawerScrim != null) return;
            if (nextOverlay != null && nextOverlay.getVisibility() == View.VISIBLE) return;
            if (controller == null || !controller.isPlaying()) return;
            if (seekBar != null && seekBar.isFocused()) {
                handler.postDelayed(this, 2500);
                return;
            }
            hideOsd();
        }
    };

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        core = Core.get();
        currentId = getIntent().getStringExtra("id");
        if (currentId == null || currentId.isEmpty()) {
            finish();
            return;
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Ui.enterImmersive(this);
        TvUi.applyDarkPalette();
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        setContentView(root);
        buildUi();
        docPicker = registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.OpenDocument(), uri -> {
            if (uri != null) importSubUri(uri);
        });
        startItem(currentId);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (wasPlayingBeforePause && controller != null) {
            wasPlayingBeforePause = false;
            controller.play();
            syncPlayState();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (controller != null) {
            wasPlayingBeforePause = controller.isPlaying();
            controller.pause();
            controller.onHostPause();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (controller != null) controller.onHostStop();
    }

    @Override
    protected void onDestroy() {
        alive = false;
        handler.removeCallbacksAndMessages(null);
        if (controller != null) {
            controller.setListener(null);
            controller.destroy();
            controller = null;
        }
        super.onDestroy();
    }

    private static boolean isEmpty(String s) {
        return s == null || s.trim().isEmpty();
    }

    static boolean isMediaKey(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_MEDIA_STOP:
                return true;
            default:
                return false;
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        final int code = event.getKeyCode();
        if (isMediaKey(code)) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) handleMediaKey(code);
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            consumedDownKey = 0;
            if (code == KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event);
            if (drawerScrim != null || blockMode != null || nextOverlay.getVisibility() == View.VISIBLE) {
                return super.dispatchKeyEvent(event);
            }
            if (osdVisible) {
                handler.removeCallbacks(hideOsdRun);
                handler.postDelayed(hideOsdRun, 7000);
            }
            if (code == KeyEvent.KEYCODE_MENU) {
                consumedDownKey = code;
                if (osdVisible) hideOsd();
                else showOsd();
                return true;
            }
            if (code == KeyEvent.KEYCODE_INFO) {
                consumedDownKey = code;
                openDrawer("info");
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (!osdVisible) {
                    consumedDownKey = code;
                    showOsd();
                    return true;
                }
                if (seekBar.isFocused()) {
                    consumedDownKey = code;
                    togglePlay();
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                int dir = code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
                if (!osdVisible || seekBar.isFocused()) {
                    consumedDownKey = code;
                    stepSeek(dir);
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (!osdVisible) {
                    consumedDownKey = code;
                    showOsd();
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP) {
                if (!osdVisible) {
                    consumedDownKey = code;
                    openDrawer("settings");
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }
            return super.dispatchKeyEvent(event);
        }
        if (event.getAction() == KeyEvent.ACTION_UP && code == consumedDownKey) {
            consumedDownKey = 0;
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        if (drawerScrim != null) {
            closeDrawer();
            return;
        }
        if (blockMode != null) {
            confirmExit();
            return;
        }
        if (nextOverlay.getVisibility() == View.VISIBLE) {
            cancelCountdown();
            hideNextOverlay();
            return;
        }
        if (osdVisible) {
            hideOsd();
            return;
        }
        confirmExit();
    }

    private void confirmExit() {
        Dialog dlg = TvUi.confirm(this, "退出播放", "确定要退出播放吗？", "退出播放", () -> finish());
        dlg.setOnDismissListener(d -> root.post(this::refocusTop));
    }

    private void handleMediaKey(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                if (controller != null) {
                    controller.play();
                    syncPlayState();
                }
                break;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (controller != null) {
                    controller.pause();
                    syncPlayState();
                }
                break;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                togglePlay();
                break;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                stepSeek(1);
                break;
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                stepSeek(-1);
                break;
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                nextEpisodeAction();
                break;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                prevEpisode();
                break;
            case KeyEvent.KEYCODE_MEDIA_STOP:
                confirmExit();
                break;
            default:
                break;
        }
    }

    private void togglePlay() {
        if (controller == null) return;
        controller.toggle();
        syncPlayState();
        handler.removeCallbacks(hideOsdRun);
        handler.postDelayed(hideOsdRun, 4000);
    }

    private void syncPlayState() {
        if (controller == null) return;
        playingNow = controller.isPlaying();
        if (btnPlay != null) {
            btnPlay.setIcon(playingNow ? R.drawable.ic_pause : R.drawable.ic_play);
            btnPlay.setLabel(playingNow ? "暂停" : "播放");
        }
    }

    private double pendingSeekTarget;
    private int pendingSeekDir;
    private int seekBurst;
    private long lastSeekInputAt;
    private final Runnable commitSeek = new Runnable() {
        @Override
        public void run() {
            if (controller != null && pendingSeekDir != 0) controller.seekTo(pendingSeekTarget);
            pendingSeekDir = 0;
            seekBurst = 0;
        }
    };

    private void stepSeek(int dir) {
        if (controller == null || info == null || blockMode != null) return;
        if (!controller.started()) return;
        long now = SystemClock.elapsedRealtime();
        if (pendingSeekDir != dir || now - lastSeekInputAt > 1200) {
            pendingSeekTarget = controller.displayTime();
            seekBurst = 0;
        }
        pendingSeekDir = dir;
        lastSeekInputAt = now;
        seekBurst++;
        int configured = controller.prefs().seekStep();
        int step = seekBurst >= 6 ? Math.max(60, configured) : seekBurst >= 3 ? Math.max(30, configured) : configured;
        double target = pendingSeekTarget + dir * step;
        if (durNow > 0) target = Math.max(0, Math.min(Math.max(0, durNow - 1), target));
        else target = Math.max(0, target);
        pendingSeekTarget = target;
        handler.removeCallbacks(commitSeek);
        handler.postDelayed(commitSeek, 180);
        showToast((dir > 0 ? "快进 " : "快退 ") + step + " 秒 · " + Fmt.fmtTime(target));
    }

    private void prevEpisode() {
        if (info == null) return;
        if (info.prevId != null && !info.prevId.isEmpty()) {
            showToast("正在播放上一集");
            switchItem(info.prevId);
        } else {
            showToast("已经是第一集了");
        }
    }

    private void nextEpisodeAction() {
        if (info == null || controller == null) return;
        if (info.nextId != null && !info.nextId.isEmpty()) {
            Models.Episode ne = controller.nextEpisode();
            if (ne != null) playNext(ne);
            else switchItem(info.nextId);
        } else {
            showToast("已经是最后一集了");
        }
    }

    // ------------------------------------------------------------------
    // UI construction
    // ------------------------------------------------------------------
    private FrameLayout.LayoutParams matchFrame() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private void buildUi() {
        playerView = new PlayerView(this);
        playerView.setBackgroundColor(Color.BLACK);
        playerView.setUseController(false);
        playerView.setResizeMode(PlayerView.RESIZE_MODE_FIT);
        playerView.setShutterBackgroundColor(Color.BLACK);
        root.addView(playerView, matchFrame());

        subtitleOverlay = new TextView(this);
        subtitleOverlay.setTextColor(0xFFFFFFFF);
        subtitleOverlay.setTextSize(26);
        subtitleOverlay.setGravity(Gravity.CENTER);
        subtitleOverlay.setPadding(TvUi.dp(14), TvUi.dp(4), TvUi.dp(14), TvUi.dp(4));
        subtitleOverlay.setShadowLayer(4f, 0f, 2f, 0xE6000000);
        subtitleOverlay.setVisibility(View.GONE);
        subLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        subLp.leftMargin = TvUi.dp(56);
        subLp.rightMargin = TvUi.dp(56);
        subLp.bottomMargin = TvUi.dp(84);
        root.addView(subtitleOverlay, subLp);

        // buffering overlay
        bufferLayer = new FrameLayout(this);
        bufferLayer.setVisibility(View.GONE);
        LinearLayout bufferBox = TvUi.vbox(this);
        bufferBox.setGravity(Gravity.CENTER_HORIZONTAL);
        bufferPb = new ProgressBar(this);
        bufferPb.setIndeterminateTintList(ColorStateList.valueOf(TvUi.accent()));
        bufferBox.addView(bufferPb, new LinearLayout.LayoutParams(TvUi.dp(46), TvUi.dp(46)));
        bufferTitle = TvUi.tv(this, "", 18, 0xFFFFFFFF, true);
        bufferTitle.setPadding(0, TvUi.dp(14), 0, TvUi.dp(4));
        bufferBox.addView(bufferTitle);
        bufferDesc = TvUi.tv(this, "", 14.5f, 0xFFB8C4D2, false);
        bufferDesc.setGravity(Gravity.CENTER);
        bufferBox.addView(bufferDesc);
        bufferLayer.addView(bufferBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(bufferLayer, matchFrame());

        // top bar
        topBar = TvUi.hbox(this);
        topBar.setPadding(TvUi.dp(26), TvUi.dp(14), TvUi.dp(26), TvUi.dp(26));
        topBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xCC000000, 0x00000000}));
        TextView back = TvUi.btn(this, "← 返回", false, v -> onBackPressed());
        back.setTextSize(14);
        back.setMinHeight(TvUi.dp(40));
        back.setMinWidth(TvUi.dp(88));
        back.setPadding(TvUi.dp(14), TvUi.dp(6), TvUi.dp(14), TvUi.dp(6));
        topBar.addView(back);
        titleTv = TvUi.tv(this, "", 18, 0xFFFFFFFF, true);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = TvUi.dp(14);
        tlp.rightMargin = TvUi.dp(12);
        topBar.addView(titleTv, tlp);
        stateTv = TvUi.tv(this, "", 13, TvUi.accent(), true);
        stateTv.setBackground(TvUi.round(Ui.alpha(TvUi.accent(), 0.18f), Ui.alpha(TvUi.accent(), 0.4f), 8, 1));
        stateTv.setPadding(TvUi.dp(10), TvUi.dp(4), TvUi.dp(10), TvUi.dp(4));
        stateTv.setVisibility(View.GONE);
        topBar.addView(stateTv);
        topBar.setVisibility(View.GONE);
        root.addView(topBar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // bottom OSD
        bottomBar = TvUi.vbox(this);
        bottomBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x00000000, 0xCC000000, 0xF2000000}));
        bottomBar.setPadding(TvUi.dp(34), TvUi.dp(46), TvUi.dp(34), TvUi.dp(18));
        bottomBar.setVisibility(View.GONE);
        LinearLayout seekRow = TvUi.hbox(this);
        curTimeTv = TvUi.tv(this, "00:00", 15, 0xFFFFFFFF, true);
        curTimeTv.setMinWidth(TvUi.dp(68));
        seekRow.addView(curTimeTv);
        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        seekBar.setProgressTintList(ColorStateList.valueOf(TvUi.accent()));
        seekBar.setProgressBackgroundTintList(ColorStateList.valueOf(0x55FFFFFF));
        seekBar.setThumbTintList(ColorStateList.valueOf(TvUi.accent()));
        seekBar.setFocusable(true);
        seekBar.setOnFocusChangeListener((v, has) -> TvUi.scale(v, has ? 1.02f : 1f));
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser && durNow > 0) {
                    seeking = true;
                    curTimeTv.setText(Fmt.fmtTime(durNow * progress / 1000.0));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                seeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                seeking = false;
                if (controller != null && durNow > 0) controller.seekTo(durNow * sb.getProgress() / 1000.0);
            }
        });
        LinearLayout.LayoutParams sklp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sklp.leftMargin = TvUi.dp(12);
        sklp.rightMargin = TvUi.dp(12);
        seekRow.addView(seekBar, sklp);
        totalTimeTv = TvUi.tv(this, "--:--", 15, 0xFFB8C4D2, false);
        totalTimeTv.setMinWidth(TvUi.dp(68));
        totalTimeTv.setGravity(Gravity.END);
        seekRow.addView(totalTimeTv);
        bottomBar.addView(seekRow, TvUi.matchWrap());

        HorizontalScrollView btnScroll = new HorizontalScrollView(this);
        btnScroll.setHorizontalScrollBarEnabled(false);
        btnScroll.setClipToPadding(false);
        btnBox = TvUi.hbox(this);
        btnBox.setGravity(Gravity.CENTER_VERTICAL);
        // Same icon set and order as the phone player: prev / play-pause / next | rate · quality · audio · subtitles · pick · info · settings | exit
        btnPrev = osdIcon(R.drawable.ic_skip_prev, "上集", this::prevEpisode);
        btnPlay = osdIcon(R.drawable.ic_play, "播放", this::togglePlay);
        btnNext = osdIcon(R.drawable.ic_skip_next, "下集", this::nextEpisodeAction);
        btnRate = osdIcon(R.drawable.ic_speed, "1x", () -> openDrawer("settings"));
        btnQuality = osdIcon(R.drawable.ic_hd, "画质", () -> openDrawer("settings"));
        btnAudio = osdIcon(R.drawable.ic_audio, "音轨", () -> openDrawer("settings"));
        btnAudio.box.setVisibility(View.GONE);
        btnSubs = osdIcon(R.drawable.ic_subtitles, "字幕", () -> openDrawer("subs"));
        btnPick = osdIcon(R.drawable.ic_list, "选集", () -> openDrawer("pick"));
        btnInfo = osdIcon(R.drawable.ic_info, "详情", () -> openDrawer("info"));
        btnSettings = osdIcon(R.drawable.ic_settings, "设置", () -> openDrawer("settings"));
        View sep = new View(this);
        sep.setBackgroundColor(0x33FFFFFF);
        LinearLayout.LayoutParams seplp = new LinearLayout.LayoutParams(Math.max(1, TvUi.dp(1)), TvUi.dp(30));
        seplp.leftMargin = TvUi.dp(4);
        seplp.rightMargin = TvUi.dp(7);
        btnBox.addView(sep, seplp);
        btnExit = osdIcon(R.drawable.ic_close, "退出", this::confirmExit);
        btnScroll.setPadding(0, TvUi.dp(8), 0, TvUi.dp(2));
        btnScroll.addView(btnBox, new HorizontalScrollView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        bottomBar.addView(btnScroll, TvUi.matchWrap());
        root.addView(bottomBar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        // toast
        tvToast = TvUi.tv(this, "", 15, 0xFFFFFFFF, true);
        tvToast.setGravity(Gravity.CENTER);
        tvToast.setBackground(TvUi.round(0xE6111925, TvUi.BORDER, 22, 1));
        tvToast.setPadding(TvUi.dp(20), TvUi.dp(9), TvUi.dp(20), TvUi.dp(9));
        tvToast.setVisibility(View.GONE);
        FrameLayout.LayoutParams toastLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        toastLp.topMargin = TvUi.dp(86);
        root.addView(tvToast, toastLp);

        // fatal / iso block overlay
        blockLayer = new FrameLayout(this);
        blockLayer.setBackgroundColor(0xEE06090E);
        blockLayer.setVisibility(View.GONE);
        ScrollView blockScroll = new ScrollView(this);
        blockScroll.setVerticalScrollBarEnabled(false);
        blockScroll.setFillViewport(true);
        LinearLayout blockWrap = TvUi.vbox(this);
        blockWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        blockWrap.setPadding(TvUi.dp(20), TvUi.dp(18), TvUi.dp(20), TvUi.dp(18));
        blockBody = TvUi.vbox(this);
        blockBody.setGravity(Gravity.CENTER_HORIZONTAL);
        blockBody.setBackground(TvUi.round(TvUi.PANEL, TvUi.BORDER, 20, 1));
        blockBody.setPadding(TvUi.dp(28), TvUi.dp(22), TvUi.dp(28), TvUi.dp(22));
        int bw = Math.min((int) (TvUi.screenW() * 0.68f), TvUi.dp(660));
        blockWrap.addView(blockBody, new LinearLayout.LayoutParams(bw, ViewGroup.LayoutParams.WRAP_CONTENT));
        blockScroll.addView(blockWrap, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        blockLayer.addView(blockScroll, matchFrame());
        root.addView(blockLayer, matchFrame());

        // next episode overlay
        nextOverlay = new FrameLayout(this);
        nextOverlay.setBackgroundColor(0xA6000000);
        nextOverlay.setVisibility(View.GONE);
        root.addView(nextOverlay, matchFrame());
    }

    private OsdButton osdIcon(int resId, String label, Runnable action) {
        OsdButton b = new OsdButton(resId, label, action);
        btnBox.addView(b.box);
        return b;
    }

    // ------------------------------------------------------------------
    // OSD
    // ------------------------------------------------------------------
    private void updateOsd() {
        if (controller == null || info == null) return;
        if (stateLabel != null && !stateLabel.isEmpty()) {
            stateTv.setText(stateLabel);
            stateTv.setVisibility(View.VISIBLE);
        } else {
            stateTv.setVisibility(View.GONE);
        }
        updateTimeUi();
        boolean hasPrev = info.prevId != null && !info.prevId.isEmpty();
        boolean hasNext = info.nextId != null && !info.nextId.isEmpty();
        btnPrev.setEnabled(hasPrev);
        btnNext.setEnabled(hasNext);
        btnPrev.box.setVisibility(hasPrev ? View.VISIBLE : View.GONE);
        btnNext.box.setVisibility(hasNext ? View.VISIBLE : View.GONE);
        int eps = info.episodes != null ? info.episodes.size() : 0;
        int vers = info.versions != null ? info.versions.size() : 0;
        btnPick.setLabel(eps > 1 ? "选集" : vers > 1 ? "版本" : "片单");
        btnPlay.setIcon(playingNow ? R.drawable.ic_pause : R.drawable.ic_play);
        btnPlay.setLabel(playingNow ? "暂停" : "播放");
        SubtitleCtl subs = controller.subs;
        boolean subOn = !SubtitleCtl.MODE_OFF.equals(subs.mode);
        btnSubs.setActive(subOn);
        if (SubtitleCtl.MODE_EMBEDDED.equals(subs.mode)) btnSubs.setLabel("内嵌字幕");
        else btnSubs.setLabel(subOn ? "字幕·开" : "字幕");
        double rt = controller.rate();
        btnRate.setLabel(rateLabel(rt));
        btnRate.setActive(Math.abs(rt - 1.0) >= 0.01);
        btnQuality.setLabel(qualityCaption(controller.quality()));
        int audioCount = info.probe != null && info.probe.audios != null ? info.probe.audios.size() : 0;
        btnAudio.box.setVisibility(audioCount > 1 ? View.VISIBLE : View.GONE);
        if (audioCount > 1) {
            btnAudio.setLabel("音轨 " + (controller.audioIndex() + 1) + "/" + audioCount);
            btnAudio.setActive(core != null && controller.audioIndex() > 0);
        }
        btnSettings.setLabel("设置");
    }

    /** Short caption under the quality icon: 原画 / 1080P / 720P / 480P. */
    static String qualityCaption(String q) {
        if (q == null || q.isEmpty()) return "原画";
        String s = Fmt.qualityLabel(q);
        return s == null || s.isEmpty() ? "原画" : s;
    }

    private static void setTextIfChanged(TextView view, String text) {
        if (view != null && !TextUtils.equals(view.getText(), text)) view.setText(text);
    }

    private static void setProgressIfChanged(SeekBar bar, int progress) {
        if (bar != null && bar.getProgress() != progress) bar.setProgress(progress);
    }

    private void updateTimeUi() {
        if (!seeking) {
            setTextIfChanged(curTimeTv, Fmt.fmtTime(posNow));
            setTextIfChanged(totalTimeTv, durNow > 0 ? Fmt.fmtTime(durNow) : "--:--");
            int progress = durNow > 0
                    ? (int) Math.max(0, Math.min(1000, Math.round(posNow / durNow * 1000))) : 0;
            setProgressIfChanged(seekBar, progress);
        }
    }

    private void showOsd() {
        if (blockMode != null || drawerScrim != null || nextOverlay.getVisibility() == View.VISIBLE) return;
        osdVisible = true;
        topBar.setVisibility(View.VISIBLE);
        bottomBar.setVisibility(View.VISIBLE);
        if (subLp != null) {
            subLp.bottomMargin = TvUi.dp(174);
            subtitleOverlay.setLayoutParams(subLp);
        }
        updateOsd();
        if (btnPlay != null && btnPlay.enabled) btnPlay.box.post(btnPlay.box::requestFocus);
        handler.removeCallbacks(hideOsdRun);
        handler.postDelayed(hideOsdRun, 7000);
    }

    private void hideOsd() {
        handler.removeCallbacks(hideOsdRun);
        if (subLp != null) {
            subLp.bottomMargin = TvUi.dp(84);
            subtitleOverlay.setLayoutParams(subLp);
        }
        if (!osdVisible) return;
        osdVisible = false;
        topBar.setVisibility(View.GONE);
        bottomBar.setVisibility(View.GONE);
        View f = root.findFocus();
        if (f != null) f.clearFocus();
    }

    private void maybeShowOsd() {
        if (blockMode == null && drawerScrim == null && nextOverlay.getVisibility() != View.VISIBLE) showOsd();
    }

    private void showBuffer(String title, String desc, boolean blocking) {
        if (blockMode != null) return;
        bufferLayer.setVisibility(View.VISIBLE);
        bufferLayer.setBackgroundColor(blocking ? 0x99000000 : 0x00000000);
        bufferTitle.setText(title == null ? "" : title);
        bufferTitle.setVisibility(TextUtils.isEmpty(title) ? View.GONE : View.VISIBLE);
        bufferDesc.setText(desc == null ? "" : desc);
        bufferDesc.setVisibility(TextUtils.isEmpty(desc) ? View.GONE : View.VISIBLE);
        bufferPb.setVisibility(View.VISIBLE);
        if (blocking) hideOsd();
    }

    private void showToast(String msg) {
        if (msg == null || msg.isEmpty() || tvToast == null) return;
        tvToast.setText(msg);
        tvToast.setVisibility(View.VISIBLE);
        tvToast.bringToFront();
        handler.removeCallbacks(toastHide);
        handler.postDelayed(toastHide, 2400);
    }

    private void applyZoom(float z, boolean persist) {
        zoomNow = Math.max(1f, Math.min(3f, z));
        if (playerView != null) {
            playerView.setScaleX(zoomNow);
            playerView.setScaleY(zoomNow);
        }
        if (persist && controller != null) controller.prefs().setZoom(zoomNow);
    }

    private void setSubtitleText(String text) {
        if (subtitleOverlay == null) return;
        if (text == null || text.isEmpty()) {
            if (subtitleOverlay.getVisibility() != View.GONE) subtitleOverlay.setVisibility(View.GONE);
            return;
        }
        setTextIfChanged(subtitleOverlay, text);
        if (subtitleOverlay.getVisibility() != View.VISIBLE) subtitleOverlay.setVisibility(View.VISIBLE);
    }

    private void updateSubtitleOverlay() {
        if (controller == null) return;
        SubtitleCtl subs = controller.subs;
        if (SubtitleCtl.MODE_FILE.equals(subs.mode)) setSubtitleText(subs.textAt(controller.displayTime()));
        else subtitleOverlay.setVisibility(View.GONE);
    }

    // ------------------------------------------------------------------
    // Item start / switch
    // ------------------------------------------------------------------
    private void startItem(final String id) {
        currentId = id;
        if (controller != null) {
            controller.setListener(null);
            controller.destroy();
            controller = null;
        }
        if (drawerScrim != null) closeDrawer(false);
        cancelCountdown();
        hideNextOverlay();
        hideOsd();
        View cf = root.findFocus();
        if (cf != null) cf.clearFocus();
        bufferLayer.setVisibility(View.GONE);
        blockLayer.setVisibility(View.GONE);
        blockMode = null;
        isoBar = null;
        isoText = null;
        subtitleOverlay.setText("");
        subtitleOverlay.setVisibility(View.GONE);
        info = null;
        stateKind = "";
        stateMode = "";
        stateLabel = "";
        posNow = 0;
        durNow = 0;
        playingNow = false;
        seeking = false;
        osdAutoShown = false;
        titleTv.setText("正在加载…");
        stateTv.setVisibility(View.GONE);
        curTimeTv.setText("00:00");
        totalTimeTv.setText("--:--");
        seekBar.setProgress(0);
        btnPlay.setIcon(R.drawable.ic_play);
        btnPlay.setLabel("播放");
        btnPrev.setEnabled(false);
        btnNext.setEnabled(false);
        btnPick.setLabel("选集");
        btnSubs.setLabel("字幕");
        btnSubs.setActive(false);
        btnSettings.setLabel("设置");
        subKeyConfigured = null;
        subResults = null;
        srvSubTracksLoaded = null;
        srvSubTracks = null;
        srvExtractingIdx = -1;
        subMessage = "";
        subSearching = false;
        subQuery = "";
        subAutoTried = false;
        playlist = null;
        playlistLoading = false;
        zoomNow = 1f;
        final PlayerController c = new PlayerController(core, id, "tv", listener);
        controller = c;
        c.attachView(playerView);
        zoomNow = c.prefs().zoom();
        applyZoom(zoomNow, false);
        showBuffer("正在加载播放信息…", "正在解析播放策略与媒体信息", true);
        core.io(() -> {
            try {
                c.load();
            } catch (ApiException e) {
                final String msg = Ui.errText(e);
                core.main(() -> {
                    if (!alive || controller != c) return;
                    showFatalBlock(msg, false, false, false);
                });
                return;
            } catch (Exception e) {
                final String msg = ApiClient.safeMessage(e);
                core.main(() -> {
                    if (!alive || controller != c) return;
                    showFatalBlock(msg, false, false, false);
                });
                return;
            }
            core.main(() -> {
                if (!alive || controller != c) return;
                c.begin();
            });
        });
    }

    private void switchItem(String newId) {
        if (newId == null || newId.isEmpty()) return;
        if (drawerScrim != null) closeDrawer(false);
        hideNextOverlay();
        cancelCountdown();
        if (newId.equals(currentId)) {
            if (controller != null) controller.restart();
            return;
        }
        startItem(newId);
    }

    private void playNext(Models.Episode e) {
        if (e == null) return;
        hideNextOverlay();
        cancelCountdown();
        showToast("正在播放下一集：" + epLabel(e));
        switchItem(e.id);
    }

    // ------------------------------------------------------------------
    // PlayerController.Listener
    // ------------------------------------------------------------------
    private final PlayerController.Listener listener = new PlayerController.Listener() {
        @Override
        public void onInfo(Models.PlayInfo j) {
            if (j == null || controller == null) return;
            info = j;
            String t = j.title == null ? "" : j.title;
            if ("tv".equals(j.mediaType) && (j.season > 0 || j.episode > 0)) {
                t = t + " · " + String.format(Locale.US, "S%02dE%02d", j.season, j.episode);
            }
            titleTv.setText(t);
            if (j.probe != null && j.probe.video != null && j.probe.video.width > 0 && j.probe.video.height > 0) {
                videoW = j.probe.video.width;
                videoH = j.probe.video.height;
            }
            updateOsd();
            if ("settings".equals(drawerType) || "pick".equals(drawerType)) rebuildDrawer(false);
            if (!osdAutoShown) {
                osdAutoShown = true;
                showOsd();
            }
        }

        @Override
        public void onState(String kind, String mode, String label) {
            stateKind = kind == null ? "" : kind;
            stateMode = mode == null ? "" : mode;
            stateLabel = label == null ? "" : label;
            if ("iso".equals(blockMode)) clearBlock();
            updateOsd();
        }

        @Override
        public void onBuffer(boolean show, String title, String desc, boolean blocking) {
            if ("iso".equals(blockMode)) {
                if (!show) clearBlock();
                return;
            }
            if (blockMode != null) return;
            if (!show) {
                bufferLayer.setVisibility(View.GONE);
                return;
            }
            showBuffer(title, desc, blocking);
        }

        @Override
        public void onToast(String msg) {
            showToast(msg);
        }

        @Override
        public void onTime(double pos, double duration, boolean playing, boolean ended) {
            posNow = pos;
            durNow = duration;
            playingNow = playing;
            updateTimeUi();
            if (controller != null && SubtitleCtl.MODE_FILE.equals(controller.subs.mode)) {
                setSubtitleText(controller.subs.textAt(pos));
            }
        }

        @Override
        public void onFatal(String message, int at, boolean directFailed, boolean canServerFallback, boolean canSoftware) {
            showFatalBlock(message, directFailed, canServerFallback, canSoftware);
        }

        @Override
        public void onFatalCleared() {
            if ("fatal".equals(blockMode)) clearBlock();
            maybeShowOsd();
        }

        @Override
        public void onIso(Models.IsoState state) {
            if ("iso".equals(blockMode)) updateIsoBlock(state);
            else showIsoBlock(state);
        }

        @Override
        public void onEnded(Models.Episode next, boolean auto, boolean bySkip) {
            handleEnded(next, auto, bySkip);
        }

        @Override
        public void onSkipEnding(double at, Models.Episode next) {
            // handled through onEnded when auto-next is enabled
        }

        @Override
        public void onSubtitleChanged() {
            updateSubtitleOverlay();
            updateOsd();
            if ("subs".equals(drawerType)) rebuildDrawer(false);
        }

        @Override
        public void onSubtitleText(String text) {
            setSubtitleText(text);
        }

        @Override
        public void onEmbeddedTracksChanged() {
            if ("subs".equals(drawerType)) rebuildDrawer(false);
        }

        @Override
        public void onRate(double rate) {
            updateOsd();
            if ("settings".equals(drawerType)) rebuildDrawer(false);
        }

        @Override
        public void onColorFix(boolean v) {
            if ("settings".equals(drawerType)) rebuildDrawer(false);
        }

        @Override
        public void onAudio(int idx) {
            updateOsd();
            if ("settings".equals(drawerType)) rebuildDrawer(false);
        }

        @Override
        public void onSkip(PlayerPrefs.Skip s) {
            if ("settings".equals(drawerType)) rebuildDrawer(false);
        }

        @Override
        public void onResume(double at) {
            showToast("已从上次进度 " + Fmt.fmtTime(at) + " 继续播放");
        }

        @Override
        public void onVideoSize(int width, int height) {
            if (width > 0 && height > 0) {
                videoW = width;
                videoH = height;
            }
        }
    };

    // ------------------------------------------------------------------
    // Fatal / ISO block overlays
    // ------------------------------------------------------------------
    private void clearBlock() {
        blockMode = null;
        blockLayer.setVisibility(View.GONE);
        isoBar = null;
        isoText = null;
    }

    private TextView wideBtn(String label, boolean primary, View.OnClickListener click) {
        TextView b = TvUi.btn(this, label, primary, click);
        b.setTextSize(15);
        b.setMinWidth(TvUi.dp(320));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = TvUi.dp(9);
        blockBody.addView(b, lp);
        return b;
    }

    private void showFatalBlock(String message, boolean directFailed, boolean canServerFallback, boolean canSoftware) {
        blockMode = "fatal";
        if (drawerScrim != null) closeDrawer(false);
        cancelCountdown();
        hideNextOverlay();
        hideOsd();
        bufferLayer.setVisibility(View.GONE);
        blockBody.removeAllViews();
        TextView title = TvUi.tv(this, "播放失败", 24, 0xFFFFFFFF, true);
        title.setGravity(Gravity.CENTER);
        blockBody.addView(title);
        TextView mv = TvUi.tv(this, message == null ? "播放失败" : message, 16, 0xFFD9E1EA, false);
        mv.setGravity(Gravity.CENTER);
        mv.setPadding(0, TvUi.dp(12), 0, TvUi.dp(6));
        blockBody.addView(mv);
        Models.PlayInfo j = info;
        if (j != null && j.fileName != null && !j.fileName.isEmpty()) {
            TextView fv = TvUi.tv(this, j.fileName, 13, TvUi.MUTED, false);
            fv.setGravity(Gravity.CENTER);
            fv.setPadding(0, TvUi.dp(2), 0, TvUi.dp(14));
            blockBody.addView(fv);
        } else {
            blockBody.addView(TvUi.vgap(this, 10));
        }
        final PlayerController c = controller;
        boolean extOk = externalUrlAvailable();
        if (extOk) wideBtn("外部播放器 302 原画播放", true, v -> openExternalPlayer());
        if (j != null && j.canDirect && !j.iso && c != null) {
            wideBtn("重试 302 直连", !extOk, v -> c.retryDirect());
        }
        if (canServerFallback && c != null && j != null && j.canRelay) {
            wideBtn("服务器无损转封装（不转码）", !extOk && !(j.canDirect && !j.iso), v -> c.startServerFallback(c.displayTime(), false));
            wideBtn("服务器转码兜底（H.264 + AAC）", false, v -> c.startServerFallback(c.displayTime(), true));
        }
        if (canSoftware && c != null && j != null && j.canRelay) {
            wideBtn("软件编码重试（x264）", false, v -> c.retry(true));
        }
        wideBtn("复制播放地址", false, v -> copyPlayUrl());
        wideBtn("退出播放", false, v -> finish());
        if (directFailed) {
            TextView tip = TvUi.hint(this, "提示：302 直连失败默认不会自动回退到服务器中转，避免占用 NAS 上行带宽；可在设置中开启自动回退，或手动选择服务器转封装 / 转码。");
            tip.setGravity(Gravity.CENTER);
            tip.setPadding(TvUi.dp(6), TvUi.dp(12), TvUi.dp(6), 0);
            blockBody.addView(tip);
        }
        blockLayer.setVisibility(View.VISIBLE);
        blockLayer.bringToFront();
        View f = firstFocus(blockBody);
        if (f != null) f.post(f::requestFocus);
    }

    private void showIsoBlock(Models.IsoState st) {
        blockMode = "iso";
        if (drawerScrim != null) closeDrawer(false);
        cancelCountdown();
        hideNextOverlay();
        hideOsd();
        bufferLayer.setVisibility(View.GONE);
        blockBody.removeAllViews();
        TextView title = TvUi.tv(this, "ISO 光盘镜像准备中…", 23, 0xFFFFFFFF, true);
        title.setGravity(Gravity.CENTER);
        blockBody.addView(title);
        TextView desc = TvUi.hint(this, "服务器正在按需读取镜像内主视频流或缓存到本地，完成后自动起播");
        desc.setGravity(Gravity.CENTER);
        desc.setPadding(0, TvUi.dp(10), 0, TvUi.dp(16));
        blockBody.addView(desc);
        isoBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        isoBar.setMax(1000);
        isoBar.setProgressTintList(ColorStateList.valueOf(TvUi.accent()));
        isoBar.setProgressBackgroundTintList(ColorStateList.valueOf(0x44FFFFFF));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, TvUi.dp(14));
        blp.bottomMargin = TvUi.dp(12);
        blockBody.addView(isoBar, blp);
        isoText = TvUi.tv(this, "", 15, TvUi.TEXT, false);
        isoText.setGravity(Gravity.CENTER);
        isoText.setPadding(0, 0, 0, TvUi.dp(16));
        blockBody.addView(isoText);
        wideBtn("取消并退出", false, v -> finish());
        blockLayer.setVisibility(View.VISIBLE);
        blockLayer.bringToFront();
        updateIsoBlock(st);
        View f = firstFocus(blockBody);
        if (f != null) f.post(f::requestFocus);
    }

    private void updateIsoBlock(Models.IsoState st) {
        if (isoBar == null || isoText == null) return;
        if (st == null) {
            isoText.setText("正在准备镜像…");
            return;
        }
        int pct = st.total > 0 ? (int) Math.min(100, Math.round(st.downloaded * 100.0 / st.total)) : 0;
        isoBar.setProgress(st.total > 0 ? Math.round(st.downloaded * 1000f / st.total) : 0);
        String line;
        if (st.total > 0) {
            line = Fmt.fmtSize(st.downloaded) + " / " + Fmt.fmtSize(st.total) + " · " + pct + "%";
        } else if (st.cached) {
            line = "镜像已缓存，正在起播…";
        } else if (st.downloading) {
            line = "正在准备镜像数据…";
        } else {
            line = "等待服务器响应…";
        }
        if (st.error != null && !st.error.isEmpty()) line += "\n错误：" + st.error;
        isoText.setText(line);
    }

    // ------------------------------------------------------------------
    // Ending / next episode overlay
    // ------------------------------------------------------------------
    private void handleEnded(Models.Episode next, boolean auto, boolean bySkip) {
        cancelCountdown();
        hideNextOverlay();
        if (next != null && auto) {
            int secs = controller != null ? controller.prefs().nextCountdown() : 5;
            if (secs <= 0) {
                playNext(next);
                return;
            }
            countdownEp = next;
            countdownAuto = true;
            countdownLeft = secs;
            showNextOverlay(next, true);
            countdownRun = new Runnable() {
                @Override
                public void run() {
                    if (!alive) return;
                    if (countdownLeft <= 0) {
                        Models.Episode e = countdownEp;
                        countdownRun = null;
                        hideNextOverlay();
                        playNext(e);
                        return;
                    }
                    if (countdownTv != null) countdownTv.setText(countdownLeft + " 秒后自动播放下一集");
                    countdownLeft--;
                    handler.postDelayed(this, 1000);
                }
            };
            if (countdownTv != null) countdownTv.setText(countdownLeft + " 秒后自动播放下一集");
            handler.postDelayed(countdownRun, 1000);
        } else if (next != null) {
            countdownEp = next;
            countdownAuto = false;
            showNextOverlay(next, false);
        } else {
            countdownEp = null;
            showNextOverlay(null, false);
        }
    }

    private void showNextOverlay(Models.Episode next, boolean auto) {
        nextOverlay.removeAllViews();
        nextOverlay.setVisibility(View.VISIBLE);
        nextOverlay.bringToFront();
        hideOsd();
        LinearLayout card = TvUi.vbox(this);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(TvUi.round(TvUi.PANEL, TvUi.BORDER, 18, 1));
        card.setPadding(TvUi.dp(30), TvUi.dp(24), TvUi.dp(30), TvUi.dp(22));
        String title = next == null ? "已播放完毕" : (auto ? "即将播放下一集" : "播放完毕，是否继续下一集");
        card.addView(TvUi.tv(this, title, 22, 0xFFFFFFFF, true));
        if (next != null) {
            TextView ep = TvUi.tv(this, epLabel(next), 16, TvUi.TEXT, false);
            ep.setGravity(Gravity.CENTER);
            ep.setPadding(0, TvUi.dp(10), 0, TvUi.dp(4));
            card.addView(ep);
            StringBuilder sb = new StringBuilder();
            if (next.duration > 0) sb.append(Fmt.fmtTime(next.duration));
            if (next.size > 0) sb.append(sb.length() > 0 ? " · " : "").append(Fmt.fmtSize(next.size));
            if (sb.length() > 0) card.addView(TvUi.tv(this, sb.toString(), 13, TvUi.MUTED, false));
        }
        countdownTv = null;
        if (auto) {
            countdownTv = TvUi.tv(this, "", 14, 0xFF9AD8C9, false);
            countdownTv.setPadding(0, TvUi.dp(12), 0, TvUi.dp(2));
            card.addView(countdownTv);
        }
        LinearLayout btns = TvUi.hbox(this);
        btns.setGravity(Gravity.CENTER);
        btns.setPadding(0, TvUi.dp(18), 0, 0);
        TextView first = null;
        if (next != null) {
            final Models.Episode ep = next;
            TextView play = TvUi.btn(this, auto ? "立即播放" : "播放下一集", true, v -> {
                hideNextOverlay();
                cancelCountdown();
                playNext(ep);
            });
            LinearLayout.LayoutParams lp = TvUi.wrapWrap();
            lp.rightMargin = TvUi.dp(12);
            btns.addView(play, lp);
            first = play;
            if (auto) {
                btns.addView(TvUi.btn(this, "取消", false, v -> {
                    cancelCountdown();
                    hideNextOverlay();
                    maybeShowOsd();
                }));
            } else {
                btns.addView(TvUi.btn(this, "重播", false, v -> {
                    hideNextOverlay();
                    if (controller != null) controller.restart();
                }));
            }
        } else {
            TextView replay = TvUi.btn(this, "重播", true, v -> {
                hideNextOverlay();
                if (controller != null) controller.restart();
            });
            LinearLayout.LayoutParams lp = TvUi.wrapWrap();
            lp.rightMargin = TvUi.dp(12);
            btns.addView(replay, lp);
            first = replay;
            btns.addView(TvUi.btn(this, "退出播放", false, v -> finish()));
        }
        card.addView(btns);
        int w = Math.min((int) (TvUi.screenW() * 0.58f), TvUi.dp(680));
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        nextOverlay.addView(card, clp);
        final TextView ff = first;
        if (ff != null) ff.post(ff::requestFocus);
    }

    private void hideNextOverlay() {
        if (nextOverlay == null) return;
        nextOverlay.setVisibility(View.GONE);
        nextOverlay.removeAllViews();
        countdownTv = null;
    }

    private void cancelCountdown() {
        if (countdownRun != null) {
            handler.removeCallbacks(countdownRun);
            countdownRun = null;
        }
        countdownLeft = 0;
        countdownEp = null;
        countdownAuto = false;
    }

    static String epLabel(Models.Episode e) {
        if (e == null) return "";
        if (e.label != null && !e.label.isEmpty()) return e.label;
        StringBuilder sb = new StringBuilder();
        if (e.season > 0 || e.episode > 0) sb.append(String.format(Locale.US, "S%02dE%02d", e.season, e.episode));
        if (e.title != null && !e.title.isEmpty()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(e.title);
        }
        if (sb.length() == 0) sb.append(e.fileName == null ? "视频" : e.fileName);
        return sb.toString();
    }

    static String rateLabel(double r) {
        if (Math.abs(r - Math.round(r)) < 0.001) return Math.round(r) + "x";
        String s = String.format(Locale.US, "%.2f", r);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s + "x";
    }

    // ------------------------------------------------------------------
    // Drawer (settings / pick / subs)
    // ------------------------------------------------------------------
    private static void collectFocusables(View v, List<View> out) {
        if (v == null || v.getVisibility() != View.VISIBLE) return;
        if (v.isFocusable() && v.isEnabled()) out.add(v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collectFocusables(g.getChildAt(i), out);
        }
    }

    private static View firstFocus(View rootView) {
        List<View> list = new ArrayList<>();
        collectFocusables(rootView, list);
        return list.isEmpty() ? null : list.get(0);
    }

    private void openDrawer(String type) {
        if (blockMode != null) return;
        if (drawerScrim != null) closeDrawer(false);
        hideOsd();
        View cf = root.findFocus();
        if (cf != null) cf.clearFocus();
        drawerType = type;
        drawerScrim = new FrameLayout(this);
        drawerScrim.setBackgroundColor(0x9E000000);
        drawerScrim.setClickable(true);
        drawerScrim.setOnClickListener(v -> closeDrawer());
        drawerPanel = TvUi.vbox(this);
        drawerPanel.setBackground(TvUi.round(0xF70A1018, TvUi.BORDER, 18, 1));
        drawerPanel.setClickable(true);
        LinearLayout head = TvUi.hbox(this);
        head.setPadding(TvUi.dp(20), TvUi.dp(16), TvUi.dp(14), TvUi.dp(12));
        drawerTitle = TvUi.tv(this, "", 20, TvUi.TEXT, true);
        head.addView(drawerTitle, TvUi.weight(1f));
        drawerClose = TvUi.btn(this, "关闭", false, v -> closeDrawer());
        drawerClose.setTextSize(14);
        drawerClose.setMinHeight(TvUi.dp(40));
        drawerClose.setMinWidth(TvUi.dp(80));
        head.addView(drawerClose);
        drawerPanel.addView(head);
        drawerPanel.addView(TvUi.divider(this));
        drawerScroll = new ScrollView(this);
        drawerScroll.setVerticalScrollBarEnabled(false);
        drawerBody = TvUi.vbox(this);
        drawerBody.setPadding(TvUi.dp(20), TvUi.dp(8), TvUi.dp(20), TvUi.dp(28));
        drawerScroll.addView(drawerBody, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        drawerPanel.addView(drawerScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        if ("settings".equals(type)) {
            drawerTitle.setText("播放设置");
        } else if ("pick".equals(type)) {
            drawerTitle.setText("选集与版本");
        } else if ("info".equals(type)) {
            drawerTitle.setText("影片详情");
        } else {
            drawerTitle.setText("字幕");
            if (controller != null) {
                subLang = controller.prefs().subLang();
                subMode = controller.prefs().subMode();
            }
        }
        int w = Math.min((int) (TvUi.screenW() * 0.52f), TvUi.dp(720));
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END);
        plp.topMargin = TvUi.dp(14);
        plp.bottomMargin = TvUi.dp(14);
        plp.rightMargin = TvUi.dp(14);
        drawerScrim.addView(drawerPanel, plp);
        root.addView(drawerScrim, matchFrame());
        rebuildDrawer(true);
        if ("subs".equals(type) && !subAutoTried && subKeyConfigured == null) {
            subAutoTried = true;
            doSubSearch();
        }
        if ("pick".equals(type)) {
            boolean hasEpisodes = info != null && info.episodes != null && info.episodes.size() > 1;
            boolean hasVersions = info != null && info.versions != null && info.versions.size() > 1;
            if (!hasEpisodes && !hasVersions) loadPlaylist();
        }
    }

    private void closeDrawer() {
        closeDrawer(true);
    }

    private void closeDrawer(boolean showOsdAfter) {
        if (drawerScrim == null) return;
        root.removeView(drawerScrim);
        drawerScrim = null;
        drawerPanel = null;
        drawerBody = null;
        drawerScroll = null;
        drawerClose = null;
        drawerTitle = null;
        drawerType = "";
        View f = root.findFocus();
        if (f != null) f.clearFocus();
        if (showOsdAfter) maybeShowOsd();
    }

    private void rebuildDrawer(boolean resetFocus) {
        if (drawerBody == null) return;
        final ScrollView sc = drawerScroll;
        final int savedY = sc == null ? 0 : sc.getScrollY();
        int focusIdx = -1;
        if (!resetFocus) {
            List<View> before = new ArrayList<>();
            collectFocusables(drawerBody, before);
            View focused = root.findFocus();
            if (focused != null) focusIdx = before.indexOf(focused);
        }
        final int wantIdx = focusIdx;
        drawerBody.removeAllViews();
        if ("settings".equals(drawerType)) buildSettingsDrawer();
        else if ("pick".equals(drawerType)) buildPickDrawer();
        else if ("subs".equals(drawerType)) buildSubsDrawer();
        else if ("info".equals(drawerType)) buildInfoDrawer();
        final FrameLayout scrimAtPost = drawerScrim;
        drawerBody.post(() -> {
            if (scrimAtPost == null || drawerScrim != scrimAtPost) return;
            if (drawerScroll != null) drawerScroll.scrollTo(0, savedY);
            List<View> list = new ArrayList<>();
            collectFocusables(drawerBody, list);
            if (list.isEmpty()) {
                if (drawerClose != null) drawerClose.requestFocus();
                return;
            }
            int i = wantIdx >= 0 ? Math.min(wantIdx, list.size() - 1) : 0;
            list.get(i).requestFocus();
        });
    }

    private void refocusTop() {
        if (root.findFocus() != null) return;
        if (nextOverlay.getVisibility() == View.VISIBLE) {
            View f = firstFocus(nextOverlay);
            if (f != null) f.requestFocus();
            return;
        }
        if (blockMode != null) {
            View f = firstFocus(blockBody);
            if (f != null) f.requestFocus();
            return;
        }
        if (drawerScrim != null) {
            View f = firstFocus(drawerBody);
            if (f == null && drawerClose != null) f = drawerClose;
            if (f != null) f.requestFocus();
            return;
        }
        if (osdVisible && btnPlay != null && btnPlay.enabled) btnPlay.box.requestFocus();
    }

    private void promptInput(String title, String hint, String initial, Consumer<String> cb) {
        Dialog dlg = TvUi.prompt(this, title, hint, initial, false, cb);
        dlg.setOnDismissListener(d -> root.post(this::refocusTop));
    }

    private TvUi.Flow flowRow() {
        TvUi.Flow f = TvUi.flow(this);
        f.setPadding(0, 0, 0, TvUi.dp(4));
        f.setLayoutParams(TvUi.matchWrap());
        drawerBody.addView(f);
        return f;
    }

    private void sectionTitle(String s) {
        TextView h = TvUi.tv(this, s, 16, TvUi.accent(), true);
        h.setPadding(0, TvUi.dp(14), 0, TvUi.dp(6));
        drawerBody.addView(h);
    }

    private void note(String s) {
        TextView t = TvUi.hint(this, s);
        t.setPadding(0, TvUi.dp(2), 0, TvUi.dp(6));
        drawerBody.addView(t);
    }

    private void kvRow(LinearLayout parent, String k, String v) {
        LinearLayout row = TvUi.hbox(this);
        row.setGravity(Gravity.TOP);
        row.setPadding(0, TvUi.dp(4), 0, TvUi.dp(4));
        TextView kt = TvUi.tv(this, k, 13, TvUi.MUTED, false);
        kt.setMinWidth(TvUi.dp(86));
        row.addView(kt);
        TextView vt = TvUi.tv(this, v == null || v.isEmpty() ? "—" : v, 13.5f, TvUi.TEXT, false);
        row.addView(vt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        parent.addView(row);
    }

    private LinearLayout optionCard(String title, String sub, boolean on, Runnable click) {
        LinearLayout card = TvUi.vbox(this);
        card.setBackground(TvUi.round(on ? Ui.alpha(TvUi.accent(), 0.18f) : TvUi.PANEL, on ? TvUi.accent() : TvUi.BORDER, 12, on ? 2 : 1));
        card.setPadding(TvUi.dp(14), TvUi.dp(10), TvUi.dp(14), TvUi.dp(10));
        TextView nm = TvUi.tv(this, title == null || title.isEmpty() ? " " : title, 15, 0xFFFFFFFF, on);
        nm.setMaxLines(2);
        nm.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(nm);
        if (sub != null && !sub.isEmpty()) {
            TextView s = TvUi.tv(this, sub, 12.5f, TvUi.MUTED, false);
            s.setPadding(0, TvUi.dp(2), 0, 0);
            s.setMaxLines(2);
            s.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(s);
        }
        card.setFocusable(true);
        card.setClickable(true);
        card.setOnFocusChangeListener((v, has) -> {
            int fill = on ? Ui.alpha(TvUi.accent(), has ? 0.28f : 0.18f) : (has ? TvUi.PANEL2 : TvUi.PANEL);
            int stroke = has ? 0xFFFFFFFF : (on ? TvUi.accent() : TvUi.BORDER);
            v.setBackground(TvUi.round(fill, stroke, 12, has ? 2.5f : (on ? 2f : 1f)));
            TvUi.scale(v, has ? 1.02f : 1f);
        });
        card.setOnClickListener(v -> click.run());
        LinearLayout.LayoutParams lp = TvUi.matchWrap();
        lp.bottomMargin = TvUi.dp(8);
        card.setLayoutParams(lp);
        return card;
    }

    private String shortText(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    // ---------------- settings drawer ----------------
    private void buildSettingsDrawer() {
        final Models.PlayInfo j = info;
        final PlayerController c = controller;
        if (j == null || c == null) {
            note("正在加载播放信息…");
            return;
        }
        // rate
        sectionTitle("倍速播放");
        TvUi.Flow rateFlow = flowRow();
        for (double r : Core.RATES) {
            final double rr = r;
            boolean on = Math.abs(c.rate() - r) < 0.01;
            TvUi.flowAdd(rateFlow, TvUi.chip(this, rateLabel(r), on, v -> {
                c.setRate(rr);
                showToast("倍速 " + rateLabel(rr));
                rebuildDrawer(false);
            }), 8, 8);
        }

        // quality
        sectionTitle("画质（转码 / 转封装）");
        TvUi.Flow qFlow = flowRow();
        for (String q : Core.QUALITIES) {
            final String qq = q;
            TvUi.flowAdd(qFlow, TvUi.chip(this, Fmt.qualityLabel(q), q.equals(c.quality()), v -> {
                c.setQuality(qq);
                rebuildDrawer(false);
            }), 8, 8);
        }
        note("画质切换仅对服务器转码 / 转封装生效；302 直连始终为原画。切换后会从当前时间点重新起播。");

        // HDR
        if (j.toneMap) {
            sectionTitle("HDR 色彩");
            final String hdr = j.hdr == null || j.hdr.isEmpty() ? "HDR" : j.hdr;
            if (j.canRelay) {
                TvUi.Flow cf = flowRow();
                TvUi.flowAdd(cf, TvUi.chip(this, "原画直通", !c.colorFix(), v -> {
                    c.setColorFix(false);
                    rebuildDrawer(false);
                }), 8, 8);
                TvUi.flowAdd(cf, TvUi.chip(this, "转码正色", c.colorFix(), v -> {
                    c.setColorFix(true);
                    rebuildDrawer(false);
                }), 8, 8);
                note("转码正色：" + hdr + " 色调映射为 SDR BT.709，画质略降但颜色正确；原画直通由设备负责 HDR 解码并交给系统显示。");
            } else {
                note("检测到 " + hdr + "，当前账号未开通 NAS 转发权限，只能 302 原画直通，无法进行色调映射转码。");
            }
        }

        // audio tracks
        if (j.probe != null && j.probe.audios != null && j.probe.audios.size() > 1) {
            sectionTitle("音轨（" + j.probe.audios.size() + "）");
            for (int i = 0; i < j.probe.audios.size(); i++) {
                final int idx = i;
                Models.StreamInfo a = j.probe.audios.get(i);
                boolean on = c.audioIndex() == i;
                StringBuilder sb = new StringBuilder();
                if (a.codecName != null && !a.codecName.isEmpty()) sb.append(a.codecName.toUpperCase(Locale.ROOT));
                else sb.append("未知编码");
                if (a.channels > 0) sb.append(" · ").append(a.channels).append("声道");
                if (a.profile != null && !a.profile.isEmpty()) sb.append(" · ").append(a.profile);
                if (a.bitDepth > 0 && a.codecName != null && a.codecName.toLowerCase(Locale.ROOT).contains("truehd")) sb.append(" · ").append(a.bitDepth).append("bit");
                if (on) sb.append(" · 当前音轨");
                drawerBody.addView(optionCard(Fmt.audioLabel(a, i), sb.toString(), on, () -> {
                    c.setAudio(idx);
                    rebuildDrawer(false);
                }));
            }
        }

        // skip intro / outro
        sectionTitle("跳过片头 / 片尾");
        final PlayerPrefs.Skip sk = c.getSkip();
        LinearLayout introCard = TvUi.panel2(this);
        introCard.addView(TvUi.tv(this, "片头结束位置：" + Fmt.fmtTime(sk.intro), 14, TvUi.TEXT, false));
        TvUi.Flow ir = TvUi.flow(this);
        ir.setPadding(0, TvUi.dp(8), 0, 0);
        TvUi.flowAdd(ir, TvUi.chip(this, "−5s", false, v -> patchSkip(c, sk, -5, 0)), 8, 8);
        TvUi.flowAdd(ir, TvUi.chip(this, "+5s", false, v -> patchSkip(c, sk, 5, 0)), 8, 8);
        TvUi.flowAdd(ir, TvUi.chip(this, "设为当前 " + Fmt.fmtTime(c.displayTime()), false, v -> {
            PlayerPrefs.Skip p = new PlayerPrefs.Skip();
            p.intro = (int) Math.max(0, Math.round(c.displayTime()));
            p.outro = sk.outro;
            c.setSkip(p);
            showToast("片头结束位置已设为 " + Fmt.fmtTime(p.intro));
            rebuildDrawer(false);
        }), 8, 8);
        introCard.addView(ir);
        LinearLayout.LayoutParams ilp = TvUi.matchWrap();
        ilp.bottomMargin = TvUi.dp(8);
        introCard.setLayoutParams(ilp);
        drawerBody.addView(introCard);
        note("播放超过 0.8 秒后会自动跳到片头结束位置；设为当前会用当前播放时间覆盖片头位置。");

        LinearLayout outroCard = TvUi.panel2(this);
        outroCard.addView(TvUi.tv(this, "片尾跳过位置：" + Fmt.fmtTime(sk.outro), 14, TvUi.TEXT, false));
        TvUi.Flow or = TvUi.flow(this);
        or.setPadding(0, TvUi.dp(8), 0, 0);
        TvUi.flowAdd(or, TvUi.chip(this, "−5s", false, v -> patchSkip(c, sk, 0, -5)), 8, 8);
        TvUi.flowAdd(or, TvUi.chip(this, "+5s", false, v -> patchSkip(c, sk, 0, 5)), 8, 8);
        double remain = Math.max(0, c.duration() - c.displayTime());
        TvUi.flowAdd(or, TvUi.chip(this, "设为剩余 " + Fmt.fmtTime(remain), false, v -> {
            PlayerPrefs.Skip p = new PlayerPrefs.Skip();
            p.intro = sk.intro;
            p.outro = (int) Math.max(0, Math.round(c.duration() - c.displayTime()));
            c.setSkip(p);
            showToast("片尾跳过位置已设为 " + Fmt.fmtTime(p.outro));
            rebuildDrawer(false);
        }), 8, 8);
        outroCard.addView(or);
        LinearLayout.LayoutParams olp = TvUi.matchWrap();
        olp.bottomMargin = TvUi.dp(8);
        outroCard.setLayoutParams(olp);
        drawerBody.addView(outroCard);
        note("快到片尾时：开启自动连播则直接进入下一集倒计时；否则跳到片尾前 0.4 秒。");

        // continuous playback
        sectionTitle("连续播放");
        TextView autoSw = TvUi.switchChip(this, "片尾自动连播下一集", c.prefs().autoNext(), true, v -> {
            c.prefs().setAutoNext(v);
            showToast(v ? "已开启自动连播" : "已关闭自动连播");
        });
        LinearLayout.LayoutParams aslp = TvUi.wrapWrap();
        aslp.bottomMargin = TvUi.dp(6);
        autoSw.setLayoutParams(aslp);
        drawerBody.addView(autoSw);
        TvUi.Flow cdFlow = flowRow();
        int curCd = c.prefs().nextCountdown();
        int[] cds = {3, 5, 10, 0};
        for (int sec : cds) {
            String label = sec == 0 ? "不自动倒计时" : sec + " 秒";
            TvUi.flowAdd(cdFlow, TvUi.chip(this, "倒计时 " + label, curCd == sec, v -> {
                c.prefs().setNextCountdown(sec);
                showToast("下一集倒计时：" + (sec == 0 ? "关闭" : sec + " 秒"));
                rebuildDrawer(false);
            }), 8, 8);
        }

        // zoom
        sectionTitle("画面缩放");
        TvUi.Flow zoomFlow = flowRow();
        TvUi.flowAdd(zoomFlow, TvUi.chip(this, "−10%", false, v -> {
            applyZoom(Math.max(1f, zoomNow - 0.1f), true);
            showToast("画面缩放 " + Math.round(zoomNow * 100) + "%");
            rebuildDrawer(false);
        }), 8, 8);
        TvUi.flowAdd(zoomFlow, TvUi.chip(this, "+10%", false, v -> {
            applyZoom(Math.min(3f, zoomNow + 0.1f), true);
            showToast("画面缩放 " + Math.round(zoomNow * 100) + "%");
            rebuildDrawer(false);
        }), 8, 8);
        TvUi.flowAdd(zoomFlow, TvUi.chip(this, "恢复 100%", false, v -> {
            applyZoom(1f, true);
            showToast("画面缩放已恢复 100%");
            rebuildDrawer(false);
        }), 8, 8);
        note("当前缩放 " + Math.round(zoomNow * 100) + "%（仅裁切画面，不改变视频流）");

        // quick actions
        sectionTitle("快捷操作");
        TvUi.Flow acts = flowRow();
        TvUi.flowAdd(acts, TvUi.chip(this, "字幕", false, v -> openDrawer("subs")), 8, 8);
        TvUi.flowAdd(acts, TvUi.chip(this, "选集 / 版本", false, v -> openDrawer("pick")), 8, 8);
        TvUi.flowAdd(acts, TvUi.chip(this, "从头播放", false, v -> {
            c.restart();
            showToast("已从头播放");
            closeDrawer();
        }), 8, 8);
        TvUi.flowAdd(acts, TvUi.chip(this, "复制播放地址", false, v -> copyPlayUrl()), 8, 8);
        if (externalUrlAvailable()) TvUi.flowAdd(acts, TvUi.chip(this, "外部播放器 302", false, v -> openExternalPlayer()), 8, 8);
        TvUi.flowAdd(acts, TvUi.chip(this, "截图", false, v -> takeScreenshot()), 8, 8);
        TvUi.flowAdd(acts, TvUi.chip(this, "退出播放", false, v -> finish()), 8, 8);

        // playback info
        sectionTitle("播放信息");
        LinearLayout infoCard = TvUi.panel2(this);
        kvRow(infoCard, "播放线路", stateLabel.isEmpty() ? "—" : stateLabel);
        if (j.reason != null && !j.reason.isEmpty()) kvRow(infoCard, "策略说明", j.reason);
        kvRow(infoCard, "视频流", Fmt.probeVideoDesc(j.probe) + (j.probePending ? "（探测中…）" : ""));
        kvRow(infoCard, "音频流", Fmt.probeAudioDesc(j.probe));
        if (j.encoderLabel != null && !j.encoderLabel.isEmpty()) kvRow(infoCard, "编码器", j.encoderLabel);
        if (j.size > 0) kvRow(infoCard, "文件大小", Fmt.fmtSize(j.size));
        kvRow(infoCard, "STRM", j.strm == null || j.strm.isEmpty() ? "未生成" : "已生成");
        kvRow(infoCard, "文件名", j.fileName == null ? "" : j.fileName);
        LinearLayout.LayoutParams iclp = TvUi.matchWrap();
        iclp.bottomMargin = TvUi.dp(8);
        infoCard.setLayoutParams(iclp);
        drawerBody.addView(infoCard);

        // remote help
        sectionTitle("遥控操作说明");
        note("确认 / 菜单键：显示或隐藏播放控制栏\n方向左 / 右：快退 / 快进（步长 10–90 秒可调，见下方设置）\n方向上（控制栏隐藏时）：打开播放设置\n控制栏中：方向键切换按钮 / 进度条，确认键执行\n媒体键：播放 / 暂停 / 快进 / 快退 / 上一集 / 下一集\n返回键：关闭面板 → 收起控制栏 → 退出确认");

        sectionTitle("快进步长（秒）");
        TvUi.Flow stepFlow = flowRow();
        int curStep = c.prefs().seekStep();
        int[] steps = {10, 15, 30, 60, 90};
        for (int st : steps) {
            TvUi.flowAdd(stepFlow, TvUi.chip(this, st + " 秒", curStep == st, v -> {
                c.prefs().setSeekStep(st);
                showToast("快进步长：" + st + " 秒");
                rebuildDrawer(false);
            }), 8, 8);
        }
        if (curStep != 10 && curStep != 15 && curStep != 30 && curStep != 60 && curStep != 90) {
            note("当前步长 " + curStep + " 秒（可在手机端设置中调整）");
        }
    }

    // ---------------- movie info drawer (ported from the phone player's 影片详情) ----------------
    private void buildInfoDrawer() {
        final Models.PlayInfo j = info;
        final PlayerController c = controller;
        if (j == null || c == null) {
            note("正在加载播放信息…");
            return;
        }
        final Models.ProbeInfo p = j.probe;

        // 标题卡片
        String title = isEmpty(j.title) ? "未知影片" : j.title;
        if ("tv".equals(j.mediaType) && (j.season > 0 || j.episode > 0)) {
            title += " · " + String.format(Locale.US, "S%02dE%02d", j.season, j.episode);
        }
        LinearLayout head = infoCard();
        head.addView(TvUi.tv(this, title, 17, TvUi.TEXT, true));
        StringBuilder tags = new StringBuilder("tv".equals(j.mediaType) ? "剧集" : "电影");
        if (j.episodeCount > 0) tags.append(" · 共 ").append(j.episodeCount).append(" 集");
        if (j.versionCount > 1) tags.append(" · ").append(j.versionCount).append(" 个版本");
        TextView tagTv = TvUi.hint(this, tags.toString());
        tagTv.setTextSize(12.5f);
        tagTv.setPadding(0, TvUi.dp(3), 0, 0);
        head.addView(tagTv);
        if (!isEmpty(j.fileName)) {
            TextView fnTv = TvUi.tv(this, j.fileName, 12.5f, TvUi.MUTED, false);
            fnTv.setPadding(0, TvUi.dp(8), 0, 0);
            head.addView(fnTv);
        }

        // 文件信息（码率优先取 ffprobe 的 format.bit_rate，缺失时按大小 / 时长估算）
        sectionTitle("文件信息");
        LinearLayout basic = infoCard();
        double dur = p != null && p.duration > 0 ? p.duration : (j.duration > 0 ? j.duration : c.duration());
        long size = j.size > 0 ? j.size : (p != null ? p.size : 0);
        long bitRate = p != null ? p.bitRate : 0;
        boolean estimated = false;
        if (bitRate <= 0 && size > 0 && dur > 0) {
            bitRate = Math.round(size * 8 / dur);
            estimated = true;
        }
        kvRow(basic, "时长", dur > 0 ? Fmt.fmtTime(dur) : "—");
        kvRow(basic, "文件大小", size > 0 ? Fmt.fmtSize(size) : "—");
        kvRow(basic, "总码率", Fmt.fmtBitrate(bitRate) + (estimated && bitRate > 0 ? "（按大小估算）" : ""));
        kvRow(basic, "容器格式", p == null ? "—" : firstNonEmpty(p.formatLong, p.format));
        if (p == null) {
            note(j.probePending ? "正在探测媒体信息（分辨率 / 编码 / 码率 / 音轨），完成后自动刷新…" : "暂无媒体探测信息。");
        }

        if (p != null) {
            // 视频流
            sectionTitle("视频流");
            if (p.video == null) {
                note("未检测到视频流信息。");
            } else {
                Models.StreamInfo v = p.video;
                LinearLayout vc = infoCard();
                if (v.width > 0 && v.height > 0) kvRow(vc, "分辨率", v.width + " × " + v.height);
                kvRow(vc, "编码", joinParts(upOrEmpty(v.codecName), v.profile));
                if (v.fps > 0) kvRow(vc, "帧率", Fmt.fmtFps(v.fps));
                if (!isEmpty(v.pixFmt)) kvRow(vc, "像素格式", v.pixFmt);
                if (v.bitDepth > 0) kvRow(vc, "位深", v.bitDepth + " bit");
                String hdr = isEmpty(v.hdrType) ? "" : v.hdrType.trim();
                if (hdr.isEmpty()) {
                    String ct = v.colorTransfer == null ? "" : v.colorTransfer.toLowerCase(Locale.ROOT);
                    if (ct.contains("smpte2084")) hdr = "HDR10 (PQ)";
                    else if (ct.contains("arib-std-b67")) hdr = "HLG";
                }
                if (!hdr.isEmpty() || v.dvProfile > 0) {
                    if (hdr.isEmpty()) hdr = "HDR";
                    if (v.dvProfile > 0) hdr += " · Profile " + v.dvProfile;
                    if (v.dvBlCompatId > 0) hdr += " · 兼容层 " + v.dvBlCompatId;
                    kvRow(vc, "HDR", hdr);
                }
                String color = joinParts(v.colorPrimaries, v.colorTransfer, v.colorSpace, v.colorRange);
                if (!color.isEmpty()) kvRow(vc, "色彩", color);
            }

            // 音频流（确认键切换音轨）
            int audioN = p.audios == null ? 0 : p.audios.size();
            sectionTitle("音频流" + (audioN > 0 ? "（" + audioN + "）" : ""));
            if (audioN == 0) {
                note("未检测到音频流信息。");
            } else {
                for (int i = 0; i < audioN; i++) {
                    final int idx = i;
                    Models.StreamInfo a = p.audios.get(i);
                    boolean on = c.audioIndex() == i;
                    StringBuilder sb = new StringBuilder();
                    appendPart(sb, upOrEmpty(a.codecName));
                    appendPart(sb, a.profile);
                    if (a.channels > 0) appendPart(sb, a.channels + " 声道");
                    appendPart(sb, a.channelLayout);
                    if (a.bitDepth > 0) appendPart(sb, a.bitDepth + " bit");
                    appendPart(sb, a.language);
                    appendPart(sb, a.title);
                    appendPart(sb, on ? "当前音轨" : "按确认键切换");
                    String label = Fmt.audioLabel(a, i);
                    drawerBody.addView(optionCard(label, sb.toString(), on, () -> {
                        if (c.audioIndex() != idx) {
                            c.setAudio(idx);
                            showToast("已切换音轨：" + label);
                        }
                        rebuildDrawer(false);
                    }));
                }
            }

            // 内嵌字幕
            sectionTitle("字幕");
            LinearLayout sc = infoCard();
            int subCount = p.subtitles == null ? 0 : p.subtitles.size();
            kvRow(sc, "内嵌轨", subCount > 0 ? subCount + " 条" : "无");
            SubtitleCtl subs = c.subs;
            String curSub = subs.stateLabel();
            if (SubtitleCtl.MODE_FILE.equals(subs.mode)) curSub += " · 偏移 " + subs.offsetText();
            kvRow(sc, "当前字幕", curSub);
        }

        // 播放策略
        sectionTitle("播放策略");
        LinearLayout pc = infoCard();
        kvRow(pc, "播放线路", stateLabel.isEmpty() ? "—" : stateLabel);
        kvRow(pc, "播放模式", modeText(j.mode));
        kvRow(pc, "请求画质", Fmt.qualityLabel(c.quality()));
        kvRow(pc, "当前倍速", rateLabel(c.rate()));
        if (!isEmpty(j.encoderLabel)) kvRow(pc, "编码器", j.encoderLabel);
        if (j.toneMap) kvRow(pc, "HDR 色调映射", c.colorFix() ? "已开启（转码正色）" : "关闭（HDR 原画直通）");
        if (!isEmpty(j.reason)) kvRow(pc, "策略说明", j.reason);
        kvRow(pc, "STRM", isEmpty(j.strm) ? "未生成" : "已生成");
    }

    private LinearLayout infoCard() {
        LinearLayout card = TvUi.panel2(this);
        card.setPadding(TvUi.dp(14), TvUi.dp(10), TvUi.dp(14), TvUi.dp(10));
        LinearLayout.LayoutParams lp = TvUi.matchWrap();
        lp.bottomMargin = TvUi.dp(8);
        card.setLayoutParams(lp);
        drawerBody.addView(card);
        return card;
    }

    private static String modeText(String mode) {
        if (mode == null) return "—";
        switch (mode) {
            case "direct": return "302 直连原画";
            case "remux": return "服务器无损转封装";
            case "transcode": return "服务器转码";
            default: return mode;
        }
    }

    private static String upOrEmpty(String s) {
        return s == null ? "" : s.toUpperCase(Locale.ROOT);
    }

    private static String firstNonEmpty(String... vals) {
        if (vals != null) {
            for (String v : vals) if (!isEmpty(v)) return v;
        }
        return "—";
    }

    private static String joinParts(String... vals) {
        StringBuilder sb = new StringBuilder();
        if (vals != null) for (String v : vals) appendPart(sb, v);
        return sb.toString();
    }

    private static void appendPart(StringBuilder sb, String v) {
        if (v == null || v.trim().isEmpty()) return;
        if (sb.length() > 0) sb.append(" · ");
        sb.append(v.trim());
    }

    private void patchSkip(PlayerController c, PlayerPrefs.Skip old, int dIntro, int dOutro) {
        PlayerPrefs.Skip p = new PlayerPrefs.Skip();
        p.intro = Math.max(0, old.intro + dIntro);
        p.outro = Math.max(0, old.outro + dOutro);
        c.setSkip(p);
        showToast("片头 " + Fmt.fmtTime(p.intro) + " · 片尾 " + Fmt.fmtTime(p.outro));
        rebuildDrawer(false);
    }

    // ---------------- pick drawer (episodes / versions / playlist) ----------------
    private void loadPlaylist() {
        if (playlistLoading || playlist != null) return;
        playlistLoading = true;
        if ("pick".equals(drawerType)) rebuildDrawer(false);
        core.async(() -> {
            Map<String, String> q = new LinkedHashMap<>();
            q.put("type", "all");
            q.put("sort", "added");
            q.put("page", "1");
            q.put("pageSize", "30");
            return core.meta.library(q);
        }, new Core.Cb<Models.LibraryResponse>() {
            @Override
            public void ok(Models.LibraryResponse r) {
                playlistLoading = false;
                playlist = r == null || r.items == null ? new ArrayList<>() : r.items;
                if ("pick".equals(drawerType)) rebuildDrawer(false);
            }

            @Override
            public void fail(ApiException e) {
                playlistLoading = false;
                playlist = new ArrayList<>();
                if ("pick".equals(drawerType)) rebuildDrawer(false);
            }
        });
    }

    private void buildPickDrawer() {
        final Models.PlayInfo j = info;
        if (j == null || controller == null) {
            note("正在加载播放信息…");
            return;
        }
        if ((j.prevId != null && !j.prevId.isEmpty()) || (j.nextId != null && !j.nextId.isEmpty())) {
            TvUi.Flow nav = flowRow();
            if (j.prevId != null && !j.prevId.isEmpty()) {
                TvUi.flowAdd(nav, TvUi.chip(this, "上一集", false, v -> switchItem(j.prevId)), 8, 8);
            }
            if (j.nextId != null && !j.nextId.isEmpty()) {
                TvUi.flowAdd(nav, TvUi.chip(this, "下一集", false, v -> {
                    Models.Episode ne = controller.nextEpisode();
                    if (ne != null) playNext(ne);
                    else switchItem(j.nextId);
                }), 8, 8);
            }
        }
        List<Models.LibVersion> vers = j.versions;
        if (vers != null && vers.size() > 1) {
            sectionTitle("版本（" + vers.size() + "）");
            for (Models.LibVersion v : vers) {
                final boolean on = v.id != null && v.id.equals(currentId);
                List<String> bits = new ArrayList<>();
                if (!isEmpty(v.resolution)) bits.add(v.resolution);
                if (!isEmpty(v.format)) bits.add(v.format);
                if (v.size > 0) bits.add(Fmt.fmtSize(v.size));
                if (v.tags != null && !v.tags.isEmpty()) bits.add(Fmt.joinNonEmpty(" · ", v.tags));
                if (v.score > 0) bits.add("评分 " + v.score);
                if (on) bits.add("当前播放");
                drawerBody.addView(optionCard(v.fileName == null || v.fileName.isEmpty() ? "版本" : v.fileName,
                        Fmt.joinNonEmpty(" · ", bits), on, () -> {
                            if (!on) switchItem(v.id);
                        }));
            }
        }
        List<Models.Episode> eps = j.episodes;
        if (eps != null && eps.size() > 1) {
            sectionTitle("剧集（" + eps.size() + "）");
            for (Models.Episode e : eps) {
                final boolean on = e.id != null && e.id.equals(currentId);
                List<String> bits = new ArrayList<>();
                if (e.duration > 0) bits.add(Fmt.fmtTime(e.duration));
                if (e.size > 0) bits.add(Fmt.fmtSize(e.size));
                if (e.duration > 0 && e.playPos > 0) {
                    int pct = (int) Math.min(100, Math.round(e.playPos / e.duration * 100));
                    bits.add("已看 " + pct + "%");
                }
                if (on) bits.add("当前播放");
                drawerBody.addView(optionCard(epLabel(e), Fmt.joinNonEmpty(" · ", bits), on, () -> {
                    if (!on) switchItem(e.id);
                }));
            }
            return;
        }
        if (vers != null && vers.size() > 1) return;
        sectionTitle("片单（最近添加）");
        if (playlistLoading) {
            LinearLayout row = TvUi.hbox(this);
            row.setPadding(0, TvUi.dp(8), 0, TvUi.dp(6));
            ProgressBar pb = new ProgressBar(this);
            pb.setIndeterminateTintList(ColorStateList.valueOf(TvUi.accent()));
            row.addView(pb, new LinearLayout.LayoutParams(TvUi.dp(22), TvUi.dp(22)));
            row.addView(TvUi.tv(this, " 正在加载片单…", 13.5f, TvUi.MUTED, false));
            drawerBody.addView(row);
            return;
        }
        if (playlist == null) {
            loadPlaylist();
            note("正在加载片单…");
            return;
        }
        if (playlist.isEmpty()) {
            note("片单为空，先去发现页转存一些影视吧。");
            return;
        }
        for (Models.LibCard it : playlist) {
            final boolean on = it.id != null && it.id.equals(currentId);
            List<String> bits = new ArrayList<>();
            if (it.year > 0) bits.add(String.valueOf(it.year));
            if ("tv".equals(it.mediaType)) bits.add("剧集");
            if (it.size > 0) bits.add(Fmt.fmtSize(it.size));
            if (on) bits.add("当前播放");
            drawerBody.addView(optionCard(it.title != null && !it.title.isEmpty() ? it.title : it.fileName,
                    Fmt.joinNonEmpty(" · ", bits), on, () -> {
                        if (!on) switchItem(it.id);
                    }));
        }
    }

    // ---------------- subtitle drawer ----------------
    private void buildSubsDrawer() {
        if (controller == null) return;
        final SubtitleCtl subs = controller.subs;
        sectionTitle("当前字幕");
        LinearLayout cur = TvUi.panel2(this);
        kvRow(cur, "状态", subs.stateLabel() + (SubtitleCtl.MODE_FILE.equals(subs.mode) ? " · 偏移 " + subs.offsetText() : ""));
        if (SubtitleCtl.MODE_FILE.equals(subs.mode) && subs.fileName != null && !subs.fileName.isEmpty()) {
            kvRow(cur, "文件", subs.fileName);
        }
        LinearLayout.LayoutParams clp = TvUi.matchWrap();
        clp.bottomMargin = TvUi.dp(8);
        cur.setLayoutParams(clp);
        drawerBody.addView(cur);

        TvUi.Flow offRow = flowRow();
        TvUi.flowAdd(offRow, TvUi.chip(this, "−5s", false, v -> {
            subs.addOffset(-5);
            showToast("字幕延迟 " + subs.offsetText());
            rebuildDrawer(false);
        }), 8, 8);
        TvUi.flowAdd(offRow, TvUi.chip(this, "−0.5s", false, v -> {
            subs.addOffset(-0.5);
            showToast("字幕延迟 " + subs.offsetText());
            rebuildDrawer(false);
        }), 8, 8);
        TvUi.flowAdd(offRow, TvUi.chip(this, "+0.5s", false, v -> {
            subs.addOffset(0.5);
            showToast("字幕延迟 " + subs.offsetText());
            rebuildDrawer(false);
        }), 8, 8);
        TvUi.flowAdd(offRow, TvUi.chip(this, "+5s", false, v -> {
            subs.addOffset(5);
            showToast("字幕延迟 " + subs.offsetText());
            rebuildDrawer(false);
        }), 8, 8);
        TvUi.flowAdd(offRow, TvUi.chip(this, "归零", false, v -> {
            subs.setOffset(0);
            showToast("字幕偏移已归零");
            rebuildDrawer(false);
        }), 8, 8);
        TvUi.Flow ctlRow = flowRow();
        TvUi.flowAdd(ctlRow, TvUi.chip(this, "关闭字幕", SubtitleCtl.MODE_OFF.equals(subs.mode), v -> {
            subs.disable();
            showToast("已关闭字幕");
            rebuildDrawer(false);
        }), 8, 8);
        note("字幕延迟调整为正值表示字幕延后出现（例如字幕偏早时设 +0.5s）。字幕选择与偏移会自动记忆，下次播放自动恢复。");

        sectionTitle("内嵌字幕轨");
        List<PlayerController.TextTrack> tracks = controller.embeddedTracks();
        if (tracks.isEmpty()) {
            note("未检测到内嵌字幕轨（部分视频需开始播放或完成媒体探测后才会出现）。");
        } else {
            TvUi.Flow tf = flowRow();
            for (PlayerController.TextTrack t : tracks) {
                boolean on = subs.useEmbeddedTrack() && subs.embeddedIndex == t.index;
                TvUi.flowAdd(tf, TvUi.chip(this, t.label, on, v -> {
                    subs.useEmbedded(t.index);
                    showToast("已切换内嵌字幕：" + t.label);
                    rebuildDrawer(false);
                }), 8, 8);
            }
        }

        sectionTitle("内封字幕轨（服务器提取）");
        if (Boolean.TRUE.equals(srvSubTracksLoaded) && srvSubTracks != null && !srvSubTracks.isEmpty()) {
            TvUi.Flow sf = flowRow();
            for (final Models.SubTrack t : srvSubTracks) {
                final String lbl = srvTrackLabel(t);
                boolean on = SubtitleCtl.MODE_FILE.equals(subs.mode) && lbl.equals(subs.label);
                TvUi.flowAdd(sf, TvUi.chip(this, t.usable ? lbl : lbl + " · 图形", on, v -> {
                    if (!t.usable) {
                        showToast("图形字幕（PGS/VOB）无法提取为文本字幕");
                        return;
                    }
                    extractServerSub(t, lbl);
                }), 8, 8);
            }
            if (srvExtractingIdx >= 0) {
                note("正在提取字幕轨（首次需读取整个文件，视文件大小可能需要几分钟），完成后自动加载…");
            } else {
                note("点击轨道即提取并加载；结果永久缓存，之后秒开。");
            }
        } else if (Boolean.TRUE.equals(srvSubTracksLoaded)) {
            note("该影片没有可提取的内封文本字幕轨。");
        } else if (Boolean.FALSE.equals(srvSubTracksLoaded)) {
            note("正在读取内封字幕轨列表…");
        } else {
            loadSrvSubTracks();
        }

        sectionTitle("在线搜索（OpenSubtitles）");
        if (Boolean.FALSE.equals(subKeyConfigured)) {
            note("未配置 OpenSubtitles API Key。可点击下方按钮直接保存，或前往 设置 → 播放与加速 配置。");
        }
        TvUi.Flow keyFlow = flowRow();
        TvUi.flowAdd(keyFlow, TvUi.chip(this, Boolean.TRUE.equals(subKeyConfigured) ? "更新 API Key" : "设置 API Key", false, v -> {
            promptInput("OpenSubtitles API Key", "输入 API Key", "", key -> saveSubKey(key));
        }), 8, 8);
        final String[][] langs = {{"中文+英文", "zh-CN,zh-TW,en"}, {"简体中文", "zh-CN"}, {"繁体中文", "zh-TW"}, {"英文", "en"}, {"全部语言", "all"}};
        TvUi.Flow lf = flowRow();
        for (String[] l : langs) {
            TvUi.flowAdd(lf, TvUi.chip(this, l[0], l[1].equals(subLang), v -> {
                subLang = l[1];
                if (controller != null) controller.prefs().setSubLang(subLang);
                rebuildDrawer(false);
            }), 8, 8);
        }
        final String[][] modes = {{"智能匹配", "auto"}, {"按文件名", "file"}, {"按片名", "title"}};
        TvUi.Flow mf = flowRow();
        for (String[] m : modes) {
            TvUi.flowAdd(mf, TvUi.chip(this, m[0], m[1].equals(subMode), v -> {
                subMode = m[1];
                if (controller != null) controller.prefs().setSubMode(subMode);
                rebuildDrawer(false);
            }), 8, 8);
        }
        if (!isEmpty(subQuery)) note("当前关键词：" + subQuery);
        TvUi.Flow searchFlow = flowRow();
        TvUi.flowAdd(searchFlow, TvUi.chip(this, "搜索字幕", false, v -> {
            promptInput("搜索字幕", "关键词（留空则自动使用片名 / 文件名）", subQuery == null ? "" : subQuery, q -> {
                subQuery = q == null ? "" : q.trim();
                doSubSearch();
            });
        }), 8, 8);
        if (!isEmpty(subQuery)) {
            TvUi.flowAdd(searchFlow, TvUi.chip(this, "清除关键词", false, v -> {
                subQuery = "";
                rebuildDrawer(false);
            }), 8, 8);
        }
        if (subSearching) {
            LinearLayout row = TvUi.hbox(this);
            row.setPadding(0, TvUi.dp(8), 0, TvUi.dp(6));
            ProgressBar pb = new ProgressBar(this);
            pb.setIndeterminateTintList(ColorStateList.valueOf(TvUi.accent()));
            row.addView(pb, new LinearLayout.LayoutParams(TvUi.dp(22), TvUi.dp(22)));
            row.addView(TvUi.tv(this, " 正在搜索字幕…", 13.5f, TvUi.MUTED, false));
            drawerBody.addView(row);
        } else {
            if (subMessage != null && !subMessage.isEmpty()) note(subMessage);
            if (subResults != null) {
                if (subResults.isEmpty()) {
                    note("未找到匹配的字幕，试试更换关键词或语言。");
                } else {
                    note("找到 " + subResults.size() + " 条结果，点击即可下载并加载：");
                    for (final Models.SubResult r : subResults) {
                        String title = !isEmpty(r.fileName) ? r.fileName : (!isEmpty(r.release) ? r.release : (r.title == null ? "字幕" : r.title));
                        List<String> bits = new ArrayList<>();
                        if (!isEmpty(r.langLabel)) bits.add(r.langLabel);
                        else if (!isEmpty(r.lang)) bits.add(r.lang);
                        if (r.downloads > 0) bits.add("下载 " + r.downloads);
                        if (r.ratings > 0) bits.add(String.format(Locale.US, "★ %.1f", r.ratings));
                        if (r.fps > 0) bits.add(String.format(Locale.US, "%.2f fps", r.fps));
                        if (r.hd) bits.add("HD");
                        if (r.year > 0) bits.add(String.valueOf(r.year));
                        drawerBody.addView(optionCard(title, Fmt.joinNonEmpty(" · ", bits), false, () -> downloadSub(r)));
                    }
                }
            }
        }

        sectionTitle("链接导入");
        TvUi.Flow urlFlow = flowRow();
        TvUi.flowAdd(urlFlow, TvUi.chip(this, "输入字幕链接", false, v -> {
            promptInput("字幕链接", "字幕直链或 ZIP 下载链接", subUrl == null ? "" : subUrl, u -> {
                subUrl = u == null ? "" : u.trim();
                fetchSubUrl(subUrl);
            });
        }), 8, 8);
        if (!isEmpty(subUrl)) {
            TvUi.flowAdd(urlFlow, TvUi.chip(this, "重新加载：" + shortText(subUrl, 24), false, v -> fetchSubUrl(subUrl)), 8, 8);
        }
        note("支持 SRT / ASS / SSA / VTT 文本字幕与 ZIP 压缩包；RAR 请解压后导入。自动识别 UTF-8 / UTF-16 / GB18030 编码。");

        sectionTitle("本地导入");
        TvUi.Flow localFlow = flowRow();
        TvUi.flowAdd(localFlow, TvUi.chip(this, "选择字幕文件（.srt / .ass / .ssa / .vtt）", false, v -> {
            if (docPicker != null) {
                try {
                    docPicker.launch(new String[]{"*/*"});
                } catch (RuntimeException e) {
                    showToast("当前设备没有可用的文件选择器，可改用链接导入");
                }
            }
        }), 8, 8);
    }

    private String srvTrackLabel(Models.SubTrack t) {
        List<String> bits = new ArrayList<>();
        if (!isEmpty(t.lang)) bits.add(t.lang);
        if (!isEmpty(t.title)) bits.add(t.title);
        if (bits.isEmpty() && !isEmpty(t.codec)) bits.add(t.codec);
        String j = Fmt.joinNonEmpty(" · ", bits);
        return j.isEmpty() ? ("字幕轨 " + (t.index + 1)) : j;
    }

    private void loadSrvSubTracks() {
        srvSubTracksLoaded = Boolean.FALSE; // loading
        core.async(() -> controller.subs.serverTracks(), new Core.Cb<Models.SubTrackList>() {
            @Override
            public void ok(Models.SubTrackList v) {
                srvSubTracksLoaded = Boolean.TRUE;
                srvSubTracks = v == null ? null : v.tracks;
                if ("subs".equals(drawerType)) rebuildDrawer(false);
            }

            @Override
            public void fail(ApiException e) {
                srvSubTracksLoaded = Boolean.TRUE;
                srvSubTracks = null;
            }
        });
    }

    private void extractServerSub(Models.SubTrack t, String label) {
        if (srvExtractingIdx >= 0) {
            showToast("已有字幕轨在提取中，请稍候");
            return;
        }
        srvExtractingIdx = t.index;
        rebuildDrawer(false);
        core.async(() -> {
            controller.subs.useServerTrack(t.index, label, null);
            return true;
        }, new Core.Cb<Boolean>() {
            @Override
            public void ok(Boolean v) {
                srvExtractingIdx = -1;
                showToast("内封字幕已加载：" + label);
                rebuildDrawer(false);
            }

            @Override
            public void fail(ApiException e) {
                srvExtractingIdx = -1;
                showToast("字幕提取失败：" + Ui.errText(e));
                rebuildDrawer(false);
            }
        });
    }

    private void saveSubKey(String key) {
        if (key == null || key.trim().isEmpty()) {
            showToast("请输入 OpenSubtitles API Key");
            return;
        }
        final String k = key.trim();
        core.async(() -> {
            core.meta.saveSubtitleKey(k);
            return true;
        }, new Core.Cb<Boolean>() {
            @Override
            public void ok(Boolean v) {
                subKeyConfigured = true;
                showToast("OpenSubtitles API Key 已保存");
                doSubSearch();
            }

            @Override
            public void fail(ApiException e) {
                showToast("保存失败：" + Ui.errText(e));
            }
        });
    }

    private void doSubSearch() {
        final PlayerController c = controller;
        if (c == null) return;
        if (subLang == null || subLang.isEmpty()) subLang = c.prefs().subLang();
        if (subMode == null || subMode.isEmpty()) subMode = c.prefs().subMode();
        final String q = subQuery == null ? "" : subQuery.trim();
        final String lang = subLang;
        final String mode = subMode;
        subSearching = true;
        subResults = null;
        subMessage = "";
        if ("subs".equals(drawerType)) rebuildDrawer(false);
        core.async(() -> c.subs.search(q, lang, mode), new Core.Cb<Models.SubSearchResponse>() {
            @Override
            public void ok(Models.SubSearchResponse r) {
                subSearching = false;
                if (controller != c) return;
                if (r == null) {
                    subMessage = "搜索失败：服务器未返回结果";
                    subKeyConfigured = false;
                } else {
                    subKeyConfigured = r.keyConfigured;
                    subResults = r.results == null ? new ArrayList<>() : r.results;
                    subMessage = r.message == null ? "" : r.message;
                    if (!r.keyConfigured && subMessage.isEmpty()) {
                        subMessage = "未配置 OpenSubtitles API Key，无法在线搜索字幕。";
                    }
                }
                if ("subs".equals(drawerType)) rebuildDrawer(false);
            }

            @Override
            public void fail(ApiException e) {
                subSearching = false;
                subMessage = "搜索失败：" + Ui.errText(e);
                if ("subs".equals(drawerType)) rebuildDrawer(false);
            }
        });
    }

    private void downloadSub(final Models.SubResult r) {
        final PlayerController c = controller;
        if (c == null) return;
        final String label = !isEmpty(r.langLabel) ? r.langLabel : (!isEmpty(r.lang) ? r.lang : r.fileName);
        showToast("正在下载字幕…");
        core.async(() -> {
            c.subs.download(r.fileId, label);
            return true;
        }, new Core.Cb<Boolean>() {
            @Override
            public void ok(Boolean v) {
                if (controller != c) return;
                showToast("字幕已下载并加载，下次播放自动显示");
                updateOsd();
                if ("subs".equals(drawerType)) rebuildDrawer(false);
            }

            @Override
            public void fail(ApiException e) {
                showToast("字幕下载失败：" + Ui.errText(e));
            }
        });
    }

    private void fetchSubUrl(final String url) {
        if (url == null || url.trim().isEmpty()) {
            showToast("请输入字幕链接");
            return;
        }
        final PlayerController c = controller;
        if (c == null) return;
        showToast("正在从链接加载字幕…");
        core.async(() -> {
            c.subs.fetchUrl(url.trim());
            return true;
        }, new Core.Cb<Boolean>() {
            @Override
            public void ok(Boolean v) {
                if (controller != c) return;
                showToast("已从链接加载字幕");
                updateOsd();
                if ("subs".equals(drawerType)) rebuildDrawer(false);
            }

            @Override
            public void fail(ApiException e) {
                showToast("字幕加载失败：" + Ui.errText(e));
            }
        });
    }

    private void importSubUri(final Uri uri) {
        core.io(() -> {
            try {
                byte[] data = readUriBytes(uri, 4 * 1024 * 1024);
                String name = queryDisplayName(uri);
                if (name == null || name.isEmpty()) name = "subtitle.srt";
                final String fname = name;
                final byte[] fdata = data;
                core.main(() -> applyLocalSub(fdata, fname));
            } catch (Exception e) {
                final String msg = ApiClient.safeMessage(e);
                core.main(() -> showToast("读取字幕文件失败：" + msg));
            }
        });
    }

    private void applyLocalSub(byte[] data, String name) {
        final PlayerController c = controller;
        if (c == null) return;
        try {
            c.subs.applyRaw(data, name, name);
            showToast("已加载本地字幕：" + name);
            updateOsd();
            if ("subs".equals(drawerType)) rebuildDrawer(false);
        } catch (ApiException e) {
            showToast(Ui.errText(e));
        }
    }

    private byte[] readUriBytes(Uri uri, int limit) throws Exception {
        InputStream in = getContentResolver().openInputStream(uri);
        if (in == null) throw new java.io.IOException("无法打开文件");
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n, total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > limit) throw new java.io.IOException("字幕文件过大（超过 4MB）");
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            try {
                in.close();
            } catch (Exception ignored) {
            }
        }
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor cur = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                int idx = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return cur.getString(idx);
            }
        } catch (RuntimeException ignored) {
        }
        String seg = uri.getLastPathSegment();
        if (seg != null && seg.contains("/")) seg = seg.substring(seg.lastIndexOf('/') + 1);
        return seg;
    }

    // ------------------------------------------------------------------
    // Quick actions: copy URL, external player, screenshot
    // ------------------------------------------------------------------
    private void copyText(String s) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("MetaStream", s));
        } catch (RuntimeException ignored) {
        }
    }

    private void copyPlayUrl() {
        if (controller == null) return;
        String url = controller.playUrl();
        if (url == null || url.isEmpty()) {
            showToast("暂无可用播放地址");
            return;
        }
        copyText(url);
        showToast("播放地址已复制");
    }

    private boolean externalUrlAvailable() {
        Models.PlayInfo j = info;
        return j != null && j.externalDirectUrl != null && !j.externalDirectUrl.isEmpty() && j.externalDirectUrl.contains("key=");
    }

    private void openExternalPlayer() {
        if (controller == null || info == null) return;
        String url = controller.directExternalURL(false);
        if (url == null || url.isEmpty()) {
            showToast("暂无外部播放地址");
            return;
        }
        copyText(url);
        try {
            Intent it = new Intent(Intent.ACTION_VIEW);
            it.setDataAndType(Uri.parse(url), "video/*");
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(Intent.createChooser(it, "选择外部播放器（已复制 302 地址）"));
        } catch (RuntimeException e) {
            showToast("未找到可用的外部播放器，302 地址已复制");
        }
    }

    private void takeScreenshot() {
        if (controller == null || info == null) return;
        final int t = (int) Math.floor(controller.displayTime());
        final String id = currentId;
        final String title = info.title == null || info.title.isEmpty() ? "frame" : info.title;
        final String safeTitle = title.replaceAll("[\\\\/:*?\"<>|]", "_");
        final String name = safeTitle + "_" + Fmt.fmtTime(t).replace(":", "-") + ".jpg";
        showToast("正在截取当前画面…");
        core.io(() -> {
            try {
                okhttp3.Request req = new okhttp3.Request.Builder()
                        .url(core.meta.frameUrl(id, t))
                        .header("User-Agent", Core.USER_AGENT)
                        .build();
                try (okhttp3.Response resp = core.api.okHttpClient().newCall(req).execute()) {
                    if (!resp.isSuccessful()) {
                        String err = "HTTP " + resp.code();
                        try {
                            if (resp.body() != null) {
                                String body = resp.body().string();
                                if (body != null && body.trim().startsWith("{")) {
                                    JsonObject o = core.api.gson.fromJson(body, JsonObject.class);
                                    if (o != null && o.has("error")) err = o.get("error").getAsString();
                                }
                            }
                        } catch (RuntimeException ignored) {
                        }
                        final String msg = err;
                        core.main(() -> showToast("截图失败：" + msg));
                        return;
                    }
                    byte[] bytes = resp.body() == null ? null : resp.body().bytes();
                    if (bytes == null || bytes.length == 0) {
                        core.main(() -> showToast("截图失败：服务器未返回画面"));
                        return;
                    }
                    core.main(() -> saveShot(bytes, name));
                }
            } catch (Exception e) {
                final String msg = ApiClient.safeMessage(e);
                core.main(() -> showToast("截图失败：" + msg));
            }
        });
    }

    private void saveShot(final byte[] bytes, final String name) {
        core.io(() -> {
            try {
                File base = getExternalFilesDir(Environment.DIRECTORY_PICTURES);
                if (base == null) throw new java.io.IOException("无法访问存储目录");
                File dir = new File(base, "MetaStream");
                if (!dir.exists() && !dir.mkdirs()) throw new java.io.IOException("无法创建截图目录");
                File f = new File(dir, name);
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    fos.write(bytes);
                }
                final String p = f.getAbsolutePath();
                core.main(() -> showToast("截图已保存：" + p));
            } catch (Exception e) {
                final String msg = ApiClient.safeMessage(e);
                core.main(() -> showToast("截图保存失败：" + msg));
            }
        });
    }
}
