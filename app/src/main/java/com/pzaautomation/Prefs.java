package com.pzaautomation;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** All settings, saved on the phone the moment they change. */
public final class Prefs {
    private Prefs() { }

    private static volatile SharedPreferences cached;
    private static final AtomicInteger VERSION = new AtomicInteger();
    /** Kept in a field: SharedPreferences only holds its listeners weakly. */
    private static final SharedPreferences.OnSharedPreferenceChangeListener LISTENER = (p, k) -> VERSION.incrementAndGet();

    public static SharedPreferences get(Context c) {
        SharedPreferences sp = cached;
        if (sp == null) {
            synchronized (Prefs.class) {
                sp = cached;
                if (sp == null) {
                    sp = c.getApplicationContext().getSharedPreferences("pza", Context.MODE_PRIVATE);
                    sp.registerOnSharedPreferenceChangeListener(LISTENER);
                    migrate(sp);
                    cached = sp;
                }
            }
        }
        return sp;
    }

    /**
     * Goes up whenever a setting changes. The background threads keep their settings in memory and only read them
     * again when this number is different (read it BEFORE loading, so a change while loading is picked up next time).
     */
    public static int version() { return VERSION.get(); }

    private static final String SCHEMA = "schema";

    /** One-time changes after an update. */
    private static void migrate(SharedPreferences sp) {
        if (sp.getInt(SCHEMA, 0) >= 14) return;
        // Up to 1.13 the app turned Long press mode on by itself after Android "cut" the hold 3 times. Those cuts came
        // from a bug in the app (fixed in 1.14), so go back to the normal mode once.
        sp.edit().putInt(SCHEMA, 14).putBoolean(LONG_MODE, false).apply();
    }

    // ------------------------------------------------------------------ Enter
    /** How long the finger stays on the Enter Bunker button (ms). */
    public static final String TAP_MS = "tap_ms";
    public static final int D_TAP_MS = 120;
    public static final int[] TAP_STEPS = { 30, 50, 80, 100, 120, 150, 200, 250, 300, 400, 500 };

    /** Same button still there after a tap: tap again after this (ms). A new bunker doesn't wait for it. */
    public static final String RETRY_MS = "retry_ms";
    public static final int D_RETRY_MS = 1000;
    public static final int[] RETRY_STEPS = { 100, 150, 200, 250, 300, 400, 500, 750, 1000, 1500, 2000 };

    /** Shortest time between two looks at the yellow box (ms). It is looked at when the screen shows a new picture. */
    public static final String CHECK_MS = "check_ms";
    public static final int D_CHECK_MS = 30;
    public static final int[] CHECK_STEPS = { 20, 30, 50, 80, 100, 150, 200, 300 };

    /** How much of the yellow box must be bright green to count as a button (percent). */
    public static final String GREEN_PCT = "green_pct";
    public static final int D_GREEN_PCT = 10;
    public static final int[] GREEN_STEPS = { 3, 5, 8, 10, 15, 20, 30, 40 };

    // ------------------------------------------------------------------ button samples (Enter vs Revive)
    /** Pattern of the text inside the green button, saved from the screen (a pattern, not a photo or text). */
    public static final String REF_ENTER = "ref_enter", REF_REVIVE = "ref_revive";
    /** How much a button must look like the Enter sample to be tapped (percent). */
    public static final String MIN_MATCH = "min_match";
    public static final int D_MIN_MATCH = 75;
    public static final int[] MATCH_STEPS = { 50, 60, 65, 70, 75, 80, 85, 90, 95 };
    /** The button is divided into this many small cells. */
    public static final int GRID_W = 24, GRID_H = 8;

    public static String encode(byte[] f) {
        StringBuilder sb = new StringBuilder(f.length * 2);
        for (byte b : f) {
            int v = b & 0xFF;
            sb.append(Character.forDigit(v >> 4, 16)).append(Character.forDigit(v & 15, 16));
        }
        return sb.toString();
    }

    /** A sample is saved (without decoding it). */
    public static boolean hasRef(SharedPreferences sp, String key) {
        String s = sp.getString(key, null);
        return s != null && s.length() == GRID_W * GRID_H * 2;
    }

