package com.bunkerhelper;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.content.SharedPreferences;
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
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Layanan Aksesibilitas: mengetuk layar, panel melayang di atas game,
 * bulatan kecil saat panel diperkecil, kotak area baca, dan penanda posisi Q / A.
 */
public class TapService extends AccessibilityService {

    public static volatile TapService instance;

    private static final int[] AUTO_STEPS = { 50, 100, 150, 200, 300, 500, 750, 1000, 1500, 2000, 3000, 5000, 10000 };

    private WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object gestureLock = new Object();
    private volatile boolean alive = false;
    private Thread autoThread;

    // panel
    private LinearLayout panel, detail;
    private WindowManager.LayoutParams panelLp;
    private TextView statusView, detailStatus, intervalView;
    private Button bunkerBtn, autoBtn, posBtn, moreBtn, r1Btn, r2Btn;
    private boolean detailOpen = false;

    // panel diperkecil
    private TextView bubble;
    private GradientDrawable bubbleBg;
    private WindowManager.LayoutParams lpB;
    private boolean minimized = false;

    // mode atur posisi
    private TextView markerQ;
    private WindowManager.LayoutParams lpQ;
    private final TextView[] markerA = new TextView[Prefs.AUTO_MAX];
    private final WindowManager.LayoutParams[] lpA = new WindowManager.LayoutParams[Prefs.AUTO_MAX];
    private TextView pointsView;
    private FrameLayout regionBox;
    private WindowManager.LayoutParams lpR;
    private boolean markersVisible = false;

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

