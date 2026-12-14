package com.bunkerhelper;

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

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Layanan latar depan: merekam layar, cek warna tombol hijau / merah (cepat), baca teks (OCR ML Kit),
 * lalu menjalankan aturan 1 (tulisan muncul) dan aturan 2 (tulisan hilang).
 *
 * Hemat baterai:
 * - hanya area pilihan yang dibaca (area 1, dan area 2 kalau dipisah),
 * - kalau tidak ada tombol hijau di area, OCR tidak dijalankan,
 * - kalau area tidak berubah, hasil OCR lama dipakai lagi (OCR ulang paling lama tiap 1 detik),
 * - saat game tidak aktif, layar tidak dibaca.
 */
public class CaptureService extends Service {

    public static final String EXTRA_CODE = "code";
    public static final String EXTRA_DATA = "data";
    public static final String ACTION_STOP = "com.bunkerhelper.STOP";
    private static final String CHANNEL = "capture";
    private static final int MAX_SIDE = 1600;          // resolusi rekaman (sisi terpanjang)
    private static final float GREEN_MIN = 0.08f;       // minimal 8% piksel hijau = tombol prompt ada
    private static final long ORIENT_RECHECK_MS = 20000;
    private static final long ORIENT_NOTEXT_MAX_MS = 10000;
    private static final long STALE_MS = 2000;          // hasil lebih tua dari ini dianggap basi
    private static final long FORCE_OCR_MS = 1000;      // OCR ulang minimal tiap 1 detik walau area sama
    private static final int THUMB_TOL = 12;            // beda kecerahan per kotak kecil = "berubah"
    private static final long DEATH_CHECK_MS = 1200;    // cek tulisan "mati" paling sering tiap 1,2 dtk
    private static final long IDLE_SCAN_MS = 250;       // tidak ada yang berubah: periksa lebih jarang
    private static final long RED_OCR_MS = 333;         // tombol merah (di dalam bunker): baca tulisan maks 3x / dtk

    public static volatile CaptureService instance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private VirtualDisplay vd;
    private ImageReader reader;
    private TextRecognizer recognizer;
    private Thread engine;
    private volatile boolean alive = false;