    /** null when missing or damaged. */
    public static byte[] decode(String s) {
        if (s == null || s.length() != GRID_W * GRID_H * 2) return null;
        byte[] out = new byte[GRID_W * GRID_H];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(s.charAt(i * 2), 16), lo = Character.digit(s.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return null;
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    /**
     * How alike two patterns are (0..100). Only the parts that are NOT green (the text) count, so two different
     * buttons don't look alike just because both are green.
     */
    public static int similarity(byte[] a, byte[] b) {
        if (a == null || b == null || a.length != b.length) return -1;
        int diff = 0, mass = 0;
        for (int i = 0; i < a.length; i++) {
            int x = a[i] & 0xFF, y = b[i] & 0xFF;
            if (x > y) {
                diff += x - y;
                mass += x;
            } else {
                diff += y - x;
                mass += y;
            }
        }
        if (mass == 0) return 100;
        return (int) Math.max(0, Math.round(100.0 * (1.0 - (double) diff / mass)));
    }

    /** The captured picture is upside down (rare). */
    public static final String FLIP = "flip";

    // the yellow box (screen coordinates)
    public static final String BOX_X = "box_x", BOX_Y = "box_y", BOX_W = "box_w", BOX_H = "box_h";
    public static final String BOX_MX = "box_mx", BOX_MY = "box_my", BOX_SW = "box_sw", BOX_SH = "box_sh";

    // ------------------------------------------------------------------ Hold
    /** Keep holding while inside the bunker (the red Exit Bunker button shows). */
    public static final String HOLD_INSIDE = "hold_inside";
    /** Backup way of holding: one long press at a time instead of a joined press. Only you turn it on. */
    public static final String LONG_MODE = "long_mode";

    // ------------------------------------------------------------------ Tap
    /** Time from one tap to the next (ms). */
    public static final String AT_EVERY = "at_every";
    public static final int D_AT_EVERY = 200;
    public static final int[] AT_EVERY_STEPS = { 50, 80, 100, 150, 200, 250, 300, 400, 500, 750, 1000, 1500, 2000 };
    /** How long each tap presses (ms). */
    public static final String AT_PRESS = "at_press";
    public static final int D_AT_PRESS = 80;
    public static final int[] AT_PRESS_STEPS = { 20, 30, 50, 80, 100, 120, 150, 200, 300 };
    /** All tap points at the same time (true) or one after another (false). */
    public static final String AT_ALL = "at_all";

    // ------------------------------------------------------------------ points: H (hold), T (tap), J (joystick)
    public static final String HOLD = "hold", TAP = "tap", WALK = "walk";
    private static final int MAX_POINTS = 5;

    public static String pk(String kind, String field, int i) { return kind + "_" + field + "_" + i; }

    public static String countKey(String kind) { return kind + "_count"; }

    /** The joystick is one thing (two markers: J and J→), so its count is 0 or 1. */
    public static int max(String kind) { return WALK.equals(kind) ? 1 : MAX_POINTS; }

    public static int count(SharedPreferences sp, String kind) {
        return Math.max(0, Math.min(max(kind), sp.getInt(countKey(kind), WALK.equals(kind) ? 0 : 1)));
    }

    /** The points that have been placed (screen coordinates). */
    public static List<int[]> points(SharedPreferences sp, String kind) {
        int n = count(sp, kind);
        List<int[]> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int x = sp.getInt(pk(kind, "x", i), -1), y = sp.getInt(pk(kind, "y", i), -1);
            if (x >= 0 && y >= 0) out.add(new int[] { x, y });
        }
        return out;
    }

    /**
     * The joystick as {jx, jy, tx, ty}: J is where the thumb lands, J→ where it slides to (direction and speed).
     * null when it isn't set or its count is 0.
     */
    public static int[] walk(SharedPreferences sp) {
        if (count(sp, WALK) < 1) return null;
        int jx = sp.getInt(pk(WALK, "x", 0), -1), jy = sp.getInt(pk(WALK, "y", 0), -1);
        int tx = sp.getInt(pk(WALK, "x", 1), -1), ty = sp.getInt(pk(WALK, "y", 1), -1);
        if (jx < 0 || jy < 0 || tx < 0 || ty < 0) return null;
        return new int[] { jx, jy, tx, ty };
    }

    // ------------------------------------------------------------------ panel
    public static final String PANEL_SHOWN = "panel_shown";
    public static final String PANEL_X = "panel_x", PANEL_Y = "panel_y";
    /** The panel is shrunk to the small bar. */
    public static final String PANEL_MIN = "panel_min";
    /** The Settings part of the panel is open. */
    public static final String PANEL_SETTINGS = "panel_settings";

    /** The next value for a − / + button (also right when the current value lies between two steps). */
    public static int step(int[] steps, int cur, int dir) {
        if (dir > 0) {
            for (int s : steps) if (s > cur) return s;
            return cur;
        }
        for (int i = steps.length - 1; i >= 0; i--) if (steps[i] < cur) return steps[i];
        return cur;
    }
}
