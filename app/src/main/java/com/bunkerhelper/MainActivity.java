package com.bunkerhelper;

import android.Manifest;
import android.app.Activity;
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

/**
 * Layar aplikasi: persiapan sekali saja + pengaturan.
 * Sehari-hari cukup pakai tombol cepat di panel notifikasi dan panel melayang di dalam game.
 */
public class MainActivity extends Activity {

    private static final String OK = "\u2713  ";
    private static final String NO = "\u2717  ";

    private SharedPreferences sp;
    private LinearLayout root;
    private LinearLayout advanced;
    private TextView chkA11y, chkNotif, chkCapture, chkQ, chkA, crashWarn, errText;
    private Button a11yBtn, restrictedBtn, notifBtn, tileBtn, advBtn;
    private CheckBox r1On, r2On, regOn, gateOn, deathOn;
    private EditText deathText, deathResume;
    private EditText r1Text, r1Cooldown, r2Text, r2Absent, r2Cooldown, autoInterval, scanMs;
    private RadioButton orAuto, orNormal, orFlip;
    private ImageView debugImage;
    private TextView infoText, liveText;
    private android.graphics.Bitmap shownBitmap;
    private boolean advOpen = false;
    private final Handler h = new Handler(Looper.getMainLooper());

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

        chkQ = status();
        chkA = status();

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
        small("Panel berisi dua tombol: AUTO BUNKER (masuk & pasang bunker otomatis) dan AUTO TAP. "
                + "Tombol \u2014 memperkecil panel menjadi bulatan H. Ketuk bulatan untuk membuka lagi.");
        Button stop = button("Hentikan semua", v -> stopAll());
        root.addView(stop, fill());

        // ---------------------------------------------------------- fitur
        header("Auto masuk bunker");
        r1On = check("Nyala", sp.getBoolean(Prefs.R1_ON, true));
        r1On.setOnCheckedChangeListener((b, c) -> sp.edit().putBoolean(Prefs.R1_ON, c).apply());
        label("Ketuk tulisan ini saat muncul (pisahkan dengan | jika lebih dari satu):");
        r1Text = edit(sp.getString(Prefs.R1_TEXT, Prefs.D_R1_TEXT), false);
        label("Jeda minimal antar ketukan (ms):");
        r1Cooldown = edit(String.valueOf(sp.getInt(Prefs.R1_COOLDOWN, Prefs.D_R1_COOLDOWN)), true);

        header("Auto pasang bunker");
        r2On = check("Nyala", sp.getBoolean(Prefs.R2_ON, true));
        r2On.setOnCheckedChangeListener((b, c) -> sp.edit().putBoolean(Prefs.R2_ON, c).apply());
        small("Ketuk titik Q (tombol skill Bunker) saat tombol Enter/Exit Bunker hilang = bunker rusak. "
                + "Pengaman: baru aktif setelah tulisan bunker terlihat sekali, dan paling banyak "
                + Prefs.R2_MAX_TAPS + "x ketuk sampai bunker terlihat lagi (hemat gems).");
        label("Dianggap hilang setelah (ms):");
        r2Absent = edit(String.valueOf(sp.getInt(Prefs.R2_ABSENT, Prefs.D_R2_ABSENT)), true);
        label("Jeda antar ketukan Q (ms):");
        r2Cooldown = edit(String.valueOf(sp.getInt(Prefs.R2_COOLDOWN, Prefs.D_R2_COOLDOWN)), true);

        header("Auto tap");
        small("Nyala / mati lewat tombol AUTO TAP di panel. Titik A1, A2, ... diatur di panel: Detail > Atur posisi & area. "
                + "Tambah / kurangi titik dengan \u2212 / + di Detail (maks " + Prefs.AUTO_MAX + "). "
                + "Setiap putaran semua titik diketuk bergantian, lalu jeda di bawah.");
        label("Jeda antar putaran (ms) - bisa juga diubah di panel dengan \u2212 / +:");
        autoInterval = edit(String.valueOf(sp.getInt(Prefs.AUTO_INTERVAL, Prefs.D_AUTO_INTERVAL)), true);
        deathOn = check("Jeda auto tap saat karakter mati", sp.getBoolean(Prefs.DEATH_ON, true));
        small("Kalau tulisan di bawah terlihat di layar (misalnya \"Spectating\" / \"Back next wave\"), auto tap berhenti sementara, "
                + "lalu lanjut sendiri setelah tulisan hilang. Ini mencegah skill tersangkut saat mati. Butuh izin rekam layar.");
        label("Tulisan saat mati (pisahkan dengan | ; sesuaikan dengan tulisan di game Anda):");
        deathText = edit(sp.getString(Prefs.DEATH_TEXT, Prefs.D_DEATH_TEXT), false);
        label("Lanjut lagi setelah tulisan hilang selama (ms):");
        deathResume = edit(String.valueOf(sp.getInt(Prefs.DEATH_RESUME, Prefs.D_DEATH_RESUME)), true);

