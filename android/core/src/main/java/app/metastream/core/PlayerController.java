package app.metastream.core;

import android.graphics.Bitmap;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.SurfaceHolder;
import com.debugly.fsplayer.player.FSMeta;
import com.debugly.fsplayer.player.FSPlayer;
import com.debugly.fsplayer.player.IMediaPlayer;
import com.debugly.fsplayer.player.misc.FSTrackInfo;
import com.debugly.fsplayer.player.misc.ITrackInfo;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Native playback controller running FSPlayer (ijkplayer + FFmpeg 8 with MediaCodec
 * hardware decoding, Blu-ray ISO / BDMV over the network, ASS/PGS subtitles).
 * Replicates the web player-core strategy:
 * 302 direct first (never silently falls back to NAS relay unless configured),
 * relay forwarding, lossless remux, hardware/software transcode fallback,
 * HDR tone-map ("转码正色"), ISO CDN direct-read flow, audio track switching,
 * quality switching, skip intro/outro, auto-next and resume/progress reporting.
 */
public class PlayerController {
    private static final String TAG = "MetaStreamPlayer";

    /** UI callbacks. All are dispatched on the main thread. */
    public abstract static class Listener {
        public void onInfo(Models.PlayInfo info) {}
        public void onState(String kind, String mode, String label) {}
        public void onBuffer(boolean show, String title, String desc, boolean blocking) {}
        public void onToast(String msg) {}
        public void onTime(double pos, double duration, boolean playing, boolean ended) {}
        public void onFatal(String message, int at, boolean directFailed, boolean canServerFallback, boolean canSoftware) {}
        public void onFatalCleared() {}
        public void onIso(Models.IsoState state) {}
        public void onEnded(Models.Episode next, boolean auto, boolean bySkip) {}
        public void onSkipEnding(double at, Models.Episode next) {}
        public void onSubtitleChanged() {}
        public void onSubtitleText(String text) {}
        public void onEmbeddedTracksChanged() {}
        public void onRate(double rate) {}
        public void onColorFix(boolean v) {}
        public void onAudio(int idx) {}
        public void onSkip(PlayerPrefs.Skip s) {}
        public void onResume(double at) {}
        public void onVideoSize(int width, int height) {}
    }

    public static class TextTrack {
        public int index;
        public String label = "";
    }

