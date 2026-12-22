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
 * Tidak membaca tulisan: tombol dikenali dari warna HIJAU TERANG (zombie hijau kusam tidak terhitung),
 * lalu pola tulisan di dalamnya dibandingkan dengan contoh Enter Bunker / Revive yang disimpan pengguna.
 * Enter Bunker terlihat -> ketuk bagian kiri tombol. Masih terlihat -> ketuk lagi setiap "Ulang tiap".
 * Merah terlihat (Exit Bunker) -> di dalam bunker.
 */
public class CaptureService extends Service {

    public static final String EXTRA_CODE = "code";
    public static final String EXTRA_DATA = "data";
    public static final String ACTION_STOP = "com.pzaautomation.STOP";
    private static final String CHANNEL = "capture";
    private static final int MAX_SIDE = 640;       // rekaman kecil: warna tidak butuh detail, jauh lebih ringan
    /** Ketukan Enter yang TERPOTONG (biasanya jari Anda sedang bergerak) diulang setelah ini, bukan menunggu "Ulang tiap". */
    private static final int CUT_RETRY_MS = 100;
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
    /** Ukuran layar mungkin berubah (diputar): diperiksa hanya kalau ini nyala, atau paling lama tiap 2 detik. */
    private volatile boolean sizeDirty = false;
    private long sizeCheckedAt = 0;
    private final Prefs.RefCache refEnterCache = new Prefs.RefCache(), refReviveCache = new Prefs.RefCache();

    // gambar baru dari layar -> mesin langsung bangun (dulu: periksa tiap 80 ms walau belum ada gambar baru)
    private final Object frameLock = new Object();
    private boolean frameReady = false;
    private android.os.HandlerThread frameThread;
    private Handler frameHandler;
    private final ImageReader.OnImageAvailableListener frameListener = r -> {
        synchronized (frameLock) {
            frameReady = true;
            frameLock.notifyAll();
        }
    };

