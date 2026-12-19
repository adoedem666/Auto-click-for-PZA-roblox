package com.pzaautomation;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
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
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;

/**
 * Layanan Aksesibilitas PZAautomation:
 * - mesin ketuk: jari yang tetap menempel (Auto hold H1..H5 + joystick Jalan), ketukan Enter Bunker (didahulukan)
 *   dan Auto tap, semuanya bersamaan,
 * - panel melayang (4 kartu + atur waktu), bar kecil saat diperkecil (ketuk = nyala / mati),
 * - mode atur posisi: titik H, titik A, joystick J / J→, dan kotak tombol Enter Bunker.
 */
public class TapService extends AccessibilityService {

    public static volatile TapService instance;

    private static final long HOLD_SEG = 200;          // panjang satu potongan jari ditahan (mode bersambung)
    private static final long HOLD_BACKOFF_MS = 2000;   // tahanan dibatalkan (mungkin sentuhan Anda): tunggu sebelum menahan lagi
    private static final long HOLD_RETRY_MS = 300;      // gagal dikirim / tidak ada jawaban: coba lagi setelah ini
    private static final long SLIDE_MS = 60;            // lama jempol joystick bergeser dari J ke J→
    private static final int CONT_FAILS_TO_SWITCH = 3;
    /** Tidak ada yang ditahan dan tidak ada ketukan: tunggu ketukan selama ini (Hold / Jalan membangunkan lebih cepat). */
    private static final long IDLE_POLL_MS = 2000;

    // warna
    private static final int BG_PANEL = 0xF2161616, BTN = 0xFF3A3A3A, BTN_GREEN = 0xFF2E7D32;
    private static final int CARD_OFF = 0xFF2A2A2A, CARD_ON = 0xFF1E5E2A, CARD_WAIT = 0xFF7A4508;
    private static final int TXT_SEC = 0xFFB0B0B0;
    private static final int HOLD_COLOR = 0xCC8E24AA, TAP_COLOR = 0xCC1E88E5, WALK_COLOR = 0xCC00897B, BOX_COLOR = 0xFFFFEB3B;

