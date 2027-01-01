package app.metastream.mobile;

import android.Manifest;
import android.app.Activity;
import android.app.PictureInPictureParams;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Rational;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.core.content.ContextCompat;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;
import app.metastream.core.ApiClient;
import app.metastream.core.ApiException;
import app.metastream.core.Core;
import app.metastream.core.Fmt;
import app.metastream.core.Models;
import app.metastream.core.PlayerController;
import app.metastream.core.PlayerPrefs;
import app.metastream.core.R;
import app.metastream.core.SubtitleCtl;
import app.metastream.core.Ui;
import com.google.android.material.button.MaterialButton;
import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Native phone player: Media3/ExoPlayer + bundled FFmpeg decoder, custom gesture layer,
 * timeline/chips control bar, settings / episodes+versions / subtitle sheets,
 * ISO cache progress & fatal recovery overlays, PiP, cast/share URL and frame screenshots.
 */
public class PlayerActivity extends AppCompatActivity {
    private static final int DARK_BG = 0xFF131A22;
    private static final int DARK_PANEL = 0xFF1B2531;
    private static final int DARK_TEXT = 0xFFE9EEF4;
    private static final int DARK_MUTED = 0xFF9AA7B5;
    private static final int DARK_BORDER = 0xFF2A3646;

    private Core core;
    private String currentId;
    private PlayerController controller;
    private boolean alive = true;

    // surfaces / chrome
    private FrameLayout root;
    private PlayerView playerView;
    private View gestureLayer;
    private TextView subtitleOverlay;
    private LinearLayout topBar;
    private LinearLayout bottomBar;
    private LinearLayout lockBtn;
    private ImageView lockIcon;
    private LinearLayout gestureHint;
    private TextView gestureHintTitle;
    private TextView gestureHintSub;
    private ProgressBar gestureHintBar;
    private LinearLayout bufferLayer;
    private ProgressBar bufferPb;
    private TextView bufferTitle;
    private TextView bufferDesc;
    private FrameLayout blockLayer;
    private LinearLayout blockBody;
    private FrameLayout nextOverlay;
    private TextView tvToast;
    private ImageView backIcon;
    private TextView titleTv;
    private TextView stateTv;
    private ImageView playPauseIcon;
    private ImageView prevIcon;
    private ImageView nextIcon;
    private TextView curTimeTv;
    private TextView totalTimeTv;
    private SeekBar seekBar;
    private ImageView fullBtn;
    private ImageView rateBtn;
    private ImageView qualityBtn;
    private ImageView audioBtn;
    private ImageView subBtn;
    private ImageView pickBtn;
    private boolean fullscreen = false;
    private ProgressBar isoBar;
    private TextView isoText;

    // state
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Models.PlayInfo info;
    private String stateKind = "";
    private String stateMode = "";
    private String stateLabel = "";
    private double posNow = 0;
    private double durNow = 0;
    private boolean playingNow = false;
    private boolean seeking = false;
    private boolean controlsVisible = true;
    private boolean locked = false;
    private boolean pipMode = false;
    private boolean wasPlayingBeforePause = false;
    private String blockMode = null; // null | "fatal" | "iso"
    private float zoomNow = 1f;
    private int videoW = 16, videoH = 9;

    // overlays sheets
    private FrameLayout sheetOverlay;
    private LinearLayout sheetBody;
    private ScrollView sheetScroll;
    private String sheetType = "";
    private FrameLayout modalOverlay;

    // next episode countdown
    private Runnable countdownRun;
    private int countdownLeft = 0;
    private Models.Episode countdownEp;
    private boolean countdownAuto = false;
    private TextView countdownTv;

    // subtitles sheet state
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

    // pick sheet playlist (movies)
    private List<Models.LibCard> playlist = null;
    private boolean playlistLoading = false;

    // screenshot
    private byte[] pendingShot;
    private String pendingShotName;
    private ActivityResultLauncher<String[]> docPicker;
    private ActivityResultLauncher<String> permLauncher;

    // toast
    private final Runnable toastHide = () -> Ui.visible(tvToast, false);

    // gesture state
    private int gMode = 0; // 0 none, 1 seek, 2 volume, 3 brightness, 4 zoom
    private float gDownX, gDownY;
    private long gDownTime;
    private double gStartPos, gSeekTarget;
    private float gStartVol, gStartBright, gZoomBase, gPinchBase;
    private boolean gLongPress = false, gMoved = false;
    private long gLastTapTime = 0;
    private float gLastTapX, gLastTapY;
    private float gRateBeforeLong = 1f;
    private Runnable singleTapRun;

    private final Runnable hideRun = () -> {
        if (locked || seeking || blockMode != null || sheetOverlay != null) return;
        if (nextOverlay != null && nextOverlay.getVisibility() == View.VISIBLE) return;
        hideControls();
    };

