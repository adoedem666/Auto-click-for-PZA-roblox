package com.bunkerhelper;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.StatusBarManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Layar aplikasi: status, persiapan, profil, dan pengaturan semua fitur.
 * Semua perubahan langsung tersimpan ke profil yang sedang dipakai.
 */
public class MainActivity extends Activity {

    // warna (tema gelap, sama dengan panel)
    private static final int BG = 0xFF121212, CARD = 0xFF1E1E1E, STROKE = 0xFF2E2E2E, BTN = 0xFF2C2C2C;
    private static final int TXT = 0xFFFFFFFF, SEC = 0xFFB3B3B3, MUTED = 0xFF8A8A8A;
    private static final int GREEN = 0xFF2E7D32, GREEN_T = 0xFF81C784, RED_T = 0xFFEF9A9A, ORANGE_T = 0xFFFFB74D;
    private static final int SEL = 0xFF1565C0;

    private SharedPreferences sp;
    private final Handler h = new Handler(Looper.getMainLooper());

    /** Kolom yang perlu diisi ulang saat profil berganti. */
    private interface Bound { void load(); }
    private final List<Bound> bounds = new ArrayList<>();

    private TextView crashWarn, profileName, setupTitle, setupChevron, logText, infoText, liveText, errText, gameNow;
    private LinearLayout setupBody, offsetBox;
    private final TextView[] stDot = new TextView[4], stLine = new TextView[4];
    private TextView stepA11y, stepNotif, stepPts, captureLine;
    private TextView a11yBtn, restrictedBtn, notifBtn;
    private ImageView debugImage;
    private android.graphics.Bitmap shownBitmap;
    private boolean setupOpen = false, setupForced = false;
    private int shownLogVersion = -1;

