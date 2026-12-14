package com.bunkerhelper;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Semua pengaturan disimpan otomatis di HP (SharedPreferences).
 *
 * - Pengaturan fitur disimpan PER PROFIL (satu file per profil). Profil "Utama" memakai file lama
 *   ("bunker_helper"), jadi pengaturan dari versi sebelumnya tetap ada.
 * - Pengaturan umum aplikasi (profil aktif, posisi panel, catatan error) ada di file "bh_app".
 */
public final class Prefs {
    private Prefs() { }

    // ------------------------------------------------------------------ profil
    private static final String APP_FILE = "bh_app";
    private static final String LEGACY_FILE = "bunker_helper";
    public static final String MAIN_PROFILE = "Utama";
    private static final String PROFILES = "profiles";   // "Utama|Farm|..."
    private static final String CURRENT = "current_profile";

    public static SharedPreferences app(Context c) {
        return c.getApplicationContext().getSharedPreferences(APP_FILE, Context.MODE_PRIVATE);
    }

    private static String fileOf(String profile) {
        return MAIN_PROFILE.equals(profile) ? LEGACY_FILE : "bhp_" + profile;
    }

    public static List<String> profiles(Context c) {
        List<String> out = new ArrayList<>();
        out.add(MAIN_PROFILE);
        for (String p : app(c).getString(PROFILES, "").split("\\|")) {
            String n = cleanName(p);
            if (!n.isEmpty() && !out.contains(n)) out.add(n);
        }
        return out;
    }

    public static String current(Context c) {
        String cur = app(c).getString(CURRENT, MAIN_PROFILE);
        return profiles(c).contains(cur) ? cur : MAIN_PROFILE;
    }

    public static void setCurrent(Context c, String name) {
        app(c).edit().putString(CURRENT, name).apply();
    }

    public static String cleanName(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (char ch : s.trim().toCharArray()) {
            if (Character.isLetterOrDigit(ch) || ch == ' ' || ch == '-' || ch == '_') sb.append(ch);
        }
        String r = sb.toString().trim();
        return r.length() > 30 ? r.substring(0, 30).trim() : r;
    }

