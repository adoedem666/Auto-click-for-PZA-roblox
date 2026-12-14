package com.bunkerhelper;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Layanan Aksesibilitas:
 * - mesin ketuk (ketukan + jari yang ditahan, dalam satu mesin supaya tidak saling membatalkan),
 * - auto tap dan tahan,
 * - "hanya saat game aktif" (mendeteksi aplikasi yang sedang di depan),
 * - panel melayang (4 kartu fitur), indikator kecil saat diperkecil,
 * - penanda titik A/H/T/Q dan kotak area baca.
 */
public class TapService extends AccessibilityService {

    public static volatile TapService instance;

    private static final int[] AUTO_STEPS = { 50, 75, 100, 150, 200, 250, 300, 400, 500, 600, 700, 800, 900, 1000,
            1200, 1500, 2000, 2500, 3000, 4000, 5000, 7500, 10000 };
    private static final long HOLD_SEG = 200;   // panjang satu potongan jari ditahan (ms)

    private static final int DOT_ON = 0xFF66BB6A, DOT_WAIT = 0xFFFFA726, DOT_OFF = 0xFF757575;

    private WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean alive = false;
    private Thread worker, gestureThread;

    // ================================================================== siklus hidup

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        CrashLog.install(this);
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        instance = this;
        alive = true;
        gestureThread = new Thread(this::gestureLoop, "gesture");
        gestureThread.setDaemon(true);
        gestureThread.start();
        worker = new Thread(this::workerLoop, "auto-hold");
        worker.setDaemon(true);
        worker.start();
        State.log("Layanan ketuk aktif");
        // panel sempat tampil tapi aplikasi berhenti mendadak -> munculkan lagi
        if (Prefs.app(this).getBoolean(Prefs.PANEL_SHOWN, false)) {
            showPanel();
            toast("Bunker Helper sempat berhenti. Panel dimunculkan lagi; nyalakan lagi fitur yang dipakai.");
        }
    }

    @Override public void onInterrupt() { }

    @Override
    public boolean onUnbind(Intent intent) {
        shutdown();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }

    private void shutdown() {
        if (!alive && instance == null) return;
        alive = false;
        State.stopAll();
        holdWant = null;
        instance = null;
        if (worker != null) worker.interrupt();
        if (gestureThread != null) gestureThread.interrupt();
        main.post(this::removeAllOverlays);
    }

    // ================================================================== aplikasi di depan

    private final Map<String, Boolean> actCache = new HashMap<>();

    @Override
    public void onAccessibilityEvent(AccessibilityEvent ev) {
        if (ev == null || ev.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence pkg = ev.getPackageName(), cls = ev.getClassName();
        if (pkg == null || cls == null) return;
        String p = pkg.toString(), c = cls.toString();
        // Layar izin aplikasi ini (dan dialog izin rekam layar milik sistem di atasnya) tampil di atas game:
        // itu bukan keluar dari game.
        if (State.launchShowing) return;
        if (p.equals(getPackageName()) && c.endsWith("LaunchActivity")) return;
        String fg;
        if (pkgListed(p, Prefs.get(this).getString(Prefs.GAME_PKGS, Prefs.D_GAME_PKGS))) {
            fg = p; // apa pun dari game = game ada di depan
        } else if (isActivity(p, c)) {
            fg = p; // layar penuh aplikasi lain (bukan keyboard, dialog, panel notifikasi, atau overlay)
        } else {
            return;
        }
        if (!fg.equals(State.fgPkg)) State.fgPkg = fg;
    }

    private boolean isActivity(String p, String c) {
        String k = p + "/" + c;
        Boolean b = actCache.get(k);
        if (b == null) {
            try {
                getPackageManager().getActivityInfo(new ComponentName(p, c), 0);
                b = true;
            } catch (Exception e) {
                // tidak dikenal (dialog sistem, overlay game booster, dll): jangan dianggap keluar dari game
                b = false;
            }
            if (actCache.size() > 500) actCache.clear();
            actCache.put(k, b);
        }
        return b;
    }

    private static boolean pkgListed(String fg, String list) {
        for (String s : (list == null ? "" : list).split("\\|")) {
            if (!s.trim().isEmpty() && s.trim().equalsIgnoreCase(fg)) return true;
        }
        return false;
    }

    private void updateGameOk(SharedPreferences sp) {
        String fg = State.fgPkg;
        boolean ok = !sp.getBoolean(Prefs.GAME_ONLY, true) || fg.isEmpty()
                || pkgListed(fg, sp.getString(Prefs.GAME_PKGS, Prefs.D_GAME_PKGS));
        if (ok != State.gameOk) {
            State.gameOk = ok;
            if (State.anyOn()) State.log(ok ? "Game aktif lagi: fitur lanjut" : "Game tidak aktif (" + fg + "): fitur jeda");
        }
    }

    // ================================================================== mesin ketuk

    private static final class TapReq {
        final float[] xs, ys;
        final long dur;
        final CountDownLatch done = new CountDownLatch(1);
        volatile boolean ok;

        TapReq(float[] xs, float[] ys, long dur) {
            this.xs = xs;
            this.ys = ys;
            this.dur = dur;
        }

        void finish(boolean r) {
            ok = r;
            done.countDown();
        }
    }

    private final LinkedBlockingQueue<TapReq> tapQ = new LinkedBlockingQueue<>();
    /** Anda menyentuh layar: jari tahan dilepas dulu sampai waktu ini, supaya sentuhan Anda tidak terpotong. */
    private volatile long holdBackoffUntil = 0;
    private static final long HOLD_BACKOFF_MS = 2000;
    /** Titik yang sedang ingin ditahan (null = tidak ada). */
    private volatile int[][] holdWant = null;

    /** Ketuk beberapa titik sekaligus. Dipanggil dari thread latar; menunggu sampai selesai. */
    public boolean tap(List<int[]> pts, long durationMs) {
        if (!alive || pts == null || pts.isEmpty()) return false;
        float[] xs = new float[pts.size()], ys = new float[pts.size()];
        for (int i = 0; i < pts.size(); i++) {
            if (pts.get(i)[0] < 0 || pts.get(i)[1] < 0) return false;
            xs[i] = pts.get(i)[0];
            ys[i] = pts.get(i)[1];
        }
        long dur = Math.max(1, durationMs);
        TapReq r = new TapReq(xs, ys, dur);
        tapQ.add(r);
        try {
            if (!r.done.await(dur + 3000, TimeUnit.MILLISECONDS)) return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        return r.ok;
    }

    public boolean tap(int x, int y, long durationMs) {
        return tap(Collections.singletonList(new int[] { x, y }), durationMs);
    }

    private static Path pathAt(float x, float y) {
        Path p = new Path();
        p.moveTo(x, y);
        return p;
    }

    private static boolean samePts(int[][] a, int[][] b) {
        if (a == null || b == null) return a == b;
        if (a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) if (a[i][0] != b[i][0] || a[i][1] != b[i][1]) return false;
        return true;
    }

    /** 1 = selesai, 0 = terpotong / dibatalkan, -1 = gagal dikirim. */
    private int dispatchWait(GestureDescription g, long timeoutMs) throws InterruptedException {
        final CountDownLatch latch = new CountDownLatch(1);
        final int[] res = { 0 };
        main.post(() -> {
            boolean sent = false;
            try {
                sent = dispatchGesture(g, new GestureResultCallback() {
                    @Override public void onCompleted(GestureDescription d) { res[0] = 1; latch.countDown(); }
                    @Override public void onCancelled(GestureDescription d) { res[0] = 0; latch.countDown(); }
                }, null);
            } catch (Exception ignored) { }
            if (!sent) { res[0] = -1; latch.countDown(); }
        });
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) return 0;
        return res[0];
    }

    /**
     * Satu mesin untuk semua sentuhan. Android membatalkan gerakan yang sedang berjalan setiap kali
     * gerakan baru dikirim, jadi jari yang ditahan (fitur Tahan) diteruskan potongan demi potongan,
     * dan ketukan lain ikut dalam potongan yang sama.
     */
    private void gestureLoop() {
        GestureDescription.StrokeDescription[] cont = null;
        int[][] contPts = null;
        int maxStrokes = Math.max(2, GestureDescription.getMaxStrokeCount());
        while (alive) {
            try {
                int[][] want = holdWant;
                if (want != null && State.now() < holdBackoffUntil) want = null; // beri jalan untuk sentuhan Anda
                if (want != null && want.length > maxStrokes - 1) want = Arrays.copyOf(want, maxStrokes - 1);
                if (cont != null && !samePts(want, contPts)) {
                    // lepas jari yang sedang menahan
                    GestureDescription.Builder b = new GestureDescription.Builder();
                    for (int i = 0; i < cont.length; i++) {
                        b.addStroke(cont[i].continueStroke(pathAt(contPts[i][0], contPts[i][1]), 0, 1, false));
                    }
                    dispatchWait(b.build(), 1500);
                    cont = null;
                    contPts = null;
                    continue;
                }
                TapReq first = want == null ? tapQ.poll(100, TimeUnit.MILLISECONDS) : tapQ.poll();
                if (want == null && first == null) continue;

                int holdN = want == null ? 0 : want.length;
                int room = maxStrokes - holdN;
                List<TapReq> taps = new ArrayList<>();
                if (first != null) {
                    if (first.xs.length <= room) {
                        taps.add(first);
                        room -= first.xs.length;
                    } else {
                        first.finish(false);
                    }
                    TapReq nx;
                    while ((nx = tapQ.peek()) != null && nx.xs.length <= room) {
                        tapQ.poll();
                        taps.add(nx);
                        room -= nx.xs.length;
                    }
                }
                long seg = holdN > 0 ? HOLD_SEG : 1;
                for (TapReq t : taps) seg = Math.max(seg, t.dur);

                GestureDescription.Builder b = new GestureDescription.Builder();
                GestureDescription.StrokeDescription[] next = holdN > 0 ? new GestureDescription.StrokeDescription[holdN] : null;
                for (int i = 0; i < holdN; i++) {
                    Path p = pathAt(want[i][0], want[i][1]);
                    next[i] = cont != null
                            ? cont[i].continueStroke(p, 0, seg, true)
                            : new GestureDescription.StrokeDescription(p, 0, seg, true);
                    b.addStroke(next[i]);
                }
                for (TapReq t : taps) {
                    for (int i = 0; i < t.xs.length; i++) {
                        b.addStroke(new GestureDescription.StrokeDescription(pathAt(t.xs[i], t.ys[i]), 0, t.dur));
                    }
                }
                int r = dispatchWait(b.build(), seg + 1500);
                if (r == 1) {
                    cont = next;
                    contPts = want;
                    for (TapReq t : taps) t.finish(true);
                } else {
                    cont = null;
                    contPts = null;
                    if (r == 0) State.cutCount++;
                    for (TapReq t : taps) {
                        boolean ok = false;
                        if (r == 0 && holdWant == null) {
                            // ketukan terpotong: kirim ketukan pendek susulan yang lengkap,
                            // supaya tombol di game tidak "tersangkut" dalam keadaan ditekan
                            Thread.sleep(40);
                            GestureDescription.Builder b2 = new GestureDescription.Builder();
                            for (int i = 0; i < t.xs.length; i++) {
                                b2.addStroke(new GestureDescription.StrokeDescription(pathAt(t.xs[i], t.ys[i]), 0, 15));
                            }
                            ok = dispatchWait(b2.build(), 1500) == 1;
                        }
                        t.finish(ok);
                    }
                    if (holdN > 0 && r == 0) {
                        // tahanan terpotong = Anda sedang menyentuh layar. Jangan langsung ditahan lagi:
                        // itu akan memotong sentuhan Anda (termasuk tombol panel).
                        holdBackoffUntil = State.now() + HOLD_BACKOFF_MS;
                    }
                }
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                CrashLog.note(this, "gerakan", e);
                cont = null;
                contPts = null;
                try { Thread.sleep(200); } catch (InterruptedException ie) { break; }
            }
        }
        TapReq t;
        while ((t = tapQ.poll()) != null) t.finish(false);
    }

    // ================================================================== auto tap & tahan

    /** true = tulisan mati baru saja terlihat -> auto tap & tahan dijeda sampai karakter hidup lagi. */
    static boolean deathPaused(SharedPreferences sp) {
        if (!sp.getBoolean(Prefs.DEATH_ON, true) || !State.capturing) return false;
        long since = State.now() - State.deathSeenAt;
        return since < Math.max(300, sp.getInt(Prefs.DEATH_RESUME, Prefs.D_DEATH_RESUME));
    }

    private void workerLoop() {
        int idx = 0;
        long nextAt = 0;
        boolean wasAuto = false, lastDead = false;
        while (alive) {
            try {
                SharedPreferences sp = Prefs.get(this);
                updateGameOk(sp);
                boolean dead = deathPaused(sp);
                if (dead != lastDead && (State.isOn(State.F_AUTO) || State.isOn(State.F_HOLD))) {
                    State.log(dead ? "Karakter mati: auto tap & tahan dijeda" : "Karakter hidup lagi: lanjut");
                }
                lastDead = dead;

                // ---- tahan
                int[][] want = null;
                if (State.isOn(State.F_HOLD)) {
                    List<int[]> hp = Prefs.points(sp, Prefs.HOLD);
                    if (hp.isEmpty()) {
                        State.setOn(State.F_HOLD, false);
                        toast("Atur dulu titik H: panel > Atur titik & area.");
                    } else if (!State.gameOk) {
                        State.setStatus(State.F_HOLD, "jeda (game tidak aktif)");
                    } else if (dead) {
                        State.setStatus(State.F_HOLD, "jeda (karakter mati)");
                    } else {
                        want = hp.toArray(new int[0][]);
                        State.setStatus(State.F_HOLD, State.now() < holdBackoffUntil
                                ? "dilepas sebentar (layar disentuh)" : "menahan " + hp.size() + " titik");
                    }
                }
                holdWant = want;

                // ---- auto tap
                if (!State.isOn(State.F_AUTO)) {
                    wasAuto = false;
                    // tidak ada auto tap: cukup periksa 5x per detik (tahan tetap diperbarui)
                    Thread.sleep(State.isOn(State.F_HOLD) ? 100 : 200);
                    continue;
                }
                long now = State.now();
                if (!wasAuto) {
                    wasAuto = true;
                    idx = 0;
                    nextAt = now;
                }
                List<int[]> ap = Prefs.points(sp, Prefs.AUTO);
                if (ap.isEmpty()) {
                    State.setOn(State.F_AUTO, false);
                    toast("Atur dulu titik A: panel > Atur titik & area.");
                    continue;
                }
                if (!State.gameOk || dead) {
                    State.setStatus(State.F_AUTO, dead ? "jeda (karakter mati)" : "jeda (game tidak aktif)");
                    nextAt = now;
                    Thread.sleep(50);
                    continue;
                }
                int limit = sp.getInt(Prefs.AUTO_LIMIT, 0);
                if (limit > 0 && State.getCount(State.F_AUTO) >= limit) {
                    State.log("Auto tap selesai: " + limit + "x");
                    State.setOn(State.F_AUTO, false);
                    continue;
                }
                if (now < nextAt) {
                    Thread.sleep(Math.max(1, Math.min(50, nextAt - now)));
                    continue;
                }
                int interval = Math.max(50, sp.getInt(Prefs.AUTO_INTERVAL, Prefs.D_AUTO_INTERVAL));
                int press = Math.max(1, Math.min(5000, sp.getInt(Prefs.AUTO_PRESS, Prefs.D_AUTO_PRESS)));
                boolean together = sp.getInt(Prefs.AUTO_MODE, 0) == 1;
                boolean ok;
                if (together || ap.size() == 1) {
                    ok = tap(ap, press);
                } else {
                    idx %= ap.size();
                    ok = tap(Collections.singletonList(ap.get(idx)), press);
                    idx++;
                }
                if (ok) State.inc(State.F_AUTO);
                State.setStatus(State.F_AUTO, "jalan, tiap " + interval + " ms"
                        + (limit > 0 ? " (" + State.getCount(State.F_AUTO) + "/" + limit + ")" : ""));
                nextAt += interval;
                long after = State.now();
                if (nextAt < after - interval) nextAt = after; // jangan "mengejar" kalau tertinggal jauh
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                CrashLog.note(this, "auto tap / tahan", e);
                try { Thread.sleep(300); } catch (InterruptedException ie) { break; }
            }
        }
        holdWant = null;
    }

    // ================================================================== nyala / mati fitur

    /** Dipanggil dari panel. */
    void toggle(int f) {
        if (State.isOn(f)) {
            State.setOn(f, false);
            updatePanel();
            return;
        }
        if (markersVisible) endEdit();
        SharedPreferences sp = Prefs.get(this);
        String missing = null;
        if (f == State.F_AUTO && Prefs.points(sp, Prefs.AUTO).isEmpty()) missing = "titik A (auto tap)";
        if (f == State.F_HOLD && Prefs.points(sp, Prefs.HOLD).isEmpty()) missing = "titik H (tahan)";
        if (f == State.F_R2 && Prefs.points(sp, Prefs.R2P).isEmpty()) missing = "titik Q (tombol skill Bunker)";
        if (f == State.F_R1 && sp.getInt(Prefs.R1_TARGET, Prefs.T_BESIDE) == Prefs.T_POINTS && Prefs.points(sp, Prefs.R1P).isEmpty()) missing = "titik T (aturan 1)";
        if (missing != null) {
            toast("Atur dulu " + missing + ": tekan \"Atur titik & area\" di panel.");
            return;
        }
        boolean needCap = State.needsCapture(f)
                || ((f == State.F_AUTO || f == State.F_HOLD) && sp.getBoolean(Prefs.DEATH_ON, true));
        if (needCap && !State.capturing) {
            // minta izin rekam layar langsung di atas game, lalu fitur otomatis menyala
            startActivity(new Intent(this, LaunchActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(LaunchActivity.EXTRA_FEATURE, f));
            return;
        }
        State.setOn(f, true);
        updatePanel();
    }

    // ================================================================== pembantu tampilan

    private static final int BG_PANEL = 0xF2161616;
    private static final int BG_CARD_OFF = 0xFF2A2A2A, BG_CARD_ON = 0xFF1E5E2A, BG_CARD_WAIT = 0xFF7A4508;
    private static final int TXT_SEC = 0xFFB0B0B0, BTN = 0xFF3A3A3A, BTN_GREEN = 0xFF2E7D32;

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private Point realSize() {
        DisplayManager dmg = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        Point real = new Point();
        dmg.getDisplay(Display.DEFAULT_DISPLAY).getRealSize(real);
        return real;
    }

    private WindowManager.LayoutParams overlayParams(int x, int y, int w, int h) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                w, h,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = x;
        lp.y = y;
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        return lp;
    }

    private GradientDrawable rounded(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private GradientDrawable outline(int stroke, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.TRANSPARENT);
        d.setStroke(dp(1), stroke);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    /** Tombol datar dengan sudut bulat. */
    private TextView chip(String text, float sp, int bg, int fg) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextSize(sp);
        b.setTextColor(fg);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(10), dp(7), dp(10), dp(7));
        b.setBackground(rounded(bg, 8));
        b.setClickable(true);
        return b;
    }

    private TextView text(float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private LinearLayout.LayoutParams fill(int topMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topMarginDp);
        return lp;
    }

    private LinearLayout.LayoutParams weight(int leftMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(leftMarginDp);
        return lp;
    }

    private LinearLayout.LayoutParams wrap(int leftMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(leftMarginDp);
        return lp;
    }

    /** Ubah teks hanya kalau berbeda. */
    private static void setIf(TextView t, String s) {
        if (!s.contentEquals(t.getText())) t.setText(s);
    }

    private static void haptic(View v) {
        try { v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); } catch (Exception ignored) { }
    }

    void toast(String msg) {
        main.post(() -> Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_LONG).show());
    }

    private static int cardBg(int level) {
        return level == 1 ? BG_CARD_ON : (level == 2 ? BG_CARD_WAIT : BG_CARD_OFF);
    }

    private static int dotColor(int level) {
        return level == 1 ? DOT_ON : (level == 2 ? DOT_WAIT : DOT_OFF);
    }

    // ================================================================== panel

    private LinearLayout panel, detail;
    private WindowManager.LayoutParams panelLp;
    private TextView titleView, ivText, logView, infoView, moreBtn, posBtn;
    private boolean detailOpen = false;
    private final LinearLayout[] cards = new LinearLayout[4];
    private final TextView[] cardName = new TextView[4];
    private final TextView[] cardStatus = new TextView[4];
    private final TextView[] cardCount = new TextView[4];
    private final TextView[] cardPill = new TextView[4];
    private final int[] shownLevel = { -1, -1, -1, -1 };
    private int shownLogVersion = -1;
    private String lastSpeedText = null;
    private int indicatorSig = -1;

    private final Runnable refresher = new Runnable() {
        @Override public void run() {
            try {
                updatePanel();
            } catch (Throwable e) {
                CrashLog.note(TapService.this, "panel", e);
            }
            if (panel != null) main.postDelayed(this, 300);
        }
    };

    public void showPanel() {
        main.post(() -> {
            if (wm == null) return;
            if (panel != null) {
                if (minimized) restorePanel();
                return;
            }
            buildPanel();
            SharedPreferences ap = Prefs.app(this);
            panelLp = overlayParams(ap.getInt(Prefs.PANEL_X, dp(12)), ap.getInt(Prefs.PANEL_Y, dp(40)),
                    dp(300), ViewGroup.LayoutParams.WRAP_CONTENT);
            makeDraggable(titleView, panel, panelLp, () -> { keepOnScreen(panel, panelLp); savePanelPos(); });
            try {
                wm.addView(panel, panelLp);
            } catch (Exception e) {
                panel = null;
                toast("Panel gagal ditampilkan: " + e.getMessage());
                return;
            }
            ap.edit().putBoolean(Prefs.PANEL_SHOWN, true).apply();
            panel.post(() -> keepOnScreen(panel, panelLp));
            main.post(refresher);
            if (ap.getBoolean(Prefs.PANEL_MIN, false)) minimizePanel();
        });
    }

    private void buildPanel() {
        java.util.Arrays.fill(shownLevel, -1);
        indicatorSig = -1;
        lastSpeedText = null;
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(10), dp(6), dp(10), dp(10));
        panel.setBackground(rounded(BG_PANEL, 14));

        // kepala: pegangan geser + perkecil + tutup
        LinearLayout head = row();
        titleView = text(12, TXT_SEC, false);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setPadding(dp(2), dp(8), dp(6), dp(8));
        TextView min = chip("—", 13, BTN, Color.WHITE);
        min.setOnClickListener(v -> { haptic(v); minimizePanel(); });
        TextView close = chip("✕", 13, 0xFF5D2020, Color.WHITE);
        close.setOnClickListener(v -> {
            haptic(v);
            State.stopAll();
            stopService(new Intent(this, CaptureService.class));
            hidePanel();
            toast("Semua dihentikan dan panel ditutup.");
        });
        head.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(min, wrap(0));
        head.addView(close, wrap(6));

        // 4 kartu fitur (2 x 2): ketuk kartu = nyala / mati
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        for (int r = 0; r < 2; r++) {
            LinearLayout line = row();
            for (int c = 0; c < 2; c++) {
                final int f = r * 2 + c;
                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setPadding(dp(10), dp(8), dp(8), dp(8));
                card.setBackground(rounded(BG_CARD_OFF, 10));
                LinearLayout top = row();
                TextView name = text(13, Color.WHITE, true);
                name.setText(State.NAMES[f]);
                name.setSingleLine(true);
                TextView cnt = text(10, TXT_SEC, false);
                TextView pill = text(10, Color.WHITE, true);
                pill.setPadding(dp(6), dp(1), dp(6), dp(1));
                top.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                top.addView(cnt, wrap(2));
                top.addView(pill, wrap(5));
                TextView s = text(10, 0xFFE0E0E0, false);
                s.setSingleLine(true);
                s.setEllipsize(TextUtils.TruncateAt.END);
                card.addView(top);
                card.addView(s, fill(3));
                card.setOnClickListener(v -> { haptic(v); toggle(f); });
                line.addView(card, weight(c == 0 ? 0 : 6));
                cards[f] = card;
                cardName[f] = name;
                cardStatus[f] = s;
                cardCount[f] = cnt;
                cardPill[f] = pill;
            }
            grid.addView(line, fill(r == 0 ? 2 : 6));
        }

        LinearLayout actions = row();
        posBtn = chip("Atur titik & area", 12, 0xFFFFD54F, 0xFF3E2C00);
        posBtn.setOnClickListener(v -> { haptic(v); startEdit(); });
        moreBtn = chip("Lainnya ▾", 12, BTN, Color.WHITE);
        moreBtn.setOnClickListener(v -> { haptic(v); toggleDetail(); });
        actions.addView(posBtn, weight(0));
        actions.addView(moreBtn, weight(6));

        buildDetail();

        panel.addView(head);
        panel.addView(grid);
        panel.addView(actions, fill(8));
        panel.addView(detail, fill(6));
    }

    private void buildDetail() {
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);

        // kecepatan auto tap
        // jeda auto tap: - = jeda lebih pendek (lebih cepat), + = jeda lebih panjang (lebih lambat)
        LinearLayout ivRow = row();
        TextView minus = chip("−", 16, BTN, Color.WHITE);
        minus.setMinWidth(dp(48));
        minus.setOnClickListener(v -> { haptic(v); stepInterval(-1); });
        TextView plus = chip("+", 16, BTN, Color.WHITE);
        plus.setMinWidth(dp(48));
        plus.setOnClickListener(v -> { haptic(v); stepInterval(1); });
        ivText = text(13, Color.WHITE, true);
        ivText.setPadding(dp(10), 0, 0, 0);
        ivRow.addView(minus);
        ivRow.addView(plus, wrap(6));
        ivRow.addView(ivText, weight(0));
        TextView ivHint = text(10, TXT_SEC, false);
        ivHint.setText("Jeda auto tap: − = lebih cepat, + = lebih lambat");

        TextView logTitle = text(11, TXT_SEC, true);
        logTitle.setText("Catatan terakhir");
        logView = text(10, 0xFFBDBDBD, false);
        infoView = text(10, 0xFF8E8E8E, false);

        inner.addView(ivRow, fill(2));
        inner.addView(ivHint, fill(4));
        inner.addView(logTitle, fill(10));
        inner.addView(logView, fill(2));
        inner.addView(infoView, fill(8));

        ScrollView sc = new ScrollView(this);
        sc.addView(inner);
        detail = new LinearLayout(this);
        detail.setOrientation(LinearLayout.VERTICAL);
        detail.addView(sc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.min(dp(170), Math.max(dp(110), realSize().y / 2))));
        detail.setVisibility(View.GONE);
    }

    private void toggleDetail() {
        detailOpen = !detailOpen;
        detail.setVisibility(detailOpen ? View.VISIBLE : View.GONE);
        moreBtn.setText(detailOpen ? "Tutup ▴" : "Lainnya ▾");
        updatePanel();
        panel.post(() -> keepOnScreen(panel, panelLp));
    }

    /** dir < 0 = jeda lebih pendek (lebih cepat), dir > 0 = jeda lebih panjang (lebih lambat). */
    private void stepInterval(int dir) {
        SharedPreferences sp = Prefs.get(this);
        int cur = sp.getInt(Prefs.AUTO_INTERVAL, Prefs.D_AUTO_INTERVAL);
        int next = Prefs.stepValue(AUTO_STEPS, cur, dir);
        if (next == cur) {
            toast(dir < 0 ? "Sudah paling cepat (" + cur + " ms)." : "Sudah paling lambat (" + cur + " ms).");
            return;
        }
        sp.edit().putInt(Prefs.AUTO_INTERVAL, next).apply();
        State.log("Jeda auto tap: " + next + " ms");
        lastSpeedText = null;
        updatePanel();
    }

    private static String speedText(int intervalMs) {
        return "Tiap " + intervalMs + " ms";
    }

    /** Pastikan jendela tetap utuh di dalam layar (tombol di tepi tidak terpotong). */
    private void keepOnScreen(View v, WindowManager.LayoutParams lp) {
        if (v == null || lp == null || wm == null || v.getWidth() == 0) return;
        Point real = realSize();
        int nx = Math.max(0, Math.min(lp.x, real.x - v.getWidth()));
        int ny = Math.max(0, Math.min(lp.y, real.y - v.getHeight()));
        if (nx != lp.x || ny != lp.y) {
            lp.x = nx;
            lp.y = ny;
            try { wm.updateViewLayout(v, lp); } catch (Exception ignored) { }
        }
    }

    private void savePanelPos() {
        WindowManager.LayoutParams lp = minimized && lpI != null ? lpI : panelLp;
        if (lp == null) return;
        Prefs.app(this).edit().putInt(Prefs.PANEL_X, lp.x).putInt(Prefs.PANEL_Y, lp.y).apply();
    }

    /** Tutup panel (dan indikator). */
    public void hidePanel() {
        Prefs.app(this).edit().putBoolean(Prefs.PANEL_SHOWN, false).apply();
        main.post(this::removeAllOverlays);
    }

    private void removeAllOverlays() {
        hideMarkers();
        hideToolbar();
        hideQuickMenu();
        removeIndicator();
        minimized = false;
        if (panel != null && wm != null && !panelHiddenForEdit) {
            try { wm.removeView(panel); } catch (Exception ignored) { }
        }
        panelHiddenForEdit = false;
        panel = null;
    }

    private String statusLine(int f) {
        if (!State.isOn(f)) return "ketuk untuk menyalakan";
        if (State.needsCapture(f) && !State.capturing) return "menunggu izin rekam layar";
        String s = State.getStatus(f);
        return s == null || s.isEmpty() ? "nyala" : s;
    }

    private void updatePanel() {
        if (panel == null) return;
        // hanya gambar ulang yang berubah (hemat baterai)
        int sig = 0;
        for (int f = 0; f < 4; f++) sig = sig * 3 + State.level(f);
        if (indicator != null && sig != indicatorSig) {
            indicatorSig = sig;
            indicator.invalidate();
        }
        if (quick != null) updateQuick();
        if (minimized || panelHiddenForEdit) return;

        setIf(titleView, "☰  Bunker Helper · " + Prefs.current(this));
        for (int f = 0; f < 4; f++) {
            int lv = State.level(f);
            boolean on = State.isOn(f);
            if (lv != shownLevel[f]) {
                shownLevel[f] = lv;
                cards[f].setBackground(rounded(cardBg(lv), 10));
                cardPill[f].setText(on ? "ON" : "OFF");
                cardPill[f].setTextColor(on ? Color.WHITE : TXT_SEC);
                cardPill[f].setBackground(on ? rounded(0x33FFFFFF, 9) : outline(0xFF6A6A6A, 9));
                cardStatus[f].setTextColor(on ? 0xFFF0F0F0 : 0xFF9A9A9A);
            }
            setIf(cardCount[f], on && f != State.F_HOLD ? State.getCount(f) + "x" : "");
            setIf(cardStatus[f], statusLine(f));
        }

        if (detailOpen) {
            SharedPreferences sp = Prefs.get(this);
            String spd = speedText(sp.getInt(Prefs.AUTO_INTERVAL, Prefs.D_AUTO_INTERVAL));
            if (!spd.equals(lastSpeedText)) {
                lastSpeedText = spd;
                ivText.setText(spd);
            }
            if (State.logVersion != shownLogVersion) {
                shownLogVersion = State.logVersion;
                String t = State.logTail(6);
                logView.setText(t.isEmpty() ? "-" : t);
            }
            setIf(infoView, (State.capturing ? "Rekam layar aktif. " + State.info : "Rekam layar belum aktif.")
                    + "\nAplikasi di depan: " + (State.fgPkg.isEmpty() ? "?" : State.fgPkg)
                    + (State.gameOk ? "" : " (jeda)") + "  |  ketukan terpotong: " + State.cutCount);
        }
    }

    // ================================================================== indikator + menu cepat

    private IndicatorView indicator;
    private WindowManager.LayoutParams lpI;
    private boolean minimized = false;

    /** Bar kecil: titik hijau = jalan, oranye = menunggu / jeda, abu-abu = mati. */
    private final class IndicatorView extends View {
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        IndicatorView(Context c) {
            super(c);
            bg.setColor(BG_PANEL);
            txt.setTextSize(dp(12));
            txt.setTypeface(Typeface.DEFAULT_BOLD);
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            float w = dp(12);
            for (int f = 0; f < 4; f++) w += dp(15) + txt.measureText(State.SHORT[f]) + dp(10);
            setMeasuredDimension(Math.round(w), dp(32));
        }

        @Override
        protected void onDraw(Canvas c) {
            rect.set(0, 0, getWidth(), getHeight());
            c.drawRoundRect(rect, dp(16), dp(16), bg);
            float x = dp(12);
            float cy = getHeight() / 2f;
            for (int f = 0; f < 4; f++) {
                int lv = State.level(f);
                dot.setColor(dotColor(lv));
                c.drawCircle(x + dp(5), cy, dp(5), dot);
                x += dp(15);
                txt.setColor(lv == 0 ? 0xFF9E9E9E : Color.WHITE);
                c.drawText(State.SHORT[f], x, cy - (txt.descent() + txt.ascent()) / 2, txt);
                x += txt.measureText(State.SHORT[f]) + dp(10);
            }
        }
    }

    private void minimizePanel() {
        if (panel == null || minimized) return;
        if (markersVisible) endEdit();
        try { wm.removeView(panel); } catch (Exception ignored) { }
        minimized = true;
        Prefs.app(this).edit().putBoolean(Prefs.PANEL_MIN, true).apply();

        indicator = new IndicatorView(this);
        lpI = overlayParams(panelLp.x, panelLp.y, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        final int slop = dp(8);
        indicator.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startX, startY;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = lpI.x;
                        startY = lpI.y;
                        downX = e.getRawX();
                        downY = e.getRawY();
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                        if (!moved && (Math.abs(dx) > slop || Math.abs(dy) > slop)) {
                            moved = true;
                            hideQuickMenu();
                        }
                        if (moved) {
                            lpI.x = startX + Math.round(dx);
                            lpI.y = startY + Math.round(dy);
                            try { wm.updateViewLayout(indicator, lpI); } catch (Exception ignored) { }
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (moved) {
                            keepOnScreen(indicator, lpI);
                            savePanelPos();
                        } else {
                            haptic(v);
                            toggleQuickMenu(); // ketuk = menu cepat
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        return true;
                    default:
                        return false;
                }
            }
        });
        try {
            wm.addView(indicator, lpI);
        } catch (Exception e) {
            indicator = null;
            minimized = false;
            try { wm.addView(panel, panelLp); } catch (Exception ignored) { }
        }
    }

    private void restorePanel() {
        if (!minimized) return;
        if (indicator != null && lpI != null) {
            panelLp.x = lpI.x;
            panelLp.y = lpI.y;
        }
        hideQuickMenu();
        removeIndicator();
        minimized = false;
        Prefs.app(this).edit().putBoolean(Prefs.PANEL_MIN, false).apply();
        savePanelPos();
        try { wm.addView(panel, panelLp); } catch (Exception ignored) { }
        panel.post(() -> keepOnScreen(panel, panelLp));
        java.util.Arrays.fill(shownLevel, -1);
        updatePanel();
    }

    private void removeIndicator() {
        hideQuickMenu();
        if (indicator != null && wm != null) {
            try { wm.removeView(indicator); } catch (Exception ignored) { }
        }
        indicator = null;
    }

    private LinearLayout quick;
    private WindowManager.LayoutParams lpQ;
    private final TextView[] quickChips = new TextView[4];
    private final Runnable hideQuickLater = this::hideQuickMenu;

    /** Menu cepat di bawah bar: nyala / mati tiap fitur tanpa membuka panel. */
    private void toggleQuickMenu() {
        if (quick != null) {
            hideQuickMenu();
            return;
        }
        if (indicator == null || lpI == null) return;
        quick = row();
        quick.setPadding(dp(6), dp(6), dp(6), dp(6));
        quick.setBackground(rounded(BG_PANEL, 12));
        for (int i = 0; i < 4; i++) {
            final int f = i;
            TextView c = chip(State.SHORT[f], 12, BG_CARD_OFF, Color.WHITE);
            c.setOnClickListener(v -> {
                haptic(v);
                toggle(f);
                updateQuick();
                bumpQuick();
            });
            quick.addView(c, wrap(i == 0 ? 0 : 5));
            quickChips[f] = c;
        }
        java.util.Arrays.fill(quickLevel, -1);
        TextView open = chip("Panel", 12, BTN, Color.WHITE);
        open.setOnClickListener(v -> { haptic(v); restorePanel(); });
        quick.addView(open, wrap(8));

        Point real = realSize();
        int y = lpI.y + dp(38);
        if (y > real.y - dp(70)) y = lpI.y - dp(48);
        lpQ = overlayParams(lpI.x, y, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        try {
            wm.addView(quick, lpQ);
        } catch (Exception e) {
            quick = null;
            return;
        }
        updateQuick();
        bumpQuick();
    }

    private final int[] quickLevel = { -1, -1, -1, -1 };

    private void updateQuick() {
        if (quick == null) return;
        for (int f = 0; f < 4; f++) {
            int lv = State.level(f);
            if (lv == quickLevel[f]) continue;
            quickLevel[f] = lv;
            quickChips[f].setBackground(rounded(cardBg(lv), 8));
            quickChips[f].setText((State.isOn(f) ? "● " : "○ ") + State.SHORT[f]);
            quickChips[f].setTextColor(lv == 0 ? 0xFFBDBDBD : Color.WHITE);
        }
    }

    /** Menu cepat hilang sendiri 5 detik setelah terakhir dipakai. */
    private void bumpQuick() {
        main.removeCallbacks(hideQuickLater);
        main.postDelayed(hideQuickLater, 5000);
    }

    private void hideQuickMenu() {
        main.removeCallbacks(hideQuickLater);
        if (quick != null && wm != null) {
            try { wm.removeView(quick); } catch (Exception ignored) { }
        }
        quick = null;
    }

    // ================================================================== atur titik & area

    private final List<TextView> markers = new ArrayList<>();
    private final List<WindowManager.LayoutParams> markerLps = new ArrayList<>();
    private final List<Prefs.Pts> markerSets = new ArrayList<>();
    private final List<Integer> markerIdx = new ArrayList<>();
    private final FrameLayout[] regionBoxes = new FrameLayout[2];
    private final WindowManager.LayoutParams[] regionLps = new WindowManager.LayoutParams[2];
    private boolean markersVisible = false;
    private boolean panelHiddenForEdit = false;

    private LinearLayout toolbar;
    private WindowManager.LayoutParams lpT;
    private final TextView[] tbSet = new TextView[4];
    private TextView tbCount, tbTitle;
    private int selSet = 0;

    /** Mulai mengatur: panel disembunyikan, muncul toolbar kecil di atas. */
    private void startEdit() {
        if (markersVisible) return;
        State.stopAll(); // jangan mengetuk saat sedang mengatur
        hideQuickMenu();
        if (panel != null && !minimized && !panelHiddenForEdit) {
            try { wm.removeView(panel); } catch (Exception ignored) { }
            panelHiddenForEdit = true;
        }
        showMarkers();
        showToolbar();
    }

    private void endEdit() {
        hideMarkers();
        hideToolbar();
        if (panelHiddenForEdit && panel != null) {
            try { wm.addView(panel, panelLp); } catch (Exception ignored) { }
        }
        panelHiddenForEdit = false;
        toast("Titik & area disimpan");
        updatePanel();
    }

    private void showToolbar() {
        if (toolbar != null) return;
        toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.VERTICAL);
        toolbar.setPadding(dp(10), dp(6), dp(10), dp(8));
        toolbar.setBackground(rounded(BG_PANEL, 12));

        LinearLayout r1 = row();
        tbTitle = text(12, Color.WHITE, true);
        tbTitle.setText("☰  Atur titik");
        tbTitle.setPadding(0, dp(6), dp(8), dp(6));
        r1.addView(tbTitle);
        for (int i = 0; i < 4; i++) {
            final int k = i;
            TextView c = chip(Prefs.ALL_PTS[i].label, 12, BTN, Color.WHITE);
            c.setOnClickListener(v -> { haptic(v); selSet = k; updateToolbar(); });
            r1.addView(c, wrap(i == 0 ? 0 : 4));
            tbSet[i] = c;
        }
        TextView minus = chip("−", 13, BTN, Color.WHITE);
        minus.setOnClickListener(v -> { haptic(v); stepCount(-1); });
        tbCount = text(12, Color.WHITE, true);
        tbCount.setGravity(Gravity.CENTER);
        tbCount.setMinWidth(dp(34));
        TextView plus = chip("+", 13, BTN, Color.WHITE);
        plus.setOnClickListener(v -> { haptic(v); stepCount(1); });
        TextView done = chip("Selesai", 12, BTN_GREEN, Color.WHITE);
        done.setOnClickListener(v -> { haptic(v); endEdit(); });
        r1.addView(minus, wrap(10));
        r1.addView(tbCount, wrap(2));
        r1.addView(plus, wrap(2));
        r1.addView(done, wrap(10));

        TextView legend = text(10, TXT_SEC, false);
        boolean reg = Prefs.get(this).getBoolean(Prefs.REG_ON, true);
        legend.setText("A auto tap  ·  H tahan  ·  T aturan 1 (mode titik)  ·  Q skill bunker"
                + (reg ? "\nKotak kuning: tutupi tombol hijau Enter/Exit Bunker. Tarik sudut kanan-bawah untuk ubah ukuran." : ""));

        toolbar.addView(r1);
        toolbar.addView(legend, fill(4));

        lpT = overlayParams(0, dp(8), ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpT.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        makeDraggable(tbTitle, toolbar, lpT, null);
        try {
            wm.addView(toolbar, lpT);
        } catch (Exception e) {
            toolbar = null;
            return;
        }
        updateToolbar();
    }

    private void updateToolbar() {
        if (toolbar == null) return;
        SharedPreferences sp = Prefs.get(this);
        for (int i = 0; i < 4; i++) {
            Prefs.Pts p = Prefs.ALL_PTS[i];
            tbSet[i].setBackground(rounded(i == selSet ? (p.color | 0xFF000000) : BTN, 8));
        }
        Prefs.Pts p = Prefs.ALL_PTS[selSet];
        tbCount.setText(p.label + ": " + Prefs.count(sp, p));
    }

    private void hideToolbar() {
        if (toolbar != null && wm != null) {
            try { wm.removeView(toolbar); } catch (Exception ignored) { }
        }
        toolbar = null;
    }

    private void stepCount(int dir) {
        SharedPreferences sp = Prefs.get(this);
        Prefs.Pts p = Prefs.ALL_PTS[selSet];
        int before = Prefs.count(sp, p);
        Prefs.setCount(sp, p, before + dir);
        if (Prefs.count(sp, p) == before) {
            toast(dir > 0 ? "Maksimal " + p.max + " titik " + p.label + "." : "Minimal 1 titik " + p.label + ".");
            return;
        }
        if (markersVisible) {
            hideMarkers();
            showMarkers();
        }
        updateToolbar();
    }

    private TextView makeMarker(String label, int color) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(Color.WHITE);
        t.setTextSize(15);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        d.setStroke(dp(3), Color.WHITE);
        t.setBackground(d);
        return t;
    }

    private void showMarkers() {
        if (markersVisible || wm == null) return;
        SharedPreferences sp = Prefs.get(this);
        Point real = realSize();
        int size = dp(50);
        if (sp.getBoolean(Prefs.REG_ON, true)) {
            showRegionBox(sp, 0, real.x, real.y);
            if (!sp.getBoolean(Prefs.REG_SHARE, true)) showRegionBox(sp, 1, real.x, real.y);
        }
        int slot = 0;
        for (Prefs.Pts p : Prefs.ALL_PTS) {
            for (int i = 0; i < Prefs.count(sp, p); i++) {
                TextView m = makeMarker(p.label + (i + 1), p.color);
                int defX = real.x / 2 - size * 3 + (slot % 6) * size;
                int defY = real.y / 3 + (slot / 6) * (size + dp(8));
                WindowManager.LayoutParams lp = overlayParams(
                        sp.getInt(Prefs.pk(p, "mx", i), defX), sp.getInt(Prefs.pk(p, "my", i), defY), size, size);
                final int k = markers.size();
                makeDraggable(m, m, lp, () -> saveMarker(k));
                try {
                    wm.addView(m, lp);
                    markers.add(m);
                    markerLps.add(lp);
                    markerSets.add(p);
                    markerIdx.add(i);
                } catch (Exception ignored) { }
                slot++;
            }
        }
        markersVisible = true;
        // toolbar tetap di atas penanda
        if (toolbar != null) {
            hideToolbar();
            showToolbar();
        }
    }

    private void hideMarkers() {
        for (int k = 0; k < markers.size(); k++) {
            saveMarker(k);
            try { wm.removeView(markers.get(k)); } catch (Exception ignored) { }
        }
        markers.clear();
        markerLps.clear();
        markerSets.clear();
        markerIdx.clear();
        for (int a = 0; a < 2; a++) {
            if (regionBoxes[a] != null) {
                saveRegion(a);
                try { wm.removeView(regionBoxes[a]); } catch (Exception ignored) { }
                regionBoxes[a] = null;
            }
        }
        markersVisible = false;
    }

    private void showRegionBox(SharedPreferences sp, final int area, int screenW, int screenH) {
        int color = area == 0 ? 0xFFFFEB3B : 0xFF26C6DA;
        final FrameLayout box = new FrameLayout(this);
        GradientDrawable d = new GradientDrawable();
        d.setColor((color & 0x00FFFFFF) | 0x22000000);
        d.setStroke(dp(3), color);
        box.setBackground(d);
        TextView lbl = text(11, Color.BLACK, true);
        lbl.setText(area == 0 ? " Area baca 1 " : " Area baca 2 ");
        lbl.setBackgroundColor(color);
        box.addView(lbl, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START));

        TextView handle = text(14, Color.BLACK, true);
        handle.setText("↘");
        handle.setGravity(Gravity.CENTER);
        handle.setBackgroundColor(color);
        int hs = dp(34);
        box.addView(handle, new FrameLayout.LayoutParams(hs, hs, Gravity.BOTTOM | Gravity.END));

        boolean sameScreen = sp.getInt(Prefs.rk(area, "sw"), -1) == screenW && sp.getInt(Prefs.rk(area, "sh"), -1) == screenH;
        int rw = sameScreen ? sp.getInt(Prefs.rk(area, "w"), 0) : 0;
        int rh = sameScreen ? sp.getInt(Prefs.rk(area, "h"), 0) : 0;
        final WindowManager.LayoutParams lp;
        if (rw < dp(60) || rh < dp(40)) {
            // bawaan: kotak di bawah tengah layar (tempat tombol prompt biasanya muncul)
            rw = screenW / 3;
            rh = screenH / 5;
            lp = overlayParams((screenW - rw) / 2 + area * dp(30), screenH - rh - screenH / 8 - area * dp(30), rw, rh);
        } else {
            lp = overlayParams(sp.getInt(Prefs.rk(area, "mx"), 0), sp.getInt(Prefs.rk(area, "my"), 0), rw, rh);
        }
        regionBoxes[area] = box;
        regionLps[area] = lp;
        makeDraggable(box, box, lp, () -> saveRegion(area));
        final int minW = dp(60), minH = dp(40);
        handle.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startW, startH;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startW = lp.width;
                        startH = lp.height;
                        downX = e.getRawX();
                        downY = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        lp.width = Math.max(minW, startW + Math.round(e.getRawX() - downX));
                        lp.height = Math.max(minH, startH + Math.round(e.getRawY() - downY));
                        try { wm.updateViewLayout(box, lp); } catch (Exception ignored) { }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        box.post(() -> saveRegion(area));
                        return true;
                    default:
                        return false;
                }
            }
        });
        try { wm.addView(box, lp); } catch (Exception e) { regionBoxes[area] = null; }
    }

    private void saveRegion(int area) {
        FrameLayout box = regionBoxes[area];
        if (box == null || box.getWidth() == 0) return;
        int[] loc = new int[2];
        box.getLocationOnScreen(loc);
        Point real = realSize();
        Prefs.get(this).edit()
                .putInt(Prefs.rk(area, "x"), loc[0])
                .putInt(Prefs.rk(area, "y"), loc[1])
                .putInt(Prefs.rk(area, "w"), box.getWidth())
                .putInt(Prefs.rk(area, "h"), box.getHeight())
                .putInt(Prefs.rk(area, "mx"), regionLps[area].x)
                .putInt(Prefs.rk(area, "my"), regionLps[area].y)
                .putInt(Prefs.rk(area, "sw"), real.x)
                .putInt(Prefs.rk(area, "sh"), real.y)
                .apply();
    }

    private void saveMarker(int k) {
        if (k < 0 || k >= markers.size()) return;
        View m = markers.get(k);
        WindowManager.LayoutParams lp = markerLps.get(k);
        Prefs.Pts p = markerSets.get(k);
        int i = markerIdx.get(k);
        if (m == null || lp == null || m.getWidth() == 0) return;
        int[] loc = new int[2];
        m.getLocationOnScreen(loc);
        Prefs.get(this).edit()
                .putInt(Prefs.pk(p, "x", i), loc[0] + m.getWidth() / 2)
                .putInt(Prefs.pk(p, "y", i), loc[1] + m.getHeight() / 2)
                .putInt(Prefs.pk(p, "mx", i), lp.x)
                .putInt(Prefs.pk(p, "my", i), lp.y)
                .apply();
    }

    private void makeDraggable(View handle, final View window, final WindowManager.LayoutParams lp, final Runnable onDrop) {
        handle.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startX, startY;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = lp.x;
                        startY = lp.y;
                        downX = e.getRawX();
                        downY = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        lp.x = startX + Math.round(e.getRawX() - downX);
                        lp.y = startY + Math.round(e.getRawY() - downY);
                        try { wm.updateViewLayout(window, lp); } catch (Exception ignored) { }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (onDrop != null) window.post(onDrop);
                        return true;
                    default:
                        return false;
                }
            }
        });
    }
}
