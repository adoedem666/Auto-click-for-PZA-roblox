package com.pzaautomation;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/** Semua pengaturan, disimpan otomatis di perangkat. */
public final class Prefs {
    private Prefs() { }

    private static volatile SharedPreferences cached;

    /** Disimpan sekali: dipanggil berkali-kali per detik dari thread ketuk / rekam layar. */
    public static SharedPreferences get(Context c) {
        SharedPreferences sp = cached;
        if (sp == null) {
            sp = c.getApplicationContext().getSharedPreferences("pza", Context.MODE_PRIVATE);
            cached = sp;
        }
        return sp;
    }

    // ------------------------------------------------------------------ Auto Enter Bunker
    /** Lama jari menekan tombol Enter Bunker (ms). */
    public static final String TAP_MS = "tap_ms";
    public static final int D_TAP_MS = 120;
    public static final int[] TAP_STEPS = { 30, 50, 80, 100, 120, 150, 200, 250, 300, 400, 500 };

    /** Jeda wajib setelah setiap ketukan Enter Bunker; selama tombol masih terlihat, ketuk lagi setiap (ms). */
    public static final String RETRY_MS = "retry_ms";
    public static final int D_RETRY_MS = 1000;
    public static final int[] RETRY_STEPS = { 100, 150, 200, 250, 300, 400, 500, 750, 1000, 1500, 2000 };

    /** Periksa kotak setiap (ms). */
    public static final String CHECK_MS = "check_ms";
    public static final int D_CHECK_MS = 80;
    public static final int[] CHECK_STEPS = { 30, 50, 80, 100, 150, 200, 300 };

    /** Minimal bagian kotak yang hijau terang supaya dianggap tombol (persen). */
    public static final String GREEN_PCT = "green_pct";
    public static final int D_GREEN_PCT = 10;
    public static final int[] GREEN_STEPS = { 3, 5, 8, 10, 15, 20, 30, 40 };

    // ------------------------------------------------------------------ contoh tombol (Enter vs Revive)
    /** Pola tulisan di dalam tombol hijau, disimpan dari layar (bukan teks). */
    public static final String REF_ENTER = "ref_enter", REF_REVIVE = "ref_revive";
    /** Kemiripan minimal dengan contoh Enter Bunker supaya diketuk (persen). */
    public static final String MIN_MATCH = "min_match";
    public static final int D_MIN_MATCH = 75;
    public static final int[] MATCH_STEPS = { 50, 60, 65, 70, 75, 80, 85, 90, 95 };
    /** Ukuran pola: kotak-kotak kecil di dalam tombol. */
    public static final int GRID_W = 24, GRID_H = 8;

    public static String encode(byte[] f) {
        StringBuilder sb = new StringBuilder(f.length * 2);
        for (byte b : f) {
            int v = b & 0xFF;
            sb.append(Character.forDigit(v >> 4, 16)).append(Character.forDigit(v & 15, 16));
        }
        return sb.toString();
    }

    /** Ada contoh tersimpan (tanpa mengurai isinya). */
    public static boolean hasRef(SharedPreferences sp, String key) {
        String s = sp.getString(key, null);
        return s != null && s.length() == GRID_W * GRID_H * 2;
    }

    /** Contoh yang sudah diurai, diurai ulang hanya kalau isinya berubah (dulu tiap gambar, ~12x per detik). */
    public static final class RefCache {
        private String src;
        private byte[] val;

        public byte[] get(SharedPreferences sp, String key) {
            String s = sp.getString(key, null);
            //noinspection StringEquality : objek yang sama = belum berubah sejak terakhir diurai
            if (s != src) {
                src = s;
                val = decode(s);
            }
            return val;
        }
    }

    /** null kalau belum ada / rusak. */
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
     * Kemiripan dua pola (0..100). Hanya bagian yang BUKAN hijau (tulisan) yang dihitung,
     * jadi latar hijau yang sama tidak membuat dua tombol berbeda terlihat mirip.
     */
    public static int similarity(byte[] a, byte[] b) {
        if (a == null || b == null || a.length != b.length) return -1;
        long diff = 0, mass = 0;
        for (int i = 0; i < a.length; i++) {
            int x = a[i] & 0xFF, y = b[i] & 0xFF;
            diff += Math.abs(x - y);
            mass += Math.max(x, y);
        }
        if (mass == 0) return 100;
        return (int) Math.max(0, Math.round(100.0 * (1.0 - (double) diff / mass)));
    }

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
    /**
     * Perangkat ini membatalkan tahanan bersambung, jadi tahan = satu tekanan panjang. Diingat setelah terdeteksi
     * sekali (dulu dideteksi ulang tiap sesi, dengan 3 kali terpotong + jeda 2 detik). Bisa dimatikan di Lanjutan.
     */
    public static final String LONG_MODE = "long_mode";
    /** Setelah layar disentuh (atau tahanan dibatalkan Android): tunggu selama ini sebelum Hold / Jalan menekan lagi. */
    public static final String TOUCH_RESUME_MS = "touch_resume_ms";
    public static final int D_TOUCH_RESUME_MS = 1000;
    public static final int[] TOUCH_RESUME_STEPS = { 200, 300, 500, 700, 1000, 1500, 2000, 3000, 5000 };

