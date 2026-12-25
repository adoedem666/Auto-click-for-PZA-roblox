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
        int from = sp.getInt(SCHEMA, 0);
        if (from >= 17) return;
        SharedPreferences.Editor e = sp.edit().putInt(SCHEMA, 17);
        // Up to 1.13 the app turned Long press mode on by itself after Android "cut" the hold 3 times. Those cuts came
        // from a bug in the app (fixed in 1.14), so go back to the normal mode once.
        if (from < 14) e.putBoolean(LONG_MODE, false);
        if (from < 16) toSpot(sp, e);
        // In 1.18 R was next to the Enter button. Now it belongs on Give up.
        int sw = sp.getInt(REVIVE_SW, 0), sh = sp.getInt(REVIVE_SH, 0);
        if (sw > 0 && sh > 0) {
            e.putInt(pk(REVIVE, "x", 0), Math.round(sw * R_X)).putInt(pk(REVIVE, "y", 0), Math.round(sh * R_Y));
        }
        e.remove(pk(REVIVE, "mx", 0)).remove(pk(REVIVE, "my", 0));
        e.apply();
    }

    /**
     * Up to 1.15 Enter compared the text in a yellow box with saved samples. Now it watches the colour of one spot (E).
     * E starts on the left part of the old box, which was around the button.
     */
    private static void toSpot(SharedPreferences sp, SharedPreferences.Editor e) {
        int w = sp.getInt("box_w", 0), h = sp.getInt("box_h", 0);
        if (w >= 10 && h >= 10 && !sp.contains(pk(ENTER, "x", 0))) {
            e.putInt(pk(ENTER, "x", 0), sp.getInt("box_x", 0) + w / 4)
                    .putInt(pk(ENTER, "y", 0), sp.getInt("box_y", 0) + h / 2)
                    .putInt(ENTER_SW, sp.getInt("box_sw", -1))
                    .putInt(ENTER_SH, sp.getInt("box_sh", -1));
        }
        for (String old : new String[] { "box_x", "box_y", "box_w", "box_h", "box_mx", "box_my", "box_sw", "box_sh",
                "ref_enter", "ref_revive", "min_match", "green_pct", "hold_inside" }) {
            e.remove(old);
        }
        e.remove(RETRY_MS); // it means something else now: starts at 0.6 s again
    }

    // ------------------------------------------------------------------ Enter
    /** How long the finger stays on the Enter Bunker button (ms). */
    public static final String TAP_MS = "tap_ms";
    public static final int D_TAP_MS = 120;
    public static final int[] TAP_STEPS = { 30, 50, 80, 100, 120, 150, 200, 250, 300, 400, 500 };

    /** The colour is still there after a tap, so the tap probably missed: tap again after this (ms). */
    public static final String RETRY_MS = "retry_ms";
    public static final int D_RETRY_MS = 600;
    /** Not shorter than 400: after a good tap the button can stay green for almost that long before it turns into Exit. */
    public static final int[] RETRY_STEPS = { 400, 500, 600, 750, 1000, 1500, 2000 };

    /** Shortest time between two looks at the spot (ms). It is looked at when the screen shows a new picture. */
    public static final String CHECK_MS = "check_ms";
    public static final int D_CHECK_MS = 30;
    public static final int[] CHECK_STEPS = { 20, 30, 50, 80, 100, 150, 200, 300 };

    /** E: the spot on the Enter Bunker button that is watched and tapped. Saved like the other markers, see pk(). */
    public static final String ENTER = "enter";
    /** The screen size E was placed on: it only counts for that size and direction. */
    public static final String ENTER_SW = "enter_sw", ENTER_SH = "enter_sh";
    /** The colour that means "Enter Bunker is showing" (0xRRGGBB), picked from the screen. */
    public static final String ENTER_COLOR = "enter_color";

    /** Where E is (screen coordinates), or null when it hasn't been placed. */
    public static int[] enterSpot(SharedPreferences sp) {
        int x = sp.getInt(pk(ENTER, "x", 0), -1), y = sp.getInt(pk(ENTER, "y", 0), -1);
        return x < 0 || y < 0 ? null : new int[] { x, y };
    }

    /**
     * R (optional): a spot on the grey Give up button, which only shows together with Revive. When E shows its colour and R
     * shows this grey, it is Revive: nothing is tapped. Its count is 0 (off) or 1.
     */
    public static final String REVIVE = "revive";
    public static final String REVIVE_SW = "revive_sw", REVIVE_SH = "revive_sh";

    /** The grey of the Give up button (0xRRGGBB). It can be picked again if the game ever changes it. */
    public static final String REVIVE_COLOR = "revive_color";
    private static final int D_REVIVE_COLOR = 0x485369;
    /** Where R starts: on Give up, left of its text (part of the screen width and height). */
    public static final float R_X = 0.448f, R_Y = 0.875f;

    public static int reviveColor(SharedPreferences sp) { return sp.getInt(REVIVE_COLOR, D_REVIVE_COLOR); }

    /** Where R is (screen coordinates), or null when it is off or hasn't been placed. */
    public static int[] reviveSpot(SharedPreferences sp) {
        List<int[]> p = points(sp, REVIVE);
        return p.isEmpty() ? null : p.get(0);
    }

    /** The picked colour (0xRRGGBB), or -1 when none was picked. */
    public static int enterColor(SharedPreferences sp) { return sp.getInt(ENTER_COLOR, -1); }

    /** The captured picture is upside down (rare). */
    public static final String FLIP = "flip";

    // ------------------------------------------------------------------ your touches
    /** Keep your touches out of the game while Hold, Walk or Tap is on (TouchLayer). */
    public static final String BLOCK = "block_touches";

    /** Everywhere the app puts a finger down: E, H, T and J (screen coordinates). */
    public static List<int[]> presses(SharedPreferences sp) {
        List<int[]> out = new ArrayList<>(points(sp, HOLD));
        out.addAll(points(sp, TAP));
        int[] e = enterSpot(sp), w = walk(sp);
        if (e != null) out.add(e);
        if (w != null) out.add(new int[] { w[0], w[1] });
        return out;
    }

    // ------------------------------------------------------------------ Hold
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

    /** On or off: the joystick (one thing with two markers, J and J→) and R. */
    private static boolean single(String kind) { return WALK.equals(kind) || REVIVE.equals(kind); }

    public static int max(String kind) { return single(kind) ? 1 : MAX_POINTS; }

    public static int count(SharedPreferences sp, String kind) {
        return Math.max(0, Math.min(max(kind), sp.getInt(countKey(kind), single(kind) ? 0 : 1)));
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
