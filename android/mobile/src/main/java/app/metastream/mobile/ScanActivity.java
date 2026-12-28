package app.metastream.mobile;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Size;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import app.metastream.core.ApiException;
import app.metastream.core.Core;
import app.metastream.core.Fmt;
import app.metastream.core.Models;
import app.metastream.core.QrDecoder;
import app.metastream.core.QrLogin;
import app.metastream.core.Ui;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * "扫一扫" — scans the QR code shown on the TV login screen and authorizes that TV to sign in
 * with the phone's account (POST /api/auth/qr/approve).
 */
public class ScanActivity extends AppCompatActivity {
    private Core core;
    private TextureView previewView;
    private TextView hint;
    private ActivityResultLauncher<String> permissionLauncher;

    private HandlerThread bgThread;
    private Handler bgHandler;
    private final ExecutorService decodePool = Executors.newSingleThreadExecutor();
    private final AtomicBoolean decoding = new AtomicBoolean(false);
    private volatile boolean scanned = false;
    private boolean dialogShowing = false;
    private long lastRejectToast = 0;

    private String cameraId;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private ImageReader imageReader;
    private Surface previewSurface;
    private Size previewSize;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        core = Core.get();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        WindowInsetsControllerCompat ic = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        ic.setAppearanceLightStatusBars(false);
        ic.setAppearanceLightNavigationBars(false);
        setContentView(buildRoot());
        bgThread = new HandlerThread("ms-scan");
        bgThread.start();
        bgHandler = new Handler(bgThread.getLooper());
        permissionLauncher = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            if (granted) {
                startPreviewIfReady();
            } else {
                Ui.toast(this, "需要相机权限才能扫码");
                finish();
            }
        });
        if (hasCameraPermission()) {
            startPreviewIfReady();
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA);
        }
    }

    private boolean hasCameraPermission() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private View buildRoot() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        previewView = new TextureView(this);
        previewView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                if (hasCameraPermission()) openCamera();
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture surface) {
            }
        });
        root.addView(previewView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout header = Widgets.hbox(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Widgets.dp(8), Widgets.dp(10), Widgets.dp(16), Widgets.dp(8));
        ImageView close = Widgets.tapIcon(this, app.metastream.core.R.drawable.ic_close, Color.WHITE, 24, 10);
        close.setOnClickListener(v -> finish());
        header.addView(close);
        TextView title = Widgets.tv(this, "扫一扫", 18, Color.WHITE, true);
        title.setPadding(Widgets.dp(4), 0, 0, 0);
        header.addView(title);
        FrameLayout.LayoutParams headLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        root.addView(header, headLp);

        int w = getResources().getDisplayMetrics().widthPixels;
        int frameSize = Math.min(Widgets.dp(260), (int) (w * 0.68f));
        View frame = new View(this);
        GradientDrawable frameBg = new GradientDrawable();
        frameBg.setColor(0x26000000);
        frameBg.setCornerRadius(Widgets.dp(18));
        frameBg.setStroke(Widgets.dp(3), 0xFFFFFFFF);
        frame.setBackground(frameBg);
        FrameLayout.LayoutParams frameLp = new FrameLayout.LayoutParams(frameSize, frameSize, Gravity.CENTER);
        frameLp.topMargin = -Widgets.dp(50);
        root.addView(frame, frameLp);

        hint = Widgets.tv(this, "对准电视上的登录二维码，识别后确认即可登录", 13.5f, Color.WHITE, false);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(Widgets.dp(24), 0, Widgets.dp(24), 0);
        FrameLayout.LayoutParams hintLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        hintLp.bottomMargin = Widgets.dp(72);
        root.addView(hint, hintLp);

        TextView note = Widgets.tv(this, "仅支持 MetaStream TV 端的登录二维码", 12, 0xFF9AA6B2, false);
        note.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams noteLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        noteLp.bottomMargin = Widgets.dp(40);
        root.addView(note, noteLp);
        return root;
    }

    private void startPreviewIfReady() {
        if (!hasCameraPermission()) return;
        if (previewView != null && previewView.isAvailable()) openCamera();
    }

    // ------------------------------------------------------------------
    // Camera2 preview + analysis stream
    // ------------------------------------------------------------------
    private void openCamera() {
        if (cameraDevice != null || isFinishing() || isDestroyed()) return;
        try {
            CameraManager cm = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
            if (cm == null) {
                Ui.toast(this, "无法访问摄像头服务");
                finish();
                return;
            }
            String[] ids = cm.getCameraIdList();
            if (ids == null || ids.length == 0) {
                Ui.toast(this, "未找到可用摄像头");
                finish();
                return;
            }
            if (cameraId == null) {
                cameraId = ids[0];
                for (String id : ids) {
                    CameraCharacteristics ch = cm.getCameraCharacteristics(id);
                    Integer facing = ch.get(CameraCharacteristics.LENS_FACING);
                    if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                        cameraId = id;
                        break;
                    }
                }
            }
            CameraCharacteristics ch = cm.getCameraCharacteristics(cameraId);
            StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map == null) {
                Ui.toast(this, "摄像头不支持预览");
                finish();
                return;
            }
            previewSize = pickSize(map.getOutputSizes(SurfaceTexture.class), 1280, 720);
            Size yuvSize = pickSize(map.getOutputSizes(android.graphics.ImageFormat.YUV_420_888), 1280, 720);
            SurfaceTexture texture = previewView.getSurfaceTexture();
            if (previewSize == null || yuvSize == null || texture == null) {
                Ui.toast(this, "摄像头不支持扫码");
                finish();
                return;
            }
            texture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            previewSurface = new Surface(texture);
            imageReader = ImageReader.newInstance(yuvSize.getWidth(), yuvSize.getHeight(), android.graphics.ImageFormat.YUV_420_888, 2);
            imageReader.setOnImageAvailableListener(this::onFrame, bgHandler);
            cm.openCamera(cameraId, deviceCallback, bgHandler);
        } catch (CameraAccessException | SecurityException | IllegalArgumentException e) {
            Ui.toast(this, "打开摄像头失败：" + e.getMessage());
            finish();
        }
    }

    private static Size pickSize(Size[] sizes, int targetW, int targetH) {
        if (sizes == null || sizes.length == 0) return null;
        Size best = null;
        double bestScore = Double.MAX_VALUE;
        double targetRatio = (double) targetW / targetH;
        for (Size s : sizes) {
            if (s.getWidth() > 1920 || s.getHeight() > 1920) continue;
            double ratio = (double) s.getWidth() / s.getHeight();
            double score = Math.abs(ratio - targetRatio) * 1000 + Math.abs(s.getWidth() - targetW) * 0.01;
            if (score < bestScore) {
                bestScore = score;
                best = s;
            }
        }
        return best != null ? best : sizes[0];
    }

    private final CameraDevice.StateCallback deviceCallback = new CameraDevice.StateCallback() {
        @Override
        public void onOpened(CameraDevice camera) {
            cameraDevice = camera;
            createSession();
        }

        @Override
        public void onDisconnected(CameraDevice camera) {
            try {
                camera.close();
            } catch (RuntimeException ignored) {
            }
            cameraDevice = null;
        }

        @Override
        public void onError(CameraDevice camera, int error) {
            try {
                camera.close();
            } catch (RuntimeException ignored) {
            }
            cameraDevice = null;
            runOnUiThread(() -> {
                if (!isFinishing()) {
                    Ui.toast(ScanActivity.this, "摄像头异常（" + error + "）");
                    finish();
                }
            });
        }
    };

    private void createSession() {
        final CameraDevice device = cameraDevice;
        final Surface preview = previewSurface;
        final ImageReader reader = imageReader;
        if (device == null || preview == null || reader == null) return;
        try {
            device.createCaptureSession(Arrays.asList(preview, reader.getSurface()), new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(CameraCaptureSession session) {
                    if (cameraDevice == null) return;
                    captureSession = session;
                    try {
                        CaptureRequest.Builder b = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                        b.addTarget(preview);
                        b.addTarget(reader.getSurface());
                        b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                        b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
                        session.setRepeatingRequest(b.build(), null, bgHandler);
                    } catch (CameraAccessException | IllegalStateException e) {
                        runOnUiThread(() -> {
                            if (!isFinishing()) Ui.toast(ScanActivity.this, "启动预览失败：" + e.getMessage());
                        });
                    }
                }

                @Override
                public void onConfigureFailed(CameraCaptureSession session) {
                    runOnUiThread(() -> {
                        if (!isFinishing()) Ui.toast(ScanActivity.this, "摄像头配置失败");
                    });
                }
            }, bgHandler);
        } catch (CameraAccessException | IllegalStateException e) {
            runOnUiThread(() -> {
                if (!isFinishing()) Ui.toast(ScanActivity.this, "启动预览失败：" + e.getMessage());
            });
        }
    }

    private void closeCamera() {
        if (captureSession != null) {
            try {
                captureSession.close();
            } catch (RuntimeException ignored) {
            }
            captureSession = null;
        }
        if (cameraDevice != null) {
            try {
                cameraDevice.close();
            } catch (RuntimeException ignored) {
            }
            cameraDevice = null;
        }
        if (imageReader != null) {
            try {
                imageReader.close();
            } catch (RuntimeException ignored) {
            }
            imageReader = null;
        }
        if (previewSurface != null) {
            try {
                previewSurface.release();
            } catch (RuntimeException ignored) {
            }
            previewSurface = null;
        }
    }

    // ------------------------------------------------------------------
    // Frame decoding
    // ------------------------------------------------------------------
    private void onFrame(ImageReader reader) {
        Image img = null;
        try {
            img = reader.acquireLatestImage();
            if (img == null || scanned || dialogShowing) return;
            if (!decoding.compareAndSet(false, true)) return;
            final int w = img.getWidth();
            final int h = img.getHeight();
            final byte[] luma;
            try {
                luma = lumaFrom(img);
            } catch (RuntimeException e) {
                decoding.set(false);
                return;
            }
            decodePool.execute(() -> {
                String text = null;
                try {
                    if (!scanned) text = QrDecoder.decodeLuma(luma, w, h);
                } catch (RuntimeException ignored) {
                } finally {
                    decoding.set(false);
                }
                if (text != null) {
                    final String found = text;
                    runOnUiThread(() -> onScanned(found));
                }
            });
        } catch (RuntimeException ignored) {
        } finally {
            if (img != null) {
                try {
                    img.close();
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    /** Copies the Y (luminance) plane of a YUV_420_888 frame into a tightly packed byte array. */
    private static byte[] lumaFrom(Image img) {
        Image.Plane plane = img.getPlanes()[0];
        ByteBuffer buf = plane.getBuffer();
        int w = img.getWidth();
        int h = img.getHeight();
        int rowStride = plane.getRowStride();
        int pixelStride = plane.getPixelStride();
        byte[] out = new byte[w * h];
        byte[] row = new byte[rowStride];
        buf.rewind();
        for (int y = 0; y < h; y++) {
            int remaining = buf.remaining();
            if (remaining <= 0) break;
            int len = Math.min(rowStride, remaining);
            buf.get(row, 0, len);
            if (pixelStride == 1) {
                System.arraycopy(row, 0, out, y * w, Math.min(w, len));
            } else {
                for (int x = 0; x < w && x * pixelStride < len; x++) {
                    out[y * w + x] = row[x * pixelStride];
                }
            }
        }
        return out;
    }

    private void onScanned(String text) {
        if (isFinishing() || isDestroyed() || scanned || dialogShowing) return;
        final String token = QrLogin.tokenFrom(text);
        if (token.isEmpty()) {
            long now = SystemClock.elapsedRealtime();
            if (now - lastRejectToast > 2500) {
                lastRejectToast = now;
                Ui.toast(this, "这不是 MetaStream TV 端的登录二维码");
            }
            return;
        }
        scanned = true;
        dialogShowing = true;
        Models.UserView u = core.user();
        String who = u == null || TextUtils.isEmpty(u.username) ? "当前账号" : (u.username + "（" + Fmt.roleLabel(u.role) + "）");
        new AlertDialog.Builder(this)
                .setTitle("允许 TV 端登录？")
                .setMessage("将允许电视端以「" + who + "」身份登录。\n请确认二维码来自你正在登录的电视。")
                .setCancelable(false)
                .setNegativeButton("取消", (d, w) -> {
                    dialogShowing = false;
                    scanned = false;
                })
                .setPositiveButton("允许登录", (d, w) -> approve(token))
                .show();
    }

    private void approve(String token) {
        hint.setText("正在确认 TV 登录…");
        core.async(() -> core.meta.qrLoginApprove(token), new Core.Cb<Models.QRLoginApprove>() {
            @Override
            public void ok(Models.QRLoginApprove r) {
                String name = r != null && !TextUtils.isEmpty(r.username) ? r.username : (core.user() == null ? "" : core.user().username);
                Ui.toast(ScanActivity.this, "已允许 TV 端登录" + (TextUtils.isEmpty(name) ? "" : "：" + name));
                finish();
            }

            @Override
            public void fail(ApiException e) {
                dialogShowing = false;
                scanned = false;
                hint.setText("对准电视上的登录二维码，识别后确认即可登录");
                new AlertDialog.Builder(ScanActivity.this)
                        .setTitle("授权失败")
                        .setMessage(Ui.errText(e) + "\n\n请刷新电视上的二维码后重新扫描。")
                        .setCancelable(false)
                        .setNegativeButton("关闭", (d, w) -> finish())
                        .setPositiveButton("重新扫描", (d, w) -> scanned = false)
                        .show();
            }
        });
    }

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------
    @Override
    protected void onResume() {
        super.onResume();
        startPreviewIfReady();
    }

    @Override
    protected void onPause() {
        super.onPause();
        closeCamera();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        closeCamera();
        decodePool.shutdownNow();
        if (bgThread != null) bgThread.quitSafely();
    }
}
