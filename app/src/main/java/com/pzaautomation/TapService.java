package com.pzaautomation;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The accessibility service: everything that is shown on top of the game.
 * - the floating panel (4 cards + settings) and the small bar it shrinks to,
 * - Set positions: hold points H, tap points T, joystick J / J→ and the yellow box for the Enter button.
 * The touches themselves are made by {@link TouchEngine}.
 */
public class TapService extends AccessibilityService {

    public static volatile TapService instance;

    /** Height of the small bar's buttons (dp). They are pills: the corner radius is half of this. */
    private static final int MINI_H = 44;

    // colours
    private static final int BG_PANEL = 0xF2161616, BTN = 0xFF3A3A3A, BTN_GREEN = 0xFF2E7D32;
    private static final int CARD_OFF = 0xFF2A2A2A, CARD_ON = 0xFF1E5E2A, CARD_WAIT = 0xFF7A4508;
    private static final int TXT_SEC = 0xFFB0B0B0, TXT_HINT = 0xFF9A9A9A, PILL_OFF_TXT = 0xFFBDBDBD;
    /** Text on a card: light green (running), cream (waiting). */
    private static final int ST_ON = 0xFFE3F1E4, ST_WAIT = 0xFFFBE9D6;
    private static final int HOLD_COLOR = 0xCC8E24AA, TAP_COLOR = 0xCC1E88E5, WALK_COLOR = 0xCC00897B, BOX_COLOR = 0xFFFFEB3B;

    private WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean alive = false;
    TouchEngine touch;