    private static void saveList(Context c, List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String p : list) {
            if (MAIN_PROFILE.equals(p)) continue;
            if (sb.length() > 0) sb.append('|');
            sb.append(p);
        }
        app(c).edit().putString(PROFILES, sb.toString()).apply();
    }

    /** Buat profil baru dari salinan profil yang sedang dipakai. false = nama kosong / sudah ada. */
    public static boolean createProfile(Context c, String name) {
        name = cleanName(name);
        if (name.isEmpty()) return false;
        List<String> list = profiles(c);
        for (String p : list) if (p.equalsIgnoreCase(name)) return false;
        SharedPreferences src = get(c);
        SharedPreferences dst = c.getApplicationContext().getSharedPreferences(fileOf(name), Context.MODE_PRIVATE);
        SharedPreferences.Editor e = dst.edit().clear();
        for (Map.Entry<String, ?> en : src.getAll().entrySet()) {
            Object v = en.getValue();
            String k = en.getKey();
            if (v instanceof Boolean) e.putBoolean(k, (Boolean) v);
            else if (v instanceof Integer) e.putInt(k, (Integer) v);
            else if (v instanceof Long) e.putLong(k, (Long) v);
            else if (v instanceof Float) e.putFloat(k, (Float) v);
            else if (v instanceof String) e.putString(k, (String) v);
            else if (v instanceof Set) {
                @SuppressWarnings("unchecked") Set<String> set = (Set<String>) v;
                e.putStringSet(k, set);
            }
        }
        e.commit();
        list.add(name);
        saveList(c, list);
        setCurrent(c, name);
        return true;
    }

    /** Hapus profil (bukan "Utama"), lalu pindah ke "Utama". */
    public static boolean deleteProfile(Context c, String name) {
        if (MAIN_PROFILE.equals(name)) return false;
        List<String> list = profiles(c);
        if (!list.remove(name)) return false;
        c.getApplicationContext().getSharedPreferences(fileOf(name), Context.MODE_PRIVATE).edit().clear().commit();
        saveList(c, list);
        if (name.equals(current(c))) setCurrent(c, MAIN_PROFILE);
        return true;
    }

    /** Pengaturan profil yang sedang dipakai. */
    public static SharedPreferences get(Context c) {
        SharedPreferences sp = c.getApplicationContext().getSharedPreferences(fileOf(current(c)), Context.MODE_PRIVATE);
        migrate(sp);
        return sp;
    }

    // ------------------------------------------------------------------ titik ketuk (A, H, T, Q)
    /** Sekumpulan titik yang bisa digeser di layar. */
    public static final class Pts {
        public final String prefix, label, name;
        public final int max, color;

        Pts(String prefix, String label, String name, int max, int color) {
            this.prefix = prefix;
            this.label = label;
            this.name = name;
            this.max = max;
            this.color = color;
        }
    }

    /** Auto tap: A1..A5 (kunci lama "auto_x", "auto_x_1", ... tetap dipakai). */
    public static final Pts AUTO = new Pts("auto", "A", "Auto tap", 5, 0xCC1E88E5);
    /** Tahan: H1..H3. */
    public static final Pts HOLD = new Pts("hold", "H", "Tahan", 3, 0xCC8E24AA);
    /** Aturan 1 (kalau tidak mengetuk tulisannya): T1..T3. */
    public static final Pts R1P = new Pts("r1p", "T", "Aturan 1", 3, 0xCC43A047);
    /** Aturan 2: Q1..Q3 (Q1 = kunci lama "r2_x"). */
    public static final Pts R2P = new Pts("r2", "Q", "Aturan 2", 3, 0xCCE53935);
    public static final Pts[] ALL_PTS = { AUTO, HOLD, R1P, R2P };

    /** Kunci per titik: titik 0 memakai kunci lama ("auto_x"), titik berikutnya "auto_x_1", dst. */
    public static String pk(Pts p, String field, int i) {
        String b = p.prefix + "_" + field;
        return i == 0 ? b : b + "_" + i;
    }

    public static int count(SharedPreferences sp, Pts p) {
        return Math.max(1, Math.min(p.max, sp.getInt(p.prefix + "_count", 1)));
    }

    public static void setCount(SharedPreferences sp, Pts p, int n) {
        sp.edit().putInt(p.prefix + "_count", Math.max(1, Math.min(p.max, n))).apply();
    }

    /** Titik ke-i dalam koordinat layar, atau null kalau belum diatur. */
    public static int[] point(SharedPreferences sp, Pts p, int i) {
        int x = sp.getInt(pk(p, "x", i), -1), y = sp.getInt(pk(p, "y", i), -1);
        return (x < 0 || y < 0) ? null : new int[] { x, y };
    }

    /** Semua titik yang sudah diatur (urut). */
    public static List<int[]> points(SharedPreferences sp, Pts p) {
        List<int[]> out = new ArrayList<>();
        for (int i = 0; i < count(sp, p); i++) {
            int[] pt = point(sp, p, i);
            if (pt != null) out.add(pt);
        }
        return out;
    }

    /**
     * Nilai berikutnya untuk tombol - / +: langkah terdekat di atas (dir > 0) atau di bawah (dir < 0)
     * nilai sekarang. Juga benar kalau nilai sekarang ada di antara dua langkah.
     */
    public static int stepValue(int[] steps, int cur, int dir) {
        if (dir > 0) {
            for (int s : steps) if (s > cur) return s;
            return cur;
        }
        for (int i = steps.length - 1; i >= 0; i--) if (steps[i] < cur) return steps[i];
        return cur;
    }

    // ------------------------------------------------------------------ auto tap
    public static final String AUTO_INTERVAL = "auto_interval";
    public static final String AUTO_PRESS = "auto_press";
    public static final String AUTO_MODE = "auto_mode";     // 0 bergantian, 1 bersamaan
    public static final String AUTO_LIMIT = "auto_limit";   // 0 = terus
    public static final int D_AUTO_INTERVAL = 1000;
    public static final int D_AUTO_PRESS = 25;

    // ------------------------------------------------------------------ aturan 1: tulisan muncul
    public static final String R1_TEXT = "r1_text";
    public static final String R1_COOLDOWN = "r1_cooldown"; // jeda antar ketukan (mode ulang)
    public static final String R1_ONCE = "r1_once";
    public static final String R1_CONFIRM = "r1_confirm";
    public static final String R1_TARGET = "r1_target";     // 0 tengah tulisan, 1 titik T, 2 di samping tulisan
    public static final int T_TEXT = 0, T_POINTS = 1, T_BESIDE = 2;
    public static final String R1_OFF_X = "r1_off_x";       // dp ke KIRI dari tepi kiri tulisan
    public static final String R1_OFF_Y = "r1_off_y";       // dp ke bawah (negatif = ke atas)
    public static final int D_R1_OFF_X = 40;
    public static final String R1_PRESS = "r1_press";
    public static final String D_R1_TEXT = "enter bunker";
    public static final int D_R1_COOLDOWN = 1500;

    // ------------------------------------------------------------------ aturan 2: tulisan hilang
    public static final String R2_TEXT = "r2_text";
    public static final String R2_ABSENT = "r2_absent";
    public static final String R2_COOLDOWN = "r2_cooldown";
    public static final String R2_MAX = "r2_max";
    public static final String R2_SAFETY = "r2_safety";
    public static final String R2_PRESS = "r2_press";
    /** Q harus DIKETUK (bukan ditahan): menahan Q di game justru MENGHAPUS bunker. */
    public static final int D_R2_PRESS = 60;
    public static final int MAX_R2_PRESS = 300;
    public static final String D_R2_TEXT = "enter bunker|exit bunker";
    public static final int D_R2_ABSENT = 1000;
    public static final int D_R2_COOLDOWN = 3000;
    public static final int D_R2_MAX = 0;   // 0 = tanpa batas (Q gratis, jadi terus diketuk sampai bunker ada)

    // ------------------------------------------------------------------ area baca & OCR
    /** Area 1 memakai kunci lama "reg_*", area 2 memakai "reg2_*". */
    public static String rk(int area, String field) {
        return (area == 0 ? "reg_" : "reg2_") + field;
    }
    public static final String REG_ON = "reg_on";           // false = seluruh layar
    public static final String REG_SHARE = "reg_share";     // aturan 2 memakai area 1
    public static final String GATE_ON = "gate_on";         // cek warna hijau dulu
    /** Setelah aturan mengetuk, hasil baca layar diabaikan sebentar (bekas ketukan bisa menutupi tulisan). */
    public static final String BLIND_MS = "blind_ms";
    public static final int D_BLIND_MS = 1000;
    public static final String SCAN_MS = "scan_ms";
    public static final String ORIENT = "orient";           // 0 otomatis, 1 normal, 2 terbalik 180
    public static final int D_SCAN_MS = 100;

    // ------------------------------------------------------------------ hanya saat game aktif
    public static final String GAME_ONLY = "game_only";
    public static final String GAME_PKGS = "game_pkgs";
    public static final String D_GAME_PKGS = "com.roblox.client";

    // ------------------------------------------------------------------ jeda saat karakter mati
    public static final String DEATH_ON = "death_on";
    public static final String DEATH_TEXT = "death_text";
    public static final String DEATH_RESUME = "death_resume";
    public static final String D_DEATH_TEXT = "spectating|back next wave|back in";
    private static final String OLD_DEATH_TEXT = "you died|respawn|you are dead";
    public static final int D_DEATH_RESUME = 2000;

    // ------------------------------------------------------------------ umum (file "bh_app")
    public static final String PANEL_SHOWN = "panel_shown";
    public static final String PANEL_X = "panel_x";
    public static final String PANEL_Y = "panel_y";
    public static final String PANEL_MIN = "panel_min";      // panel diperkecil jadi indikator

    private static final String VER = "ver";

    private static void migrate(SharedPreferences sp) {
        int ver = sp.getInt(VER, 1);
        if (ver >= 8) return;
        SharedPreferences.Editor e = sp.edit();
        if (ver < 2) {
            e.putInt(SCAN_MS, D_SCAN_MS).putInt(R2_ABSENT, D_R2_ABSENT).putInt(R2_COOLDOWN, D_R2_COOLDOWN);
        }
        if (ver < 3 && OLD_DEATH_TEXT.equals(sp.getString(DEATH_TEXT, OLD_DEATH_TEXT))) {
            e.putString(DEATH_TEXT, D_DEATH_TEXT);
        }
        // versi 4: panel & posisi pindah ke file umum, R1_ON/R2_ON lama tidak dipakai lagi
        e.remove("r1_on").remove("r2_on").remove("auto_on");
        // versi 5: aturan 1 mengetuk DI SAMPING tulisan supaya bekas ketukan tidak menutupi tulisannya
        if (sp.getInt(R1_TARGET, T_TEXT) == T_TEXT) e.putInt(R1_TARGET, T_BESIDE);
        // versi 7: Q hanya diketuk singkat (menahan Q menghapus bunker); batalkan nilai panjang dari v14.4
        if (sp.getInt(R2_PRESS, D_R2_PRESS) > MAX_R2_PRESS) e.putInt(R2_PRESS, D_R2_PRESS);
        // versi 8: batas ketuk Q dihapus (bawaan lama 2 bisa macet setelah mati / respawn)
        if (ver < 8 && sp.getInt(R2_MAX, 2) == 2) e.putInt(R2_MAX, D_R2_MAX);
        e.putInt(VER, 8).commit();
    }
}