    private WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean alive = false;
    private Thread holdThread, gestureThread, autoTapThread;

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
        holdThread = new Thread(this::holdLoop, "hold");
        holdThread.setDaemon(true);
        holdThread.start();
        autoTapThread = new Thread(this::autoTapLoop, "auto-tap");
        autoTapThread.setDaemon(true);
        autoTapThread.start();
        State.log("Layanan ketuk aktif");
        if (Prefs.get(this).getBoolean(Prefs.PANEL_SHOWN, false)) showPanel();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }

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
        if (holdThread != null) holdThread.interrupt();
        if (gestureThread != null) gestureThread.interrupt();
        if (autoTapThread != null) autoTapThread.interrupt();
        main.post(this::removeAllOverlays);
    }

    // ================================================================== mesin ketuk

    private static final class TapReq {
        final float[][] pts;
        final long dur;
        final CountDownLatch done = new CountDownLatch(1);
        volatile boolean ok;

        TapReq(float[][] pts, long dur) {
            this.pts = pts;
            this.dur = dur;
        }

        void finish(boolean r) {
            ok = r;
            done.countDown();
        }
    }

    /** Antrean ketukan: Enter Bunker masuk di DEPAN, Auto tap di belakang. */
    private final LinkedBlockingDeque<TapReq> tapQ = new LinkedBlockingDeque<>();
    /** Bukan ketukan: hanya membangunkan mesin ketuk yang sedang diam (Hold / Jalan baru dinyalakan). */
    private static final TapReq WAKE_TAP = new TapReq(new float[0][], 1);

    /** Ambil ketukan berikutnya (ms <= 0: tanpa menunggu). null = tidak ada ketukan. */
    private TapReq pollTap(long ms) throws InterruptedException {
        TapReq t = ms <= 0 ? tapQ.pollFirst() : tapQ.pollFirst(ms, TimeUnit.MILLISECONDS);
        while (t == WAKE_TAP) t = tapQ.pollFirst(); // lewati penanda; ketukan asli di belakangnya tidak tertunda
        return t;
    }

    /** Lama menunggu ketukan saat tidak ada jari yang ditahan. */
    private long idlePollMs() {
        // Hold / Jalan nyala tapi sedang jeda setelah terpotong: periksa lagi seperti biasa (100 ms)
        return holdWant != null ? 100 : IDLE_POLL_MS;
    }
    /**
     * Jari yang harus tetap menempel: {xMulai, yMulai, xAkhir, yAkhir}.
     * Titik tahan H: mulai = akhir. Joystick: mulai di J, bergeser ke J→, lalu diam di sana.
     */
    private volatile int[][] holdWant = null;
    private volatile long holdBackoffUntil = 0;
    /** Mode tekan lama: perangkat ini membatalkan tahanan bersambung, jadi tahan = satu tekanan panjang. */
    volatile boolean longMode = false;
    /** Mode tekan lama + ada jari menempel + Auto tap nyala: ketukan Auto tap ikut dikirim di dalam tekanan panjang. */
    private volatile boolean packingTaps = false;

    /** Ketuk satu titik (Enter Bunker, didahulukan). Dipanggil dari thread latar; menunggu sampai selesai. */
    public boolean tap(int x, int y, long durationMs) {
        if (x < 0 || y < 0) return false;
        return submit(new float[][] { { x, y } }, durationMs, true);
    }

    private boolean submit(float[][] pts, long durationMs, boolean first) {
        if (!alive || pts.length == 0) return false;
        long dur = Math.max(1, durationMs);
        TapReq r = new TapReq(pts, dur);
        if (first) tapQ.addFirst(r); else tapQ.addLast(r);
        try {
            if (!r.done.await(dur + 3000, TimeUnit.MILLISECONDS)) return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        return r.ok;
    }

    private static Path pathAt(float x, float y) {
        Path p = new Path();
        p.moveTo(x, y);
        return p;
    }

    private static boolean slides(int[] p) {
        return Math.hypot(p[2] - p[0], p[3] - p[1]) >= 1;
    }

    /** Jalur jari menempel untuk satu potongan bersambung (bergeser sepanjang potongan pertama). */
    private static Path firstPiecePath(int[] p) {
        Path path = pathAt(p[0], p[1]);
        if (slides(p)) path.lineTo(p[2], p[3]);
        return path;
    }

    /**
     * Jalur jari menempel untuk satu tekanan panjang selama durMs. Waktu di sepanjang jalur sebanding dengan panjangnya,
     * jadi supaya jempol bergeser cepat (SLIDE_MS) lalu DIAM di J→, sisanya diisi goyangan kecil di tempat.
     */
    private static Path longPath(int[] p, long durMs) {
        Path path = pathAt(p[0], p[1]);
        if (!slides(p)) return path;
        path.lineTo(p[2], p[3]);
        double slide = Math.hypot(p[2] - p[0], p[3] - p[1]);
        double rest = slide * Math.max(0, durMs - SLIDE_MS) / SLIDE_MS;
        double amp = Math.max(3, rest / 20000.0); // paling banyak 20000 goyangan
        int n = (int) Math.ceil(rest / amp);
        float dy = (float) (p[3] > amp + 1 ? -amp : amp);
        for (int i = 0; i < n; i++) path.lineTo(p[2], i % 2 == 0 ? p[3] + dy : p[3]);
        return path;
    }

    private static boolean samePts(int[][] a, int[][] b) {
        if (a == null || b == null) return a == b;
        if (a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) if (!Arrays.equals(a[i], b[i])) return false;
        return true;
    }

    /** Gerakan yang sudah dikirim. res: 1 = selesai, 0 = dibatalkan Android, -1 = gagal dikirim, -3 = masih jalan. */
    private static final class Live {
        final CountDownLatch done = new CountDownLatch(1);
        volatile int res = -3;
        /** Dibatalkan oleh gerakan kita sendiri yang lebih baru (bukan sentuhan Anda). */
        volatile boolean superseded = false;
        long start, every, dur;
        int rounds, perRound, nPts;

        boolean ended() { return done.getCount() == 0; }
    }

    private Live dispatchAsync(GestureDescription g) {
        final Live h = new Live();
        main.post(() -> {
            boolean sent = false;
            try {
                sent = dispatchGesture(g, new GestureResultCallback() {
                    @Override public void onCompleted(GestureDescription d) { h.res = 1; h.done.countDown(); }
                    @Override public void onCancelled(GestureDescription d) { h.res = 0; h.done.countDown(); }
                }, null);
            } catch (Exception ignored) { }
            if (!sent) { h.res = -1; h.done.countDown(); }
        });
        return h;
    }

    /** 1 = selesai, 0 = dibatalkan Android, -1 = gagal dikirim, -2 = tidak ada jawaban (habis waktu). */
    private int dispatchWait(GestureDescription g, long timeoutMs) throws InterruptedException {
        Live h = dispatchAsync(g);
        if (!h.done.await(timeoutMs, TimeUnit.MILLISECONDS)) return -2;
        return h.res;
    }

    private int[][] capHold(int[][] want, int maxStrokes) {
        if (want != null && State.now() < holdBackoffUntil) want = null;
        if (want != null && want.length > maxStrokes - 1) want = Arrays.copyOf(want, maxStrokes - 1);
        return want;
    }

    private void addTapStrokes(GestureDescription.Builder b, TapReq tap, int room) {
        for (int i = 0; i < tap.pts.length && i < Math.max(1, room); i++) {
            b.addStroke(new GestureDescription.StrokeDescription(pathAt(tap.pts[i][0], tap.pts[i][1]), 0, tap.dur));
        }
    }

    private void logCut(int r, TapReq tap, String how) {
        State.holdCuts++;
        String why = r == 0 ? "dibatalkan Android" : (r == -1 ? "gagal dikirim" : "tidak ada jawaban");
        String what = tap == null ? "tahan saja" : "tahan + ketukan " + tap.pts.length + " titik";
        State.log("Hold/Jalan terpotong #" + State.holdCuts + ": " + why + " (" + what + ", " + how + ")");
    }

    private int packIdx = 0;

    /** Hitung ketukan Auto tap yang sudah ikut terkirim di dalam tekanan panjang. */
    private void creditPacked(Live l, boolean full) {
        if (l == null || l.rounds <= 0) return;
        int done;
        if (full) {
            done = l.rounds;
        } else {
            long el = State.now() - l.start;
            done = el <= 0 ? 0 : (int) Math.min(l.rounds, (el + l.every - 1) / l.every);
        }
        State.tapCount += done;
        if (l.perRound == 1 && l.nPts > 0) packIdx = (packIdx + done) % l.nPts;
        l.rounds = 0;
    }

    private void gestureLoop() {
        int maxStrokes = Math.max(2, GestureDescription.getMaxStrokeCount());
        long maxDur = Math.max(2000, GestureDescription.getMaxGestureDuration() - 500);
        // --- mode bersambung
        GestureDescription.StrokeDescription[] cont = null;
        int[][] contPts = null;
        int pieces = 0, firstContFails = 0;
        // --- mode tekan lama
        Live live = null;
        int[][] livePts = null;
        boolean livePacking = false;

        while (alive) {
            try {
                int[][] want = capHold(holdWant, maxStrokes);

                if (longMode) {
                    // ---------------------------------------------------------- tekan lama
                    cont = null;
                    contPts = null;
                    if (live != null && live.ended()) {
                        creditPacked(live, live.res == 1);
                        if (live.res == 0 && !live.superseded) {
                            logCut(0, null, "tekan lama");
                            holdBackoffUntil = State.now() + HOLD_BACKOFF_MS;
                        } else if (live.res == -1) {
                            logCut(-1, null, "tekan lama");
                            holdBackoffUntil = State.now() + HOLD_RETRY_MS;
                        }
                        live = null;
                        livePts = null;
                        continue;
                    }
                    packingTaps = want != null && State.tapOn;
                    if (want == null) {
                        if (live != null) {
                            // lepas: gerakan baru membatalkan tekanan lama (jari diangkat)
                            live.superseded = true;
                            creditPacked(live, false);
                            GestureDescription.Builder b = new GestureDescription.Builder();
                            b.addStroke(new GestureDescription.StrokeDescription(pathAt(livePts[0][2], livePts[0][3]), 0, 1));
                            dispatchWait(b.build(), 1500);
                            live = null;
                            livePts = null;
                            continue;
                        }
                        TapReq tap = pollTap(idlePollMs());
                        if (tap == null) continue;
                        GestureDescription.Builder b = new GestureDescription.Builder();
                        addTapStrokes(b, tap, maxStrokes);
                        tap.finish(dispatchWait(b.build(), tap.dur + 1500) == 1);
                        continue;
                    }
                    boolean restart = live == null || !samePts(want, livePts) || livePacking != State.tapOn;
                    TapReq tap = pollTap(restart ? 0 : 50);
                    if (!restart && tap == null) continue;

                    // tekan lagi: semua jari menempel + ketukan Enter (kalau ada) + ketukan Auto tap berikutnya
                    if (live != null) {
                        live.superseded = true;
                        creditPacked(live, false);
                    }
                    SharedPreferences sp = Prefs.get(this);
                    boolean pack = State.tapOn;
                    List<int[]> ap = pack ? Prefs.points(sp, Prefs.TAP) : new ArrayList<>();
                    int every = Math.max(10, sp.getInt(Prefs.AT_EVERY, Prefs.D_AT_EVERY));
                    int press = Math.max(1, sp.getInt(Prefs.AT_PRESS, Prefs.D_AT_PRESS));
                    int room = maxStrokes - want.length - (tap != null ? Math.min(tap.pts.length, Math.max(1, maxStrokes - want.length)) : 0);
                    boolean all = sp.getBoolean(Prefs.AT_ALL, false);
                    int perRound = all ? Math.min(ap.size(), Math.max(0, room)) : 1;
                    int rounds = (!pack || ap.isEmpty() || room <= 0 || perRound <= 0) ? 0 : room / perRound;
                    if (rounds > 0) rounds = (int) Math.min(rounds, Math.max(1, (maxDur - press) / every + 1));

                    long dur;
                    if (rounds > 0) {
                        dur = Math.max((long) rounds * every, (long) (rounds - 1) * every + press);
                    } else {
                        boolean anySlide = false;
                        for (int[] p : want) anySlide |= slides(p);
                        dur = anySlide ? 10000 : 30000;
                    }
                    if (tap != null) dur = Math.max(dur, tap.dur);
                    dur = Math.min(dur, maxDur);

                    GestureDescription.Builder b = new GestureDescription.Builder();
                    for (int[] p : want) b.addStroke(new GestureDescription.StrokeDescription(longPath(p, dur), 0, dur));
                    if (tap != null) addTapStrokes(b, tap, maxStrokes - want.length);
                    for (int r = 0; r < rounds; r++) {
                        for (int k = 0; k < perRound; k++) {
                            int[] q = all ? ap.get(k) : ap.get((packIdx + r) % ap.size());
                            b.addStroke(new GestureDescription.StrokeDescription(pathAt(q[0], q[1]), (long) r * every, press));
                        }
                    }
                    live = dispatchAsync(b.build());
                    live.start = State.now();
                    live.every = every;
                    live.dur = dur;
                    live.rounds = rounds;
                    live.perRound = perRound;
                    live.nPts = ap.size();
                    livePts = want;
                    livePacking = pack;
                    if (rounds > 0) {
                        State.tapStatus = "mengetuk " + (all ? perRound + " titik bersamaan" : "A1..A" + ap.size())
                                + " (digabung)";
                    } else if (pack && ap.isEmpty()) {
                        State.tapStatus = "belum ada titik tap";
                    }
                    if (tap != null) {
                        Thread.sleep(tap.dur + 30);
                        tap.finish(!live.ended() || live.res == 1);
                    }
                    continue;
                }

                // -------------------------------------------------------------- bersambung
                packingTaps = false;
                if (cont != null && !samePts(want, contPts)) {
                    // lepas jari yang sedang menempel
                    GestureDescription.Builder b = new GestureDescription.Builder();
                    for (int i = 0; i < cont.length; i++) {
                        b.addStroke(cont[i].continueStroke(pathAt(contPts[i][2], contPts[i][3]), 0, 1, false));
                    }
                    dispatchWait(b.build(), 1500);
                    cont = null;
                    contPts = null;
                    continue;
                }
                TapReq tap = pollTap(want == null ? idlePollMs() : 0);
                if (want == null && tap == null) continue;

                int holdN = want == null ? 0 : want.length;
                long seg = holdN > 0 ? HOLD_SEG : 1;
                if (tap != null) seg = Math.max(seg, tap.dur);

                GestureDescription.Builder b = new GestureDescription.Builder();
                GestureDescription.StrokeDescription[] next = holdN > 0 ? new GestureDescription.StrokeDescription[holdN] : null;
                for (int i = 0; i < holdN; i++) {
                    next[i] = cont != null
                            ? cont[i].continueStroke(pathAt(want[i][2], want[i][3]), 0, seg, true)
                            : new GestureDescription.StrokeDescription(firstPiecePath(want[i]), 0, seg, true);
                    b.addStroke(next[i]);
                }
                if (tap != null) addTapStrokes(b, tap, maxStrokes - holdN);

                int r = dispatchWait(b.build(), seg + 1500);
                if (r == 1) {
                    if (holdN > 0) {
                        if (cont != null) firstContFails = 0; // lanjutan berhasil: cara ini jalan di perangkat ini
                        pieces = cont != null ? pieces + 1 : 1;
                    }
                    cont = next;
                    contPts = want;
                    if (tap != null) tap.finish(true);
                } else {
                    boolean wasHolding = cont != null;
                    cont = null;
                    contPts = null;
                    if (tap != null) tap.finish(false);
                    if (holdN > 0) {
                        logCut(r, tap, wasHolding ? "lanjutan" : "awal tahan");
                        if (r == 0 && wasHolding && pieces == 1) firstContFails++; else firstContFails = 0;
                        if (firstContFails >= CONT_FAILS_TO_SWITCH) {
                            longMode = true;
                            holdBackoffUntil = 0;
                            State.log("Perangkat ini memotong tahanan bersambung: pindah ke mode tekan lama");
                        } else {
                            // hanya pembatalan yang mungkin karena sentuhan Anda: beri jalan 2 detik.
                            holdBackoffUntil = State.now() + (r == 0 ? HOLD_BACKOFF_MS : HOLD_RETRY_MS);
                        }
                    }
                    pieces = 0;
                }
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                CrashLog.note(this, "gerakan", e);
                cont = null;
                contPts = null;
                live = null;
                livePts = null;
                try { Thread.sleep(200); } catch (InterruptedException ie) { break; }
            }
        }
        packingTaps = false;
        if (live != null && !live.ended() && livePts != null) {
            // layanan berhenti: angkat jari
            GestureDescription.Builder b = new GestureDescription.Builder();
            b.addStroke(new GestureDescription.StrokeDescription(pathAt(livePts[0][2], livePts[0][3]), 0, 1));
            dispatchAsync(b.build());
        }
        TapReq t;
        while ((t = tapQ.poll()) != null) t.finish(false);
    }

    // ================================================================== auto hold + jalan

    private void holdLoop() {
        while (alive) {
            try {
                int gen = State.wakeGen(); // dibaca sebelum memeriksa holdOn / walkOn (lihat State.idle)
                if (!State.holdOn && !State.walkOn) {
                    // semua mati: diam sampai ada yang dinyalakan (dulu bangun tiap 250 ms)
                    holdWant = null;
                    State.idle(gen, 5000);
                    continue;
                }
                List<int[]> ptrs = new ArrayList<>();
                SharedPreferences sp = Prefs.get(this);
                boolean cut = State.now() < holdBackoffUntil;
                String mode = longMode ? " (tekan lama)" : "";
                String cuts = State.holdCuts > 0 ? " (terpotong " + State.holdCuts + "x)" : "";
                if (State.holdOn) {
                    List<int[]> pts = Prefs.holdPoints(sp);
                    boolean keepInside = sp.getBoolean(Prefs.HOLD_INSIDE, true);
                    if (pts.isEmpty()) {
                        State.holdStatus = "belum ada titik tahan";
                    } else if (!keepInside && State.inside) {
                        State.holdStatus = "dilepas (di dalam bunker)";
                    } else {
                        for (int[] p : pts) ptrs.add(new int[] { p[0], p[1], p[0], p[1] });
                        State.holdStatus = cut ? "terpotong, menahan lagi sebentar lagi"
                                : "menahan " + pts.size() + " titik" + mode + cuts;
                    }
                }
                if (State.walkOn) {
                    int[] w = Prefs.walk(sp);
                    if (w == null) {
                        State.walkStatus = "joystick belum diatur";
                    } else {
                        ptrs.add(w);
                        State.walkStatus = cut ? "terpotong, jalan lagi sebentar lagi" : "berjalan" + mode;
                    }
                }
                int[][] next = ptrs.isEmpty() ? null : ptrs.toArray(new int[0][]);
                boolean started = holdWant == null && next != null;
                holdWant = next;
                if (started) tapQ.offerFirst(WAKE_TAP); // mesin ketuk mungkin sedang diam: mulai menahan sekarang
                Thread.sleep(100);
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                CrashLog.note(this, "auto hold", e);
                try { Thread.sleep(300); } catch (InterruptedException ie) { break; }
            }
        }
        holdWant = null;
    }

    // ================================================================== auto tap

    private void autoTapLoop() {
        int next = 0;
        while (alive) {
            try {
                int gen = State.wakeGen(); // dibaca sebelum memeriksa tapOn (lihat State.idle)
                if (!State.tapOn) {
                    // mati: diam sampai Auto tap dinyalakan (dulu bangun tiap 150 ms)
                    next = 0;
                    State.idle(gen, 5000);
                    continue;
                }
                if (packingTaps) {
                    // ketukan sedang dikirim di dalam tekanan panjang (lihat gestureLoop)
                    Thread.sleep(50);
                    continue;
                }
                long start = State.now();
                SharedPreferences sp = Prefs.get(this);
                List<int[]> pts = Prefs.points(sp, Prefs.TAP);
                int every = Math.max(10, sp.getInt(Prefs.AT_EVERY, Prefs.D_AT_EVERY));
                int press = Math.max(1, sp.getInt(Prefs.AT_PRESS, Prefs.D_AT_PRESS));
                if (pts.isEmpty()) {
                    State.tapStatus = "belum ada titik tap";
                    Thread.sleep(300);
                    continue;
                }
                boolean all = sp.getBoolean(Prefs.AT_ALL, false);
                float[][] which;
                if (all) {
                    which = new float[pts.size()][];
                    for (int i = 0; i < pts.size(); i++) which[i] = new float[] { pts.get(i)[0], pts.get(i)[1] };
                    State.tapStatus = "mengetuk " + pts.size() + " titik bersamaan";
                } else {
                    if (next >= pts.size()) next = 0;
                    int[] p = pts.get(next);
                    which = new float[][] { { p[0], p[1] } };
                    State.tapStatus = "mengetuk A" + (next + 1) + (pts.size() > 1 ? " (bergantian)" : "");
                    next++;
                }
                boolean ok = submit(which, press, false);
                if (ok) State.tapCount++;
                long wait = every - (State.now() - start);
                if (!ok) wait = Math.max(wait, 200);
                if (wait > 0) Thread.sleep(wait);
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                CrashLog.note(this, "auto tap", e);
                try { Thread.sleep(300); } catch (InterruptedException ie) { break; }
            }
        }
    }

    // ================================================================== nyala / mati

    private void toggleHold() {
        if (State.holdOn) {
            State.setHold(false);
        } else {
            if (Prefs.holdPoints(Prefs.get(this)).isEmpty()) {
                toast("Belum ada titik tahan (H). Tekan \"Atur posisi\" lalu + H.");
                return;
            }
            State.setHold(true);
        }
        updatePanel();
    }

    private void toggleWalk() {
        if (State.walkOn) {
            State.setWalk(false);
        } else {
            if (Prefs.walk(Prefs.get(this)) == null) {
                toast("Joystick belum diatur. Tekan \"Atur posisi\" lalu + Joystick, taruh J dan J\u2192.");
                return;
            }
            State.setWalk(true);
        }
        updatePanel();
    }

    private void toggleTap() {
        if (State.tapOn) {
            State.setTap(false);
        } else {
            if (Prefs.points(Prefs.get(this), Prefs.TAP).isEmpty()) {
                toast("Belum ada titik tap (A). Tekan \"Atur posisi\" lalu + A.");
                return;
            }
            State.setTap(true);
        }
        updatePanel();
    }

    private void toggleEnter() {
        if (State.enterOn) {
            State.setEnter(false);
            updatePanel();
            return;
        }
        if (Prefs.get(this).getInt(Prefs.BOX_W, 0) < 10) {
            toast("Atur dulu kotak kuning di tempat tombol Enter Bunker muncul: \"Atur posisi\".");
            return;
        }
        if (Prefs.decode(Prefs.get(this).getString(Prefs.REF_ENTER, null)) == null) {
            toast("Simpan dulu contoh tombolnya: saat Enter Bunker terlihat di kotak kuning, tekan \"Simpan Enter\".");
            return;
        }
        if (!State.capturing) {
            // minta izin rekam layar di atas game, lalu Auto Enter Bunker menyala
            startActivity(new Intent(this, LaunchActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(LaunchActivity.EXTRA_START_ENTER, true));
            return;
        }
        State.setEnter(true);
        updatePanel();
    }

    /** Simpan contoh tombol yang sedang terlihat di kotak: 1 = Enter Bunker, 2 = Revive. */
    private void saveSample(int which) {
        if (Prefs.get(this).getInt(Prefs.BOX_W, 0) < 10) {
            toast("Atur dulu kotak kuning: \"Atur posisi\".");
            return;
        }
        CaptureService.sampleReq = which;
        State.wake();
        if (!State.capturing) {
            // rekam layar belum jalan: minta izin dulu, contoh diambil begitu rekaman mulai
            startActivity(new Intent(this, LaunchActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(LaunchActivity.EXTRA_CAPTURE, true));
        }
    }

    // ================================================================== pembantu tampilan

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    Point realSize() {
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

    private LinearLayout.LayoutParams fill(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private LinearLayout.LayoutParams weight(int leftDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(leftDp);
        return lp;
    }

    private LinearLayout.LayoutParams wrap(int leftDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(leftDp);
        return lp;
    }

    private static void setIf(TextView t, String s) {
        if (!s.contentEquals(t.getText())) t.setText(s);
    }

    private static void haptic(View v) {
        try { v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); } catch (Exception ignored) { }
    }

    void toast(String msg) {
        main.post(() -> Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_LONG).show());
    }

    /** Jaga jendela tetap utuh di dalam layar. */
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

    /** 0 = mati, 1 = jalan, 2 = menunggu / tidak bisa jalan. Urutan: hold, enter, tap, jalan. */
    private static int[] levels() {
        return new int[] {
                !State.holdOn ? 0 : (State.holdStatus.startsWith("menahan") ? 1 : 2),
                !State.enterOn ? 0 : (State.capturing ? 1 : 2),
                !State.tapOn ? 0 : (State.tapStatus.startsWith("mengetuk") ? 1 : 2),
                !State.walkOn ? 0 : (State.walkStatus.startsWith("berjalan") ? 1 : 2),
        };
    }

    private static int cardColor(int level) {
        return level == 1 ? CARD_ON : (level == 2 ? CARD_WAIT : CARD_OFF);
    }

    private static final String[] NAMES = { "Hold", "Enter", "Tap", "Jalan" };

    // ================================================================== panel

    private LinearLayout panel, timesBox;
    private WindowManager.LayoutParams panelLp;
    private TextView title, timesHead, insideChip, modeChip, lastLog;
    /** Kartu: 0 = hold, 1 = enter, 2 = tap, 3 = jalan. */
    private final LinearLayout[] cardBox = new LinearLayout[4];
    private final TextView[] cardTitle = new TextView[4], cardSt = new TextView[4];
    private final int[] shownLevel = { -1, -1, -1, -1 };
    private int shownInside = -1, shownMode = -1;
    /** Nilai ms yang tampil di panel, diperbarui kalau diubah dari aplikasi. */
    private final List<Object[]> adjusters = new ArrayList<>();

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

    /** Jarak minimal panel dari tepi atas / bawah layar. */
    private static final int PANEL_EDGE_DP = 8;

    /** Isi panel di bawah judul: tingginya dibatasi supaya seluruh panel muat di layar; sisanya digulir. */
    private final class PanelScroll extends ScrollView {
        private final View head;

        PanelScroll(View head) {
            super(TapService.this);
            this.head = head;
            setVerticalScrollBarEnabled(true);
            setScrollbarFadingEnabled(false);
            setVerticalFadingEdgeEnabled(true);
            setFadingEdgeLength(dp(14));
            setOverScrollMode(OVER_SCROLL_NEVER);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int pad = panel != null ? panel.getPaddingTop() + panel.getPaddingBottom() : 0;
            int cap = realSize().y - dp(PANEL_EDGE_DP) * 2 - head.getMeasuredHeight() - pad;
            if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED) {
                cap = Math.min(cap, MeasureSpec.getSize(heightSpec));
            }
            super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(Math.max(dp(96), cap), MeasureSpec.AT_MOST));
        }
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        // layar diputar: ukur ulang panel (batas tinggi ikut berubah) dan jaga semuanya tetap di dalam layar
        main.post(() -> {
            if (panel != null && !minimized && !panelHiddenForEdit) panel.requestLayout();
            if (mini != null) mini.post(() -> keepOnScreen(mini, lpMini));
        });
    }

    private Runnable toggleFor(int i) {
        switch (i) {
            case 0: return this::toggleHold;
            case 1: return this::toggleEnter;
            case 2: return this::toggleTap;
            default: return this::toggleWalk;
        }
    }

    public void showPanel() {
        main.post(() -> {
            if (wm == null) return;
            if (panel != null) {
                if (minimized) restorePanel();
                return;
            }
            buildPanel();
            SharedPreferences sp = Prefs.get(this);
            panelLp = overlayParams(sp.getInt(Prefs.PANEL_X, dp(12)), sp.getInt(Prefs.PANEL_Y, dp(40)),
                    dp(300), ViewGroup.LayoutParams.WRAP_CONTENT);
            makeDraggable(title, panel, panelLp, () -> { keepOnScreen(panel, panelLp); savePanelPos(); });
            try {
                wm.addView(panel, panelLp);
            } catch (Exception e) {
                panel = null;
                toast("Panel gagal ditampilkan: " + e.getMessage());
                return;
            }
            sp.edit().putBoolean(Prefs.PANEL_SHOWN, true).apply();
            panel.post(() -> keepOnScreen(panel, panelLp));
            main.post(refresher);
            if (sp.getBoolean(Prefs.PANEL_MIN, false)) minimizePanel();
        });
    }

    private LinearLayout card(int i) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(8), dp(6), dp(6), dp(6));
        c.setBackground(rounded(CARD_OFF, 10));
        TextView t = text(12, Color.WHITE, true);
        t.setText(NAMES[i]);
        t.setSingleLine(true);
        TextView s = text(9, 0xFFE0E0E0, false);
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        c.addView(t);
        c.addView(s, fill(2));
        cardBox[i] = c;
        cardTitle[i] = t;
        cardSt[i] = s;
        final Runnable act = toggleFor(i);
        c.setOnClickListener(v -> { haptic(v); act.run(); });
        return c;
    }

    /** Baris: nama, lalu  -  nilai  +  (langsung tersimpan). */
    private void adjustRow(LinearLayout parent, String label, String key, int def, int[] steps) {
        LinearLayout r = row();
        TextView l = text(11, TXT_SEC, false);
        l.setText(label);
        TextView minus = chip("\u2212", 14, BTN, Color.WHITE);
        minus.setMinWidth(dp(40));
        minus.setPadding(dp(8), dp(4), dp(8), dp(4));
        TextView plus = chip("+", 14, BTN, Color.WHITE);
        plus.setMinWidth(dp(40));
        plus.setPadding(dp(8), dp(4), dp(8), dp(4));
        TextView val = text(12, Color.WHITE, true);
        val.setGravity(Gravity.CENTER);
        val.setMinWidth(dp(66));
        View.OnClickListener step = v -> {
            haptic(v);
            SharedPreferences sp = Prefs.get(this);
            int cur = sp.getInt(key, def);
            int next = Prefs.step(steps, cur, v == plus ? 1 : -1);
            if (next == cur) return;
            sp.edit().putInt(key, next).apply();
            val.setText(next + " ms");
            State.log(label + ": " + next + " ms");
        };
        minus.setOnClickListener(step);
        plus.setOnClickListener(step);
        val.setText(Prefs.get(this).getInt(key, def) + " ms");
        r.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(minus, wrap(4));
        r.addView(val, wrap(0));
        r.addView(plus, wrap(0));
        parent.addView(r, fill(4));
        adjusters.add(new Object[] { val, key, def });
    }

    private void buildPanel() {
        Arrays.fill(shownLevel, -1);
        shownInside = -1;
        shownMode = -1;
        adjusters.clear();
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(10), dp(6), dp(10), dp(10));
        panel.setBackground(rounded(BG_PANEL, 14));

        LinearLayout head = row();
        title = text(12, TXT_SEC, false);
        title.setText("\u2630  PZAautomation");
        title.setPadding(dp(2), dp(8), dp(6), dp(8));
        TextView min = chip("\u2014", 13, BTN, Color.WHITE);
        min.setOnClickListener(v -> { haptic(v); minimizePanel(); });
        TextView close = chip("\u2715", 13, 0xFF5D2020, Color.WHITE);
        close.setOnClickListener(v -> {
            haptic(v);
            State.stopAll();
            stopService(new Intent(this, CaptureService.class));
            hidePanel();
            toast("Semua dihentikan dan panel ditutup.");
        });
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(min, wrap(0));
        head.addView(close, wrap(6));
        panel.addView(head);

        // isi panel bisa digulir dan tidak lebih tinggi dari layar, jadi bagian bawah tidak terpotong saat landscape
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        PanelScroll scroll = new PanelScroll(head);
        scroll.addView(body, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(scroll, fill(0));
        // ukuran panel berubah (layar diputar, "Atur waktu" dibuka / dilipat): geser supaya tetap utuh di layar
        panel.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (b - t != ob - ot || r - l != or - ol) v.post(() -> keepOnScreen(panel, panelLp));
        });

        LinearLayout cards1 = row();
        cards1.addView(card(0), weight(0));
        cards1.addView(card(3), weight(5));
        LinearLayout cards2 = row();
        cards2.addView(card(1), weight(0));
        cards2.addView(card(2), weight(5));
        body.addView(cards1, fill(2));
        body.addView(cards2, fill(5));

        // atur waktu (bisa dilipat supaya panel pendek)
        timesHead = chip("", 11, 0xFF262626, TXT_SEC);
        timesHead.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        timesHead.setOnClickListener(v -> {
            haptic(v);
            SharedPreferences sp = Prefs.get(this);
            boolean open = !sp.getBoolean(Prefs.PANEL_TIMES, true);
            sp.edit().putBoolean(Prefs.PANEL_TIMES, open).apply();
            applyTimesOpen(open);
            panel.post(() -> keepOnScreen(panel, panelLp));
        });
        body.addView(timesHead, fill(8));
        timesBox = new LinearLayout(this);
        timesBox.setOrientation(LinearLayout.VERTICAL);
        adjustRow(timesBox, "Enter: lama tap", Prefs.TAP_MS, Prefs.D_TAP_MS, Prefs.TAP_STEPS);
        adjustRow(timesBox, "Enter: ulang tiap", Prefs.RETRY_MS, Prefs.D_RETRY_MS, Prefs.RETRY_STEPS);
        adjustRow(timesBox, "Tap: tiap", Prefs.AT_EVERY, Prefs.D_AT_EVERY, Prefs.AT_EVERY_STEPS);
        adjustRow(timesBox, "Tap: lama tekan", Prefs.AT_PRESS, Prefs.D_AT_PRESS, Prefs.AT_PRESS_STEPS);
        modeChip = chip("", 11, BTN, Color.WHITE);
        modeChip.setOnClickListener(v -> {
            haptic(v);
            SharedPreferences sp = Prefs.get(this);
            boolean all = !sp.getBoolean(Prefs.AT_ALL, false);
            sp.edit().putBoolean(Prefs.AT_ALL, all).apply();
            State.log("Auto tap: " + (all ? "semua titik bersamaan" : "satu per satu"));
            updatePanel();
        });
        timesBox.addView(modeChip, fill(6));
        body.addView(timesBox, fill(0));
        applyTimesOpen(Prefs.get(this).getBoolean(Prefs.PANEL_TIMES, true));

        LinearLayout actions = row();
        TextView pos = chip("Atur posisi", 12, 0xFFFFD54F, 0xFF3E2C00);
        pos.setOnClickListener(v -> { haptic(v); startEdit(); });
        insideChip = chip("", 11, BTN, Color.WHITE);
        insideChip.setOnClickListener(v -> {
            haptic(v);
            SharedPreferences sp = Prefs.get(this);
            boolean now = !sp.getBoolean(Prefs.HOLD_INSIDE, true);
            sp.edit().putBoolean(Prefs.HOLD_INSIDE, now).apply();
            State.log("Tahan di dalam bunker: " + (now ? "ya" : "tidak"));
            updatePanel();
        });
        actions.addView(pos, weight(0));
        actions.addView(insideChip, weight(6));
        body.addView(actions, fill(8));

        LinearLayout samples = row();
        TextView sEnter = chip("Simpan Enter", 11, BTN, Color.WHITE);
        sEnter.setOnClickListener(v -> { haptic(v); saveSample(1); });
        TextView sRevive = chip("Simpan Revive", 11, BTN, Color.WHITE);
        sRevive.setOnClickListener(v -> { haptic(v); saveSample(2); });
        samples.addView(sEnter, weight(0));
        samples.addView(sRevive, weight(6));
        body.addView(samples, fill(6));

        lastLog = text(10, 0xFF8E8E8E, false);
        lastLog.setSingleLine(true);
        lastLog.setEllipsize(TextUtils.TruncateAt.END);
        body.addView(lastLog, fill(6));
    }

    private void applyTimesOpen(boolean open) {
        timesBox.setVisibility(open ? View.VISIBLE : View.GONE);
        timesHead.setText((open ? "\u25BE" : "\u25B8") + "  Atur waktu (ms)");
    }

    private void savePanelPos() {
        WindowManager.LayoutParams lp = minimized && lpMini != null ? lpMini : panelLp;
        if (lp == null) return;
        Prefs.get(this).edit().putInt(Prefs.PANEL_X, lp.x).putInt(Prefs.PANEL_Y, lp.y).apply();
    }

    public void hidePanel() {
        Prefs.get(this).edit().putBoolean(Prefs.PANEL_SHOWN, false).apply();
        main.post(this::removeAllOverlays);
    }

    private void removeAllOverlays() {
        hideMarkers();
        hideToolbar();
        removeMini();
        minimized = false;
        if (panel != null && wm != null && !panelHiddenForEdit) {
            try { wm.removeView(panel); } catch (Exception ignored) { }
        }
        panelHiddenForEdit = false;
        panel = null;
    }

    private void updatePanel() {
        if (panel == null) return;
        int[] lv = levels();
        if (minimized) {
            updateMini(lv);
            return;
        }
        if (panelHiddenForEdit) return;

        boolean[] on = { State.holdOn, State.enterOn, State.tapOn, State.walkOn };
        for (int i = 0; i < 4; i++) {
            if (lv[i] != shownLevel[i]) {
                shownLevel[i] = lv[i];
                cardBox[i].setBackground(rounded(cardColor(lv[i]), 10));
            }
            setIf(cardTitle[i], NAMES[i] + "  " + (on[i] ? "ON" : "OFF"));
        }
        setIf(cardSt[0], State.holdOn ? State.holdStatus : "ketuk: nyala");
        String es;
        if (!State.enterOn) es = "ketuk: nyala";
        else if (!State.capturing) es = "menunggu izin rekam";
        else es = State.enterStatus + " (" + State.enterTaps + "x)";
        setIf(cardSt[1], es);
        setIf(cardSt[2], State.tapOn ? State.tapStatus + " (" + State.tapCount + "x)" : "ketuk: nyala");
        setIf(cardSt[3], State.walkOn ? State.walkStatus : "ketuk: nyala");

        SharedPreferences sp = Prefs.get(this);
        int inside = sp.getBoolean(Prefs.HOLD_INSIDE, true) ? 1 : 0;
        if (inside != shownInside) {
            shownInside = inside;
            insideChip.setText(inside == 1 ? "Hold di bunker: YA" : "Hold di bunker: TIDAK");
            insideChip.setBackground(rounded(inside == 1 ? BTN_GREEN : BTN, 8));
        }
        int mode = sp.getBoolean(Prefs.AT_ALL, false) ? 1 : 0;
        if (mode != shownMode) {
            shownMode = mode;
            modeChip.setText(mode == 1 ? "Tap: semua titik BERSAMAAN" : "Tap: titik SATU PER SATU (A1, A2, ...)");
        }
        for (Object[] a : adjusters) {
            setIf((TextView) a[0], sp.getInt((String) a[1], (Integer) a[2]) + " ms");
        }
        String l = State.logTail(1);
        setIf(lastLog, l.isEmpty() ? "-" : l);
    }

    // ================================================================== bar kecil (panel diperkecil)

    private LinearLayout mini;
    private WindowManager.LayoutParams lpMini;
    private final TextView[] miniBtn = new TextView[4];
    private final int[] miniShown = { -1, -1, -1, -1 };
    private boolean minimized = false;

    /**
     * Bar kecil: [⠇ geser] [Hold] [Jalan] [Enter] [Tap] [⤢ buka panel].
     * Ketuk tombolnya = nyala / mati. Warna: hijau = jalan, oranye = menunggu, abu-abu = mati.
     */
    private void minimizePanel() {
        if (panel == null || minimized) return;
        if (markersVisible) endEdit();
        try { wm.removeView(panel); } catch (Exception ignored) { }
        minimized = true;
        Prefs.get(this).edit().putBoolean(Prefs.PANEL_MIN, true).apply();

        mini = row();
        mini.setPadding(dp(4), dp(4), dp(4), dp(4));
        mini.setBackground(rounded(BG_PANEL, 18));
        TextView grip = chip("\u2807", 15, 0x00000000, TXT_SEC);
        grip.setPadding(dp(6), dp(6), dp(6), dp(6));
        mini.addView(grip);
        int[] order = { 0, 3, 1, 2 };
        for (int j = 0; j < 4; j++) {
            int i = order[j];
            TextView b = chip(NAMES[i], 12, CARD_OFF, Color.WHITE);
            b.setPadding(dp(9), dp(6), dp(9), dp(6));
            final Runnable act = toggleFor(i);
            b.setOnClickListener(v -> { haptic(v); act.run(); });
            miniBtn[i] = b;
            mini.addView(b, wrap(j == 0 ? 2 : 4));
        }
        TextView open = chip("\u2922", 14, BTN, Color.WHITE);
        open.setPadding(dp(9), dp(5), dp(9), dp(5));
        open.setOnClickListener(v -> { haptic(v); restorePanel(); });
        mini.addView(open, wrap(4));
        Arrays.fill(miniShown, -1);

        lpMini = overlayParams(panelLp.x, panelLp.y, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        makeDraggable(grip, mini, lpMini, () -> { keepOnScreen(mini, lpMini); savePanelPos(); });
        try {
            wm.addView(mini, lpMini);
        } catch (Exception e) {
            mini = null;
            minimized = false;
            try { wm.addView(panel, panelLp); } catch (Exception ignored) { }
            return;
        }
        mini.post(() -> keepOnScreen(mini, lpMini));
        updateMini(levels());
    }

    private void updateMini(int[] lv) {
        if (mini == null) return;
        for (int i = 0; i < 4; i++) {
            if (lv[i] == miniShown[i]) continue;
            miniShown[i] = lv[i];
            miniBtn[i].setBackground(rounded(lv[i] == 1 ? BTN_GREEN : (lv[i] == 2 ? 0xFFB26A00 : CARD_OFF), 12));
            miniBtn[i].setTextColor(lv[i] == 0 ? 0xFF9E9E9E : Color.WHITE);
        }
    }

    private void restorePanel() {
        if (!minimized) return;
        if (mini != null && lpMini != null) {
            panelLp.x = lpMini.x;
            panelLp.y = lpMini.y;
        }
        removeMini();
        minimized = false;
        Prefs.get(this).edit().putBoolean(Prefs.PANEL_MIN, false).apply();
        savePanelPos();
        try { wm.addView(panel, panelLp); } catch (Exception ignored) { }
        panel.post(() -> keepOnScreen(panel, panelLp));
        Arrays.fill(shownLevel, -1);
        shownInside = -1;
        shownMode = -1;
        updatePanel();
    }

    private void removeMini() {
        if (mini != null && wm != null) {
            try { wm.removeView(mini); } catch (Exception ignored) { }
        }
        mini = null;
    }

    // ================================================================== atur posisi

    private static final class Marker {
        final TextView v;
        final WindowManager.LayoutParams lp;
        final String kind;
        final int idx;
        /** Baru (belum pernah disimpan) atau sudah digeser: hanya ini yang disimpan. */
        boolean dirty;

        Marker(TextView v, WindowManager.LayoutParams lp, String kind, int idx) {
            this.v = v;
            this.lp = lp;
            this.kind = kind;
            this.idx = idx;
        }
    }

    private final List<Marker> markers = new ArrayList<>();
    private FrameLayout box;
    private WindowManager.LayoutParams boxLp;
    private boolean markersVisible = false, panelHiddenForEdit = false;
    private LinearLayout toolbar;
    private TextView tbHold, tbTap, tbWalk;

    private void startEdit() {
        if (markersVisible) return;
        State.stopAll(); // jangan mengetuk saat sedang mengatur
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
        Arrays.fill(shownLevel, -1);
        shownInside = -1;
        shownMode = -1;
        toast("Posisi disimpan");
        updatePanel();
    }

    private TextView countRow(LinearLayout parent, String label, String kind) {
        LinearLayout r = row();
        TextView l = text(11, TXT_SEC, false);
        l.setText(label);
        l.setMinWidth(dp(110));
        TextView minus = chip("\u2212", 13, BTN, Color.WHITE);
        minus.setMinWidth(dp(40));
        minus.setOnClickListener(v -> { haptic(v); stepCount(kind, -1); });
        TextView val = text(12, Color.WHITE, true);
        val.setGravity(Gravity.CENTER);
        val.setMinWidth(dp(36));
        TextView plus = chip("+", 13, BTN, Color.WHITE);
        plus.setMinWidth(dp(40));
        plus.setOnClickListener(v -> { haptic(v); stepCount(kind, 1); });
        r.addView(l);
        r.addView(minus, wrap(4));
        r.addView(val, wrap(0));
        r.addView(plus, wrap(0));
        parent.addView(r, fill(4));
        return val;
    }

    private void showToolbar() {
        if (toolbar != null) return;
        toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.VERTICAL);
        toolbar.setPadding(dp(10), dp(6), dp(10), dp(8));
        toolbar.setBackground(rounded(BG_PANEL, 12));

        LinearLayout r1 = row();
        TextView tt = text(12, Color.WHITE, true);
        tt.setText("\u2630  Atur posisi");
        tt.setPadding(0, dp(6), dp(10), dp(6));
        TextView done = chip("Selesai", 12, BTN_GREEN, Color.WHITE);
        done.setOnClickListener(v -> { haptic(v); endEdit(); });
        r1.addView(tt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r1.addView(done, wrap(10));
        toolbar.addView(r1);

        tbHold = countRow(toolbar, "Titik tahan (H)", Prefs.HOLD);
        tbTap = countRow(toolbar, "Titik tap (A)", Prefs.TAP);
        tbWalk = countRow(toolbar, "Joystick (J)", Prefs.WALK);

        TextView legend = text(10, TXT_SEC, false);
        legend.setText("H (ungu) = ditahan.  A (biru) = diketuk Auto tap.\n"
                + "J (hijau tua) = tempat jempol mendarat di joystick, J\u2192 = arah jalan\n"
                + "(makin jauh dari J = makin cepat).\n"
                + "Kotak kuning: taruh di tempat tombol Enter Bunker muncul,\n"
                + "tarik sudut kanan-bawah untuk ubah ukuran.");
        toolbar.addView(legend, fill(4));

        WindowManager.LayoutParams lp = overlayParams(0, dp(8), ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        makeDraggable(tt, toolbar, lp, null);
        try {
            wm.addView(toolbar, lp);
        } catch (Exception e) {
            toolbar = null;
            return;
        }
        updateToolbar();
    }

    private void updateToolbar() {
        if (toolbar == null) return;
        SharedPreferences sp = Prefs.get(this);
        tbHold.setText(String.valueOf(Prefs.count(sp, Prefs.HOLD)));
        tbTap.setText(String.valueOf(Prefs.count(sp, Prefs.TAP)));
        tbWalk.setText(Prefs.count(sp, Prefs.WALK) > 0 ? "ada" : "0");
    }

    private void hideToolbar() {
        if (toolbar != null && wm != null) {
            try { wm.removeView(toolbar); } catch (Exception ignored) { }
        }
        toolbar = null;
    }

    private void stepCount(String kind, int dir) {
        SharedPreferences sp = Prefs.get(this);
        int before = Prefs.count(sp, kind);
        int after = Math.max(0, Math.min(Prefs.max(kind), before + dir));
        if (after == before) {
            toast(dir > 0 ? "Maksimal " + Prefs.max(kind) + "." : "Sudah 0 (fitur ini tidak dipakai).");
            return;
        }
        hideMarkers();
        sp.edit().putInt(Prefs.countKey(kind), after).apply();
        showMarkers();
        // toolbar tetap di atas penanda
        hideToolbar();
        showToolbar();
    }

    private TextView makeMarker(String label, int color, float sp) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(Color.WHITE);
        t.setTextSize(sp);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        d.setStroke(dp(3), Color.WHITE);
        t.setBackground(d);
        return t;
    }

    private void addMarker(SharedPreferences sp, String kind, int idx, String label, int color, int defX, int defY, int size) {
        TextView m = makeMarker(label, color, label.length() > 2 ? 13 : 15);
        Point real = realSize();
        // posisi tersimpan yang di luar layar (mis. layar diputar) ditarik ke tepi supaya selalu terlihat
        int x = Math.max(0, Math.min(real.x - size, sp.getInt(Prefs.pk(kind, "mx", idx), defX)));
        int y = Math.max(0, Math.min(real.y - size, sp.getInt(Prefs.pk(kind, "my", idx), defY)));
        WindowManager.LayoutParams lp = overlayParams(x, y, size, size);
        Marker mk = new Marker(m, lp, kind, idx);
        mk.dirty = !sp.contains(Prefs.pk(kind, "mx", idx));
        makeDraggable(m, m, lp, () -> { mk.dirty = true; saveMarker(mk); });
        try {
            wm.addView(m, lp);
            markers.add(mk);
        } catch (Exception ignored) { }
    }

    private void showMarkers() {
        if (markersVisible || wm == null) return;
        SharedPreferences sp = Prefs.get(this);
        Point real = realSize();
        showBox(sp, real.x, real.y);
        int size = dp(50);
        for (int i = 0; i < Prefs.count(sp, Prefs.HOLD); i++) {
            addMarker(sp, Prefs.HOLD, i, "H" + (i + 1), HOLD_COLOR,
                    real.x / 4 + i * (size + dp(10)), real.y / 2, size);
        }
        for (int i = 0; i < Prefs.count(sp, Prefs.TAP); i++) {
            addMarker(sp, Prefs.TAP, i, "A" + (i + 1), TAP_COLOR,
                    real.x / 4 + i * (size + dp(10)), real.y / 2 + size + dp(16), size);
        }
        if (Prefs.count(sp, Prefs.WALK) > 0) {
            int jx = real.x / 6, jy = real.y * 2 / 3;
            addMarker(sp, Prefs.WALK, 0, "J", WALK_COLOR, jx, jy, size);
            addMarker(sp, Prefs.WALK, 1, "J\u2192", 0xCC26A69A, jx, jy - dp(80), size);
        }
        markersVisible = true;
        // titik baru langsung disimpan di posisi awalnya
        for (Marker mk : markers) mk.v.post(() -> saveMarker(mk));
    }

    private void hideMarkers() {
        for (Marker mk : markers) {
            saveMarker(mk);
            try { wm.removeView(mk.v); } catch (Exception ignored) { }
        }
        markers.clear();
        if (box != null) {
            saveBox();
            try { wm.removeView(box); } catch (Exception ignored) { }
            box = null;
        }
        markersVisible = false;
    }

    private void saveMarker(Marker mk) {
        View m = mk.v;
        if (!mk.dirty || m == null || m.getWidth() == 0) return;
        int[] loc = new int[2];
        m.getLocationOnScreen(loc);
        Prefs.get(this).edit()
                .putInt(Prefs.pk(mk.kind, "x", mk.idx), loc[0] + m.getWidth() / 2)
                .putInt(Prefs.pk(mk.kind, "y", mk.idx), loc[1] + m.getHeight() / 2)
                .putInt(Prefs.pk(mk.kind, "mx", mk.idx), mk.lp.x)
                .putInt(Prefs.pk(mk.kind, "my", mk.idx), mk.lp.y)
                .apply();
    }

    private void showBox(SharedPreferences sp, int screenW, int screenH) {
        box = new FrameLayout(this);
        GradientDrawable d = new GradientDrawable();
        d.setColor(0x22FFEB3B);
        d.setStroke(dp(3), BOX_COLOR);
        box.setBackground(d);
        TextView lbl = text(11, Color.BLACK, true);
        lbl.setText(" Tombol Enter Bunker ");
        lbl.setBackgroundColor(BOX_COLOR);
        box.addView(lbl, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START));
        TextView handle = text(14, Color.BLACK, true);
        handle.setText("\u2198");
        handle.setGravity(Gravity.CENTER);
        handle.setBackgroundColor(BOX_COLOR);
        int hs = dp(34);
        box.addView(handle, new FrameLayout.LayoutParams(hs, hs, Gravity.BOTTOM | Gravity.END));

        boolean same = sp.getInt(Prefs.BOX_SW, -1) == screenW && sp.getInt(Prefs.BOX_SH, -1) == screenH;
        int w = same ? sp.getInt(Prefs.BOX_W, 0) : 0, h = same ? sp.getInt(Prefs.BOX_H, 0) : 0;
        if (w < dp(60) || h < dp(30)) {
            // bawaan: bawah tengah layar (tempat tombol Enter Bunker biasanya muncul)
            w = screenW / 4;
            h = screenH / 8;
            boxLp = overlayParams((screenW - w) / 2, screenH * 3 / 4 - h / 2, w, h);
        } else {
            boxLp = overlayParams(sp.getInt(Prefs.BOX_MX, 0), sp.getInt(Prefs.BOX_MY, 0), w, h);
        }
        final WindowManager.LayoutParams lp = boxLp;
        final FrameLayout bx = box;
        makeDraggable(bx, bx, lp, this::saveBox);
        final int minW = dp(60), minH = dp(30);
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
                        try { wm.updateViewLayout(bx, lp); } catch (Exception ignored) { }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        bx.post(TapService.this::saveBox);
                        return true;
                    default:
                        return false;
                }
            }
        });
        try {
            wm.addView(bx, lp);
            bx.post(this::saveBox); // kotak bawaan juga langsung tersimpan
        } catch (Exception e) {
            box = null;
        }
    }

    private void saveBox() {
        if (box == null || box.getWidth() == 0) return;
        int[] loc = new int[2];
        box.getLocationOnScreen(loc);
        Point real = realSize();
        Prefs.get(this).edit()
                .putInt(Prefs.BOX_X, loc[0])
                .putInt(Prefs.BOX_Y, loc[1])
                .putInt(Prefs.BOX_W, box.getWidth())
                .putInt(Prefs.BOX_H, box.getHeight())
                .putInt(Prefs.BOX_MX, boxLp.x)
                .putInt(Prefs.BOX_MY, boxLp.y)
                .putInt(Prefs.BOX_SW, real.x)
                .putInt(Prefs.BOX_SH, real.y)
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
