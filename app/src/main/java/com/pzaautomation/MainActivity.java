package com.pzaautomation;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** Layar aplikasi: status, persiapan, pengaturan (langsung tersimpan), pengecekan kotak, catatan. */
public class MainActivity extends Activity {

    private static final int BG = 0xFF121212, CARD = 0xFF1E1E1E, STROKE = 0xFF2E2E2E, BTN = 0xFF2C2C2C;
    private static final int TXT = 0xFFFFFFFF, SEC = 0xFFB3B3B3, MUTED = 0xFF8A8A8A;
    private static final int GREEN = 0xFF2E7D32, GREEN_T = 0xFF81C784, RED_T = 0xFFEF9A9A, ORANGE_T = 0xFFFFB74D;

    private SharedPreferences sp;
    private final Handler h = new Handler(Looper.getMainLooper());

    private TextView crashWarn, holdLine, walkLine, enterLine, tapLine, captureLine, stepA11y, stepNotif, a11yBtn, notifBtn;
    private TextView boxInfo, logText, errText, refLine, restrictedHint, restrictedBtn;
    private LinearLayout setupCard;
    private ImageView boxImage;
    private Bitmap shownBitmap;
    private int shownLogVersion = -1;

    private final Runnable refresher = new Runnable() {
        @Override public void run() {
            refresh();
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

        // ---------------------------------------------------------- judul
        LinearLayout top = row(root);
        TextView title = text(top, "PZAautomation", 22, TXT, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        text(top, "v" + versionName(), 12, MUTED, false);

        crashWarn = text(root, "", 13, RED_T, true);
        crashWarn.setPadding(0, dp(8), 0, 0);
        crashWarn.setVisibility(View.GONE);

        // ---------------------------------------------------------- status
        LinearLayout st = card(root, 10);
        text(st, "Status", 12, MUTED, false);
        holdLine = text(st, "", 14, TXT, false);
        holdLine.setPadding(0, dp(6), 0, 0);
        enterLine = text(st, "", 14, TXT, false);
        enterLine.setPadding(0, dp(4), 0, 0);
        tapLine = text(st, "", 14, TXT, false);
        tapLine.setPadding(0, dp(4), 0, 0);
        walkLine = text(st, "", 14, TXT, false);
        walkLine.setPadding(0, dp(4), 0, 0);
        captureLine = text(st, "", 12, MUTED, false);
        captureLine.setPadding(0, dp(6), 0, 0);

        TextView show = chip("Tampilkan panel di atas game", GREEN, v -> openPanel());
        show.setTextSize(16);
        show.setPadding(dp(12), dp(14), dp(12), dp(14));
        root.addView(show, fillLp(12));
        root.addView(chip("Hentikan semua", BTN, v -> stopAll()), fillLp(8));
        text(root, "Di panel: ketuk kartu Hold / Jalan / Enter / Tap untuk nyala / mati. \"Atur posisi\" untuk menaruh titik tahan (H), "
                + "titik tap (A), joystick (J), dan kotak kuning di tempat tombol Enter Bunker muncul. Tombol — mengecilkan panel jadi "
                + "bar kecil: ketuk Hold / Jalan / Enter / Tap di bar untuk nyala / mati, ⤢ membuka panel, ⠇ untuk menggeser.", 12, MUTED, false)
                .setPadding(dp(2), dp(8), dp(2), 0);

        // ---------------------------------------------------------- persiapan
        setupCard = card(root, 14);
        text(setupCard, "Persiapan", 16, TXT, true);
        stepA11y = text(setupCard, "", 13, SEC, false);
        stepA11y.setPadding(0, dp(8), 0, 0);
        // Tombol ini SELALU tampil dan selalu membuka Aksesibilitas (dulu disembunyikan begitu layanan dianggap aktif,
        // jadi yang tersisa di tempatnya hanya tombol "setelan terbatas" yang membuka Info aplikasi).
        a11yBtn = chip("Buka pengaturan Aksesibilitas", BTN, v -> openA11ySettings());
        setupCard.addView(a11yBtn, fillLp(6));
        if (Build.VERSION.SDK_INT >= 33) {
            restrictedHint = text(setupCard, "Sakelar \"" + getString(R.string.a11y_label) + "\" abu-abu / tidak bisa "
                    + "dinyalakan? Android memblokir aplikasi yang dipasang dari APK. Buka Info aplikasi, ketuk menu ⋮ "
                    + "(kanan atas) > \"Izinkan setelan terbatas\", lalu kembali ke Aksesibilitas.", 12, MUTED, false);
            restrictedHint.setPadding(0, dp(10), 0, 0);
            restrictedBtn = chip("Buka Info aplikasi (setelan terbatas)", BTN, v -> {
                try {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + getPackageName())));
                    toast("Di Info aplikasi: menu ⋮ (kanan atas) > \"Izinkan setelan terbatas\".");
                } catch (Exception ignored) { }
            });
            setupCard.addView(restrictedBtn, fillLp(6));
        }
        stepNotif = text(setupCard, "", 13, SEC, false);
        stepNotif.setPadding(0, dp(10), 0, 0);
        notifBtn = chip("Izinkan notifikasi", BTN, v -> {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, 1);
        });
        setupCard.addView(notifBtn, fillLp(6));
        text(setupCard, "Rekam layar diminta saat Auto Enter Bunker pertama kali dinyalakan (sekali tiap sesi). "
                + "Gambar hanya dipakai untuk melihat warna di kotak kuning, tidak disimpan dan tidak dikirim.", 12, MUTED, false)
                .setPadding(0, dp(10), 0, 0);

        // ---------------------------------------------------------- Auto Enter Bunker
        LinearLayout ent = card(root, 14);
        text(ent, "Auto Enter Bunker", 16, TXT, true);
        text(ent, "Tombol hijau terang di kotak kuning dicocokkan dengan contoh yang Anda simpan, supaya tombol "
                + "Revive (hijau juga) tidak ikut diketuk. Kalau cocok dengan Enter Bunker, bagian kiri tombol diketuk; "
                + "kalau masih terlihat, diketuk lagi.", 12, MUTED, false).setPadding(0, dp(4), 0, 0);
        text(ent, "Simpan contoh dari panel di dalam game: saat Enter Bunker terlihat di kotak, tekan \"Simpan Enter\". "
                + "Saat mati dan tombol Revive terlihat, tekan \"Simpan Revive\" (disarankan).", 12, MUTED, false)
                .setPadding(0, dp(6), 0, 0);
        refLine = text(ent, "", 13, SEC, false);
        refLine.setPadding(0, dp(8), 0, 0);
        LinearLayout refBtns = row(ent);
        refBtns.setPadding(0, dp(6), 0, 0);
        refBtns.addView(chip("Hapus contoh Enter", BTN, v -> {
            sp.edit().remove(Prefs.REF_ENTER).apply();
            State.setEnter(false);
            State.log("Contoh Enter Bunker dihapus");
        }), wrapLp(0));
        refBtns.addView(chip("Hapus contoh Revive", BTN, v -> {
            sp.edit().remove(Prefs.REF_REVIVE).apply();
            State.log("Contoh Revive dihapus");
        }), wrapLp(6));
        stepper(ent, "Lama tap", "Lebih lama = lebih pasti terbaca saat FPS turun.", Prefs.TAP_MS, Prefs.D_TAP_MS, Prefs.TAP_STEPS, " ms");
        stepper(ent, "Ketuk lagi tiap", "Jeda wajib setelah setiap ketukan (juga kalau tombol berkedip), supaya tidak mengenai Exit Bunker.", Prefs.RETRY_MS, Prefs.D_RETRY_MS, Prefs.RETRY_STEPS, " ms");
        stepper(ent, "Periksa kotak tiap", "Lebih kecil = lebih cepat bereaksi, sedikit lebih berat.", Prefs.CHECK_MS, Prefs.D_CHECK_MS, Prefs.CHECK_STEPS, " ms");
        stepper(ent, "Kemiripan minimal", "Seberapa mirip dengan contoh Enter supaya diketuk.", Prefs.MIN_MATCH, Prefs.D_MIN_MATCH, Prefs.MATCH_STEPS, " %");
        stepper(ent, "Batas hijau", "Bagian kotak yang harus hijau terang supaya dianggap tombol.", Prefs.GREEN_PCT, Prefs.D_GREEN_PCT, Prefs.GREEN_STEPS, " %");
        toggle(ent, "Gambar terbalik", "Nyalakan hanya kalau pratinjau di bawah tampak terbalik.", Prefs.FLIP, false);

        // ---------------------------------------------------------- Auto hold
        LinearLayout hold = card(root, 14);
        text(hold, "Auto hold", 16, TXT, true);
        text(hold, "Menahan titik H1..H5 seperti jari yang terus menekan. Jumlah titik (0–5) diatur di panel: "
                + "\"Atur posisi\" > Titik tahan (H). 0 titik = Auto hold tidak dipakai.", 12, MUTED, false)
                .setPadding(0, dp(4), 0, 0);
        toggle(hold, "Tetap menahan di dalam bunker", "Mati = tahanan dilepas saat tombol merah Exit Bunker terlihat "
                + "(butuh Auto Enter Bunker menyala agar bisa melihatnya).", Prefs.HOLD_INSIDE, true);

        // ---------------------------------------------------------- Auto tap
        LinearLayout at = card(root, 14);
        text(at, "Auto tap", 16, TXT, true);
        text(at, "Mengetuk titik A1..A5 terus-menerus. Jumlah titik (0\u20135) diatur di panel: \"Atur posisi\" > "
                + "Titik tap (A). Ketukan Enter Bunker selalu didahulukan.", 12, MUTED, false).setPadding(0, dp(4), 0, 0);
        stepper(at, "Ketuk tiap", "Jarak antar ketukan.", Prefs.AT_EVERY, Prefs.D_AT_EVERY, Prefs.AT_EVERY_STEPS, " ms");
        stepper(at, "Lama tekan", "Lebih lama = lebih pasti terbaca saat FPS turun.", Prefs.AT_PRESS, Prefs.D_AT_PRESS, Prefs.AT_PRESS_STEPS, " ms");
        toggle(at, "Semua titik bersamaan", "Mati = satu per satu bergantian (A1, A2, ...).", Prefs.AT_ALL, false);

        // ---------------------------------------------------------- Jalan (joystick)
        LinearLayout wk = card(root, 14);
        text(wk, "Jalan (joystick)", 16, TXT, true);
        text(wk, "Menekan joystick di J lalu menggeser jempol ke J\u2192 dan menahannya di sana, jadi karakter "
                + "berjalan terus ke satu arah. Makin jauh J\u2192 dari J, makin cepat. Atur di panel: \"Atur posisi\" > "
                + "Joystick (J) > +. Untuk joystick dinamis, taruh J di sisi kiri tempat jempol biasa mendarat.", 12, MUTED, false)
                .setPadding(0, dp(4), 0, 0);
        text(wk, "Di perangkat yang memotong tahanan bersambung (mode tekan lama), ketukan Auto tap ikut dikirim di "
                + "dalam tekanan yang sama, jadi jempol hanya dilepas sekejap kira-kira tiap 1\u20132 detik "
                + "(dan saat Enter Bunker diketuk).", 12, MUTED, false).setPadding(0, dp(6), 0, 0);

        // ---------------------------------------------------------- cek kotak
        LinearLayout chk = card(root, 14);
        text(chk, "Cek kotak", 16, TXT, true);
        text(chk, "Apa yang terlihat di kotak kuning (diperbarui tiap detik saat Auto Enter Bunker menyala).", 12, MUTED, false)
                .setPadding(0, dp(4), 0, 0);
        boxImage = new ImageView(this);
        boxImage.setAdjustViewBounds(true);
        boxImage.setMaxHeight(dp(140));
        boxImage.setScaleType(ImageView.ScaleType.FIT_START);
        chk.addView(boxImage, fillLp(8));
        boxInfo = text(chk, "", 13, SEC, false);
        boxInfo.setPadding(0, dp(6), 0, 0);

        // ---------------------------------------------------------- catatan
        LinearLayout lg = card(root, 14);
        LinearLayout lh = row(lg);
        TextView lt = text(lh, "Catatan", 16, TXT, true);
        lt.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        lh.addView(chip("Salin", BTN, v -> copy("Catatan PZAautomation", State.logTail(200))), wrapLp(0));
        lh.addView(chip("Hapus", BTN, v -> { State.clearLog(); shownLogVersion = -1; }), wrapLp(6));
        logText = text(lg, "", 12, SEC, false);
        logText.setTypeface(Typeface.MONOSPACE);
        logText.setPadding(0, dp(8), 0, 0);

        errText = text(root, "", 12, MUTED, false);
        errText.setPadding(dp(2), dp(12), dp(2), 0);
        errText.setOnClickListener(v -> {
            String all = sp.getString(CrashLog.LAST_CRASH, "") + "\n" + sp.getString(CrashLog.LAST_ERROR, "");
            copy("Error PZAautomation", all.trim());
            CrashLog.clear(this);
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        State.previewWanted = true; // gambar kotak hanya dibuat selama layar ini terlihat
        h.post(refresher);
    }

    @Override
    protected void onPause() {
        State.previewWanted = false;
        h.removeCallbacks(refresher);
        super.onPause();
    }

    // ------------------------------------------------------------------ aksi

    private void openPanel() {
        TapService ts = TapService.instance;
        if (ts == null) {
            openA11ySettings(); // panel butuh layanan aksesibilitas yang berjalan
            return;
        }
        ts.showPanel();
        toast("Panel tampil. Buka game-nya.");
        moveTaskToBack(true);
    }

    private void stopAll() {
        State.stopAll();
        stopService(new Intent(this, CaptureService.class));
        TapService ts = TapService.instance;
        if (ts != null) ts.hidePanel();
        toast("Semua dihentikan.");
    }

    private void openA11ySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            toast("Nyalakan \"" + getString(R.string.a11y_label) + "\" (kadang ada di bagian \"Aplikasi terpasang\" / "
                    + "\"Aplikasi yang didownload\").");
        } catch (Exception e) {
            toast("Buka Pengaturan > Aksesibilitas secara manual.");
        }
    }

    /** 2 = layanan berjalan, 1 = menyala di pengaturan tapi tidak berjalan (sering terjadi setelah update), 0 = mati. */
    private int a11yState() {
        if (TapService.instance != null) return 2;
        String s = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return s != null && s.contains(getPackageName() + "/") ? 1 : 0;
    }

    private boolean notifOk() {
        return Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
    }

    private void refresh() {
        long crashAt = sp.getLong(CrashLog.LAST_CRASH_AT, 0);
        if (crashAt > 0) {
            setIf(crashWarn, "Aplikasi sempat berhenti mendadak. Ketuk tulisan error di paling bawah untuk menyalin, lalu kirim.");
            crashWarn.setVisibility(View.VISIBLE);
        } else {
            crashWarn.setVisibility(View.GONE);
        }

        setIf(holdLine, "●  Auto hold: " + (State.holdOn ? "ON — " + State.holdStatus : "OFF")
                + "   (" + Prefs.holdPoints(sp).size() + " titik)");
        holdLine.setTextColor(State.holdOn ? GREEN_T : SEC);
        String e;
        if (!State.enterOn) e = "OFF";
        else if (!State.capturing) e = "ON — menunggu izin rekam layar";
        else e = "ON — " + State.enterStatus + "  (" + State.enterTaps + "x ketuk)";
        setIf(enterLine, "●  Auto Enter Bunker: " + e);
        enterLine.setTextColor(State.enterOn ? (State.capturing ? GREEN_T : ORANGE_T) : SEC);
        setIf(tapLine, "\u25CF  Auto tap: " + (State.tapOn ? "ON \u2014 " + State.tapStatus + "  (" + State.tapCount + "x)" : "OFF")
                + "   (" + Prefs.points(sp, Prefs.TAP).size() + " titik)");
        tapLine.setTextColor(State.tapOn ? GREEN_T : SEC);
        setIf(walkLine, "\u25CF  Jalan: " + (State.walkOn ? "ON \u2014 " + State.walkStatus : "OFF")
                + "   (" + (Prefs.walk(sp) != null ? "joystick diatur" : "joystick belum diatur") + ")");
        walkLine.setTextColor(State.walkOn ? GREEN_T : SEC);
        boolean boxSet = sp.getInt(Prefs.BOX_W, 0) >= 10;
        setIf(captureLine, "Rekam layar: " + (State.capturing ? "aktif" : "mati")
                + "  ·  Kotak: " + (boxSet ? "sudah diatur" : "belum diatur"));

        int a = a11yState();
        boolean n = notifOk();
        String label = "Aksesibilitas \"" + getString(R.string.a11y_label) + "\"";
        setIf(stepA11y, a == 2 ? "✓ " + label + " aktif"
                : a == 1 ? "1. " + label + " menyala di pengaturan tapi tidak berjalan. Matikan lalu nyalakan lagi."
                : "1. " + label + ": nyalakan (dipakai untuk mengetuk dan panel)");
        stepA11y.setTextColor(a == 2 ? GREEN_T : ORANGE_T);
        setIf(a11yBtn, a == 2 ? "Pengaturan Aksesibilitas" : "Buka pengaturan Aksesibilitas");
        if (restrictedBtn != null) {
            // hanya perlu kalau sakelarnya belum bisa dinyalakan
            int vis = a == 0 ? View.VISIBLE : View.GONE;
            restrictedHint.setVisibility(vis);
            restrictedBtn.setVisibility(vis);
        }
        setIf(stepNotif, (n ? "✓ " : "2. ") + (n ? "Notifikasi diizinkan" : "Notifikasi: izinkan (tombol \"Stop semua\")"));
        stepNotif.setTextColor(n ? GREEN_T : ORANGE_T);
        notifBtn.setVisibility(n ? View.GONE : View.VISIBLE);

        boolean hasE = Prefs.hasRef(sp, Prefs.REF_ENTER);
        boolean hasR = Prefs.hasRef(sp, Prefs.REF_REVIVE);
        setIf(refLine, (hasE ? "✓ Contoh Enter tersimpan" : "✗ Contoh Enter belum ada (wajib)") + "   ·   "
                + (hasR ? "✓ Contoh Revive tersimpan" : "Contoh Revive belum ada"));
        refLine.setTextColor(hasE ? (hasR ? GREEN_T : SEC) : ORANGE_T);

        Bitmap bm = State.boxPreview;
        if (bm != null && bm != shownBitmap) {
            shownBitmap = bm;
            boxImage.setImageBitmap(bm);
        }
        if (!State.enterOn || !State.capturing) {
            setIf(boxInfo, "Nyalakan Auto Enter Bunker untuk melihat isi kotak.");
        } else {
            int min = sp.getInt(Prefs.GREEN_PCT, Prefs.D_GREEN_PCT);
            String verdict;
            if (State.isEnter) verdict = "Enter Bunker TERLIHAT (diketuk)";
            else if (State.matchEnter >= 0) verdict = "tombol hijau lain, TIDAK diketuk";
            else if (State.inside) verdict = "di dalam bunker (merah)";
            else verdict = "tidak ada tombol";
            String match = State.matchEnter < 0 ? "" : "\nMirip Enter " + State.matchEnter + "% (minimal "
                    + sp.getInt(Prefs.MIN_MATCH, Prefs.D_MIN_MATCH) + "%)"
                    + (State.matchRevive >= 0 ? "  ·  mirip Revive " + State.matchRevive + "%" : "");
            setIf(boxInfo, "Hijau " + State.greenPct + "% (batas " + min + "%)  ·  Merah " + State.redPct
                    + "%" + match + "\n→ " + verdict);
        }

        if (State.logVersion != shownLogVersion) {
            shownLogVersion = State.logVersion;
            String t = State.logTail(25);
            logText.setText(t.isEmpty() ? "-" : t);
        }

        String err = sp.getString(CrashLog.LAST_ERROR, "");
        if (crashAt > 0 || !err.isEmpty()) {
            String first = crashAt > 0 ? sp.getString(CrashLog.LAST_CRASH, "") : err;
            int nl = first.indexOf('\n', first.indexOf('\n') + 1);
            setIf(errText, "Error terakhir (ketuk untuk salin & hapus):\n" + (nl > 0 ? first.substring(0, nl) : first));
            errText.setVisibility(View.VISIBLE);
        } else {
            errText.setVisibility(View.GONE);
        }
    }

    // ------------------------------------------------------------------ pembantu tampilan

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** Ganti teks hanya kalau berubah: setText selalu memicu tata letak ulang seluruh layar (dulu tiap 0,5 detik). */
    private static void setIf(TextView t, String s) {
        if (!s.contentEquals(t.getText())) t.setText(s);
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private void copy(String label, String s) {
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        cm.setPrimaryClip(ClipData.newPlainText(label, s.isEmpty() ? "-" : s));
        toast("Disalin");
    }

    private GradientDrawable rounded(int color, float r, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(r));
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }

    private TextView text(ViewGroup parent, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        parent.addView(t);
        return t;
    }

    private LinearLayout row(ViewGroup parent) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        parent.addView(r);
        return r;
    }

    private LinearLayout card(ViewGroup parent, int topDp) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(14), dp(12), dp(14), dp(14));
        c.setBackground(rounded(CARD, 14, STROKE));
        parent.addView(c, fillLp(topDp));
        return c;
    }

    private TextView chip(String s, int bg, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(s);
        b.setTextSize(14);
        b.setTextColor(TXT);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(12), dp(9), dp(12), dp(9));
        b.setBackground(rounded(bg, 10, 0));
        b.setOnClickListener(v -> {
            try { v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); } catch (Exception ignored) { }
            l.onClick(v);
        });
        return b;
    }

    private LinearLayout.LayoutParams fillLp(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private LinearLayout.LayoutParams wrapLp(int leftDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(leftDp);
        return lp;
    }

    /** Baris pengaturan angka:  nama / keterangan   -  nilai  +   (langsung tersimpan). */
    private void stepper(ViewGroup parent, String name, String hint, String key, int def, int[] steps, String unit) {
        LinearLayout r = row(parent);
        r.setPadding(0, dp(12), 0, 0);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        text(col, name, 14, TXT, false);
        text(col, hint, 11, MUTED, false);
        TextView val = new TextView(this);
        val.setTextSize(15);
        val.setTextColor(TXT);
        val.setTypeface(Typeface.DEFAULT_BOLD);
        val.setGravity(Gravity.CENTER);
        val.setMinWidth(dp(74));
        val.setText(sp.getInt(key, def) + unit);
        TextView minus = chip("−", BTN, v -> {
            int cur = sp.getInt(key, def), next = Prefs.step(steps, cur, -1);
            sp.edit().putInt(key, next).apply();
            val.setText(next + unit);
        });
        TextView plus = chip("+", BTN, v -> {
            int cur = sp.getInt(key, def), next = Prefs.step(steps, cur, 1);
            sp.edit().putInt(key, next).apply();
            val.setText(next + unit);
        });
        minus.setMinWidth(dp(44));
        plus.setMinWidth(dp(44));
        r.addView(minus, wrapLp(6));
        r.addView(val, wrapLp(0));
        r.addView(plus, wrapLp(0));
    }

    private void toggle(ViewGroup parent, String name, String hint, String key, boolean def) {
        LinearLayout r = row(parent);
        r.setPadding(0, dp(12), 0, 0);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        text(col, name, 14, TXT, false);
        text(col, hint, 11, MUTED, false);
        Switch sw = new Switch(this);
        sw.setChecked(sp.getBoolean(key, def));
        sw.setOnCheckedChangeListener((b, on) -> {
            sp.edit().putBoolean(key, on).apply();
            State.log(name + ": " + (on ? "ya" : "tidak"));
        });
        r.addView(sw, wrapLp(8));
    }
}
