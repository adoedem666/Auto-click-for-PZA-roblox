package com.bunkerhelper;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;
import android.widget.Toast;

/**
 * Layar transparan yang dibuka dari tombol cepat / notifikasi / panel, di atas game.
 * - Biasa: hanya menampilkan panel.
 * - EXTRA_THEN = "bunker": minta izin rekam layar (jika belum), lalu nyalakan AUTO BUNKER.
 */
public class LaunchActivity extends Activity {

    public static final String EXTRA_THEN = "then";
    private static final int REQ = 2001;

    private boolean wantBunker() {
        return "bunker".equals(getIntent().getStringExtra(EXTRA_THEN));
    }

    private boolean wantAuto() {
        return "auto".equals(getIntent().getStringExtra(EXTRA_THEN));
    }

    private void turnOn() {
        if (wantBunker()) State.running = true;
        if (wantAuto()) State.autoRunning = true;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TapService ts = TapService.instance;
        if (ts == null) {
            Toast.makeText(this, "Aksesibilitas \"Bunker Helper (ketuk otomatis)\" belum aktif. Nyalakan dulu.", Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            finish();
            return;
        }
        ts.showPanel();
        if (!wantBunker() && !wantAuto()) {
            finish();
            return;
        }
        if (State.capturing) {
            turnOn();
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
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ) {
            if (resultCode == RESULT_OK && data != null) {
                Intent i = new Intent(this, CaptureService.class);
                i.putExtra(CaptureService.EXTRA_CODE, resultCode);
                i.putExtra(CaptureService.EXTRA_DATA, data);
                startForegroundService(i);
                turnOn();
            } else if (wantAuto()) {
                // tanpa rekam layar, auto tap tetap jalan tapi tidak bisa berhenti sendiri saat mati
                State.autoRunning = true;
                Toast.makeText(this, "Izin rekam layar ditolak. Auto tap tetap jalan, tapi TIDAK berhenti sendiri saat karakter mati.", Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(this, "Izin rekam layar ditolak. AUTO BUNKER butuh izin ini (AUTO TAP tetap bisa).", Toast.LENGTH_LONG).show();
            }
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
