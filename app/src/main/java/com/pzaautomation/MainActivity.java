package com.pzaautomation;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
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

import java.util.ArrayList;
import java.util.List;

/**
 * Layar aplikasi: status dulu, lalu tombol panel / Stop semua, persiapan (terlipat setelah selesai),
 * pengaturan yang sering dipakai (nama sama dengan di panel), dan baris terlipat untuk yang jarang dipakai.
 */
public class MainActivity extends Activity {

    private static final int BG = 0xFF121212, CARD = 0xFF1E1E1E, STROKE = 0xFF2E2E2E, BTN = 0xFF2C2C2C;
    private static final int TXT = 0xFFFFFFFF, SEC = 0xFFB3B3B3, MUTED = 0xFF8A8A8A, SUB = 0xFF9A9A9A;
    private static final int GREEN = 0xFF2E7D32, GREEN_T = 0xFF81C784, RED_T = 0xFFEF9A9A, ORANGE_T = 0xFFFFB74D;

    private SharedPreferences sp;
    private final Handler h = new Handler(Looper.getMainLooper());

    // status: 0 = hold, 1 = jalan, 2 = enter, 3 = tap
    private final View[] stDot = new View[4];
    private final TextView[] stVal = new TextView[4];
    private final int[] stShown = { -1, -1, -1, -1 };
    private TextView crashWarn, captureLine, errText;

    // persiapan
    private LinearLayout setupSummary, setupCard;
    private TextView setupSummarySub, setupSummaryAction, stepA11y, stepNotif, a11yBtn, notifBtn, restrictedHint, restrictedBtn;
    private boolean setupOpen = false;

    private TextView refLine, segOne, segAll;
    private Section cekSection, logSection;
    private ImageView boxImage;
    private TextView boxInfo, logText;
    private Bitmap shownBitmap;
    private int shownLogVersion = -1;
    private boolean resumed = false;

    /** Angka & sakelar yang juga bisa diubah dari panel: diperbarui di refresh(). */
    private final List<Object[]> steppers = new ArrayList<>();
    private final List<Object[]> switches = new ArrayList<>();
    private boolean syncing = false;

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
        root.setPadding(dp(16), dp(20), dp(16), dp(32));
        scroll.addView(root);
        setContentView(scroll);

        // ---------------------------------------------------------- judul
        LinearLayout top = row(root);
        top.setGravity(Gravity.BOTTOM);
        text(top, "PZAautomation", 22, TXT, true);
        TextView ver = text(top, "v" + versionName(), 13, MUTED, false);
        ver.setPadding(dp(8), 0, 0, 0);

        crashWarn = text(root, "", 13, RED_T, true);
        crashWarn.setPadding(0, dp(8), 0, 0);
        crashWarn.setVisibility(View.GONE);

        // ---------------------------------------------------------- status
        LinearLayout st = card(root, 14);
        text(st, "Status", 16, TXT, true);
        String[] names = { "Hold", "Jalan", "Enter", "Tap" };
        for (int i = 0; i < 4; i++) {
            LinearLayout r = row(st);
            r.setPadding(0, dp(10), 0, 0);
            View dot = new View(this);
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(dp(10), dp(10));
            dl.rightMargin = dp(10);
            r.addView(dot, dl);
            stDot[i] = dot;
            text(r, names[i], 14, TXT, false);
            TextView v = text(r, "", 13, SEC, false);
            v.setGravity(Gravity.END);
            v.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            v.setPadding(dp(12), 0, 0, 0);
            stVal[i] = v;
        }
        captureLine = text(st, "", 12, SUB, false);
        captureLine.setPadding(0, dp(10), 0, 0);

        TextView show = chip("Tampilkan panel di atas game", GREEN, v -> openPanel());
        show.setTextSize(15);
        show.setMinHeight(dp(52));
        show.setBackground(rounded(GREEN, 12, 0));
        root.addView(show, fillLp(12));
        TextView stop = chip("Stop semua", CARD, v -> stopAll());
        stop.setTextSize(15);
        stop.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        stop.setTextColor(RED_T);
        stop.setMinHeight(dp(48));
        stop.setBackground(rounded(CARD, 12, 0xFF3A3A3A));
        root.addView(stop, fillLp(8));