    private final Runnable refresher = new Runnable() {
        @Override public void run() {
            refreshStatus();
            h.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashLog.install(this);
        sp = Prefs.get(this);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(18), dp(16), dp(40));
        scroll.addView(root);
        setContentView(scroll);

        // ---------------------------------------------------------- judul + profil
        LinearLayout top = row(root);
        TextView title = text(top, "Bunker Helper", 22, TXT, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        text(top, "v" + versionName(), 12, MUTED, false);

        crashWarn = text(root, "", 13, RED_T, true);
        crashWarn.setPadding(0, dp(8), 0, 0);
        crashWarn.setVisibility(View.GONE);

        LinearLayout prof = card(root, 10);
        LinearLayout pr = row(prof);
        LinearLayout pcol = new LinearLayout(this);
        pcol.setOrientation(LinearLayout.VERTICAL);
        pr.addView(pcol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        text(pcol, "Profil", 12, MUTED, false);
        profileName = text(pcol, "", 16, TXT, true);
        pr.addView(chip("Ganti", BTN, v -> pickProfile()), wrapLp(0));
        pr.addView(chip("Baru", BTN, v -> newProfile()), wrapLp(6));
        pr.addView(chip("Hapus", BTN, v -> deleteProfile()), wrapLp(6));

        // ---------------------------------------------------------- status langsung
        LinearLayout stCard = card(root, 10);
        text(stCard, "Status", 12, MUTED, false);
        for (int r = 0; r < 2; r++) {
            LinearLayout line = row(stCard);
            for (int c = 0; c < 2; c++) {
                int f = r * 2 + c;
                LinearLayout cell = new LinearLayout(this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setPadding(0, dp(6), dp(6), dp(2));
                LinearLayout nameRow = row(cell);
                stDot[f] = text(nameRow, "●", 12, MUTED, false);
                TextView n = text(nameRow, State.NAMES[f], 14, TXT, true);
                n.setPadding(dp(6), 0, 0, 0);
                stLine[f] = text(cell, "", 12, SEC, false);
                stLine[f].setSingleLine(true);
                stLine[f].setEllipsize(TextUtils.TruncateAt.END);
                line.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            }
        }
        captureLine = text(stCard, "", 12, MUTED, false);
        captureLine.setPadding(0, dp(6), 0, 0);

        TextView show = chip("Tampilkan panel di atas game", GREEN, v -> openPanel());
        show.setTextSize(16);
        show.setPadding(dp(12), dp(14), dp(12), dp(14));
        root.addView(show, fillLp(12));
        TextView stop = chip("Hentikan semua", BTN, v -> stopAll());
        root.addView(stop, fillLp(8));
        text(root, "Di dalam game: ketuk kartu di panel untuk nyala / mati. Tombol — mengecilkan panel menjadi bar "
                + "titik-titik; ketuk bar untuk menu cepat, tahan dan geser untuk memindahkan.", 12, MUTED, false)
                .setPadding(dp(2), dp(8), dp(2), 0);

        // ---------------------------------------------------------- persiapan
        LinearLayout setup = card(root, 14);
        LinearLayout sh = row(setup);
        setupTitle = text(sh, "Persiapan", 16, TXT, true);
        setupTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        setupChevron = text(sh, "▾", 16, SEC, false);
        sh.setOnClickListener(v -> { setupForced = true; setupOpen = !setupOpen; refreshStatus(); });
        setupBody = new LinearLayout(this);
        setupBody.setOrientation(LinearLayout.VERTICAL);
        setup.addView(setupBody);

        stepA11y = step(setupBody, "1");
        LinearLayout ar = row(setupBody);
        a11yBtn = chip("Buka Aksesibilitas", BTN, v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        restrictedBtn = chip("Izinkan setelan terbatas", BTN, v -> startActivity(
                new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))));
        ar.addView(a11yBtn, weightLp(0));
        ar.addView(restrictedBtn, weightLp(6));
        hint(setupBody, "Tidak bisa dinyalakan (abu-abu / \"setelan terbatas\")? Tekan \"Izinkan setelan terbatas\", "
                + "titik tiga di kanan atas, pilih \"Izinkan setelan terbatas\", lalu coba lagi.");
        stepNotif = step(setupBody, "2");
        notifBtn = chip("Izinkan notifikasi", BTN, v -> {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, 7);
        });
        setupBody.addView(notifBtn, fillLp(4));
        stepPts = step(setupBody, "3");
        hint(setupBody, "Titik diatur di dalam game: panel > Atur titik & area.");
        TextView tileTitle = text(setupBody, "Tombol cepat (disarankan)", 14, TXT, true);
        tileTitle.setPadding(0, dp(12), 0, 0);
        hint(setupBody, "Di dalam game, tarik layar dari atas dan ketuk \"Bunker Helper\": panel muncul tanpa keluar game.");
        if (Build.VERSION.SDK_INT >= 33) {
            setupBody.addView(chip("Tambah tombol cepat", BTN, v -> addTile()), fillLp(4));
        } else {
            hint(setupBody, "Tambahkan manual: tarik panel notifikasi, tekan ikon pensil / edit, lalu seret \"Bunker Helper\" ke atas.");
        }

        // ---------------------------------------------------------- auto tap
        LinearLayout s1 = section(root, "Auto tap", "Ketuk titik A berulang");
        stepper(s1, "Jeda antar ketukan", Prefs.AUTO_INTERVAL, Prefs.D_AUTO_INTERVAL,
                new int[] { 50, 75, 100, 150, 200, 250, 300, 400, 500, 600, 700, 800, 900, 1000,
                        1200, 1500, 2000, 2500, 3000, 4000, 5000, 7500, 10000 }, "ms");
        stepper(s1, "Lama jari menekan", Prefs.AUTO_PRESS, Prefs.D_AUTO_PRESS,
                new int[] { 10, 15, 25, 40, 60, 100, 150, 250, 500, 1000 }, "ms");
        choice(s1, "Kalau ada beberapa titik A", Prefs.AUTO_MODE, 0,
                new String[] { "Bergantian: A1, lalu A2, ... (satu titik per ketukan)", "Bersamaan: semua titik sekaligus" }, null);
        stepper(s1, "Berhenti setelah", Prefs.AUTO_LIMIT, 0,
                new int[] { 0, 10, 25, 50, 100, 200, 500, 1000, 5000 }, "kali");

        // ---------------------------------------------------------- tahan
        LinearLayout s2 = section(root, "Tahan", "Jari ditahan di titik H");
        hint(s2, "Menahan titik H1..H3 terus sampai dimatikan (misalnya tombol jalan). Saat game tidak aktif atau "
                + "karakter mati, jari dilepas dulu lalu ditahan lagi.\n\nSaat Anda sendiri menyentuh layar "
                + "(termasuk panel), tahanan dilepas dulu dan baru ditahan lagi 2 detik setelah Anda berhenti menyentuh, "
                + "supaya sentuhan Anda tidak terpotong."); 

        // ---------------------------------------------------------- aturan 1
        LinearLayout s3 = section(root, "Aturan 1", "Ketuk saat tulisan muncul");
        field(s3, "Tulisan yang ditunggu (pisahkan dengan |)", Prefs.R1_TEXT, Prefs.D_R1_TEXT);
        offsetBox = new LinearLayout(this);
        offsetBox.setOrientation(LinearLayout.VERTICAL);
        choice(s3, "Yang diketuk", Prefs.R1_TARGET, Prefs.T_BESIDE,
                new String[] { "Tengah tulisannya", "Titik T1..T3 (atur di panel)", "Di samping tulisan (disarankan)" },
                v -> updateOffsetBox());
        s3.addView(offsetBox);
        stepper(offsetBox, "Geser ke kiri dari tulisan", Prefs.R1_OFF_X, Prefs.D_R1_OFF_X,
                new int[] { 0, 10, 20, 30, 40, 50, 60, 80, 100, 120, 150 }, "dp");
        stepper(offsetBox, "Geser ke bawah (minus = atas)", Prefs.R1_OFF_Y, 0,
                new int[] { -60, -40, -30, -20, -10, 0, 10, 20, 30, 40, 60 }, "dp");
        hint(offsetBox, "Mengetuk tombol / ikon di kiri tulisan, jadi tulisannya tidak tertutup bekas ketukan "
                + "dan tetap bisa dibaca.");
        toggle(s3, "Sekali per kemunculan", "Lalu tunggu tulisan hilang. Mati: diketuk berulang selama terlihat.",
                Prefs.R1_ONCE, false);
        toggle(s3, "Pastikan dulu (terbaca 2x)", "Mencegah salah ketuk karena salah baca sekali.", Prefs.R1_CONFIRM, true);
        stepper(s3, "Jeda antar ketukan", Prefs.R1_COOLDOWN, Prefs.D_R1_COOLDOWN,
                new int[] { 300, 500, 750, 1000, 1500, 2000, 3000, 5000 }, "ms");
        stepper(s3, "Lama jari menekan", Prefs.R1_PRESS, 60, new int[] { 15, 25, 40, 60, 100, 150, 250 }, "ms");
        hint(s3, "Ada titik / lingkaran putih di tempat ketukan? Matikan \"Tampilkan ketukan\" dan "
                + "\"Lokasi penunjuk\" di Opsi pengembang.");

        // ---------------------------------------------------------- aturan 2
        LinearLayout s4 = section(root, "Aturan 2", "Ketuk Q saat tulisan hilang");
        field(s4, "Tulisan yang menandakan bunker ada (pisahkan dengan |)", Prefs.R2_TEXT, Prefs.D_R2_TEXT);
        stepper(s4, "Dianggap hilang setelah", Prefs.R2_ABSENT, Prefs.D_R2_ABSENT,
                new int[] { 300, 500, 750, 1000, 1500, 2000, 3000, 5000, 8000 }, "ms");
        stepper(s4, "Jeda sebelum ketuk lagi", Prefs.R2_COOLDOWN, Prefs.D_R2_COOLDOWN,
                new int[] { 500, 1000, 1500, 2000, 3000, 5000, 8000, 10000 }, "ms");
        stepper(s4, "Maks ketuk sampai terlihat lagi", Prefs.R2_MAX, Prefs.D_R2_MAX,
                new int[] { 1, 2, 3, 4, 5, 8, 10, 20 }, "kali");
        toggle(s4, "Pengaman", "Baru boleh mengetuk setelah tulisan pernah terlihat sejak dinyalakan.",
                Prefs.R2_SAFETY, false);
        stepper(s4, "Lama menahan Q", Prefs.R2_PRESS, Prefs.D_R2_PRESS,
                new int[] { 60, 100, 250, 500, 750, 1000, 1250, 1500, 2000, 2500, 3000 }, "ms");
        hint(s4, "Skill Bunker di game harus DITAHAN (tulisan \"Hold\" di tombol Q). Kalau bunker tidak terpasang, "
                + "naikkan nilai ini.");
        hint(s4, "Titik Q (tombol skill Bunker) diatur di panel. Kalau ada beberapa titik Q, diketuk berurutan.");

        // ---------------------------------------------------------- area & baca layar
        LinearLayout s5 = section(root, "Area dan baca layar", "Kotak kuning, cek hijau, kecepatan");
        toggle(s5, "Hanya baca area pilihan", "Kotak kuning. Mati: seluruh layar dibaca (lebih berat).", Prefs.REG_ON, true);
        toggle(s5, "Aturan 2 memakai area 1", "Mati: aturan 2 punya kotak sendiri (Area baca 2).", Prefs.REG_SHARE, true);
        toggle(s5, "Cek warna tombol dulu", "Tidak ada tombol hijau / merah di kotak = tidak ada tulisan, tanpa membaca. Hemat baterai.",
                Prefs.GATE_ON, true);
        stepper(s5, "Abaikan bacaan setelah mengetuk", Prefs.BLIND_MS, Prefs.D_BLIND_MS,
                new int[] { 0, 300, 500, 750, 1000, 1500, 2000, 3000 }, "ms");
        hint(s5, "Sesaat setelah aturan 1 / 2 mengetuk, bekas ketukan bisa menutupi tulisan. "
                + "Selama waktu ini hasil baca tidak dipakai.");
        stepper(s5, "Periksa layar setiap", Prefs.SCAN_MS, Prefs.D_SCAN_MS,
                new int[] { 50, 100, 150, 200, 300, 500, 1000 }, "ms");

        // ---------------------------------------------------------- hanya saat game
        LinearLayout s6 = section(root, "Hanya saat game aktif", "Jeda saat pindah aplikasi");
        toggle(s6, "Jeda saat game tidak di depan", "Tidak ada ketukan dan layar tidak dibaca. Lanjut sendiri saat kembali.",
                Prefs.GAME_ONLY, true);
        field(s6, "Nama paket game (pisahkan dengan |)", Prefs.GAME_PKGS, Prefs.D_GAME_PKGS);
        gameNow = hint(s6, "-");

        // ---------------------------------------------------------- jeda saat mati
        LinearLayout s7 = section(root, "Jeda saat karakter mati", "Untuk auto tap dan tahan");
        toggle(s7, "Jeda saat mati", "Kalau tulisan di bawah terlihat, auto tap dan tahan berhenti sementara. Butuh rekam layar.",
                Prefs.DEATH_ON, true);
        field(s7, "Tulisan saat mati (pisahkan dengan |)", Prefs.DEATH_TEXT, Prefs.D_DEATH_TEXT);
        stepper(s7, "Lanjut setelah tulisan hilang", Prefs.DEATH_RESUME, Prefs.D_DEATH_RESUME,
                new int[] { 500, 1000, 1500, 2000, 3000, 5000 }, "ms");

        // ---------------------------------------------------------- catatan
        LinearLayout s8 = section(root, "Catatan kejadian", "Apa yang diketuk dan kenapa");
        logText = text(s8, "-", 12, SEC, false);
        logText.setTypeface(Typeface.MONOSPACE);
        logText.setTextIsSelectable(true);
        LinearLayout lr = row(s8);
        lr.addView(chip("Salin", BTN, v -> copy("Bunker Helper log", State.logTail(300))), weightLp(0));
        lr.addView(chip("Bersihkan", BTN, v -> { State.clearLog(); refreshStatus(); }), weightLp(6));

        // ---------------------------------------------------------- lanjutan
        LinearLayout s9 = section(root, "Lanjutan", "Arah gambar, yang dilihat aplikasi, error");
        choice(s9, "Arah gambar rekaman", Prefs.ORIENT, 0,
                new String[] { "Otomatis (disarankan)", "Normal", "Terbalik 180 derajat" }, null);
        TextView seen = text(s9, "Yang dilihat aplikasi", 14, TXT, true);
        seen.setPadding(0, dp(14), 0, 0);
        infoText = hint(s9, "-");
        debugImage = new ImageView(this);
        debugImage.setAdjustViewBounds(true);
        debugImage.setBackgroundColor(0xFF2A2A2A);
        s9.addView(debugImage, fillLp(4));
        hint(s9, "Bagian layar yang terakhir dibaca. Tulisannya harus tegak (tidak terbalik).");
        liveText = text(s9, "-", 12, SEC, false);
        TextView errTitle = text(s9, "Catatan error", 14, TXT, true);
        errTitle.setPadding(0, dp(14), 0, 0);
        errText = text(s9, "-", 11, SEC, false);
        errText.setTextIsSelectable(true);
        LinearLayout er = row(s9);
        er.addView(chip("Salin catatan error", BTN, v -> copy("Bunker Helper error", errorReport())), weightLp(0));
        er.addView(chip("Hapus", BTN, v -> { CrashLog.clear(this); toast("Catatan error dihapus."); }), weightLp(6));
    }

    @Override
    protected void onResume() {
        super.onResume();
        bindAll();
        h.post(refresher);
    }

    @Override
    protected void onPause() {
        h.removeCallbacks(refresher);
        super.onPause();
    }

    private void bindAll() {
        sp = Prefs.get(this);
        profileName.setText(Prefs.current(this));
        for (Bound b : bounds) b.load();
        updateOffsetBox();
    }

    private void updateOffsetBox() {
        if (offsetBox == null || sp == null) return;
        offsetBox.setVisibility(sp.getInt(Prefs.R1_TARGET, Prefs.T_BESIDE) == Prefs.T_BESIDE ? View.VISIBLE : View.GONE);
    }

    // ================================================================== kontrol pengaturan

    /** Baris: nama, lalu tombol  -  nilai  +. Ketuk nilai untuk mengetik angka sendiri. */
    private void stepper(LinearLayout parent, String label, final String key, final int def, final int[] steps, final String unit) {
        LinearLayout r = row(parent);
        r.setPadding(0, dp(8), 0, dp(2));
        TextView l = text(r, label, 14, TXT, false);
        l.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView val = new TextView(this);
        val.setTextSize(14);
        val.setTextColor(TXT);
        val.setTypeface(Typeface.DEFAULT_BOLD);
        val.setGravity(Gravity.CENTER);
        val.setMinWidth(dp(78));
        final Bound load = () -> val.setText(fmtVal(sp.getInt(key, def), unit));
        View.OnClickListener step = v -> {
            haptic(v);
            int dir = (Integer) v.getTag();
            sp.edit().putInt(key, Prefs.stepValue(steps, sp.getInt(key, def), dir)).apply();
            load.load();
        };
        TextView minus = chip("−", BTN, step);
        minus.setTag(-1);
        TextView plus = chip("+", BTN, step);
        plus.setTag(1);
        val.setOnClickListener(v -> askNumber(label, key, def, steps[0], unit, load));
        r.addView(minus, wrapLp(6));
        r.addView(val, wrapLp(0));
        r.addView(plus, wrapLp(0));
        bounds.add(load);
    }

    private void askNumber(String label, String key, int def, int min, String unit, Bound after) {
        final EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | (min < 0 ? InputType.TYPE_NUMBER_FLAG_SIGNED : 0));
        e.setText(String.valueOf(sp.getInt(key, def)));
        e.setSelectAllOnFocus(true);
        new AlertDialog.Builder(this)
                .setTitle(label + " (" + unit + ")")
                .setView(e)
                .setPositiveButton("Simpan", (d, w) -> {
                    try {
                        int v = Math.max(min, Integer.parseInt(e.getText().toString().trim()));
                        sp.edit().putInt(key, v).apply();
                        after.load();
                    } catch (Exception ex) {
                        toast("Angka tidak valid.");
                    }
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private static String fmtVal(int v, String unit) {
        if ("ms".equals(unit)) return v + " ms";
        if ("kali".equals(unit) && v == 0) return "terus";
        return v + " " + unit;
    }

    private void toggle(LinearLayout parent, String label, String desc, final String key, final boolean def) {
        LinearLayout r = row(parent);
        r.setPadding(0, dp(10), 0, dp(2));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        text(col, label, 14, TXT, false);
        if (desc != null) text(col, desc, 12, MUTED, false);
        final Switch sw = new Switch(this);
        r.addView(sw, wrapLp(10));
        final boolean[] loading = { false };
        sw.setOnCheckedChangeListener((b, on) -> {
            if (!loading[0]) sp.edit().putBoolean(key, on).apply();
        });
        r.setOnClickListener(v -> sw.toggle());
        bounds.add(() -> {
            loading[0] = true;
            sw.setChecked(sp.getBoolean(key, def));
            loading[0] = false;
        });
    }

    /** Pilihan satu dari beberapa (daftar tombol, yang dipilih berwarna). */
    private void choice(LinearLayout parent, String label, final String key, final int def, String[] options,
                        final View.OnClickListener after) {
        TextView l = text(parent, label, 13, SEC, false);
        l.setPadding(0, dp(10), 0, dp(2));
        final TextView[] opts = new TextView[options.length];
        final Bound load = () -> {
            int cur = sp.getInt(key, def);
            for (int i = 0; i < opts.length; i++) {
                boolean on = i == cur;
                opts[i].setBackground(rounded(on ? SEL : BTN, 8));
                opts[i].setText((on ? "◉  " : "○  ") + opts[i].getTag());
            }
        };
        for (int i = 0; i < options.length; i++) {
            final int k = i;
            TextView o = chip(options[i], BTN, v -> {
                haptic(v);
                sp.edit().putInt(key, k).apply();
                load.load();
                if (after != null) after.onClick(v);
            });
            o.setTag(options[i]);
            o.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            o.setTypeface(Typeface.DEFAULT);
            opts[i] = o;
            parent.addView(o, fillLp(4));
        }
        bounds.add(load);
    }

    private void field(LinearLayout parent, String label, final String key, final String def) {
        TextView l = text(parent, label, 13, SEC, false);
        l.setPadding(0, dp(10), 0, 0);
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setTextColor(TXT);
        e.setHintTextColor(MUTED);
        e.setTextSize(15);
        parent.addView(e, fillLp(0));
        final boolean[] loading = { false };
        e.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                if (!loading[0]) sp.edit().putString(key, s.toString().trim()).apply();
            }
        });
        bounds.add(() -> {
            loading[0] = true;
            e.setText(sp.getString(key, def));
            loading[0] = false;
        });
    }

