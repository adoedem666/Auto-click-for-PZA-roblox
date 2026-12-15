package com.pzaautomation;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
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
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Layanan Aksesibilitas PZAautomation:
 * - mesin ketuk: jari yang DITAHAN (Auto hold) dan KETUKAN (Enter Bunker) berjalan bersamaan,
 * - panel melayang (2 saklar + atur lama tap / ulang), bar titik saat diperkecil,
 * - mode atur posisi: titik tahan H1..H5 dan kotak tempat tombol Enter Bunker muncul.
 */
public class TapService extends AccessibilityService {

    public static volatile TapService instance;

    private static final long HOLD_SEG = 100;          // panjang satu potongan jari ditahan (ms); ketukan menunggu paling lama segini
    private static final long HOLD_BACKOFF_MS = 2000;   // tahanan terpotong: tunggu sebelum menahan lagi

    // warna
    private static final int BG_PANEL = 0xF2161616, BTN = 0xFF3A3A3A, BTN_GREEN = 0xFF2E7D32;
    private static final int CARD_OFF = 0xFF2A2A2A, CARD_ON = 0xFF1E5E2A, CARD_WAIT = 0xFF7A4508;
    private static final int TXT_SEC = 0xFFB0B0B0;
    private static final int DOT_ON = 0xFF66BB6A, DOT_WAIT = 0xFFFFA726, DOT_OFF = 0xFF757575;
    private static final int HOLD_COLOR = 0xCC8E24AA, BOX_COLOR = 0xFFFFEB3B;

