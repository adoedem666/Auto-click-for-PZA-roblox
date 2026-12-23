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
 * The app screen: status first, then the panel and stop buttons, setup (folded once it's done), one card per feature
 * that says what it does with its settings, and folded rows for what is rarely needed.
 */
public class MainActivity extends Activity {

    private static final int BG = 0xFF121212, CARD = 0xFF1E1E1E, STROKE = 0xFF2E2E2E, BTN = 0xFF2C2C2C;
    private static final int TXT = 0xFFFFFFFF, SEC = 0xFFB3B3B3, MUTED = 0xFF8A8A8A, SUB = 0xFF9A9A9A;
    private static final int GREEN = 0xFF2E7D32, GREEN_T = 0xFF81C784, RED_T = 0xFFEF9A9A, ORANGE_T = 0xFFFFB74D;

    private SharedPreferences sp;
    private final Handler h = new Handler(Looper.getMainLooper());

    // status rows: Hold, Walk, Enter, Tap
    private final View[] stDot = new View[4];
    private final TextView[] stVal = new TextView[4];
    private final int[] stShown = { -1, -1, -1, -1 };
    private TextView crashWarn, captureLine, errText;

    // setup
    private LinearLayout setupSummary, setupCard;
    private TextView setupSummaryAction, stepA11y, stepNotif, a11yBtn, notifBtn, restrictedHint, restrictedBtn;
    private boolean setupOpen = false;

    private TextView refLine, segOne, segAll;
    private Section boxSection, logSection;
    private ImageView boxImage;
    private TextView boxInfo, logText;
    private Bitmap shownBitmap;
    private int shownLogVersion = -1;
    private boolean resumed = false;

    /** Numbers and switches that can also be changed in the panel: updated in refresh(). */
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

        // ---------------------------------------------------------- title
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
        String[] names = { "Hold", "Walk", "Enter", "Tap" };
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

        TextView show = chip("Show the panel over the game", GREEN, v -> openPanel());
        show.setTextSize(15);
        show.setMinHeight(dp(52));
        show.setBackground(rounded(GREEN, 12, 0));
        root.addView(show, fillLp(12));
        TextView stop = chip("Stop everything", CARD, v -> stopAll());
        stop.setTextSize(15);
        stop.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        stop.setTextColor(RED_T);
        stop.setMinHeight(dp(48));
        stop.setBackground(rounded(CARD, 12, 0xFF3A3A3A));
        root.addView(stop, fillLp(8));

        // ---------------------------------------------------------- setup
        // done: one row "Setup done" (tap to look); not done: the full card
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
        text(sCol, "Setup done", 15, TXT, true);
        text(sCol, "Accessibility is on \u00B7 Notifications allowed", 12, SUB, false);
        setupSummaryAction = text(setupSummary, "View \u203A", 13, SEC, false);
        setupSummaryAction.setPadding(dp(8), 0, 0, 0);
        setupSummary.setOnClickListener(v -> {
            haptic(v);
            setupOpen = !setupOpen;
            refresh();
        });
        root.addView(setupSummary, fillLp(12));

        setupCard = card(root, 8);
        text(setupCard, "Setup", 16, TXT, true);
        stepA11y = text(setupCard, "", 13, SEC, false);
        stepA11y.setPadding(0, dp(8), 0, 0);
        // this button always shows and always opens Accessibility
        a11yBtn = chip("Open Accessibility settings", BTN, v -> openA11ySettings());
        setupCard.addView(a11yBtn, fillLp(6));
        if (Build.VERSION.SDK_INT >= 33) {
            restrictedHint = text(setupCard, "Is the \"" + getString(R.string.a11y_label) + "\" switch grey? Android blocks "
                    + "it for apps installed from an APK. Open App info, tap the \u22EE menu (top right) and choose "
                    + "\"Allow restricted settings\", then go back to Accessibility.", 12, MUTED, false);
            restrictedHint.setPadding(0, dp(10), 0, 0);
            restrictedBtn = chip("Open App info", BTN, v -> {
                try {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + getPackageName())));
                    toast("In App info: \u22EE menu (top right) > \"Allow restricted settings\".");
                } catch (Exception ignored) { }
            });
            setupCard.addView(restrictedBtn, fillLp(6));
        }
        stepNotif = text(setupCard, "", 13, SEC, false);
        stepNotif.setPadding(0, dp(10), 0, 0);
        notifBtn = chip("Allow notifications", BTN, v -> {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, 1);
        });
        setupCard.addView(notifBtn, fillLp(6));
        text(setupCard, "Android also asks for screen capture the first time you turn Enter on. It asks again whenever the "
                + "capture was stopped.", 12, MUTED, false).setPadding(0, dp(10), 0, 0);

        // ---------------------------------------------------------- Enter
        LinearLayout ent = card(root, 12);
        about(ent, "Enter", "Watches the yellow box and taps the green Enter Bunker button the moment it appears. "
                + "It goes before Tap and doesn't make Hold or Walk let go.");
        refLine = text(ent, "", 13, SEC, false);
        refLine.setPadding(0, dp(8), 0, 0);
        stepper(ent, "Tap length", "How long it presses the button. Shorter gets you in sooner, but if it's too short the "
                + "game may miss the tap.", Prefs.TAP_MS, Prefs.D_TAP_MS, Prefs.TAP_STEPS, " ms");
        stepper(ent, "Retry after", "Only when the same button is still there after a tap. Too short can tap Exit by mistake. "
                + "A new bunker is always tapped at once.", Prefs.RETRY_MS, Prefs.D_RETRY_MS, Prefs.RETRY_STEPS, " ms");

        // ---------------------------------------------------------- Hold and Walk
        LinearLayout hold = card(root, 12);
        about(hold, "Hold", "Keeps a finger pressed on your hold points (H), for example on the bunker skill, so the next "
                + "bunker drops by itself.");
        toggle(hold, "Keep holding inside the bunker", "On: the skill stays pressed, so the next bunker is ready sooner. "
                + "Off: it lets go while the red Exit button shows (only works while Enter is on).", Prefs.HOLD_INSIDE, true);

        LinearLayout walk = card(root, 12);
        about(walk, "Walk", "Pushes the joystick in one direction and keeps it there, for example to stay against the edge of "
                + "the map when zombies push you. Place J on the joystick and J\u2192 where the thumb should go: farther "
                + "away is faster.");

        // ---------------------------------------------------------- Tap
        LinearLayout at = card(root, 12);
        about(at, "Tap", "Taps your tap points (T) again and again, for example a skill that has to be tapped instead of held.");
        stepper(at, "Tap every", "Time from the start of one tap to the start of the next.",
                Prefs.AT_EVERY, Prefs.D_AT_EVERY, Prefs.AT_EVERY_STEPS, " ms");
        stepper(at, "Press length", "How long each tap presses. Over 100 ms can make Enter wait for it.",
                Prefs.AT_PRESS, Prefs.D_AT_PRESS, Prefs.AT_PRESS_STEPS, " ms");
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setPadding(dp(4), dp(4), dp(4), dp(4));
        seg.setBackground(rounded(BG, 12, 0));
        segOne = segment("One by one", false);
        segAll = segment("All together", true);
        LinearLayout.LayoutParams s1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams s2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        s2.leftMargin = dp(4);
        seg.addView(segOne, s1);
        seg.addView(segAll, s2);
        at.addView(seg, fillLp(12));
        text(at, "With several points: T1, then T2, and so on, or all of them at the same time. While Hold or Walk is on, "
                + "\"All together\" taps them right after each other.", 12, SUB, false)
                .setPadding(0, dp(6), 0, 0);

        // ---------------------------------------------------------- rarely needed: folded
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setBackground(rounded(CARD, 14, STROKE));
        root.addView(list, fillLp(12));

        boxSection = section(list, "What the yellow box sees", "", false);
        text(boxSection.body, "Use this to check that the box is in the right place. The picture updates every second while "
                + "Enter is on.", 12, SUB, false);
        boxImage = new ImageView(this);
        boxImage.setAdjustViewBounds(true);
        boxImage.setMaxHeight(dp(140));
        boxImage.setScaleType(ImageView.ScaleType.FIT_START);
        boxSection.body.addView(boxImage, fillLp(8));
        boxInfo = text(boxSection.body, "", 13, SEC, false);
        boxInfo.setPadding(0, dp(6), 0, 0);
        boxSection.onToggle = this::updatePreviewWanted;

        Section adv = section(list, "Advanced", "Only needed when something isn't recognised", true);
        stepper(adv.body, "Look at the box every", "Shortest time between two looks. Lower reacts faster, higher saves "
                + "battery.", Prefs.CHECK_MS, Prefs.D_CHECK_MS, Prefs.CHECK_STEPS, " ms");
        stepper(adv.body, "Sample match", "How much a button must look like your Enter sample. Lower it if Enter is missed, "
                + "raise it if the wrong button is tapped.", Prefs.MIN_MATCH, Prefs.D_MIN_MATCH, Prefs.MATCH_STEPS, " %");
        stepper(adv.body, "Green needed", "How much of the yellow box must be bright green to count as a button. Lower it if "
                + "your box is much bigger than the button.", Prefs.GREEN_PCT, Prefs.D_GREEN_PCT, Prefs.GREEN_STEPS, " %");
        toggle(adv.body, "Picture is upside down", "Turn on only if the picture under \"What the yellow box sees\" is upside "
                + "down.", Prefs.FLIP, false);
        toggle(adv.body, "Long press mode (backup)", "Leave this off. Turn it on only if Hold or Walk keeps letting go while "
                + "you don't touch the screen. It uses one long press at a time, so Hold and Walk let go very briefly at every "
                + "Enter tap and every few seconds.", Prefs.LONG_MODE, false, on -> {
                    TapService ts = TapService.instance;
                    if (ts != null) ts.touch.setLongMode(on);
                });
        LinearLayout refBtns = row(adv.body);
        refBtns.setPadding(0, dp(14), 0, 0);
        TextView delE = chip("Delete Enter sample", BTN, v -> {
            sp.edit().remove(Prefs.REF_ENTER).apply();
            State.setEnter(false);
            State.log("Enter sample deleted");
            toast("Enter sample deleted. Save a new one in Set positions.");
        });
        TextView delR = chip("Delete Revive sample", BTN, v -> {
            sp.edit().remove(Prefs.REF_REVIVE).apply();
            State.log("Revive sample deleted");
            toast("Revive sample deleted.");
        });
        delE.setTextSize(13);
        delR.setTextSize(13);
        refBtns.addView(delE, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams dr = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        dr.leftMargin = dp(6);
        refBtns.addView(delR, dr);

        logSection = section(list, "Log", "", true);
        text(logSection.body, "What the app did, with exact times. If something is slow or goes wrong, copy it and send it along.",
                12, SUB, false);
        LinearLayout lh = row(logSection.body);
        lh.setPadding(0, dp(8), 0, 0);
        TextView copy = chip("Copy", BTN, v -> copy("PZAautomation log", "PZAautomation " + versionName() + " \u00B7 " + State.device() + "\n" + State.logTail(300)));
        TextView clear = chip("Clear", BTN, v -> { State.clearLog(); refresh(); });
        lh.addView(copy, wrapLp(0));
        lh.addView(clear, wrapLp(6));
        logText = text(logSection.body, "", 12, SEC, false);
        logText.setTypeface(Typeface.MONOSPACE);
        logText.setPadding(0, dp(8), 0, 0);

        Section help = section(list, "How to use", "First time, panel colours, tips", true);
        String[][] tips = {
                { "First time", "1. Finish the setup above, tap \"Show the panel over the game\" and open Roblox.\n"
                        + "2. On the panel tap Set positions. Drag H to your bunker skill, J to the joystick and J\u2192 to the "
                        + "direction you want to walk.\n"
                        + "3. Put the yellow box around the Enter Bunker button. While the button is showing, tap Save Enter. "
                        + "When you die and Revive is showing, tap Save Revive.\n"
                        + "4. Tap Done, then turn on Hold, Walk and Enter." },
                { "Panel", "Tap a card to turn it on or off. Green is running, orange is on but can't work right now, grey is "
                        + "off. \u2014 shrinks the panel to a small bar, the round \u2304 button opens it again, \u283F drags "
                        + "it, and \u2715 stops everything." },
                { "Touching the screen yourself", "Android takes the app's fingers off the game when you touch it. Hold and Walk "
                        + "press again half a second later. If you are still dragging by then, they take over and your drag ends, "
                        + "so short touches work best." },
                { "Privacy", "The screen capture is only used to look for the button inside the yellow box. Nothing is saved as a "
                        + "picture or sent anywhere." },
        };
        for (int i = 0; i < tips.length; i++) {
            text(help.body, tips[i][0], 13, TXT, true).setPadding(0, i == 0 ? 0 : dp(12), 0, dp(2));
            text(help.body, tips[i][1], 13, SEC, false);
        }

        errText = text(root, "", 12, MUTED, false);
        errText.setPadding(dp(2), dp(12), dp(2), 0);
        errText.setOnClickListener(v -> {
            String all = sp.getString(CrashLog.LAST_CRASH, "") + "\n" + sp.getString(CrashLog.LAST_ERROR, "");
            copy("PZAautomation error", "PZAautomation " + versionName() + " \u00B7 " + State.device() + "\n" + all.trim());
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

    /** The picture of the box is only made while someone can see it. */
    private void updatePreviewWanted() {
        State.previewWanted = resumed && boxSection != null && boxSection.open;
    }

    // ------------------------------------------------------------------ actions

    private void openPanel() {
        TapService ts = TapService.instance;
        if (ts == null) {
            openA11ySettings(); // the panel needs the accessibility service
            return;
        }
        ts.showPanel();
        toast("The panel is showing. Open the game.");
        moveTaskToBack(true);
    }

    private void stopAll() {
        State.stopAll();
        stopService(new Intent(this, CaptureService.class));
        TapService ts = TapService.instance;
        if (ts != null) ts.hidePanel();
        toast("Everything stopped.");
    }

    private void openA11ySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            toast("Turn on \"" + getString(R.string.a11y_label) + "\". It may be under \"Installed apps\" or "
                    + "\"Downloaded apps\".");
        } catch (Exception e) {
            toast("Open your phone's Settings > Accessibility yourself.");
        }
    }

    /** 2 = running, 1 = on in Android's settings but not running (can happen after an update), 0 = off. */
    private int a11yState() {
        if (TapService.instance != null) return 2;
        String s = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return s != null && s.contains(getPackageName() + "/") ? 1 : 0;
    }

    private boolean notifOk() {
        return Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
    }

    private void setStatus(int i, Status s) {
        setIf(stVal[i], s.full);
        int level = s.level;
        if (level == stShown[i]) return;
        stShown[i] = level;
        int c = level == Status.ON ? GREEN_T : (level == Status.WAIT ? ORANGE_T : SEC);
        stVal[i].setTextColor(c);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        if (level == Status.OFF) {
            d.setStroke(dp(2), MUTED); // off: an empty ring, so not only the colour is different
        } else {
            d.setColor(c);
        }
        stDot[i].setBackground(d);
    }

    private void refresh() {
        long crashAt = sp.getLong(CrashLog.LAST_CRASH_AT, 0);
        if (crashAt > 0) {
            setIf(crashWarn, "The app crashed earlier. Tap the error text at the very bottom to copy it, then send it along.");
            crashWarn.setVisibility(View.VISIBLE);
        } else {
            crashWarn.setVisibility(View.GONE);
        }

        // ---- status (same colours as the panel)
        setStatus(0, Status.hold(sp));
        setStatus(1, Status.walk(sp));
        setStatus(2, Status.enter(sp));
        setStatus(3, Status.tap(sp));
        boolean boxSet = sp.getInt(Prefs.BOX_W, 0) >= 10;
        setIf(captureLine, "Screen capture " + (State.capturing ? "on" : "off")
                + " \u00B7 Yellow box " + (boxSet ? "set" : "not set"));

        // ---- setup
        int a = a11yState();
        boolean n = notifOk();
        boolean ready = a == 2 && n;
        setupSummary.setVisibility(ready ? View.VISIBLE : View.GONE);
        setupCard.setVisibility(!ready || setupOpen ? View.VISIBLE : View.GONE);
        setIf(setupSummaryAction, setupOpen ? "Close" : "View \u203A");
        String label = "\"" + getString(R.string.a11y_label) + "\"";
        setIf(stepA11y, a == 2 ? "\u2713 Accessibility is on"
                : a == 1 ? "1. " + label + " is on in Accessibility but not running. Turn it off and on again."
                : "1. Turn on " + label + " in Accessibility. The app needs it to touch the screen and show the panel.");
        stepA11y.setTextColor(a == 2 ? GREEN_T : ORANGE_T);
        setIf(a11yBtn, a == 2 ? "Accessibility settings" : "Open Accessibility settings");
        if (restrictedBtn != null) {
            // only needed while the switch can't be turned on
            int vis = a == 0 ? View.VISIBLE : View.GONE;
            restrictedHint.setVisibility(vis);
            restrictedBtn.setVisibility(vis);
        }
        setIf(stepNotif, n ? "\u2713 Notifications allowed"
                : "2. Allow notifications, so you can stop everything from the notification.");
        stepNotif.setTextColor(n ? GREEN_T : ORANGE_T);
        notifBtn.setVisibility(n ? View.GONE : View.VISIBLE);

        // ---- button samples
        boolean hasE = Prefs.hasRef(sp, Prefs.REF_ENTER);
        boolean hasR = Prefs.hasRef(sp, Prefs.REF_REVIVE);
        setIf(refLine, hasE
                ? "\u2713 Enter sample saved  \u00B7  " + (hasR ? "\u2713 Revive sample saved" : "No Revive sample yet (recommended)")
                : "\u2717 No Enter sample yet, so Enter can't work. On the panel: Set positions > Save Enter");
        refLine.setTextColor(hasE ? (hasR ? GREEN_T : SEC) : ORANGE_T);

        // ---- numbers and choices that may have been changed in the panel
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

        // ---- what the yellow box sees
        String boxSub;
        if (!State.enterOn || !State.capturing) {
            boxSub = "Turn on Enter to see it";
            setIf(boxInfo, "Turn on Enter to see what is in the box.");
        } else {
            int min = sp.getInt(Prefs.GREEN_PCT, Prefs.D_GREEN_PCT);
            String verdict;
            if (State.isEnter) verdict = "This is Enter Bunker, it gets tapped";
            else if (State.matchEnter >= 0) verdict = "A different green button, not tapped";
            else if (State.inside) verdict = "Red Exit button: you are inside";
            else verdict = "No button";
            String match = State.matchEnter < 0 ? "" : "\nLooks like Enter: " + State.matchEnter + "% (needs "
                    + sp.getInt(Prefs.MIN_MATCH, Prefs.D_MIN_MATCH) + "%)"
                    + (State.matchRevive >= 0 ? "  \u00B7  like Revive: " + State.matchRevive + "%" : "");
            setIf(boxInfo, "Green " + State.greenPct + "% (needs " + min + "%)  \u00B7  Red " + State.redPct
                    + "%" + match + "\n\u2192 " + verdict);
            boxSub = verdict;
        }
        setIf(boxSection.sub, boxSub);
        if (boxSection.open) {
            Bitmap bm = State.boxPreview;
            if (bm != null && bm != shownBitmap) {
                shownBitmap = bm;
                boxImage.setImageBitmap(bm);
            }
        }

        // ---- log
        if (State.logVersion != shownLogVersion) {
            shownLogVersion = State.logVersion;
            String t = State.logTail(25);
            logText.setText(t.isEmpty() ? "-" : t);
            String last = State.logTail(1);
            setIf(logSection.sub, last.isEmpty() ? "Nothing yet" : last);
        }

        String err = sp.getString(CrashLog.LAST_ERROR, "");
        if (crashAt > 0 || !err.isEmpty()) {
            String first = crashAt > 0 ? sp.getString(CrashLog.LAST_CRASH, "") : err;
            int nl = first.indexOf('\n', first.indexOf('\n') + 1);
            setIf(errText, "Last error (tap to copy and clear):\n" + (nl > 0 ? first.substring(0, nl) : first));
            errText.setVisibility(View.VISIBLE);
        } else {
            errText.setVisibility(View.GONE);
        }
    }

    // ------------------------------------------------------------------ small helpers for the screen

    /** A folded row: title + one line + ›. Tap to open it. */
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
            State.log("Tap: " + (all ? "all points together" : "one by one"));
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

    /** Set the text only when it changed: setText always makes the whole screen lay itself out again. */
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
        toast("Copied");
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

    /** Title of a feature card and what the feature does. */
    private void about(LinearLayout card, String name, String what) {
        text(card, name, 16, TXT, true);
        text(card, what, 13, SEC, false).setPadding(0, dp(4), 0, 0);
    }

    /** One setting: name and what it does, then  −  value  +  (saved right away). */
    private void stepper(ViewGroup parent, String name, String hint, String key, int def, int[] steps, String unit) {
        LinearLayout r = row(parent);
        r.setPadding(0, dp(12), 0, 0);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        text(col, name, 14, TXT, false);
        text(col, hint, 12, SUB, false);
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
        minus.setContentDescription("Less: " + name);
        plus.setContentDescription("More: " + name);
        r.addView(minus, wrapLp(6));
        r.addView(val, wrapLp(0));
        r.addView(plus, wrapLp(0));
        steppers.add(new Object[] { val, key, def, unit });
    }

    private void toggle(ViewGroup parent, String name, String hint, String key, boolean def) {
        toggle(parent, name, hint, key, def, null);
    }

    /** after: runs when the user flips the switch (not when it is only updated to a value changed elsewhere). */
    private void toggle(ViewGroup parent, String name, String hint, String key, boolean def,
                        java.util.function.Consumer<Boolean> after) {
        LinearLayout r = row(parent);
        r.setPadding(0, dp(12), 0, 0);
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
            State.log(name + ": " + (on ? "on" : "off"));
            if (after != null) after.accept(on);
        });
        r.addView(sw, wrapLp(12));
        switches.add(new Object[] { sw, key, def });
    }
}