        // ---------------------------------------------------------- lanjutan
        advBtn = button("Pengaturan lanjutan \u25be", v -> toggleAdvanced());
        LinearLayout.LayoutParams lp = fill();
        lp.topMargin = dp(24);
        root.addView(advBtn, lp);
        advanced = new LinearLayout(this);
        advanced.setOrientation(LinearLayout.VERTICAL);
        advanced.setVisibility(View.GONE);
        root.addView(advanced);
        LinearLayout mainRoot = root;
        root = advanced; // elemen berikut masuk ke bagian lanjutan

        label("Tulisan yang menandakan bunker ada (untuk auto pasang bunker):");
        r2Text = edit(sp.getString(Prefs.R2_TEXT, Prefs.D_R2_TEXT), false);
        regOn = check("Hanya baca area pilihan (kotak kuning)", sp.getBoolean(Prefs.REG_ON, true));
        gateOn = check("Cek warna hijau dulu (lebih cepat & hemat baterai)", sp.getBoolean(Prefs.GATE_ON, true));
        label("Periksa layar setiap (ms):");
        scanMs = edit(String.valueOf(sp.getInt(Prefs.SCAN_MS, Prefs.D_SCAN_MS)), true);
        label("Arah gambar rekaman (beberapa HP merekam layar terbalik):");
        RadioGroup rg = new RadioGroup(this);
        rg.setOrientation(LinearLayout.VERTICAL);
        orAuto = radio("Otomatis (disarankan)");
        orNormal = radio("Normal");
        orFlip = radio("Terbalik 180 derajat (paling hemat jika HP Anda memang terbalik)");
        rg.addView(orAuto);
        rg.addView(orNormal);
        rg.addView(orFlip);
        int om = sp.getInt(Prefs.ORIENT, 0);
        rg.check(om == 1 ? orNormal.getId() : (om == 2 ? orFlip.getId() : orAuto.getId()));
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
        er.addView(button("Salin catatan", v -> copyErrors()), weight());
        er.addView(button("Hapus catatan", v -> {
            sp.edit().remove(CrashLog.LAST_CRASH).remove(CrashLog.LAST_CRASH_AT).remove(CrashLog.LAST_ERROR).apply();
            toast("Catatan dihapus.");
        }), weight());

