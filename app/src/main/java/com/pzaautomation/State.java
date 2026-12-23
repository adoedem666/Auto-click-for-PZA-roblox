package com.pzaautomation;

import android.graphics.Bitmap;
import android.os.Build;
import android.os.SystemClock;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Iterator;
import java.util.Locale;

/** What is running right now, shared by the app screen, the floating panel and the background services. */
public final class State {
    private State() { }

    // ------------------------------------------------------------------ the four switches
    public static volatile boolean holdOn = false, walkOn = false, enterOn = false, tapOn = false;

    // ------------------------------------------------------------------ Hold / Walk
    /** Hold and Walk press again after this time (your own touch made Android drop them). */
    public static volatile long pausedUntil = 0;
    /** How often Android dropped Hold / Walk since one of them was turned on. */
    public static volatile int holdCuts = 0;
    /** Dropped again and again right after pressing: worth trying Long press mode. */
    public static volatile boolean holdTrouble = false;

    // ------------------------------------------------------------------ Tap
    public static volatile int tapCount = 0;

    // ------------------------------------------------------------------ Enter
    public static final int E_LOOKING = 0, E_NO_BOX = 1, E_NO_SAMPLE = 2, E_TAPPED = 3, E_RETRY = 4, E_INSIDE = 5, E_OTHER = 6;
    public static volatile int enterPhase = E_LOOKING;
    public static volatile int enterTaps = 0;
    /** Screen capture is running. */
    public static volatile boolean capturing = false;
    /** The red Exit Bunker button is in the yellow box, so you are inside. */
    public static volatile boolean inside = false;
    /** How much of the yellow box is button green / button red (percent). */
    public static volatile int greenPct = 0, redPct = 0;
    /** How much the green button looks like the saved samples (percent, -1 = no button or no sample). */
    public static volatile int matchEnter = -1, matchRevive = -1;
    /** The button in the box counts as Enter Bunker. */
    public static volatile boolean isEnter = false;

    /** Latest picture of the yellow box, only made while someone looks at it. */
    public static volatile Bitmap boxPreview = null;
    public static volatile boolean previewWanted = false;

    public static void setHold(boolean on) {
        if (holdOn == on) return;
        if (on && !walkOn) resetCuts();
        holdOn = on;
        log("Hold " + onOff(on));
        wake();
    }

    public static void setWalk(boolean on) {
        if (walkOn == on) return;
        if (on && !holdOn) resetCuts();
        walkOn = on;
        log("Walk " + onOff(on));
        wake();
    }

    public static void setEnter(boolean on) {
        if (enterOn == on) return;
        enterPhase = E_LOOKING;
        if (on) enterTaps = 0;
        enterOn = on;
        log("Enter " + onOff(on));
        wake();
    }

    public static void setTap(boolean on) {
        if (tapOn == on) return;
        if (on) tapCount = 0;
        tapOn = on;
        log("Tap " + onOff(on));
        wake();
    }

    public static void stopAll() {
        setWalk(false);
        setHold(false);
        setEnter(false);
        setTap(false);
    }

    private static void resetCuts() {
        holdCuts = 0;
        holdTrouble = false;
    }

    private static String onOff(boolean on) { return on ? "on" : "off"; }

    public static long now() { return SystemClock.uptimeMillis(); }

    /** For the log: some things work differently on other Android versions and phones. */
    public static String device() {
        return "Android " + Build.VERSION.RELEASE + " \u00B7 " + Build.MANUFACTURER + " " + Build.MODEL;
    }

    // ------------------------------------------------------------------ sleeping and waking
    // Background threads sleep while there is nothing to do and are woken the moment something changes.
    // Use:  int g = State.wakeGen();  if (nothing to do) { State.idle(g, ms); continue; }
    // (wakeGen is read BEFORE checking, so a wake() in between is never missed.)
    private static final Object WAKE = new Object();
    private static int wakeGen = 0;
    /** Also told about every change (the touch engine). */
    public static volatile Runnable onWake = null;

    public static int wakeGen() {
        synchronized (WAKE) {
            return wakeGen;
        }
    }

    public static void wake() {
        synchronized (WAKE) {
            wakeGen++;
            WAKE.notifyAll();
        }
        Runnable r = onWake;
        if (r != null) r.run();
    }

    /** Sleep until wake() (counted from when gen was read), at most ms. */
    public static void idle(int gen, long ms) throws InterruptedException {
        synchronized (WAKE) {
            if (wakeGen == gen) WAKE.wait(ms);
        }
    }

    // ------------------------------------------------------------------ log
    private static final int LOG_LINES = 300;
    private static final ArrayDeque<String> LOG = new ArrayDeque<>();
    private static final SimpleDateFormat TF = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    public static volatile int logVersion = 0;

    public static void log(String msg) {
        synchronized (LOG) {
            LOG.addLast(TF.format(new Date()) + "  " + msg);
            while (LOG.size() > LOG_LINES) LOG.removeFirst();
            logVersion++;
        }
    }

    /** The last n lines, oldest first. */
    public static String logTail(int n) {
        synchronized (LOG) {
            StringBuilder sb = new StringBuilder();
            int skip = Math.max(0, LOG.size() - n);
            for (Iterator<String> it = LOG.iterator(); it.hasNext(); ) {
                String line = it.next();
                if (skip-- > 0) continue;
                if (sb.length() > 0) sb.append('\n');
                sb.append(line);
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