    /** Tunggu sampai ada gambar baru dari layar (paling lama ms). */
    private void waitFrame(long ms) throws InterruptedException {
        synchronized (frameLock) {
            if (!frameReady) frameLock.wait(ms);
            frameReady = false;
        }
    }

    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) { }
        @Override public void onDisplayRemoved(int id) { }
        @Override public void onDisplayChanged(int id) {
            if (id == Display.DEFAULT_DISPLAY) sizeDirty = true;
        }
    };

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
        try { ((DisplayManager) getSystemService(DISPLAY_SERVICE)).unregisterDisplayListener(displayListener); }
        catch (Exception ignored) { }
        try { if (vd != null) vd.release(); } catch (Exception ignored) { }
        try { if (reader != null) reader.close(); } catch (Exception ignored) { }
        try { if (projection != null) projection.stop(); } catch (Exception ignored) { }
        if (frameThread != null) frameThread.quitSafely();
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
        frameThread = new android.os.HandlerThread("frames");
        frameThread.start();
        frameHandler = new Handler(frameThread.getLooper());
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(frameListener, frameHandler);
        vd = projection.createVirtualDisplay("pza-capture", capW, capH, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, null);
        sizeCheckedAt = State.now();
        ((DisplayManager) getSystemService(DISPLAY_SERVICE)).registerDisplayListener(displayListener, main);
    }

    /** Layar diputar / ukurannya berubah: sesuaikan rekaman. */
    private synchronized void checkSize() {
        long now = State.now();
        if (!sizeDirty && now - sizeCheckedAt < 2000) return;
        sizeDirty = false;
        sizeCheckedAt = now;
        Point p = realSize();
        if (p.x == realW && p.y == realH) return;
        computeSizes();
        ImageReader old = reader;
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(frameListener, frameHandler);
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

    /** Warna asli kotak: hanya diisi kalau gambar pratinjau sedang dibuat (lihat keepPx di scanBox). */
    private int[] pxBuf = new int[0];
    /** 1 = piksel hijau tombol, 0 = bukan. Cukup ini untuk pola tombol (dulu warna penuh tiap piksel tiap gambar). */
    private byte[] greenMask = new byte[0];
    private byte[] rowBuf = new byte[0];
    private int[] colCnt = new int[0], rowCnt = new int[0];
    private final int[] cellTot = new int[Prefs.GRID_W * Prefs.GRID_H], cellNon = new int[Prefs.GRID_W * Prefs.GRID_H];
    // hasil scan terakhir
    private int greenPct, redPct;
    private boolean featOk;                       // tombol hijau ditemukan dan polanya terbaca
    private final byte[] feat = new byte[Prefs.GRID_W * Prefs.GRID_H];
    private float tapCx, tapCy;                   // titik ketuk (koordinat rekaman)

    private static boolean isGreen(int r, int g, int b) {
        // hijau terang tombol (zombie hijau kusam tidak masuk)
        return g >= 140 && g - r >= 60 && g - b >= 60;
    }

    /** Baca hanya kotak dari gambar rekaman: persen hijau / merah, lalu bentuk tombol dan pola tulisannya. */
    private void scanBox(Image img, Rect c, boolean flip, boolean keepPx) {
        int w = img.getWidth(), h = img.getHeight();
        Image.Plane pl = img.getPlanes()[0];
        ByteBuffer buf = pl.getBuffer().duplicate();
        int rs = pl.getRowStride(), ps = pl.getPixelStride();
        int cw = c.width(), ch = c.height();
        if (keepPx && pxBuf.length < cw * ch) pxBuf = new int[cw * ch];
        if (greenMask.length < cw * ch) greenMask = new byte[cw * ch];
        if (rowBuf.length < cw * ps) rowBuf = new byte[cw * ps];
        if (colCnt.length < cw) colCnt = new int[cw];
        if (rowCnt.length < ch) rowCnt = new int[ch];
        java.util.Arrays.fill(colCnt, 0, cw, 0);
        java.util.Arrays.fill(rowCnt, 0, ch, 0);
        int rx0 = flip ? w - c.right : c.left;
        int green = 0, red = 0;
        for (int y = 0; y < ch; y++) {
            int ry = flip ? h - 1 - (c.top + y) : c.top + y;
            buf.position(ry * rs + rx0 * ps);
            buf.get(rowBuf, 0, cw * ps);
            for (int k = 0; k < cw; k++) {
                int o = k * ps;
                int r = rowBuf[o] & 0xFF, g = rowBuf[o + 1] & 0xFF, b = rowBuf[o + 2] & 0xFF;
                int x = flip ? cw - 1 - k : k;
                int i = y * cw + x;
                if (keepPx) pxBuf[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
                if (isGreen(r, g, b)) {
                    greenMask[i] = 1;
                    green++;
                    colCnt[x]++;
                    rowCnt[y]++;
                } else {
                    greenMask[i] = 0;
                    if (r >= 170 && g <= 80 && b <= 80) red++; // merah tombol Exit Bunker
                }
            }
        }
        int total = Math.max(1, cw * ch);
        greenPct = green * 100 / total;
        redPct = red * 100 / total;
        featOk = green > 0 && buttonPattern(c, cw, ch);
    }

    /**
     * Cari batas tombol hijau (kolom / baris yang cukup banyak hijaunya, jadi bintik hijau lain diabaikan),
     * lalu bagi tombol jadi GRID_W x GRID_H kotak kecil: isi tiap kotak = bagian yang BUKAN hijau (tulisan).
     * Karena mengikuti batas tombol, polanya sama walau kotak kuning digeser atau ukurannya beda.
     */
    private boolean buttonPattern(Rect c, int cw, int ch) {
        int maxC = 0, maxR = 0;
        for (int x = 0; x < cw; x++) maxC = Math.max(maxC, colCnt[x]);
        for (int y = 0; y < ch; y++) maxR = Math.max(maxR, rowCnt[y]);
        int tc = Math.max(1, maxC / 4), tr = Math.max(1, maxR / 4);
        int x0 = 0, x1 = cw - 1, y0 = 0, y1 = ch - 1;
        while (x0 < cw && colCnt[x0] < tc) x0++;
        while (x1 > x0 && colCnt[x1] < tc) x1--;
        while (y0 < ch && rowCnt[y0] < tr) y0++;
        while (y1 > y0 && rowCnt[y1] < tr) y1--;
        int bw = x1 - x0 + 1, bh = y1 - y0 + 1;
        if (x0 >= cw || y0 >= ch || bw < 12 || bh < 5) return false;

        final int GW = Prefs.GRID_W, GH = Prefs.GRID_H;
        int[] tot = cellTot, non = cellNon;
        java.util.Arrays.fill(tot, 0);
        java.util.Arrays.fill(non, 0);
        byte[] mask = greenMask;
        for (int y = y0; y <= y1; y++) {
            int row = (y - y0) * GH / bh * GW, base = y * cw;
            for (int x = x0; x <= x1; x++) {
                int cell = row + (x - x0) * GW / bw;
                tot[cell]++;
                if (mask[base + x] == 0) non[cell]++;
            }
        }
        for (int i = 0; i < feat.length; i++) {
            feat[i] = (byte) (tot[i] == 0 ? 0 : Math.min(255, non[i] * 255 / tot[i]));
        }
        // ketuk bagian kiri tombol, bukan tengah: tanda sentuhan tidak menutupi tulisannya
        tapCx = c.left + x0 + bw * 0.15f;
        tapCy = c.top + y0 + bh / 2f;
        return true;
    }

    // ------------------------------------------------------------------ simpan contoh

    /** 1 = simpan contoh Enter Bunker, 2 = simpan contoh Revive. Dikerjakan oleh mesin utama. */
    public static volatile int sampleReq = 0;
    /** Contoh sedang diambil (dari diambilnya sampleReq sampai selesai disimpan / gagal). */
    public static volatile boolean sampleBusy = false;

    private void toastMain(String msg) {
        main.post(() -> Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_LONG).show());
    }

    private void takeSample(int which, SharedPreferences sp) throws InterruptedException {
        String name = which == 1 ? "Enter Bunker" : "Revive";
        setPaused(false);
        checkSize();
        Rect box = boxInCapture(sp);
        if (box == null) {
            toastMain("Atur dulu kotak kuning (Atur posisi).");
            return;
        }
        Image old = acquire();
        if (old != null) old.close();
        Image img = null;
        long until = State.now() + 1500;
        while (State.now() < until && (img = acquire()) == null) Thread.sleep(30);
        if (img == null) {
            toastMain("Belum ada gambar baru dari layar. Coba lagi.");
            return;
        }
        try {
            scanBox(img, box, sp.getBoolean(Prefs.FLIP, false), false);
        } finally {
            img.close();
        }
        int minPct = Math.max(1, sp.getInt(Prefs.GREEN_PCT, Prefs.D_GREEN_PCT));
        if (greenPct < minPct || !featOk) {
            toastMain("Tidak ada tombol hijau di kotak kuning (hijau " + greenPct + "%). Tekan saat tombol "
                    + name + " terlihat di dalam kotak.");
            return;
        }
        String key = which == 1 ? Prefs.REF_ENTER : Prefs.REF_REVIVE;
        sp.edit().putString(key, Prefs.encode(feat)).apply();
        String other = sp.getString(which == 1 ? Prefs.REF_REVIVE : Prefs.REF_ENTER, null);
        int sim = Prefs.similarity(feat, Prefs.decode(other));
        String msg = "Contoh " + name + " tersimpan.";
        if (sim >= 90) {
            msg += " Tapi hampir sama dengan contoh " + (which == 1 ? "Revive" : "Enter Bunker") + " (" + sim
                    + "%). Mungkin tersimpan dari tombol yang salah: simpan ulang.";
        } else if (sim >= 0) {
            msg += " Beda dengan contoh " + (which == 1 ? "Revive" : "Enter Bunker") + ": mirip " + sim + "%.";
        }
        State.log("Contoh " + name + " disimpan");
        toastMain(msg);
    }

    // ------------------------------------------------------------------ mesin utama

    private void engineLoop() {
        boolean visible = false;      // tombol Enter Bunker terlihat (hasil gambar terakhir)
        boolean appearanceTapped = false, otherLogged = false;
        int freshGreenSinceTap = 0;
        long lastTapAt = 0, lastPreview = 0;
        // catatan waktu (ms): kapan Enter Bunker pertama terlihat, berapa kali diketuk, gambar per detik
        long seenAt = 0, frameAt = 0, fpsFrom = State.now();
        int tapsNow = 0, cutsNow = 0, fpsCount = 0, fps = 0, lagMs = -1;
        boolean lastTapCut = false;   // ketukan terakhir terpotong / gagal: boleh diulang cepat
        while (alive) {
            long start = State.now();
            int gen = State.wakeGen(); // dibaca sebelum memeriksa permintaan / Auto Enter (lihat State.idle)
            SharedPreferences sp = Prefs.get(this);
            int checkMs = Math.max(20, sp.getInt(Prefs.CHECK_MS, Prefs.D_CHECK_MS));
            boolean waitNewFrame = false;
            try {
                int req = sampleReq;
                if (req != 0) {
                    sampleBusy = true; // dinyalakan sebelum sampleReq dikosongkan: tidak ada celah "selesai" palsu
                    sampleReq = 0;
                    try {
                        takeSample(req, sp);
                    } finally {
                        sampleBusy = false;
                    }
                    continue;
                }
                if (!State.enterOn) {
                    setPaused(true);
                    State.inside = false;
                    State.isEnter = false;
                    visible = false;
                    appearanceTapped = false;
                    seenAt = 0;
                    tapsNow = 0;
                    cutsNow = 0;
                    // diam sampai Auto Enter dinyalakan / ada permintaan simpan contoh (dulu bangun tiap 150 ms)
                    State.idle(gen, 5000);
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
                byte[] refE = refEnterCache.get(sp, Prefs.REF_ENTER);
                if (refE == null) {
                    State.enterStatus = "simpan contoh Enter dulu";
                    Thread.sleep(300);
                    continue;
                }
                byte[] refR = refReviveCache.get(sp, Prefs.REF_REVIVE);
                int minPct = Math.max(1, sp.getInt(Prefs.GREEN_PCT, Prefs.D_GREEN_PCT));
                int minMatch = sp.getInt(Prefs.MIN_MATCH, Prefs.D_MIN_MATCH);
                boolean green = false;

                waitNewFrame = true;
                Image img = acquire();
                if (img != null) {
                    long t0 = State.now();
                    frameAt = t0;
                    // telat gambar = sekarang - waktu gambar dibuat sistem (kalau sistem mengisinya)
                    long imgTs = img.getTimestamp();
                    long lag = imgTs > 0 ? (System.nanoTime() - imgTs) / 1_000_000L : -1;
                    lagMs = lag >= 0 && lag < 5000 ? (int) lag : -1;
                    fpsCount++;
                    if (t0 - fpsFrom >= 1000) {
                        fps = (int) (fpsCount * 1000L / (t0 - fpsFrom));
                        fpsCount = 0;
                        fpsFrom = t0;
                    }
                    // warna asli hanya disalin kalau gambar pratinjau dibuat dari gambar ini (Cek kotak terbuka)
                    boolean preview = State.previewWanted && State.now() - lastPreview > 1000;
                    try {
                        scanBox(img, box, sp.getBoolean(Prefs.FLIP, false), preview);
                    } finally {
                        img.close();
                    }
                    green = greenPct >= minPct && featOk;
                    int mE = green ? Prefs.similarity(feat, refE) : -1;
                    int mR = green && refR != null ? Prefs.similarity(feat, refR) : -1;
                    // Enter Bunker = cukup mirip contoh Enter, dan (kalau ada contoh Revive) lebih mirip Enter
                    visible = green && mE >= minMatch && (mR < 0 || mE > mR);
                    State.greenPct = greenPct;
                    State.redPct = redPct;
                    State.matchEnter = mE;
                    State.matchRevive = mR;
                    State.isEnter = visible;
                    State.inside = greenPct < minPct && redPct >= minPct;
                    if (visible && appearanceTapped) freshGreenSinceTap++;
                    if (green && !visible) {
                        if (!otherLogged) State.log("Tombol hijau lain (Revive?), tidak diketuk. Mirip Enter " + mE + "%");
                        otherLogged = true;
                        State.enterStatus = "hijau tapi bukan Enter (" + mE + "%)";
                    } else if (!green) {
                        otherLogged = false;
                    }
                    if (preview) {
                        lastPreview = State.now();
                        int cw = box.width(), ch = box.height();
                        State.boxPreview = Bitmap.createBitmap(pxBuf, 0, cw, cw, ch, Bitmap.Config.ARGB_8888);
                    }
                } else {
                    green = State.matchEnter >= 0; // gambar sama seperti sebelumnya
                }

                if (!visible) {
                    if (appearanceTapped) {
                        State.log((State.inside ? "Masuk bunker (tombol merah terlihat)" : "Tombol hilang")
                                + " +" + (frameAt - seenAt) + " ms setelah terlihat, ketuk " + tapsNow + "x"
                                + (cutsNow > 0 ? ", terpotong " + cutsNow + "x" : ""));
                    }
                    seenAt = 0;
                    tapsNow = 0;
                    cutsNow = 0;
                    appearanceTapped = false;
                    freshGreenSinceTap = 0;
                    if (!green) State.enterStatus = State.inside ? "di dalam bunker" : "menunggu tombol";
                } else {
                    if (seenAt == 0) seenAt = frameAt; // gambar pertama yang menunjukkan Enter Bunker
                    long now = State.now();
                    int retryMs = Math.max(50, sp.getInt(Prefs.RETRY_MS, Prefs.D_RETRY_MS));
                    // "Ulang tiap" = jeda wajib setelah SETIAP ketukan, juga kalau tombolnya sempat berkedip
                    // (Roblox menggelapkan tombol saat ditekan, lalu hijau lagi sebelum server menggantinya
                    // jadi Exit Bunker: tanpa jeda ini ketukan berikutnya mengenai Exit Bunker).
                    // Ketukan ulang pada kemunculan yang sama juga butuh 2 gambar BARU yang masih Enter Bunker.
                    // Jeda penuh hanya setelah ketukan yang BERHASIL; yang terpotong diulang cepat.
                    boolean cooled = now - lastTapAt >= (lastTapCut ? Math.min(retryMs, CUT_RETRY_MS) : retryMs);
                    boolean tapNow = cooled && (!appearanceTapped || freshGreenSinceTap >= FRESH_FRAMES);
                    if (tapNow) {
                        int x = Math.round(tapCx * realW / capW), y = Math.round(tapCy * realH / capH);
                        int tapMs = Math.max(1, sp.getInt(Prefs.TAP_MS, Prefs.D_TAP_MS));
                        TapService ts = TapService.instance;
                        boolean ok = ts != null && ts.tap(x, y, tapMs);
                        if (ok) {
                            State.enterTaps++;
                            tapsNow++;
                        } else {
                            cutsNow++;
                        }
                        lastTapCut = !ok;
                        if (!appearanceTapped) {
                            // dikirim = jari Enter benar-benar dikirim ke Android (bisa menunggu potongan Hold / Jalan)
                            String t = ok && ts.lastEnterSentAt > 0 ? " \u00B7 dikirim +" + (ts.lastEnterSentAt - seenAt)
                                    + " ms, selesai +" + (ts.lastEnterDoneAt - seenAt) + " ms" : "";
                            State.log("Enter Bunker terlihat (mirip " + State.matchEnter + "%), ketuk"
                                    + (ok ? "" : " (gagal)") + t
                                    + (lagMs >= 0 ? " \u00B7 gambar telat " + lagMs + " ms" : "")
                                    + (fps > 0 ? " \u00B7 " + fps + " fps" : ""));
                        } else {
                            State.log("Enter diketuk lagi +" + (State.now() - seenAt) + " ms" + (ok ? "" : " (gagal)"));
                        }
                        appearanceTapped = true;
                        lastTapAt = State.now();
                        freshGreenSinceTap = 0;
                        State.enterStatus = "Enter terlihat, mengetuk";
                    } else {
                        State.enterStatus = cooled ? "masih terlihat, ketuk lagi" : "jeda setelah ketukan";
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
                // jarak minimal antar pemeriksaan, lalu langsung periksa begitu ada gambar baru (maks. 250 ms)
                long wait = checkMs - (State.now() - start);
                if (wait > 0) Thread.sleep(wait);
                if (waitNewFrame) waitFrame(250);
            } catch (InterruptedException e) {
                break;
            }
        }
    }
}