    public static String hk(String field, int i) { return pk(HOLD, field, i); }

    public static int holdCount(SharedPreferences sp) { return count(sp, HOLD); }

    /** Titik tahan yang sudah diatur (koordinat layar). */
    public static List<int[]> holdPoints(SharedPreferences sp) { return points(sp, HOLD); }

    // ------------------------------------------------------------------ Auto tap
    public static final int MAX_TAP = 5;
    public static final String TAP_COUNT = "tap_count";
    /** Auto tap: jarak antar ketukan (ms). */
    public static final String AT_EVERY = "at_every";
    public static final int D_AT_EVERY = 200;
    public static final int[] AT_EVERY_STEPS = { 50, 80, 100, 150, 200, 250, 300, 400, 500, 750, 1000, 1500, 2000 };
    /** Auto tap: lama tiap tekanan (ms). */
    public static final String AT_PRESS = "at_press";
    public static final int D_AT_PRESS = 80;
    public static final int[] AT_PRESS_STEPS = { 20, 30, 50, 80, 100, 120, 150, 200, 300 };
    /** Auto tap: semua titik bersamaan (true) atau satu per satu bergantian (false). */
    public static final String AT_ALL = "at_all";

    // ------------------------------------------------------------------ titik H (tahan) / A (tap)
    public static final String HOLD = "hold", TAP = "tap"; // WALK ada di bawah

    public static String pk(String kind, String field, int i) { return kind + "_" + field + "_" + i; }

    public static int count(SharedPreferences sp, String kind) {
        return Math.max(0, Math.min(max(kind), sp.getInt(countKey(kind), WALK.equals(kind) ? 0 : 1)));
    }

    public static String countKey(String kind) {
        return HOLD.equals(kind) ? HOLD_COUNT : (TAP.equals(kind) ? TAP_COUNT : WALK_COUNT);
    }

    public static int max(String kind) {
        return HOLD.equals(kind) ? MAX_HOLD : (TAP.equals(kind) ? MAX_TAP : MAX_WALK);
    }

    // ------------------------------------------------------------------ joystick (Jalan)
    /** J (idx 0) = tempat jempol mendarat, J→ (idx 1) = tempat jempol digeser (arah + kecepatan). */
    public static final String WALK = "walk", WALK_COUNT = "walk_count";
    public static final int MAX_WALK = 1;

    /** {jx, jy, tx, ty} di layar, atau null kalau joystick belum diatur / dimatikan (0). */
    public static int[] walk(SharedPreferences sp) {
        if (count(sp, WALK) < 1) return null;
        int jx = sp.getInt(pk(WALK, "x", 0), -1), jy = sp.getInt(pk(WALK, "y", 0), -1);
        int tx = sp.getInt(pk(WALK, "x", 1), -1), ty = sp.getInt(pk(WALK, "y", 1), -1);
        if (jx < 0 || jy < 0 || tx < 0 || ty < 0) return null;
        return new int[] { jx, jy, tx, ty };
    }

    /** Titik yang sudah diatur (koordinat layar). */
    public static List<int[]> points(SharedPreferences sp, String kind) {
        List<int[]> out = new ArrayList<>();
        for (int i = 0; i < count(sp, kind); i++) {
            int x = sp.getInt(pk(kind, "x", i), -1), y = sp.getInt(pk(kind, "y", i), -1);
            if (x >= 0 && y >= 0) out.add(new int[] { x, y });
        }
        return out;
    }

    // ------------------------------------------------------------------ panel
    public static final String PANEL_SHOWN = "panel_shown";
    public static final String PANEL_X = "panel_x", PANEL_Y = "panel_y";
    public static final String PANEL_MIN = "panel_min";
    /** Bagian "Atur waktu" di panel terbuka (dipakai sampai 1.7; sekarang PANEL_SETTINGS). */
    public static final String PANEL_TIMES = "panel_times";
    /** Bagian "Pengaturan" di panel terbuka (bawaan: terlipat, supaya panel pendek saat bermain). */
    public static final String PANEL_SETTINGS = "panel_settings";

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
