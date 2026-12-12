package com.bunkerhelper;

import android.content.Context;
import android.content.SharedPreferences;

/** Semua pengaturan disimpan otomatis di HP (SharedPreferences). */
public final class Prefs {
    private Prefs() { }

    public static final String R1_ON = "r1_on";
    public static final String R1_TEXT = "r1_text";
    public static final String R1_COOLDOWN = "r1_cooldown";

    public static final String R2_ON = "r2_on";
    public static final String R2_TEXT = "r2_text";
    public static final String R2_ABSENT = "r2_absent";
    public static final String R2_COOLDOWN = "r2_cooldown";
    public static final String R2_X = "r2_x";      // titik ketuk (layar)
    public static final String R2_Y = "r2_y";
    public static final String R2_MX = "r2_mx";    // posisi jendela penanda
    public static final String R2_MY = "r2_my";

    public static final String AUTO_ON = "auto_on";
    public static final String AUTO_INTERVAL = "auto_interval";
    public static final String AUTO_X = "auto_x";
    public static final String AUTO_Y = "auto_y";
    public static final String AUTO_MX = "auto_mx";
    public static final String AUTO_MY = "auto_my";
    /** Jumlah titik auto tap (A1..A5). Diketuk bergantian dalam satu putaran, lalu jeda AUTO_INTERVAL. */
    public static final String AUTO_COUNT = "auto_count";
    public static final int AUTO_MAX = 5;

    /** Kunci per titik auto tap: titik 0 (A1) memakai kunci lama ("auto_x"), titik berikutnya "auto_x_1", dst. */
    public static String ak(String base, int i) {
        return i == 0 ? base : base + "_" + i;
    }

    public static int autoCount(SharedPreferences sp) {
        return Math.max(1, Math.min(AUTO_MAX, sp.getInt(AUTO_COUNT, 1)));
    }

    /** Berapa titik auto tap yang sudah diberi posisi. */
    public static int autoSetCount(SharedPreferences sp) {
        int n = 0;
        for (int i = 0; i < autoCount(sp); i++) {
            if (sp.getInt(ak(AUTO_X, i), -1) >= 0 && sp.getInt(ak(AUTO_Y, i), -1) >= 0) n++;
        }
        return n;
    }

    public static final String SCAN_MS = "scan_ms";

    // area baca (koordinat layar) + ukuran layar saat area disimpan
    public static final String REG_ON = "reg_on";
    public static final String REG_X = "reg_x";
    public static final String REG_Y = "reg_y";
    public static final String REG_W = "reg_w";
    public static final String REG_H = "reg_h";
    public static final String REG_MX = "reg_mx";
    public static final String REG_MY = "reg_my";
    public static final String REG_SW = "reg_sw";
    public static final String REG_SH = "reg_sh";

    public static final String GATE_ON = "gate_on";   // cek warna hijau dulu
    public static final String ORIENT = "orient";      // 0 otomatis, 1 normal, 2 terbalik 180
    public static final String VER = "ver";

    // jeda auto tap saat karakter mati
    public static final String DEATH_ON = "death_on";
    public static final String DEATH_TEXT = "death_text";
    public static final String DEATH_RESUME = "death_resume";
    public static final String D_DEATH_TEXT = "spectating|back next wave|back in";
    private static final String OLD_DEATH_TEXT = "you died|respawn|you are dead";
    public static final int D_DEATH_RESUME = 2000;

    public static final String PANEL_SHOWN = "panel_shown"; // panel sedang ditampilkan (untuk dipulihkan)
    public static final String PANEL_X = "panel_x";
    public static final String PANEL_Y = "panel_y";

    public static final String D_R1_TEXT = "enter bunker";
    public static final String D_R2_TEXT = "enter bunker|exit bunker";
    public static final int D_R1_COOLDOWN = 1500;
    public static final int D_R2_ABSENT = 1000;
    public static final int D_R2_COOLDOWN = 3000;
    public static final int D_AUTO_INTERVAL = 1000;
    public static final int D_SCAN_MS = 100;
    public static final int R2_MAX_TAPS = 2; // maks ketuk Q sebelum tulisan bunker terlihat lagi

    public static SharedPreferences get(Context c) {
        SharedPreferences sp = c.getApplicationContext().getSharedPreferences("bunker_helper", Context.MODE_PRIVATE);
        if (sp.getInt(VER, 1) < 2) {
            // versi 2: nilai bawaan baru yang lebih cepat
            sp.edit()
                    .putInt(SCAN_MS, D_SCAN_MS)
                    .putInt(R2_ABSENT, D_R2_ABSENT)
                    .putInt(R2_COOLDOWN, D_R2_COOLDOWN)
                    .putInt(VER, 2)
                    .commit();
        }
        if (sp.getInt(VER, 1) < 3) {
            // versi 3: tulisan mati sesuai game (layar "Spectating ... / Back next wave / Back in N waves")
            SharedPreferences.Editor e = sp.edit();
            if (OLD_DEATH_TEXT.equals(sp.getString(DEATH_TEXT, OLD_DEATH_TEXT))) e.putString(DEATH_TEXT, D_DEATH_TEXT);
            e.putInt(VER, 3).commit();
        }
        return sp;
    }
}