    // ================================================================== start and stop

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        CrashLog.install(this);
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        touch = new TouchEngine(this);
        touch.start();
        alive = true;
        instance = this;
        State.log("Touch service on \u00B7 " + State.device() + (Prefs.get(this).getBoolean(Prefs.LONG_MODE, false) ? " (Long press mode)" : ""));
        if (Prefs.get(this).getBoolean(Prefs.PANEL_SHOWN, false)) showPanel();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }

    @Override public void onInterrupt() { }

    @Override
    public boolean onUnbind(Intent intent) {
        shutdown();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }

    private void shutdown() {
        if (!alive) return;
        alive = false;
        instance = null;
        State.stopAll();
        touch.stop();
        main.post(this::removeAllOverlays);
    }

    // ================================================================== turning things on and off

    private void toggleHold() {
        if (State.holdOn) {
            State.setHold(false);
        } else {
            if (Prefs.points(Prefs.get(this), Prefs.HOLD).isEmpty()) {
                toast("Hold needs a point. Tap \"Set positions\" and add a hold point (H).");
                return;
            }
            State.setHold(true);
        }
        updatePanel();
    }

    private void toggleWalk() {
        if (State.walkOn) {
            State.setWalk(false);
        } else {
            if (Prefs.walk(Prefs.get(this)) == null) {
                toast("Walk needs the joystick. Tap \"Set positions\", add the joystick, then place J and J\u2192.");
                return;
            }
            State.setWalk(true);
        }
        updatePanel();
    }

    private void toggleTap() {
        if (State.tapOn) {
            State.setTap(false);
        } else {
            if (Prefs.points(Prefs.get(this), Prefs.TAP).isEmpty()) {
                toast("Tap needs a point. Tap \"Set positions\" and add a tap point (T).");
                return;
            }
            State.setTap(true);
        }
        updatePanel();
    }

    private void toggleEnter() {
        if (State.enterOn) {
            State.setEnter(false);
            updatePanel();
            return;
        }
        if (Prefs.get(this).getInt(Prefs.BOX_W, 0) < 10) {
            toast("Enter needs the yellow box. Tap \"Set positions\" and put it where the Enter Bunker button appears.");
            return;
        }
        if (Prefs.decode(Prefs.get(this).getString(Prefs.REF_ENTER, null)) == null) {
            toast("Enter needs a sample of the button. Tap \"Set positions\", then \"Save Enter\" while Enter Bunker is showing in the yellow box.");
            return;
        }
        if (!State.capturing) {
            // ask for screen capture on top of the game, then turn Enter on
            startActivity(new Intent(this, LaunchActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(LaunchActivity.EXTRA_START_ENTER, true));
            return;
        }
        State.setEnter(true);
        updatePanel();
    }

    /** Save the button that is showing in the yellow box: 1 = Enter Bunker, 2 = Revive. */
    private void saveSample(int which) {
        if (Prefs.get(this).getInt(Prefs.BOX_W, 0) < 10) {
            toast("Place the yellow box first (Set positions).");
            return;
        }
        CaptureService.sampleReq = which;
        State.wake();
        if (!State.capturing) {
            // no screen capture yet: ask first, the sample is taken as soon as it starts
            startActivity(new Intent(this, LaunchActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(LaunchActivity.EXTRA_CAPTURE, true));
        }
    }

    // ================================================================== small helpers for the screens

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    Point realSize() {
        DisplayManager dmg = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        Point real = new Point();
        dmg.getDisplay(Display.DEFAULT_DISPLAY).getRealSize(real);
        return real;
    }

    private WindowManager.LayoutParams overlayParams(int x, int y, int w, int h) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                w, h,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = x;
        lp.y = y;
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        return lp;
    }

    private GradientDrawable rounded(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private TextView chip(String text, float sp, int bg, int fg) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextSize(sp);
        b.setTextColor(fg);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(10), dp(7), dp(10), dp(7));
        b.setBackground(rounded(bg, 8));
        b.setClickable(true);
        return b;
    }

    private TextView text(float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private LinearLayout.LayoutParams fill(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private LinearLayout.LayoutParams weight(int leftDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(leftDp);
        return lp;
    }

    private LinearLayout.LayoutParams wrap(int leftDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(leftDp);
        return lp;
    }

    private static void setIf(TextView t, String s) {
        if (!s.contentEquals(t.getText())) t.setText(s);
    }

    private static void haptic(View v) {
        try { v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); } catch (Exception ignored) { }
    }

    void toast(String msg) {
        main.post(() -> Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_LONG).show());
    }

    /** Keep a window completely on the screen. */
    private void keepOnScreen(View v, WindowManager.LayoutParams lp) {
        if (v == null || lp == null || wm == null || v.getWidth() == 0) return;
        Point real = realSize();
        int nx = Math.max(0, Math.min(lp.x, real.x - v.getWidth()));
        int ny = Math.max(0, Math.min(lp.y, real.y - v.getHeight()));
        if (nx != lp.x || ny != lp.y) {
            lp.x = nx;
            lp.y = ny;
            try { wm.updateViewLayout(v, lp); } catch (Exception ignored) { }
        }
    }

    /** Status of every feature, in the order of NAMES. */
    private Status[] statuses() {
        SharedPreferences sp = Prefs.get(this);
        return new Status[] { Status.hold(sp), Status.enter(sp), Status.tap(sp), Status.walk(sp) };
    }

    private static int cardColor(int level) {
        return level == Status.ON ? CARD_ON : (level == Status.WAIT ? CARD_WAIT : CARD_OFF);
    }

    private static final String[] NAMES = { "Hold", "Enter", "Tap", "Walk" };

    /**
     * The panel or the small bar. Tells the touch engine when your finger is on it (TouchEngine.panelTouch) and when it
     * touches the screen anywhere else (TouchEngine.screenTouch; needs watchTouches).
     */
    private final class PanelLayout extends LinearLayout {
        PanelLayout() { super(TapService.this); }

        @Override
        public boolean dispatchTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_OUTSIDE) {
                touch.screenTouch(e.getDeviceId());
                return true;
            }
            if (a == MotionEvent.ACTION_DOWN) {
                // touches made by the app itself have device id 0 or -1; only a real finger counts
                if (e.getDeviceId() > 0) touch.panelTouch(true);
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                touch.panelTouch(false);
            }
            return super.dispatchTouchEvent(e);
        }
    }

    /** Android also tells this window that a finger went down somewhere else (not where). */
    private static void watchTouches(WindowManager.LayoutParams lp) {
        lp.flags |= WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
    }

    // ================================================================== Android's screen capture question

    private boolean asking = false;

    /** Android's question is shown or gone: the panel would cover it, so it is hidden meanwhile. */
    void setAsking(boolean on) {
        asking = on;
        touch.setAsking(on);
        applyAsking();
        updatePanel();
    }

    private void applyAsking() {
        int v = asking ? View.GONE : View.VISIBLE;
        if (panel != null) panel.setVisibility(v);
        if (mini != null) mini.setVisibility(v);
    }

    // ================================================================== panel

    private LinearLayout panel, settingsBox;
    private WindowManager.LayoutParams panelLp;
    private TextView title, settingsHead, insideChip, modeChip, lastLog;
    /** Cards, in the order of NAMES. */
    private final LinearLayout[] cardBox = new LinearLayout[4];
    private final TextView[] cardPill = new TextView[4], cardSt = new TextView[4];
    private final int[] shownLevel = { -1, -1, -1, -1 };
    private int shownInside = -1, shownMode = -1, shownLogVer = -1;
    /** The numbers shown in the panel, updated when they are changed in the app. */
    private final List<Object[]> adjusters = new ArrayList<>();

    private final Runnable refresher = new Runnable() {
        @Override public void run() {
            try {
                updatePanel();
            } catch (Throwable e) {
                CrashLog.note(TapService.this, "panel", e);
            }
            if (panel != null) main.postDelayed(this, 300);
        }
    };

    /** Smallest distance between a window and the top / bottom of the screen. */
    private static final int PANEL_EDGE_DP = 8;

    /** The part of a window below its title: only as tall as fits on the screen, the rest scrolls. */
    private final class CappedScroll extends ScrollView {
        private final View head, container;

        CappedScroll(View head, View container) {
            super(TapService.this);
            this.head = head;
            this.container = container;
            setVerticalScrollBarEnabled(true);
            setScrollbarFadingEnabled(false);
            setVerticalFadingEdgeEnabled(true);
            setFadingEdgeLength(dp(14));
            setOverScrollMode(OVER_SCROLL_NEVER);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int pad = container.getPaddingTop() + container.getPaddingBottom();
            ViewGroup.LayoutParams lp = getLayoutParams();
            if (lp instanceof ViewGroup.MarginLayoutParams) pad += ((ViewGroup.MarginLayoutParams) lp).topMargin;
            int cap = realSize().y - dp(PANEL_EDGE_DP) * 2 - head.getMeasuredHeight() - pad;
            if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED) {
                cap = Math.min(cap, MeasureSpec.getSize(heightSpec));
            }
            super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(Math.max(dp(96), cap), MeasureSpec.AT_MOST));
        }
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        // rotated: measure the panel again (its height limit changed) and keep everything on the screen
        main.post(() -> {
            if (panel != null && !minimized && !panelHiddenForEdit) panel.requestLayout();
            if (mini != null) mini.post(() -> keepOnScreen(mini, lpMini));
            if (toolbar != null) {
                tbX = tbY = -1; // the bar has another width in the other direction
                hideToolbar();
                showToolbar();
            }
        });
    }

    private Runnable toggleFor(int i) {
        switch (i) {
            case 0: return this::toggleHold;
            case 1: return this::toggleEnter;
            case 2: return this::toggleTap;
            default: return this::toggleWalk;
        }
    }

    public void showPanel() {
        main.post(() -> {
            if (wm == null) return;
            if (panel != null) {
                if (minimized) restorePanel();
                return;
            }
            buildPanel();
            SharedPreferences sp = Prefs.get(this);
            panelLp = overlayParams(sp.getInt(Prefs.PANEL_X, dp(12)), sp.getInt(Prefs.PANEL_Y, dp(40)),
                    dp(300), ViewGroup.LayoutParams.WRAP_CONTENT);
            watchTouches(panelLp);
            applyAsking();
            makeDraggable(title, panel, panelLp, () -> { keepOnScreen(panel, panelLp); savePanelPos(); });
            try {
                wm.addView(panel, panelLp);
            } catch (Exception e) {
                panel = null;
                toast("The panel could not be shown: " + e.getMessage());
                return;
            }
            sp.edit().putBoolean(Prefs.PANEL_SHOWN, true).apply();
            panel.post(() -> keepOnScreen(panel, panelLp));
            main.post(refresher);
            if (sp.getBoolean(Prefs.PANEL_MIN, false)) minimizePanel();
        });
    }

    private LinearLayout card(int i) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(11), dp(9), dp(9), dp(9));
        c.setMinimumHeight(dp(64));
        c.setBackground(rounded(CARD_OFF, 12));
        LinearLayout top = row();
        TextView t = text(16, Color.WHITE, true);
        t.setText(NAMES[i]);
        t.setSingleLine(true);
        TextView pill = text(11, PILL_OFF_TXT, true);
        pill.setPadding(dp(8), dp(1), dp(8), dp(2));
        pill.setBackground(rounded(BTN, 99));
        pill.setText("OFF");
        top.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(pill, wrap(4));
        TextView s = text(12, TXT_SEC, false);
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        c.addView(top, fill(0));
        c.addView(s, fill(4));
        cardBox[i] = c;
        cardPill[i] = pill;
        cardSt[i] = s;
        final Runnable act = toggleFor(i);
        c.setOnClickListener(v -> { haptic(v); act.run(); });
        return c;
    }

    /** One setting: name and what it does, then  -  value  +  (saved right away). */
    private void adjustRow(LinearLayout parent, String label, String hint, String key, int def, int[] steps) {
        LinearLayout r = row();
        LinearLayout l = nameAndHint(label, hint);
        TextView minus = stepBtn("\u2212");
        minus.setContentDescription("Less: " + label);
        TextView plus = stepBtn("+");
        plus.setContentDescription("More: " + label);
        TextView val = text(13, Color.WHITE, true);
        val.setGravity(Gravity.CENTER);
        val.setMinWidth(dp(64));
        View.OnClickListener step = v -> {
            haptic(v);
            SharedPreferences sp = Prefs.get(this);
            int cur = sp.getInt(key, def);
            int next = Prefs.step(steps, cur, v == plus ? 1 : -1);
            if (next == cur) return;
            sp.edit().putInt(key, next).apply();
            val.setText(next + " ms");
            State.log(label + ": " + next + " ms");
        };
        minus.setOnClickListener(step);
        plus.setOnClickListener(step);
        val.setText(Prefs.get(this).getInt(key, def) + " ms");
        r.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(minus, wrap(4));
        r.addView(val, wrap(0));
        r.addView(plus, wrap(0));
        parent.addView(r, fill(6));
        adjusters.add(new Object[] { val, key, def });
    }

    /** A name with one small line below it that says what it does. */
    private LinearLayout nameAndHint(String name, String hint) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView n = text(13, 0xFFE0E0E0, false);
        n.setText(name);
        TextView h = text(11, TXT_HINT, false);
        h.setText(hint);
        col.addView(n);
        col.addView(h);
        return col;
    }

    /** − / + button, big enough for a finger (44 x 38 dp). */
    private TextView stepBtn(String s) {
        TextView b = chip(s, 17, BTN, Color.WHITE);
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(dp(44));
        b.setMinimumWidth(dp(44));
        b.setMinHeight(dp(38));
        b.setMinimumHeight(dp(38));
        b.setBackground(rounded(BTN, 10));
        return b;
    }

    /** 44 dp button (panel title, small bar). */
    private TextView squareBtn(String s, float sp, int bg) {
        TextView b = chip(s, sp, bg, Color.WHITE);
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(dp(44));
        b.setMinimumWidth(dp(44));
        b.setMinHeight(dp(44));
        b.setMinimumHeight(dp(44));
        b.setBackground(rounded(bg, 10));
        return b;
    }

    /** ⠿ at the start of a bar: drag it from here. */
    private TextView grip() {
        TextView g = chip("\u283F", 16, 0x00000000, 0xFF8E8E8E);
        g.setPadding(dp(4), 0, dp(4), 0);
        g.setMinHeight(dp(44));
        g.setMinimumHeight(dp(44));
        g.setMinWidth(dp(28));
        g.setContentDescription("Drag the bar");
        return g;
    }

    private void buildPanel() {
        Arrays.fill(shownLevel, -1);
        shownInside = -1;
        shownMode = -1;
        shownLogVer = -1;
        adjusters.clear();
        panel = new PanelLayout();
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(10), dp(8), dp(10), dp(10));
        panel.setBackground(rounded(BG_PANEL, 14));

        // title: ⠿ drags the panel, — shrinks it to the small bar, ✕ stops everything
        LinearLayout head = row();
        title = text(14, Color.WHITE, true);
        title.setText("\u283F  PZAautomation");
        title.setSingleLine(true);
        title.setMinHeight(dp(44));
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setPadding(dp(2), 0, dp(6), 0);
        TextView min = squareBtn("\u2014", 16, BTN);
        min.setContentDescription("Shrink to a small bar");
        min.setOnClickListener(v -> { haptic(v); minimizePanel(); });
        TextView close = squareBtn("\u2715", 15, 0xFF5D2020);
        close.setContentDescription("Stop everything and close the panel");
        close.setOnClickListener(v -> {
            haptic(v);
            State.stopAll();
            stopService(new Intent(this, CaptureService.class));
            hidePanel();
            toast("Everything stopped and the panel closed.");
        });
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(min, wrap(0));
        head.addView(close, wrap(6));
        panel.addView(head);

        // the content scrolls and is never taller than the screen, so nothing is cut off in landscape
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        CappedScroll scroll = new CappedScroll(head, panel);
        scroll.addView(body, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(scroll, fill(8));
        // the panel changed size (rotated, Settings opened or closed): keep it on the screen
        panel.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (b - t != ob - ot || r - l != or - ol) v.post(() -> keepOnScreen(panel, panelLp));
        });

        // the cards: what you use while playing
        LinearLayout cards1 = row();
        cards1.addView(card(0), weight(0));
        cards1.addView(card(3), weight(8));
        LinearLayout cards2 = row();
        cards2.addView(card(1), weight(0));
        cards2.addView(card(2), weight(8));
        body.addView(cards1, fill(0));
        body.addView(cards2, fill(8));

        // Settings (folded) + Set positions
        LinearLayout actions = row();
        settingsHead = chip("", 13, 0xFF2C2C2C, 0xFFD6D6D6);
        settingsHead.setTypeface(Typeface.DEFAULT);
        settingsHead.setMinHeight(dp(44));
        settingsHead.setOnClickListener(v -> {
            haptic(v);
            SharedPreferences sp = Prefs.get(this);
            boolean open = !sp.getBoolean(Prefs.PANEL_SETTINGS, false);
            sp.edit().putBoolean(Prefs.PANEL_SETTINGS, open).apply();
            applySettingsOpen(open);
        });
        TextView pos = chip("Set positions", 13, 0xFFFFD54F, 0xFF3E2C00);
        pos.setMinHeight(dp(44));
        pos.setOnClickListener(v -> { haptic(v); startEdit(); });
        actions.addView(settingsHead, weight(0));
        actions.addView(pos, weight(8));
        body.addView(actions, fill(8));

        settingsBox = new LinearLayout(this);
        settingsBox.setOrientation(LinearLayout.VERTICAL);
        adjustRow(settingsBox, "Enter: tap length", "How long it presses the button",
                Prefs.TAP_MS, Prefs.D_TAP_MS, Prefs.TAP_STEPS);
        adjustRow(settingsBox, "Enter: retry after", "Only if the same button stays. New bunkers never wait",
                Prefs.RETRY_MS, Prefs.D_RETRY_MS, Prefs.RETRY_STEPS);
        adjustRow(settingsBox, "Tap: every", "Time from one tap to the next",
                Prefs.AT_EVERY, Prefs.D_AT_EVERY, Prefs.AT_EVERY_STEPS);
        adjustRow(settingsBox, "Tap: press length", "How long each tap presses",
                Prefs.AT_PRESS, Prefs.D_AT_PRESS, Prefs.AT_PRESS_STEPS);
        modeChip = chip("", 12, BTN, Color.WHITE);
        modeChip.setMinHeight(dp(40));
        modeChip.setOnClickListener(v -> {
            haptic(v);
            SharedPreferences sp = Prefs.get(this);
            boolean all = !sp.getBoolean(Prefs.AT_ALL, false);
            sp.edit().putBoolean(Prefs.AT_ALL, all).apply();
            State.log("Tap: " + (all ? "all points together" : "one by one"));
            updatePanel();
        });
        settingsBox.addView(modeChip, fill(8));
        insideChip = chip("", 12, BTN, Color.WHITE);
        insideChip.setMinHeight(dp(40));
        insideChip.setOnClickListener(v -> {
            haptic(v);
            SharedPreferences sp = Prefs.get(this);
            boolean now = !sp.getBoolean(Prefs.HOLD_INSIDE, true);
            sp.edit().putBoolean(Prefs.HOLD_INSIDE, now).apply();
            State.log("Keep holding inside the bunker: " + (now ? "on" : "off"));
            updatePanel();
        });
        settingsBox.addView(insideChip, fill(6));
        body.addView(settingsBox, fill(2));
        applySettingsOpen(Prefs.get(this).getBoolean(Prefs.PANEL_SETTINGS, false));

        lastLog = text(11, 0xFF9A9A9A, false);
        lastLog.setSingleLine(true);
        lastLog.setEllipsize(TextUtils.TruncateAt.END);
        body.addView(lastLog, fill(8));
    }

    private void applySettingsOpen(boolean open) {
        settingsBox.setVisibility(open ? View.VISIBLE : View.GONE);
        settingsHead.setText("Settings " + (open ? "\u25B4" : "\u25BE"));
        if (open && !adjusters.isEmpty()) {
            SharedPreferences sp = Prefs.get(this);
            for (Object[] a : adjusters) {
                setIf((TextView) a[0], sp.getInt((String) a[1], (Integer) a[2]) + " ms");
            }
        }
    }

    private void savePanelPos() {
        WindowManager.LayoutParams lp = minimized && lpMini != null ? lpMini : panelLp;
        if (lp == null) return;
        Prefs.get(this).edit().putInt(Prefs.PANEL_X, lp.x).putInt(Prefs.PANEL_Y, lp.y).apply();
    }

    public void hidePanel() {
        Prefs.get(this).edit().putBoolean(Prefs.PANEL_SHOWN, false).apply();
        main.post(this::removeAllOverlays);
    }

    private void removeAllOverlays() {
        hideMarkers();
        hideToolbar();
        removeMini();
        minimized = false;
        if (panel != null && wm != null && !panelHiddenForEdit) {
            try { wm.removeView(panel); } catch (Exception ignored) { }
        }
        panelHiddenForEdit = false;
        panel = null;
    }

    private void updatePanel() {
        if (panel == null) return;
        if (panelHiddenForEdit) return;
        Status[] st = statuses();
        if (minimized) {
            updateMini(st);
            return;
        }

        for (int i = 0; i < 4; i++) {
            int level = st[i].level;
            setIf(cardSt[i], st[i].brief);
            if (level != shownLevel[i]) {
                shownLevel[i] = level;
                cardBox[i].setBackground(rounded(cardColor(level), 12));
                cardSt[i].setTextColor(level == Status.ON ? ST_ON : (level == Status.WAIT ? ST_WAIT : TXT_SEC));
                boolean on = level != Status.OFF;
                String pt = on ? "ON" : "OFF";
                if (!pt.contentEquals(cardPill[i].getText())) {
                    cardPill[i].setText(pt);
                    cardPill[i].setTextColor(on ? Color.WHITE : PILL_OFF_TXT);
                    cardPill[i].setBackground(rounded(on ? 0x33FFFFFF : BTN, 99));
                }
            }
        }

        SharedPreferences sp = Prefs.get(this);
        int inside = sp.getBoolean(Prefs.HOLD_INSIDE, true) ? 1 : 0;
        if (inside != shownInside) {
            shownInside = inside;
            insideChip.setText(inside == 1 ? "Keep holding inside the bunker: ON" : "Keep holding inside the bunker: OFF");
            insideChip.setBackground(rounded(inside == 1 ? BTN_GREEN : BTN, 10));
        }
        int mode = sp.getBoolean(Prefs.AT_ALL, false) ? 1 : 0;
        if (mode != shownMode) {
            shownMode = mode;
            modeChip.setText(mode == 1 ? "Tap points: all together" : "Tap points: one by one (T1, T2, ...)");
            modeChip.setBackground(rounded(BTN, 10));
        }
        // the numbers only matter while Settings is open (opening it updates them too, see applySettingsOpen)
        if (settingsBox.getVisibility() == View.VISIBLE) {
            for (Object[] a : adjusters) {
                setIf((TextView) a[0], sp.getInt((String) a[1], (Integer) a[2]) + " ms");
            }
        }
        // last log line, only when there is a new one
        int lv2 = State.logVersion;
        if (lv2 != shownLogVer) {
            shownLogVer = lv2;
            String l = State.logTail(1);
            setIf(lastLog, l.isEmpty() ? "-" : l);
        }
    }

    // ================================================================== the small bar

    private LinearLayout mini;
    private WindowManager.LayoutParams lpMini;
    private final TextView[] miniBtn = new TextView[4];
    private final int[] miniShown = { -1, -1, -1, -1 };
    private boolean minimized = false;

    /**
     * [⠿ drag] [Hold] [Walk] [Enter] [Tap] [⌄ open the panel]. Tapping a name turns it on or off.
     * Green = running, orange = waiting, grey = off.
     */
    private void minimizePanel() {
        if (panel == null || minimized) return;
        if (markersVisible) endEdit();
        try { wm.removeView(panel); } catch (Exception ignored) { }
        minimized = true;
        Prefs.get(this).edit().putBoolean(Prefs.PANEL_MIN, true).apply();

        mini = new PanelLayout();
        mini.setOrientation(LinearLayout.HORIZONTAL);
        mini.setGravity(Gravity.CENTER_VERTICAL);
        mini.setPadding(dp(5), dp(5), dp(5), dp(5));
        mini.setBackground(rounded(BG_PANEL, MINI_H / 2f + 5)); // fully round ends
        TextView grip = grip();
        mini.addView(grip);
        int[] order = { 0, 3, 1, 2 };
        for (int j = 0; j < 4; j++) {
            int i = order[j];
            TextView b = squareBtn(NAMES[i], 14, CARD_OFF);
            b.setMinWidth(dp(64));
            b.setMinimumWidth(dp(64));
            b.setPadding(dp(14), 0, dp(14), 0);
            b.setBackground(rounded(CARD_OFF, MINI_H / 2f)); // pill
            final Runnable act = toggleFor(i);
            b.setOnClickListener(v -> { haptic(v); act.run(); });
            miniBtn[i] = b;
            mini.addView(b, wrap(j == 0 ? 2 : 6));
        }
        RoundChevron open = new RoundChevron(this, BTN, Color.WHITE, MINI_H);
        open.setContentDescription("Open the panel");
        open.setOnClickListener(v -> { haptic(v); restorePanel(); });
        mini.addView(open, wrap(6));
        Arrays.fill(miniShown, -1);

        lpMini = overlayParams(panelLp.x, panelLp.y, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        watchTouches(lpMini);
        applyAsking();
        makeDraggable(grip, mini, lpMini, () -> { keepOnScreen(mini, lpMini); savePanelPos(); });
        try {
            wm.addView(mini, lpMini);
        } catch (Exception e) {
            mini = null;
            minimized = false;
            try { wm.addView(panel, panelLp); } catch (Exception ignored) { }
            return;
        }
        mini.post(() -> keepOnScreen(mini, lpMini));
        updateMini(statuses());
    }

    private void updateMini(Status[] st) {
        if (mini == null) return;
        for (int i = 0; i < 4; i++) {
            int level = st[i].level;
            if (level == miniShown[i]) continue;
            miniShown[i] = level;
            miniBtn[i].setBackground(rounded(level == Status.ON ? BTN_GREEN : (level == Status.WAIT ? CARD_WAIT : CARD_OFF), MINI_H / 2f));
            miniBtn[i].setTextColor(level == Status.OFF ? 0xFF9E9E9E : Color.WHITE);
        }
    }

    private void restorePanel() {
        if (!minimized) return;
        if (mini != null && lpMini != null) {
            panelLp.x = lpMini.x;
            panelLp.y = lpMini.y;
        }
        removeMini();
        minimized = false;
        Prefs.get(this).edit().putBoolean(Prefs.PANEL_MIN, false).apply();
        savePanelPos();
        try { wm.addView(panel, panelLp); } catch (Exception ignored) { }
        panel.post(() -> keepOnScreen(panel, panelLp));
        Arrays.fill(shownLevel, -1);
        shownInside = -1;
        shownMode = -1;
        updatePanel();
    }

    private void removeMini() {
        if (mini != null && wm != null) {
            try { wm.removeView(mini); } catch (Exception ignored) { }
        }
        mini = null;
    }

    // ================================================================== Set positions

    private static final class Marker {
        final TextView v;
        final WindowManager.LayoutParams lp;
        final String kind;
        final int idx;
        /** New (never saved) or dragged: only these are saved. */
        boolean dirty;

        Marker(TextView v, WindowManager.LayoutParams lp, String kind, int idx) {
            this.v = v;
            this.lp = lp;
            this.kind = kind;
            this.idx = idx;
        }
    }

    private final List<Marker> markers = new ArrayList<>();
    private FrameLayout box;
    private WindowManager.LayoutParams boxLp;
    private boolean markersVisible = false, panelHiddenForEdit = false;
    private LinearLayout toolbar;

    private void startEdit() {
        if (markersVisible) return;
        State.stopAll(); // no touches while you are placing things
        if (panel != null && !minimized && !panelHiddenForEdit) {
            try { wm.removeView(panel); } catch (Exception ignored) { }
            panelHiddenForEdit = true;
        }
        // the first time, start with the steps
        tbOpen = Prefs.hasRef(Prefs.get(this), Prefs.REF_ENTER) ? S_NONE : S_HELP;
        showMarkers();
        showToolbar();
    }

    private void endEdit() {
        hideMarkers();
        hideToolbar();
        if (panelHiddenForEdit && panel != null) {
            try { wm.addView(panel, panelLp); } catch (Exception ignored) { }
        }
        panelHiddenForEdit = false;
        Arrays.fill(shownLevel, -1);
        shownInside = -1;
        shownMode = -1;
        toast("Positions saved");
        updatePanel();
    }

    private void countRow(LinearLayout parent, String label, String hint, String kind, int color) {
        LinearLayout r = row();
        View dot = new View(this);
        GradientDrawable dd = new GradientDrawable();
        dd.setShape(GradientDrawable.OVAL);
        dd.setColor(color | 0xFF000000);
        dot.setBackground(dd);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(dp(12), dp(12));
        dl.rightMargin = dp(8);
        r.addView(dot, dl);
        LinearLayout l = nameAndHint(label, hint);
        TextView minus = stepBtn("\u2212");
        minus.setContentDescription("Fewer: " + label);
        minus.setOnClickListener(v -> { haptic(v); stepCount(kind, -1); });
        TextView val = text(15, Color.WHITE, true);
        val.setText(kind.equals(Prefs.WALK) ? (Prefs.count(Prefs.get(this), kind) > 0 ? "on" : "off")
                : String.valueOf(Prefs.count(Prefs.get(this), kind)));
        val.setGravity(Gravity.CENTER);
        val.setMinWidth(dp(40));
        TextView plus = stepBtn("+");
        plus.setContentDescription("More: " + label);
        plus.setOnClickListener(v -> { haptic(v); stepCount(kind, 1); });
        r.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(minus, wrap(6));
        r.addView(val, wrap(0));
        r.addView(plus, wrap(0));
        r.setPadding(dp(8), 0, dp(3), 0);
        parent.addView(r, fill(6));
    }

    /** Dark versions of the marker colours, so white text on them is easy to read. */
    private static final int HOLD_CHIP = 0xFF7B1FA2, TAP_CHIP = 0xFF1565C0, WALK_CHIP = 0xFF00695C;

    /** What is open below the bar. */
    private static final int S_NONE = 0, S_HOLD = 1, S_TAP = 2, S_WALK = 3, S_HELP = 4;
    private int tbOpen = S_NONE;
    /** Where the bar was dragged to (it is rebuilt when something changes). -1 = not dragged yet. */
    private int tbX = -1, tbY = -1;
    /** A sample is being taken: box, markers and bar are hidden for a moment. */
    private boolean sampling = false;

    /**
     * [⠿ drag] [H 1] [T 0] [J on] [Save Enter] [Save Revive] [?] [Done], as thin as possible: the buttons you want to save
     * appear in the middle of the screen. H, T, J and ? open one more line below it. On a narrow screen the two Save
     * buttons get a line of their own.
     */
    private void showToolbar() {
        if (toolbar != null) return;
        Point real = realSize();
        int most = real.x - dp(8);
        int w = buildToolbar(true);
        if (w > most) w = Math.min(most, Math.max(buildToolbar(false), dp(320)));
        final LinearLayout tb = toolbar;
        final WindowManager.LayoutParams lp = overlayParams(tbX >= 0 ? tbX : (real.x - w) / 2,
                tbY >= 0 ? tbY : dp(6), w, ViewGroup.LayoutParams.WRAP_CONTENT);
        makeDraggable(tbGrip, tb, lp, () -> { keepOnScreen(tb, lp); tbX = lp.x; tbY = lp.y; });
        tb.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (b - t != ob - ot) v.post(() -> keepOnScreen(tb, lp));
        });
        try {
            wm.addView(tb, lp);
        } catch (Exception e) {
            toolbar = null;
        }
    }

    private TextView tbGrip;

    /** Builds the bar and returns how wide it wants to be. */
    private int buildToolbar(boolean oneLine) {
        SharedPreferences sp = Prefs.get(this);
        toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.VERTICAL);
        toolbar.setPadding(dp(5), dp(5), dp(5), dp(5));
        toolbar.setBackground(rounded(BG_PANEL, 14));

        LinearLayout line = row();
        tbGrip = grip();
        line.addView(tbGrip);
        line.addView(sectionChip(S_HOLD, "H", Prefs.count(sp, Prefs.HOLD), HOLD_CHIP, "Hold points"), wrap(2));
        line.addView(sectionChip(S_TAP, "T", Prefs.count(sp, Prefs.TAP), TAP_CHIP, "Tap points"), wrap(6));
        line.addView(sectionChip(S_WALK, "J", Prefs.count(sp, Prefs.WALK), WALK_CHIP, "Joystick"), wrap(6));
        LinearLayout saves = oneLine ? line : row();
        saves.addView(saveChip(1, "Save Enter", Prefs.hasRef(sp, Prefs.REF_ENTER)), oneLine ? wrap(6) : weight(0));
        saves.addView(saveChip(2, "Save Revive", Prefs.hasRef(sp, Prefs.REF_REVIVE)), oneLine ? wrap(6) : weight(6));
        if (!oneLine) line.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f)); // ? and Done go to the right
        TextView help = squareBtn("?", 16, BTN);
        help.setContentDescription("How to set positions");
        mark(help, BTN, tbOpen == S_HELP);
        help.setOnClickListener(v -> { haptic(v); openSection(S_HELP); });
        line.addView(help, wrap(6));
        TextView done = squareBtn("Done", 14, BTN_GREEN);
        done.setPadding(dp(14), 0, dp(14), 0);
        done.setOnClickListener(v -> { haptic(v); endEdit(); });
        line.addView(done, wrap(6));
        toolbar.addView(line);
        if (!oneLine) toolbar.addView(saves, fill(6));

        switch (tbOpen) {
            case S_HOLD:
                countRow(toolbar, "Hold points (H)", "Stay pressed, like the bunker skill", Prefs.HOLD, HOLD_COLOR);
                break;
            case S_TAP:
                countRow(toolbar, "Tap points (T)", "Tapped again and again", Prefs.TAP, TAP_COLOR);
                break;
            case S_WALK:
                countRow(toolbar, "Joystick (J)", "Walks from J toward J\u2192. Farther apart is faster", Prefs.WALK, WALK_COLOR);
                break;
            case S_HELP:
                TextView steps = text(12, 0xFFD0D0D0, false);
                steps.setPadding(dp(8), 0, dp(8), dp(6));
                steps.setText("1. Drag H to your bunker skill, J to the joystick and J\u2192 to where the thumb should go. "
                        + "Tap H, T or J up here to add or remove points.\n"
                        + "2. Put the yellow box around the whole Enter Bunker button, only a little bigger. "
                        + "Drag its corner to resize it.\n"
                        + "3. While Enter Bunker is showing in the box, tap Save Enter. When you die and Revive is showing, "
                        + "tap Save Revive, so the app never confuses the two.\n"
                        + "Everything here hides for a moment while it saves. If something is in the way, drag this bar by \u283F.");
                CappedScroll scroll = new CappedScroll(line, toolbar);
                scroll.addView(steps, new ScrollView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                toolbar.addView(scroll, fill(6));
                break;
            default:
        }
        int any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        line.measure(any, any);
        return line.getMeasuredWidth() + toolbar.getPaddingLeft() + toolbar.getPaddingRight();
    }

    /** H, T or J with how many there are (grey = none). Opens the line where that is changed. */
    private TextView sectionChip(int section, String letter, int n, int color, String name) {
        String value = section == S_WALK ? (n > 0 ? "on" : "off") : String.valueOf(n);
        TextView b = squareBtn(letter + " " + value, 14, BTN);
        b.setSingleLine(true);
        b.setPadding(dp(12), 0, dp(12), 0);
        b.setContentDescription(name + ": " + value + ". Tap to change");
        mark(b, n > 0 ? color : BTN, tbOpen == section);
        b.setOnClickListener(v -> { haptic(v); openSection(section); });
        return b;
    }

    /** Save the button that is in the yellow box right now. Green with a check mark = there is a sample. */
    private TextView saveChip(int which, String label, boolean saved) {
        TextView b = squareBtn(saved ? "\u2713 " + label : label, 13, saved ? CARD_ON : BTN);
        b.setSingleLine(true);
        b.setPadding(dp(12), 0, dp(12), 0);
        b.setContentDescription(label + (saved ? ". There is a saved sample, this replaces it" : ". Not saved yet"));
        b.setOnClickListener(v -> { haptic(v); saveSampleFromEdit(which); });
        return b;
    }

    /** White edge = this one is open below the bar. */
    private void mark(TextView b, int color, boolean open) {
        GradientDrawable d = rounded(color, 10);
        if (open) d.setStroke(dp(2), Color.WHITE);
        b.setBackground(d);
    }

    private void openSection(int section) {
        tbOpen = tbOpen == section ? S_NONE : section;
        hideToolbar();
        showToolbar();
    }

    /**
     * Save a sample from Set positions. The yellow box (it has a see-through colour), the markers and the bar are
     * hidden first so they aren't in the picture, and come back when the sample has been taken.
     */
    private void saveSampleFromEdit(int which) {
        if (sampling || !markersVisible) return;
        sampling = true;
        tbOpen = S_NONE;
        hideMarkers(); // also saves the box, so the sample is taken where it is now
        hideToolbar();
        main.postDelayed(() -> {
            boolean wasCapturing = State.capturing;
            saveSample(which);
            // no screen capture yet: wait for the answer to Android's question
            final long until = State.now() + (wasCapturing ? 5000 : 30000);
            main.postDelayed(new Runnable() {
                @Override public void run() {
                    boolean pending = CaptureService.sampleReq == which || CaptureService.sampleBusy;
                    if (pending && State.now() < until) {
                        main.postDelayed(this, 100);
                        return;
                    }
                    if (CaptureService.sampleReq == which) CaptureService.sampleReq = 0; // took too long: don't take it later
                    sampling = false;
                    if (panelHiddenForEdit && panel != null && !markersVisible) {
                        showMarkers();
                        showToolbar();
                    }
                }
            }, 150);
        }, 250); // time for the screen to be drawn without the box and markers
    }

    private void hideToolbar() {
        if (toolbar != null && wm != null) {
            try { wm.removeView(toolbar); } catch (Exception ignored) { }
        }
        toolbar = null;
    }

    private void stepCount(String kind, int dir) {
        SharedPreferences sp = Prefs.get(this);
        int before = Prefs.count(sp, kind);
        int after = Math.max(0, Math.min(Prefs.max(kind), before + dir));
        if (after == before) {
            toast(dir > 0 ? "The most you can have is " + Prefs.max(kind) + "." : "Already 0, so this isn't used.");
            return;
        }
        hideMarkers();
        sp.edit().putInt(Prefs.countKey(kind), after).apply();
        showMarkers();
        // keep the toolbar above the markers
        hideToolbar();
        showToolbar();
    }

    private TextView makeMarker(String label, int color, float sp) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(Color.WHITE);
        t.setTextSize(sp);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        d.setStroke(dp(3), Color.WHITE);
        t.setBackground(d);
        return t;
    }

    private void addMarker(SharedPreferences sp, String kind, int idx, String label, int color, int defX, int defY, int size) {
        TextView m = makeMarker(label, color, label.length() > 2 ? 13 : 15);
        Point real = realSize();
        // a saved place outside the screen (rotated) is shown at the edge, so it can always be seen
        int x = Math.max(0, Math.min(real.x - size, sp.getInt(Prefs.pk(kind, "mx", idx), defX)));
        int y = Math.max(0, Math.min(real.y - size, sp.getInt(Prefs.pk(kind, "my", idx), defY)));
        WindowManager.LayoutParams lp = overlayParams(x, y, size, size);
        Marker mk = new Marker(m, lp, kind, idx);
        mk.dirty = !sp.contains(Prefs.pk(kind, "mx", idx));
        makeDraggable(m, m, lp, () -> { mk.dirty = true; saveMarker(mk); });
        try {
            wm.addView(m, lp);
            markers.add(mk);
        } catch (Exception ignored) { }
    }

    private void showMarkers() {
        if (markersVisible || wm == null) return;
        SharedPreferences sp = Prefs.get(this);
        Point real = realSize();
        showBox(sp, real.x, real.y);
        int size = dp(50);
        for (int i = 0; i < Prefs.count(sp, Prefs.HOLD); i++) {
            addMarker(sp, Prefs.HOLD, i, "H" + (i + 1), HOLD_COLOR,
                    real.x / 4 + i * (size + dp(10)), real.y / 2, size);
        }
        for (int i = 0; i < Prefs.count(sp, Prefs.TAP); i++) {
            addMarker(sp, Prefs.TAP, i, "T" + (i + 1), TAP_COLOR,
                    real.x / 4 + i * (size + dp(10)), real.y / 2 + size + dp(16), size);
        }
        if (Prefs.count(sp, Prefs.WALK) > 0) {
            int jx = real.x / 6, jy = real.y * 2 / 3;
            addMarker(sp, Prefs.WALK, 0, "J", WALK_COLOR, jx, jy, size);
            addMarker(sp, Prefs.WALK, 1, "J\u2192", 0xCC26A69A, jx, jy - dp(80), size);
        }
        markersVisible = true;
        // new markers are saved where they first appear
        for (Marker mk : markers) mk.v.post(() -> saveMarker(mk));
    }

    private void hideMarkers() {
        for (Marker mk : markers) {
            saveMarker(mk);
            try { wm.removeView(mk.v); } catch (Exception ignored) { }
        }
        markers.clear();
        if (box != null) {
            saveBox();
            try { wm.removeView(box); } catch (Exception ignored) { }
            box = null;
        }
        markersVisible = false;
    }

    private void saveMarker(Marker mk) {
        View m = mk.v;
        if (!mk.dirty || m == null || m.getWidth() == 0) return;
        int[] loc = new int[2];
        m.getLocationOnScreen(loc);
        Prefs.get(this).edit()
                .putInt(Prefs.pk(mk.kind, "x", mk.idx), loc[0] + m.getWidth() / 2)
                .putInt(Prefs.pk(mk.kind, "y", mk.idx), loc[1] + m.getHeight() / 2)
                .putInt(Prefs.pk(mk.kind, "mx", mk.idx), mk.lp.x)
                .putInt(Prefs.pk(mk.kind, "my", mk.idx), mk.lp.y)
                .apply();
    }

    private void showBox(SharedPreferences sp, int screenW, int screenH) {
        box = new FrameLayout(this);
        GradientDrawable d = new GradientDrawable();
        d.setColor(0x22FFEB3B);
        d.setStroke(dp(3), BOX_COLOR);
        box.setBackground(d);
        TextView lbl = text(11, Color.BLACK, true);
        lbl.setText(" Enter Bunker button ");
        lbl.setBackgroundColor(BOX_COLOR);
        box.addView(lbl, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START));
        TextView handle = text(14, Color.BLACK, true);
        handle.setText("\u2198");
        handle.setGravity(Gravity.CENTER);
        handle.setBackgroundColor(BOX_COLOR);
        int hs = dp(34);
        box.addView(handle, new FrameLayout.LayoutParams(hs, hs, Gravity.BOTTOM | Gravity.END));

        boolean same = sp.getInt(Prefs.BOX_SW, -1) == screenW && sp.getInt(Prefs.BOX_SH, -1) == screenH;
        int w = same ? sp.getInt(Prefs.BOX_W, 0) : 0, h = same ? sp.getInt(Prefs.BOX_H, 0) : 0;
        if (w < dp(60) || h < dp(30)) {
            // default: bottom centre, where the Enter Bunker button usually appears
            w = screenW / 4;
            h = screenH / 8;
            boxLp = overlayParams((screenW - w) / 2, screenH * 3 / 4 - h / 2, w, h);
        } else {
            boxLp = overlayParams(sp.getInt(Prefs.BOX_MX, 0), sp.getInt(Prefs.BOX_MY, 0), w, h);
        }
        final WindowManager.LayoutParams lp = boxLp;
        final FrameLayout bx = box;
        makeDraggable(bx, bx, lp, this::saveBox);
        final int minW = dp(60), minH = dp(30);
        handle.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startW, startH;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startW = lp.width;
                        startH = lp.height;
                        downX = e.getRawX();
                        downY = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        lp.width = Math.max(minW, startW + Math.round(e.getRawX() - downX));
                        lp.height = Math.max(minH, startH + Math.round(e.getRawY() - downY));
                        try { wm.updateViewLayout(bx, lp); } catch (Exception ignored) { }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        bx.post(TapService.this::saveBox);
                        return true;
                    default:
                        return false;
                }
            }
        });
        try {
            wm.addView(bx, lp);
            bx.post(this::saveBox); // the default box is saved too
        } catch (Exception e) {
            box = null;
        }
    }

    private void saveBox() {
        if (box == null || box.getWidth() == 0) return;
        int[] loc = new int[2];
        box.getLocationOnScreen(loc);
        Point real = realSize();
        Prefs.get(this).edit()
                .putInt(Prefs.BOX_X, loc[0])
                .putInt(Prefs.BOX_Y, loc[1])
                .putInt(Prefs.BOX_W, box.getWidth())
                .putInt(Prefs.BOX_H, box.getHeight())
                .putInt(Prefs.BOX_MX, boxLp.x)
                .putInt(Prefs.BOX_MY, boxLp.y)
                .putInt(Prefs.BOX_SW, real.x)
                .putInt(Prefs.BOX_SH, real.y)
                .apply();
    }

    private void makeDraggable(View handle, final View window, final WindowManager.LayoutParams lp, final Runnable onDrop) {
        handle.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startX, startY;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = lp.x;
                        startY = lp.y;
                        downX = e.getRawX();
                        downY = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        lp.x = startX + Math.round(e.getRawX() - downX);
                        lp.y = startY + Math.round(e.getRawY() - downY);
                        try { wm.updateViewLayout(window, lp); } catch (Exception ignored) { }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (onDrop != null) window.post(onDrop);
                        return true;
                    default:
                        return false;
                }
            }
        });
    }
}
