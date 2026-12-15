package com.pzaautomation;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;
import android.widget.Toast;

/**
 * Layar transparan di atas game (dari tombol cepat / notifikasi / panel).
 * - Biasa: hanya menampilkan panel.
 * - EXTRA_START_ENTER: minta izin rekam layar (kalau belum), lalu nyalakan Auto Enter Bunker.
 */
public class LaunchActivity extends Activity {

    public static final String EXTRA_START_ENTER = "start_enter";
    /** Hanya mulai rekam layar (untuk menyimpan contoh tombol), tanpa menyalakan Auto Enter Bunker. */
    public static final String EXTRA_CAPTURE = "capture";
    private static final int REQ = 2001;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashLog.install(this);
        TapService ts = TapService.instance;
        if (ts == null) {
            Toast.makeText(this, "Aksesibilitas \"" + getString(R.string.a11y_label) + "\" belum aktif. Nyalakan dulu.",
                    Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            finish();
            return;
        }
        ts.showPanel();
        if (!startEnter() && !getIntent().getBooleanExtra(EXTRA_CAPTURE, false)) {
            finish();
            return;
        }
        if (State.capturing) {
            if (startEnter()) State.setEnter(true);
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

    private boolean startEnter() {
        return getIntent().getBooleanExtra(EXTRA_START_ENTER, false);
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
                if (startEnter()) State.setEnter(true);
            } else {
                CaptureService.sampleReq = 0;
                Toast.makeText(this, "Izin rekam layar ditolak. Auto Enter Bunker butuh izin ini untuk melihat tombolnya.",
                        Toast.LENGTH_LONG).show();
            }
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