    // ================================================================== profil

    private void afterProfileChange(String msg) {
        State.stopAll();
        bindAll();
        State.log(msg);
        toast(msg + ".");
    }

    private void pickProfile() {
        final List<String> list = Prefs.profiles(this);
        new AlertDialog.Builder(this)
                .setTitle("Pilih profil")
                .setItems(list.toArray(new String[0]), (d, which) -> {
                    Prefs.setCurrent(this, list.get(which));
                    afterProfileChange("Profil dimuat: " + list.get(which));
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private void newProfile() {
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setHint("Farm malam");
        new AlertDialog.Builder(this)
                .setTitle("Profil baru (salinan profil sekarang)")
                .setView(e)
                .setPositiveButton("Buat", (d, w) -> {
                    String name = Prefs.cleanName(e.getText().toString());
                    if (!Prefs.createProfile(this, name)) {
                        toast("Nama kosong atau sudah dipakai.");
                        return;
                    }
                    afterProfileChange("Profil baru dibuat: " + name);
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private void deleteProfile() {
        final String cur = Prefs.current(this);
        if (Prefs.MAIN_PROFILE.equals(cur)) {
            toast("Profil \"" + Prefs.MAIN_PROFILE + "\" tidak bisa dihapus.");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Hapus profil \"" + cur + "\"?")
                .setMessage("Semua pengaturan di profil ini hilang dan tidak bisa dibatalkan.")
                .setPositiveButton("Hapus", (d, w) -> {
                    Prefs.deleteProfile(this, cur);
                    afterProfileChange("Profil dihapus: " + cur);
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    // ================================================================== aksi

    private void openPanel() {
        if (TapService.instance == null) {
            toast("Nyalakan dulu Aksesibilitas \"Bunker Helper (ketuk otomatis)\".");
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            return;
        }
        TapService.instance.showPanel();
        toast("Panel muncul. Buka game. Lain kali pakai tombol cepat supaya tidak perlu keluar game.");
        moveTaskToBack(true);
    }

    private void stopAll() {
        State.stopAll();
        stopService(new Intent(this, CaptureService.class));
        if (TapService.instance != null) TapService.instance.hidePanel();
        toast("Semua dihentikan.");
    }

    private void addTile() {
        if (Build.VERSION.SDK_INT < 33) return;
        try {
            StatusBarManager sbm = getSystemService(StatusBarManager.class);
            sbm.requestAddTileService(new ComponentName(this, PanelTile.class), "Bunker Helper",
                    Icon.createWithResource(this, android.R.drawable.ic_menu_compass),
                    getMainExecutor(), result -> { });
        } catch (Exception e) {
            toast("Tidak bisa menambah otomatis. Tambahkan manual lewat edit panel notifikasi.");
        }
    }

    private String errorReport() {
        SharedPreferences ap = Prefs.app(this);
        String c = ap.getString(CrashLog.LAST_CRASH, null);
        String e = ap.getString(CrashLog.LAST_ERROR, null);
        StringBuilder b = new StringBuilder();
        b.append("Bunker Helper v").append(versionName()).append(" | Android ").append(Build.VERSION.RELEASE)
                .append(" | ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        if (c != null) {
            b.append("\nCRASH (").append(new java.util.Date(ap.getLong(CrashLog.LAST_CRASH_AT, 0))).append("):\n").append(c);
        }
        if (e != null) b.append("\nERROR TERAKHIR:\n").append(e);
        if (c == null && e == null) b.append("Tidak ada catatan error.");
        return b.toString();
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ex) {
            return "?";
        }
    }

    private void copy(String label, String text) {
        android.content.ClipboardManager cm = getSystemService(android.content.ClipboardManager.class);
        cm.setPrimaryClip(android.content.ClipData.newPlainText(label, text));
        toast("Disalin. Tempel (paste) ke chat untuk dikirim.");
    }

    private void refreshStatus() {
        long crashAt = Prefs.app(this).getLong(CrashLog.LAST_CRASH_AT, 0);
        if (crashAt > 0) {
            crashWarn.setVisibility(View.VISIBLE);
            crashWarn.setText("⚠ Aplikasi pernah berhenti mendadak (" + new java.util.Date(crashAt)
                    + "). Buka Lanjutan, salin catatan error, lalu kirim ke Claude.");
        } else {
            crashWarn.setVisibility(View.GONE);
        }

        // ---- status langsung
        for (int f = 0; f < 4; f++) {
            int lv = State.level(f);
            stDot[f].setTextColor(lv == 1 ? GREEN_T : (lv == 2 ? ORANGE_T : MUTED));
            String s = State.getStatus(f);
            setIf(stLine[f], !State.isOn(f) ? "mati" : (s.isEmpty() ? "nyala" : s));
            stLine[f].setTextColor(lv == 0 ? MUTED : SEC);
        }
        captureLine.setText(State.capturing ? "Rekam layar aktif" : "Rekam layar belum aktif (diminta saat aturan dinyalakan)");

        // ---- persiapan
        boolean a11y = TapService.instance != null;
        boolean notif = Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        StringBuilder pts = new StringBuilder();
        boolean ptsOk = true;
        for (Prefs.Pts p : Prefs.ALL_PTS) {
            int n = Prefs.count(sp, p), set = Prefs.points(sp, p).size();
            if (pts.length() > 0) pts.append("  ");
            pts.append(p.label).append(' ').append(set).append('/').append(n);
            if (set < n) ptsOk = false;
        }
        setStep(stepA11y, a11y, "Aksesibilitas aktif", "Nyalakan Aksesibilitas (wajib, untuk mengetuk)");
        setStep(stepNotif, notif, "Notifikasi diizinkan", "Izinkan notifikasi (untuk tombol Stop / Panel)");
        setStep(stepPts, ptsOk, "Titik diatur (" + pts + ")", "Atur titik (" + pts + ")");
        a11yBtn.setVisibility(a11y ? View.GONE : View.VISIBLE);
        restrictedBtn.setVisibility(a11y ? View.GONE : View.VISIBLE);
        notifBtn.setVisibility(notif ? View.GONE : View.VISIBLE);
        int done = (a11y ? 1 : 0) + (notif ? 1 : 0) + (ptsOk ? 1 : 0);
        if (!setupForced) setupOpen = done < 3;
        setupTitle.setText(done == 3 ? "✓  Persiapan selesai (3/3)" : "Persiapan (" + done + "/3)");
        setupTitle.setTextColor(done == 3 ? GREEN_T : TXT);
        setupBody.setVisibility(setupOpen ? View.VISIBLE : View.GONE);
        setupChevron.setText(setupOpen ? "▴" : "▾");

        String fg = State.fgPkg;
        setIf(gameNow, "Aplikasi di depan terakhir: " + (fg.isEmpty() ? "(belum diketahui)" : fg)
                + "\nRoblox biasanya: " + Prefs.D_GAME_PKGS);

        if (State.logVersion != shownLogVersion) {
            shownLogVersion = State.logVersion;
            String t = State.logTail(40);
            logText.setText(t.isEmpty() ? "(belum ada kejadian)" : t);
        }

        setIf(errText, errorReport());
        setIf(infoText, State.info == null || State.info.isEmpty() ? "-" : State.info);
        String t = State.lastText;
        setIf(liveText, "Teks terbaca:\n" + (t == null || t.isEmpty() ? "(belum ada teks)" : t));
        android.graphics.Bitmap b = State.debugBitmap;
        if (b != null && b != shownBitmap && !b.isRecycled()) {
            shownBitmap = b;
            debugImage.setImageBitmap(b);
        }
    }

    /** Ubah teks hanya kalau berbeda (menghindari gambar ulang yang tidak perlu). */
    private static void setIf(TextView t, String s) {
        if (!s.contentEquals(t.getText())) t.setText(s);
    }

    private void setStep(TextView t, boolean ok, String yes, String no) {
        setIf(t, (ok ? "✓  " : "✗  ") + (ok ? yes : no));
        t.setTextColor(ok ? GREEN_T : RED_T);
    }

    // ================================================================== pembuat tampilan

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private static void haptic(View v) {
        try { v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); } catch (Exception ignored) { }
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private LinearLayout.LayoutParams fillLp(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private LinearLayout.LayoutParams weightLp(int leftDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(leftDp);
        return lp;
    }

    private LinearLayout.LayoutParams wrapLp(int leftDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(leftDp);
        return lp;
    }

    private LinearLayout row(LinearLayout parent) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        parent.addView(r, fillLp(0));
        return r;
    }

    private TextView text(LinearLayout parent, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        parent.addView(t);
        return t;
    }

    private TextView hint(LinearLayout parent, String s) {
        TextView t = text(parent, s, 12, MUTED, false);
        t.setPadding(0, dp(4), 0, dp(2));
        return t;
    }

    private TextView step(LinearLayout parent, String num) {
        TextView t = text(parent, num, 14, TXT, true);
        t.setPadding(0, dp(12), 0, dp(4));
        return t;
    }

    private TextView chip(String s, int bg, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(s);
        b.setTextSize(14);
        b.setTextColor(TXT);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(14), dp(10), dp(14), dp(10));
        b.setBackground(rounded(bg, 10));
        b.setOnClickListener(v -> { haptic(v); l.onClick(v); });
        return b;
    }

    /** Kartu dengan latar sedikit lebih terang. */
    private LinearLayout card(LinearLayout parent, int topDp) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(14), dp(12), dp(14), dp(14));
        GradientDrawable d = rounded(CARD, 14);
        d.setStroke(dp(1), STROKE);
        c.setBackground(d);
        parent.addView(c, fillLp(topDp));
        return c;
    }

    /** Kartu yang bisa dibuka / ditutup. Mengembalikan isi kartu. */
    private LinearLayout section(LinearLayout parent, String title, String subtitle) {
        LinearLayout c = card(parent, 10);
        LinearLayout head = row(c);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        head.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        text(col, title, 16, TXT, true);
        text(col, subtitle, 12, MUTED, false);
        final TextView chev = text(head, "▾", 16, SEC, false);
        final LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setVisibility(View.GONE);
        body.setPadding(0, dp(4), 0, 0);
        c.addView(body);
        head.setOnClickListener(v -> {
            boolean open = body.getVisibility() != View.VISIBLE;
            body.setVisibility(open ? View.VISIBLE : View.GONE);
            chev.setText(open ? "▴" : "▾");
        });
        return body;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