    // ================================================================== siklus hidup

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        CrashLog.install(this);
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        instance = this;
        alive = true;
        autoThread = new Thread(this::autoLoop, "auto-tap");
        autoThread.setDaemon(true);
        autoThread.start();
        // panel sempat tampil tapi aplikasi berhenti mendadak -> munculkan lagi
        if (Prefs.get(this).getBoolean(Prefs.PANEL_SHOWN, false)) {
            showPanel();
            toast("Bunker Helper sempat berhenti mendadak. Panel dimunculkan lagi; nyalakan lagi AUTO BUNKER / AUTO TAP.");
        }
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
        // dimatikan dengan normal (mis. Aksesibilitas dimatikan): bukan "berhenti mendadak"
        try { Prefs.get(this).edit().putBoolean(Prefs.PANEL_SHOWN, false).apply(); } catch (Throwable ignored) { }
        alive = false;
        State.running = false;
        State.autoRunning = false;
        instance = null;
        if (autoThread != null) autoThread.interrupt();
        main.post(this::removeAllOverlays);
    }

    // ================================================================== mengetuk

    /**
     * Ketuk di koordinat layar. Dipanggil dari thread latar; menunggu sampai selesai.
     * Kalau ketukan terpotong di tengah (Android membatalkannya, misalnya karena jari menyentuh
     * layar bersamaan), langsung dikirim satu ketukan pendek susulan yang lengkap
     * (tekan + lepas) supaya tombol di game tidak "tersangkut" dalam keadaan ditekan.
     */
    public boolean tapBlocking(int x, int y, long durationMs) {
        if (x < 0 || y < 0) return false;
        synchronized (gestureLock) {
            int r = dispatchOnce(x, y, durationMs);
            if (r == 0) {
                State.cutCount++;
                for (int i = 0; i < 2 && r != 1; i++) {
                    try { Thread.sleep(40); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
                    r = dispatchOnce(x, y, 15);
                }
            }
            return r == 1;
        }
    }

    /** 1 = selesai, 0 = terpotong/dibatalkan, -1 = gagal dikirim. */
    private int dispatchOnce(int x, int y, long durationMs) {
        {
            final CountDownLatch latch = new CountDownLatch(1);
            final boolean[] ok = { false };
            final boolean[] failed = { false };
            Path p = new Path();
            p.moveTo(x, y);
            final GestureDescription g = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(p, 0, Math.max(1, durationMs)))
                    .build();
            main.post(() -> {
                boolean sent = false;
                try {
                    sent = dispatchGesture(g, new GestureResultCallback() {
                        @Override public void onCompleted(GestureDescription d) { ok[0] = true; latch.countDown(); }
                        @Override public void onCancelled(GestureDescription d) { latch.countDown(); }
                    }, null);
                } catch (Exception ignored) { }
                if (!sent) { failed[0] = true; latch.countDown(); }
            });
            try {
                latch.await(durationMs + 1500, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (ok[0]) return 1;
            return failed[0] ? -1 : 0;
        }
    }

    /** true = tulisan mati baru saja terlihat -> auto tap dijeda sampai karakter hidup lagi. */
    private static boolean deathPaused(SharedPreferences sp) {
        if (!sp.getBoolean(Prefs.DEATH_ON, true) || !State.capturing) return false;
        long since = android.os.SystemClock.uptimeMillis() - State.deathSeenAt;
        return since < Math.max(300, sp.getInt(Prefs.DEATH_RESUME, Prefs.D_DEATH_RESUME));
    }

    private void autoLoop() {
        while (alive) {
            try {
                if (State.autoRunning) {
                    SharedPreferences sp = Prefs.get(this);
                    if (deathPaused(sp)) {
                        Thread.sleep(100);
                        continue;
                    }
                    int iv = Math.max(50, sp.getInt(Prefs.AUTO_INTERVAL, Prefs.D_AUTO_INTERVAL));
                    int count = Prefs.autoCount(sp);
                    boolean any = false;
                    // satu putaran: ketuk A1, A2, ... bergantian, lalu jeda
                    for (int i = 0; i < count && State.autoRunning; i++) {
                        int x = sp.getInt(Prefs.ak(Prefs.AUTO_X, i), -1);
                        int y = sp.getInt(Prefs.ak(Prefs.AUTO_Y, i), -1);
                        if (x < 0 || y < 0) continue; // titik baru yang belum diatur
                        any = true;
                        if (tapBlocking(x, y, 25)) State.autoCount++; // ketukan singkat = lebih kecil peluang terpotong
                    }
                    if (!any) {
                        State.autoRunning = false;
                        toast("Atur dulu titik auto tap: buka Detail > Atur posisi & area, geser lingkaran biru A1.");
                        main.post(this::updatePanel);
                        continue;
                    }
                    Thread.sleep(iv);
                } else {
                    Thread.sleep(100);
                }
            } catch (InterruptedException e) {
                return;
            } catch (Throwable e) {
                CrashLog.note(this, "auto tap", e);
                try { Thread.sleep(500); } catch (InterruptedException ie) { return; }
            }
        }
    }

    // ================================================================== pembantu tampilan

    private int dp(int v) {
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

    private Button button(String text, int textSp) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(textSp);
        b.setAllCaps(false);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(10), dp(6), dp(10), dp(6));
        return b;
    }

    private static void tint(Button b, int bg, int fg) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(12);
        b.setBackground(d);
        b.setTextColor(fg);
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

    private void toast(String msg) {
        main.post(() -> Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_LONG).show());
    }

    // ================================================================== panel

    public void showPanel() {
        main.post(() -> {
            if (wm == null) return;
            if (panel != null) {
                if (minimized) restorePanel();
                return;
            }
            panel = new LinearLayout(this);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setPadding(dp(8), dp(4), dp(8), dp(8));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xE6202020);
            bg.setCornerRadius(dp(12));
            panel.setBackground(bg);

            // kepala: pegangan geser + perkecil
            LinearLayout head = new LinearLayout(this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = new TextView(this);
            title.setText("\u2630  Bunker Helper");
            title.setTextColor(Color.LTGRAY);
            title.setTextSize(12);
            title.setPadding(dp(2), dp(8), dp(8), dp(8));
            Button min = button("\u2014", 13);
            tint(min, 0xFF424242, Color.WHITE);
            min.setOnClickListener(v -> minimizePanel());
            head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            head.addView(min);

            // dua tombol utama
            LinearLayout mainRow = new LinearLayout(this);
            mainRow.setOrientation(LinearLayout.HORIZONTAL);
            bunkerBtn = button("", 13);
            bunkerBtn.setOnClickListener(v -> toggleBunker());
            autoBtn = button("", 13);
            autoBtn.setOnClickListener(v -> toggleAuto());
            mainRow.addView(bunkerBtn, weight(0));
            mainRow.addView(autoBtn, weight(6));

            statusView = new TextView(this);
            statusView.setTextColor(Color.WHITE);
            statusView.setTextSize(11);
            statusView.setMaxLines(2);
            statusView.setPadding(dp(2), dp(6), dp(2), 0);

            moreBtn = button("Detail \u25be", 11);
            tint(moreBtn, 0x00000000, Color.LTGRAY);
            moreBtn.setOnClickListener(v -> toggleDetail());

            buildDetail();

            panel.addView(head);
            panel.addView(mainRow, fill(2));
            panel.addView(statusView);
            panel.addView(moreBtn, fill(2));
            panel.addView(detail, fill(0));

            SharedPreferences sp = Prefs.get(this);
            panelLp = overlayParams(sp.getInt(Prefs.PANEL_X, dp(12)), sp.getInt(Prefs.PANEL_Y, dp(60)),
                    dp(250), ViewGroup.LayoutParams.WRAP_CONTENT);
            makeDraggable(title, panel, panelLp, this::savePanelPos);
            try {
                wm.addView(panel, panelLp);
            } catch (Exception e) {
                panel = null;
                toast("Panel gagal ditampilkan: " + e.getMessage());
                return;
            }
            Prefs.get(this).edit().putBoolean(Prefs.PANEL_SHOWN, true).apply();
            main.removeCallbacks(refresher); // jangan sampai ada dua penyegar jalan bersamaan
            main.post(refresher);
        });
    }

    private void buildDetail() {
        detail = new LinearLayout(this);
        detail.setOrientation(LinearLayout.VERTICAL);
        detail.setVisibility(View.GONE);

        LinearLayout ruleRow = new LinearLayout(this);
        ruleRow.setOrientation(LinearLayout.HORIZONTAL);
        r1Btn = button("", 11);
        r1Btn.setOnClickListener(v -> togglePref(Prefs.R1_ON));
        r2Btn = button("", 11);
        r2Btn.setOnClickListener(v -> togglePref(Prefs.R2_ON));
        ruleRow.addView(r1Btn, weight(0));
        ruleRow.addView(r2Btn, weight(6));

        LinearLayout ivRow = new LinearLayout(this);
        ivRow.setOrientation(LinearLayout.HORIZONTAL);
        ivRow.setGravity(Gravity.CENTER_VERTICAL);
        Button minus = button("\u2212", 14);
        tint(minus, 0xFF424242, Color.WHITE);
        minus.setOnClickListener(v -> stepInterval(-1));
        Button plus = button("+", 14);
        tint(plus, 0xFF424242, Color.WHITE);
        plus.setOnClickListener(v -> stepInterval(1));
        intervalView = new TextView(this);
        intervalView.setTextColor(Color.WHITE);
        intervalView.setTextSize(12);
        intervalView.setGravity(Gravity.CENTER);
        ivRow.addView(minus);
        ivRow.addView(intervalView, weight(0));
        ivRow.addView(plus);

        // jumlah titik auto tap: − / +
        LinearLayout ptRow = new LinearLayout(this);
        ptRow.setOrientation(LinearLayout.HORIZONTAL);
        ptRow.setGravity(Gravity.CENTER_VERTICAL);
        Button ptMinus = button("−", 14);
        tint(ptMinus, 0xFF424242, Color.WHITE);
        ptMinus.setOnClickListener(v -> stepPoints(-1));
        Button ptPlus = button("+", 14);
        tint(ptPlus, 0xFF1565C0, Color.WHITE);
        ptPlus.setOnClickListener(v -> stepPoints(1));
        pointsView = new TextView(this);
        pointsView.setTextColor(Color.WHITE);
        pointsView.setTextSize(12);
        pointsView.setGravity(Gravity.CENTER);
        ptRow.addView(ptMinus);
        ptRow.addView(pointsView, weight(0));
        ptRow.addView(ptPlus);

        posBtn = button("Atur posisi & area", 12);
        tint(posBtn, 0xFFFFEB3B, Color.BLACK);
        posBtn.setOnClickListener(v -> toggleMarkers());

        detailStatus = new TextView(this);
        detailStatus.setTextColor(Color.LTGRAY);
        detailStatus.setTextSize(10);
        detailStatus.setPadding(dp(2), dp(6), dp(2), 0);

        detail.addView(ruleRow, fill(4));
        detail.addView(ivRow, fill(6));
        detail.addView(ptRow, fill(6));
        detail.addView(posBtn, fill(6));
        detail.addView(detailStatus);
    }

    private void toggleDetail() {
        detailOpen = !detailOpen;
        detail.setVisibility(detailOpen ? View.VISIBLE : View.GONE);
        moreBtn.setText(detailOpen ? "Tutup detail \u25b4" : "Detail \u25be");
        updatePanel();
    }

    private void togglePref(String key) {
        SharedPreferences sp = Prefs.get(this);
        sp.edit().putBoolean(key, !sp.getBoolean(key, true)).apply();
        updatePanel();
    }

    private void stepInterval(int dir) {
        SharedPreferences sp = Prefs.get(this);
        int cur = sp.getInt(Prefs.AUTO_INTERVAL, Prefs.D_AUTO_INTERVAL);
        int idx = 0;
        for (int i = 0; i < AUTO_STEPS.length; i++) if (AUTO_STEPS[i] <= cur) idx = i;
        if (dir > 0 && AUTO_STEPS[idx] < cur) idx--; // nilai di antara dua langkah
        idx = Math.max(0, Math.min(AUTO_STEPS.length - 1, idx + dir));
        sp.edit().putInt(Prefs.AUTO_INTERVAL, AUTO_STEPS[idx]).apply();
        updatePanel();
    }

    private void savePanelPos() {
        if (panelLp == null) return;
        Prefs.get(this).edit().putInt(Prefs.PANEL_X, panelLp.x).putInt(Prefs.PANEL_Y, panelLp.y).apply();
    }

    /** Dipanggil dari aplikasi ("Hentikan semua") / notifikasi: tutup semuanya. */
    public void hidePanel() {
        Prefs.get(this).edit().putBoolean(Prefs.PANEL_SHOWN, false).apply();
        main.post(() -> {
            State.running = false;
            State.autoRunning = false;
            hideMarkers();
            removeBubble();
            minimized = false;
            if (panel != null) {
                try { wm.removeView(panel); } catch (Exception ignored) { }
                panel = null;
            }
        });
    }

    private void removeAllOverlays() {
        hideMarkers();
        removeBubble();
        minimized = false;
        if (panel != null && wm != null) {
            try { wm.removeView(panel); } catch (Exception ignored) { }
        }
        panel = null;
    }

    private void toggleBunker() {
        if (State.running) {
            State.running = false;
        } else {
            SharedPreferences sp = Prefs.get(this);
            if (!sp.getBoolean(Prefs.R1_ON, true) && !sp.getBoolean(Prefs.R2_ON, true)) {
                toast("Masuk bunker dan pasang bunker dua-duanya mati. Nyalakan di Detail.");
                return;
            }
            if (markersVisible) hideMarkers();
            if (!State.capturing) {
                // minta izin rekam layar langsung di atas game, lalu otomatis menyala
                startActivity(new Intent(this, LaunchActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra(LaunchActivity.EXTRA_THEN, "bunker"));
                return;
            }
            if (sp.getBoolean(Prefs.R2_ON, true) && sp.getInt(Prefs.R2_X, -1) < 0) {
                toast("Catatan: titik Q (tombol skill Bunker) belum diatur, jadi pasang bunker belum bisa jalan. Atur di Detail.");
            }
            State.running = true;
        }
        updatePanel();
    }

    private void toggleAuto() {
        if (State.autoRunning) {
            State.autoRunning = false;
        } else {
            if (Prefs.autoSetCount(Prefs.get(this)) == 0) {
                toast("Atur dulu titik auto tap: buka Detail > Atur posisi & area, geser lingkaran biru A1, lalu Selesai.");
                if (!detailOpen) toggleDetail();
                return;
            }
            if (markersVisible) hideMarkers();
            if (Prefs.get(this).getBoolean(Prefs.DEATH_ON, true) && !State.capturing) {
                // jeda-saat-mati butuh rekam layar: minta izin di atas game, lalu auto tap menyala
                startActivity(new Intent(this, LaunchActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra(LaunchActivity.EXTRA_THEN, "auto"));
                return;
            }
            State.autoRunning = true;
        }
        updatePanel();
    }

    private static String shortTxt(String s, int max) {
        if (s == null || s.isEmpty()) return "-";
        return s.length() <= max ? s : s.substring(0, max - 1) + "\u2026";
    }

    private void updatePanel() {
        if (panel == null) return;
        boolean on = State.running || State.autoRunning;
        if (bubbleBg != null) bubbleBg.setColor(on ? 0xEE2E7D32 : 0xEE616161);
        if (minimized) return;

        SharedPreferences sp = Prefs.get(this);
        bunkerBtn.setText(State.running ? "AUTO BUNKER\nON" : "AUTO BUNKER\nOFF");
        tint(bunkerBtn, State.running ? 0xFF2E7D32 : 0xFF424242, Color.WHITE);
        boolean paused = State.autoRunning && deathPaused(sp);
        autoBtn.setText(!State.autoRunning ? "AUTO TAP\nOFF" : (paused ? "AUTO TAP\nJEDA" : "AUTO TAP\nON"));
        tint(autoBtn, !State.autoRunning ? 0xFF424242 : (paused ? 0xFFEF6C00 : 0xFF1565C0), Color.WHITE);

        String st;
        if (State.running && !State.capturing) {
            st = "Menunggu izin rekam layar...";
        } else if (State.running) {
            st = "Masuk: " + shortTxt(State.s1, 22) + "\nPasang: " + shortTxt(State.s2, 22);
        } else if (paused) {
            st = "Auto tap dijeda: karakter sedang tidak hidup";
        } else if (State.autoRunning && !State.capturing && sp.getBoolean(Prefs.DEATH_ON, true)) {
            st = "Auto tap jalan (" + State.autoCount + "x)\nTanpa rekam layar: TIDAK dijeda saat mati";
        } else if (State.autoRunning) {
            st = "Auto tap jalan (" + State.autoCount + "x)";
        } else {
            st = "Semua OFF. Tekan tombol di atas untuk mulai.";
        }
        statusView.setText(st);

        if (detailOpen) {
            boolean r1 = sp.getBoolean(Prefs.R1_ON, true), r2 = sp.getBoolean(Prefs.R2_ON, true);
            r1Btn.setText("Masuk bunker: " + (r1 ? "ON" : "OFF"));
            tint(r1Btn, r1 ? 0xFF2E7D32 : 0xFF424242, Color.WHITE);
            r2Btn.setText("Pasang bunker: " + (r2 ? "ON" : "OFF"));
            tint(r2Btn, r2 ? 0xFF2E7D32 : 0xFF424242, Color.WHITE);
            intervalView.setText("Auto tap tiap " + sp.getInt(Prefs.AUTO_INTERVAL, Prefs.D_AUTO_INTERVAL) + " ms");
            pointsView.setText("Titik auto tap: " + Prefs.autoCount(sp) + " (maks " + Prefs.AUTO_MAX + ")");
            posBtn.setText(markersVisible ? "Selesai (simpan posisi)" : "Atur posisi & area");
            String full = State.capturing ? State.status : "Rekam layar belum aktif.";
            detailStatus.setText(full + "\nKetukan: masuk " + State.r1Count + " | pasang " + State.r2Count
                    + " | auto " + State.autoCount + " | terpotong " + State.cutCount);
        }
    }

    // ================================================================== perkecil / buka panel

    private void minimizePanel() {
        if (panel == null || minimized) return;
        if (markersVisible) hideMarkers();
        try { wm.removeView(panel); } catch (Exception ignored) { }
        minimized = true;

        int size = dp(44);
        bubble = new TextView(this);
        bubble.setText("H");
        bubble.setTextColor(Color.WHITE);
        bubble.setTextSize(16);
        bubble.setTypeface(Typeface.DEFAULT_BOLD);
        bubble.setGravity(Gravity.CENTER);
        bubbleBg = new GradientDrawable();
        bubbleBg.setShape(GradientDrawable.OVAL);
        bubbleBg.setStroke(dp(2), Color.WHITE);
        bubble.setBackground(bubbleBg);
        lpB = overlayParams(panelLp.x, panelLp.y, size, size);

        final int slop = dp(8);
        bubble.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startX, startY;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = lpB.x;
                        startY = lpB.y;
                        downX = e.getRawX();
                        downY = e.getRawY();
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                        if (Math.abs(dx) > slop || Math.abs(dy) > slop) moved = true;
                        if (moved) {
                            lpB.x = startX + Math.round(dx);
                            lpB.y = startY + Math.round(dy);
                            try { wm.updateViewLayout(bubble, lpB); } catch (Exception ignored) { }
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!moved) restorePanel(); // ketuk = buka panel lagi
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        return true;
                    default:
                        return false;
                }
            }
        });
        try {
            wm.addView(bubble, lpB);
        } catch (Exception e) {
            bubble = null;
            minimized = false;
            try { wm.addView(panel, panelLp); } catch (Exception ignored) { }
        }
        updatePanel();
    }

    private void restorePanel() {
        if (!minimized) return;
        if (bubble != null && lpB != null) {
            panelLp.x = lpB.x;
            panelLp.y = lpB.y;
            savePanelPos();
        }
        removeBubble();
        minimized = false;
        try { wm.addView(panel, panelLp); } catch (Exception ignored) { }
        updatePanel();
    }

    private void removeBubble() {
        if (bubble != null && wm != null) {
            try { wm.removeView(bubble); } catch (Exception ignored) { }
        }
        bubble = null;
        bubbleBg = null;
    }

    // ================================================================== atur posisi & area

    private TextView makeMarker(String label, int color) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(Color.WHITE);
        t.setTextSize(18);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        d.setStroke(dp(3), Color.WHITE);
        t.setBackground(d);
        return t;
    }

    private void toggleMarkers() {
        if (markersVisible) {
            hideMarkers();
            toast("Posisi & area disimpan");
        } else {
            showMarkers();
        }
        updatePanel();
    }

    private void showMarkers() {
        if (markersVisible || wm == null) return;
        // jangan mengetuk saat sedang mengatur
        State.running = false;
        State.autoRunning = false;
        SharedPreferences sp = Prefs.get(this);
        boolean reg = sp.getBoolean(Prefs.REG_ON, true);
        Point real = realSize();
        int size = dp(56);
        if (reg) showRegionBox(sp, real.x, real.y);

        markerQ = makeMarker("Q", 0xCCE53935);
        lpQ = overlayParams(sp.getInt(Prefs.R2_MX, real.x / 2 - size), sp.getInt(Prefs.R2_MY, real.y / 2 - size / 2), size, size);
        makeDraggable(markerQ, markerQ, lpQ, () -> saveMarker(markerQ, lpQ, Prefs.R2_X, Prefs.R2_Y, Prefs.R2_MX, Prefs.R2_MY));
        try { wm.addView(markerQ, lpQ); } catch (Exception e) { markerQ = null; }

        int count = Prefs.autoCount(sp);
        for (int i = 0; i < count; i++) addAutoMarker(i, sp, real);

        markersVisible = true;
        toast((reg ? "KOTAK KUNING: tutupi tombol hijau Enter/Exit Bunker (tarik sudut kanan-bawah untuk ubah ukuran).\n" : "")
                + "Q MERAH: taruh di tombol skill Bunker.\n"
                + "A1" + (count > 1 ? "-A" + count : "") + " BIRU: taruh di tempat auto tap (tambah titik dengan + di Detail).\n"
                + "Lalu tekan 'Selesai'.");
    }

    /** Lingkaran biru untuk titik auto tap ke-i (A1, A2, ...). */
    private void addAutoMarker(int i, SharedPreferences sp, Point real) {
        if (markerA[i] != null) return;
        int size = dp(56);
        // titik baru: di kanan tengah layar, digeser sedikit per titik supaya tidak bertumpuk
        int defX = Math.min(real.x - size, real.x / 2 + size + i * (size + dp(8)));
        int defY = real.y / 2 - size / 2;
        final TextView m = makeMarker("A" + (i + 1), 0xCC1E88E5);
        final WindowManager.LayoutParams lp = overlayParams(
                sp.getInt(Prefs.ak(Prefs.AUTO_MX, i), defX), sp.getInt(Prefs.ak(Prefs.AUTO_MY, i), defY), size, size);
        makeDraggable(m, m, lp, () -> saveAutoMarker(i));
        try {
            wm.addView(m, lp);
        } catch (Exception e) {
            return;
        }
        markerA[i] = m;
        lpA[i] = lp;
    }

    private void saveAutoMarker(int i) {
        saveMarker(markerA[i], lpA[i], Prefs.ak(Prefs.AUTO_X, i), Prefs.ak(Prefs.AUTO_Y, i),
                Prefs.ak(Prefs.AUTO_MX, i), Prefs.ak(Prefs.AUTO_MY, i));
    }

    private void removeAutoMarker(int i) {
        if (markerA[i] != null) {
            try { wm.removeView(markerA[i]); } catch (Exception ignored) { }
        }
        markerA[i] = null;
        lpA[i] = null;
    }

    /** Tambah (+1) atau kurangi (-1) titik auto tap. */
    private void stepPoints(int dir) {
        SharedPreferences sp = Prefs.get(this);
        int count = Prefs.autoCount(sp);
        if (dir > 0) {
            if (count >= Prefs.AUTO_MAX) {
                toast("Maksimal " + Prefs.AUTO_MAX + " titik auto tap.");
                return;
            }
            int i = count; // titik baru
            sp.edit().putInt(Prefs.AUTO_COUNT, count + 1).apply();
            if (markersVisible) {
                addAutoMarker(i, sp, realSize());
                toast("Geser lingkaran biru A" + (i + 1) + " ke tempat yang mau diketuk, lalu tekan 'Selesai'.");
            } else {
                showMarkers(); // sudah menampilkan petunjuk sendiri
            }
        } else {
            if (count <= 1) {
                toast("Minimal 1 titik auto tap.");
                return;
            }
            int i = count - 1; // titik terakhir dihapus
            removeAutoMarker(i);
            sp.edit()
                    .putInt(Prefs.AUTO_COUNT, count - 1)
                    .remove(Prefs.ak(Prefs.AUTO_X, i)).remove(Prefs.ak(Prefs.AUTO_Y, i))
                    .remove(Prefs.ak(Prefs.AUTO_MX, i)).remove(Prefs.ak(Prefs.AUTO_MY, i))
                    .apply();
            toast("Titik A" + (i + 1) + " dihapus.");
        }
        updatePanel();
    }

    private void hideMarkers() {
        if (markerQ != null) {
            saveMarker(markerQ, lpQ, Prefs.R2_X, Prefs.R2_Y, Prefs.R2_MX, Prefs.R2_MY);
            try { wm.removeView(markerQ); } catch (Exception ignored) { }
            markerQ = null;
        }
        for (int i = 0; i < Prefs.AUTO_MAX; i++) {
            if (markerA[i] != null) {
                saveAutoMarker(i);
                removeAutoMarker(i);
            }
        }
        if (regionBox != null) {
            saveRegion();
            try { wm.removeView(regionBox); } catch (Exception ignored) { }
            regionBox = null;
        }
        markersVisible = false;
    }

    private void showRegionBox(SharedPreferences sp, int screenW, int screenH) {
        regionBox = new FrameLayout(this);
        GradientDrawable d = new GradientDrawable();
        d.setColor(0x22FFEB3B);
        d.setStroke(dp(3), 0xFFFFEB3B);
        regionBox.setBackground(d);

        View handle = new View(this);
        GradientDrawable hd = new GradientDrawable();
        hd.setColor(0xFFFFEB3B);
        handle.setBackground(hd);
        int hs = dp(34);
        regionBox.addView(handle, new FrameLayout.LayoutParams(hs, hs, Gravity.BOTTOM | Gravity.END));

        boolean sameScreen = sp.getInt(Prefs.REG_SW, -1) == screenW && sp.getInt(Prefs.REG_SH, -1) == screenH;
        int rw = sameScreen ? sp.getInt(Prefs.REG_W, 0) : 0;
        int rh = sameScreen ? sp.getInt(Prefs.REG_H, 0) : 0;
        if (rw < dp(60) || rh < dp(40)) {
            // bawaan: kotak di bawah tengah layar (tempat tombol prompt biasanya muncul)
            rw = screenW / 3;
            rh = screenH / 5;
            lpR = overlayParams((screenW - rw) / 2, screenH - rh - screenH / 8, rw, rh);
        } else {
            lpR = overlayParams(sp.getInt(Prefs.REG_MX, 0), sp.getInt(Prefs.REG_MY, 0), rw, rh);
        }
        makeDraggable(regionBox, regionBox, lpR, this::saveRegion);
        final int minW = dp(60), minH = dp(40);
        handle.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startW, startH;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startW = lpR.width;
                        startH = lpR.height;
                        downX = e.getRawX();
                        downY = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        lpR.width = Math.max(minW, startW + Math.round(e.getRawX() - downX));
                        lpR.height = Math.max(minH, startH + Math.round(e.getRawY() - downY));
                        try { wm.updateViewLayout(regionBox, lpR); } catch (Exception ignored) { }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        regionBox.post(TapService.this::saveRegion);
                        return true;
                    default:
                        return false;
                }
            }
        });
        try { wm.addView(regionBox, lpR); } catch (Exception e) { regionBox = null; }
    }

    private void saveRegion() {
        if (regionBox == null || regionBox.getWidth() == 0) return;
        int[] loc = new int[2];
        regionBox.getLocationOnScreen(loc);
        Point real = realSize();
        Prefs.get(this).edit()
                .putInt(Prefs.REG_X, loc[0])
                .putInt(Prefs.REG_Y, loc[1])
                .putInt(Prefs.REG_W, regionBox.getWidth())
                .putInt(Prefs.REG_H, regionBox.getHeight())
                .putInt(Prefs.REG_MX, lpR.x)
                .putInt(Prefs.REG_MY, lpR.y)
                .putInt(Prefs.REG_SW, real.x)
                .putInt(Prefs.REG_SH, real.y)
                .apply();
    }

    private void saveMarker(View m, WindowManager.LayoutParams lp, String kx, String ky, String kmx, String kmy) {
        if (m == null || lp == null || m.getWidth() == 0) return;
        int[] loc = new int[2];
        m.getLocationOnScreen(loc);
        Prefs.get(this).edit()
                .putInt(kx, loc[0] + m.getWidth() / 2)
                .putInt(ky, loc[1] + m.getHeight() / 2)
                .putInt(kmx, lp.x)
                .putInt(kmy, lp.y)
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