        // ---------------------------------------------------------- persiapan
        // selesai: satu baris "Persiapan selesai" (ketuk untuk melihat); belum: kartu lengkap
        setupSummary = new LinearLayout(this);
        setupSummary.setOrientation(LinearLayout.HORIZONTAL);
        setupSummary.setGravity(Gravity.CENTER_VERTICAL);
        setupSummary.setPadding(dp(16), dp(14), dp(16), dp(14));
        setupSummary.setBackground(rounded(CARD, 14, STROKE));
        setupSummary.setMinimumHeight(dp(56));
        TextView check = new TextView(this);
        check.setText("\u2713");
        check.setTextSize(13);
        check.setTypeface(Typeface.DEFAULT_BOLD);
        check.setTextColor(GREEN_T);
        check.setGravity(Gravity.CENTER);
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setStroke(dp(2), GREEN_T);
        check.setBackground(ring);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(dp(22), dp(22));
        cl.rightMargin = dp(12);
        setupSummary.addView(check, cl);
        LinearLayout sCol = new LinearLayout(this);
        sCol.setOrientation(LinearLayout.VERTICAL);
        setupSummary.addView(sCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        text(sCol, "Persiapan selesai", 15, TXT, true);
        setupSummarySub = text(sCol, "Aksesibilitas aktif \u00B7 Notifikasi diizinkan", 12, SUB, false);
        setupSummaryAction = text(setupSummary, "Lihat \u203A", 13, SEC, false);
        setupSummaryAction.setPadding(dp(8), 0, 0, 0);
        setupSummary.setOnClickListener(v -> {
            haptic(v);
            setupOpen = !setupOpen;
            refresh();
        });
        root.addView(setupSummary, fillLp(12));

        setupCard = card(root, 8);
        text(setupCard, "Persiapan", 16, TXT, true);
        stepA11y = text(setupCard, "", 13, SEC, false);
        stepA11y.setPadding(0, dp(8), 0, 0);
        // Tombol ini SELALU tampil dan selalu membuka Aksesibilitas (lihat 1.7).
        a11yBtn = chip("Buka pengaturan Aksesibilitas", BTN, v -> openA11ySettings());
        setupCard.addView(a11yBtn, fillLp(6));
        if (Build.VERSION.SDK_INT >= 33) {
            restrictedHint = text(setupCard, "Sakelar \"" + getString(R.string.a11y_label) + "\" abu-abu / tidak bisa "
                    + "dinyalakan? Android memblokir aplikasi yang dipasang dari APK. Buka Info aplikasi, ketuk menu \u22EE "
                    + "(kanan atas) > \"Izinkan setelan terbatas\", lalu kembali ke Aksesibilitas.", 12, MUTED, false);
            restrictedHint.setPadding(0, dp(10), 0, 0);
            restrictedBtn = chip("Buka Info aplikasi (setelan terbatas)", BTN, v -> {
                try {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + getPackageName())));
                    toast("Di Info aplikasi: menu \u22EE (kanan atas) > \"Izinkan setelan terbatas\".");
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
        text(setupCard, "Rekam layar diminta saat Enter pertama kali dinyalakan (sekali tiap sesi).", 12, MUTED, false)
                .setPadding(0, dp(10), 0, 0);

        // ---------------------------------------------------------- Enter Bunker
        LinearLayout ent = card(root, 12);
        text(ent, "Enter Bunker", 16, TXT, true);
        refLine = text(ent, "", 13, SEC, false);
        refLine.setPadding(0, dp(6), 0, 0);
        stepper(ent, "Enter: lama tap", null, Prefs.TAP_MS, Prefs.D_TAP_MS, Prefs.TAP_STEPS, " ms");
        stepper(ent, "Enter: ulang tiap", null, Prefs.RETRY_MS, Prefs.D_RETRY_MS, Prefs.RETRY_STEPS, " ms");

        // ---------------------------------------------------------- Tap
        LinearLayout at = card(root, 12);
        text(at, "Tap", 16, TXT, true);
        stepper(at, "Tap: tiap", null, Prefs.AT_EVERY, Prefs.D_AT_EVERY, Prefs.AT_EVERY_STEPS, " ms");
        stepper(at, "Tap: lama tekan", null, Prefs.AT_PRESS, Prefs.D_AT_PRESS, Prefs.AT_PRESS_STEPS, " ms");
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setPadding(dp(4), dp(4), dp(4), dp(4));
        seg.setBackground(rounded(BG, 12, 0));
        segOne = segment("Satu per satu", false);
        segAll = segment("Bersamaan", true);
        LinearLayout.LayoutParams s1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams s2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        s2.leftMargin = dp(4);
        seg.addView(segOne, s1);
        seg.addView(segAll, s2);
        at.addView(seg, fillLp(12));

        // ---------------------------------------------------------- Hold
        LinearLayout hold = card(root, 12);
        text(hold, "Hold & Jalan", 16, TXT, true);
        stepper(hold, "Lanjut setelah disentuh", "Setelah Anda menyentuh layar, Hold / Jalan menekan lagi setelah jeda ini "
                + "(kartu oranye). Terlalu kecil: kalau jari Anda masih di layar, sentuhan Anda bisa terputus.",
                Prefs.TOUCH_RESUME_MS, Prefs.D_TOUCH_RESUME_MS, Prefs.TOUCH_RESUME_STEPS, " ms");
        toggle(hold, "Tetap menahan di dalam bunker", "Mati = lepas saat tombol Exit Bunker terlihat (perlu Enter menyala).",
                Prefs.HOLD_INSIDE, true);

        // ---------------------------------------------------------- yang jarang dipakai: terlipat
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setBackground(rounded(CARD, 14, STROKE));
        root.addView(list, fillLp(12));

        Section adv = section(list, "Lanjutan", "Kemiripan minimal, batas hijau, periksa kotak tiap", false);
        stepper(adv.body, "Periksa kotak tiap", "Lebih kecil = lebih cepat bereaksi, sedikit lebih berat.",
                Prefs.CHECK_MS, Prefs.D_CHECK_MS, Prefs.CHECK_STEPS, " ms");
        stepper(adv.body, "Kemiripan minimal", "Seberapa mirip dengan contoh Enter supaya diketuk.",
                Prefs.MIN_MATCH, Prefs.D_MIN_MATCH, Prefs.MATCH_STEPS, " %");
        stepper(adv.body, "Batas hijau", "Bagian kotak yang harus hijau terang supaya dianggap tombol.",
                Prefs.GREEN_PCT, Prefs.D_GREEN_PCT, Prefs.GREEN_STEPS, " %");
        toggle(adv.body, "Gambar terbalik", "Nyalakan hanya kalau gambar di Cek kotak tampak terbalik.", Prefs.FLIP, false);
        toggle(adv.body, "Mode tekan lama", "Untuk perangkat yang memotong tahanan Hold / Jalan. Menyala sendiri kalau "
                + "perlu; matikan untuk mendeteksi ulang (mis. setelah ganti perangkat).", Prefs.LONG_MODE, false, on -> {
                    TapService ts = TapService.instance;
                    if (ts != null) ts.requestLongMode(on);
                });
        LinearLayout refBtns = row(adv.body);
        refBtns.setPadding(0, dp(12), 0, 0);
        TextView delE = chip("Hapus contoh Enter", BTN, v -> {
            sp.edit().remove(Prefs.REF_ENTER).apply();
            State.setEnter(false);
            State.log("Contoh Enter Bunker dihapus");
        });
        TextView delR = chip("Hapus contoh Revive", BTN, v -> {
            sp.edit().remove(Prefs.REF_REVIVE).apply();
            State.log("Contoh Revive dihapus");
        });
        delE.setTextSize(13);
        delR.setTextSize(13);
        refBtns.addView(delE, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams dr = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        dr.leftMargin = dp(6);
        refBtns.addView(delR, dr);

        cekSection = section(list, "Cek kotak", "", true);
        text(cekSection.body, "Apa yang terlihat di kotak kuning (diperbarui tiap detik saat Enter menyala).", 12, MUTED, false);
        boxImage = new ImageView(this);
        boxImage.setAdjustViewBounds(true);
        boxImage.setMaxHeight(dp(140));
        boxImage.setScaleType(ImageView.ScaleType.FIT_START);
        cekSection.body.addView(boxImage, fillLp(8));
        boxInfo = text(cekSection.body, "", 13, SEC, false);
        boxInfo.setPadding(0, dp(6), 0, 0);
        cekSection.onToggle = this::updatePreviewWanted;

        logSection = section(list, "Catatan", "", true);
        LinearLayout lh = row(logSection.body);
        TextView copy = chip("Salin", BTN, v -> copy("Catatan PZAautomation", State.logTail(200)));
        TextView clear = chip("Hapus", BTN, v -> { State.clearLog(); shownLogVersion = -1; });
        lh.addView(copy, wrapLp(0));
        lh.addView(clear, wrapLp(6));
        logText = text(logSection.body, "", 12, SEC, false);
        logText.setTypeface(Typeface.MONOSPACE);
        logText.setPadding(0, dp(8), 0, 0);

        Section help = section(list, "Cara pakai", "Panel, bar kecil, Atur posisi, Jalan", true);
        String[] tips = {
                "Panel: ketuk kartu Hold / Jalan / Enter / Tap untuk nyala / mati. Hijau = jalan, oranye = menunggu, "
                        + "abu-abu = mati. \u2014 mengecilkan panel jadi bar kecil (\u2922 membuka lagi, \u283F untuk "
                        + "menggeser). \u2715 menghentikan semua.",
                "Atur posisi: taruh titik tahan H (ungu), titik tap A (biru), joystick J / J\u2192 (hijau tua) dan "
                        + "kotak kuning di tempat tombol Enter Bunker muncul. Tekan Simpan Enter saat tombolnya terlihat "
                        + "di kotak (wajib), dan Simpan Revive saat mati (disarankan) supaya Revive tidak ikut diketuk.",
                "Jalan: jempol menekan J, bergeser ke J\u2192 dan ditahan di sana. Makin jauh J\u2192 dari J, makin "
                        + "cepat. Untuk joystick dinamis, taruh J di tempat jempol biasa mendarat.",
                "Di perangkat yang memotong tahanan bersambung (mode tekan lama), ketukan Auto tap ikut dikirim di "
                        + "dalam tekanan yang sama; jempol hanya dilepas sekejap kira-kira tiap 1\u20132 detik.",
                "Rekam layar hanya dipakai untuk melihat warna di kotak kuning; gambarnya tidak disimpan dan tidak dikirim.",
        };
        for (int i = 0; i < tips.length; i++) {
            text(help.body, tips[i], 13, SEC, false).setPadding(0, i == 0 ? 0 : dp(8), 0, 0);
        }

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
        resumed = true;
        updatePreviewWanted();
        h.post(refresher);
    }

    @Override
    protected void onPause() {
        resumed = false;
        updatePreviewWanted();
        h.removeCallbacks(refresher);
        super.onPause();
    }

    /** Gambar kotak hanya dibuat selama layar ini terlihat dan "Cek kotak" terbuka. */
    private void updatePreviewWanted() {
        State.previewWanted = resumed && cekSection != null && cekSection.open;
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

    private void setStatus(int i, int level, String s) {
        setIf(stVal[i], s);
        if (level == stShown[i]) return;
        stShown[i] = level;
        int c = level == 1 ? GREEN_T : (level == 2 ? ORANGE_T : SEC);
        stVal[i].setTextColor(c);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        if (level == 0) {
            d.setStroke(dp(2), MUTED); // mati: lingkaran kosong (beda bentuk, bukan hanya warna)
        } else {
            d.setColor(c);
        }
        stDot[i].setBackground(d);
    }

    private void refresh() {
        long crashAt = sp.getLong(CrashLog.LAST_CRASH_AT, 0);
        if (crashAt > 0) {
            setIf(crashWarn, "Aplikasi sempat berhenti mendadak. Ketuk tulisan error di paling bawah untuk menyalin, lalu kirim.");
            crashWarn.setVisibility(View.VISIBLE);
        } else {
            crashWarn.setVisibility(View.GONE);
        }

        // ---- status (warna sama dengan kartu panel: hijau jalan, oranye menunggu, abu-abu mati)
        int holdN = Prefs.holdPoints(sp).size();
        if (State.holdOn) {
            setStatus(0, State.holdStatus.startsWith("menahan") ? 1 : 2, "ON \u00B7 " + State.holdStatus);
        } else {
            setStatus(0, 0, "OFF \u00B7 " + (holdN > 0 ? holdN + " titik" : "belum ada titik"));
        }
        if (State.walkOn) {
            setStatus(1, State.walkStatus.startsWith("berjalan") ? 1 : 2, "ON \u00B7 " + State.walkStatus);
        } else {
            setStatus(1, 0, Prefs.walk(sp) != null ? "OFF" : "OFF \u00B7 joystick belum diatur");
        }
        if (!State.enterOn) {
            setStatus(2, 0, "OFF");
        } else if (!State.capturing) {
            setStatus(2, 2, "ON \u00B7 menunggu izin rekam layar");
        } else {
            setStatus(2, 1, "ON \u00B7 " + State.enterStatus + " \u00B7 " + State.enterTaps + "x");
        }
        int tapN = Prefs.points(sp, Prefs.TAP).size();
        if (State.tapOn) {
            setStatus(3, State.tapStatus.startsWith("mengetuk") ? 1 : 2,
                    "ON \u00B7 " + State.tapStatus + " \u00B7 " + State.tapCount + "x");
        } else {
            setStatus(3, 0, "OFF \u00B7 " + (tapN > 0 ? tapN + " titik" : "belum ada titik"));
        }
        boolean boxSet = sp.getInt(Prefs.BOX_W, 0) >= 10;
        setIf(captureLine, "Rekam layar " + (State.capturing ? "aktif" : "mati")
                + " \u00B7 Kotak kuning " + (boxSet ? "sudah diatur" : "belum diatur"));

        // ---- persiapan
        int a = a11yState();
        boolean n = notifOk();
        boolean ready = a == 2 && n;
        setupSummary.setVisibility(ready ? View.VISIBLE : View.GONE);
        setupCard.setVisibility(!ready || setupOpen ? View.VISIBLE : View.GONE);
        setIf(setupSummaryAction, setupOpen ? "Tutup" : "Lihat \u203A");
        String label = "Aksesibilitas \"" + getString(R.string.a11y_label) + "\"";
        setIf(stepA11y, a == 2 ? "\u2713 " + label + " aktif"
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
        setIf(stepNotif, (n ? "\u2713 " : "2. ") + (n ? "Notifikasi diizinkan" : "Notifikasi: izinkan (tombol \"Stop semua\" di notifikasi)"));
        stepNotif.setTextColor(n ? GREEN_T : ORANGE_T);
        notifBtn.setVisibility(n ? View.GONE : View.VISIBLE);

        // ---- contoh tombol
        boolean hasE = Prefs.hasRef(sp, Prefs.REF_ENTER);
        boolean hasR = Prefs.hasRef(sp, Prefs.REF_REVIVE);
        setIf(refLine, hasE
                ? "\u2713 Contoh Enter  \u00B7  " + (hasR ? "\u2713 Contoh Revive" : "Contoh Revive belum ada (disarankan)")
                : "\u2717 Contoh Enter belum ada (wajib): di panel, Atur posisi > Simpan Enter");
        refLine.setTextColor(hasE ? (hasR ? GREEN_T : SEC) : ORANGE_T);

        // ---- angka & pilihan yang mungkin diubah dari panel
        for (Object[] s : steppers) {
            setIf((TextView) s[0], sp.getInt((String) s[1], (Integer) s[2]) + (String) s[3]);
        }
        syncing = true;
        for (Object[] s : switches) {
            Switch sw = (Switch) s[0];
            boolean want = sp.getBoolean((String) s[1], (Boolean) s[2]);
            if (sw.isChecked() != want) sw.setChecked(want);
        }
        syncing = false;
        boolean all = sp.getBoolean(Prefs.AT_ALL, false);
        styleSegment(segOne, !all);
        styleSegment(segAll, all);

        // ---- cek kotak
        String cekSub;
        if (!State.enterOn || !State.capturing) {
            cekSub = "Nyalakan Enter untuk melihat isi kotak";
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
                    + (State.matchRevive >= 0 ? "  \u00B7  mirip Revive " + State.matchRevive + "%" : "");
            setIf(boxInfo, "Hijau " + State.greenPct + "% (batas " + min + "%)  \u00B7  Merah " + State.redPct
                    + "%" + match + "\n\u2192 " + verdict);
            cekSub = "Hijau " + State.greenPct + "%" + (State.matchEnter >= 0 ? " \u00B7 mirip Enter " + State.matchEnter + "%" : "")
                    + " \u00B7 " + verdict;
        }
        setIf(cekSection.sub, cekSub);
        if (cekSection.open) {
            Bitmap bm = State.boxPreview;
            if (bm != null && bm != shownBitmap) {
                shownBitmap = bm;
                boxImage.setImageBitmap(bm);
            }
        }

        // ---- catatan
        if (State.logVersion != shownLogVersion) {
            shownLogVersion = State.logVersion;
            String t = State.logTail(25);
            logText.setText(t.isEmpty() ? "-" : t);
            String last = State.logTail(1);
            setIf(logSection.sub, last.isEmpty() ? "Belum ada catatan" : last);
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

    /** Baris terlipat: judul + keterangan satu baris + ›; ketuk untuk membuka isinya. */
    private static final class Section {
        LinearLayout body;
        TextView sub, chevron;
        boolean open;
        Runnable onToggle;
    }

    private Section section(LinearLayout list, String title, String sub, boolean divider) {
        Section s = new Section();
        if (divider) {
            View d = new View(this);
            d.setBackgroundColor(STROKE);
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
            dl.leftMargin = dp(16);
            dl.rightMargin = dp(16);
            list.addView(d, dl);
        }
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setMinimumHeight(dp(56));
        head.setPadding(dp(16), dp(10), dp(16), dp(10));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        head.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        text(col, title, 15, TXT, false);
        s.sub = text(col, sub, 12, SUB, false);
        s.sub.setSingleLine(true);
        s.sub.setEllipsize(TextUtils.TruncateAt.END);
        s.chevron = text(head, "\u203A", 20, MUTED, false);
        s.chevron.setPadding(dp(10), 0, 0, 0);
        list.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        s.body = new LinearLayout(this);
        s.body.setOrientation(LinearLayout.VERTICAL);
        s.body.setPadding(dp(16), 0, dp(16), dp(14));
        s.body.setVisibility(View.GONE);
        list.addView(s.body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        head.setOnClickListener(v -> {
            haptic(v);
            s.open = !s.open;
            s.body.setVisibility(s.open ? View.VISIBLE : View.GONE);
            s.chevron.setText(s.open ? "\u2304" : "\u203A");
            if (s.onToggle != null) s.onToggle.run();
            refresh();
        });
        return s;
    }

    private TextView segment(String label, boolean all) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(13);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(40));
        t.setOnClickListener(v -> {
            haptic(v);
            if (sp.getBoolean(Prefs.AT_ALL, false) == all) return;
            sp.edit().putBoolean(Prefs.AT_ALL, all).apply();
            State.log("Auto tap: " + (all ? "semua titik bersamaan" : "satu per satu"));
            refresh();
        });
        return t;
    }

    private void styleSegment(TextView t, boolean on) {
        Object tag = t.getTag();
        if (tag instanceof Boolean && (Boolean) tag == on) return;
        t.setTag(on);
        t.setBackground(on ? rounded(GREEN, 9, 0) : null);
        t.setTextColor(on ? TXT : SEC);
        t.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** Ganti teks hanya kalau berubah: setText selalu memicu tata letak ulang seluruh layar. */
    private static void setIf(TextView t, String s) {
        if (!s.contentEquals(t.getText())) t.setText(s);
    }

    private static void haptic(View v) {
        try { v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); } catch (Exception ignored) { }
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
        c.setPadding(dp(16), dp(14), dp(16), dp(16));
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
        b.setMinHeight(dp(44));
        b.setPadding(dp(12), dp(9), dp(12), dp(9));
        b.setBackground(rounded(bg, 10, 0));
        b.setOnClickListener(v -> {
            haptic(v);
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

    /** Baris angka:  nama (/ keterangan)   −  nilai  +   (langsung tersimpan; nama sama dengan di panel). */
    private void stepper(ViewGroup parent, String name, String hint, String key, int def, int[] steps, String unit) {
        LinearLayout r = row(parent);
        r.setPadding(0, dp(10), 0, 0);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        text(col, name, 14, hint == null ? SEC : TXT, false);
        if (hint != null) text(col, hint, 11, MUTED, false);
        TextView val = new TextView(this);
        val.setTextSize(15);
        val.setTextColor(TXT);
        val.setTypeface(Typeface.DEFAULT_BOLD);
        val.setGravity(Gravity.CENTER);
        val.setMinWidth(dp(74));
        val.setText(sp.getInt(key, def) + unit);
        TextView minus = chip("\u2212", BTN, v -> {
            int cur = sp.getInt(key, def), next = Prefs.step(steps, cur, -1);
            sp.edit().putInt(key, next).apply();
            val.setText(next + unit);
        });
        TextView plus = chip("+", BTN, v -> {
            int cur = sp.getInt(key, def), next = Prefs.step(steps, cur, 1);
            sp.edit().putInt(key, next).apply();
            val.setText(next + unit);
        });
        for (TextView b : new TextView[] { minus, plus }) {
            b.setTextSize(18);
            b.setTypeface(Typeface.DEFAULT);
            b.setPadding(0, 0, 0, 0);
            b.setMinWidth(dp(44));
            b.setMinHeight(dp(40));
        }
        minus.setContentDescription("Kurangi " + name);
        plus.setContentDescription("Tambah " + name);
        r.addView(minus, wrapLp(6));
        r.addView(val, wrapLp(0));
        r.addView(plus, wrapLp(0));
        steppers.add(new Object[] { val, key, def, unit });
    }

    private void toggle(ViewGroup parent, String name, String hint, String key, boolean def) {
        toggle(parent, name, hint, key, def, null);
    }

    /** after: dijalankan setelah orangnya mengubah sakelar (bukan saat disamakan dengan nilai dari panel / layanan). */
    private void toggle(ViewGroup parent, String name, String hint, String key, boolean def,
                        java.util.function.Consumer<Boolean> after) {
        LinearLayout r = row(parent);
        r.setPadding(0, dp(10), 0, 0);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        text(col, name, 14, TXT, false);
        text(col, hint, 12, SUB, false);
        Switch sw = new Switch(this);
        sw.setContentDescription(name);
        int[][] states = { { android.R.attr.state_checked }, {} };
        sw.setThumbTintList(new ColorStateList(states, new int[] { 0xFFFFFFFF, 0xFFBDBDBD }));
        sw.setTrackTintList(new ColorStateList(states, new int[] { GREEN, 0xFF555555 }));
        sw.setChecked(sp.getBoolean(key, def));
        sw.setOnCheckedChangeListener((b, on) -> {
            if (syncing) return;
            sp.edit().putBoolean(key, on).apply();
            State.log(name + ": " + (on ? "ya" : "tidak"));
            if (after != null) after.accept(on);
        });
        r.addView(sw, wrapLp(12));
        switches.add(new Object[] { sw, key, def });
    }
}
