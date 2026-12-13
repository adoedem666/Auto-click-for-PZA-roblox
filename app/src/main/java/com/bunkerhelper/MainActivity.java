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
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * Layar aplikasi: persiapan sekali saja, profil, dan pengaturan semua fitur.
 * Sehari-hari cukup pakai tombol cepat di panel notifikasi dan panel melayang di dalam game.
 */
public class MainActivity extends Activity {

    private static final String OK = "✓  ";
    private static final String NO = "✗  ";

    private SharedPreferences sp;
    private LinearLayout root, advanced;
    private TextView crashWarn, profileText, chkA11y, chkNotif, chkCapture, chkPts, liveStatus;
    private TextView logText, infoText, liveText, errText, gameNow;
    private Button a11yBtn, restrictedBtn, notifBtn, tileBtn, advBtn;
    private ImageView debugImage;
    private android.graphics.Bitmap shownBitmap;
    private boolean advOpen = false;
    private int shownLogVersion = -1;
    private final Handler h = new Handler(Looper.getMainLooper());

    // auto tap
    private EditText autoInterval, autoPress, autoLimit;
    private RadioButton autoAlt, autoTogether;
    // aturan 1
    private EditText r1Text, r1Cooldown, r1Press;
    private CheckBox r1Once, r1Confirm;
    private RadioButton r1TapText, r1TapPts;
    // aturan 2
    private EditText r2Text, r2Absent, r2Cooldown, r2Max, r2Press;
    private CheckBox r2Safety;
    // area & OCR
    private CheckBox regOn, regShare, gateOn;
    private EditText scanMs;
    private RadioButton orAuto, orNormal, orFlip;
    // game & mati
    private CheckBox gameOnly, deathOn;
    private EditText gamePkgs, deathText, deathResume;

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