    private int realW, realH, capW, capH, dpi, lastRotation = -1;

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
            State.stopAll();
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
            State.log("Gagal memulai rekam layar");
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
            State.log("Gagal merekam layar: " + e.getMessage());
            stopSelf();
            return START_NOT_STICKY;
        }
        instance = this;
        alive = true;
        State.capturing = true;
        State.log("Rekam layar aktif");
        engine = new Thread(this::engineLoop, "ocr-engine");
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
        boolean r1 = State.isOn(State.F_R1), r2 = State.isOn(State.F_R2);
        boolean tapStill = State.isOn(State.F_AUTO) || State.isOn(State.F_HOLD);
        alive = false;
        State.capturing = false;
        State.setOn(State.F_R1, false);
        State.setOn(State.F_R2, false);
        if (wasCapturing) {
            State.log("Rekam layar berhenti");
            if (r1 || r2 || tapStill) {
                String msg = "Rekam layar berhenti."
                        + (r1 || r2 ? " Aturan 1 / 2 dimatikan." : "")
                        + (tapStill && Prefs.get(this).getBoolean(Prefs.DEATH_ON, true)
                            ? " Auto tap / tahan tetap jalan, tapi TIDAK dijeda saat karakter mati." : "");
                Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_LONG).show();
            }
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
    private boolean vdPaused = false;

    /** Hentikan / lanjutkan aliran gambar layar. Saat dijeda, sistem tidak menggambar apa pun untuk aplikasi ini. */
    private synchronized void setCapturePaused(boolean p) {
        if (p == vdPaused || vd == null || reader == null) return;
        vdPaused = p;
        try {
            vd.setSurface(p ? null : reader.getSurface());
        } catch (Exception ignored) { }
        if (!p) {
            // buang gambar lama dari sebelum dijeda
            try {
                Image old = reader.acquireLatestImage();
                if (old != null) old.close();
            } catch (Exception ignored) { }
        }
    }

    private synchronized void checkRotation() {
        int rot = display().getRotation();
        if (rot != lastRotation) {
            lastRotation = rot;
            orientNextAt = 0;
            orientNoText = 0;
            resetJobs();
        }
        Point p = realSize();
        if (p.x == realW && p.y == realH) return;
        computeSizes();
        ImageReader old = reader;
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        vd.resize(capW, capH, dpi);
        vd.setSurface(vdPaused ? null : reader.getSurface());
        try { old.close(); } catch (Exception ignored) { }
        orientNextAt = 0;
        orientNoText = 0;
        resetJobs();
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

    /** Satu gambar layar (langsung dari buffer rekaman, tanpa disalin seluruhnya). */
    private static final class Frame {
        final int w, h, rowStride, pixStride;
        final ByteBuffer buf;

        Frame(Image img) {
            w = img.getWidth();
            h = img.getHeight();
            Image.Plane pl = img.getPlanes()[0];
            buf = pl.getBuffer();
            rowStride = pl.getRowStride();
            pixStride = pl.getPixelStride();
        }
    }

    /** Seluruh layar sebagai Bitmap (arah asli rekaman). Hanya untuk cek arah gambar dan cek "mati". */
    private static Bitmap fullBitmap(Frame fr) {
        int padW = fr.rowStride / fr.pixStride;
        Bitmap bmp = Bitmap.createBitmap(padW, fr.h, Bitmap.Config.ARGB_8888);
        ByteBuffer d = fr.buf.duplicate();
        d.rewind();
        bmp.copyPixelsFromBuffer(d);
        if (padW != fr.w) {
            Bitmap c = Bitmap.createBitmap(bmp, 0, 0, fr.w, fr.h);
            bmp.recycle();
            return c;
        }
        return bmp;
    }

    private int[] pxBuf = new int[0];
    private byte[] rowBuf = new byte[0];

    /**
     * Salin hanya area c (koordinat gambar tegak) ke pxBuf sebagai ARGB, sudah diputar 180 bila perlu.
     * Jauh lebih ringan daripada menyalin seluruh layar setiap kali.
     */
    private void readCrop(Frame fr, Rect c, boolean flip) {
        int cw = c.width(), ch = c.height(), ps = fr.pixStride;
        if (pxBuf.length < cw * ch) pxBuf = new int[cw * ch];
        if (rowBuf.length < cw * ps) rowBuf = new byte[cw * ps];
        ByteBuffer d = fr.buf.duplicate();
        int rx0 = flip ? fr.w - c.right : c.left;
        for (int y = 0; y < ch; y++) {
            int ly = c.top + y;
            int ry = flip ? fr.h - 1 - ly : ly;
            d.position(ry * fr.rowStride + rx0 * ps);
            d.get(rowBuf, 0, cw * ps);
            int out = y * cw;
            for (int k = 0; k < cw; k++) {
                int o = k * ps;
                int argb = 0xFF000000 | ((rowBuf[o] & 0xFF) << 16) | ((rowBuf[o + 1] & 0xFF) << 8) | (rowBuf[o + 2] & 0xFF);
                pxBuf[out + (flip ? cw - 1 - k : k)] = argb;
            }
        }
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

    // ------------------------------------------------------------------ area, warna hijau, gambar mini

    /** Area baca dalam koordinat gambar rekaman (null = seluruh layar). */
    private Rect regionInCapture(SharedPreferences sp, int area, int bw, int bh) {
        if (!sp.getBoolean(Prefs.REG_ON, true)) return null;
        int rw = sp.getInt(Prefs.rk(area, "w"), 0), rh = sp.getInt(Prefs.rk(area, "h"), 0);
        if (rw < 20 || rh < 20) return null;
        // area disimpan saat layar berukuran tertentu (lanskap/potret); abaikan jika berbeda
        if (sp.getInt(Prefs.rk(area, "sw"), -1) != realW || sp.getInt(Prefs.rk(area, "sh"), -1) != realH) return null;
        float sx = (float) capW / realW, sy = (float) capH / realH;
        int x = sp.getInt(Prefs.rk(area, "x"), 0), y = sp.getInt(Prefs.rk(area, "y"), 0);
        Rect r = new Rect(Math.round(x * sx), Math.round(y * sy), Math.round((x + rw) * sx), Math.round((y + rh) * sy));
        if (!r.intersect(0, 0, bw, bh)) return null;
        if (r.width() < 8 || r.height() < 8) return null;
        return r;
    }

    private float lastGreenFrac, lastRedFrac;

    /**
     * Dari pxBuf (hasil readCrop): persen warna tombol (hijau + merah) + gambar mini (rata-rata kecerahan per kotak).
     * Warna hanya menentukan PERLU DIBACA atau tidak; ada atau tidaknya bunker ditentukan dari tulisannya.
     */
    private float scanPixels(int w, int h, byte[] thumbOut, int gw, int gh) {
        long[] sum = new long[gw * gh];
        int[] cnt = new int[gw * gh];
        int total = 0, green = 0, red = 0;
        for (int y = 0; y < h; y += 2) {
            int row = y * w, cy = y * gh / h;
            for (int x = 0; x < w; x += 2) {
                int p = pxBuf[row + x];
                int r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, b = p & 0xFF;
                total++;
                // tombol prompt: hijau (Enter Bunker) atau merah (Exit Bunker)
                if (g >= 140 && g - r >= 60 && g - b >= 60) green++;
                else if (r >= 170 && g <= 80 && b <= 80) red++;
                int k = cy * gw + x * gw / w;
                sum[k] += (r * 77 + g * 150 + b * 29) >> 8;
                cnt[k]++;
            }
        }
        for (int k = 0; k < gw * gh; k++) thumbOut[k] = (byte) (cnt[k] > 0 ? sum[k] / cnt[k] : 0);
        lastGreenFrac = total == 0 ? 0f : (float) green / total;
        lastRedFrac = total == 0 ? 0f : (float) red / total;
        return lastGreenFrac + lastRedFrac;
    }

    private static boolean sameThumb(byte[] a, byte[] b) {
        if (a == null || b == null || a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) if (Math.abs((a[i] & 0xFF) - (b[i] & 0xFF)) > THUMB_TOL) return false;
        return true;
    }

    // ------------------------------------------------------------------ hasil baca per area

    /** Satu area yang dibaca. */
    private static final class Job {
        byte[] thumb;
        long lastOcr = -1000000;
        boolean has;
        String text = "";
        Point hit;          // posisi tulisan aturan 1 (koordinat layar), null = tidak ada
        Point hitLeft;      // tepi kiri tulisan (tengah tinggi), koordinat layar
        Point center;       // tengah area (koordinat layar)
        boolean green;
        boolean useGate;
    }

    /** Riwayat "terlihat / tidak terlihat" untuk satu aturan. */
    private static final class Watch {
        int hit, miss;
        long lastOk = -1000000, lastSeen = -1000000;
        String matched = "";
        Point hitPt, hitLeft;

        boolean fresh(long now) { return now - lastOk <= STALE_MS; }

        void apply(boolean seen, String what, Point pt, Point left, long now) {
            if (now - lastOk > STALE_MS) { hit = 0; miss = 0; } // riwayat lama dibuang
            if (seen) {
                if (hit < 1000) hit++;
                miss = 0;
                lastSeen = now;
                matched = what;
                hitPt = pt;
                hitLeft = left;
            } else {
                if (miss < 1000) miss++;
                hit = 0;
                hitPt = null;
                hitLeft = null;
            }
            lastOk = now;
        }

        void reset() {
            hit = 0;
            miss = 0;
            lastOk = -1000000;
            hitPt = null;
        }
    }

    private final Job[] jobs = { new Job(), new Job() };
    private final Watch wA = new Watch(), wB = new Watch();

    private synchronized void resetJobs() {
        for (Job j : jobs) { j.has = false; j.thumb = null; j.hit = null; }
        wA.reset();
        wB.reset();
    }

    private static String fmt(long ms) {
        return String.format(Locale.US, "%.1f", ms / 1000.0);
    }

    /** Teks asli yang cocok (untuk catatan), atau null. */
    private static String matchedPart(String all, String raw) {
        String n = Matcher.norm(all);
        for (String part : (raw == null ? "" : raw).split("\\|")) {
            String p = Matcher.norm(part);
            if (!p.isEmpty() && Matcher.match(n, new String[] { p })) return part.trim();
        }
        return null;
    }

    /** Sampai kapan hasil baca diabaikan (setelah aturan mengetuk). */
    private volatile long blindUntil = 0;

    private void evaluate(int j, boolean share, String r1Raw, String r2Raw, long now) {
        Job job = jobs[j];
        if (now < blindUntil) {
            // baru saja mengetuk: bekas ketukan bisa menutupi tulisan, jadi hasil ini tidak dipercaya
            if (j == 0) wA.lastOk = now;
            if ((share ? 0 : 1) == j) wB.lastOk = now;
            return;
        }
        if (j == 0) {
            String m = matchedPart(job.text, r1Raw);
            boolean seen = job.hit != null || m != null;
            wA.apply(seen, m != null ? m : "", job.hit != null ? job.hit : job.center, job.hitLeft, now);
        }
        if ((share ? 0 : 1) == j) {
            // hanya tulisan yang dipercaya (zombie hijau / api merah di area tidak dihitung sebagai bunker)
            boolean seen = matchedPart(job.text, r2Raw) != null;
            wB.apply(seen, "", null, null, now);
        }
    }

    // ------------------------------------------------------------------ mesin utama

    private void engineLoop() {
        // aturan 1
        boolean waitGone = false, announced = false;
        long r1LastTap = -1000000;
        // aturan 2
        boolean prevR2 = false, armed = false, limitLogged = false;
        int r2Taps = 0;
        long r2StartAt = 0, r2LastTap = -1000000;
        // lain-lain
        long lastDebug = 0, lastDeathCheck = -1000000;
        boolean wasPaused = false;
        boolean didWork = true;

        while (alive) {
            long loopStart = State.now();
            SharedPreferences sp = Prefs.get(this);
            int scanMs = Math.max(30, sp.getInt(Prefs.SCAN_MS, Prefs.D_SCAN_MS));
            try {
                checkRotation();
                boolean r1 = State.isOn(State.F_R1), r2 = State.isOn(State.F_R2);
                boolean share = sp.getBoolean(Prefs.REG_SHARE, true) || !sp.getBoolean(Prefs.REG_ON, true);
                boolean gateOn = sp.getBoolean(Prefs.GATE_ON, true);
                boolean deathOn = sp.getBoolean(Prefs.DEATH_ON, true);
                boolean deathNeed = deathOn && (State.isOn(State.F_AUTO) || State.isOn(State.F_HOLD));
                String r1Raw = sp.getString(Prefs.R1_TEXT, Prefs.D_R1_TEXT);
                String r2Raw = sp.getString(Prefs.R2_TEXT, Prefs.D_R2_TEXT);
                String[] t1 = Matcher.parse(r1Raw);
                boolean needA = r1 || (share && r2), needB = !share && r2;

                if (r2 && !prevR2) {
                    // aturan 2 baru dinyalakan
                    armed = !sp.getBoolean(Prefs.R2_SAFETY, false);
                    r2Taps = 0;
                    limitLogged = false;
                    r2StartAt = loopStart;
                    r2LastTap = -1000000;
                }
                prevR2 = r2;
                if (!r1) { waitGone = false; announced = false; }

                // ---- game tidak aktif: jangan baca layar, jangan hitung tulisan sebagai hilang
                if (!State.gameOk) {
                    if (r1) State.setStatus(State.F_R1, "jeda (game tidak aktif)");
                    if (r2) State.setStatus(State.F_R2, "jeda (game tidak aktif)");
                    wasPaused = true;
                    r2StartAt = State.now();
                    setCapturePaused(true);
                    sleepRest(loopStart, Math.max(scanMs, 200));
                    continue;
                }
                if (wasPaused) {
                    wasPaused = false;
                    r2StartAt = State.now();
                }
                if (!needA && !needB && !deathNeed) {
                    State.info = "Tidak ada yang perlu dibaca (rekam layar dijeda)";
                    setCapturePaused(true);
                    sleepRest(loopStart, 250);
                    continue;
                }
                setCapturePaused(false);

                // ---- 1) ambil gambar layar (null = layar tidak berubah sejak gambar terakhir)
                //      Hanya area yang dibaca yang disalin dari layar, bukan seluruh layar.
                long ocrMs = -1;
                Image img = acquire();
                long now0 = State.now();
                if (img == null) {
                    // layar diam: pakai hasil terakhir
                    synchronized (this) {
                        if (needA && jobs[0].has) evaluate(0, share, r1Raw, r2Raw, now0);
                        if (needB && jobs[1].has) evaluate(1, share, r1Raw, r2Raw, now0);
                    }
                } else {
                    try {
                        Frame fr = new Frame(img);
                        int mode = sp.getInt(Prefs.ORIENT, 0);
                        if (mode == 1) flip = false;
                        else if (mode == 2) flip = true;
                        else if (now0 >= orientNextAt) {
                            Bitmap rawFull = fullBitmap(fr);
                            try { decideFlip(rawFull, mode, now0); } finally { rawFull.recycle(); }
                        }
                        StringBuilder shown = new StringBuilder();
                        String fullText = null;
                        for (int j = 0; j < 2; j++) {
                            if ((j == 0 && !needA) || (j == 1 && !needB)) continue;
                            Job job = jobs[j];
                            Rect region = regionInCapture(sp, j, fr.w, fr.h);
                            Rect crop = region != null ? region : new Rect(0, 0, fr.w, fr.h);
                            float sx = (float) realW / capW, sy = (float) realH / capH;
                            job.center = new Point(Math.round(crop.exactCenterX() * sx), Math.round(crop.exactCenterY() * sy));
                            job.useGate = gateOn && region != null;

                            // 2) piksel area: persen hijau + gambar mini
                            int cw = crop.width(), ch = crop.height();
                            readCrop(fr, crop, flip);
                            int gw = Math.max(1, Math.min(32, cw / 8));
                            int gh = Math.max(1, Math.min(32, ch / 8));
                            byte[] thumb = new byte[gw * gh];
                            float button = scanPixels(cw, ch, thumb, gw, gh);
                            job.green = job.useGate && button >= GREEN_MIN;
                            // hanya merah (Exit Bunker, Anda di dalam bunker): tidak ada yang perlu cepat
                            boolean redOnly = job.green && lastGreenFrac < GREEN_MIN && lastRedFrac >= GREEN_MIN;
                            if (j == 0) State.info = job.useGate
                                    ? "hijau " + Math.round(lastGreenFrac * 100) + "%, merah " + Math.round(lastRedFrac * 100) + "%"
                                    : "tanpa cek warna";

                            if (job.useGate && !job.green) {
                                // tidak ada tombol hijau -> tidak ada prompt, OCR tidak perlu
                                synchronized (this) {
                                    job.text = "";
                                    job.hit = null;
                                    job.hitLeft = null;
                                    job.has = true;
                                    job.thumb = null;
                                    evaluate(j, share, r1Raw, r2Raw, now0);
                                }
                                continue;
                            }
                            boolean stable = j == 0 ? (wA.hit >= 2 || wA.miss >= 2) : (wB.hit >= 2 || wB.miss >= 2);
                            if (job.has && stable && now0 - job.lastOcr < FORCE_OCR_MS && sameThumb(job.thumb, thumb)) {
                                // area tidak berubah: pakai hasil OCR lama
                                synchronized (this) { evaluate(j, share, r1Raw, r2Raw, now0); }
                                shown.append(job.text);
                                continue;
                            }
                            if (redOnly && job.has && job.text.length() > 0 && now0 - job.lastOcr < RED_OCR_MS) {
                                // di dalam bunker: baca tulisan paling sering 3x / dtk, pakai hasil terakhir dulu
                                synchronized (this) { evaluate(j, share, r1Raw, r2Raw, now0); }
                                shown.append(job.text);
                                continue;
                            }

                            // 3) OCR hanya di area (diperbesar kalau kecil supaya lebih terbaca)
                            Bitmap cropBmp = Bitmap.createBitmap(pxBuf, 0, cw, cw, ch, Bitmap.Config.ARGB_8888);
                            float f = Math.max(1f, Math.min(3f, 900f / Math.max(cw, ch)));
                            Bitmap ocrBmp = cropBmp;
                            if (f > 1.05f) {
                                ocrBmp = Bitmap.createScaledBitmap(cropBmp, Math.round(cw * f), Math.round(ch * f), true);
                                if (ocrBmp != cropBmp) cropBmp.recycle();
                            } else {
                                f = 1f;
                            }
                            long t0 = State.now();
                            Text res;
                            try {
                                res = ocr(ocrBmp, 0);
                            } finally {
                                if (now0 - lastDebug > 1000) {
                                    lastDebug = now0;
                                    State.debugBitmap = ocrBmp; // untuk "Yang dilihat aplikasi"
                                } else {
                                    ocrBmp.recycle();
                                }
                            }
                            ocrMs = State.now() - t0;

                            StringBuilder all = new StringBuilder();
                            Rect hit = null;
                            for (Text.TextBlock b : res.getTextBlocks()) {
                                for (Text.Line l : b.getLines()) {
                                    all.append(l.getText()).append('\n');
                                    if (j == 0 && hit == null && t1.length > 0 && l.getBoundingBox() != null
                                            && Matcher.match(Matcher.norm(l.getText()), t1)) {
                                        hit = l.getBoundingBox();
                                    }
                                }
                            }
                            if (j == 0 && hit == null && t1.length > 0) {
                                for (Text.TextBlock b : res.getTextBlocks()) {
                                    if (b.getBoundingBox() != null && Matcher.match(Matcher.norm(b.getText()), t1)) {
                                        hit = b.getBoundingBox();
                                        break;
                                    }
                                }
                            }
                            synchronized (this) {
                                job.hit = hit == null ? null : new Point(
                                        Math.round((crop.left + hit.exactCenterX() / f) * sx),
                                        Math.round((crop.top + hit.exactCenterY() / f) * sy));
                                job.hitLeft = hit == null ? null : new Point(
                                        Math.round((crop.left + hit.left / f) * sx),
                                        Math.round((crop.top + hit.exactCenterY() / f) * sy));
                                job.text = all.toString();
                                job.thumb = thumb;
                                job.lastOcr = now0;
                                job.has = true;
                                evaluate(j, share, r1Raw, r2Raw, now0);
                            }
                            if (region == null) fullText = job.text;
                            if (!share) shown.append("[Area ").append(j + 1).append("]\n");
                            shown.append(job.text);
                        }
                        if (shown.length() > 0) State.lastText = shown.toString();

                        // 4) cek tulisan "mati" di seluruh layar (untuk jeda auto tap & tahan), paling sering tiap 1,2 dtk
                        String[] td = Matcher.parse(sp.getString(Prefs.DEATH_TEXT, Prefs.D_DEATH_TEXT));
                        if (deathNeed && td.length > 0 && now0 - lastDeathCheck >= DEATH_CHECK_MS) {
                            lastDeathCheck = now0;
                            String full = fullText;
                            if (full == null) {
                                // dibaca dengan ukuran setengah: tulisan layar mati besar, jadi tetap terbaca
                                StringBuilder sb = new StringBuilder();
                                Bitmap rawFull = fullBitmap(fr);
                                Bitmap small = Bitmap.createScaledBitmap(rawFull,
                                        Math.max(2, fr.w / 2), Math.max(2, fr.h / 2), true);
                                if (small != rawFull) rawFull.recycle();
                                try {
                                    Text dres = ocr(small, flip ? 180 : 0);
                                    for (Text.TextBlock b : dres.getTextBlocks()) sb.append(b.getText()).append('\n');
                                } finally {
                                    small.recycle();
                                }
                                full = sb.toString();
                            }
                            if (Matcher.match(Matcher.norm(full), td)) State.deathSeenAt = State.now();
                        }
                    } finally {
                        img.close();
                    }
                    State.info = State.info + " | gambar " + (flip ? "terbalik 180" : "normal")
                            + (ocrMs >= 0 ? " | OCR " + ocrMs + " ms" : "");
                }
                didWork = ocrMs >= 0;

                long now = State.now();
                TapService ts = TapService.instance;

                // ---- aturan 1: tulisan MUNCUL -> ketuk
                if (r1) {
                    String st;
                    boolean once = sp.getBoolean(Prefs.R1_ONCE, false);
                    int needHits = sp.getBoolean(Prefs.R1_CONFIRM, true) ? 2 : 1;
                    int cd = Math.max(200, sp.getInt(Prefs.R1_COOLDOWN, Prefs.D_R1_COOLDOWN));
                    int target;
                    Point pt, left;
                    String matched;
                    int hitN, missN;
                    boolean fresh;
                    synchronized (this) {
                        fresh = wA.fresh(now);
                        hitN = wA.hit;
                        missN = wA.miss;
                        pt = wA.hitPt;
                        left = wA.hitLeft;
                        matched = wA.matched;
                    }
                    target = sp.getInt(Prefs.R1_TARGET, Prefs.T_BESIDE);
                    int blind = Math.max(0, sp.getInt(Prefs.BLIND_MS, Prefs.D_BLIND_MS));
                    if (now < blindUntil) {
                        st = "baru diketuk, tunggu " + fmt(blindUntil - now) + " dtk";
                    } else if (!fresh) {
                        st = "menunggu hasil baca layar";
                    } else {
                        if (missN >= 2) { waitGone = false; announced = false; }
                        if (waitGone) {
                            st = "sudah diketuk, tunggu tulisan hilang";
                        } else if (hitN < needHits) {
                            st = hitN > 0 ? "terlihat, memastikan..." : "menunggu tulisan";
                        } else if (now - r1LastTap < cd) {
                            st = "terlihat, ketuk lagi " + fmt(cd - (now - r1LastTap)) + " dtk";
                        } else {
                            List<int[]> pts = new ArrayList<>();
                            if (target == Prefs.T_POINTS) {
                                pts.addAll(Prefs.points(sp, Prefs.R1P));
                            } else if (target == Prefs.T_BESIDE && left != null) {
                                // di samping kiri tulisan (tombol/ikon prompt), supaya tulisannya tidak tertutup
                                float dens = getResources().getDisplayMetrics().density;
                                int x = Math.max(1, left.x - Math.round(sp.getInt(Prefs.R1_OFF_X, Prefs.D_R1_OFF_X) * dens));
                                int y = Math.max(1, left.y + Math.round(sp.getInt(Prefs.R1_OFF_Y, 0) * dens));
                                pts.add(new int[] { x, y });
                            } else if (pt != null) {
                                pts.add(new int[] { pt.x, pt.y });
                            }
                            int press = Math.max(1, sp.getInt(Prefs.R1_PRESS, 60));
                            boolean ok = false;
                            for (int i = 0; i < pts.size(); i++) {
                                if (ts != null && ts.tap(pts.get(i)[0], pts.get(i)[1], press)) ok = true;
                                if (i < pts.size() - 1) Thread.sleep(150);
                            }
                            if (ok) State.inc(State.F_R1);
                            didWork = true;
                            if (!pts.isEmpty()) blindUntil = State.now() + blind;
                            if (!announced) {
                                announced = true;
                                State.log("Aturan 1: \"" + (matched.isEmpty() ? "tulisan" : matched) + "\" terlihat, "
                                        + (target == Prefs.T_POINTS ? "ketuk titik T"
                                            : target == Prefs.T_BESIDE ? "ketuk di samping tulisan" : "ketuk tulisannya")
                                        + (ok ? "" : " (gagal mengetuk)"));
                            }
                            r1LastTap = State.now();
                            if (once) waitGone = true;
                            st = "TERLIHAT - diketuk";
                        }
                    }
                    State.setStatus(State.F_R1, st);
                }

                // ---- aturan 2: tulisan HILANG cukup lama -> ketuk Q
                if (r2) {
                    String st;
                    int need = sp.getInt(Prefs.R2_ABSENT, Prefs.D_R2_ABSENT);
                    int cd = sp.getInt(Prefs.R2_COOLDOWN, Prefs.D_R2_COOLDOWN);
                    int max = Math.max(0, sp.getInt(Prefs.R2_MAX, Prefs.D_R2_MAX)); // 0 = tanpa batas
                    boolean fresh, seen;
                    long lastSeen;
                    synchronized (this) {
                        fresh = wB.fresh(now);
                        seen = wB.hit > 0;
                        lastSeen = wB.lastSeen;
                    }
                    if (now < blindUntil) {
                        st = "baru diketuk, tunggu " + fmt(blindUntil - now) + " dtk";
                    } else if (!fresh) {
                        st = "menunggu hasil baca layar";
                    } else if (seen) {
                        if (r2Taps > 0) State.log("Aturan 2: tulisan terlihat lagi, siap lagi");
                        armed = true;
                        r2Taps = 0;
                        limitLogged = false;
                        st = "aman (bunker terlihat)";
                    } else if (!armed) {
                        st = "pengaman: tunggu bunker terlihat sekali";
                    } else if (max > 0 && r2Taps >= max) {
                        st = r2Taps + "x ketuk Q, berhenti sampai terlihat lagi";
                        if (!limitLogged) {
                            limitLogged = true;
                            State.log("Aturan 2: sudah " + r2Taps + "x ketuk, berhenti sampai tulisan terlihat lagi");
                        }
                    } else {
                        long absent = now - Math.max(Math.max(lastSeen, r2StartAt), blindUntil);
                        if (absent < need) {
                            st = "hilang " + fmt(absent) + " dtk...";
                        } else if (now - r2LastTap < cd) {
                            st = "ketuk Q lagi " + fmt(cd - (now - r2LastTap)) + " dtk";
                        } else {
                            List<int[]> qs = Prefs.points(sp, Prefs.R2P);
                            // singkat saja: menahan Q terlalu lama menghapus bunker
                            int press = Math.max(1, Math.min(Prefs.MAX_R2_PRESS, sp.getInt(Prefs.R2_PRESS, Prefs.D_R2_PRESS)));
                            boolean ok = false;
                            for (int i = 0; i < qs.size(); i++) {
                                if (ts != null && ts.tap(qs.get(i)[0], qs.get(i)[1], press)) ok = true;
                                if (i < qs.size() - 1) Thread.sleep(150);
                            }
                            if (ok) State.inc(State.F_R2);
                            didWork = true;
                            if (!qs.isEmpty()) blindUntil = State.now() + Math.max(0, sp.getInt(Prefs.BLIND_MS, Prefs.D_BLIND_MS));
                            r2Taps++;
                            r2LastTap = State.now();
                            State.log("Aturan 2: tulisan hilang " + fmt(absent) + " dtk, ketuk Q (" + r2Taps + (max > 0 ? "/" + max : "") + ")"
                                    + (ok ? "" : " - gagal mengetuk"));
                            st = "HILANG - ketuk Q";
                        }
                    }
                    State.setStatus(State.F_R2, st);
                }
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                // jangan sampai aplikasi berhenti: catat, lalu coba lagi
                if (e instanceof OutOfMemoryError) {
                    State.debugBitmap = null;
                    pxBuf = new int[0];
                    System.gc();
                }
                State.info = "Error: " + e;
                CrashLog.note(this, "baca layar", e);
                try { Thread.sleep(500); } catch (InterruptedException ie) { break; }
            }

            try {
                // tidak ada yang berubah: periksa sedikit lebih jarang (hemat baterai)
                sleepRest(loopStart, didWork ? scanMs : Math.max(scanMs, IDLE_SCAN_MS));
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    private static void sleepRest(long loopStart, long periodMs) throws InterruptedException {
        long wait = periodMs - (State.now() - loopStart);
        if (wait > 0) Thread.sleep(wait);
    }
}
