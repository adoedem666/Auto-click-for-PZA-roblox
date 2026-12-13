package com.bunkerhelper;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;
import android.widget.Toast;

/**
 * Layar transparan yang dibuka dari tombol cepat / notifikasi / panel, di atas game.
 * - Biasa: hanya menampilkan panel.
 * - EXTRA_FEATURE = nomor fitur: minta izin rekam layar (jika belum), lalu nyalakan fitur itu.
 */
public class LaunchActivity extends Activity {

    public static final String EXTRA_FEATURE = "feature";
    private static final int REQ = 2001;

    private int feature() {
        return getIntent().getIntExtra(EXTRA_FEATURE, -1);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // selama layar ini (dan dialog izin rekam layar) tampil, game tetap dianggap di depan
        if (!State.launchShowing) State.fgBeforeLaunch = State.fgPkg;
        State.launchShowing = true;
        TapService ts = TapService.instance;
        if (ts == null) {
            Toast.makeText(this, "Aksesibilitas \"Bunker Helper (ketuk otomatis)\" belum aktif. Nyalakan dulu.", Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            finish();
            return;
        }
        ts.showPanel();
        int f = feature();
        if (f < 0 || f > 3) {
            finish();
            return;
        }
        if (State.capturing) {
            State.setOn(f, true);
            finish();
            return;
        }
        try {
            MediaProjectionManager mpm = getSystemService(MediaProjectionManager.class);
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ);
        } catch (Exception e) {
            Toast.makeText(this, "Tidak bisa meminta izin rekam layar: " + e.getMessage(), Toast.LENGTH_LONG).show();
            finish();
        }
    }

    @Override
    protected void onDestroy() {
        State.launchShowing = false;
        if (!State.fgBeforeLaunch.isEmpty()) State.fgPkg = State.fgBeforeLaunch;
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ) {
            int f = feature();
            if (resultCode == RESULT_OK && data != null) {
                Intent i = new Intent(this, CaptureService.class);
                i.putExtra(CaptureService.EXTRA_CODE, resultCode);
                i.putExtra(CaptureService.EXTRA_DATA, data);
                startForegroundService(i);
                if (f >= 0 && f <= 3) State.setOn(f, true);
            } else if (f == State.F_AUTO || f == State.F_HOLD) {
                // tanpa rekam layar, auto tap / tahan tetap jalan tapi tidak bisa berhenti sendiri saat mati
                State.setOn(f, true);
                Toast.makeText(this, "Izin rekam layar ditolak. " + State.NAMES[f]
                        + " tetap jalan, tapi TIDAK berhenti sendiri saat karakter mati.", Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(this, "Izin rekam layar ditolak. Aturan 1 dan 2 butuh izin ini.", Toast.LENGTH_LONG).show();
            }
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
