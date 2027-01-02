package app.metastream.core;

import android.content.Context;
import android.graphics.Color;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/**
 * Video output surface for the FSPlayer engine. Drop-in replacement for the
 * Media3 PlayerView usage in the phone / TV players: the surrounding layouts
 * only rely on it being a black, full-size container that can be scaled for
 * pinch zoom, plus the handful of no-op configuration setters below.
 */
public class PlayerView extends FrameLayout {
    public static final int RESIZE_MODE_FIT = 0;
    public static final int RESIZE_MODE_FILL = 3;

    /** Receives the underlying SurfaceView lifecycle (dispatched on the main thread). */
    public interface SurfaceListener {
        void onSurfaceCreated(SurfaceHolder holder);
        void onSurfaceDestroyed(SurfaceHolder holder);
    }

    private final SurfaceView surface;
    private SurfaceListener surfaceListener;
    private int resizeMode = RESIZE_MODE_FIT;

    public PlayerView(Context context) {
        super(context);
        // No background on the container or the SurfaceView itself. Both live
        // in the window layer, which is composited ABOVE the SurfaceView's own
        // surface layer; an opaque background painted here covers the video
        // with black (sound plays, screen stays black). The player clears the
        // surface to black itself when needed.
        setBackgroundColor(Color.TRANSPARENT);
        surface = new SurfaceView(context);
        surface.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                SurfaceListener l = surfaceListener;
                if (l != null) l.onSurfaceCreated(holder);
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                SurfaceListener l = surfaceListener;
                if (l != null) l.onSurfaceDestroyed(holder);
            }
        });
        addView(surface, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    public void setSurfaceListener(SurfaceListener l) {
        this.surfaceListener = l;
    }

    public SurfaceHolder getSurfaceHolder() {
        return surface.getHolder();
    }

    /** Kept for call-site parity with the previous Media3 view; this view never draws its own controls. */
    public void setUseController(boolean useController) {
    }

    /** Kept for call-site parity with the previous Media3 view; the surface is always opaque black. */
    public void setShutterBackgroundColor(int color) {
    }

    /**
     * 0 = aspect fit (default), anything else = fill. FSPlayer applies the
     * actual scaling mode when playback is prepared.
     */
    public void setResizeMode(int mode) {
        this.resizeMode = mode;
    }

    public int getResizeMode() {
        return resizeMode;
    }
}