    private final Core core;
    private final String id;
    private final String device;
    private final PlayerPrefs prefs;
    private Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());

    public final SubtitleCtl subs;
    private FSPlayer player;
    private PlayerView playerView;
    private SurfaceHolder surfaceHolder;
    private String initError = "";

    private volatile Models.PlayInfo info;
    private String streamKind = "";   // "" | direct | proxy | stream | iso
    private String streamMode = "";   // "" | remux | transcode
    private boolean directRetried;
    private int silentRecoveries;
    private boolean manualServer;
    private int seekBase;
    private double pendingResume;
    private double totalDuration;
    private String encOverride = "";
    private String quality;
    private double rate;
    private boolean colorFix;
    private int audioIndex;
    private boolean audioTouched;
    private PlayerPrefs.Skip skip = new PlayerPrefs.Skip();
    private volatile boolean destroyed;
    private boolean started;
    private boolean introChecked;
    private boolean outroFired;
    private boolean hasRendered;
    private int playSeq;
    private boolean fatal;
    private boolean ended;
    private long pendingStartMs;
    private String fatalMessage = "";
    private int fatalAt;
    private volatile double lastPos;
    private int progressTicks;
    private String lastSubText;
    private String appliedTextSig = "";
    private String appliedTracksSig = "";
    private String lastErrorDetail = "";
    private long playRequestedAtMs;
    private long bufferingStartedAtMs;
    private int rebufferCount;
    private int pollGen;
    private int isoPollGen;
    private boolean isoWaiting;
    private Call isoCall;
    private String isoTriggerUrl = "";

    public PlayerController(Core core, String id, String device, Listener listener) {
        this.core = core;
        this.id = id;
        this.device = device == null ? "mobile" : device;
        this.listener = listener;
        this.prefs = new PlayerPrefs(core, this.device);
        this.quality = prefs.quality();
        this.rate = prefs.rate();
        this.colorFix = prefs.colorFix();
        this.subs = new SubtitleCtl(core, id);
        this.subs.setListener(this::onSubsChanged);
        initEngine();
        handler.post(tickRunnable);
    }

    private void initEngine() {
        try {
            FSPlayer p = new FSPlayer();
            p.setOnPreparedListener(mp -> onPrepared());
            p.setOnCompletionListener(mp -> onCompletion());
            p.setOnErrorListener((mp, what, extra) -> {
                onPlayerError(what, extra);
                return true;
            });
            p.setOnInfoListener((mp, what, extra) -> {
                onPlayerInfo(what, extra);
                return true;
            });
            p.setOnVideoSizeChangedListener((mp, width, height, sarNum, sarDen) ->
                    emit(l -> l.onVideoSize(width, height)));
            p.setOnSeekCompleteListener(mp -> emitTime());
            try {
                p.setAudioStreamType(AudioManager.STREAM_MUSIC);
            } catch (RuntimeException ignored) {
            }
            player = p;
        } catch (Throwable t) {
            Log.e(TAG, "Unable to create FSPlayer", t);
            player = null;
            initError = "原生播放内核初始化失败（" + ApiClient.safeMessage(t) + "），请确认安装包包含 arm64-v8a / armeabi-v7a 架构";
        }
    }

    /** Re-applied before every prepare: reset may drop per-play options. */
    private void applyPlayerOptions(FSPlayer p, boolean allowInsecureTls) {
        // Hardware decoding is mandatory: never disable MediaCodec.
        p.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "mediacodec", 1);
        p.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "mediacodec-all-videos", 1);
        p.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "mediacodec-hevc", 1);
        p.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "mediacodec-avc", 1);
        // Always let FSPlayer choose the renderer ("auto"): on API 24+ it picks
        // Vulkan only when AHardwareBuffer external-memory support is actually
        // present (required for MediaCodec zero-copy + HDR) and falls back to
        // OpenGL ES 3 otherwise. Forcing "vulkan" here bypasses that AHB gate:
        // on devices without AHB (and on drivers with broken Vulkan output) all
        // hardware-decoded streams — normal 302 playback included — turned
        // black (v0.9.2 regression). HDR Blu-ray ISO is verified separately in
        // startVideoRenderWatch()/checkHardwarePath().
        p.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "video-renderer", "auto");
        p.setOption(FSPlayer.OPT_CATEGORY_PLAYER, "framedrop", 1);
        p.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "user_agent", Core.USER_AGENT);
        p.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "reconnect", 1);
        if (allowInsecureTls) {
            // User opted in to trust self-signed HTTPS for their own server:
            // let FFmpeg's TLS layer skip certificate verification for it too.
            p.setOption(FSPlayer.OPT_CATEGORY_FORMAT, "tls_verify", 0);
        }
    }

    public String id() {
        return id;
    }

    public PlayerPrefs prefs() {
        return prefs;
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    /** Attaches the video surface view; the controller then drives SurfaceView's lifecycle. */
    public void attachView(PlayerView view) {
        this.playerView = view;
        if (view == null) return;
        view.setUseController(false);
        view.setSurfaceListener(new PlayerView.SurfaceListener() {
            @Override
            public void onSurfaceCreated(SurfaceHolder holder) {
                surfaceHolder = holder;
                FSPlayer p = player;
                if (p != null && !destroyed) {
                    try {
                        p.setDisplay(holder);
                    } catch (RuntimeException ignored) {
                    }
                }
            }

            @Override
            public void onSurfaceDestroyed(SurfaceHolder holder) {
                if (surfaceHolder == holder) surfaceHolder = null;
                FSPlayer p = player;
                if (p != null && !destroyed) {
                    try {
                        p.setDisplay(null);
                    } catch (RuntimeException ignored) {
                    }
                }
            }
        });
        // The surface may already be alive when the view is re-attached (e.g. next episode).
        SurfaceHolder h = view.getSurfaceHolder();
        if (h != null && h.getSurface() != null && h.getSurface().isValid()) {
            surfaceHolder = h;
            FSPlayer p = player;
            if (p != null && !destroyed) {
                try {
                    p.setDisplay(h);
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    public PlayerView playerView() {
        return playerView;
    }

    public Models.PlayInfo info() {
        return info;
    }

    public String streamKind() {
        return streamKind;
    }

    public String streamMode() {
        return streamMode;
    }

    public String quality() {
        return quality;
    }

    public double rate() {
        return rate;
    }

    public int audioIndex() {
        return audioIndex;
    }

    public boolean colorFix() {
        return colorFix;
    }

    public boolean isFatal() {
        return fatal;
    }

    public String fatalMessage() {
        return fatalMessage;
    }

    public int fatalAt() {
        return fatalAt;
    }

    public boolean started() {
        return started;
    }

    private void emit(Emit e) {
        if (destroyed || e == null) return;
        core.main(() -> {
            Listener l = listener;
            if (l != null && !destroyed) {
                try {
                    e.run(l);
                } catch (RuntimeException ignored) {
                }
            }
        });
    }

    private interface Emit {
        void run(Listener l);
    }

    // ------------------------------------------------------------------
    // Policy helpers (mirrors web/player-core.js)
    // ------------------------------------------------------------------
    public static boolean audioTrackDecodable(Models.StreamInfo a) {
        String c = a == null || a.codecName == null ? "" : a.codecName.trim().toLowerCase(Locale.ROOT);
        return !c.isEmpty() && !"none".equals(c) && !"unknown".equals(c) && !c.startsWith("av3a");
    }

    public static int preferredAudioIdx(Models.ProbeInfo probe, int hint) {
        List<Models.StreamInfo> auds = probe == null || probe.audios == null ? new ArrayList<>() : probe.audios;
        if (auds.isEmpty()) return 0;
        if (hint >= 0 && hint < auds.size() && audioTrackDecodable(auds.get(hint))) return hint;
        if (audioTrackDecodable(auds.get(0))) return 0;
        for (int i = 0; i < auds.size(); i++) {
            Models.StreamInfo a = auds.get(i);
            if (a.codecName != null && "aac".equalsIgnoreCase(a.codecName.trim()) && audioTrackDecodable(a)) return i;
        }
        for (int i = 0; i < auds.size(); i++) if (audioTrackDecodable(auds.get(i))) return i;
        return 0;
    }

    /** Same as web direct-first rule: stream is only used for ISO or explicit software encode. */
    public static boolean useDirectFirst(Models.PlayInfo info, boolean relay, boolean colorFix, String encOverride) {
        if (info == null) return false;
        if (relay && !info.iso && (encOverride == null || encOverride.isEmpty()) && "relay".equals(info.playMode)) return false;
        if (relay && colorFix && info.toneMap) return false;
        if (info.iso) {
            return info.canDirect && info.isoPlanUrl != null && !info.isoPlanUrl.isEmpty()
                    && (encOverride == null || encOverride.isEmpty());
        }
        return encOverride == null || encOverride.isEmpty();
    }

    // ------------------------------------------------------------------
    // Loading / probing
    // ------------------------------------------------------------------
    /** Loads /api/play/{id}/info. May be called from a background thread; player state is applied on the main thread. */
    public Models.PlayInfo load() throws ApiException {
        final Models.PlayInfo j = core.meta.playInfo(id);
        runOnMain(() -> {
            if (destroyed) return;
            info = j;
            setDuration(j.duration);
            if (j.probe != null) audioIndex = preferredAudioIdx(j.probe, j.preferredAudioIndex);
            skip = prefs.loadSkip(id);
            subs.restore();
            emit(l -> l.onInfo(j));
            emitTime();
            if (!j.iso && (duration() <= 0 || j.probe == null || j.probePending)) {
                pollGen++;
                pollInfo(0, pollGen);
            }
        });
        return j;
    }

    private boolean onMain() {
        return Looper.myLooper() == Looper.getMainLooper();
    }

    /** Engine must only be touched on the main thread; hop over when called from a worker. */
    private void runOnMain(Runnable r) {
        if (r == null) return;
        if (onMain()) r.run();
        else handler.post(r);
    }

    private void pollInfo(final int tries, final int gen) {
        if (destroyed || gen != pollGen) return;
        if (info != null && duration() > 0 && info.probe != null) return;
        if (tries > 40) return;
        long delay = tries < 8 ? 1300 : 3000;
        handler.postDelayed(() -> {
            if (destroyed || gen != pollGen) return;
            if (info != null && duration() > 0 && info.probe != null) return;
            core.async(() -> core.meta.playInfo(id), new Core.Cb<Models.PlayInfo>() {
                @Override
                public void ok(Models.PlayInfo j) {
                    if (destroyed || gen != pollGen || j == null) return;
                    if (j.duration > 0 || j.probe != null) {
                        applyProbeInfo(j);
                        if (info != null && info.probe != null) return;
                    }
                    pollInfo(tries + 1, gen);
                }

                @Override
                public void fail(ApiException e) {
                    pollInfo(tries + 1, gen);
                }
            });
        }, delay);
    }

    private void applyProbeInfo(Models.PlayInfo j) {
        if (j == null) return;
        if (j.probe == null && info != null) j.probe = info.probe;
        info = j;
        setDuration(j.duration);
        if (!audioTouched && info.probe != null) audioIndex = preferredAudioIdx(info.probe, info.preferredAudioIndex);
        emit(l -> l.onInfo(j));
        emitTime();
    }

    private void ensureDuration() {
        if (destroyed || duration() > 0) return;
        pollGen++;
        pollInfo(0, pollGen);
    }

    private void onSubsChanged() {
        if (destroyed) return;
        if (!onMain()) {
            // SubtitleCtl.download()/fetchUrl() run inside core.async workers and notify from there.
            runOnMain(this::onSubsChanged);
            return;
        }
        applyTextTrackSelection();
        lastSubText = subs.textAt(displayTime());
        emit(l -> l.onSubtitleChanged());
        emit(l -> l.onSubtitleText(lastSubText));
    }

    // ------------------------------------------------------------------
    // Time helpers
    // ------------------------------------------------------------------
    public double displayTime() {
        FSPlayer p = player;
        if (p == null) return 0;
        if (!onMain()) return lastPos;
        long ms;
        try {
            ms = p.getCurrentPosition();
        } catch (RuntimeException e) {
            ms = 0;
        }
        if (ms < 0) ms = 0;
        return ("stream".equals(streamKind) ? seekBase : 0) + ms / 1000.0;
    }

    public double duration() {
        double d = totalDuration;
        if (d <= 0 && info != null) d = info.duration;
        if (d <= 0 && player != null && onMain() && !"stream".equals(streamKind)) {
            long pd;
            try {
                pd = player.getDuration();
            } catch (RuntimeException e) {
                pd = -1;
            }
            if (pd > 0) d = pd / 1000.0;
        }
        return d > 0 ? d : 0;
    }

    private void setDuration(double v) {
        if (v > 0) totalDuration = v;
    }

    public boolean isPlaying() {
        if (player == null || !onMain()) return false;
        try {
            return player.isPlaying();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void emitInfo() {
        Models.PlayInfo j = info;
        emit(l -> l.onInfo(j));
    }

    private void emitState(String kind, String mode, String label) {
        emit(l -> l.onState(kind, mode, label));
    }

    private void emitBuffer(boolean show, String title, String desc, boolean blocking) {
        emit(l -> l.onBuffer(show, title, desc, blocking));
    }

    private void emitToast(String msg) {
        emit(l -> l.onToast(msg));
    }

    private void emitTime() {
        if (!onMain()) {
            final double pos = lastPos;
            final double dur = duration();
            emit(l -> l.onTime(pos, dur, false, false));
            return;
        }
        final double pos = displayTime();
        final double dur = duration();
        final boolean playing = isPlaying();
        final boolean endedNow = ended;
        emit(l -> l.onTime(pos, dur, playing, endedNow));
    }

    // ------------------------------------------------------------------
    // Watchdog
    // ------------------------------------------------------------------
    private Runnable watchdogRunnable;
    private String watchdogReason = "";

    private void armWatchdog(long ms, String reason) {
        clearWatchdog();
        watchdogReason = reason == null ? "" : reason;
        watchdogRunnable = () -> {
            watchdogRunnable = null;
            onPlaybackError(watchdogReason);
        };
        handler.postDelayed(watchdogRunnable, ms);
    }

    private void clearWatchdog() {
        if (watchdogRunnable != null) {
            handler.removeCallbacks(watchdogRunnable);
            watchdogRunnable = null;
        }
    }

    // ------------------------------------------------------------------
    // Source building / strategy
    // ------------------------------------------------------------------
    private Map<String, String> httpHeadersFor(String url) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("User-Agent", Core.USER_AGENT);
        String srv = core.api.getServer();
        if (srv != null && !srv.isEmpty() && url.startsWith(srv)) {
            try {
                h.putAll(core.api.cookieHeaders());
            } catch (RuntimeException ignored) {
            }
        }
        return h;
    }

    private void playSource(String url, String mime, long startMs, boolean direct) {
        FSPlayer p = player;
        if (p == null) {
            fatal(initError.isEmpty() ? "播放器初始化失败" : initError, 0, direct);
            return;
        }
        hasRendered = false;
        playSeq++;
        ended = false;
        pendingStartMs = Math.max(0, startMs);
        playRequestedAtMs = SystemClock.elapsedRealtime();
        bufferingStartedAtMs = 0;
        rebufferCount = 0;
        appliedTextSig = "";
        appliedTracksSig = "";
        lastErrorDetail = "";
        try {
            boolean insecureServerTls = core.api.isInsecureTls() && url != null
                    && url.startsWith("https://") && url.startsWith(core.api.getServer());
            p.reset();
            applyPlayerOptions(p, insecureServerTls);
            if (surfaceHolder != null) {
                try {
                    p.setDisplay(surfaceHolder);
                } catch (RuntimeException ignored) {
                }
            }
            if ("iso".equals(streamKind)) {
                // Blu-ray ISO: FFmpeg reads the main title through the 115 CDN
                // range reader, so the disc plays straight from the CDN with
                // hardware decoding and no NAS relay / transcode.
                p.setDataSource(new IsoMediaSource(core, id));
            } else if (url != null && !url.isEmpty()) {
                p.setDataSource(url, httpHeadersFor(url));
            } else {
                lastErrorDetail = "无效的播放地址";
                onPlaybackError("");
                return;
            }
            float vol = prefs.volume();
            p.setVolume(vol, vol);
            p.prepareAsync();
        } catch (Throwable t) {
            lastErrorDetail = ApiClient.safeMessage(t);
            onPlaybackError("");
        }
    }

    private void tryISO(int at) {
        manualServer = false;
        streamKind = "iso";
        streamMode = "";
        seekBase = 0;
        pendingResume = at;
        lastPos = at;
        emitState("iso", "", "ISO 原画 · 115 CDN 直读");
        emitBuffer(true, "正在读取 ISO 主影片…", "视频由 115 CDN 直发本设备，不经过 NAS 转发或转码", true);
        armWatchdog(30000, "timeout");
        String mime = info != null && info.isoTitle != null && info.isoTitle.toUpperCase(Locale.ROOT).startsWith("VIDEO_TS/")
                ? "video/mpeg" : "video/mp2t";
        playSource("metastream-iso://" + id, mime, at * 1000L, true);
        emitTime();
    }

    private void tryDirect(final int at, boolean fresh) {
        manualServer = false;
        streamKind = "direct";
        streamMode = "";
        seekBase = 0;
        pendingResume = at;
        lastPos = at;
        emitState("direct", "", "115 CDN 302 直连");
        emitBuffer(true, "正在 302 跳转 115 直链…", "视频流由 115 CDN 直发本设备，不经过服务器中转", true);
        armWatchdog(15000, "timeout");
        if (core.isLocalMode()) {
            // 本地独立模式：视频地址由本机 115 Cookie 解析，完全不经过服务端。
            String cached = info != null && info.directUrl != null ? info.directUrl : "";
            if (!fresh && (cached.startsWith("http://") || cached.startsWith("https://"))) {
                playSource(cached, null, at * 1000L, true);
                emitTime();
                return;
            }
            final boolean refresh = fresh || cached.isEmpty();
            core.async(() -> core.meta.localPlayDirect(id, refresh), new Core.Cb<String>() {
                @Override
                public void ok(String url) {
                    if (destroyed || !"direct".equals(streamKind)) return;
                    if (url == null || url.isEmpty()) {
                        lastErrorDetail = "115 未返回播放直链";
                        onPlaybackError("");
                        return;
                    }
                    if (info != null) info.directUrl = url;
                    playSource(url, null, at * 1000L, true);
                    emitTime();
                }

                @Override
                public void fail(ApiException e) {
                    if (destroyed || !"direct".equals(streamKind)) return;
                    lastErrorDetail = e == null || e.getMessage() == null ? "115 播放直链解析失败" : e.getMessage();
                    onPlaybackError("");
                }
            });
            emitTime();
            return;
        }
        playSource(core.meta.directUrl(id, fresh), null, at * 1000L, true);
        emitTime();
    }

    private void tryProxy(int at) {
        if (info == null || !info.canRelay) {
            emitToast("当前账号未开通 NAS 纯转发权限，不能使用服务器转发");
            return;
        }
        streamKind = "proxy";
        streamMode = "";
        seekBase = 0;
        pendingResume = at;
        lastPos = at;
        emitState("proxy", "", "服务器转发");
        emitBuffer(true, "正在切换服务器转发…", "不转码，仅转发原始数据", true);
        armWatchdog(10000, "timeout");
        playSource(core.meta.proxyUrl(id), null, at * 1000L, false);
        emitTime();
    }

    private void startStreamWithMode(String mode, int startAt) {
        if (info == null) return;
        if (!info.canRelay) {
            emitToast("当前账号未开通 NAS 纯转发权限，不能使用转封装 / 转码");
            return;
        }
        manualServer = true;
        int at = Math.max(0, startAt);
        clearWatchdog();
        streamMode = mode;
        streamKind = "stream";
        seekBase = at;
        pendingResume = 0;
        lastPos = at;
        boolean tone = info.toneMap;
        String encName = "software".equals(encOverride) ? "x264 软件编码" : (info.encoderLabel != null && !info.encoderLabel.isEmpty() ? info.encoderLabel : info.encoder);
        boolean isRemux = "remux".equals(mode);
        boolean isColorFix = tone && colorFix && !isRemux;
        String hdr = info.hdr == null || info.hdr.isEmpty() ? "HDR" : info.hdr;
        String label = isRemux ? (tone ? hdr + " 原画直通" : "无损转封装")
                : isColorFix ? hdr + " 转码正色"
                : tone ? hdr + " 色调映射"
                : "software".equals(encOverride) ? "软件转码兜底" : "硬件转码兜底";
        emitState("stream", mode, label);
        String title = (isRemux ? (tone ? "原画直通 · 无损转封装…" : "正在无损转封装…")
                : isColorFix ? "转码正色 · 色调映射处理中…"
                : tone ? "HDR 色调映射处理中…" : "转码兜底起播中…") + (at > 0 ? " · " + Fmt.fmtTime(at) : "");
        String desc = isRemux ? (tone ? "仅换封装不重新编码，秒开可拖进度" : "仅转换封装格式，秒开无损")
                : tone ? ("将 " + hdr + " 转换为标准 BT.709 SDR 色彩" + (isColorFix ? "（修正直通偏色）" : ""))
                : ("由 " + (encName == null ? "" : encName) + " 加速");
        emitBuffer(true, title, desc, true);
        String url = core.meta.streamUrl(id, at, quality, mode, audioIndex, encOverride);
        playSource(url, "video/mp4", 0, false);
        ensureDuration();
        emitTime();
    }

    /** Starts playback at the given absolute position (seconds). */
    public void startPlayback(int startAt) {
        if (info == null) return;
        int at = Math.max(0, startAt);
        started = true;
        manualServer = false;
        directRetried = false;
        silentRecoveries = 0;
        introChecked = false;
        outroFired = false;
        clearFatal();
        boolean relay = info.canRelay;
        if (relay && !info.iso && encOverride.isEmpty() && "relay".equals(info.playMode)) {
            tryProxy(at);
            return;
        }
        if (relay && colorFix && info.toneMap) {
            startStreamWithMode("transcode", at);
            return;
        }
        if (info.iso && encOverride.isEmpty() && info.canDirect && info.isoPlanUrl != null && !info.isoPlanUrl.isEmpty()) {
            tryISO(at);
            return;
        }
        if (!info.iso && encOverride.isEmpty()) {
            tryDirect(at, false);
            return;
        }
        if (!relay) {
            fatal("当前账号未开通 NAS 纯转发（转封装 / 转码）权限，无法播放该文件（ISO 光盘镜像或指定了软件编码）。请联系管理员开通权限。", at, false);
            return;
        }
        String mode = (info.mode == null || info.mode.isEmpty() || "direct".equals(info.mode)) ? "remux" : info.mode;
        startStreamWithMode(mode, at);
    }

    /** Entry point after load(): ISO cache flow or resume-aware startPlayback(). */
    public void begin() {
        Models.PlayInfo j = info;
        if (j == null) return;
        if (j.iso && !j.isoDirect) {
            startISOFlow();
            return;
        }
        int start = 0;
        double dur = duration();
        if (j.position > 20 && (dur <= 0 || j.position < dur - 30)) start = (int) j.position;
        if (start > 0) {
            final int resumeAt = start;
            emit(l -> l.onResume(resumeAt));
        }
        startPlayback(start);
    }

    // ------------------------------------------------------------------
    // Error recovery chain (mirrors web onVideoError)
    // ------------------------------------------------------------------
    private void onPlaybackError(String reason) {
        clearWatchdog();
        Models.PlayInfo j = info;
        if (j == null || destroyed) return;
        int fallbackAt = Math.max(0, (int) Math.floor(
                ("direct".equals(streamKind) || "iso".equals(streamKind))
                        ? (lastPos > 0 ? lastPos : (pendingResume > 0 ? pendingResume : seekBase))
                        : "proxy".equals(streamKind) ? (pendingResume > 0 ? pendingResume : seekBase)
                        : seekBase));
        if (hasRendered && ("direct".equals(streamKind) || "iso".equals(streamKind)) && !manualServer && silentRecoveries < 2) {
            silentRecoveries++;
            if ("iso".equals(streamKind)) tryISO(fallbackAt);
            else tryDirect(fallbackAt, true);
            return;
        }
        if (j.toneMap && "stream".equals(streamKind)) {
            if (!"transcode".equals(streamMode)) {
                emitToast("设备无法解码原画，自动切换 GPU 色调映射转码");
                startStreamWithMode("transcode", seekBase);
                return;
            }
            if (encOverride.isEmpty() && !"software".equals(j.encoder)) {
                emitToast("HDR 色调映射硬件编码不可用，切换软件编码重试");
                encOverride = "software";
                startStreamWithMode("transcode", seekBase);
                return;
            }
        }
        boolean relayOK = j.canRelay;
        if ("direct".equals(streamKind) || "iso".equals(streamKind)) {
            boolean isoDirect = "iso".equals(streamKind);
            if (!directRetried) {
                directRetried = true;
                emitToast(isoDirect ? "ISO 直读连接中断，正在从当前位置恢复" : "302 直链首次连接未成功，正在刷新签名重试（不经服务器中转）");
                if (isoDirect) tryISO(fallbackAt);
                else tryDirect(fallbackAt, true);
                return;
            }
            if (!isoDirect && j.autoFallback && relayOK) {
                emitToast("302 直连失败，按设置回退到服务器转封装 / 转码（将占用 NAS 上传带宽）");
                startStreamWithMode(colorFix && j.toneMap ? "transcode" : "remux", fallbackAt);
                return;
            }
            String why;
            if ("timeout".equals(reason)) why = isoDirect ? "读取 115 ISO 数据超时。" : "连接 115 直链超时。";
            else if (isDecoderFailure()) why = isoDirect
                    ? "ISO 主影片已直达本设备，但当前设备不支持该光盘封装或编码。"
                    : "115 302 直链已返回，但当前设备解码器不支持该封装/编码。";
            else why = isoDirect ? "115 ISO Range 请求失败或被 CDN 拒绝。" : "115 302 直链请求失败或被 CDN 拒绝。";
            if (!lastErrorDetail.isEmpty()) why += "（" + lastErrorDetail + "）";
            String tail;
            if (core.isLocalMode()) {
                tail = " 本地独立模式只做 115 直连原画播放（本机硬解优先，FFmpeg 软解兜底）。";
            } else {
                tail = relayOK
                        ? (isoDirect ? " 未自动启动 NAS 转码；可手动选择服务器转码兜底。" : " 已停止自动服务器中转/转码，NAS 不会因此产生上行视频流量。可改用外部播放器 302 原画播放，或手动开启服务器转封装。")
                        : " 当前账号未开通 NAS 纯转发（转封装 / 转码）权限，只能 302 直连播放；请联系管理员开通权限，或换用支持该编码的外部播放器。";
            }
            fatal(why + tail, fallbackAt, true);
            return;
        }
        if ("proxy".equals(streamKind)) {
            if (!relayOK) {
                fatal("当前账号未开通 NAS 纯转发权限，服务器转发不可用。", fallbackAt, false);
                return;
            }
            emitToast("服务器转发仍不可用，切换为无损转封装");
            startStreamWithMode(colorFix && j.toneMap ? "transcode" : "remux", fallbackAt);
            return;
        }
        if ("stream".equals(streamKind) && "remux".equals(streamMode)) {
            emitToast("设备仍不支持该编码，自动启用转码兜底");
            startStreamWithMode("transcode", seekBase);
            return;
        }
        if ("stream".equals(streamKind) && "transcode".equals(streamMode) && encOverride.isEmpty() && !"software".equals(j.encoder)) {
            emitToast("硬件转码不可用，切换软件编码重试");
            encOverride = "software";
            startStreamWithMode("transcode", seekBase);
            return;
        }
        String msg = "software".equals(encOverride)
                ? "转码失败：请确认服务端 ffmpeg 支持 libx264，或查看服务端日志。"
                : "播放失败：可能是硬件编码器不可用、115 直链过期或 ffmpeg 未安装。";
        if (!lastErrorDetail.isEmpty()) msg += "（" + lastErrorDetail + "）";
        fatal(msg, fallbackAt, false);
    }

    private boolean isDecoderFailure() {
        if (lastErrorDetail == null) return false;
        String d = lastErrorDetail.toLowerCase(Locale.ROOT);
        return d.contains("decoder") || d.contains("unsupported") || d.contains("parsing") || d.contains("format");
    }

    private String describeError(int what, int extra) {
        if (what == IMediaPlayer.MEDIA_ERROR_SERVER_DIED) return "媒体服务中断（" + extra + "）";
        if (what == -10000) {
            // ijkplayer internal error: extra carries the FFmpeg / player error code.
            return "decoder/player error (" + extra + ")";
        }
        return "player error " + what + "/" + extra;
    }

    private void fatal(String message, int at, boolean directFailed) {
        fatal = true;
        fatalMessage = message;
        fatalAt = Math.max(0, at);
        clearWatchdog();
        emitBuffer(false, "", "", false);
        Models.PlayInfo j = info;
        final boolean relay = j != null && j.canRelay;
        final boolean direct = directFailed;
        final int failAt = fatalAt;
        emit(l -> l.onFatal(message, failAt, direct, relay, true));
    }

    private void clearFatal() {
        if (!fatal) return;
        fatal = false;
        fatalMessage = "";
        emit(Listener::onFatalCleared);
    }

    // ------------------------------------------------------------------
    // Playback controls
    // ------------------------------------------------------------------
    public void seekTo(double sec) {
        FSPlayer p = player;
        if (p == null || info == null || destroyed) return;
        if (duration() <= 0) ensureDuration();
        double target = Math.max(0, Math.min(sec, duration() > 0 ? duration() : Double.MAX_VALUE));
        if ("direct".equals(streamKind) || "proxy".equals(streamKind) || "iso".equals(streamKind)) {
            try {
                p.seekTo((long) (target * 1000));
                if (!p.isPlaying()) p.start();
                ended = false;
            } catch (RuntimeException ignored) {
            }
            return;
        }
        if (streamKind.isEmpty()) {
            startPlayback((int) target);
            return;
        }
        if (Math.abs(target - displayTime()) < 2) {
            try {
                if (!p.isPlaying()) p.start();
            } catch (RuntimeException ignored) {
            }
            return;
        }
        emitBuffer(true, "正在定位到 " + Fmt.fmtTime(target),
                "transcode".equals(streamMode) ? "从该时间点重新定位片源并起播…" : "从该时间点无损转封装并起播…", true);
        startStreamWithMode(streamMode.isEmpty() ? "remux" : streamMode, (int) target);
    }

    public void seekBy(double delta) {
        seekTo(displayTime() + delta);
    }

    public void toggle() {
        FSPlayer p = player;
        if (p == null) return;
        if (streamKind.isEmpty()) {
            startPlayback((int) displayTime());
            return;
        }
        if (ended) {
            ended = false;
            seekTo(0);
            return;
        }
        try {
            if (p.isPlaying()) p.pause();
            else p.start();
        } catch (RuntimeException ignored) {
        }
    }

    public void play() {
        if (player != null) {
            try {
                ended = false;
                player.start();
            } catch (RuntimeException ignored) {
            }
        }
    }

    public void pause() {
        if (player != null) {
            try {
                player.pause();
            } catch (RuntimeException ignored) {
            }
        }
    }

    /** Gesture volume slider: 0..1 applied straight to the engine. */
    public void setVolume(float v) {
        float vol = Math.max(0f, Math.min(1f, v));
        FSPlayer p = player;
        if (p != null && onMain() && !destroyed) {
            try {
                p.setVolume(vol, vol);
            } catch (RuntimeException ignored) {
            }
        }
    }

    /** Listener pause hook (e.g. Activity going to background unless in PiP). */
    public void onHostPause() {
        saveProgress(false);
    }

    public void retry(boolean software) {
        if (info == null) return;
        encOverride = software ? "software" : "";
        int at = Math.max(0, (int) Math.floor(displayTime()));
        clearFatal();
        if (software) startStreamWithMode("transcode", at);
        else startPlayback(at);
    }

    public void retryDirect() {
        if (info == null) return;
        encOverride = "";
        int at = Math.max(0, (int) Math.floor(displayTime()));
        clearFatal();
        startPlayback(at);
    }

    public void startServerFallback(Double at, boolean transcode) {
        if (info == null) return;
        manualServer = true;
        clearFatal();
        int pos = Math.max(0, (int) Math.floor(at == null ? displayTime() : at));
        boolean trans = transcode || (colorFix && info.toneMap);
        startStreamWithMode(trans ? "transcode" : "remux", pos);
    }

    public void setRate(double r) {
        setRate(r, false);
    }

    public void setRate(double r, boolean ephemeral) {
        rate = Math.max(0.25, Math.min(4.0, r));
        if (!ephemeral) prefs.setRate(rate);
        if (player != null) {
            try {
                player.setSpeed((float) rate);
            } catch (RuntimeException ignored) {
            }
        }
        final double rr = rate;
        emit(l -> l.onRate(rr));
    }

    public void setQuality(String q) {
        if (q == null || !(q.equals("original") || q.equals("1080") || q.equals("720") || q.equals("480"))) return;
        if (q.equals(quality) || destroyed) return;
        quality = q;
        prefs.setQuality(q);
        int at = Math.max(0, (int) Math.floor(displayTime()));
        emitToast("画质已切换为 " + Fmt.qualityLabel(q) + "，从 " + Fmt.fmtTime(at) + " 继续");
        if (duration() > 0) setDuration(duration());
        ensureDuration();
        emitTime();
        if (started && info != null) {
            introChecked = true;
            if (manualServer && "stream".equals(streamKind)) startStreamWithMode(streamMode.isEmpty() ? "remux" : streamMode, at);
            else startPlayback(at);
        }
    }

    public void setColorFix(boolean v) {
        if (v == colorFix) return;
        colorFix = v;
        prefs.setColorFix(v);
        emit(l -> l.onColorFix(v));
        Models.PlayInfo j = info;
        if (j == null) return;
        boolean tone = j.toneMap;
        if (tone) emitToast(v ? "已开启转码正色：" + (j.hdr == null ? "HDR" : j.hdr) + " 色调映射为 SDR BT.709" : "已切回原画直通（不重新编码）");
        if (!started) return;
        introChecked = true;
        int at = Math.max(0, (int) Math.floor(displayTime()));
        if (v && tone) startStreamWithMode("transcode", at);
        else startPlayback(at);
    }

    public void setAudio(int idx) {
        Models.PlayInfo j = info;
        if (j == null || destroyed) return;
        idx = Math.max(0, idx);
        List<Models.StreamInfo> auds = j.probe != null && j.probe.audios != null ? j.probe.audios : new ArrayList<>();
        if (idx == audioIndex) return;
        if (!auds.isEmpty() && idx >= auds.size()) idx = 0;
        audioTouched = true;
        audioIndex = idx;
        final int ai = audioIndex;
        emit(l -> l.onAudio(ai));
        if (!started) return;
        int at = Math.max(0, (int) Math.floor(displayTime()));
        introChecked = true;
        boolean switchedNatively = false;
        if (!"stream".equals(streamKind) && player != null) {
            List<Integer> streams = audioStreamIds();
            if (!streams.isEmpty()) {
                int want = streams.get(Math.max(0, Math.min(audioIndex, streams.size() - 1)));
                try {
                    player.selectTrack(want);
                    switchedNatively = true;
                } catch (RuntimeException ignored) {
                }
            }
        }
        if (!switchedNatively) {
            String mode;
            if (colorFix && j.toneMap) mode = "transcode";
            else if ("stream".equals(streamKind)) mode = "transcode".equals(streamMode) ? "transcode" : "remux";
            else mode = (j.mode == null || j.mode.isEmpty() || "direct".equals(j.mode)) ? "remux" : j.mode;
            startStreamWithMode(mode, at);
        }
        if (audioIndex < auds.size()) {
            Models.StreamInfo a = auds.get(audioIndex);
            String label = ((a.language == null ? "" : a.language) + (a.title == null || a.title.isEmpty() ? "" : (a.language == null || a.language.isEmpty() ? "" : " · ") + a.title)).trim();
            emitToast("已切换音轨" + (label.isEmpty() ? "" : "：" + label));
        }
    }

    public void restart() {
        if (info == null || destroyed) return;
        encOverride = "";
        introChecked = false;
        outroFired = false;
        clearFatal();
        if (streamKind.isEmpty()) {
            startPlayback(0);
            return;
        }
        if ("stream".equals(streamKind)) {
            startStreamWithMode(streamMode.isEmpty() ? "remux" : streamMode, 0);
            return;
        }
        if (player != null) {
            try {
                ended = false;
                player.seekTo(0);
                player.start();
            } catch (RuntimeException ignored) {
            }
        }
    }

    /** Current shareable playback URL (copy play address / cast). */
    public String playUrl() {
        Models.PlayInfo j = info;
        if (j == null) return "";
        if ("direct".equals(streamKind)) return directExternalURL(false);
        if ("proxy".equals(streamKind) && j.proxyUrl != null) return core.api.resolve(j.proxyUrl);
        String base = j.streamUrl != null && !j.streamUrl.isEmpty() ? core.api.resolve(j.streamUrl)
                : core.api.resolve("/api/play/" + MetaApi.idPath(id) + "/stream");
        StringBuilder sb = new StringBuilder(base);
        sb.append(base.contains("?") ? "&" : "?").append("t=").append(Math.max(0, seekBase))
                .append("&q=").append(quality).append("&mode=").append(streamMode.isEmpty() ? "remux" : streamMode)
                .append("&aidx=").append(audioIndex);
        if (!encOverride.isEmpty()) sb.append("&enc=").append(encOverride);
        return sb.toString();
    }

    /** 302 external direct URL (fresh signing optional). */
    public String directExternalURL(boolean fresh) {
        Models.PlayInfo j = info;
        if (j == null) return "";
        String u = j.externalDirectUrl != null && !j.externalDirectUrl.isEmpty() ? j.externalDirectUrl
                : core.api.resolve(j.directUrl != null && !j.directUrl.isEmpty() ? j.directUrl : "/api/play/" + MetaApi.idPath(id) + "/direct");
        if (fresh) u += (u.contains("?") ? "&" : "?") + "fresh=1";
        return u;
    }

    public String externalPlayUrl() {
        return directExternalURL(false);
    }

    public Models.Episode nextEpisode() {
        Models.PlayInfo j = info;
        if (j == null || j.episodes == null || j.nextId == null || j.nextId.isEmpty()) return null;
        for (Models.Episode e : j.episodes) {
            if (j.nextId.equals(e.id)) return e;
        }
        return null;
    }

    public PlayerPrefs.Skip getSkip() {
        return skip;
    }

    public void setSkip(PlayerPrefs.Skip patch) {
        if (patch == null) return;
        skip.intro = Math.max(0, patch.intro);
        skip.outro = Math.max(0, patch.outro);
        prefs.saveSkip(id, skip);
        introChecked = false;
        outroFired = false;
        emit(l -> l.onSkip(skip));
    }

    // ------------------------------------------------------------------
    // Subtitles (custom overlay) + embedded tracks
    // ------------------------------------------------------------------
    private static boolean isSubtitleTrack(FSTrackInfo t) {
        if (t == null) return false;
        int type = t.getTrackType();
        return type == ITrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT || type == ITrackInfo.MEDIA_TRACK_TYPE_SUBTITLE;
    }

    /** Embedded subtitle streams in stream order (external FSPlayer subtitles are excluded). */
    private List<FSTrackInfo> subtitleInfos() {
        FSPlayer p = player;
        if (p == null) return Collections.emptyList();
        FSTrackInfo[] all;
        try {
            all = p.getTrackInfo();
        } catch (RuntimeException e) {
            return Collections.emptyList();
        }
        if (all == null) return Collections.emptyList();
        List<FSTrackInfo> out = new ArrayList<>();
        for (FSTrackInfo t : all) {
            if (!isSubtitleTrack(t)) continue;
            String ex = null;
            try {
                ex = t.getExSubtitleUrl();
            } catch (RuntimeException ignored) {
            }
            if (ex != null && !ex.isEmpty()) continue;
            out.add(t);
        }
        return out;
    }

    private List<Integer> audioStreamIds() {
        FSPlayer p = player;
        List<Integer> out = new ArrayList<>();
        if (p == null) return out;
        FSTrackInfo[] all;
        try {
            all = p.getTrackInfo();
        } catch (RuntimeException e) {
            return out;
        }
        if (all == null) return out;
        for (FSTrackInfo t : all) {
            if (t != null && t.getTrackType() == ITrackInfo.MEDIA_TRACK_TYPE_AUDIO) out.add(t.getStreamIndex());
        }
        return out;
    }

    private String subtitleLabel(FSTrackInfo t, int pos) {
        String title = null, lang = null, codec = "";
        try {
            title = t.getTitle();
            lang = t.getLanguage();
            if (t.getStreamMeta() != null && t.getStreamMeta().mCodecName != null) codec = t.getStreamMeta().mCodecName;
        } catch (RuntimeException ignored) {
        }
        boolean hasLang = lang != null && !lang.isEmpty() && !"und".equalsIgnoreCase(lang);
        StringBuilder sb = new StringBuilder();
        if (title != null && !title.isEmpty()) {
            sb.append(title);
            if (hasLang && !title.toLowerCase(Locale.ROOT).contains(lang.toLowerCase(Locale.ROOT))) {
                sb.append(" · ").append(lang);
            }
        } else if (hasLang) {
            sb.append(lang);
        } else {
            sb.append("字幕 ").append(pos + 1);
        }
        if (codec != null && !codec.isEmpty()) {
            String c = codec.toLowerCase(Locale.ROOT);
            if (c.contains("pgs")) c = "PGS";
            else if (c.startsWith("dvd")) c = "DVDSUB";
            else if (c.contains("dvb")) c = "DVBSUB";
            else if (c.contains("ass") || c.contains("ssa")) c = "ASS";
            else if (c.contains("subrip") || c.contains("srt")) c = "SRT";
            else if (c.contains("webvtt") || c.contains("vtt")) c = "VTT";
            else c = codec.toUpperCase(Locale.ROOT);
            sb.append(" (").append(c).append(")");
        }
        return sb.toString();
    }

    public List<TextTrack> embeddedTracks() {
        List<TextTrack> out = new ArrayList<>();
        List<FSTrackInfo> list = subtitleInfos();
        for (int i = 0; i < list.size(); i++) {
            TextTrack t = new TextTrack();
            t.index = i;
            t.label = subtitleLabel(list.get(i), i);
            out.add(t);
        }
        return out;
    }

    private void applyTextTrackSelection() {
        FSPlayer p = player;
        if (p == null) return;
        boolean embedded = subs.useEmbeddedTrack();
        List<FSTrackInfo> list = subtitleInfos();
        StringBuilder sigB = new StringBuilder(embedded ? "e" + subs.embeddedIndex : "off");
        sigB.append(':').append(list.size());
        for (FSTrackInfo t : list) sigB.append(':').append(t.getStreamIndex());
        String sig = sigB.toString();
        if (sig.equals(appliedTextSig)) return;
        appliedTextSig = sig;
        try {
            int cur = p.getSelectedTrack(ITrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT);
            int want = -1;
            if (embedded && !list.isEmpty()) {
                int idx = Math.max(0, Math.min(subs.embeddedIndex, list.size() - 1));
                want = list.get(idx).getStreamIndex();
            }
            if (want >= 0) {
                if (cur != want) p.selectTrack(want);
            } else if (cur >= 0) {
                p.deselectTrack(cur);
            }
        } catch (RuntimeException ignored) {
        }
    }

    private void syncEmbeddedTracks() {
        if (destroyed || !onMain()) return;
        List<FSTrackInfo> list = subtitleInfos();
        subs.setEmbeddedListSize(list.size());
        int cur = -1;
        FSPlayer p = player;
        if (p != null) {
            try {
                cur = p.getSelectedTrack(ITrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT);
            } catch (RuntimeException ignored) {
            }
        }
        String sig = "n" + list.size() + "|" + (subs.useEmbeddedTrack() ? subs.embeddedIndex : -1) + "|" + cur;
        if (sig.equals(appliedTracksSig)) {
            applyTextTrackSelection();
            return;
        }
        appliedTracksSig = sig;
        appliedTextSig = "";
        applyTextTrackSelection();
        emit(Listener::onEmbeddedTracksChanged);
    }

    /** Currently visible custom subtitle cue text (file mode) or null. */
    public String subtitleText() {
        return lastSubText;
    }

    // ------------------------------------------------------------------
    // Progress
    // ------------------------------------------------------------------
    public void saveProgress(boolean force) {
        Models.PlayInfo j = info;
        if (j == null || destroyed && !force) return;
        double pos = Math.floor(displayTime());
        double dur = Math.floor(duration());
        if (pos < 1 && j.position <= 0) return;
        core.io(() -> {
            try {
                core.meta.saveProgress(id, pos, dur);
            } catch (Exception ignored) {
            }
        });
    }

    // ------------------------------------------------------------------
    // ISO flow (fallback: cache the whole image on the server when direct is impossible)
    // ------------------------------------------------------------------
    private void startISOFlow() {
        Models.PlayInfo j = info;
        if (j == null) return;
        isoWaiting = true;
        started = true;
        clearFatal();
        Models.IsoState st = j.isoState != null ? j.isoState : new Models.IsoState();
        emit(l -> l.onIso(st));
        emitBuffer(true, "ISO 光盘镜像准备中…", "服务器正在按需读取镜像内主视频流或缓存到本地，完成后自动起播", true);
        isoTriggerUrl = core.meta.streamUrl(id, 0, quality, "transcode", audioIndex, encOverride);
        startIsoTrigger();
        isoPollGen++;
        pollIso(isoPollGen);
    }

    private void startIsoTrigger() {
        cancelIsoTrigger();
        try {
            Request req = new Request.Builder().url(isoTriggerUrl).header("User-Agent", Core.USER_AGENT).build();
            isoCall = core.api.okHttpClient().newCall(req);
            isoCall.enqueue(new Callback() {
                @Override
                public void onFailure(Call call, java.io.IOException e) {
                }

                @Override
                public void onResponse(Call call, Response response) {
                    try {
                        response.close();
                    } catch (RuntimeException ignored) {
                    }
                }
            });
        } catch (RuntimeException ignored) {
        }
    }

    private void cancelIsoTrigger() {
        Call c = isoCall;
        isoCall = null;
        if (c != null) {
            try {
                c.cancel();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void pollIso(final int gen) {
        if (destroyed || gen != isoPollGen || !isoWaiting) return;
        handler.postDelayed(() -> {
            if (destroyed || gen != isoPollGen || !isoWaiting) return;
            core.async(() -> core.meta.playInfo(id), new Core.Cb<Models.PlayInfo>() {
                @Override
                public void ok(Models.PlayInfo j) {
                    if (destroyed || gen != isoPollGen || !isoWaiting || j == null) return;
                    if (j.isoState != null) emit(l -> l.onIso(j.isoState));
                    boolean ready = j.isoDirect || (j.isoState != null && j.isoState.cached);
                    if (ready) {
                        isoWaiting = false;
                        cancelIsoTrigger();
                        info = j;
                        setDuration(j.duration);
                        if (j.probe != null && !audioTouched) audioIndex = preferredAudioIdx(j.probe, j.preferredAudioIndex);
                        emit(l -> l.onInfo(j));
                        emitBuffer(false, "", "", false);
                        emitTime();
                        startPlayback(0);
                    } else {
                        pollIso(gen);
                    }
                }

                @Override
                public void fail(ApiException e) {
                    pollIso(gen);
                }
            });
        }, 1300);
    }

    // ------------------------------------------------------------------
    // FSPlayer events + periodic tick
    // ------------------------------------------------------------------
    private void onPrepared() {
        FSPlayer p = player;
        if (p == null || destroyed) return;
        try {
            long d = p.getDuration();
            if (d > 0 && !"stream".equals(streamKind)) setDuration(d / 1000.0);
        } catch (RuntimeException ignored) {
        }
        try {
            p.setScalingMode(FSPlayer.FS_SCALING_MODE_ASPECT_FIT);
            p.setSpeed((float) rate);
            float vol = prefs.volume();
            p.setVolume(vol, vol);
            if (pendingStartMs > 0) {
                p.seekTo(pendingStartMs);
                pendingStartMs = 0;
            }
            ended = false;
            p.start();
        } catch (RuntimeException ignored) {
        }
        syncEmbeddedTracks();
        emitTime();
        startVideoRenderWatch();
    }

    private void onCompletion() {
        if (destroyed) return;
        ended = true;
        clearWatchdog();
        emitBuffer(false, "", "", false);
        onEndedInternal();
    }

    private void onPlayerError(int what, int extra) {
        if (destroyed) return;
        lastErrorDetail = describeError(what, extra);
        Log.w(TAG, "playback error what=" + what + " extra=" + extra);
        onPlaybackError("");
    }

    private void onPlayerInfo(int what, int extra) {
        if (destroyed) return;
        switch (what) {
            case IMediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START:
                onFirstFrame();
                break;
            case IMediaPlayer.MEDIA_INFO_BUFFERING_START:
                if (started && hasRendered && !fatal && !isoWaiting) {
                    if (bufferingStartedAtMs == 0) bufferingStartedAtMs = SystemClock.elapsedRealtime();
                    emitBuffer(true, "缓冲中…", bufferDesc(), false);
                }
                break;
            case IMediaPlayer.MEDIA_INFO_BUFFERING_END:
                if (!isoWaiting && !fatal) emitBuffer(false, "", "", false);
                break;
            case IMediaPlayer.MEDIA_INFO_SELECTED_STREAM_CHANGED:
                syncEmbeddedTracks();
                break;
            default:
                break;
        }
    }

    private void onFirstFrame() {
        long firstFrameMs = playRequestedAtMs > 0 ? SystemClock.elapsedRealtime() - playRequestedAtMs : 0;
        if (!hasRendered) {
            hasRendered = true;
            Log.i(TAG, "firstFrame=" + firstFrameMs + "ms kind=" + streamKind + " item=" + id);
        }
        clearWatchdog();
        if (bufferingStartedAtMs > 0) {
            rebufferCount++;
            Log.i(TAG, "rebuffer=" + (SystemClock.elapsedRealtime() - bufferingStartedAtMs) + "ms count=" + rebufferCount + " item=" + id);
            bufferingStartedAtMs = 0;
        }
        emitBuffer(false, "", "", false);
        emitTime();
    }

    // ------------------------------------------------------------------
    // Hardware decoder / renderer verification (hard decode only, never software)
    // ------------------------------------------------------------------
    /*
     * FSPlayer renders HDR (BT.2020 / PQ / HLG) MediaCodec frames ONLY through
     * its Vulkan backend: MediaCodec -> AImageReader(AHardwareBuffer) -> VkImage
     * external memory -> external.frag (hdr2sdr tone mapping). The OpenGL ES 3
     * backend rejects HDR hardware frames ("MediaCodec OES rejects HDR/BT2020"),
     * which produced sound-but-black video. "auto" already selects Vulkan with
     * AHB on devices that support it (required for zero-copy HDR), and ES3
     * otherwise; this watch verifies the HDR Blu-ray ISO path only and reports
     * an explicit error instead of silently falling back to software. All other
     * streams (normal 302 direct / proxy) keep FSPlayer's default behavior.
     * Hardware decode is reported as MEDIACODEC (2, legacy decoder) or
     * AVCODEC_HW (4, FFmpeg mediacodec hwaccel frames) — both count as hardware.
     */
    private void startVideoRenderWatch() {
        FSPlayer p = player;
        if (p == null || destroyed) return;
        final int seq = playSeq;
        boolean hdr = isHdrSource();
        Log.i(TAG, "prepared kind=" + streamKind + " decoder=" + decoderName(decoderOf(p))
                + " backend=" + backendName(rendererBackendOf(p)) + " size=" + videoSize(p)
                + " hdr=" + hdr + " item=" + id);
        if ("iso".equals(streamKind) && hdr) scheduleHardwareCheck(seq, 0);
        scheduleDiagProbe(seq, 0);
    }

    /*
     * Read back the presented frame and log how much of it is non-black.
     * Distinguishes a truly black render (decode/OES/AHB output empty) from a
     * layer that the display compositor hides.
     */
    private void scheduleDiagProbe(final int seq, final int attempt) {
        if (destroyed) return;
        handler.postDelayed(() -> runDiagProbe(seq, attempt), 3500);
    }

    private void runDiagProbe(final int seq, final int attempt) {
        if (destroyed || seq != playSeq || !started) return;
        final FSPlayer p = player;
        if (p == null) return;
        final double pos;
        try {
            pos = p.getCurrentPosition() / 1000.0;
        } catch (RuntimeException e) {
            return;
        }
        if (pos < 1.0) {
            if (attempt < 6) scheduleDiagProbe(seq, attempt + 1);
            return;
        }
        core.io(() -> {
            if (destroyed) return;
            int w = 0, h = 0;
            float lit = 0f, avg = 0f;
            try {
                Bitmap bmp = p.getSnapshot();
                if (bmp != null) {
                    w = bmp.getWidth();
                    h = bmp.getHeight();
                    int stepX = Math.max(1, w / 64), stepY = Math.max(1, h / 64);
                    long sum = 0;
                    int n = 0, nonBlack = 0;
                    for (int y = 0; y < h; y += stepY) {
                        for (int x = 0; x < w; x += stepX) {
                            int c = bmp.getPixel(x, y);
                            int lum = (((c >> 16) & 0xff) * 299 + ((c >> 8) & 0xff) * 587 + (c & 0xff) * 114) / 1000;
                            sum += lum;
                            n++;
                            if (lum > 16) nonBlack++;
                        }
                    }
                    lit = n > 0 ? (float) nonBlack * 100f / n : 0f;
                    avg = n > 0 ? (float) sum / n : 0f;
                    bmp.recycle();
                }
            } catch (Throwable ignored) {
            }
            float vfps = 0f;
            try {
                vfps = p.getVideoOutputFramesPerSecond();
            } catch (RuntimeException ignored) {
            }
            int dec = decoderOf(p);
            int backend = rendererBackendOf(p);
            Log.i(TAG, "diag probe kind=" + streamKind + " decoder=" + decoderName(dec)
                    + " backend=" + backendName(backend) + " snap=" + w + "x" + h
                    + " lit=" + String.format(Locale.US, "%.1f%%", lit)
                    + " avg=" + String.format(Locale.US, "%.1f", avg)
                    + " vfps=" + String.format(Locale.US, "%.1f", vfps) + " item=" + id);
        });
    }

    private boolean isHdrSource() {
        Models.PlayInfo j = info;
        if (j != null && j.hdr != null && !j.hdr.trim().isEmpty()) return true;
        return trackLooksHdr();
    }

    private void scheduleHardwareCheck(final int seq, final int attempt) {
        if (destroyed) return;
        handler.postDelayed(() -> checkHardwarePath(seq, attempt), attempt == 0 ? 1200 : 2000);
    }

    private void checkHardwarePath(final int seq, final int attempt) {
        if (destroyed || seq != playSeq || fatal) return;
        FSPlayer p = player;
        if (p == null) return;
        int dec = decoderOf(p);
        int backend = rendererBackendOf(p);
        // The decoder property can still be UNKNOWN for a moment after prepare.
        if (dec == FSPlayer.FFP_PROPV_DECODER_UNKNOWN && attempt < 4) {
            scheduleHardwareCheck(seq, attempt + 1);
            return;
        }
        Log.i(TAG, "hardware path kind=" + streamKind + " decoder=" + decoderName(dec)
                + " backend=" + backendName(backend) + " hdr=" + isHdrSource() + " item=" + id);
        int at = (int) Math.max(0, Math.floor(lastPos));
        if (backend != 2) {
            fatal("该片源为 HDR 原画，但当前设备未能启用 Vulkan 渲染后端（实际：" + backendName(backend)
                    + "）。FSPlayer 的 OpenGL ES 3 后端无法显示 HDR 硬解画面，已按要求保持硬解、不切换软解。"
                    + "可点「服务器转码兜底」输出 SDR H.264（可继续硬解），或使用外部播放器。", at, true);
            return;
        }
        if (!isHardwareDecoder(dec)) {
            fatal("当前设备未能为 HDR 片源启用 MediaCodec 硬解（实际解码器：" + decoderName(dec)
                    + "，Vulkan 硬解零拷贝不可用）。已按要求保持硬解、不切换软解，"
                    + "可点「服务器转码兜底」或使用外部播放器。", at, true);
            return;
        }
        schedulePictureProbe(seq, 0);
    }

    private void schedulePictureProbe(final int seq, final int attempt) {
        if (destroyed) return;
        handler.postDelayed(() -> runPictureProbe(seq, attempt), 3000);
    }

    private void runPictureProbe(final int seq, final int attempt) {
        if (destroyed || seq != playSeq || fatal || !started) return;
        final FSPlayer p = player;
        if (p == null) return;
        final double pos;
        final int vw;
        try {
            pos = p.getCurrentPosition() / 1000.0;
            vw = p.getVideoWidth();
        } catch (RuntimeException e) {
            return;
        }
        if (pos < 1.0 || vw <= 0) {
            if (attempt < 6) schedulePictureProbe(seq, attempt + 1);
            return;
        }
        core.io(() -> {
            if (destroyed) return;
            boolean showsPicture = false;
            String evidence = "none";
            try {
                // getSnapshot() reads back the last presented frame; null means the
                // renderer never managed to draw one (or the zero-copy path could
                // not read the last frame back).
                Bitmap bmp = p.getSnapshot();
                if (bmp != null) {
                    showsPicture = true;
                    evidence = "snapshot";
                    bmp.recycle();
                }
            } catch (Throwable ignored) {
            }
            if (!showsPicture) {
                // Output FPS counts frames actually handed to the video output
                // (updated in video_refresh right after SDL_VoutDisplayYUVOverlay),
                // so it confirms rendering even when snapshot read-back fails.
                float vfps = 0f;
                try {
                    vfps = p.getVideoOutputFramesPerSecond();
                } catch (RuntimeException ignored) {
                }
                if (vfps > 0.5f) {
                    showsPicture = true;
                    evidence = "vfps=" + vfps;
                }
            }
            Log.i(TAG, "picture probe kind=" + streamKind + " ok=" + showsPicture + " via=" + evidence + " item=" + id);
            if (!showsPicture) core.main(() -> onHardwarePictureMissing(seq, attempt));
        });
    }

    private void onHardwarePictureMissing(int seq, int attempt) {
        if (destroyed || seq != playSeq || fatal) return;
        if (attempt < 2) {
            schedulePictureProbe(seq, attempt + 1);
            return;
        }
        FSPlayer p = player;
        int dec = p == null ? 0 : decoderOf(p);
        String backend = p == null ? "?" : backendName(rendererBackendOf(p));
        Log.w(TAG, "no visible video picture kind=" + streamKind + " decoder=" + decoderName(dec)
                + " backend=" + backend + " item=" + id);
        fatal("硬解已启用（" + decoderName(dec) + " / " + backend + "），但设备 Vulkan 渲染器未能输出可见画面。"
                + "可点「服务器转码兜底」（SDR H.264 硬解可播）或使用外部播放器。",
                (int) Math.max(0, Math.floor(lastPos)), true);
    }

    private static int decoderOf(FSPlayer p) {
        try {
            return p.getVideoDecoder();
        } catch (RuntimeException e) {
            return FSPlayer.FFP_PROPV_DECODER_UNKNOWN;
        }
    }

    /**
     * FSPlayer reports hardware video decode in two ways: legacy ijkplayer
     * MediaCodec decoders as MEDIACODEC (2), and FFmpeg 8 hwaccel decoders
     * ("hevc_mediacodec" etc., frames in AV_PIX_FMT_MEDIACODEC) as AVCODEC_HW (4).
     * Both are MediaCodec hardware decoding on Android; neither is software.
     */
    private static boolean isHardwareDecoder(int d) {
        return d == FSPlayer.FFP_PROPV_DECODER_MEDIACODEC || d == FSPlayer.FFP_PROPV_DECODER_AVCODEC_HW;
    }

    private static String decoderName(int d) {
        if (d == FSPlayer.FFP_PROPV_DECODER_MEDIACODEC) return "mediacodec";
        if (d == FSPlayer.FFP_PROPV_DECODER_AVCODEC_HW) return "mediacodec-hw";
        if (d == FSPlayer.FFP_PROPV_DECODER_AVCODEC) return "software";
        return "unknown(" + d + ")";
    }

    /** FSPlayer's actual Android rendering backend: 1 = OpenGL ES 3, 2 = Vulkan, 0 = not initialised. */
    private static int rendererBackendOf(FSPlayer p) {
        try {
            // FFP_PROP_INT64_VIDEO_RENDERER (package-private constant in FSPlayer, value 20024).
            return (int) p.getPropertyLong(20024, 0);
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static String backendName(int b) {
        if (b == 1) return "opengl";
        if (b == 2) return "vulkan";
        return "unknown(" + b + ")";
    }

    private static String videoSize(FSPlayer p) {
        try {
            return p.getVideoWidth() + "x" + p.getVideoHeight();
        } catch (RuntimeException e) {
            return "?";
        }
    }

    /** True when the video stream metadata declares HDR / wide-gamut (BT.2020, PQ, HLG). */
    private boolean trackLooksHdr() {
        FSPlayer p = player;
        if (p == null) return false;
        FSTrackInfo[] all;
        try {
            all = p.getTrackInfo();
        } catch (RuntimeException e) {
            return false;
        }
        if (all == null) return false;
        for (FSTrackInfo t : all) {
            if (t == null || t.getTrackType() != ITrackInfo.MEDIA_TRACK_TYPE_VIDEO) continue;
            FSMeta.FSStreamMeta m = null;
            try {
                m = t.getStreamMeta();
            } catch (RuntimeException ignored) {
            }
            if (m == null) continue;
            String trc = m.mColorTransfer == null ? "" : m.mColorTransfer.toLowerCase(Locale.ROOT);
            String pri = m.mColorPrimaries == null ? "" : m.mColorPrimaries.toLowerCase(Locale.ROOT);
            String spc = m.mColorSpace == null ? "" : m.mColorSpace.toLowerCase(Locale.ROOT);
            if (trc.contains("2084") || trc.contains("pq") || trc.contains("hlg") || trc.contains("b67")
                    || pri.contains("2020") || spc.contains("2020")) {
                return true;
            }
        }
        return false;
    }

    private String bufferDesc() {
        Models.PlayInfo j = info;
        boolean tone = j != null && j.toneMap;
        String hdr = j != null && j.hdr != null && !j.hdr.isEmpty() ? j.hdr : "HDR";
        if ("iso".equals(streamKind)) return "正在从 115 CDN 预读 ISO 主影片，NAS 不参与视频传输或转码…";
        if ("direct".equals(streamKind)) return tone ? "正在从 115 CDN 缓冲 " + hdr + " 原画数据…" : "正在从 115 CDN 缓冲数据…";
        if ("proxy".equals(streamKind)) return "服务器正在转发 115 数据流…";
        if ("remux".equals(streamMode)) return tone ? "正在无损转封装 " + hdr + " 原画并传输…" : "正在无损转封装并传输…";
        return tone ? "正在将 " + hdr + " 色调映射为 SDR BT.709 并传输…" : "服务器正在转换并传输数据流（转码兜底）…";
    }

    private void onEndedInternal() {
        saveProgress(false);
        Models.Episode next = nextEpisode();
        boolean auto = next != null && prefs.autoNext();
        emit(l -> l.onEnded(next, auto, false));
    }

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            if (destroyed) return;
            tick();
            handler.postDelayed(this, 500);
        }
    };

    public void tick() {
        FSPlayer p = player;
        if (p == null || destroyed) return;
        double pos = displayTime();
        double dur = duration();
        emitTime();
        String text = subs.textAt(pos);
        if (!Objects.equals(text, lastSubText)) {
            lastSubText = text;
            emit(l -> l.onSubtitleText(text));
        }
        if (!started || dur <= 0 || ended) {
            lastPos = pos;
            return;
        }
        lastPos = pos;
        if (!introChecked && pos > 0.8) {
            introChecked = true;
            if (skip.intro > 0 && pos < skip.intro - 0.8) {
                emitToast("已跳过片头至 " + Fmt.fmtTime(skip.intro));
                seekTo(skip.intro);
                return;
            }
        }
        if (skip.outro > 0 && !outroFired && pos >= dur - skip.outro) {
            outroFired = true;
            final Models.Episode next = nextEpisode();
            emit(l -> l.onSkipEnding(pos, next));
            if (next != null && prefs.autoNext()) {
                try {
                    p.pause();
                } catch (RuntimeException ignored) {
                }
                emit(l -> l.onEnded(next, true, true));
            } else if ("direct".equals(streamKind) || "proxy".equals(streamKind) || "iso".equals(streamKind)) {
                try {
                    p.seekTo((long) Math.max(0, (dur - 0.4) * 1000));
                } catch (RuntimeException ignored) {
                }
            }
        }
        if (isPlaying()) {
            progressTicks++;
            if (progressTicks % 10 == 0) saveProgress(false);
        }
    }

    public void onHostStop() {
        saveProgress(false);
    }

    public void destroy() {
        if (destroyed) return;
        saveProgress(true);
        destroyed = true;
        pollGen++;
        isoPollGen++;
        clearWatchdog();
        cancelIsoTrigger();
        handler.removeCallbacksAndMessages(null);
        Models.PlayInfo j = info;
        if (j != null && j.iso && !j.isoDirect) {
            core.io(() -> {
                try {
                    core.meta.isoCancel(id);
                } catch (Exception ignored) {
                }
            });
        }
        subs.setListener(null);
        FSPlayer p = player;
        player = null;
        if (p != null) {
            try {
                p.setDisplay(null);
            } catch (Throwable ignored) {
            }
            try {
                p.release();
            } catch (Throwable ignored) {
            }
        }
        if (playerView != null) {
            playerView.setSurfaceListener(null);
            playerView = null;
        }
        listener = null;
    }
}
