package com.bunkerhelper;

import android.os.SystemClock;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Status bersama antara layar aplikasi, panel melayang, dan layanan latar belakang. */
public final class State {
    private State() { }

    // ------------------------------------------------------------------ fitur
    public static final int F_AUTO = 0, F_HOLD = 1, F_R1 = 2, F_R2 = 3;
    public static final String[] NAMES = { "Auto tap", "Tahan", "Aturan 1", "Aturan 2" };
    public static final String[] SHORT = { "Tap", "Tahan", "A1", "A2" };

    /** Fitur yang sedang dinyalakan. */
    public static final boolean[] on = new boolean[4];
    /** Status singkat per fitur (ditampilkan di panel). */
    public static final String[] status = { "", "", "", "" };
    /** Jumlah ketukan per fitur. */
    public static final int[] count = new int[4];

    public static synchronized boolean isOn(int f) { return on[f]; }

    public static synchronized boolean anyOn() {
        for (boolean b : on) if (b) return true;
        return false;
    }

    public static synchronized void setOn(int f, boolean v) {
        if (on[f] == v) return;
        on[f] = v;
        if (v) count[f] = 0;
        status[f] = "";
        log(NAMES[f] + (v ? " dinyalakan" : " dimatikan") + (v ? "" : " (" + count[f] + "x ketuk)"));
    }

    public static synchronized void stopAll() {
        for (int f = 0; f < 4; f++) setOn(f, false);
    }

    public static synchronized void setStatus(int f, String s) { status[f] = s == null ? "" : s; }

    public static synchronized String getStatus(int f) { return status[f]; }

    public static synchronized void inc(int f) { count[f]++; }

    public static synchronized int getCount(int f) { return count[f]; }

    /** true = fitur memakai rekam layar (OCR). */
    public static boolean needsCapture(int f) { return f == F_R1 || f == F_R2; }

    /** 0 = mati, 1 = jalan, 2 = menunggu / jeda. */
    public static synchronized int level(int f) {
        if (!on[f]) return 0;
        String s = status[f] == null ? "" : status[f].toLowerCase(Locale.ROOT);
        boolean wait = s.contains("jeda") || s.contains("menunggu") || s.contains("tunggu") || s.contains("berhenti")
                || s.contains("izin") || s.contains("belum") || s.contains("menyiapkan");
        return wait ? 2 : 1;
    }

    // ------------------------------------------------------------------ rekam layar & game
    /** true = rekam layar (OCR) aktif. */
    public static volatile boolean capturing = false;
    /** Aplikasi yang sedang tampil di depan (kosong = belum diketahui). */
    public static volatile String fgPkg = "";
    /** Layar izin aplikasi ini (LaunchActivity) sedang tampil di atas game. */
    public static volatile boolean launchShowing = false;
    /** Aplikasi di depan sebelum layar izin dibuka (dikembalikan setelah ditutup). */
    public static volatile String fgBeforeLaunch = "";
    /** Hasil cek "hanya saat game aktif" (diperbarui oleh layanan ketuk). */
    public static volatile boolean gameOk = true;

    /** Kapan terakhir tulisan "mati" terlihat (SystemClock.uptimeMillis). */
    public static volatile long deathSeenAt = -100000000L;

    /** Ketukan yang terpotong (misalnya karena jari menyentuh layar bersamaan). */
    public static volatile int cutCount = 0;

    // ------------------------------------------------------------------ untuk dicek di aplikasi
    public static volatile String lastText = "";
    public static volatile String info = "";
    public static volatile android.graphics.Bitmap debugBitmap = null;

    // ------------------------------------------------------------------ catatan kejadian
    private static final List<String> LOG = new ArrayList<>();
    private static final SimpleDateFormat TF = new SimpleDateFormat("HH:mm:ss", Locale.US);
    public static volatile int logVersion = 0;

    public static void log(String msg) {
        synchronized (LOG) {
            LOG.add(TF.format(new Date()) + "  " + msg);
            while (LOG.size() > 300) LOG.remove(0);
            logVersion++;
        }
    }

    /** n baris terakhir (terbaru di bawah). */
    public static String logTail(int n) {
        synchronized (LOG) {
            StringBuilder sb = new StringBuilder();
            for (int i = Math.max(0, LOG.size() - n); i < LOG.size(); i++) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(LOG.get(i));
            }
            return sb.toString();
        }
    }

    public static void clearLog() {
        synchronized (LOG) {
            LOG.clear();
            logVersion++;
        }
    }

    public static long now() { return SystemClock.uptimeMillis(); }
}
