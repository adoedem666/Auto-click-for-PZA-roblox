package com.bunkerhelper;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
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
import android.os.SystemClock;
import android.view.Display;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Layanan latar depan: merekam layar, cek warna hijau (cepat), baca teks (OCR ML Kit),
 * lalu menjalankan aturan 1 dan aturan 2.
 */
public class CaptureService extends Service {

    public static final String EXTRA_CODE = "code";
    public static final String EXTRA_DATA = "data";
    public static final String ACTION_STOP = "com.bunkerhelper.STOP";
    private static final String CHANNEL = "capture";
    private static final int MAX_SIDE = 1600;        // resolusi rekaman (sisi terpanjang)
    private static final float GREEN_MIN = 0.08f;     // minimal 8% piksel hijau = tombol prompt ada
    private static final long ORIENT_RECHECK_MS = 20000;
    private static final long ORIENT_NOTEXT_MAX_MS = 10000;

    public static volatile CaptureService instance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private VirtualDisplay vd;
    private ImageReader reader;
    private TextRecognizer recognizer;
    private Thread engine;
    private volatile boolean alive = false;

    private int realW, realH, capW, capH, dpi, lastRotation = -1;

    // hasil terakhir (dipakai lagi jika layar tidak berubah)
    private boolean haveResult = false;
    private Point lastHit = null;     // posisi tulisan aturan 1 (koordinat layar)
    private String lastAll = "";
    private boolean lastGreen = false;
    private float lastGreenPct = 0f;

