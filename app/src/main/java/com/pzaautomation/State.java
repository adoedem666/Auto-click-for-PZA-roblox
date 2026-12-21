package com.pzaautomation;

import android.os.SystemClock;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Status bersama antara layar aplikasi, panel melayang, dan layanan latar belakang. */
public final class State {
    private State() { }

    /** Auto hold dinyalakan. */
    public static volatile boolean holdOn = false;
    /** Auto Enter Bunker dinyalakan. */
    public static volatile boolean enterOn = false;
    /** Jalan (joystick) dinyalakan. */
    public static volatile boolean walkOn = false;
    public static volatile String walkStatus = "";
    /** Auto tap dinyalakan. */
    public static volatile boolean tapOn = false;
    public static volatile String tapStatus = "";
    public static volatile int tapCount = 0;

    public static volatile String holdStatus = "";
    public static volatile String enterStatus = "";
    public static volatile int enterTaps = 0;

    /** Rekam layar aktif. */
    public static volatile boolean capturing = false;
    /** Tombol merah Exit Bunker terlihat di kotak (= di dalam bunker). */
    public static volatile boolean inside = false;
    /** Persen hijau / merah terakhir di kotak (untuk dicek di aplikasi). */
    public static volatile int greenPct = 0, redPct = 0;
    /** Kemiripan tombol di kotak dengan contoh Enter / Revive (-1 = tidak ada contoh / tidak ada tombol). */
    public static volatile int matchEnter = -1, matchRevive = -1;
    /** Tombol di kotak dianggap Enter Bunker (boleh diketuk). */
    public static volatile boolean isEnter = false;

    /** Gambar kotak terakhir (untuk dicek di aplikasi). */
    public static volatile android.graphics.Bitmap boxPreview = null;
    /** Layar aplikasi sedang terlihat: hanya saat itu gambar kotak dibuat (hemat memori). */
    public static volatile boolean previewWanted = false;

    /** Berapa kali tahanan terpotong sejak Auto hold dinyalakan. */
    public static volatile int holdCuts = 0;

    public static void setHold(boolean on) {
        if (holdOn == on) return;
        holdOn = on;
        if (on) holdCuts = 0;
        holdStatus = "";
        log("Auto hold " + (on ? "nyala" : "mati"));
        wake();
    }

    public static void setEnter(boolean on) {
        if (enterOn == on) return;
        enterOn = on;
        enterStatus = "";
        if (on) enterTaps = 0;
        log("Auto Enter Bunker " + (on ? "nyala" : "mati"));
        wake();
    }

    public static void setTap(boolean on) {
        if (tapOn == on) return;
        tapOn = on;
        tapStatus = "";
        if (on) tapCount = 0;
        log("Auto tap " + (on ? "nyala" : "mati"));
        wake();
    }

    public static void setWalk(boolean on) {
        if (walkOn == on) return;
        walkOn = on;
        walkStatus = "";
        log("Jalan " + (on ? "nyala" : "mati"));
        wake();
    }

    // ------------------------------------------------------------------ bangun dari diam
    // Saat semua fitur mati, thread latar tidur di sini (bukan bangun berkali-kali tiap detik),
    // dan langsung dibangunkan begitu ada yang dinyalakan.
    // Pola pakai:  int g = State.wakeGen();  if (tidak ada kerja) { State.idle(g, ms); continue; }
    // (wakeGen dibaca SEBELUM memeriksa keadaan, jadi wake() di antaranya tidak terlewat.)
    private static final Object WAKE = new Object();
    private static int wakeGen = 0;

    public static int wakeGen() {
        synchronized (WAKE) {
            return wakeGen;
        }
    }

    /** Bangunkan semua thread yang sedang diam (ada yang dinyalakan / ada permintaan baru). */
    public static void wake() {
        synchronized (WAKE) {
            wakeGen++;
            WAKE.notifyAll();
        }
    }

    /** Diam sampai wake() (sejak gen dibaca) atau paling lama ms. Pemanggil memeriksa ulang keadaannya setelah ini. */
    public static void idle(int gen, long ms) throws InterruptedException {
        synchronized (WAKE) {
            if (wakeGen == gen) WAKE.wait(ms);
        }
    }

    public static void stopAll() {
        setWalk(false);
        setHold(false);
        setEnter(false);
        setTap(false);
    }

    public static long now() { return SystemClock.uptimeMillis(); }

    // ------------------------------------------------------------------ catatan
    private static final List<String> LOG = new ArrayList<>();
    private static final SimpleDateFormat TF = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    public static volatile int logVersion = 0;

    public static void log(String msg) {
        synchronized (LOG) {
            LOG.add(TF.format(new Date()) + "  " + msg);
            while (LOG.size() > 200) LOG.remove(0);
            logVersion++;
        }
    }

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
}
