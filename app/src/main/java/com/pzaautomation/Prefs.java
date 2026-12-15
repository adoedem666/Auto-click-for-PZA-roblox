package com.pzaautomation;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/** Semua pengaturan, disimpan otomatis di perangkat. */
public final class Prefs {
    private Prefs() { }

    public static SharedPreferences get(Context c) {
        return c.getApplicationContext().getSharedPreferences("pza", Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------ Auto Enter Bunker
    /** Lama jari menekan tombol Enter Bunker (ms). */
    public static final String TAP_MS = "tap_ms";
    public static final int D_TAP_MS = 120;
    public static final int[] TAP_STEPS = { 30, 50, 80, 100, 120, 150, 200, 250, 300, 400, 500 };

    /** Selama tombol masih hijau, ketuk lagi setiap (ms). */
    public static final String RETRY_MS = "retry_ms";
    public static final int D_RETRY_MS = 300;
    public static final int[] RETRY_STEPS = { 100, 150, 200, 250, 300, 400, 500, 750, 1000, 1500, 2000 };

    /** Periksa kotak setiap (ms). */
    public static final String CHECK_MS = "check_ms";
    public static final int D_CHECK_MS = 80;
    public static final int[] CHECK_STEPS = { 30, 50, 80, 100, 150, 200, 300 };

    /** Minimal bagian kotak yang hijau terang supaya dianggap tombol (persen). */
    public static final String GREEN_PCT = "green_pct";
    public static final int D_GREEN_PCT = 10;
    public static final int[] GREEN_STEPS = { 3, 5, 8, 10, 15, 20, 30, 40 };

    /** Gambar rekaman terbalik 180 derajat (jarang; hanya kalau kotak tidak pernah melihat tombol). */
    public static final String FLIP = "flip";

    // kotak tempat tombol muncul (koordinat layar)
    public static final String BOX_X = "box_x", BOX_Y = "box_y", BOX_W = "box_w", BOX_H = "box_h";
    public static final String BOX_MX = "box_mx", BOX_MY = "box_my", BOX_SW = "box_sw", BOX_SH = "box_sh";

    // ------------------------------------------------------------------ Auto hold
    public static final int MAX_HOLD = 5;
    public static final String HOLD_COUNT = "hold_count";
    /** Tetap menahan saat di dalam bunker (tombol merah Exit Bunker terlihat). */
    public static final String HOLD_INSIDE = "hold_inside";

    public static String hk(String field, int i) { return "hold_" + field + "_" + i; }

    public static int holdCount(SharedPreferences sp) {
        return Math.max(0, Math.min(MAX_HOLD, sp.getInt(HOLD_COUNT, 1)));
    }

    /** Titik tahan yang sudah diatur (koordinat layar). */
    public static List<int[]> holdPoints(SharedPreferences sp) {
        List<int[]> out = new ArrayList<>();
        for (int i = 0; i < holdCount(sp); i++) {
            int x = sp.getInt(hk("x", i), -1), y = sp.getInt(hk("y", i), -1);
            if (x >= 0 && y >= 0) out.add(new int[] { x, y });
        }
        return out;
    }

    // ------------------------------------------------------------------ panel
    public static final String PANEL_SHOWN = "panel_shown";
    public static final String PANEL_X = "panel_x", PANEL_Y = "panel_y";
    public static final String PANEL_MIN = "panel_min";

    /** Langkah berikutnya untuk tombol - / + (benar juga kalau nilai di antara dua langkah). */
    public static int step(int[] steps, int cur, int dir) {
        if (dir > 0) {
            for (int s : steps) if (s > cur) return s;
            return cur;
        }
        for (int i = steps.length - 1; i >= 0; i--) if (steps[i] < cur) return steps[i];
        return cur;
    }
}
