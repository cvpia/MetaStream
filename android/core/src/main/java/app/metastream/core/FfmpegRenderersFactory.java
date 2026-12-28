package app.metastream.core;

import android.content.Context;
import android.os.Handler;
import android.util.Log;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.decoder.ffmpeg.ExperimentalFfmpegVideoRenderer;
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer;
import androidx.media3.decoder.ffmpeg.FfmpegLibrary;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.video.VideoRendererEventListener;
import java.util.ArrayList;

/**
 * RenderersFactory with the bundled FFmpeg decoder extension wired in.
 *
 * <p>Hardware MediaCodec renderers stay first (best power/perf for common
 * codecs); the FFmpeg audio renderer (AC3/EAC3/DTS/TrueHD/FLAC/MP3/…) and the
 * experimental FFmpeg video renderer (HEVC 10-bit, MPEG-2, VC-1, older devices)
 * are appended as fallbacks, so the app plays files without external codecs.
 */
public class FfmpegRenderersFactory extends DefaultRenderersFactory {
    private static final String TAG = "MetaStreamCodec";
    private final boolean enableFfmpegVideo;

    public FfmpegRenderersFactory(Context context) {
        this(context, true);
    }

    public FfmpegRenderersFactory(Context context, boolean enableFfmpegVideo) {
        super(context);
        this.enableFfmpegVideo = enableFfmpegVideo;
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_OFF);
        setEnableDecoderFallback(true);
    }

    @Override
    protected void buildAudioRenderers(Context context, int extensionRendererMode, MediaCodecSelector mediaCodecSelector,
            boolean enableDecoderFallback, AudioSink audioSink, Handler eventHandler,
            AudioRendererEventListener eventListener, ArrayList<Renderer> out) {
        super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out);
        try {
            if (FfmpegLibrary.isAvailable()) {
                out.add(new FfmpegAudioRenderer(eventHandler, eventListener, audioSink));
            } else {
                Log.w(TAG, "FFmpeg audio decoder native library not available for this ABI");
            }
        } catch (Throwable t) {
            Log.w(TAG, "Unable to add FFmpeg audio renderer", t);
        }
    }

    @Override
    protected void buildVideoRenderers(Context context, int extensionRendererMode, MediaCodecSelector mediaCodecSelector,
            boolean enableDecoderFallback, Handler eventHandler, VideoRendererEventListener eventListener,
            long allowedVideoJoiningTimeMs, ArrayList<Renderer> out) {
        super.buildVideoRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out);
        if (!enableFfmpegVideo) return;
        try {
            if (FfmpegLibrary.isAvailable()) {
                out.add(new ExperimentalFfmpegVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener, MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY));
            }
        } catch (Throwable t) {
            Log.w(TAG, "Unable to add FFmpeg video renderer", t);
        }
    }

    public static boolean isFfmpegAvailable() {
        try {
            return FfmpegLibrary.isAvailable();
        } catch (Throwable t) {
            return false;
        }
    }

    public static String ffmpegVersion() {
        try {
            return FfmpegLibrary.getVersion();
        } catch (Throwable t) {
            return "";
        }
    }
}