    private final Runnable longPressRun = () -> {
        if (locked || gMode != 0 || gMoved || gLongPress) return;
        if (controller == null || info == null) return;
        gLongPress = true;
        gRateBeforeLong = (float) controller.rate();
        controller.setRate(3.0, true);
        showToast("3× 快进中，松开恢复");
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
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        setContentView(root);
        zoomNow = 1f;
        buildUi();
        docPicker = registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
            if (uri != null) importSubUri(uri);
        });
        permLauncher = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            if (granted && pendingShot != null) {
                final byte[] b = pendingShot;
                final String n = pendingShotName;
                pendingShot = null;
                pendingShotName = null;
                persistShot(b, n);
            } else if (!granted) {
                pendingShot = null;
                pendingShotName = null;
                showToast("需要存储权限才能保存截图");
            }
        });
        startItem(currentId);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pipMode) return;
        if (wasPlayingBeforePause && controller != null) {
            wasPlayingBeforePause = false;
            controller.play();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (!pipMode && controller != null) {
            wasPlayingBeforePause = controller.isPlaying();
            controller.pause();
            controller.onHostPause();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (!pipMode && controller != null) controller.onHostStop();
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        pipMode = isInPictureInPictureMode;
        if (pipMode) {
            closeSheet();
            closeModal();
            cancelCountdown();
            Ui.visible(nextOverlay, false);
            hideControls();
            Ui.visible(lockBtn, false);
            Ui.visible(gestureHint, false);
            Ui.visible(subtitleOverlay, false);
            Ui.visible(topBar, false);
            Ui.visible(bottomBar, false);
        } else {
            Ui.visible(lockBtn, !locked);
            showControls();
        }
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
        if (nextOverlay != null && nextOverlay.getVisibility() == View.VISIBLE) {
            hideNextOverlay();
            return;
        }
        if (fullscreen) {
            toggleFullscreen();
            return;
        }
        finish();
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
        closeModal();
        closeSheet();
        cancelCountdown();
        hideNextOverlay();
        hideGestureHint();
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
        locked = false;
        updateLockUi();
        titleTv.setText("正在加载…");
        stateTv.setText("");
        stateTv.setVisibility(View.GONE);
        curTimeTv.setText("00:00");
        totalTimeTv.setText("--:--");
        seekBar.setProgress(0);
        playPauseIcon.setImageResource(R.drawable.ic_play);
        if (subBtn != null) subBtn.setColorFilter(Color.WHITE);
        prevIcon.setVisibility(View.GONE);
        nextIcon.setVisibility(View.GONE);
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
        applyZoom(zoomNow, false);
        final PlayerController c = new PlayerController(core, id, "mobile", listener);
        controller = c;
        c.attachView(playerView);
        zoomNow = c.prefs().zoom();
        applyZoom(zoomNow, false);
        controlsVisible = true;
        topBar.setVisibility(View.VISIBLE);
        bottomBar.setVisibility(View.VISIBLE);
        if (!pipMode) lockBtn.setVisibility(View.VISIBLE);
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
        closeSheet();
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
            prevIcon.setVisibility(j.prevId != null && !j.prevId.isEmpty() ? View.VISIBLE : View.GONE);
            nextIcon.setVisibility(j.nextId != null && !j.nextId.isEmpty() ? View.VISIBLE : View.GONE);
            updateChips();
            if (j.probe != null && j.probe.video != null && j.probe.video.width > 0 && j.probe.video.height > 0) {
                videoW = j.probe.video.width;
                videoH = j.probe.video.height;
            }
            if ("settings".equals(sheetType) || "pick".equals(sheetType) || "info".equals(sheetType)) rebuildSheet();
        }

        @Override
        public void onState(String kind, String mode, String label) {
            stateKind = kind == null ? "" : kind;
            stateMode = mode == null ? "" : mode;
            stateLabel = label == null ? "" : label;
            if ("iso".equals(blockMode)) {
                blockMode = null;
                blockLayer.setVisibility(View.GONE);
            }
            if (!stateLabel.isEmpty()) {
                stateTv.setText(stateLabel);
                stateTv.setVisibility(View.VISIBLE);
            }
        }

        @Override
        public void onBuffer(boolean show, String title, String desc, boolean blocking) {
            if ("iso".equals(blockMode)) {
                if (!show) {
                    blockMode = null;
                    blockLayer.setVisibility(View.GONE);
                }
                return;
            }
            if (blockMode != null) return;
            if (!show) {
                bufferLayer.setVisibility(View.GONE);
                bufferLayer.setClickable(false);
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
            boolean playChanged = playingNow != playing;
            posNow = pos;
            durNow = duration;
            playingNow = playing;
            if (playChanged) playPauseIcon.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
            if (!seeking) {
                setTextIfChanged(curTimeTv, Fmt.fmtTime(pos));
                setTextIfChanged(totalTimeTv, duration > 0 ? Fmt.fmtTime(duration) : "--:--");
                int progress = duration > 0
                        ? (int) Math.max(0, Math.min(1000, Math.round(pos / duration * 1000))) : 0;
                setProgressIfChanged(seekBar, progress);
            }
            if (!playing && !locked && blockMode == null && sheetOverlay == null
                    && nextOverlay.getVisibility() != View.VISIBLE && !controlsVisible && !pipMode) {
                showControls();
            }
            if (subtitleOverlay.getVisibility() == View.VISIBLE && controller != null && SubtitleCtl.MODE_FILE.equals(controller.subs.mode)) {
                setSubtitleText(controller.subs.textAt(pos));
            }
        }

        @Override
        public void onFatal(String message, int at, boolean directFailed, boolean canServerFallback, boolean canSoftware) {
            showFatalBlock(message, directFailed, canServerFallback, canSoftware);
        }

        @Override
        public void onFatalCleared() {
            if ("fatal".equals(blockMode)) {
                blockMode = null;
                blockLayer.setVisibility(View.GONE);
            }
            if (blockMode == null) showControls();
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
            updateChips();
            if ("subs".equals(sheetType) || "info".equals(sheetType)) rebuildSheet();
        }

        @Override
        public void onSubtitleText(String text) {
            setSubtitleText(text);
        }

        @Override
        public void onEmbeddedTracksChanged() {
            if ("subs".equals(sheetType)) rebuildSheet();
        }

        @Override
        public void onRate(double rate) {
            updateChips();
            if ("settings".equals(sheetType) || "info".equals(sheetType)) rebuildSheet();
        }

        @Override
        public void onColorFix(boolean v) {
            if ("settings".equals(sheetType) || "info".equals(sheetType)) rebuildSheet();
        }

        @Override
        public void onAudio(int idx) {
            updateChips();
            if ("settings".equals(sheetType) || "info".equals(sheetType)) rebuildSheet();
        }

        @Override
        public void onSkip(PlayerPrefs.Skip s) {
            if ("settings".equals(sheetType)) rebuildSheet();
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
    // UI construction
    // ------------------------------------------------------------------
    private void buildUi() {
        playerView = new PlayerView(this);
        playerView.setBackgroundColor(Color.BLACK);
        playerView.setUseController(false);
        playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
        playerView.setShutterBackgroundColor(Color.BLACK);
        root.addView(playerView, matchFrame());

        subtitleOverlay = new TextView(this);
        subtitleOverlay.setTextColor(Color.WHITE);
        subtitleOverlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        subtitleOverlay.setGravity(Gravity.CENTER);
        subtitleOverlay.setLineSpacing(0, 1.2f);
        subtitleOverlay.setShadowLayer(4f, 0, 2f, 0xCC000000);
        subtitleOverlay.setBackground(Ui.roundRect(this, 0x80000000, 8));
        subtitleOverlay.setPadding(dp(12), dp(5), dp(12), dp(5));
        subtitleOverlay.setVisibility(View.GONE);
        subtitleOverlay.setClickable(false);
        FrameLayout.LayoutParams subLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        subLp.bottomMargin = dp(118);
        subLp.leftMargin = dp(24);
        subLp.rightMargin = dp(24);
        root.addView(subtitleOverlay, subLp);

        gestureLayer = new View(this);
        gestureLayer.setBackgroundColor(Color.TRANSPARENT);
        gestureLayer.setOnTouchListener(new GestureTouch());
        root.addView(gestureLayer, matchFrame());

        // ---- top bar ----
        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(6), dp(10), dp(12), dp(18));
        topBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xD9000000, 0x00000000}));
        backIcon = new ImageView(this);
        backIcon.setImageResource(R.drawable.ic_back);
        backIcon.setColorFilter(Color.WHITE);
        backIcon.setPadding(dp(10), dp(10), dp(10), dp(10));
        backIcon.setOnClickListener(v -> finish());
        topBar.addView(backIcon, new LinearLayout.LayoutParams(dp(42), dp(42)));
        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleTv = new TextView(this);
        titleTv.setTextColor(Color.WHITE);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setMaxLines(1);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        titleBox.addView(titleTv);
        stateTv = new TextView(this);
        stateTv.setTextColor(0xCCFFFFFF);
        stateTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        stateTv.setMaxLines(1);
        stateTv.setEllipsize(TextUtils.TruncateAt.END);
        stateTv.setVisibility(View.GONE);
        titleBox.addView(stateTv);
        topBar.addView(titleBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        topLp.gravity = Gravity.TOP;
        root.addView(topBar, topLp);

        // ---- bottom bar ----
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setPadding(dp(12), dp(26), dp(12), dp(16));
        bottomBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x00000000, 0xB3000000, 0xF2000000}));
        LinearLayout seekRow = new LinearLayout(this);
        seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        curTimeTv = new TextView(this);
        curTimeTv.setText("00:00");
        curTimeTv.setTextColor(Color.WHITE);
        curTimeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        curTimeTv.setGravity(Gravity.CENTER);
        curTimeTv.setMinWidth(dp(52));
        seekRow.addView(curTimeTv);
        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        seekBar.setProgressTintList(ColorStateList.valueOf(Widgets.accent()));
        seekBar.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        seekBar.setProgressBackgroundTintList(ColorStateList.valueOf(0x55FFFFFF));
        seekBar.setPadding(0, 0, 0, 0);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser && durNow > 0) {
                    curTimeTv.setText(Fmt.fmtTime(durNow * progress / 1000.0));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                seeking = true;
                handler.removeCallbacks(hideRun);
                if (controlsVisible) {
                    // keep controls visible while scrubbing
                    topBar.setVisibility(View.VISIBLE);
                    bottomBar.setVisibility(View.VISIBLE);
                }
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                seeking = false;
                double target = durNow > 0 ? durNow * sb.getProgress() / 1000.0 : 0;
                if (controller != null) controller.seekTo(target);
                scheduleHide();
            }
        });
        seekRow.addView(seekBar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        totalTimeTv = new TextView(this);
        totalTimeTv.setText("--:--");
        totalTimeTv.setTextColor(Color.WHITE);
        totalTimeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        totalTimeTv.setGravity(Gravity.CENTER);
        totalTimeTv.setMinWidth(dp(52));
        seekRow.addView(totalTimeTv);
        bottomBar.addView(seekRow);

        LinearLayout ctrlRow = new LinearLayout(this);
        ctrlRow.setOrientation(LinearLayout.HORIZONTAL);
        ctrlRow.setGravity(Gravity.CENTER_VERTICAL);
        playPauseIcon = iconButton(R.drawable.ic_play, 40, v -> {
            if (controller != null) controller.toggle();
            showControls();
        });
        ctrlRow.addView(playPauseIcon);
        prevIcon = iconButton(R.drawable.ic_skip_prev, 36, v -> {
            if (controller != null && info != null && info.prevId != null && !info.prevId.isEmpty()) {
                showToast("正在播放上一集");
                switchItem(info.prevId);
            }
        });
        prevIcon.setVisibility(View.GONE);
        ctrlRow.addView(prevIcon);
        nextIcon = iconButton(R.drawable.ic_skip_next, 36, v -> {
            if (controller != null && info != null && info.nextId != null && !info.nextId.isEmpty()) {
                showToast("正在播放下一集");
                switchItem(info.nextId);
            }
        });
        nextIcon.setVisibility(View.GONE);
        ctrlRow.addView(nextIcon);
        // icon-only secondary controls: 倍速 / 画质 / 音轨 / 字幕 / 选集 / 设置 (labels live in the sheets)
        LinearLayout iconRow = new LinearLayout(this);
        iconRow.setOrientation(LinearLayout.HORIZONTAL);
        iconRow.setGravity(Gravity.CENTER_VERTICAL);
        rateBtn = iconButton(R.drawable.ic_speed, 34, v -> openSettingsSheet());
        qualityBtn = iconButton(R.drawable.ic_hd, 34, v -> openSettingsSheet());
        audioBtn = iconButton(R.drawable.ic_audio, 34, v -> openSettingsSheet());
        audioBtn.setVisibility(View.GONE);
        subBtn = iconButton(R.drawable.ic_subtitles, 34, v -> openSubsSheet());
        pickBtn = iconButton(R.drawable.ic_list, 34, v -> openPickSheet());
        ImageView infoBtn = iconButton(R.drawable.ic_info, 34, v -> openInfoSheet());
        ImageView settingsBtn = iconButton(R.drawable.ic_settings, 34, v -> openSettingsSheet());
        iconRow.addView(rateBtn);
        iconRow.addView(qualityBtn);
        iconRow.addView(audioBtn);
        iconRow.addView(subBtn);
        iconRow.addView(pickBtn);
        iconRow.addView(infoBtn);
        iconRow.addView(settingsBtn);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(iconRow);
        LinearLayout.LayoutParams hslp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hslp.leftMargin = dp(4);
        ctrlRow.addView(hs, hslp);
        fullBtn = iconButton(R.drawable.ic_fullscreen, 36, v -> toggleFullscreen());
        ctrlRow.addView(fullBtn);
        bottomBar.addView(ctrlRow);
        FrameLayout.LayoutParams botLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        botLp.gravity = Gravity.BOTTOM;
        root.addView(bottomBar, botLp);

        // ---- lock button ----
        lockBtn = new LinearLayout(this);
        lockBtn.setGravity(Gravity.CENTER);
        lockBtn.setBackground(Ui.circle(0x80000000));
        lockIcon = new ImageView(this);
        lockIcon.setImageResource(R.drawable.ic_lock_open);
        lockIcon.setColorFilter(Color.WHITE);
        lockBtn.addView(lockIcon, new LinearLayout.LayoutParams(dp(20), dp(20)));
        lockBtn.setOnClickListener(v -> toggleLock());
        FrameLayout.LayoutParams lockLp = new FrameLayout.LayoutParams(dp(40), dp(40));
        lockLp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        lockLp.leftMargin = dp(8);
        root.addView(lockBtn, lockLp);

        // ---- gesture hint pill ----
        gestureHint = new LinearLayout(this);
        gestureHint.setOrientation(LinearLayout.VERTICAL);
        gestureHint.setGravity(Gravity.CENTER);
        gestureHint.setBackground(Ui.roundRect(this, 0xCC000000, 12));
        gestureHint.setPadding(dp(20), dp(12), dp(20), dp(12));
        gestureHint.setVisibility(View.GONE);
        gestureHint.setClickable(false);
        gestureHintTitle = new TextView(this);
        gestureHintTitle.setTextColor(Color.WHITE);
        gestureHintTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        gestureHintTitle.setTypeface(Typeface.DEFAULT_BOLD);
        gestureHintTitle.setGravity(Gravity.CENTER);
        gestureHint.addView(gestureHintTitle);
        gestureHintBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        gestureHintBar.setMax(100);
        gestureHintBar.setProgressTintList(ColorStateList.valueOf(Widgets.accent()));
        gestureHintBar.setProgressBackgroundTintList(ColorStateList.valueOf(0x55FFFFFF));
        LinearLayout.LayoutParams ghblp = new LinearLayout.LayoutParams(dp(160), dp(10));
        ghblp.topMargin = dp(8);
        gestureHint.addView(gestureHintBar, ghblp);
        gestureHintSub = new TextView(this);
        gestureHintSub.setTextColor(0xDDFFFFFF);
        gestureHintSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        gestureHintSub.setGravity(Gravity.CENTER);
        gestureHintSub.setPadding(0, dp(4), 0, 0);
        gestureHint.addView(gestureHintSub);
        FrameLayout.LayoutParams ghlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ghlp.gravity = Gravity.CENTER;
        root.addView(gestureHint, ghlp);

        // ---- buffer layer ----
        bufferLayer = new LinearLayout(this);
        bufferLayer.setOrientation(LinearLayout.VERTICAL);
        bufferLayer.setGravity(Gravity.CENTER);
        bufferLayer.setPadding(dp(24), dp(18), dp(24), dp(18));
        bufferLayer.setVisibility(View.GONE);
        bufferPb = new ProgressBar(this);
        bufferPb.setIndeterminateTintList(ColorStateList.valueOf(Color.WHITE));
        bufferLayer.addView(bufferPb, new LinearLayout.LayoutParams(dp(34), dp(34)));
        bufferTitle = new TextView(this);
        bufferTitle.setTextColor(Color.WHITE);
        bufferTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        bufferTitle.setTypeface(Typeface.DEFAULT_BOLD);
        bufferTitle.setGravity(Gravity.CENTER);
        bufferTitle.setPadding(0, dp(12), 0, 0);
        bufferLayer.addView(bufferTitle);
        bufferDesc = new TextView(this);
        bufferDesc.setTextColor(0xCCFFFFFF);
        bufferDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        bufferDesc.setGravity(Gravity.CENTER);
        bufferDesc.setPadding(0, dp(6), 0, 0);
        bufferDesc.setLineSpacing(0, 1.25f);
        bufferLayer.addView(bufferDesc);
        root.addView(bufferLayer, matchFrame());

        // ---- block layer (fatal / iso) ----
        blockLayer = new FrameLayout(this);
        blockLayer.setBackgroundColor(0xF20A0D12);
        blockLayer.setVisibility(View.GONE);
        blockLayer.setClickable(true);
        ScrollView blockScroll = new ScrollView(this);
        blockScroll.setFillViewport(true);
        blockBody = new LinearLayout(this);
        blockBody.setOrientation(LinearLayout.VERTICAL);
        blockBody.setGravity(Gravity.CENTER_HORIZONTAL);
        blockBody.setPadding(dp(22), dp(64), dp(22), dp(32));
        blockScroll.addView(blockBody);
        blockLayer.addView(blockScroll, matchFrame());
        root.addView(blockLayer, matchFrame());

        // ---- next overlay ----
        nextOverlay = new FrameLayout(this);
        nextOverlay.setBackgroundColor(0xB3000000);
        nextOverlay.setVisibility(View.GONE);
        nextOverlay.setClickable(true);
        root.addView(nextOverlay, matchFrame());

        // ---- toast ----
        tvToast = new TextView(this);
        tvToast.setTextColor(Color.WHITE);
        tvToast.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tvToast.setGravity(Gravity.CENTER);
        tvToast.setBackground(Ui.roundRect(this, 0xE61B2531, 20));
        tvToast.setPadding(dp(16), dp(9), dp(16), dp(9));
        tvToast.setVisibility(View.GONE);
        tvToast.setClickable(false);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        tlp.topMargin = dp(72);
        tlp.leftMargin = dp(24);
        tlp.rightMargin = dp(24);
        root.addView(tvToast, tlp);
    }

    private FrameLayout.LayoutParams matchFrame() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private int dp(int v) {
        return Ui.dp(this, v);
    }

    private ImageView iconButton(int resId, int sizeDp, View.OnClickListener click) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(resId);
        iv.setColorFilter(Color.WHITE);
        iv.setPadding(dp(6), dp(6), dp(6), dp(6));
        iv.setOnClickListener(click);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return iv;
    }

    private TextView pChip(String label, boolean on, View.OnClickListener click) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(on ? (Widgets.isDarkColor(Widgets.accent()) ? Color.WHITE : 0xFF06110E) : DARK_TEXT);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        t.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(16));
        d.setColor(on ? Widgets.accent() : 0x22FFFFFF);
        if (!on) d.setStroke(Math.max(1, dp(1)), DARK_BORDER);
        t.setBackground(d);
        t.setPadding(dp(12), dp(7), dp(12), dp(7));
        t.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(6);
        lp.bottomMargin = dp(6);
        t.setLayoutParams(lp);
        return t;
    }

    private MaterialButton pBtn(String label, boolean primary, View.OnClickListener click) {
        MaterialButton b = new MaterialButton(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(12.5f);
        b.setCornerRadius(dp(10));
        b.setInsetTop(0);
        b.setInsetBottom(0);
        b.setMinHeight(dp(38));
        b.setMinWidth(0);
        b.setPadding(dp(12), dp(6), dp(12), dp(6));
        if (primary) {
            b.setBackgroundTintList(ColorStateList.valueOf(Widgets.accent()));
            b.setTextColor(Widgets.isDarkColor(Widgets.accent()) ? Color.WHITE : 0xFF06110E);
        } else {
            b.setBackgroundTintList(ColorStateList.valueOf(0x22FFFFFF));
            b.setTextColor(DARK_TEXT);
        }
        b.setOnClickListener(click);
        return b;
    }

    private TextView pText(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.22f);
        return t;
    }

    private void pSection(String title) {
        TextView t = pText(title, 14f, Color.WHITE, true);
        t.setPadding(0, dp(14), 0, dp(8));
        sheetBody.addView(t);
    }

    private void pNote(String s) {
        TextView t = pText(s, 11.5f, DARK_MUTED, false);
        t.setPadding(0, dp(2), 0, dp(6));
        sheetBody.addView(t);
    }

    private void pKv(String k, String v) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(4), 0, dp(4));
        TextView kt = pText(k, 12f, DARK_MUTED, false);
        kt.setMinWidth(dp(72));
        row.addView(kt);
        TextView vt = pText(v == null || v.isEmpty() ? "—" : v, 12f, DARK_TEXT, false);
        row.addView(vt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sheetBody.addView(row);
    }

    private LinearLayout pCard() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.roundRectStroke(this, DARK_PANEL, DARK_BORDER, 12, 1));
        c.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        c.setLayoutParams(lp);
        return c;
    }

    private Widgets.Flow pFlow() {
        Widgets.Flow f = new Widgets.Flow(this);
        f.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return f;
    }

    private EditText darkInput(String hint, String value, int inputType) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(0xB39AA7B5);
        e.setTextColor(Color.WHITE);
        e.setTextSize(13.5f);
        if (value != null) e.setText(value);
        e.setInputType(inputType);
        e.setSingleLine((inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0);
        e.setBackground(Ui.roundRectStroke(this, DARK_PANEL, DARK_BORDER, 10, 1));
        e.setPadding(dp(10), dp(9), dp(10), dp(9));
        e.setMinHeight(dp(42));
        return e;
    }

    // ------------------------------------------------------------------
    // Chrome state helpers
    // ------------------------------------------------------------------
    private static void setTextIfChanged(TextView view, String text) {
        if (view != null && !TextUtils.equals(view.getText(), text)) view.setText(text);
    }

    private static void setProgressIfChanged(SeekBar bar, int progress) {
        if (bar != null && bar.getProgress() != progress) bar.setProgress(progress);
    }

    private void showBuffer(String title, String desc, boolean blocking) {
        if (blockMode != null) return;
        bufferLayer.setVisibility(View.VISIBLE);
        bufferLayer.setBackgroundColor(blocking ? 0x99000000 : 0x00000000);
        bufferLayer.setClickable(blocking);
        bufferTitle.setText(title == null ? "" : title);
        bufferTitle.setVisibility(TextUtils.isEmpty(title) ? View.GONE : View.VISIBLE);
        bufferDesc.setText(desc == null ? "" : desc);
        bufferDesc.setVisibility(TextUtils.isEmpty(desc) ? View.GONE : View.VISIBLE);
        bufferPb.setVisibility(View.VISIBLE);
        if (blocking) {
            hideControls();
        }
    }

    private void showToast(String msg) {
        if (msg == null || msg.isEmpty() || tvToast == null) return;
        tvToast.setText(msg);
        tvToast.setVisibility(View.VISIBLE);
        tvToast.bringToFront();
        handler.removeCallbacks(toastHide);
        handler.postDelayed(toastHide, 2300);
    }

    private void showGestureHint(String title, String sub, Integer progress) {
        if (gestureHint == null) return;
        gestureHintTitle.setText(title);
        if (sub == null || sub.isEmpty()) {
            gestureHintSub.setVisibility(View.GONE);
        } else {
            gestureHintSub.setText(sub);
            gestureHintSub.setVisibility(View.VISIBLE);
        }
        if (progress == null) {
            gestureHintBar.setVisibility(View.GONE);
        } else {
            gestureHintBar.setVisibility(View.VISIBLE);
            gestureHintBar.setProgress(Math.max(0, Math.min(100, progress)));
        }
        gestureHint.setVisibility(View.VISIBLE);
        gestureHint.bringToFront();
        if (tvToast != null && tvToast.getVisibility() == View.VISIBLE) tvToast.bringToFront();
    }

    private void hideGestureHint() {
        Ui.visible(gestureHint, false);
    }

    private void updateChips() {
        if (controller == null) return;
        Models.PlayInfo j = info;
        int audioCount = j != null && j.probe != null && j.probe.audios != null ? j.probe.audios.size() : 0;
        if (audioBtn != null) audioBtn.setVisibility(audioCount > 1 ? View.VISIBLE : View.GONE);
        SubtitleCtl subs = controller.subs;
        if (subBtn != null) subBtn.setColorFilter(SubtitleCtl.MODE_OFF.equals(subs.mode) ? Color.WHITE : Widgets.accent());
    }

    /** Toggles landscape fullscreen (rotates the player; the activity handles config changes itself). */
    private void toggleFullscreen() {
        fullscreen = !fullscreen;
        applyFullscreenOrientation();
        if (fullBtn != null) fullBtn.setImageResource(fullscreen ? R.drawable.ic_fullscreen_exit : R.drawable.ic_fullscreen);
        Ui.enterImmersive(this);
        showControls();
    }

    private void applyFullscreenOrientation() {
        try {
            setRequestedOrientation(fullscreen
                    ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public void finish() {
        // Leaving the player from landscape fullscreen must hand a portrait screen back to the shell.
        fullscreen = false;
        try {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        } catch (RuntimeException ignored) {
        }
        super.finish();
    }

    private static String rateLabel(double r) {
        if (Math.abs(r - Math.round(r)) < 0.001) return String.valueOf(Math.round(r)) + "x";
        String s = String.format(Locale.US, "%.2f", r);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s + "x";
    }

    private void showControls() {
        if (locked || pipMode || blockMode != null) return;
        controlsVisible = true;
        topBar.setVisibility(View.VISIBLE);
        bottomBar.setVisibility(View.VISIBLE);
        lockBtn.setVisibility(playingNow && !locked ? View.VISIBLE : View.VISIBLE);
        scheduleHide();
    }

    private void hideControls() {
        if (locked) return;
        controlsVisible = false;
        topBar.setVisibility(View.GONE);
        bottomBar.setVisibility(View.GONE);
        lockBtn.setVisibility(View.GONE);
        handler.removeCallbacks(hideRun);
    }

    private void scheduleHide() {
        handler.removeCallbacks(hideRun);
        if (controlsVisible && !locked && playingNow && sheetOverlay == null && !seeking && blockMode == null) {
            handler.postDelayed(hideRun, 4500);
        }
    }

    private void toggleControls() {
        if (controlsVisible) hideControls();
        else showControls();
    }

    private void updateLockUi() {
        if (lockIcon == null) return;
        lockIcon.setImageResource(locked ? R.drawable.ic_lock : R.drawable.ic_lock_open);
        if (locked) {
            lockIcon.setColorFilter(Widgets.accent());
            if (lockBtn != null) lockBtn.setVisibility(pipMode ? View.GONE : View.VISIBLE);
        } else {
            lockIcon.setColorFilter(Color.WHITE);
        }
    }

    private void toggleLock() {
        locked = !locked;
        updateLockUi();
        handler.removeCallbacks(hideRun);
        if (locked) {
            closeSheet();
            topBar.setVisibility(View.GONE);
            bottomBar.setVisibility(View.GONE);
            lockBtn.setVisibility(View.VISIBLE);
            hideGestureHint();
            showToast("屏幕已锁定，点击左侧锁图标解锁");
        } else {
            lockBtn.setVisibility(View.VISIBLE);
            controlsVisible = true;
            showControls();
            showToast("已解锁屏幕");
        }
    }

    // ------------------------------------------------------------------
    // Gestures
    // ------------------------------------------------------------------
    private void applyZoom(float z, boolean persist) {
        zoomNow = Math.max(1f, Math.min(3f, z));
        if (playerView != null) {
            playerView.setScaleX(zoomNow);
            playerView.setScaleY(zoomNow);
        }
        if (persist && controller != null) controller.prefs().setZoom(zoomNow);
    }

    private void commitZoom() {
        if (controller != null) controller.prefs().setZoom(zoomNow);
        if (gMode == 4) showToast("画面缩放 " + Math.round(zoomNow * 100) + "%");
        gMode = 0;
    }

    private void cancelSingleTap() {
        if (singleTapRun != null) {
            handler.removeCallbacks(singleTapRun);
            singleTapRun = null;
        }
    }

    private float pinchDist(MotionEvent ev) {
        if (ev.getPointerCount() < 2) return 1f;
        float dx = ev.getX(0) - ev.getX(1);
        float dy = ev.getY(0) - ev.getY(1);
        float d = (float) Math.hypot(dx, dy);
        return d <= 0 ? 1f : d;
    }

    private static float clampF(float v, float a, float b) {
        return Math.max(a, Math.min(b, v));
    }

    private static double clampD(double v, double a, double b) {
        return Math.max(a, Math.min(b, v));
    }

    private class GestureTouch implements View.OnTouchListener {
        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            int w = Math.max(1, v.getWidth());
            int h = Math.max(1, v.getHeight());
            float x = ev.getX();
            float y = ev.getY();
            int action = ev.getActionMasked();
            if (locked) {
                if (action == MotionEvent.ACTION_DOWN) showToast("屏幕已锁定，点击左侧锁图标解锁");
                return true;
            }
            if (pipMode) return false;
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    gMode = 0;
                    gLongPress = false;
                    gMoved = false;
                    gDownX = x;
                    gDownY = y;
                    gDownTime = SystemClock.uptimeMillis();
                    gStartPos = controller != null ? controller.displayTime() : 0;
                    gStartVol = controller != null ? controller.prefs().volume() : 1f;
                    float curB = getWindow().getAttributes().screenBrightness;
                    if (curB < 0) {
                        float saved = controller != null ? controller.prefs().brightness() : -1f;
                        curB = saved > 0 ? saved : 0.5f;
                    }
                    gStartBright = Math.max(0.01f, curB);
                    gSeekTarget = gStartPos;
                    if (gLastTapTime > 0 && SystemClock.uptimeMillis() - gLastTapTime < 300) cancelSingleTap();
                    handler.postDelayed(longPressRun, 430);
                    return true;
                case MotionEvent.ACTION_POINTER_DOWN:
                    if (ev.getPointerCount() >= 2) {
                        handler.removeCallbacks(longPressRun);
                        cancelLongPress();
                        gMode = 4;
                        gMoved = true;
                        gZoomBase = controller != null ? controller.prefs().zoom() : zoomNow;
                        gPinchBase = pinchDist(ev);
                    }
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (gMode == 4) {
                        if (ev.getPointerCount() >= 2 && gPinchBase > 0) {
                            float z = clampF(gZoomBase * pinchDist(ev) / gPinchBase, 1f, 3f);
                            applyZoom(z, false);
                            showGestureHint("画面缩放 " + Math.round(zoomNow * 100) + "%", "双指缩放画面，松手保存", Math.round((zoomNow - 1f) / 2f * 100f));
                        }
                        return true;
                    }
                    if (gLongPress) return true;
                    float dx = x - gDownX;
                    float dy = y - gDownY;
                    if (!gMoved && Math.hypot(dx, dy) > dp(10)) {
                        gMoved = true;
                        handler.removeCallbacks(longPressRun);
                    }
                    if (!gMoved) return true;
                    if (gMode == 0) {
                        gMode = Math.abs(dx) > Math.abs(dy) ? 1 : (gDownX < w / 2f ? 3 : 2);
                    }
                    if (gMode == 1) {
                        double dur = controller != null ? controller.duration() : 0;
                        double span = dur > 0 ? Math.min(Math.max(dur, 30), 240) : 120;
                        double target = clampD(gStartPos + dx / w * span, 0, dur > 0 ? dur : Double.MAX_VALUE);
                        gSeekTarget = target;
                        double delta = target - gStartPos;
                        String sub = (delta >= 0 ? "+" : "-") + Fmt.fmtTime(Math.abs(delta));
                        showGestureHint(Fmt.fmtTime(target) + " / " + (dur > 0 ? Fmt.fmtTime(dur) : "--:--"), sub,
                                dur > 0 ? (int) Math.round(target / dur * 100) : null);
                    } else if (gMode == 2) {
                        float vol = clampF(gStartVol - dy / (h * 0.6f), 0f, 1f);
                        if (controller != null && controller.exoPlayer() != null) controller.exoPlayer().setVolume(vol);
                        showGestureHint("音量 " + Math.round(vol * 100) + "%", "右侧上下滑动调节音量", Math.round(vol * 100));
                    } else if (gMode == 3) {
                        float b = clampF(gStartBright - dy / (h * 0.6f), 0.01f, 1f);
                        WindowManager.LayoutParams lp = getWindow().getAttributes();
                        lp.screenBrightness = b;
                        getWindow().setAttributes(lp);
                        showGestureHint("亮度 " + Math.round(b * 100) + "%", "左侧上下滑动调节亮度", Math.round(b * 100));
                    }
                    return true;
                case MotionEvent.ACTION_POINTER_UP:
                    if (gMode == 4 && ev.getPointerCount() <= 2) {
                        commitZoom();
                        hideGestureHint();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    handler.removeCallbacks(longPressRun);
                    if (gLongPress) {
                        gLongPress = false;
                        if (controller != null) controller.setRate(gRateBeforeLong, true);
                        showToast("已退出 3× 快进");
                        hideGestureHint();
                        return true;
                    }
                    if (gMode == 4) {
                        commitZoom();
                        hideGestureHint();
                        return true;
                    }
                    if (gMode == 1) {
                        if (controller != null) controller.seekTo(gSeekTarget);
                        hideGestureHint();
                        return true;
                    }
                    if (gMode == 2) {
                        if (controller != null) {
                            float vol = clampF(gStartVol - (y - gDownY) / (h * 0.6f), 0f, 1f);
                            controller.prefs().setVolume(vol);
                            if (controller.exoPlayer() != null) controller.exoPlayer().setVolume(vol);
                        }
                        hideGestureHint();
                        return true;
                    }
                    if (gMode == 3) {
                        if (controller != null) {
                            float b = clampF(gStartBright - (y - gDownY) / (h * 0.6f), 0.01f, 1f);
                            controller.prefs().setBrightness(b);
                        }
                        hideGestureHint();
                        return true;
                    }
                    long now = SystemClock.uptimeMillis();
                    if (!gMoved && now - gDownTime < 380) {
                        if (now - gLastTapTime < 300 && Math.abs(x - gLastTapX) < dp(60) && Math.abs(y - gLastTapY) < dp(60)) {
                            gLastTapTime = 0;
                            cancelSingleTap();
                            if (x < w * 0.33f) {
                                if (controller != null) {
                                    controller.seekBy(-15);
                                    showToast("快退 15 秒");
                                }
                            } else if (x > w * 0.67f) {
                                if (controller != null) {
                                    controller.seekBy(15);
                                    showToast("快进 15 秒");
                                }
                            } else {
                                if (controller != null) controller.toggle();
                            }
                        } else {
                            gLastTapTime = now;
                            gLastTapX = x;
                            gLastTapY = y;
                            cancelSingleTap();
                            singleTapRun = () -> {
                                singleTapRun = null;
                                if (!locked) toggleControls();
                            };
                            handler.postDelayed(singleTapRun, 280);
                        }
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    handler.removeCallbacks(longPressRun);
                    cancelLongPress();
                    if (gMode == 4) commitZoom();
                    hideGestureHint();
                    return true;
                default:
                    return true;
            }
        }
    }

    private void cancelLongPress() {
        if (gLongPress) {
            gLongPress = false;
            if (controller != null) controller.setRate(gRateBeforeLong, true);
        }
    }

    // ------------------------------------------------------------------
    // Subtitles overlay
    // ------------------------------------------------------------------
    private void setSubtitleText(String text) {
        if (subtitleOverlay == null) return;
        if (text == null || text.isEmpty() || pipMode) {
            if (subtitleOverlay.getVisibility() != View.GONE) subtitleOverlay.setVisibility(View.GONE);
            return;
        }
        setTextIfChanged(subtitleOverlay, text);
        if (subtitleOverlay.getVisibility() != View.VISIBLE) subtitleOverlay.setVisibility(View.VISIBLE);
    }

    private void updateSubtitleOverlay() {
        if (controller == null) return;
        SubtitleCtl subs = controller.subs;
        if (SubtitleCtl.MODE_FILE.equals(subs.mode)) {
            setSubtitleText(subs.textAt(controller.displayTime()));
        } else {
            subtitleOverlay.setVisibility(View.GONE);
        }
    }

    // ------------------------------------------------------------------
    // Fatal / ISO block overlays
    // ------------------------------------------------------------------
    private void showFatalBlock(String message, boolean directFailed, boolean canServerFallback, boolean canSoftware) {
        blockMode = "fatal";
        closeSheet();
        cancelCountdown();
        hideNextOverlay();
        hideControls();
        hideGestureHint();
        bufferLayer.setVisibility(View.GONE);
        Ui.visible(lockBtn, false);
        blockBody.removeAllViews();
        Models.PlayInfo j = info;
        blockBody.addView(pText("播放失败", 19f, Color.WHITE, true));
        TextView mv = pText(message == null ? "播放失败" : message, 13.5f, 0xFFD9E1EA, false);
        mv.setGravity(Gravity.CENTER);
        mv.setPadding(0, dp(12), 0, dp(8));
        blockBody.addView(mv);
        if (j != null && j.fileName != null && !j.fileName.isEmpty()) {
            TextView fv = pText(j.fileName, 11.5f, DARK_MUTED, false);
            fv.setGravity(Gravity.CENTER);
            fv.setPadding(0, dp(2), 0, dp(14));
            blockBody.addView(fv);
        }
        float savedZoom = zoomNow;
        final PlayerController c = controller;
        boolean extOk = externalUrlAvailable();

        if (extOk) {
            blockBody.addView(wideBtn("外部播放器 302 原画播放", true, v -> openExternalPlayer()));
        }
        if (j != null && j.canDirect && !j.iso && c != null) {
            blockBody.addView(wideBtn("重试 302 直连", !extOk, v -> c.retryDirect()));
        }
        if (canServerFallback && c != null && j != null && j.canRelay) {
            blockBody.addView(wideBtn("服务器无损转封装（不转码）", !extOk && !(j.canDirect && !j.iso), v -> c.startServerFallback(c.displayTime(), false)));
            blockBody.addView(wideBtn("服务器转码兜底（H.264 + AAC）", false, v -> c.startServerFallback(c.displayTime(), true)));
        }
        if (canSoftware && c != null && j != null && j.canRelay) {
            blockBody.addView(wideBtn("软件编码重试（x264）", false, v -> c.retry(true)));
        }
        blockBody.addView(wideBtn("复制播放地址", false, v -> copyPlayUrl()));
        blockBody.addView(wideBtn("退出播放", false, v -> finish()));
        if (directFailed) {
            TextView tip = pText("提示：302 直连失败默认不会自动回退到服务器中转，避免占用 NAS 上行带宽；可在设置中开启自动回退，或手动选择服务器转封装 / 转码。", 11.5f, DARK_MUTED, false);
            tip.setGravity(Gravity.CENTER);
            tip.setPadding(dp(6), dp(14), dp(6), 0);
            blockBody.addView(tip);
        }
        blockLayer.setVisibility(View.VISIBLE);
        blockLayer.bringToFront();
    }

    private MaterialButton wideBtn(String label, boolean primary, View.OnClickListener click) {
        MaterialButton b = pBtn(label, primary, click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(9);
        b.setLayoutParams(lp);
        return b;
    }

    private void showIsoBlock(Models.IsoState st) {
        blockMode = "iso";
        closeSheet();
        cancelCountdown();
        hideNextOverlay();
        hideControls();
        hideGestureHint();
        bufferLayer.setVisibility(View.GONE);
        Ui.visible(lockBtn, false);
        blockBody.removeAllViews();
        blockBody.addView(pText("ISO 光盘镜像准备中…", 19f, Color.WHITE, true));
        TextView desc = pText("服务器正在按需读取镜像内主视频流或缓存到本地，完成后自动起播", 12.5f, DARK_MUTED, false);
        desc.setGravity(Gravity.CENTER);
        desc.setPadding(0, dp(10), 0, dp(16));
        blockBody.addView(desc);
        isoBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        isoBar.setMax(1000);
        isoBar.setProgressTintList(ColorStateList.valueOf(Widgets.accent()));
        isoBar.setProgressBackgroundTintList(ColorStateList.valueOf(0x44FFFFFF));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(12));
        blp.bottomMargin = dp(10);
        blockBody.addView(isoBar, blp);
        isoText = pText("", 13f, DARK_TEXT, false);
        isoText.setGravity(Gravity.CENTER);
        isoText.setPadding(0, 0, 0, dp(16));
        blockBody.addView(isoText);
        blockBody.addView(wideBtn("取消并退出", false, v -> finish()));
        blockLayer.setVisibility(View.VISIBLE);
        blockLayer.bringToFront();
        updateIsoBlock(st);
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
        hideControls();
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.roundRectStroke(this, DARK_BG, DARK_BORDER, 16, 1));
        card.setPadding(dp(18), dp(16), dp(18), dp(16));
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        String title = next == null ? "已播放完毕" : (auto ? "即将播放下一集" : "播放完毕，是否继续下一集");
        card.addView(pText(title, 16f, Color.WHITE, true));
        if (next != null) {
            TextView ep = pText(epLabel(next), 13.5f, DARK_TEXT, false);
            ep.setGravity(Gravity.CENTER);
            ep.setPadding(0, dp(8), 0, dp(4));
            card.addView(ep);
            StringBuilder sb = new StringBuilder();
            if (next.duration > 0) sb.append(Fmt.fmtTime(next.duration));
            if (next.size > 0) sb.append(sb.length() > 0 ? " · " : "").append(Fmt.fmtSize(next.size));
            if (sb.length() > 0) {
                card.addView(pText(sb.toString(), 11.5f, DARK_MUTED, false));
            }
        }
        countdownTv = null;
        if (auto) {
            countdownTv = pText("", 12f, 0xFF9AD8C9, false);
            countdownTv.setPadding(0, dp(10), 0, dp(2));
            card.addView(countdownTv);
        }
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(14);
        card.addView(btns, blp);
        if (next != null) {
            final Models.Episode ep = next;
            MaterialButton play = pBtn(auto ? "立即播放" : "播放下一集", true, v -> {
                hideNextOverlay();
                cancelCountdown();
                playNext(ep);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.rightMargin = dp(8);
            play.setLayoutParams(lp);
            btns.addView(play);
            if (auto) {
                MaterialButton cancel = pBtn("取消", false, v -> {
                    cancelCountdown();
                    hideNextOverlay();
                });
                cancel.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                btns.addView(cancel);
            } else {
                MaterialButton replay = pBtn("重播", false, v -> {
                    hideNextOverlay();
                    if (controller != null) controller.restart();
                });
                replay.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                btns.addView(replay);
            }
        } else {
            MaterialButton replay = pBtn("重播", true, v -> {
                hideNextOverlay();
                if (controller != null) controller.restart();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.rightMargin = dp(8);
            replay.setLayoutParams(lp);
            btns.addView(replay);
            MaterialButton exit = pBtn("退出播放", false, v -> finish());
            exit.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            btns.addView(exit);
        }
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.CENTER;
        clp.leftMargin = dp(22);
        clp.rightMargin = dp(22);
        nextOverlay.addView(card, clp);
    }

    private void hideNextOverlay() {
        if (nextOverlay != null) {
            nextOverlay.setVisibility(View.GONE);
            nextOverlay.removeAllViews();
            countdownTv = null;
        }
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

    private static String epLabel(Models.Episode e) {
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

    // ------------------------------------------------------------------
    // Sheets (settings / pick / subs)
    // ------------------------------------------------------------------
    private void openSheet(String type, String title) {
        closeSheet();
        cancelSingleTap();
        hideGestureHint();
        handler.removeCallbacks(hideRun);
        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(0xCC000000);
        overlay.setOnClickListener(v -> closeSheet());
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(Ui.roundRect(this, DARK_BG, 18));
        panel.setClickable(true);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(14), dp(12), dp(8), dp(10));
        TextView tv = pText(title, 15f, Color.WHITE, true);
        head.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView close = new ImageView(this);
        close.setImageResource(R.drawable.ic_close);
        close.setColorFilter(DARK_MUTED);
        close.setPadding(dp(10), dp(10), dp(10), dp(10));
        close.setOnClickListener(v -> closeSheet());
        head.addView(close, new LinearLayout.LayoutParams(dp(42), dp(42)));
        panel.addView(head);
        View line = new View(this);
        line.setBackgroundColor(DARK_BORDER);
        panel.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
        sheetScroll = new ScrollView(this);
        sheetBody = new LinearLayout(this);
        sheetBody.setOrientation(LinearLayout.VERTICAL);
        sheetBody.setPadding(dp(14), dp(6), dp(14), dp(22));
        sheetScroll.addView(sheetBody);
        panel.addView(sheetScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        plp.topMargin = dp(42);
        overlay.addView(panel, plp);
        root.addView(overlay, matchFrame());
        sheetOverlay = overlay;
        sheetType = type;
    }

    private void closeSheet() {
        if (sheetOverlay == null) return;
        root.removeView(sheetOverlay);
        sheetOverlay = null;
        sheetBody = null;
        sheetScroll = null;
        sheetType = "";
        handler.removeCallbacks(hideRun);
        if (isFinishing() || isDestroyed()) return;
        if (nextOverlay.getVisibility() == View.VISIBLE) return;
        if (!locked && blockMode == null && !pipMode) {
            controlsVisible = true;
            topBar.setVisibility(View.VISIBLE);
            bottomBar.setVisibility(View.VISIBLE);
            lockBtn.setVisibility(View.VISIBLE);
            scheduleHide();
        }
    }

    private void rebuildSheet() {
        if (sheetBody == null) return;
        sheetBody.removeAllViews();
        if ("settings".equals(sheetType)) buildSettingsSheet();
        else if ("pick".equals(sheetType)) buildPickSheet();
        else if ("subs".equals(sheetType)) buildSubsSheet();
        else if ("info".equals(sheetType)) buildInfoSheet();
    }

    private void restoreSheetScroll() {
        // no-op marker: sheets rebuild at their current scroll offset naturally when content size is stable
    }

    private void openSettingsSheet() {
        openSheet("settings", "播放设置");
        rebuildSheet();
    }

    private void openPickSheet() {
        openSheet("pick", "选集与版本");
        rebuildSheet();
        boolean hasEpisodes = info != null && info.episodes != null && info.episodes.size() > 1;
        boolean hasVersions = info != null && info.versions != null && info.versions.size() > 1;
        if (!hasEpisodes && !hasVersions) {
            loadPlaylist();
        }
    }

    private void openSubsSheet() {
        openSheet("subs", "字幕");
        subLang = controller != null ? controller.prefs().subLang() : "zh-CN,zh-TW,en";
        subMode = controller != null ? controller.prefs().subMode() : "auto";
        rebuildSheet();
        if (!subAutoTried && subKeyConfigured == null) {
            subAutoTried = true;
            doSubSearch();
        }
    }

    private void openInfoSheet() {
        openSheet("info", "影片详情");
        rebuildSheet();
    }

    // ---------------- movie details sheet (bitrate / streams / strategy) ----------------
    private void buildInfoSheet() {
        final Models.PlayInfo j = info;
        final PlayerController c = controller;
        if (j == null || c == null) {
            pNote("正在加载播放信息…");
            return;
        }
        final Models.ProbeInfo p = j.probe;

        // 标题卡片
        String title = isEmpty(j.title) ? "未知影片" : j.title;
        if ("tv".equals(j.mediaType) && (j.season > 0 || j.episode > 0)) {
            title += " · " + String.format(Locale.US, "S%02dE%02d", j.season, j.episode);
        }
        LinearLayout headCard = pCard();
        headCard.addView(pText(title, 15.5f, Color.WHITE, true));
        StringBuilder tags = new StringBuilder("tv".equals(j.mediaType) ? "剧集" : "电影");
        if (j.episodeCount > 0) tags.append(" · 共 ").append(j.episodeCount).append(" 集");
        if (j.versionCount > 1) tags.append(" · ").append(j.versionCount).append(" 个版本");
        TextView tagTv = pText(tags.toString(), 11.5f, DARK_MUTED, false);
        tagTv.setPadding(0, dp(3), 0, 0);
        headCard.addView(tagTv);
        if (!isEmpty(j.fileName)) {
            TextView fnTv = pText(j.fileName, 12f, DARK_TEXT, false);
            fnTv.setPadding(0, dp(8), 0, 0);
            headCard.addView(fnTv);
        }
        sheetBody.addView(headCard);

        // 文件信息（码率优先取 ffprobe 的 format.bit_rate，缺失时按大小/时长估算）
        pSection("文件信息");
        LinearLayout basic = pCard();
        double dur = p != null && p.duration > 0 ? p.duration : (j.duration > 0 ? j.duration : c.duration());
        long size = j.size > 0 ? j.size : (p != null ? p.size : 0);
        long bitRate = p != null ? p.bitRate : 0;
        boolean estimated = false;
        if (bitRate <= 0 && size > 0 && dur > 0) {
            bitRate = Math.round(size * 8 / dur);
            estimated = true;
        }
        pKvInto(basic, "时长", dur > 0 ? Fmt.fmtTime(dur) : "—");
        pKvInto(basic, "文件大小", size > 0 ? Fmt.fmtSize(size) : "—");
        pKvInto(basic, "总码率", Fmt.fmtBitrate(bitRate) + (estimated && bitRate > 0 ? "（按大小估算）" : ""));
        pKvInto(basic, "容器格式", p == null ? "—" : firstNonEmpty(p.formatLong, p.format));
        sheetBody.addView(basic);
        if (p == null) {
            pNote(j.probePending ? "正在探测媒体信息（分辨率 / 编码 / 码率 / 音轨），完成后自动刷新…" : "暂无媒体探测信息。");
        }

        if (p != null) {
            // 视频流
            pSection("视频流");
            if (p.video == null) {
                pNote("未检测到视频流信息。");
            } else {
                Models.StreamInfo v = p.video;
                LinearLayout vc = pCard();
                if (v.width > 0 && v.height > 0) pKvInto(vc, "分辨率", v.width + " × " + v.height);
                pKvInto(vc, "编码", joinParts(upOrEmpty(v.codecName), v.profile));
                if (v.fps > 0) pKvInto(vc, "帧率", Fmt.fmtFps(v.fps));
                if (!isEmpty(v.pixFmt)) pKvInto(vc, "像素格式", v.pixFmt);
                if (v.bitDepth > 0) pKvInto(vc, "位深", v.bitDepth + " bit");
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
                    pKvInto(vc, "HDR", hdr);
                }
                String color = joinParts(v.colorPrimaries, v.colorTransfer, v.colorSpace, v.colorRange);
                if (!color.isEmpty()) pKvInto(vc, "色彩", color);
                sheetBody.addView(vc);
            }

            // 音频流
            pSection("音频流" + (p.audios != null && !p.audios.isEmpty() ? "（" + p.audios.size() + "）" : ""));
            if (p.audios == null || p.audios.isEmpty()) {
                pNote("未检测到音频流信息。");
            } else {
                for (int i = 0; i < p.audios.size(); i++) {
                    final int idx = i;
                    Models.StreamInfo a = p.audios.get(i);
                    boolean on = c.audioIndex() == i;
                    LinearLayout ac = pCard();
                    if (on) ac.setBackground(Ui.roundRectStroke(this, 0xFF223243, Widgets.accent(), 12, 1));
                    ac.addView(pText(Fmt.audioLabel(a, i), 13f, Color.WHITE, on));
                    StringBuilder sb = new StringBuilder();
                    appendPart(sb, upOrEmpty(a.codecName));
                    appendPart(sb, a.profile);
                    if (a.channels > 0) appendPart(sb, a.channels + " 声道");
                    appendPart(sb, a.channelLayout);
                    if (a.bitDepth > 0) appendPart(sb, a.bitDepth + " bit");
                    appendPart(sb, a.language);
                    appendPart(sb, a.title);
                    if (sb.length() > 0) {
                        TextView sub = pText(sb.toString(), 11.5f, DARK_MUTED, false);
                        sub.setPadding(0, dp(2), 0, 0);
                        ac.addView(sub);
                    }
                    if (on) {
                        TextView cur = pText("当前音轨", 11f, Widgets.accent(), true);
                        cur.setPadding(0, dp(3), 0, 0);
                        ac.addView(cur);
                    } else {
                        ac.setClickable(true);
                        ac.setOnClickListener(vw -> {
                            c.setAudio(idx);
                            showToast("已切换音轨：" + Fmt.audioLabel(a, idx));
                            rebuildSheet();
                        });
                    }
                    sheetBody.addView(ac);
                }
            }

            // 内嵌字幕
            pSection("字幕");
            LinearLayout sc = pCard();
            int subCount = p.subtitles == null ? 0 : p.subtitles.size();
            pKvInto(sc, "内嵌轨", subCount > 0 ? subCount + " 条" : "无");
            SubtitleCtl subs = c.subs;
            String curSub = subs.stateLabel();
            if (SubtitleCtl.MODE_FILE.equals(subs.mode)) curSub += " · 偏移 " + subs.offsetText();
            pKvInto(sc, "当前字幕", curSub);
            sheetBody.addView(sc);
        }

        // 播放策略
        pSection("播放策略");
        LinearLayout pc = pCard();
        pKvInto(pc, "播放线路", stateLabel.isEmpty() ? "—" : stateLabel);
        pKvInto(pc, "播放模式", modeText(j.mode));
        pKvInto(pc, "请求画质", Fmt.qualityLabel(c.quality()));
        pKvInto(pc, "当前倍速", rateLabel(c.rate()));
        if (!isEmpty(j.encoderLabel)) pKvInto(pc, "编码器", j.encoderLabel);
        if (j.toneMap) pKvInto(pc, "HDR 色调映射", c.colorFix() ? "已开启（转码正色）" : "关闭（HDR 原画直通）");
        if (!isEmpty(j.reason)) pKvInto(pc, "策略说明", j.reason);
        pKvInto(pc, "STRM", isEmpty(j.strm) ? "未生成" : "已生成");
        sheetBody.addView(pc);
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
        if (vals != null) for (String v : vals) if (!isEmpty(v)) return v;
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

    // ---------------- settings sheet ----------------
    private void buildSettingsSheet() {
        final Models.PlayInfo j = info;
        final PlayerController c = controller;
        if (j == null || c == null) {
            pNote("正在加载播放信息…");
            return;
        }
        // 倍速
        pSection("倍速播放");
        Widgets.Flow rateFlow = pFlow();
        for (double r : Core.RATES) {
            final double rr = r;
            boolean on = Math.abs(c.rate() - r) < 0.01;
            rateFlow.addView(pChip(rateLabel(r), on, v -> {
                c.setRate(rr);
                showToast("倍速 " + rateLabel(rr));
                rebuildSheet();
            }));
        }
        sheetBody.addView(rateFlow);

        // 画质
        pSection("画质（转码 / 转封装）");
        Widgets.Flow qFlow = pFlow();
        for (String q : Core.QUALITIES) {
            final String qq = q;
            qFlow.addView(pChip(Fmt.qualityLabel(q), q.equals(c.quality()), v -> {
                c.setQuality(qq);
                rebuildSheet();
            }));
        }
        sheetBody.addView(qFlow);
        pNote("画质切换仅对服务器转码 / 转封装生效；302 直连始终为原画。切换后会从当前时间点重新起播。");

        // HDR / 色彩
        if (j.toneMap) {
            pSection("HDR 色彩");
            final String hdr = j.hdr == null || j.hdr.isEmpty() ? "HDR" : j.hdr;
            if (j.canRelay) {
                Widgets.Flow cf = pFlow();
                cf.addView(pChip("原画直通", !c.colorFix(), v -> {
                    c.setColorFix(false);
                    rebuildSheet();
                }));
                cf.addView(pChip("转码正色", c.colorFix(), v -> {
                    c.setColorFix(true);
                    rebuildSheet();
                }));
                sheetBody.addView(cf);
                pNote("转码正色：" + hdr + " 色调映射为 SDR BT.709，画质略降但颜色正确；原画直通由设备负责 HDR 解码并交给系统显示。");
            } else {
                pNote("检测到 " + hdr + "，当前账号未开通 NAS 转发权限，只能 302 原画直通，无法进行色调映射转码。");
            }
        }

        // 音轨
        if (j.probe != null && j.probe.audios != null && j.probe.audios.size() > 1) {
            pSection("音轨（" + j.probe.audios.size() + "）");
            for (int i = 0; i < j.probe.audios.size(); i++) {
                final int idx = i;
                Models.StreamInfo a = j.probe.audios.get(i);
                boolean on = c.audioIndex() == i;
                LinearLayout card = pCard();
                if (on) {
                    card.setBackground(Ui.roundRectStroke(this, 0xFF223243, Widgets.accent(), 12, 1));
                }
                TextView nm = pText(Fmt.audioLabel(a, i), 13f, Color.WHITE, on);
                card.addView(nm);
                StringBuilder sb = new StringBuilder();
                if (a.codecName != null && !a.codecName.isEmpty()) sb.append(a.codecName.toUpperCase(Locale.ROOT));
                else sb.append("未知编码");
                if (a.channels > 0) sb.append(" · ").append(a.channels).append("声道");
                if (a.profile != null && !a.profile.isEmpty()) sb.append(" · ").append(a.profile);
                if (a.bitDepth > 0 && a.codecName != null && a.codecName.toLowerCase(Locale.ROOT).contains("truehd")) sb.append(" · ").append(a.bitDepth).append("bit");
                sb.append(on ? " · 当前音轨" : "");
                TextView sub = pText(sb.toString(), 11.5f, DARK_MUTED, false);
                sub.setPadding(0, dp(2), 0, 0);
                card.addView(sub);
                card.setOnClickListener(v -> {
                    c.setAudio(idx);
                    rebuildSheet();
                });
                sheetBody.addView(card);
            }
        }

        // 跳过片头片尾
        pSection("跳过片头 / 片尾");
        PlayerPrefs.Skip sk = c.getSkip();
        LinearLayout introCard = pCard();
        introCard.addView(pText("片头结束位置：" + Fmt.fmtTime(sk.intro), 13f, DARK_TEXT, false));
        LinearLayout ir = new LinearLayout(this);
        ir.setOrientation(LinearLayout.HORIZONTAL);
        ir.setPadding(0, dp(8), 0, 0);
        ir.addView(pBtn("−5s", false, v -> patchSkip(c, sk, -5, 0)));
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.leftMargin = dp(6);
        mlp.rightMargin = dp(6);
        MaterialButton plus = pBtn("+5s", false, v -> patchSkip(c, sk, 5, 0));
        plus.setLayoutParams(mlp);
        ir.addView(plus);
        ir.addView(pBtn("设为当前 " + Fmt.fmtTime(c.displayTime()), false, v -> {
            PlayerPrefs.Skip p = new PlayerPrefs.Skip();
            p.intro = (int) Math.max(0, Math.round(c.displayTime()));
            p.outro = sk.outro;
            c.setSkip(p);
            showToast("片头结束位置已设为 " + Fmt.fmtTime(p.intro));
            rebuildSheet();
        }));
        introCard.addView(ir);
        sheetBody.addView(introCard);
        pNote("播放超过 0.8 秒后会自动跳到片头结束位置；设为当前会用当前播放时间覆盖片头位置。");

        LinearLayout outroCard = pCard();
        outroCard.addView(pText("片尾跳过位置：" + Fmt.fmtTime(sk.outro), 13f, DARK_TEXT, false));
        LinearLayout or = new LinearLayout(this);
        or.setOrientation(LinearLayout.HORIZONTAL);
        or.setPadding(0, dp(8), 0, 0);
        or.addView(pBtn("−5s", false, v -> patchSkip(c, sk, 0, -5)));
        MaterialButton oplus = pBtn("+5s", false, v -> patchSkip(c, sk, 0, 5));
        oplus.setLayoutParams(mlp);
        or.addView(oplus);
        double remain = Math.max(0, c.duration() - c.displayTime());
        or.addView(pBtn("设为剩余 " + Fmt.fmtTime(remain), false, v -> {
            PlayerPrefs.Skip p = new PlayerPrefs.Skip();
            p.intro = sk.intro;
            p.outro = (int) Math.max(0, Math.round(c.duration() - c.displayTime()));
            c.setSkip(p);
            showToast("片尾跳过位置已设为 " + Fmt.fmtTime(p.outro));
            rebuildSheet();
        }));
        outroCard.addView(or);
        sheetBody.addView(outroCard);
        pNote("快到片尾时：开启自动连播则直接进入下一集倒计时；否则跳到片尾前 0.4 秒。");

        // 连续播放
        pSection("连续播放");
        LinearLayout autoCard = pCard();
        LinearLayout autoRow = new LinearLayout(this);
        autoRow.setOrientation(LinearLayout.HORIZONTAL);
        autoRow.setGravity(Gravity.CENTER_VERTICAL);
        autoRow.addView(pText("片尾自动播放下一集", 13f, DARK_TEXT, false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        SwitchCompat sw = new SwitchCompat(this);
        sw.setChecked(c.prefs().autoNext());
        sw.setOnCheckedChangeListener((btn, checked) -> {
            c.prefs().setAutoNext(checked);
            showToast(checked ? "已开启自动连播" : "已关闭自动连播");
        });
        autoRow.addView(sw);
        autoCard.addView(autoRow);
        sheetBody.addView(autoCard);
        Widgets.Flow cdFlow = pFlow();
        int curCd = c.prefs().nextCountdown();
        int[] cds = {3, 5, 10, 0};
        for (int sec : cds) {
            String label = sec == 0 ? "不自动倒计时" : sec + " 秒";
            cdFlow.addView(pChip("倒计时 " + label, curCd == sec, v -> {
                c.prefs().setNextCountdown(sec);
                showToast("下一集倒计时：" + (sec == 0 ? "关闭" : sec + " 秒"));
                rebuildSheet();
            }));
        }
        sheetBody.addView(cdFlow);

        // 画面缩放
        pSection("画面缩放（双指也可缩放）");
        LinearLayout zoomCard = pCard();
        LinearLayout zr = new LinearLayout(this);
        zr.setOrientation(LinearLayout.HORIZONTAL);
        zr.setGravity(Gravity.CENTER_VERTICAL);
        zr.addView(pText("当前缩放 " + Math.round(zoomNow * 100) + "%", 13f, DARK_TEXT, false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        zr.addView(pBtn("−10%", false, v -> {
            applyZoom(Math.max(1f, zoomNow - 0.1f), true);
            showToast("画面缩放 " + Math.round(zoomNow * 100) + "%");
            rebuildSheet();
        }));
        MaterialButton zp = pBtn("+10%", false, v -> {
            applyZoom(Math.min(3f, zoomNow + 0.1f), true);
            showToast("画面缩放 " + Math.round(zoomNow * 100) + "%");
            rebuildSheet();
        });
        MaterialButton zr2 = pBtn("恢复 100%", false, v -> {
            applyZoom(1f, true);
            showToast("画面缩放已恢复 100%");
            rebuildSheet();
        });
        zp.setLayoutParams(mlp);
        zr2.setLayoutParams(mlp);
        zr.addView(zp);
        zr2.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams zlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        zlp.leftMargin = dp(6);
        zr2.setLayoutParams(zlp);
        zr.addView(zr2);
        zoomCard.addView(zr);
        sheetBody.addView(zoomCard);

        // 快捷操作
        pSection("快捷操作");
        Widgets.Flow acts = pFlow();
        acts.addView(pChip("字幕", false, v -> openSubsSheet()));
        acts.addView(pChip("选集 / 版本", false, v -> openPickSheet()));
        acts.addView(pChip("复制播放地址", false, v -> copyPlayUrl()));
        acts.addView(pChip("从头播放", false, v -> {
            c.restart();
            showToast("已从头播放");
            closeSheet();
        }));
        acts.addView(pChip("截图", false, v -> takeScreenshot()));
        acts.addView(pChip("画中画", false, v -> {
            closeSheet();
            enterPip();
        }));
        acts.addView(pChip("投屏 / 分享", false, v -> sharePlayUrl()));
        if (externalUrlAvailable()) acts.addView(pChip("外部播放器 302", false, v -> openExternalPlayer()));
        acts.addView(pChip("退出播放", false, v -> finish()));
        sheetBody.addView(acts);

        // 手势说明
        pSection("手势操作");
        pNote("单击画面：显示 / 隐藏控件\n双击画面：左侧快退 15 秒 · 右侧快进 15 秒 · 中间暂停 / 继续\n横向拖动：预览时间后松手跳转\n左半屏上下滑：亮度 · 右半屏上下滑：音量\n长按画面：3× 快进（松手恢复）\n双指捏合：缩放画面 100%–300%\n屏幕锁定后控件与手势全部禁用，点击左侧锁图标解锁");

        // 播放信息
        pSection("播放信息");
        LinearLayout infoCard = pCard();
        pKvInto(infoCard, "播放线路", stateLabel.isEmpty() ? "—" : stateLabel);
        if (j.reason != null && !j.reason.isEmpty()) pKvInto(infoCard, "策略说明", j.reason);
        pKvInto(infoCard, "视频流", Fmt.probeVideoDesc(j.probe) + (j.probePending ? "（探测中…）" : ""));
        pKvInto(infoCard, "音频流", Fmt.probeAudioDesc(j.probe));
        if (j.encoderLabel != null && !j.encoderLabel.isEmpty()) pKvInto(infoCard, "编码器", j.encoderLabel);
        if (j.size > 0) pKvInto(infoCard, "文件大小", Fmt.fmtSize(j.size));
        pKvInto(infoCard, "STRM", j.strm == null || j.strm.isEmpty() ? "未生成" : "已生成");
        pKvInto(infoCard, "文件名", j.fileName == null ? "" : j.fileName);
        sheetBody.addView(infoCard);
    }

    private void pKvInto(LinearLayout parent, String k, String v) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(4), 0, dp(4));
        TextView kt = pText(k, 12f, DARK_MUTED, false);
        kt.setMinWidth(dp(68));
        row.addView(kt);
        TextView vt = pText(v == null || v.isEmpty() ? "—" : v, 12f, DARK_TEXT, false);
        row.addView(vt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        parent.addView(row);
    }

    private void patchSkip(PlayerController c, PlayerPrefs.Skip old, int dIntro, int dOutro) {
        PlayerPrefs.Skip p = new PlayerPrefs.Skip();
        p.intro = Math.max(0, old.intro + dIntro);
        p.outro = Math.max(0, old.outro + dOutro);
        c.setSkip(p);
        showToast("片头 " + Fmt.fmtTime(p.intro) + " · 片尾 " + Fmt.fmtTime(p.outro));
        rebuildSheet();
    }

    // ---------------- pick sheet (episodes / versions / playlist) ----------------
    private void loadPlaylist() {
        if (playlistLoading || playlist != null) return;
        playlistLoading = true;
        if ("pick".equals(sheetType)) rebuildSheet();
        core.async(() -> {
            java.util.Map<String, String> q = new java.util.LinkedHashMap<>();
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
                if ("pick".equals(sheetType)) rebuildSheet();
            }

            @Override
            public void fail(ApiException e) {
                playlistLoading = false;
                playlist = new ArrayList<>();
                if ("pick".equals(sheetType)) rebuildSheet();
            }
        });
    }

    private void buildPickSheet() {
        final Models.PlayInfo j = info;
        if (j == null || controller == null) {
            pNote("正在加载播放信息…");
            return;
        }
        if (j.prevId != null && !j.prevId.isEmpty() || j.nextId != null && !j.nextId.isEmpty()) {
            Widgets.Flow nav = pFlow();
            if (j.prevId != null && !j.prevId.isEmpty()) {
                nav.addView(pChip("上一集", false, v -> switchItem(j.prevId)));
            }
            if (j.nextId != null && !j.nextId.isEmpty()) {
                nav.addView(pChip("下一集", false, v -> {
                    Models.Episode ne = controller.nextEpisode();
                    if (ne != null) playNext(ne);
                    else switchItem(j.nextId);
                }));
            }
            sheetBody.addView(nav);
        }
        List<Models.LibVersion> vers = j.versions;
        if (vers != null && vers.size() > 1) {
            pSection("版本（" + vers.size() + "）");
            for (Models.LibVersion v : vers) {
                boolean on = v.id != null && v.id.equals(currentId);
                LinearLayout card = pCard();
                if (on) card.setBackground(Ui.roundRectStroke(this, 0xFF223243, Widgets.accent(), 12, 1));
                TextView nm = pText(v.fileName == null || v.fileName.isEmpty() ? "版本" : v.fileName, 12.5f, Color.WHITE, on);
                nm.setMaxLines(2);
                nm.setEllipsize(TextUtils.TruncateAt.END);
                card.addView(nm);
                List<String> bits = new ArrayList<>();
                if (!isEmpty(v.resolution)) bits.add(v.resolution);
                if (!isEmpty(v.format)) bits.add(v.format);
                if (v.size > 0) bits.add(Fmt.fmtSize(v.size));
                if (v.tags != null && !v.tags.isEmpty()) bits.add(Fmt.joinNonEmpty(" · ", v.tags));
                if (v.score > 0) bits.add("评分 " + v.score);
                if (on) bits.add("当前播放");
                TextView sub = pText(Fmt.joinNonEmpty(" · ", bits), 11.5f, DARK_MUTED, false);
                sub.setPadding(0, dp(2), 0, 0);
                card.addView(sub);
                if (!on) card.setOnClickListener(vw -> switchItem(v.id));
                sheetBody.addView(card);
            }
        }
        List<Models.Episode> eps = j.episodes;
        if (eps != null && eps.size() > 1) {
            pSection("剧集（" + eps.size() + "）");
            for (Models.Episode e : eps) {
                boolean on = e.id != null && e.id.equals(currentId);
                LinearLayout card = pCard();
                if (on) card.setBackground(Ui.roundRectStroke(this, 0xFF223243, Widgets.accent(), 12, 1));
                TextView nm = pText(epLabel(e), 12.5f, Color.WHITE, on);
                nm.setMaxLines(2);
                nm.setEllipsize(TextUtils.TruncateAt.END);
                card.addView(nm);
                List<String> bits = new ArrayList<>();
                if (e.duration > 0) bits.add(Fmt.fmtTime(e.duration));
                if (e.size > 0) bits.add(Fmt.fmtSize(e.size));
                if (e.duration > 0 && e.playPos > 0) {
                    int pct = (int) Math.min(100, Math.round(e.playPos / e.duration * 100));
                    bits.add("已看 " + pct + "%");
                }
                if (on) bits.add("当前播放");
                if (!bits.isEmpty()) {
                    TextView sub = pText(Fmt.joinNonEmpty(" · ", bits), 11.5f, DARK_MUTED, false);
                    sub.setPadding(0, dp(2), 0, 0);
                    card.addView(sub);
                }
                if (!on) card.setOnClickListener(vw -> switchItem(e.id));
                sheetBody.addView(card);
            }
            return;
        }
        if (vers != null && vers.size() > 1) return;
        pSection("片单（最近添加）");
        if (playlistLoading) {
            ProgressBar pb = new ProgressBar(this);
            pb.setIndeterminateTintList(ColorStateList.valueOf(Widgets.accent()));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(28), dp(28));
            lp.topMargin = dp(10);
            lp.gravity = Gravity.CENTER_HORIZONTAL;
            sheetBody.addView(pb, lp);
            return;
        }
        if (playlist == null) {
            loadPlaylist();
            pNote("正在加载片单…");
            return;
        }
        if (playlist.isEmpty()) {
            pNote("片单为空，先去发现页转存一些影视吧。");
            return;
        }
        for (Models.LibCard it : playlist) {
            boolean on = it.id != null && it.id.equals(currentId);
            LinearLayout card = pCard();
            if (on) card.setBackground(Ui.roundRectStroke(this, 0xFF223243, Widgets.accent(), 12, 1));
            TextView nm = pText(it.title != null && !it.title.isEmpty() ? it.title : it.fileName, 12.5f, Color.WHITE, on);
            nm.setMaxLines(1);
            nm.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(nm);
            List<String> bits = new ArrayList<>();
            if (it.year > 0) bits.add(String.valueOf(it.year));
            if ("tv".equals(it.mediaType)) bits.add("剧集");
            if (it.size > 0) bits.add(Fmt.fmtSize(it.size));
            if (on) bits.add("当前播放");
            TextView sub = pText(Fmt.joinNonEmpty(" · ", bits), 11.5f, DARK_MUTED, false);
            sub.setPadding(0, dp(2), 0, 0);
            card.addView(sub);
            if (!on) card.setOnClickListener(vw -> switchItem(it.id));
            sheetBody.addView(card);
        }
    }

    // ---------------- subtitle sheet ----------------
    private void buildSubsSheet() {
        if (controller == null) return;
        final SubtitleCtl subs = controller.subs;
        pSection("当前字幕");
        LinearLayout cur = pCard();
        pKvInto(cur, "状态", subs.stateLabel() + (SubtitleCtl.MODE_FILE.equals(subs.mode) ? " · 偏移 " + subs.offsetText() : ""));
        if (SubtitleCtl.MODE_FILE.equals(subs.mode) && subs.fileName != null && !subs.fileName.isEmpty()) {
            pKvInto(cur, "文件", subs.fileName);
        }
        sheetBody.addView(cur);
        Widgets.Flow offRow = pFlow();
        offRow.addView(pChip("−5s", false, v -> {
            subs.addOffset(-5);
            showToast("字幕延迟 " + subs.offsetText());
            rebuildSheet();
        }));
        offRow.addView(pChip("−0.5s", false, v -> {
            subs.addOffset(-0.5);
            showToast("字幕延迟 " + subs.offsetText());
            rebuildSheet();
        }));
        offRow.addView(pChip("+0.5s", false, v -> {
            subs.addOffset(0.5);
            showToast("字幕延迟 " + subs.offsetText());
            rebuildSheet();
        }));
        offRow.addView(pChip("+5s", false, v -> {
            subs.addOffset(5);
            showToast("字幕延迟 " + subs.offsetText());
            rebuildSheet();
        }));
        offRow.addView(pChip("归零", false, v -> {
            subs.setOffset(0);
            showToast("字幕偏移已归零");
            rebuildSheet();
        }));
        sheetBody.addView(offRow);
        Widgets.Flow ctlRow = pFlow();
        ctlRow.addView(pChip("关闭字幕", SubtitleCtl.MODE_OFF.equals(subs.mode), v -> {
            subs.disable();
            showToast("已关闭字幕");
            rebuildSheet();
        }));
        sheetBody.addView(ctlRow);
        pNote("字幕延迟调整为正值表示字幕延后出现（例如字幕偏早时设 +0.5s）。字幕选择与偏移会自动记忆，下次播放自动恢复。");

        // embedded tracks
        pSection("内嵌字幕轨");
        List<PlayerController.TextTrack> tracks = controller.embeddedTracks();
        if (tracks.isEmpty()) {
            pNote("未检测到内嵌字幕轨（部分视频需开始播放或完成媒体探测后才会出现）。");
        } else {
            Widgets.Flow tf = pFlow();
            for (PlayerController.TextTrack t : tracks) {
                boolean on = subs.useEmbeddedTrack() && subs.embeddedIndex == t.index;
                tf.addView(pChip(t.label, on, v -> {
                    subs.useEmbedded(t.index);
                    showToast("已切换内嵌字幕：" + t.label);
                    rebuildSheet();
                }));
            }
            sheetBody.addView(tf);
        }

        // server-extracted embedded subtitle tracks
        pSection("内封字幕轨（服务器提取）");
        if (Boolean.TRUE.equals(srvSubTracksLoaded) && srvSubTracks != null && !srvSubTracks.isEmpty()) {
            Widgets.Flow sf = pFlow();
            SubtitleCtl subs2 = controller.subs;
            for (final Models.SubTrack t : srvSubTracks) {
                final String lbl = srvTrackLabel(t);
                boolean on = SubtitleCtl.MODE_FILE.equals(subs2.mode) && lbl.equals(subs2.label);
                sf.addView(pChip(t.usable ? lbl : lbl + " · 图形", on, v -> {
                    if (!t.usable) {
                        showToast("图形字幕（PGS/VOB）无法提取为文本字幕");
                        return;
                    }
                    extractServerSub(t, lbl);
                }));
            }
            sheetBody.addView(sf);
            if (srvExtractingIdx >= 0) {
                pNote("正在提取字幕轨（首次需读取整个文件，视文件大小可能需要几分钟），完成后自动加载…");
            } else {
                pNote("点击轨道即提取并加载；结果永久缓存，之后秒开。");
            }
        } else if (Boolean.TRUE.equals(srvSubTracksLoaded)) {
            pNote("该影片没有可提取的内封文本字幕轨。");
        } else if (Boolean.FALSE.equals(srvSubTracksLoaded)) {
            pNote("正在读取内封字幕轨列表…");
        } else {
            loadSrvSubTracks();
        }

        // online search
        pSection("在线搜索字幕（OpenSubtitles）");
        if (Boolean.FALSE.equals(subKeyConfigured)) {
            pNote("未配置 OpenSubtitles API Key。可在此直接保存，或前往 设置 → 播放与字幕 配置。");
            final EditText keyIn = darkInput("OpenSubtitles API Key", "", InputType.TYPE_CLASS_TEXT);
            sheetBody.addView(keyIn);
            LinearLayout kr = new LinearLayout(this);
            kr.setOrientation(LinearLayout.HORIZONTAL);
            kr.setPadding(0, dp(8), 0, 0);
            kr.addView(pBtn("保存 Key", true, v -> saveSubKey(Ui.str(keyIn))));
            sheetBody.addView(kr);
        }
        final EditText qIn = darkInput("关键词（留空自动使用片名 / 文件名）", subQuery, InputType.TYPE_CLASS_TEXT);
        sheetBody.addView(qIn);
        pNote("语言");
        final String[][] langs = {{"中文+英文", "zh-CN,zh-TW,en"}, {"简体中文", "zh-CN"}, {"繁体中文", "zh-TW"}, {"英文", "en"}, {"全部语言", "all"}};
        Widgets.Flow lf = pFlow();
        for (String[] l : langs) {
            lf.addView(pChip(l[0], l[1].equals(subLang), v -> {
                subQuery = Ui.str(qIn);
                subLang = l[1];
                controller.prefs().setSubLang(subLang);
                rebuildSheet();
            }));
        }
        sheetBody.addView(lf);
        final String[][] modes = {{"智能匹配", "auto"}, {"按文件名", "file"}, {"按片名", "title"}};
        Widgets.Flow mf = pFlow();
        for (String[] m : modes) {
            mf.addView(pChip(m[0], m[1].equals(subMode), v -> {
                subQuery = Ui.str(qIn);
                subMode = m[1];
                controller.prefs().setSubMode(subMode);
                rebuildSheet();
            }));
        }
        sheetBody.addView(mf);
        LinearLayout sr = new LinearLayout(this);
        sr.setOrientation(LinearLayout.HORIZONTAL);
        sr.setPadding(0, dp(4), 0, dp(6));
        sr.addView(pBtn("搜索字幕", true, v -> {
            subQuery = Ui.str(qIn);
            doSubSearch();
        }));
        sheetBody.addView(sr);
        if (subSearching) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, dp(4));
            ProgressBar pb = new ProgressBar(this);
            pb.setIndeterminateTintList(ColorStateList.valueOf(Widgets.accent()));
            row.addView(pb, new LinearLayout.LayoutParams(dp(20), dp(20)));
            TextView tv = pText(" 正在搜索字幕…", 12.5f, DARK_MUTED, false);
            row.addView(tv);
            sheetBody.addView(row);
        } else {
            if (subMessage != null && !subMessage.isEmpty()) pNote(subMessage);
            if (subResults != null) {
                if (subResults.isEmpty()) {
                    pNote("未找到匹配的字幕，试试更换关键词或语言。");
                } else {
                    pNote("找到 " + subResults.size() + " 条结果，点击即可下载并加载：");
                    for (final Models.SubResult r : subResults) {
                        LinearLayout card = pCard();
                        String title = !isEmpty(r.fileName) ? r.fileName : (!isEmpty(r.release) ? r.release : (r.title == null ? "字幕" : r.title));
                        TextView nm = pText(title, 12.5f, Color.WHITE, true);
                        nm.setMaxLines(2);
                        nm.setEllipsize(TextUtils.TruncateAt.END);
                        card.addView(nm);
                        List<String> bits = new ArrayList<>();
                        if (!isEmpty(r.langLabel)) bits.add(r.langLabel);
                        else if (!isEmpty(r.lang)) bits.add(r.lang);
                        if (r.downloads > 0) bits.add("下载 " + r.downloads);
                        if (r.ratings > 0) bits.add(String.format(Locale.US, "★ %.1f", r.ratings));
                        if (r.fps > 0) bits.add(String.format(Locale.US, "%.2f fps", r.fps));
                        if (r.hd) bits.add("HD");
                        if (r.year > 0) bits.add(String.valueOf(r.year));
                        TextView sub = pText(Fmt.joinNonEmpty(" · ", bits), 11.5f, DARK_MUTED, false);
                        sub.setPadding(0, dp(2), 0, 0);
                        card.addView(sub);
                        card.setOnClickListener(v -> downloadSub(r));
                        sheetBody.addView(card);
                    }
                }
            }
        }

        // local import
        pSection("本地导入");
        LinearLayout lr = new LinearLayout(this);
        lr.setOrientation(LinearLayout.HORIZONTAL);
        lr.addView(pBtn("选择字幕文件（.srt / .ass / .ssa / .vtt）", false, v -> {
            try {
                docPicker.launch(new String[]{"*/*"});
            } catch (RuntimeException e) {
                showToast("无法打开文件选择器");
            }
        }));
        sheetBody.addView(lr);

        // url import
        pSection("链接导入");
        final EditText urlIn = darkInput("字幕直链或 ZIP 下载链接", subUrl, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        sheetBody.addView(urlIn);
        LinearLayout ur = new LinearLayout(this);
        ur.setOrientation(LinearLayout.HORIZONTAL);
        ur.setPadding(0, dp(8), 0, dp(2));
        ur.addView(pBtn("从链接加载", false, v -> {
            subUrl = Ui.str(urlIn);
            fetchSubUrl(subUrl);
        }));
        sheetBody.addView(ur);
        pNote("支持 SRT / ASS / SSA / VTT 文本字幕与 ZIP 压缩包；RAR 请解压后导入。自动识别 UTF-8 / UTF-16 / GB18030 编码。");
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
                if ("subs".equals(sheetType)) rebuildSheet();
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
        rebuildSheet();
        core.async(() -> {
            controller.subs.useServerTrack(t.index, label, null);
            return true;
        }, new Core.Cb<Boolean>() {
            @Override
            public void ok(Boolean v) {
                srvExtractingIdx = -1;
                showToast("内封字幕已加载：" + label);
                rebuildSheet();
            }

            @Override
            public void fail(ApiException e) {
                srvExtractingIdx = -1;
                showToast("字幕提取失败：" + Ui.errText(e));
                rebuildSheet();
            }
        });
    }

    private void saveSubKey(String key) {        if (key == null || key.trim().isEmpty()) {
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
        if ("subs".equals(sheetType)) rebuildSheet();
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
                if ("subs".equals(sheetType)) rebuildSheet();
            }

            @Override
            public void fail(ApiException e) {
                subSearching = false;
                subMessage = "搜索失败：" + Ui.errText(e);
                if ("subs".equals(sheetType)) rebuildSheet();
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
                updateChips();
                if ("subs".equals(sheetType)) rebuildSheet();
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
                updateChips();
                if ("subs".equals(sheetType)) rebuildSheet();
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
            updateChips();
            if ("subs".equals(sheetType)) rebuildSheet();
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
    // Quick actions: copy URL, share/cast, external player, PiP, screenshot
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

    private void sharePlayUrl() {
        if (controller == null) return;
        String url = controller.playUrl();
        if (url == null || url.isEmpty()) {
            showToast("暂无可用播放地址");
            return;
        }
        copyText(url);
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_TEXT, url);
            startActivity(Intent.createChooser(send, "投屏 / 分享播放地址（已复制，可粘贴到电视或投屏应用）"));
        } catch (RuntimeException e) {
            showToast("播放地址已复制，可在电视上打开");
        }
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

    private void enterPip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            showToast("当前设备不支持画中画");
            return;
        }
        try {
            int w = videoW > 0 ? videoW : 16;
            int h = videoH > 0 ? videoH : 9;
            // clamp aspect ratio within the 2.39:1 .. 1:2.39 range required by PiP
            float ratio = (float) w / (float) h;
            if (ratio > 2.35f) {
                w = 235;
                h = 100;
            } else if (ratio < 0.45f) {
                w = 45;
                h = 100;
            }
            PictureInPictureParams params = new PictureInPictureParams.Builder()
                    .setAspectRatio(new Rational(w, h))
                    .build();
            boolean ok = enterPictureInPictureMode(params);
            if (!ok) showToast("进入画中画失败");
        } catch (RuntimeException e) {
            showToast("进入画中画失败");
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

    private void saveShot(byte[] bytes, String name) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            persistShot(bytes, name);
            return;
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            pendingShot = bytes;
            pendingShotName = name;
            permLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            return;
        }
        persistShot(bytes, name);
    }

    private void persistShot(final byte[] bytes, final String name) {
        core.io(() -> {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                    v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                    v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/MetaStream");
                    v.put(MediaStore.Images.Media.IS_PENDING, 1);
                    Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                    if (uri == null) throw new java.io.IOException("无法创建相册记录");
                    try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                        if (os == null) throw new java.io.IOException("无法写入相册");
                        os.write(bytes);
                    }
                    ContentValues done = new ContentValues();
                    done.put(MediaStore.Images.Media.IS_PENDING, 0);
                    getContentResolver().update(uri, done, null, null);
                } else {
                    File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "MetaStream");
                    if (!dir.exists() && !dir.mkdirs()) throw new java.io.IOException("无法创建截图目录");
                    File f = new File(dir, name);
                    try (FileOutputStream fos = new FileOutputStream(f)) {
                        fos.write(bytes);
                    }
                    MediaScannerConnection.scanFile(this, new String[]{f.getAbsolutePath()}, new String[]{"image/jpeg"}, null);
                }
                core.main(() -> showToast("截图已保存到相册：Pictures/MetaStream/" + name));
            } catch (Exception e) {
                final String msg = ApiClient.safeMessage(e);
                core.main(() -> showToast("截图保存失败：" + msg));
            }
        });
    }

    // ------------------------------------------------------------------
    // Small helpers
    // ------------------------------------------------------------------
    private void closeModal() {
        if (modalOverlay != null) {
            root.removeView(modalOverlay);
            modalOverlay = null;
        }
    }

    private static boolean isEmpty(String s) {
        return s == null || s.trim().isEmpty();
    }
}