    // orientasi gambar rekaman
    private boolean flip = false;
    private long orientNextAt = 0;   // kapan arah gambar dicek lagi (0 = segera)
    private int orientNoText = 0;    // berapa kali berturut-turut tidak ada tulisan

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        CrashLog.install(this);
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            // tombol "Stop semua" di notifikasi
            State.running = false;
            State.autoRunning = false;
            TapService ts = TapService.instance;
            if (ts != null) ts.hidePanel();
            stopSelf();
            return START_NOT_STICKY;
        }
        startAsForeground();
        if (projection != null) return START_NOT_STICKY;
        if (intent == null) { stopSelf(); return START_NOT_STICKY; }

        int code = intent.getIntExtra(EXTRA_CODE, 0);
        Intent data = intent.getParcelableExtra(EXTRA_DATA);
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        try {
            projection = mpm.getMediaProjection(code, data);
        } catch (Exception e) {
            projection = null;
        }
        if (projection == null) {
            State.status = "Gagal memulai rekam layar.";
            stopSelf();
            return START_NOT_STICKY;
        }
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(() -> stopSelf()); }
        }, main);

        recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
        try {
            setupCapture();
        } catch (Exception e) {
            State.status = "Gagal merekam layar: " + e.getMessage();
            stopSelf();
            return START_NOT_STICKY;
        }
        instance = this;
        alive = true;
        State.capturing = true;
        engine = new Thread(this::engineLoop, "ocr-engine");
        engine.start();
        return START_NOT_STICKY;
    }

    private void startAsForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Rekam layar", NotificationManager.IMPORTANCE_LOW));
        android.app.PendingIntent piPanel = android.app.PendingIntent.getActivity(this, 1,
                new Intent(this, LaunchActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
        android.app.PendingIntent piStop = android.app.PendingIntent.getService(this, 2,
                new Intent(this, CaptureService.class).setAction(ACTION_STOP),
                android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
        android.graphics.drawable.Icon ic = android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_view);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setContentTitle("Bunker Helper aktif")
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
        // rekam layar berhenti sendiri (bukan lewat "Stop semua"): beri tahu, jangan diam-diam
        boolean wasCapturing = State.capturing;
        boolean bunkerWasOn = State.running;
        boolean autoStillOn = State.autoRunning;
        alive = false;
        State.capturing = false;
        State.running = false;
        if (wasCapturing && (bunkerWasOn || autoStillOn)) {
            String msg = "Rekam layar berhenti."
                    + (bunkerWasOn ? " AUTO BUNKER dimatikan." : "")
                    + (autoStillOn && Prefs.get(this).getBoolean(Prefs.DEATH_ON, true)
                        ? " Auto tap tetap jalan, tapi TIDAK dijeda saat karakter mati." : "");
            android.widget.Toast.makeText(getApplicationContext(), msg, android.widget.Toast.LENGTH_LONG).show();
        }
        instance = null;
        if (engine != null) engine.interrupt();
        try { if (vd != null) vd.release(); } catch (Exception ignored) { }
        try { if (reader != null) reader.close(); } catch (Exception ignored) { }
        try { if (projection != null) projection.stop(); } catch (Exception ignored) { }
        try { if (recognizer != null) recognizer.close(); } catch (Exception ignored) { }
        vd = null;
        reader = null;
        projection = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    // ------------------------------------------------------------------ rekam layar

    private Display display() {
        DisplayManager dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        return dm.getDisplay(Display.DEFAULT_DISPLAY);
    }

    private Point realSize() {
        Point p = new Point();
        display().getRealSize(p);
        return p;
    }

    private void computeSizes() {
        Point p = realSize();
        realW = p.x;
        realH = p.y;
        float s = Math.min(1f, (float) MAX_SIDE / Math.max(realW, realH));
        capW = Math.max(2, (Math.round(realW * s) / 2) * 2);
        capH = Math.max(2, (Math.round(realH * s) / 2) * 2);
        dpi = getResources().getDisplayMetrics().densityDpi;
    }

    private void setupCapture() {
        computeSizes();
        lastRotation = display().getRotation();
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        vd = projection.createVirtualDisplay("helper-capture", capW, capH, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, null);
    }

    /** Layar diputar: sesuaikan ukuran rekaman dan cek ulang orientasi gambar. */
    private synchronized void checkRotation() {
        int rot = display().getRotation();
        if (rot != lastRotation) {
            lastRotation = rot;
            orientNextAt = 0;
            orientNoText = 0;
            haveResult = false;
            lastHit = null;
        }
        Point p = realSize();
        if (p.x == realW && p.y == realH) return;
        computeSizes();
        ImageReader old = reader;
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        vd.resize(capW, capH, dpi);
        vd.setSurface(reader.getSurface());
        try { old.close(); } catch (Exception ignored) { }
        haveResult = false;
        lastHit = null;
        orientNextAt = 0;
        orientNoText = 0;
    }

    private Bitmap grab() {
        ImageReader r;
        synchronized (this) { r = reader; }
        if (r == null) return null;
        Image img;
        try {
            img = r.acquireLatestImage();
        } catch (Exception e) {
            return null;
        }
        if (img == null) return null;
        try {
            int w = img.getWidth();
            int h = img.getHeight();
            Image.Plane pl = img.getPlanes()[0];
            ByteBuffer buf = pl.getBuffer();
            int padW = pl.getRowStride() / pl.getPixelStride();
            Bitmap bmp = Bitmap.createBitmap(padW, h, Bitmap.Config.ARGB_8888);
            bmp.copyPixelsFromBuffer(buf);
            if (padW != w) {
                Bitmap c = Bitmap.createBitmap(bmp, 0, 0, w, h);
                bmp.recycle();
                return c;
            }
            return bmp;
        } finally {
            img.close();
        }
    }

    private static Bitmap rotate180(Bitmap src) {
        Matrix m = new Matrix();
        m.postRotate(180);
        return Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, false);
    }

    // ------------------------------------------------------------------ orientasi otomatis

    private Text ocr(Bitmap bmp, int rotation) throws Exception {
        return Tasks.await(recognizer.process(InputImage.fromBitmap(bmp, rotation)), 15, TimeUnit.SECONDS);
    }

    /** Skor "tulisan yang masuk akal": jumlah huruf di baris yang punya >= 3 huruf. */
    private static int letterScore(Text t) {
        int score = 0;
        for (Text.TextBlock b : t.getTextBlocks()) {
            for (Text.Line l : b.getLines()) {
                int letters = 0;
                for (char c : l.getText().toCharArray()) if (Character.isLetter(c)) letters++;
                if (letters >= 3) score += letters;
            }
        }
        return score;
    }

    /** Tentukan apakah gambar rekaman terbalik 180 derajat (beberapa HP begitu). */
    private boolean decideFlip(Bitmap raw, int mode, long now) throws Exception {
        if (mode == 1) return false;
        if (mode == 2) return true;
        if (now < orientNextAt) return flip;
        // dibaca dengan ukuran setengah: cukup untuk menentukan arah, jauh lebih ringan
        Bitmap small = Bitmap.createScaledBitmap(raw,
                Math.max(2, raw.getWidth() / 2), Math.max(2, raw.getHeight() / 2), true);
        int a, b;
        try {
            a = letterScore(ocr(small, 0));
            b = letterScore(ocr(small, 180));
        } finally {
            if (small != raw) small.recycle();
        }
        if (a == 0 && b == 0) {
            // belum ada tulisan di layar: coba lagi nanti, makin lama makin jarang (2, 4, 8, 10 dtk)
            orientNextAt = now + Math.min(ORIENT_NOTEXT_MAX_MS, 2000L << Math.min(3, orientNoText));
            orientNoText++;
            return flip;
        }
        flip = b > a;
        orientNoText = 0;
        orientNextAt = now + ORIENT_RECHECK_MS;
        return flip;
    }

    // ------------------------------------------------------------------ warna hijau

    private static float greenFraction(Bitmap bmp, Rect c) {
        int w = c.width(), h = c.height();
        if (w <= 0 || h <= 0) return 0f;
        int step = Math.max(2, Math.min(w, h) / 30);
        int total = 0, green = 0;
        for (int y = c.top; y < c.bottom; y += step) {
            for (int x = c.left; x < c.right; x += step) {
                int p = bmp.getPixel(x, y);
                int r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, b = p & 0xFF;
                total++;
                if (g >= 140 && g - r >= 60 && g - b >= 60) green++;
            }
        }
        return total == 0 ? 0f : (float) green / total;
    }

    // ------------------------------------------------------------------ OCR + aturan

    private static String fmt(long ms) {
        return String.format(Locale.US, "%.1f", ms / 1000.0);
    }

    /** Area baca dalam koordinat gambar rekaman (null = seluruh layar). */
    private Rect regionInCapture(SharedPreferences sp, int bw, int bh) {
        if (!sp.getBoolean(Prefs.REG_ON, true)) return null;
        int rw = sp.getInt(Prefs.REG_W, 0), rh = sp.getInt(Prefs.REG_H, 0);
        if (rw < 20 || rh < 20) return null;
        // area disimpan saat layar berukuran tertentu (lanskap/potret); abaikan jika berbeda
        if (sp.getInt(Prefs.REG_SW, -1) != realW || sp.getInt(Prefs.REG_SH, -1) != realH) return null;
        float sx = (float) capW / realW, sy = (float) capH / realH;
        Rect r = new Rect(
                Math.round(sp.getInt(Prefs.REG_X, 0) * sx),
                Math.round(sp.getInt(Prefs.REG_Y, 0) * sy),
                Math.round((sp.getInt(Prefs.REG_X, 0) + rw) * sx),
                Math.round((sp.getInt(Prefs.REG_Y, 0) + rh) * sy));
        if (!r.intersect(0, 0, bw, bh)) return null;
        if (r.width() < 8 || r.height() < 8) return null;
        return r;
    }

    private void engineLoop() {
        long r1LastTap = -1000000;
        long r2LastTap = -1000000;
        long lastSeenR2 = SystemClock.uptimeMillis();
        long lastOcr = -1000000;
        long lastDebug = 0;
        long lastDeathCheck = -1000000;
        boolean r2Armed = false;
        int r2Taps = 0;
        boolean prevRunning = false;

        while (alive) {
            long loopStart = SystemClock.uptimeMillis();
            SharedPreferences sp = Prefs.get(this);
            int scanMs = Math.max(30, sp.getInt(Prefs.SCAN_MS, Prefs.D_SCAN_MS));
            try {
                checkRotation();
                boolean r1On = sp.getBoolean(Prefs.R1_ON, true);
                boolean r2On = sp.getBoolean(Prefs.R2_ON, true);
                boolean gateOn = sp.getBoolean(Prefs.GATE_ON, true);
                int orientMode = sp.getInt(Prefs.ORIENT, 0);
                String[] t1 = Matcher.parse(sp.getString(Prefs.R1_TEXT, Prefs.D_R1_TEXT));
                String[] t2 = Matcher.parse(sp.getString(Prefs.R2_TEXT, Prefs.D_R2_TEXT));
                boolean useGate = false;
                long ocrMs = -1;

                // 1) ambil gambar layar (kalau ada gambar baru)
                Bitmap raw = grab();
                if (raw != null) {
                    long now0 = SystemClock.uptimeMillis();
                    Bitmap up = raw;
                    if (decideFlip(raw, orientMode, now0)) {
                        up = rotate180(raw);
                        raw.recycle();
                    }
                    try {
                        Rect region = regionInCapture(sp, up.getWidth(), up.getHeight());
                        Rect crop = region != null ? region : new Rect(0, 0, up.getWidth(), up.getHeight());
                        useGate = gateOn && region != null;

                        // 2) cek warna hijau (sangat cepat)
                        lastGreenPct = useGate ? greenFraction(up, crop) : 0f;
                        lastGreen = useGate && lastGreenPct >= GREEN_MIN;

                        boolean doOcr = useGate ? lastGreen : (now0 - lastOcr >= 300);
                        if (useGate && !lastGreen) {
                            // tidak ada tombol hijau -> tidak ada prompt, OCR tidak perlu
                            lastHit = null;
                            lastAll = "";
                            haveResult = true;
                        } else if (doOcr) {
                            // 3) OCR hanya di area (diperbesar kalau kecil supaya lebih terbaca)
                            Bitmap cropBmp = Bitmap.createBitmap(up, crop.left, crop.top, crop.width(), crop.height());
                            float f = Math.max(1f, Math.min(3f, 900f / Math.max(crop.width(), crop.height())));
                            Bitmap ocrBmp = cropBmp;
                            if (f > 1.05f) {
                                ocrBmp = Bitmap.createScaledBitmap(cropBmp,
                                        Math.round(crop.width() * f), Math.round(crop.height() * f), true);
                                if (cropBmp != up && cropBmp != ocrBmp) cropBmp.recycle();
                            } else {
                                f = 1f;
                            }
                            // Android bisa mengembalikan objek gambar yang SAMA (mis. gambar layar terbalik
                            // + area = layar penuh). Jangan sampai gambar layar ikut dibuang di sini,
                            // karena masih dipakai untuk cek tulisan mati di bawah.
                            boolean sameAsScreen = (ocrBmp == up);
                            long t0 = SystemClock.uptimeMillis();
                            Text res;
                            try {
                                res = ocr(ocrBmp, 0);
                            } finally {
                                if (now0 - lastDebug > 1000) {
                                    lastDebug = now0;
                                    // disimpan untuk ditampilkan di aplikasi (salinan jika sama dengan gambar layar)
                                    State.debugBitmap = sameAsScreen ? ocrBmp.copy(Bitmap.Config.ARGB_8888, false) : ocrBmp;
                                } else if (!sameAsScreen) {
                                    ocrBmp.recycle();
                                }
                            }
                            ocrMs = SystemClock.uptimeMillis() - t0;
                            lastOcr = now0;

                            float sx = (float) realW / capW, sy = (float) realH / capH;
                            StringBuilder all = new StringBuilder();
                            Rect hit = null;
                            for (Text.TextBlock b : res.getTextBlocks()) {
                                for (Text.Line l : b.getLines()) {
                                    all.append(l.getText()).append('\n');
                                    if (hit == null && t1.length > 0 && l.getBoundingBox() != null
                                            && Matcher.match(Matcher.norm(l.getText()), t1)) {
                                        hit = l.getBoundingBox();
                                    }
                                }
                            }
                            if (hit == null && t1.length > 0) {
                                for (Text.TextBlock b : res.getTextBlocks()) {
                                    if (b.getBoundingBox() != null && Matcher.match(Matcher.norm(b.getText()), t1)) {
                                        hit = b.getBoundingBox();
                                        break;
                                    }
                                }
                            }
                            lastHit = hit == null ? null : new Point(
                                    Math.round((crop.left + hit.exactCenterX() / f) * sx),
                                    Math.round((crop.top + hit.exactCenterY() / f) * sy));
                            lastAll = all.toString();
                            haveResult = true;
                            State.lastText = lastAll;
                        }

                        // 4) cek tulisan "mati" di seluruh layar (untuk jeda auto tap)
                        boolean deathOn = sp.getBoolean(Prefs.DEATH_ON, true);
                        String[] td = Matcher.parse(sp.getString(Prefs.DEATH_TEXT, Prefs.D_DEATH_TEXT));
                        if (deathOn && td.length > 0 && State.autoRunning && now0 - lastDeathCheck >= 700) {
                            lastDeathCheck = now0;
                            String full;
                            if (region == null) {
                                // tanpa kotak kuning, seluruh layar sudah dibaca di atas (paling lama 0,3 dtk lalu)
                                full = lastAll;
                            } else {
                                // dibaca dengan ukuran setengah: tulisan layar mati besar, jadi tetap terbaca
                                // dan jauh lebih ringan (hemat memori & baterai)
                                StringBuilder sb = new StringBuilder();
                                Bitmap small = Bitmap.createScaledBitmap(up,
                                        Math.max(2, up.getWidth() / 2), Math.max(2, up.getHeight() / 2), true);
                                try {
                                    Text dres = ocr(small, 0);
                                    for (Text.TextBlock b : dres.getTextBlocks()) sb.append(b.getText()).append('\n');
                                } finally {
                                    if (small != up) small.recycle();
                                }
                                full = sb.toString();
                            }
                            if (Matcher.match(Matcher.norm(full), td)) {
                                State.deathSeenAt = SystemClock.uptimeMillis();
                            }
                        }
                    } finally {
                        up.recycle();
                    }
                }

                long now = SystemClock.uptimeMillis();
                boolean running = State.running;
                TapService ts = TapService.instance;
                if (running && !prevRunning) {
                    // baru mulai: aturan 2 baru aktif setelah tulisan bunker terlihat sekali
                    r2Armed = false;
                    r2Taps = 0;
                    lastSeenR2 = now;
                }
                prevRunning = running;

                State.info = "Gambar: " + (flip ? "terbalik 180" : "normal")
                        + (orientMode == 0 ? " (otomatis)" : " (manual)")
                        + (useGate ? " | hijau " + Math.round(lastGreenPct * 100) + "%" : " | tanpa cek warna")
                        + (ocrMs >= 0 ? " | OCR " + ocrMs + " ms" : "");

                if (!haveResult) {
                    State.status = "Menunggu gambar layar...";
                    lastSeenR2 = now;
                } else {
                    // Aturan 1: tulisan muncul -> ketuk tulisan itu
                    String s1;
                    if (!r1On) {
                        s1 = "mati";
                    } else if (lastHit == null) {
                        s1 = "menunggu tulisan";
                    } else {
                        s1 = "TERLIHAT";
                        int cd = Math.max(200, sp.getInt(Prefs.R1_COOLDOWN, Prefs.D_R1_COOLDOWN));
                        if (running && ts != null && now - r1LastTap >= cd) {
                            if (ts.tapBlocking(lastHit.x, lastHit.y, 60)) State.r1Count++;
                            r1LastTap = SystemClock.uptimeMillis();
                            s1 = "TERLIHAT - diketuk";
                        }
                    }

                    // Aturan 2: tulisan bunker hilang cukup lama -> ketuk Q
                    boolean r2Seen = (useGate && lastGreen)
                            || (t2.length > 0 && Matcher.match(Matcher.norm(lastAll), t2));
                    if (r2Seen) {
                        lastSeenR2 = now;
                        r2Armed = true;
                        r2Taps = 0;
                    }
                    if (!running || !r2On) lastSeenR2 = now;
                    String s2;
                    if (!r2On) {
                        s2 = "mati";
                    } else if (r2Seen) {
                        s2 = "aman (bunker terlihat)";
                    } else {
                        int qx = sp.getInt(Prefs.R2_X, -1);
                        int qy = sp.getInt(Prefs.R2_Y, -1);
                        int need = sp.getInt(Prefs.R2_ABSENT, Prefs.D_R2_ABSENT);
                        int cd = sp.getInt(Prefs.R2_COOLDOWN, Prefs.D_R2_COOLDOWN);
                        long absent = now - lastSeenR2;
                        if (qx < 0 || qy < 0) {
                            s2 = "posisi Q belum diatur";
                        } else if (!running) {
                            s2 = "bunker tidak terlihat";
                        } else if (!r2Armed) {
                            s2 = "tunggu bunker terlihat";
                        } else if (r2Taps >= Prefs.R2_MAX_TAPS) {
                            s2 = r2Taps + "x ketuk Q, berhenti";
                        } else if (absent < need) {
                            s2 = "hilang " + fmt(absent) + " dtk";
                        } else if (now - r2LastTap < cd) {
                            s2 = "ketuk Q lagi " + fmt(cd - (now - r2LastTap)) + " dtk";
                        } else {
                            if (ts != null && ts.tapBlocking(qx, qy, 60)) State.r2Count++;
                            r2Taps++;
                            r2LastTap = SystemClock.uptimeMillis();
                            s2 = "HILANG - ketuk Q";
                        }
                    }
                    State.s1 = s1;
                    State.s2 = s2;
                    State.status = "Masuk bunker: " + s1 + "\nPasang bunker: " + s2;
                }
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                // jangan sampai aplikasi berhenti: catat, lalu coba lagi
                if (e instanceof OutOfMemoryError) {
                    State.debugBitmap = null;
                    System.gc();
                }
                State.status = "Error: " + e;
                CrashLog.note(this, "baca layar", e);
                try { Thread.sleep(500); } catch (InterruptedException ie) { break; }
            }

            long wait = scanMs - (SystemClock.uptimeMillis() - loopStart);
            if (wait > 0) {
                try { Thread.sleep(wait); } catch (InterruptedException e) { break; }
            }
        }
    }
}