    private WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean alive = false;
    private Thread holdThread, gestureThread;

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
        main.post(this::removeAllOverlays);
    }

    // ================================================================== mesin ketuk

    private static final class TapReq {
        final float x, y;
        final long dur;
        final CountDownLatch done = new CountDownLatch(1);
        volatile boolean ok;

        TapReq(float x, float y, long dur) {
            this.x = x;
            this.y = y;
            this.dur = dur;
        }

        void finish(boolean r) {
            ok = r;
            done.countDown();
        }
    }

    private final LinkedBlockingQueue<TapReq> tapQ = new LinkedBlockingQueue<>();
    /** Titik yang sedang ingin ditahan (null = tidak ada). */
    private volatile int[][] holdWant = null;
    private volatile long holdBackoffUntil = 0;

    /** Ketuk satu titik. Dipanggil dari thread latar; menunggu sampai selesai. */
    public boolean tap(int x, int y, long durationMs) {
        if (!alive || x < 0 || y < 0) return false;
        long dur = Math.max(1, durationMs);
        TapReq r = new TapReq(x, y, dur);
        tapQ.add(r);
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

    private static boolean samePts(int[][] a, int[][] b) {
        if (a == null || b == null) return a == b;
        if (a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) if (a[i][0] != b[i][0] || a[i][1] != b[i][1]) return false;
        return true;
    }

    /** 1 = selesai, 0 = terpotong, -1 = gagal dikirim. */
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
     * Android membatalkan gerakan yang sedang berjalan setiap kali gerakan baru dikirim.
     * Jadi jari yang ditahan diteruskan potongan demi potongan, dan ketukan ikut dalam potongan yang sama
     * sebagai jari kedua. Dengan begitu tahanan tidak lepas saat Enter Bunker diketuk.
     */
    private void gestureLoop() {
        GestureDescription.StrokeDescription[] cont = null;
        int[][] contPts = null;
        int maxStrokes = Math.max(2, GestureDescription.getMaxStrokeCount());
        while (alive) {
            try {
                int[][] want = holdWant;
                if (want != null && State.now() < holdBackoffUntil) want = null;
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
                TapReq tap = want == null ? tapQ.poll(100, TimeUnit.MILLISECONDS) : tapQ.poll();
                if (want == null && tap == null) continue;

                int holdN = want == null ? 0 : want.length;
                long seg = holdN > 0 ? HOLD_SEG : 1;
                if (tap != null) seg = Math.max(seg, tap.dur);

                GestureDescription.Builder b = new GestureDescription.Builder();
                GestureDescription.StrokeDescription[] next = holdN > 0 ? new GestureDescription.StrokeDescription[holdN] : null;
                for (int i = 0; i < holdN; i++) {
                    Path p = pathAt(want[i][0], want[i][1]);
                    next[i] = cont != null
                            ? cont[i].continueStroke(p, 0, seg, true)
                            : new GestureDescription.StrokeDescription(p, 0, seg, true);
                    b.addStroke(next[i]);
                }
                if (tap != null) b.addStroke(new GestureDescription.StrokeDescription(pathAt(tap.x, tap.y), 0, tap.dur));

                int r = dispatchWait(b.build(), seg + 1500);
                if (r == 1) {
                    cont = next;
                    contPts = want;
                    if (tap != null) tap.finish(true);
                } else {
                    cont = null;
                    contPts = null;
                    if (tap != null) tap.finish(false);
                    if (holdN > 0 && r == 0) holdBackoffUntil = State.now() + HOLD_BACKOFF_MS;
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

    // ================================================================== auto hold

    private void holdLoop() {
        while (alive) {
            try {
                int[][] want = null;
                if (State.holdOn) {
                    SharedPreferences sp = Prefs.get(this);
                    List<int[]> pts = Prefs.holdPoints(sp);
                    boolean keepInside = sp.getBoolean(Prefs.HOLD_INSIDE, true);
                    if (pts.isEmpty()) {
                        State.holdStatus = "belum ada titik tahan";
                    } else if (!keepInside && State.inside) {
                        State.holdStatus = "dilepas (di dalam bunker)";
                    } else if (State.now() < holdBackoffUntil) {
                        State.holdStatus = "terpotong, menahan lagi sebentar lagi";
                        want = pts.toArray(new int[0][]);
                    } else {
                        State.holdStatus = "menahan " + pts.size() + " titik";
                        want = pts.toArray(new int[0][]);
                    }
                }
                holdWant = want;
                Thread.sleep(State.holdOn ? 100 : 250);
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                CrashLog.note(this, "auto hold", e);
                try { Thread.sleep(300); } catch (InterruptedException ie) { break; }
            }
        }
        holdWant = null;
    }

    // ================================================================== nyala / mati

    private void toggleHold() {
        if (State.holdOn) {
            State.setHold(false);
        } else {
            if (Prefs.holdPoints(Prefs.get(this)).isEmpty()) {
                toast("Belum ada titik tahan. Tekan \"Atur posisi\" lalu + titik.");
                return;
            }
            State.setHold(true);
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

    /** 0 = mati, 1 = jalan, 2 = menunggu / tidak bisa jalan. */
    private static int holdLevel() {
        if (!State.holdOn) return 0;
        return State.holdStatus.startsWith("menahan") ? 1 : 2;
    }

    private static int enterLevel() {
        if (!State.enterOn) return 0;
        return State.capturing ? 1 : 2;
    }

    // ================================================================== panel

    private LinearLayout panel;
    private WindowManager.LayoutParams panelLp;
    private TextView title, holdCard, enterCard, holdSt, enterSt, tapVal, retryVal, insideChip, lastLog;
    private LinearLayout holdBox, enterBox;
    private int shownHold = -1, shownEnter = -1, shownInside = -1;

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
            SharedPreferences sp = Prefs.get(this);
            panelLp = overlayParams(sp.getInt(Prefs.PANEL_X, dp(12)), sp.getInt(Prefs.PANEL_Y, dp(40)),
                    dp(290), ViewGroup.LayoutParams.WRAP_CONTENT);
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

    private LinearLayout card(String name, TextView[] outTitle, TextView[] outStatus) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(10), dp(8), dp(8), dp(8));
        c.setBackground(rounded(CARD_OFF, 10));
        TextView t = text(13, Color.WHITE, true);
        t.setText(name);
        t.setSingleLine(true);
        TextView s = text(10, 0xFFE0E0E0, false);
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        c.addView(t);
        c.addView(s, fill(3));
        outTitle[0] = t;
        outStatus[0] = s;
        return c;
    }

    /** Baris: nama, lalu  -  nilai  +  (langsung tersimpan). */
    private TextView adjustRow(LinearLayout parent, String label, String key, int def, int[] steps) {
        LinearLayout r = row();
        TextView l = text(12, TXT_SEC, false);
        l.setText(label);
        TextView minus = chip("−", 15, BTN, Color.WHITE);
        minus.setMinWidth(dp(44));
        TextView plus = chip("+", 15, BTN, Color.WHITE);
        plus.setMinWidth(dp(44));
        TextView val = text(13, Color.WHITE, true);
        val.setGravity(Gravity.CENTER);
        val.setMinWidth(dp(70));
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
        parent.addView(r, fill(6));
        return val;
    }

    private void buildPanel() {
        shownHold = -1;
        shownEnter = -1;
        shownInside = -1;
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(10), dp(6), dp(10), dp(10));
        panel.setBackground(rounded(BG_PANEL, 14));

        LinearLayout head = row();
        title = text(12, TXT_SEC, false);
        title.setText("☰  PZAautomation");
        title.setPadding(dp(2), dp(8), dp(6), dp(8));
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
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(min, wrap(0));
        head.addView(close, wrap(6));

        LinearLayout cards = row();
        TextView[] t = new TextView[1], s = new TextView[1];
        holdBox = card("Auto hold", t, s);
        holdCard = t[0];
        holdSt = s[0];
        enterBox = card("Enter Bunker", t, s);
        enterCard = t[0];
        enterSt = s[0];
        holdBox.setOnClickListener(v -> { haptic(v); toggleHold(); });
        enterBox.setOnClickListener(v -> { haptic(v); toggleEnter(); });
        cards.addView(holdBox, weight(0));
        cards.addView(enterBox, weight(6));

        panel.addView(head);
        panel.addView(cards, fill(2));
        tapVal = adjustRow(panel, "Lama tap", Prefs.TAP_MS, Prefs.D_TAP_MS, Prefs.TAP_STEPS);
        retryVal = adjustRow(panel, "Ulang tiap", Prefs.RETRY_MS, Prefs.D_RETRY_MS, Prefs.RETRY_STEPS);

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
        panel.addView(actions, fill(8));

        LinearLayout samples = row();
        TextView sEnter = chip("Simpan Enter", 11, BTN, Color.WHITE);
        sEnter.setOnClickListener(v -> { haptic(v); saveSample(1); });
        TextView sRevive = chip("Simpan Revive", 11, BTN, Color.WHITE);
        sRevive.setOnClickListener(v -> { haptic(v); saveSample(2); });
        samples.addView(sEnter, weight(0));
        samples.addView(sRevive, weight(6));
        panel.addView(samples, fill(6));

        lastLog = text(10, 0xFF8E8E8E, false);
        lastLog.setSingleLine(true);
        lastLog.setEllipsize(TextUtils.TruncateAt.END);
        panel.addView(lastLog, fill(6));
    }

    private void savePanelPos() {
        WindowManager.LayoutParams lp = minimized && lpI != null ? lpI : panelLp;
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
        removeIndicator();
        minimized = false;
        if (panel != null && wm != null && !panelHiddenForEdit) {
            try { wm.removeView(panel); } catch (Exception ignored) { }
        }
        panelHiddenForEdit = false;
        panel = null;
    }

    private static int cardColor(int level) {
        return level == 1 ? CARD_ON : (level == 2 ? CARD_WAIT : CARD_OFF);
    }

    private int indicatorSig = -1;

    private void updatePanel() {
        if (panel == null) return;
        int hl = holdLevel(), el = enterLevel();
        int sig = hl * 3 + el;
        if (indicator != null && sig != indicatorSig) {
            indicatorSig = sig;
            indicator.invalidate();
        }
        if (minimized || panelHiddenForEdit) return;

        if (hl != shownHold) {
            shownHold = hl;
            holdBox.setBackground(rounded(cardColor(hl), 10));
            holdCard.setText("Auto hold  " + (State.holdOn ? "ON" : "OFF"));
        }
        if (el != shownEnter) {
            shownEnter = el;
            enterBox.setBackground(rounded(cardColor(el), 10));
        }
        setIf(enterCard, "Enter Bunker  " + (State.enterOn ? "ON" : "OFF"));
        setIf(holdSt, State.holdOn ? State.holdStatus : "ketuk untuk nyala");
        String es;
        if (!State.enterOn) es = "ketuk untuk nyala";
        else if (!State.capturing) es = "menunggu izin rekam layar";
        else es = State.enterStatus + "  (" + State.enterTaps + "x)";
        setIf(enterSt, es);

        int inside = Prefs.get(this).getBoolean(Prefs.HOLD_INSIDE, true) ? 1 : 0;
        if (inside != shownInside) {
            shownInside = inside;
            insideChip.setText(inside == 1 ? "Tahan di bunker: YA" : "Tahan di bunker: TIDAK");
            insideChip.setBackground(rounded(inside == 1 ? BTN_GREEN : BTN, 8));
        }
        SharedPreferences sp = Prefs.get(this);
        setIf(tapVal, sp.getInt(Prefs.TAP_MS, Prefs.D_TAP_MS) + " ms");
        setIf(retryVal, sp.getInt(Prefs.RETRY_MS, Prefs.D_RETRY_MS) + " ms");
        String l = State.logTail(1);
        setIf(lastLog, l.isEmpty() ? "-" : l);
    }

    // ================================================================== bar titik (panel diperkecil)

    private IndicatorView indicator;
    private WindowManager.LayoutParams lpI;
    private boolean minimized = false;

    /** Bar kecil: titik hijau = jalan, oranye = menunggu, abu-abu = mati. Ketuk = buka panel. */
    private final class IndicatorView extends View {
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final String[] names = { "Hold", "Enter" };

        IndicatorView(Context c) {
            super(c);
            bg.setColor(BG_PANEL);
            txt.setTextSize(dp(12));
            txt.setTypeface(Typeface.DEFAULT_BOLD);
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            float w = dp(12);
            for (String n : names) w += dp(15) + txt.measureText(n) + dp(10);
            setMeasuredDimension(Math.round(w), dp(32));
        }

        @Override
        protected void onDraw(Canvas c) {
            rect.set(0, 0, getWidth(), getHeight());
            c.drawRoundRect(rect, dp(16), dp(16), bg);
            float x = dp(12), cy = getHeight() / 2f;
            int[] lv = { holdLevel(), enterLevel() };
            for (int i = 0; i < 2; i++) {
                dot.setColor(lv[i] == 1 ? DOT_ON : (lv[i] == 2 ? DOT_WAIT : DOT_OFF));
                c.drawCircle(x + dp(5), cy, dp(5), dot);
                x += dp(15);
                txt.setColor(lv[i] == 0 ? 0xFF9E9E9E : Color.WHITE);
                c.drawText(names[i], x, cy - (txt.descent() + txt.ascent()) / 2, txt);
                x += txt.measureText(names[i]) + dp(10);
            }
        }
    }

    private void minimizePanel() {
        if (panel == null || minimized) return;
        if (markersVisible) endEdit();
        try { wm.removeView(panel); } catch (Exception ignored) { }
        minimized = true;
        Prefs.get(this).edit().putBoolean(Prefs.PANEL_MIN, true).apply();
        indicator = new IndicatorView(this);
        indicatorSig = -1;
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
                        if (Math.abs(dx) > slop || Math.abs(dy) > slop) moved = true;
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
                            restorePanel();
                        }
                        return true;
                    default:
                        return true;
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
        removeIndicator();
        minimized = false;
        Prefs.get(this).edit().putBoolean(Prefs.PANEL_MIN, false).apply();
        savePanelPos();
        try { wm.addView(panel, panelLp); } catch (Exception ignored) { }
        panel.post(() -> keepOnScreen(panel, panelLp));
        shownHold = -1;
        shownEnter = -1;
        shownInside = -1;
        updatePanel();
    }

    private void removeIndicator() {
        if (indicator != null && wm != null) {
            try { wm.removeView(indicator); } catch (Exception ignored) { }
        }
        indicator = null;
    }

    // ================================================================== atur posisi

    private final List<TextView> markers = new ArrayList<>();
    private final List<WindowManager.LayoutParams> markerLps = new ArrayList<>();
    private FrameLayout box;
    private WindowManager.LayoutParams boxLp;
    private boolean markersVisible = false, panelHiddenForEdit = false;
    private LinearLayout toolbar;
    private TextView tbCount;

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
        shownHold = -1;
        shownEnter = -1;
        shownInside = -1;
        toast("Posisi disimpan");
        updatePanel();
    }

    private void showToolbar() {
        if (toolbar != null) return;
        toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.VERTICAL);
        toolbar.setPadding(dp(10), dp(6), dp(10), dp(8));
        toolbar.setBackground(rounded(BG_PANEL, 12));

        LinearLayout r1 = row();
        TextView tt = text(12, Color.WHITE, true);
        tt.setText("☰  Atur posisi");
        tt.setPadding(0, dp(6), dp(10), dp(6));
        TextView minus = chip("− titik", 12, BTN, Color.WHITE);
        minus.setOnClickListener(v -> { haptic(v); stepHoldCount(-1); });
        tbCount = text(12, Color.WHITE, true);
        tbCount.setGravity(Gravity.CENTER);
        tbCount.setMinWidth(dp(40));
        TextView plus = chip("+ titik", 12, BTN, Color.WHITE);
        plus.setOnClickListener(v -> { haptic(v); stepHoldCount(1); });
        TextView done = chip("Selesai", 12, BTN_GREEN, Color.WHITE);
        done.setOnClickListener(v -> { haptic(v); endEdit(); });
        r1.addView(tt);
        r1.addView(minus, wrap(0));
        r1.addView(tbCount, wrap(2));
        r1.addView(plus, wrap(2));
        r1.addView(done, wrap(10));

        TextView legend = text(10, TXT_SEC, false);
        legend.setText("H = titik yang ditahan (Auto hold).  Kotak kuning: taruh di tempat tombol Enter Bunker muncul,\n"
                + "tarik sudut kanan-bawah untuk ubah ukuran. Kotak boleh lebih besar sedikit dari tombolnya.");
        toolbar.addView(r1);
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
        tbCount.setText("H: " + Prefs.holdCount(Prefs.get(this)));
    }

    private void hideToolbar() {
        if (toolbar != null && wm != null) {
            try { wm.removeView(toolbar); } catch (Exception ignored) { }
        }
        toolbar = null;
    }

    private void stepHoldCount(int dir) {
        SharedPreferences sp = Prefs.get(this);
        int before = Prefs.holdCount(sp);
        int after = Math.max(0, Math.min(Prefs.MAX_HOLD, before + dir));
        if (after == before) {
            toast(dir > 0 ? "Maksimal " + Prefs.MAX_HOLD + " titik tahan." : "Tidak ada titik tahan (Auto hold tidak dipakai).");
            return;
        }
        hideMarkers();
        sp.edit().putInt(Prefs.HOLD_COUNT, after).apply();
        showMarkers();
        // toolbar tetap di atas penanda
        hideToolbar();
        showToolbar();
    }

    private TextView makeMarker(String label) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(Color.WHITE);
        t.setTextSize(15);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(HOLD_COLOR);
        d.setStroke(dp(3), Color.WHITE);
        t.setBackground(d);
        return t;
    }

    private void showMarkers() {
        if (markersVisible || wm == null) return;
        SharedPreferences sp = Prefs.get(this);
        Point real = realSize();
        showBox(sp, real.x, real.y);
        int size = dp(50);
        for (int i = 0; i < Prefs.holdCount(sp); i++) {
            TextView m = makeMarker("H" + (i + 1));
            int defX = real.x / 4 + i * (size + dp(10));
            int defY = real.y / 2;
            WindowManager.LayoutParams lp = overlayParams(
                    sp.getInt(Prefs.hk("mx", i), defX), sp.getInt(Prefs.hk("my", i), defY), size, size);
            final int k = i;
            makeDraggable(m, m, lp, () -> saveMarker(k));
            try {
                wm.addView(m, lp);
                markers.add(m);
                markerLps.add(lp);
            } catch (Exception ignored) { }
        }
        markersVisible = true;
        // titik baru langsung disimpan di posisi awalnya
        for (int i = 0; i < markers.size(); i++) {
            final int k = i;
            markers.get(i).post(() -> saveMarker(k));
        }
    }

    private void hideMarkers() {
        for (int k = 0; k < markers.size(); k++) {
            saveMarker(k);
            try { wm.removeView(markers.get(k)); } catch (Exception ignored) { }
        }
        markers.clear();
        markerLps.clear();
        if (box != null) {
            saveBox();
            try { wm.removeView(box); } catch (Exception ignored) { }
            box = null;
        }
        markersVisible = false;
    }

    private void saveMarker(int k) {
        if (k < 0 || k >= markers.size()) return;
        View m = markers.get(k);
        WindowManager.LayoutParams lp = markerLps.get(k);
        if (m == null || lp == null || m.getWidth() == 0) return;
        int[] loc = new int[2];
        m.getLocationOnScreen(loc);
        Prefs.get(this).edit()
                .putInt(Prefs.hk("x", k), loc[0] + m.getWidth() / 2)
                .putInt(Prefs.hk("y", k), loc[1] + m.getHeight() / 2)
                .putInt(Prefs.hk("mx", k), lp.x)
                .putInt(Prefs.hk("my", k), lp.y)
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
        handle.setText("↘");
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