        ScrollView scroll = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad * 2);
        scroll.addView(root);
        setContentView(scroll);

        crashWarn = small("");
        crashWarn.setTextColor(0xFFD32F2F);
        crashWarn.setTypeface(Typeface.DEFAULT_BOLD);

        // ---------------------------------------------------------- profil
        header("Profil");
        profileText = status();
        profileText.setTextColor(Color.BLACK);
        LinearLayout pr = row();
        pr.addView(button("Ganti", v -> pickProfile()), weight());
        pr.addView(button("Baru...", v -> newProfile()), weight());
        pr.addView(button("Hapus", v -> deleteProfile()), weight());
        small("Setiap profil menyimpan semua pengaturan di bawah, titik A/H/T/Q, dan area baca.");

        // ---------------------------------------------------------- persiapan
        header("Persiapan (sekali saja)");
        chkA11y = status();
        LinearLayout r = row();
        a11yBtn = button("Buka Aksesibilitas", v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        restrictedBtn = button("Izinkan setelan terbatas", v -> startActivity(
                new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))));
        r.addView(a11yBtn, weight());
        r.addView(restrictedBtn, weight());
        small("Kalau layanan tidak bisa dinyalakan (abu-abu / \"setelan terbatas\"): tekan \"Izinkan setelan terbatas\", "
                + "lalu titik tiga di kanan atas, pilih \"Izinkan setelan terbatas\", lalu coba lagi.");
        chkNotif = status();
        notifBtn = button("Izinkan notifikasi", v -> {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, 7);
        });
        root.addView(notifBtn, fill());
        chkPts = status();
        TextView tileInfo = small("Tombol cepat: tarik layar dari atas di dalam game, ketuk \"Bunker Helper\", lalu panel muncul. "
                + "Tidak perlu keluar dari game.");
        tileInfo.setPadding(0, dp(10), 0, 0);
        tileBtn = button("Tambah tombol cepat ke panel notifikasi", v -> addTile());
        root.addView(tileBtn, fill());
        if (Build.VERSION.SDK_INT < 33) {
            tileBtn.setVisibility(View.GONE);
            small("Di HP ini, tambahkan manual: tarik panel notifikasi, tekan ikon pensil / edit, lalu seret \"Bunker Helper\" ke atas.");
        }

        // ---------------------------------------------------------- mulai
        header("Mulai");
        chkCapture = status();
        Button show = button("TAMPILKAN PANEL DI ATAS GAME", v -> openPanel());
        styleMain(show, 0xFF2E7D32);
        root.addView(show, fill());
        small("Panel berisi 4 kartu: Auto tap, Tahan, Aturan 1, Aturan 2. Ketuk kartu untuk nyala / mati "
                + "(hijau = jalan, oranye = menunggu / jeda, abu-abu = mati). Tombol — mengecilkan panel menjadi "
                + "bar titik-titik kecil; ketuk bar untuk membuka panel lagi, tahan dan geser untuk memindahkannya.");
        liveStatus = small("-");
        Button stop = button("Hentikan semua", v -> stopAll());
        root.addView(stop, fill());

        // ---------------------------------------------------------- auto tap
        header("Auto tap (ketuk berulang)");
        small("Mengetuk titik A1..A5. Titik diatur di panel: Atur titik & area (jumlah titik: Lainnya > A).");
        label("Jeda antar ketukan (ms) - bisa juga diubah di panel dengan − / +:");
        autoInterval = edit(false);
        label("Lama jari menekan (ms):");
        autoPress = edit(false);
        RadioGroup ag = new RadioGroup(this);
        autoAlt = radio("Bergantian: A1, lalu A2, lalu A3... (satu titik per ketukan)");
        autoTogether = radio("Bersamaan: semua titik diketuk sekaligus");
        ag.addView(autoAlt);
        ag.addView(autoTogether);
        root.addView(ag);
        label("Berhenti setelah (kali), 0 = terus sampai dimatikan:");
        autoLimit = edit(false);

        // ---------------------------------------------------------- tahan
        header("Tahan (jari ditahan terus)");
        small("Menahan titik H1..H3 terus sampai dimatikan (misalnya tombol jalan / joystick). "
                + "Saat game tidak aktif atau karakter mati, jari dilepas dulu, lalu ditahan lagi.\n"
                + "Catatan Android: setiap kali Anda sendiri menyentuh layar, tahanan bisa terlepas sebentar, "
                + "lalu otomatis ditahan lagi. Auto tap dan aturan tetap bisa jalan bersamaan.");

        // ---------------------------------------------------------- aturan 1
        header("Aturan 1: ketuk saat tulisan MUNCUL");
        label("Tulisan yang ditunggu (pisahkan dengan | jika lebih dari satu):");
        r1Text = edit(true);
        RadioGroup tg = new RadioGroup(this);
        r1TapText = radio("Ketuk tulisannya langsung (disarankan)");
        r1TapPts = radio("Ketuk titik T1..T3 (atur di panel)");
        tg.addView(r1TapText);
        tg.addView(r1TapPts);
        root.addView(tg);
        r1Once = check("Sekali per kemunculan (lalu tunggu tulisan hilang)");
        small("Tidak dicentang: terus diketuk selama tulisan masih terlihat, dengan jeda di bawah.");
        r1Confirm = check("Pastikan dulu: tulisan harus terbaca 2x berturut-turut");
        label("Jeda antar ketukan (ms):");
        r1Cooldown = edit(false);
        label("Lama jari menekan (ms):");
        r1Press = edit(false);

        // ---------------------------------------------------------- aturan 2
        header("Aturan 2: ketuk saat tulisan HILANG");
        small("Mengetuk titik Q (tombol skill Bunker) kalau SEMUA tulisan di bawah tidak terlihat cukup lama "
                + "(bunker rusak). Kalau ada lebih dari satu titik Q, diketuk berurutan.");
        label("Tulisan yang menandakan bunker ada (pisahkan dengan |):");
        r2Text = edit(true);
        label("Dianggap hilang setelah (ms):");
        r2Absent = edit(false);
        label("Jeda sebelum ketuk lagi (ms):");
        r2Cooldown = edit(false);
        label("Maks ketuk sampai tulisan terlihat lagi (hemat gems):");
        r2Max = edit(false);
        r2Safety = check("Pengaman: tunggu tulisan terlihat sekali dulu");
        small("Dicentang: baru boleh mengetuk setelah tulisan pernah terlihat sejak dinyalakan. "
                + "Tidak dicentang: langsung aktif.");
        label("Lama jari menekan (ms):");
        r2Press = edit(false);

        // ---------------------------------------------------------- area & OCR
        header("Area baca dan OCR");
        regOn = check("Hanya baca area pilihan (kotak kuning)");
        regShare = check("Aturan 2 memakai area 1 yang sama");
        small("Tidak dicentang: aturan 2 punya kotak sendiri (Area 2, kotak biru muda) di mode Atur titik & area.");
        gateOn = check("Cek warna hijau dulu (lebih cepat & hemat baterai)");
        small("Kalau di area tidak ada tombol hijau, tulisan dianggap tidak ada tanpa membaca. Matikan kalau tombol di game Anda tidak hijau.");
        label("Periksa layar setiap (ms):");
        scanMs = edit(false);

        // ---------------------------------------------------------- hanya saat game
        header("Hanya saat game aktif");
        gameOnly = check("Jeda semua fitur saat game tidak di depan");
        small("Saat Anda pindah ke aplikasi lain, tidak ada yang diketuk dan layar tidak dibaca. "
                + "Lanjut sendiri saat kembali ke game.");
        label("Nama paket game (pisahkan dengan |):");
        gamePkgs = edit(true);
        gameNow = small("-");

        // ---------------------------------------------------------- jeda saat mati
        header("Jeda saat karakter mati");
        deathOn = check("Jeda auto tap & tahan saat karakter mati");
        small("Kalau tulisan di bawah terlihat (layar mati / spectating), auto tap dan tahan berhenti sementara, "
                + "lalu lanjut sendiri. Butuh izin rekam layar.");
        label("Tulisan saat mati (pisahkan dengan |):");
        deathText = edit(true);
        label("Lanjut lagi setelah tulisan hilang selama (ms):");
        deathResume = edit(false);

        // ---------------------------------------------------------- catatan
        header("Catatan kejadian");
        logText = small("-");
        logText.setTextIsSelectable(true);
        LinearLayout lr = row();
        lr.addView(button("Salin catatan", v -> copy("Bunker Helper log", State.logTail(300))), weight());
        lr.addView(button("Bersihkan", v -> { State.clearLog(); refreshStatus(); }), weight());

        // ---------------------------------------------------------- lanjutan
        advBtn = button("Lanjutan ▾", v -> toggleAdvanced());
        LinearLayout.LayoutParams lp = fill();
        lp.topMargin = dp(24);
        root.addView(advBtn, lp);
        advanced = new LinearLayout(this);
        advanced.setOrientation(LinearLayout.VERTICAL);
        advanced.setVisibility(View.GONE);
        root.addView(advanced);
        LinearLayout mainRoot = root;
        root = advanced; // elemen berikut masuk ke bagian lanjutan

        label("Arah gambar rekaman (beberapa HP merekam layar terbalik):");
        RadioGroup rg = new RadioGroup(this);
        orAuto = radio("Otomatis (disarankan)");
        orNormal = radio("Normal");
        orFlip = radio("Terbalik 180 derajat (paling hemat jika HP Anda memang terbalik)");
        rg.addView(orAuto);
        rg.addView(orNormal);
        rg.addView(orFlip);
        advanced.addView(rg);

        header("Yang dilihat aplikasi");
        infoText = small("-");
        debugImage = new ImageView(this);
        debugImage.setAdjustViewBounds(true);
        debugImage.setBackgroundColor(0xFFEEEEEE);
        advanced.addView(debugImage, fill());
        small("Gambar = bagian layar yang terakhir dibaca. Tulisannya harus tegak (tidak terbalik).");
        liveText = small("-");

        header("Catatan error");
        errText = small("-");
        errText.setTextIsSelectable(true);
        LinearLayout er = row();
        er.addView(button("Salin catatan error", v -> copy("Bunker Helper error", errorReport())), weight());
        er.addView(button("Hapus", v -> { CrashLog.clear(this); toast("Catatan error dihapus."); }), weight());

        root = mainRoot;
    }

    @Override
    protected void onResume() {
        super.onResume();
        sp = Prefs.get(this);
        bind();
        h.post(refresher);
    }

    @Override protected void onPause() { save(); h.removeCallbacks(refresher); super.onPause(); }

    // ================================================================== isi / simpan kolom

    private void bind() {
        profileText.setText("Profil aktif: " + Prefs.current(this));
        autoInterval.setText(String.valueOf(sp.getInt(Prefs.AUTO_INTERVAL, Prefs.D_AUTO_INTERVAL)));
        autoPress.setText(String.valueOf(sp.getInt(Prefs.AUTO_PRESS, Prefs.D_AUTO_PRESS)));
        autoLimit.setText(String.valueOf(sp.getInt(Prefs.AUTO_LIMIT, 0)));
        (sp.getInt(Prefs.AUTO_MODE, 0) == 1 ? autoTogether : autoAlt).setChecked(true);

        r1Text.setText(sp.getString(Prefs.R1_TEXT, Prefs.D_R1_TEXT));
        (sp.getInt(Prefs.R1_TARGET, 0) == 1 ? r1TapPts : r1TapText).setChecked(true);
        r1Once.setChecked(sp.getBoolean(Prefs.R1_ONCE, false));
        r1Confirm.setChecked(sp.getBoolean(Prefs.R1_CONFIRM, true));
        r1Cooldown.setText(String.valueOf(sp.getInt(Prefs.R1_COOLDOWN, Prefs.D_R1_COOLDOWN)));
        r1Press.setText(String.valueOf(sp.getInt(Prefs.R1_PRESS, 60)));

        r2Text.setText(sp.getString(Prefs.R2_TEXT, Prefs.D_R2_TEXT));
        r2Absent.setText(String.valueOf(sp.getInt(Prefs.R2_ABSENT, Prefs.D_R2_ABSENT)));
        r2Cooldown.setText(String.valueOf(sp.getInt(Prefs.R2_COOLDOWN, Prefs.D_R2_COOLDOWN)));
        r2Max.setText(String.valueOf(sp.getInt(Prefs.R2_MAX, Prefs.D_R2_MAX)));
        r2Safety.setChecked(sp.getBoolean(Prefs.R2_SAFETY, false));
        r2Press.setText(String.valueOf(sp.getInt(Prefs.R2_PRESS, 60)));

        regOn.setChecked(sp.getBoolean(Prefs.REG_ON, true));
        regShare.setChecked(sp.getBoolean(Prefs.REG_SHARE, true));
        gateOn.setChecked(sp.getBoolean(Prefs.GATE_ON, true));
        scanMs.setText(String.valueOf(sp.getInt(Prefs.SCAN_MS, Prefs.D_SCAN_MS)));
        int om = sp.getInt(Prefs.ORIENT, 0);
        (om == 1 ? orNormal : (om == 2 ? orFlip : orAuto)).setChecked(true);

        gameOnly.setChecked(sp.getBoolean(Prefs.GAME_ONLY, true));
        gamePkgs.setText(sp.getString(Prefs.GAME_PKGS, Prefs.D_GAME_PKGS));
        deathOn.setChecked(sp.getBoolean(Prefs.DEATH_ON, true));
        deathText.setText(sp.getString(Prefs.DEATH_TEXT, Prefs.D_DEATH_TEXT));
        deathResume.setText(String.valueOf(sp.getInt(Prefs.DEATH_RESUME, Prefs.D_DEATH_RESUME)));
    }

    private void save() {
        if (sp == null) return;
        sp.edit()
                .putInt(Prefs.AUTO_INTERVAL, num(autoInterval, Prefs.D_AUTO_INTERVAL, 50))
                .putInt(Prefs.AUTO_PRESS, Math.min(5000, num(autoPress, Prefs.D_AUTO_PRESS, 1)))
                .putInt(Prefs.AUTO_LIMIT, num(autoLimit, 0, 0))
                .putInt(Prefs.AUTO_MODE, autoTogether.isChecked() ? 1 : 0)
                .putString(Prefs.R1_TEXT, r1Text.getText().toString())
                .putInt(Prefs.R1_TARGET, r1TapPts.isChecked() ? 1 : 0)
                .putBoolean(Prefs.R1_ONCE, r1Once.isChecked())
                .putBoolean(Prefs.R1_CONFIRM, r1Confirm.isChecked())
                .putInt(Prefs.R1_COOLDOWN, num(r1Cooldown, Prefs.D_R1_COOLDOWN, 200))
                .putInt(Prefs.R1_PRESS, Math.min(5000, num(r1Press, 60, 1)))
                .putString(Prefs.R2_TEXT, r2Text.getText().toString())
                .putInt(Prefs.R2_ABSENT, num(r2Absent, Prefs.D_R2_ABSENT, 100))
                .putInt(Prefs.R2_COOLDOWN, num(r2Cooldown, Prefs.D_R2_COOLDOWN, 100))
                .putInt(Prefs.R2_MAX, Math.max(1, num(r2Max, Prefs.D_R2_MAX, 1)))
                .putBoolean(Prefs.R2_SAFETY, r2Safety.isChecked())
                .putInt(Prefs.R2_PRESS, Math.min(5000, num(r2Press, 60, 1)))
                .putBoolean(Prefs.REG_ON, regOn.isChecked())
                .putBoolean(Prefs.REG_SHARE, regShare.isChecked())
                .putBoolean(Prefs.GATE_ON, gateOn.isChecked())
                .putInt(Prefs.SCAN_MS, num(scanMs, Prefs.D_SCAN_MS, 30))
                .putInt(Prefs.ORIENT, orNormal.isChecked() ? 1 : (orFlip.isChecked() ? 2 : 0))
                .putBoolean(Prefs.GAME_ONLY, gameOnly.isChecked())
                .putString(Prefs.GAME_PKGS, gamePkgs.getText().toString().trim())
                .putBoolean(Prefs.DEATH_ON, deathOn.isChecked())
                .putString(Prefs.DEATH_TEXT, deathText.getText().toString())
                .putInt(Prefs.DEATH_RESUME, num(deathResume, Prefs.D_DEATH_RESUME, 300))
                .apply();
    }

    // ================================================================== profil

    private void switchTo(String name) {
        save();
        State.stopAll();
        Prefs.setCurrent(this, name);
        sp = Prefs.get(this);
        bind();
        State.log("Profil dimuat: " + name);
        toast("Profil \"" + name + "\" dimuat.");
    }

    private void pickProfile() {
        final List<String> list = Prefs.profiles(this);
        new AlertDialog.Builder(this)
                .setTitle("Pilih profil")
                .setItems(list.toArray(new String[0]), (d, which) -> switchTo(list.get(which)))
                .setNegativeButton("Batal", null)
                .show();
    }

    private void newProfile() {
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setHint("misalnya: Farm malam");
        new AlertDialog.Builder(this)
                .setTitle("Profil baru (salinan dari profil sekarang)")
                .setView(e)
                .setPositiveButton("Buat", (d, w) -> {
                    save();
                    String name = Prefs.cleanName(e.getText().toString());
                    if (!Prefs.createProfile(this, name)) {
                        toast("Nama kosong atau sudah dipakai.");
                        return;
                    }
                    State.stopAll();
                    sp = Prefs.get(this);
                    bind();
                    State.log("Profil baru dibuat: " + name);
                    toast("Profil \"" + name + "\" dibuat dan sedang dipakai.");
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
                    State.stopAll();
                    Prefs.deleteProfile(this, cur);
                    sp = Prefs.get(this);
                    bind();
                    State.log("Profil dihapus: " + cur);
                    toast("Profil dihapus. Sekarang memakai \"" + Prefs.current(this) + "\".");
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    // ================================================================== aksi

    private void openPanel() {
        save();
        if (TapService.instance == null) {
            toast("Nyalakan dulu Aksesibilitas \"Bunker Helper (ketuk otomatis)\".");
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            return;
        }
        // panel langsung muncul; izin rekam layar baru diminta saat fitur yang butuh dinyalakan
        TapService.instance.showPanel();
        toast("Panel muncul. Buka game. Lain kali pakai tombol cepat di panel notifikasi supaya tidak perlu keluar game.");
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

    private void toggleAdvanced() {
        advOpen = !advOpen;
        advanced.setVisibility(advOpen ? View.VISIBLE : View.GONE);
        advBtn.setText(advOpen ? "Lanjutan ▴" : "Lanjutan ▾");
    }

    private void refreshStatus() {
        long crashAt = Prefs.app(this).getLong(CrashLog.LAST_CRASH_AT, 0);
        if (crashAt > 0) {
            crashWarn.setVisibility(View.VISIBLE);
            crashWarn.setText("⚠ Aplikasi pernah berhenti mendadak (" + new java.util.Date(crashAt)
                    + "). Buka Lanjutan > Catatan error, tekan \"Salin catatan error\", lalu kirim ke Claude.");
        } else {
            crashWarn.setVisibility(View.GONE);
        }

        boolean a11y = TapService.instance != null;
        setCheck(chkA11y, a11y, "Aksesibilitas aktif", "Aksesibilitas belum aktif (wajib, untuk mengetuk)");
        a11yBtn.setVisibility(a11y ? View.GONE : View.VISIBLE);
        restrictedBtn.setVisibility(a11y ? View.GONE : View.VISIBLE);

        boolean notif = Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        setCheck(chkNotif, notif, "Notifikasi diizinkan", "Notifikasi belum diizinkan (disarankan, untuk tombol Stop / Panel)");
        notifBtn.setVisibility(notif ? View.GONE : View.VISIBLE);

        StringBuilder pts = new StringBuilder();
        boolean anyMissing = false;
        for (Prefs.Pts p : Prefs.ALL_PTS) {
            int n = Prefs.count(sp, p), set = Prefs.points(sp, p).size();
            if (pts.length() > 0) pts.append("   ");
            pts.append(p.label).append(": ").append(set).append('/').append(n);
            if (set < n) anyMissing = true;
        }
        setCheck(chkPts, !anyMissing, "Titik sudah diatur (" + pts + ")",
                "Titik belum semua diatur (" + pts + "). Atur di panel: Atur titik & area");
        setCheck(chkCapture, State.capturing, "Rekam layar aktif",
                "Rekam layar belum aktif (diminta saat Aturan 1 / 2 dinyalakan)");

        StringBuilder st = new StringBuilder();
        for (int f = 0; f < 4; f++) {
            if (st.length() > 0) st.append('\n');
            String s = State.getStatus(f);
            st.append(State.NAMES[f]).append(": ").append(State.isOn(f) ? "ON" + (s.isEmpty() ? "" : " - " + s) : "mati");
        }
        liveStatus.setText(st.toString());

        String fg = State.fgPkg;
        gameNow.setText("Aplikasi di depan terakhir: " + (fg.isEmpty() ? "(belum diketahui)" : fg)
                + "\nUntuk Roblox biasanya: " + Prefs.D_GAME_PKGS);

        if (State.logVersion != shownLogVersion) {
            shownLogVersion = State.logVersion;
            String t = State.logTail(40);
            logText.setText(t.isEmpty() ? "(belum ada kejadian)" : t);
        }

        if (advOpen) {
            errText.setText(errorReport());
            infoText.setText(State.info == null || State.info.isEmpty() ? "-" : State.info);
            String t = State.lastText;
            liveText.setText("Teks terbaca:\n" + (t == null || t.isEmpty() ? "(belum ada teks)" : t));
            android.graphics.Bitmap b = State.debugBitmap;
            if (b != null && b != shownBitmap && !b.isRecycled()) {
                shownBitmap = b;
                debugImage.setImageBitmap(b);
            }
        }
    }

    // ================================================================== pembuat tampilan

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private static int num(EditText e, int def, int min) {
        try {
            return Math.max(min, Integer.parseInt(e.getText().toString().trim()));
        } catch (Exception ex) {
            return def;
        }
    }

    private LinearLayout.LayoutParams fill() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        return lp;
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    private void header(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(18);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(Color.BLACK);
        t.setPadding(0, dp(20), 0, dp(4));
        root.addView(t);
    }

    private TextView status() {
        TextView t = new TextView(this);
        t.setTextSize(15);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(6), 0, dp(2));
        root.addView(t);
        return t;
    }

    private void setCheck(TextView t, boolean ok, String yes, String no) {
        t.setText(ok ? OK + yes : NO + no);
        t.setTextColor(ok ? 0xFF2E7D32 : 0xFFD32F2F);
    }

    private TextView small(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(13);
        t.setTextColor(Color.DKGRAY);
        t.setPadding(0, dp(2), 0, dp(4));
        root.addView(t);
        return t;
    }

    private void label(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(13);
        t.setPadding(0, dp(8), 0, 0);
        root.addView(t);
    }

    private CheckBox check(String s) {
        CheckBox c = new CheckBox(this);
        c.setText(s);
        root.addView(c);
        return c;
    }

    private RadioButton radio(String s) {
        RadioButton b = new RadioButton(this);
        b.setText(s);
        b.setId(View.generateViewId());
        return b;
    }

    private EditText edit(boolean text) {
        EditText e = new EditText(this);
        e.setSingleLine(true);
        if (!text) e.setInputType(InputType.TYPE_CLASS_NUMBER);
        root.addView(e, fill());
        return e;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(r);
        return r;
    }

    private Button button(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private void styleMain(Button b, int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(8));
        b.setBackground(d);
        b.setTextColor(Color.WHITE);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextSize(16);
        b.setPadding(dp(12), dp(14), dp(12), dp(14));
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
