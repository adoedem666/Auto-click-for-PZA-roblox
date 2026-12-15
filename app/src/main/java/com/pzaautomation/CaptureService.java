package com.pzaautomation;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.drawable.Icon;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Display;
import android.widget.Toast;

import java.nio.ByteBuffer;

/**
 * Melihat kotak tempat tombol Enter Bunker muncul, lewat rekaman layar beresolusi kecil.
 * Tidak membaca tulisan: tombol dikenali dari warna HIJAU TERANG (zombie hijau kusam tidak terhitung).
 * Hijau terlihat -> ketuk tengah warna hijau. Masih hijau -> ketuk lagi setiap "Ulang tiap".
 * Merah terlihat (Exit Bunker) -> di dalam bunker.
 */
public class CaptureService extends Service {

    public static final String EXTRA_CODE = "code";
    public static final String EXTRA_DATA = "data";
    public static final String ACTION_STOP = "com.pzaautomation.STOP";
    private static final String CHANNEL = "capture";
    private static final int MAX_SIDE = 640;       // rekaman kecil: warna tidak butuh detail, jauh lebih ringan
    private static final int FRESH_FRAMES = 2;     // ketuk ulang hanya setelah 2 gambar BARU setelah ketukan masih hijau

    public static volatile CaptureService instance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private VirtualDisplay vd;
    private ImageReader reader;
    private Thread engine;
    private volatile boolean alive = false;
    private int realW, realH, capW, capH, dpi;
    private boolean paused = false;

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        CrashLog.install(this);
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            State.stopAll();
            TapService ts = TapService.instance;
            if (ts != null) ts.hidePanel();
            stopSelf();
            return START_NOT_STICKY;
        }
        startAsForeground();
        if (projection != null) return START_NOT_STICKY;
        if (intent == null) { stopSelf(); return START_NOT_STICKY; }

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        try {
            Intent data = intent.getParcelableExtra(EXTRA_DATA);
            projection = mpm.getMediaProjection(intent.getIntExtra(EXTRA_CODE, 0), data);
        } catch (Exception e) {
            projection = null;
        }
        if (projection == null) {
            State.log("Gagal memulai rekam layar");
            stopSelf();
            return START_NOT_STICKY;
        }
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(() -> stopSelf()); }
        }, main);
        try {
            setupCapture();
        } catch (Exception e) {
            State.log("Gagal merekam layar: " + e.getMessage());
            stopSelf();
            return START_NOT_STICKY;
        }
        instance = this;
        alive = true;
        State.capturing = true;
        State.log("Rekam layar aktif");
        engine = new Thread(this::engineLoop, "enter-bunker");
        engine.start();
        return START_NOT_STICKY;
    }

    private void startAsForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Rekam layar", NotificationManager.IMPORTANCE_LOW));
        PendingIntent piPanel = PendingIntent.getActivity(this, 1,
                new Intent(this, LaunchActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent piStop = PendingIntent.getService(this, 2,
                new Intent(this, CaptureService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Icon ic = Icon.createWithResource(this, android.R.drawable.ic_menu_view);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setContentTitle("PZAautomation aktif")
                .setContentText("Ketuk untuk menampilkan panel")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true)
                .setContentIntent(piPanel)
                .addAction(new Notification.Action.Builder(ic, "Tampilkan panel", piPanel).build())
                .addAction(new Notification.Action.Builder(ic, "Stop semua", piStop).build())
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(1, n);
        }
    }

    @Override
    public void onDestroy() {
        boolean was = State.capturing;
        boolean enter = State.enterOn;
        alive = false;
        State.capturing = false;
        State.inside = false;
        State.setEnter(false);
        if (was) {
            State.log("Rekam layar berhenti");
            if (enter) Toast.makeText(getApplicationContext(),
                    "Rekam layar berhenti. Auto Enter Bunker dimatikan.", Toast.LENGTH_LONG).show();
        }
        instance = null;
        if (engine != null) engine.interrupt();
        try { if (vd != null) vd.release(); } catch (Exception ignored) { }
        try { if (reader != null) reader.close(); } catch (Exception ignored) { }
        try { if (projection != null) projection.stop(); } catch (Exception ignored) { }
        vd = null;
        reader = null;
        projection = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    // ------------------------------------------------------------------ rekam layar

    private Point realSize() {
        DisplayManager dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        Point p = new Point();
        dm.getDisplay(Display.DEFAULT_DISPLAY).getRealSize(p);
        return p;
    }

    private void computeSizes() {
        Point p = realSize();
        realW = p.x;
        realH = p.y;
        float s = Math.min(1f, (float) MAX_SIDE / Math.max(realW, realH));
        capW = Math.max(2, (Math.round(realW * s) / 2) * 2);
        capH = Math.max(2, (Math.round(realH * s) / 2) * 2);
        dpi = Math.max(80, Math.round(getResources().getDisplayMetrics().densityDpi * s));
    }

    private void setupCapture() {
        computeSizes();
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        vd = projection.createVirtualDisplay("pza-capture", capW, capH, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, null);
    }

    /** Layar diputar / ukurannya berubah: sesuaikan rekaman. */
    private synchronized void checkSize() {
        Point p = realSize();
        if (p.x == realW && p.y == realH) return;
        computeSizes();
        ImageReader old = reader;
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        vd.resize(capW, capH, dpi);
        vd.setSurface(paused ? null : reader.getSurface());
        try { old.close(); } catch (Exception ignored) { }
    }

    /** Jeda aliran gambar saat Auto Enter Bunker mati (hemat). */
    private synchronized void setPaused(boolean p) {
        if (p == paused || vd == null || reader == null) return;
        paused = p;
        try { vd.setSurface(p ? null : reader.getSurface()); } catch (Exception ignored) { }
        if (!p) {
            try {
                Image old = reader.acquireLatestImage();
                if (old != null) old.close();
            } catch (Exception ignored) { }
        }
    }

    private Image acquire() {
        ImageReader r;
        synchronized (this) { r = reader; }
        if (r == null) return null;
        try {
            return r.acquireLatestImage();
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ warna di kotak

    /** Kotak dalam koordinat gambar rekaman, atau null kalau belum diatur / ukuran layar berbeda. */
    private Rect boxInCapture(SharedPreferences sp) {
        int w = sp.getInt(Prefs.BOX_W, 0), h = sp.getInt(Prefs.BOX_H, 0);
        if (w < 10 || h < 10) return null;
        if (sp.getInt(Prefs.BOX_SW, -1) != realW || sp.getInt(Prefs.BOX_SH, -1) != realH) return null;
        float sx = (float) capW / realW, sy = (float) capH / realH;
        int x = sp.getInt(Prefs.BOX_X, 0), y = sp.getInt(Prefs.BOX_Y, 0);
        Rect r = new Rect(Math.round(x * sx), Math.round(y * sy), Math.round((x + w) * sx), Math.round((y + h) * sy));
        if (!r.intersect(0, 0, capW, capH) || r.width() < 4 || r.height() < 4) return null;
        return r;
    }

    private int[] pxBuf = new int[0];
    private byte[] rowBuf = new byte[0];
    // hasil scan terakhir
    private int greenPct, redPct;
    private float greenCx, greenCy;   // tengah warna hijau (koordinat rekaman)

    /** Baca hanya kotak dari gambar rekaman: persen hijau, persen merah, dan tengah warna hijau. */
    private void scanBox(Image img, Rect c, boolean flip) {
        int w = img.getWidth(), h = img.getHeight();
        Image.Plane pl = img.getPlanes()[0];
        ByteBuffer buf = pl.getBuffer().duplicate();
        int rs = pl.getRowStride(), ps = pl.getPixelStride();
        int cw = c.width(), ch = c.height();
        if (pxBuf.length < cw * ch) pxBuf = new int[cw * ch];
        if (rowBuf.length < cw * ps) rowBuf = new byte[cw * ps];
        int rx0 = flip ? w - c.right : c.left;
        long sumX = 0, sumY = 0;
        int green = 0, red = 0;
        for (int y = 0; y < ch; y++) {
            int ry = flip ? h - 1 - (c.top + y) : c.top + y;
            buf.position(ry * rs + rx0 * ps);
            buf.get(rowBuf, 0, cw * ps);
            for (int k = 0; k < cw; k++) {
                int o = k * ps;
                int r = rowBuf[o] & 0xFF, g = rowBuf[o + 1] & 0xFF, b = rowBuf[o + 2] & 0xFF;
                int x = flip ? cw - 1 - k : k;
                pxBuf[y * cw + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
                if (g >= 140 && g - r >= 60 && g - b >= 60) {
                    // hijau terang tombol Enter Bunker (zombie hijau kusam tidak masuk)
                    green++;
                    sumX += x;
                    sumY += y;
                } else if (r >= 170 && g <= 80 && b <= 80) {
                    red++; // merah tombol Exit Bunker
                }
            }
        }
        int total = Math.max(1, cw * ch);
        greenPct = green * 100 / total;
        redPct = red * 100 / total;
        if (green > 0) {
            greenCx = c.left + (float) sumX / green;
            greenCy = c.top + (float) sumY / green;
        }
    }

    // ------------------------------------------------------------------ mesin utama

    private void engineLoop() {
        boolean visible = false;      // tombol hijau terlihat (hasil gambar terakhir)
        boolean appearanceTapped = false;
        int freshGreenSinceTap = 0;
        long lastTapAt = 0, lastPreview = 0;
        while (alive) {
            long start = State.now();
            SharedPreferences sp = Prefs.get(this);
            int checkMs = Math.max(20, sp.getInt(Prefs.CHECK_MS, Prefs.D_CHECK_MS));
            try {
                if (!State.enterOn) {
                    setPaused(true);
                    State.inside = false;
                    visible = false;
                    appearanceTapped = false;
                    Thread.sleep(200);
                    continue;
                }
                setPaused(false);
                checkSize();
                Rect box = boxInCapture(sp);
                if (box == null) {
                    State.enterStatus = "kotak belum diatur (Atur posisi)";
                    Thread.sleep(300);
                    continue;
                }
                int minPct = Math.max(1, sp.getInt(Prefs.GREEN_PCT, Prefs.D_GREEN_PCT));

                Image img = acquire();
                if (img != null) {
                    try {
                        scanBox(img, box, sp.getBoolean(Prefs.FLIP, false));
                    } finally {
                        img.close();
                    }
                    State.greenPct = greenPct;
                    State.redPct = redPct;
                    visible = greenPct >= minPct;
                    State.inside = !visible && redPct >= minPct;
                    if (visible && appearanceTapped) freshGreenSinceTap++;
                    long now = State.now();
                    if (now - lastPreview > 1000) {
                        lastPreview = now;
                        int cw = box.width(), ch = box.height();
                        State.boxPreview = Bitmap.createBitmap(pxBuf, 0, cw, cw, ch, Bitmap.Config.ARGB_8888);
                    }
                }

                if (!visible) {
                    if (appearanceTapped) State.log(State.inside ? "Masuk bunker (tombol merah terlihat)" : "Tombol hilang");
                    appearanceTapped = false;
                    freshGreenSinceTap = 0;
                    State.enterStatus = State.inside ? "di dalam bunker" : "menunggu tombol";
                } else {
                    long now = State.now();
                    int retryMs = Math.max(50, sp.getInt(Prefs.RETRY_MS, Prefs.D_RETRY_MS));
                    // ketukan pertama langsung; ketukan ulang hanya kalau sudah lewat "Ulang tiap" DAN
                    // gambar-gambar BARU setelah ketukan masih hijau (gambar lama tidak dipercaya, supaya
                    // tidak sampai mengetuk tombol merah Exit Bunker)
                    boolean tapNow = !appearanceTapped
                            || (now - lastTapAt >= retryMs && freshGreenSinceTap >= FRESH_FRAMES);
                    if (tapNow) {
                        int x = Math.round(greenCx * realW / capW), y = Math.round(greenCy * realH / capH);
                        int tapMs = Math.max(1, sp.getInt(Prefs.TAP_MS, Prefs.D_TAP_MS));
                        TapService ts = TapService.instance;
                        boolean ok = ts != null && ts.tap(x, y, tapMs);
                        if (ok) State.enterTaps++;
                        if (!appearanceTapped) State.log("Enter Bunker terlihat, ketuk" + (ok ? "" : " (gagal)"));
                        appearanceTapped = true;
                        lastTapAt = State.now();
                        freshGreenSinceTap = 0;
                        State.enterStatus = "tombol terlihat, mengetuk";
                    } else {
                        State.enterStatus = "masih terlihat, ketuk lagi";
                    }
                }
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                CrashLog.note(this, "lihat tombol", e);
                if (e instanceof OutOfMemoryError) pxBuf = new int[0];
                try { Thread.sleep(500); } catch (InterruptedException ie) { break; }
            }
            try {
                long wait = checkMs - (State.now() - start);
                if (wait > 0) Thread.sleep(wait);
            } catch (InterruptedException e) {
                break;
            }
        }
    }
}