        root = mainRoot;
    }

    @Override
    protected void onResume() {
        super.onResume();
        // nilai yang bisa diubah dari panel melayang
        autoInterval.setText(String.valueOf(sp.getInt(Prefs.AUTO_INTERVAL, Prefs.D_AUTO_INTERVAL)));
        h.post(refresher);
    }

    @Override protected void onPause() { save(); h.removeCallbacks(refresher); super.onPause(); }

    // ================================================================== aksi

    private void openPanel() {
        save();
        if (TapService.instance == null) {
            toast("Nyalakan dulu Aksesibilitas \"Bunker Helper (ketuk otomatis)\".");
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            return;
        }
        // panel langsung muncul; izin rekam layar baru diminta saat AUTO BUNKER ditekan
        TapService.instance.showPanel();
        toast("Panel muncul. Buka Roblox. Lain kali pakai tombol cepat di panel notifikasi supaya tidak perlu keluar game.");
        moveTaskToBack(true);
    }

    private void stopAll() {
        State.running = false;
        State.autoRunning = false;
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
        String c = sp.getString(CrashLog.LAST_CRASH, null);
        String e = sp.getString(CrashLog.LAST_ERROR, null);
        StringBuilder b = new StringBuilder();
        b.append("Bunker Helper v").append(versionName()).append(" | Android ").append(Build.VERSION.RELEASE)
                .append(" | ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        if (c != null) {
            b.append("\nCRASH (").append(new java.util.Date(sp.getLong(CrashLog.LAST_CRASH_AT, 0))).append("):\n").append(c);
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

    private void copyErrors() {
        android.content.ClipboardManager cm = getSystemService(android.content.ClipboardManager.class);
        cm.setPrimaryClip(android.content.ClipData.newPlainText("Bunker Helper error", errorReport()));
        toast("Catatan error disalin. Tempel (paste) ke chat untuk dikirim.");
    }

    private void toggleAdvanced() {
        advOpen = !advOpen;
        advanced.setVisibility(advOpen ? View.VISIBLE : View.GONE);
        advBtn.setText(advOpen ? "Pengaturan lanjutan \u25b4" : "Pengaturan lanjutan \u25be");
    }

    private void save() {
        if (sp == null || r1On == null) return;
        sp.edit()
                .putBoolean(Prefs.R1_ON, r1On.isChecked())
                .putString(Prefs.R1_TEXT, r1Text.getText().toString())
                .putInt(Prefs.R1_COOLDOWN, num(r1Cooldown, Prefs.D_R1_COOLDOWN, 200))
                .putBoolean(Prefs.R2_ON, r2On.isChecked())
                .putString(Prefs.R2_TEXT, r2Text.getText().toString())
                .putInt(Prefs.R2_ABSENT, num(r2Absent, Prefs.D_R2_ABSENT, 100))
                .putInt(Prefs.R2_COOLDOWN, num(r2Cooldown, Prefs.D_R2_COOLDOWN, 100))
                .putInt(Prefs.AUTO_INTERVAL, num(autoInterval, Prefs.D_AUTO_INTERVAL, 50))
                .putBoolean(Prefs.DEATH_ON, deathOn.isChecked())
                .putString(Prefs.DEATH_TEXT, deathText.getText().toString())
                .putInt(Prefs.DEATH_RESUME, num(deathResume, Prefs.D_DEATH_RESUME, 300))
                .putInt(Prefs.SCAN_MS, num(scanMs, Prefs.D_SCAN_MS, 30))
                .putBoolean(Prefs.REG_ON, regOn.isChecked())
                .putBoolean(Prefs.GATE_ON, gateOn.isChecked())
                .putInt(Prefs.ORIENT, orNormal.isChecked() ? 1 : (orFlip.isChecked() ? 2 : 0))
                .apply();
    }

    private void refreshStatus() {
        // nilai yang bisa berubah dari panel
        r1On.setChecked(sp.getBoolean(Prefs.R1_ON, true));
        r2On.setChecked(sp.getBoolean(Prefs.R2_ON, true));

        long crashAt = sp.getLong(CrashLog.LAST_CRASH_AT, 0);
        if (crashAt > 0) {
            crashWarn.setVisibility(View.VISIBLE);
            crashWarn.setText("\u26A0 Aplikasi pernah berhenti mendadak (" + new java.util.Date(crashAt)
                    + "). Buka Pengaturan lanjutan > Catatan error, tekan \"Salin catatan\", lalu kirim ke Claude.");
        } else {
            crashWarn.setVisibility(View.GONE);
        }
        if (advOpen) errText.setText(errorReport());

        boolean a11y = TapService.instance != null;
        setCheck(chkA11y, a11y, "Aksesibilitas aktif", "Aksesibilitas belum aktif (wajib, untuk mengetuk)");
        a11yBtn.setVisibility(a11y ? View.GONE : View.VISIBLE);
        restrictedBtn.setVisibility(a11y ? View.GONE : View.VISIBLE);

        boolean notif = Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        setCheck(chkNotif, notif, "Notifikasi diizinkan", "Notifikasi belum diizinkan (disarankan, untuk tombol Stop / Panel)");
        notifBtn.setVisibility(notif ? View.GONE : View.VISIBLE);

        setCheck(chkQ, sp.getInt(Prefs.R2_X, -1) >= 0, "Titik Q (tombol Bunker) sudah diatur",
                "Titik Q belum diatur (di panel: Detail > Atur posisi & area)");
        int setPts = Prefs.autoSetCount(sp);
        setCheck(chkA, setPts > 0, "Titik auto tap sudah diatur (" + setPts + " titik)",
                "Titik auto tap belum diatur (hanya perlu jika pakai auto tap)");
        setCheck(chkCapture, State.capturing, "Rekam layar aktif", "Rekam layar belum aktif (akan diminta saat panel dibuka)");

        if (advOpen) {
            infoText.setText(State.info == null || State.info.isEmpty() ? "-" : State.info);
            String t = State.lastText;
            liveText.setText((State.capturing ? State.status : "Rekam layar belum aktif")
                    + "\n\nTeks terbaca:\n" + (t == null || t.isEmpty() ? "(belum ada teks)" : t));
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

    private CheckBox check(String s, boolean checked) {
        CheckBox c = new CheckBox(this);
        c.setText(s);
        c.setChecked(checked);
        root.addView(c);
        return c;
    }

    private RadioButton radio(String s) {
        RadioButton b = new RadioButton(this);
        b.setText(s);
        b.setId(View.generateViewId());
        return b;
    }

    private EditText edit(String value, boolean number) {
        EditText e = new EditText(this);
        e.setText(value);
        e.setSingleLine(true);
        if (number) e.setInputType(InputType.TYPE_CLASS_NUMBER);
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
