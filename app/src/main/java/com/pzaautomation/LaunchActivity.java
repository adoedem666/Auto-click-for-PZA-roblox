package com.pzaautomation;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;
import android.widget.Toast;

/**
 * A see-through screen on top of the game (from the quick settings tile, the notification or the panel).
 * - Normally: only shows the panel.
 * - EXTRA_START_ENTER: asks for screen capture (if needed), then turns Enter on.
 */
public class LaunchActivity extends Activity {

    public static final String EXTRA_START_ENTER = "start_enter";
    /** Only start screen capture (to pick the color), without turning Enter on. */
    public static final String EXTRA_CAPTURE = "capture";
    private static final int REQ = 2001;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashLog.install(this);
        TapService ts = TapService.instance;
        if (ts == null) {
            Toast.makeText(this, "Turn on \"" + getString(R.string.a11y_label) + "\" in Accessibility first.",
                    Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            finish();
            return;
        }
        ts.setAsking(false); // never leave the panel hidden when it is opened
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
            ts.setAsking(true);
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ);
        } catch (Exception e) {
            ts.setAsking(false);
            Toast.makeText(this, "Could not ask for screen capture: " + e.getMessage(), Toast.LENGTH_LONG).show();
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
            TapService ts = TapService.instance;
            if (ts != null) ts.setAsking(false);
            if (resultCode == RESULT_OK && data != null) {
                Intent i = new Intent(this, CaptureService.class);
                i.putExtra(CaptureService.EXTRA_CODE, resultCode);
                i.putExtra(CaptureService.EXTRA_DATA, data);
                startForegroundService(i);
                if (startEnter()) State.setEnter(true);
            } else {
                CaptureService.pickReq = false;
                Toast.makeText(this, "Screen capture was not allowed. Enter needs it to see the button.",
                        Toast.LENGTH_LONG).show();
            }
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
