package com.pzaautomation;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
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
 * - Set positions: hold points H, tap points T, joystick J / J→ and E, the spot on the Enter button.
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
    private static final int HOLD_COLOR = 0xCC8E24AA, TAP_COLOR = 0xCC1E88E5, WALK_COLOR = 0xCC00897B,
            ENTER_UI = 0xE0A65F00, REVIVE_UI = 0xE0B71C1C;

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
        State.log("Touch service on" + (Prefs.get(this).getBoolean(Prefs.LONG_MODE, false) ? " (Long press mode)" : ""));
        IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_USER_PRESENT);
        registerReceiver(screenOff, f);
        if (Prefs.get(this).getBoolean(Prefs.PANEL_SHOWN, false)) showPanel();
    }

    /** Only "another window opened" arrives here (see accessibility_config), and only the name of its app is used. */
    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || event.getPackageName() == null) return;
        if (event.isFullScreen()) appOpened(event.getPackageName().toString());
    }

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
        try { unregisterReceiver(screenOff); } catch (Exception ignored) { }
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
        if (Prefs.enterSpot(Prefs.get(this)) == null) {
            toast("Enter needs its spot. Tap \"Set positions\" and drag E onto the Enter Bunker button.");
            return;
        }
        if (Prefs.enterColor(Prefs.get(this)) < 0) {
            toast("Enter needs its color. Tap \"Set positions\", then \"Pick color\" while Enter Bunker is showing under E.");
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

    /** Pick the colour that is under E (or R) right now. */
    private void pickColor(boolean forR) {
        CaptureService.pickForR = forR;
        CaptureService.pickReq = true;
        State.wake();
        if (!State.capturing) {
            // no screen capture yet: ask first, the color is picked right after it starts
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
     * The panel or the small bar. Tells the touch engine when your finger is on it (TouchEngine.panelTouch) and when a
     * finger touches the screen anywhere else (TouchEngine.screenTouch; needs watchTouches).
     */
    private final class PanelLayout extends LinearLayout {
        PanelLayout() { super(TapService.this); }

        @Override
        public boolean dispatchTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_OUTSIDE) {
                int device = e.getDeviceId();
                long time = e.getEventTime();
                if (!layerOn) {
                    touch.screenTouch(device, time);
                } else { // the layer hears about the same touch at about the same moment
                    main.postDelayed(() -> {
                        if (layer == null || !layer.caught(time)) touch.screenTouch(device, time);
                    }, 30);
                }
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

    // ================================================================== the invisible layer that catches your touches

    private TouchLayer layer;
    private boolean layerOn = false;
    /** The holes don't work on this phone, so the app's own presses would never reach the game. */
    private boolean layerBroken = false;
    /** Something else is in front of the game (or the screen is off): there the layer must never be in the way. */
    private boolean away = false;
    private boolean wasBusy = false;
    /** The app that was opened last, and the one that was in front when Hold, Walk or Tap was turned on. */
    private String front, game;
    private int holesVersion = -1;
    private long layerLogAt = -1_000_000, layerHintAt = -1_000_000;

    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            away = Intent.ACTION_SCREEN_OFF.equals(i.getAction()) || game == null || !game.equals(front);
            updateLayer();
        }
    };

    private void appOpened(String app) {
        if (app.equals(getPackageName()) || app.equals("com.android.systemui")) return;
        front = app;
        if (app.startsWith("com.roblox.")) game = app;
        away = !app.equals(game);
        updateLayer();
    }

    /** Added before the panel, so the panel is always above it. */
    private void addLayer() {
        if (layer != null || !TouchLayer.supported()) return;
        TouchLayer l = new TouchLayer(this, new TouchLayer.Listener() {
            @Override public void onTouched() { layerTouched(); }

            @Override
            public void onOwnPress() {
                if (layerBroken) return;
                layerBroken = true;
                State.log("The layer caught the app's own press, so it is off now. Touching the game can get buttons stuck");
                updateLayer();
                touch.screenTouch(1, State.now()); // that press didn't reach the game: press again
            }
        });
        l.setVisibility(View.GONE);
        WindowManager.LayoutParams lp = overlayParams(0, 0, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        if (Build.VERSION.SDK_INT >= 30) {
            lp.setFitInsetsTypes(0);
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        }
        lp.setTitle("PZAautomation layer");
        try {
            wm.addView(l, lp);
            layer = l;
            holesVersion = -1;
        } catch (Exception e) {
            CrashLog.note(this, "layer", e);
        }
    }

    private void removeLayer() {
        if (layer == null) return;
        try { wm.removeView(layer); } catch (Exception ignored) { }
        layer = null;
        layerOn = false;
    }

    /** Show the layer only while it is needed: something is pressed, in the game, and the panel is there to turn it off. */
    private void updateLayer() {
        boolean busy = State.holdOn || State.walkOn || State.tapOn;
        if (busy && !wasBusy) { // you turned it on here, so this is the game
            game = front;
            away = false;
        }
        wasBusy = busy;
        if (layer == null) return;
        SharedPreferences sp = Prefs.get(this);
        boolean on = busy && !away && !layerBroken && !asking && !markersVisible && !panelHiddenForEdit
                && !MainActivity.inFront && sp.getBoolean(Prefs.BLOCK, true);
        if (on && (!layerOn || holesVersion != Prefs.version())) {
            holesVersion = Prefs.version();
            layer.setHoles(Prefs.presses(sp), realSize());
        }
        if (on == layerOn) return;
        layerOn = on;
        layer.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    /** Switched on or off in the app. */
    void layerSwitched() {
        layerBroken = false;
        updateLayer();
    }

    private void layerTouched() {
        long now = State.now();
        if (now - layerLogAt > 5000) {
            layerLogAt = now;
            State.log("You touched the screen: the layer caught it, nothing was interrupted");
        }
        boolean revive = State.enterOn && State.enterPhase == State.E_REVIVE;
        if (now - layerHintAt > (revive ? 4000 : 600_000)) {
            layerHintAt = now;
            toast(revive ? "To tap Revive yourself, first turn off Hold, Walk and Tap on the panel."
                    : "Your touches don't reach the game while Hold, Walk or Tap is on. Turn them off on the panel to play by hand.");
        }
    }

    // ================================================================== Android's screen capture question

    private boolean asking = false;
    private final Runnable askingOver = () -> setAsking(false);

    /** Android's question is shown or answered. The panel would cover it, so it is hidden meanwhile. */
    void setAsking(boolean on) {
        main.removeCallbacks(askingOver);
        if (on) main.postDelayed(askingOver, 60_000); // you left without answering: don't stay hidden forever
        asking = on;
        touch.setAsking(on);
        applyAsking();
    }

    private void applyAsking() {
        int v = asking ? View.GONE : View.VISIBLE;
        if (panel != null) panel.setVisibility(v);
        if (mini != null) mini.setVisibility(v);
        updateLayer();
    }

    // ================================================================== panel

    private LinearLayout panel, settingsBox;
    private WindowManager.LayoutParams panelLp;
    private TextView title, settingsHead, modeChip, lastLog;
    /** Cards, in the order of NAMES. */
    private final LinearLayout[] cardBox = new LinearLayout[4];
    private final TextView[] cardPill = new TextView[4], cardSt = new TextView[4];
    private final int[] shownLevel = { -1, -1, -1, -1 };
    private int shownMode = -1, shownLogVer = -1;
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
            holesVersion = -1; // the screen has another size now
            updateLayer();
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
            addLayer();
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

    private void buildPanel() {
        Arrays.fill(shownLevel, -1);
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
        adjustRow(settingsBox, "Enter: retry after", "Only if the color is still there, so the tap missed",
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
        removeLayer();
    }

    private void updatePanel() {
        updateLayer();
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
        TextView grip = chip("\u283F", 16, 0x00000000, 0xFF8E8E8E);
        grip.setPadding(dp(4), 0, dp(4), 0);
        grip.setMinHeight(dp(44));
        grip.setMinimumHeight(dp(44));
        grip.setMinWidth(dp(28));
        grip.setContentDescription("Drag the bar");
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
        final View v;
        final WindowManager.LayoutParams lp;
        final String kind;
        final int idx;
        /** New (never saved) or dragged: only these are saved. */
        boolean dirty;

        Marker(View v, WindowManager.LayoutParams lp, String kind, int idx) {
            this.v = v;
            this.lp = lp;
            this.kind = kind;
            this.idx = idx;
        }
    }

    private final List<Marker> markers = new ArrayList<>();
    private boolean markersVisible = false, panelHiddenForEdit = false;
    private LinearLayout toolbar;
    private TextView tbHold, tbTap, tbWalk;

    private void startEdit() {
        if (markersVisible) return;
        State.stopAll(); // no touches while you are placing things
        if (panel != null && !minimized && !panelHiddenForEdit) {
            try { wm.removeView(panel); } catch (Exception ignored) { }
            panelHiddenForEdit = true;
        }
        tbFolded = false;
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
        shownMode = -1;
        toast("Positions saved");
        updatePanel();
    }

    private TextView countRow(LinearLayout parent, String label, String hint, String kind, int color) {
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
        val.setGravity(Gravity.CENTER);
        val.setMinWidth(dp(40));
        TextView plus = stepBtn("+");
        plus.setContentDescription("More: " + label);
        plus.setOnClickListener(v -> { haptic(v); stepCount(kind, 1); });
        r.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(minus, wrap(6));
        r.addView(val, wrap(0));
        r.addView(plus, wrap(0));
        parent.addView(r, fill(6));
        return val;
    }

    private TextView tbPick, tbHint, tbRevive, tbPickR;
    /** Set positions is folded to its title line. */
    private boolean tbFolded = false;
    private WindowManager.LayoutParams toolbarLp;
    /** Where the toolbar was dragged to (it is rebuilt when a count changes). -1 = not dragged yet. */
    private int tbX = -1, tbY = -1;
    /** The color is being picked: markers and toolbar are hidden for a moment. */
    private boolean picking = false;

    private void showToolbar() {
        if (toolbar != null) return;
        toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.VERTICAL);
        toolbar.setPadding(dp(12), dp(8), dp(12), dp(12));
        toolbar.setBackground(rounded(BG_PANEL, 14));

        LinearLayout r1 = row();
        TextView tt = text(14, Color.WHITE, true);
        tt.setText("\u283F  Set positions");
        tt.setSingleLine(true);
        tt.setMinHeight(dp(44));
        tt.setGravity(Gravity.CENTER_VERTICAL);
        tt.setPadding(0, 0, dp(10), 0);
        TextView fold = chip("", 16, BTN, Color.WHITE);
        fold.setMinHeight(dp(44));
        fold.setMinWidth(dp(44));
        TextView done = chip("Done", 14, BTN_GREEN, Color.WHITE);
        done.setMinHeight(dp(44));
        done.setPadding(dp(18), 0, dp(18), 0);
        done.setBackground(rounded(BTN_GREEN, 10));
        done.setOnClickListener(v -> { haptic(v); endEdit(); });
        r1.addView(tt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r1.addView(fold, wrap(10));
        r1.addView(done, wrap(6));
        toolbar.addView(r1);

        // the rest scrolls, so nothing is cut off on a short landscape screen
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        CappedScroll scroll = new CappedScroll(r1, toolbar);
        scroll.addView(body, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        toolbar.addView(scroll, fill(2));
        // folded = only this title line, so you can see the game while you drag the markers
        final LinearLayout box = toolbar;
        Runnable showFold = () -> {
            scroll.setVisibility(tbFolded ? View.GONE : View.VISIBLE);
            box.setPadding(dp(12), dp(8), dp(12), dp(tbFolded ? 8 : 12));
            fold.setText(tbFolded ? "\u25BE" : "\u2014");
            fold.setContentDescription(tbFolded ? "Unfold this window" : "Fold this window");
        };
        fold.setOnClickListener(v -> { haptic(v); tbFolded = !tbFolded; showFold.run(); });
        showFold.run();

        tbHold = countRow(body, "Hold points (H)", "Stay pressed, like the bunker skill", Prefs.HOLD, HOLD_COLOR);
        tbTap = countRow(body, "Tap points (T)", "Tapped again and again", Prefs.TAP, TAP_COLOR);
        tbWalk = countRow(body, "Joystick (J)", "Walks from J toward J\u2192", Prefs.WALK, WALK_COLOR);

        View div = new View(this);
        div.setBackgroundColor(0xFF333333);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        divLp.topMargin = dp(10);
        body.addView(div, divLp);

        // Enter: one marker, and the color that means "tap now"
        tbPick = pickChip(false);
        colorRow(body, "Enter (E)", "Taps when your color shows", ENTER_UI).addView(tbPick, wrap(6));
        // Revive: optional, a marker on Give up
        boolean rOn = Prefs.count(Prefs.get(this), Prefs.REVIVE) > 0;
        LinearLayout rr = colorRow(body, "Revive (R)", "Goes on Give up", REVIVE_UI);
        tbRevive = chip(rOn ? "On" : "Off", 13, rOn ? BTN_GREEN : BTN, Color.WHITE);
        tbRevive.setMinHeight(dp(44));
        tbRevive.setMinWidth(dp(50));
        tbRevive.setBackground(rounded(rOn ? BTN_GREEN : BTN, 10));
        tbRevive.setContentDescription(rOn ? "Turn R off" : "Turn R on");
        tbRevive.setOnClickListener(v -> { haptic(v); switchRevive(); });
        rr.addView(tbRevive, wrap(6));
        tbPickR = pickChip(true);
        if (rOn) rr.addView(tbPickR, wrap(6));

        tbHint = text(11, 0xFFA8A8A8, false);
        body.addView(tbHint, fill(8));

        Point real = realSize();
        int w = Math.min(dp(320), real.x - dp(16));
        final WindowManager.LayoutParams lp = overlayParams(tbX >= 0 ? tbX : (real.x - w) / 2,
                tbY >= 0 ? tbY : dp(8), w, ViewGroup.LayoutParams.WRAP_CONTENT);
        toolbarLp = lp;
        final LinearLayout tb = toolbar;
        makeDraggable(tt, tb, lp, () -> { keepOnScreen(tb, lp); tbX = lp.x; tbY = lp.y; });
        tb.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (b - t != ob - ot) v.post(() -> keepOnScreen(tb, lp));
        });
        try {
            wm.addView(tb, lp);
        } catch (Exception e) {
            toolbar = null;
            return;
        }
        updateToolbar();
    }

    private void updateToolbar() {
        if (toolbar == null) return;
        SharedPreferences sp = Prefs.get(this);
        tbHold.setText(String.valueOf(Prefs.count(sp, Prefs.HOLD)));
        tbTap.setText(String.valueOf(Prefs.count(sp, Prefs.TAP)));
        tbWalk.setText(Prefs.count(sp, Prefs.WALK) > 0 ? "on" : "off");
        int color = Prefs.enterColor(sp);
        showColor(tbPick, color);
        showColor(tbPickR, Prefs.reviveColor(sp));
        // short, so the window covers as little of the game as possible: the steps are only shown until they are done
        tbHint.setText(color < 0
                ? "1. Drag E so its little window is on plain green of the Enter Bunker button, not on a letter.\n"
                + "2. While Enter Bunker is showing, tap Pick color.\nIn the way? Fold this window with \u2014."
                : Prefs.count(sp, Prefs.REVIVE) > 0
                ? "R goes on the plain grey of the Give up button that shows with Revive, not on a letter. Its color is set "
                + "already. In the way? Fold this window with \u2014."
                : "Revive gets tapped too? Turn on R. In the way? Fold this window with \u2014.");
    }

    /**
     * Pick color in Set positions. The markers and the toolbar are hidden first, so the app doesn't pick its own colors,
     * and come back when the color has been picked.
     */
    private void pickColorFromEdit(boolean forR) {
        if (picking || !markersVisible) return;
        picking = true;
        hideMarkers(); // also saves the markers, so the color is picked where it is now
        hideToolbar();
        main.postDelayed(() -> {
            boolean wasCapturing = State.capturing;
            pickColor(forR);
            // no screen capture yet: wait for the answer to Android's question
            final long until = State.now() + (wasCapturing ? 6000 : 60000);
            main.postDelayed(new Runnable() {
                @Override public void run() {
                    boolean pending = CaptureService.pickReq || CaptureService.pickBusy;
                    if (pending && State.now() < until) {
                        main.postDelayed(this, 100);
                        return;
                    }
                    CaptureService.pickReq = false; // took too long: don't pick later
                    picking = false;
                    if (panelHiddenForEdit && panel != null && !markersVisible) {
                        showMarkers();
                        showToolbar();
                    }
                }
            }, 150);
        }, 250); // time for the screen to be drawn without the markers
    }

    private void hideToolbar() {
        if (toolbar != null && wm != null) {
            try { wm.removeView(toolbar); } catch (Exception ignored) { }
        }
        toolbar = null;
    }

    /** A row with a dot, a name and a hint. The buttons are added by the caller. */
    private LinearLayout colorRow(LinearLayout parent, String name, String hint, int color) {
        LinearLayout r = row();
        View dot = new View(this);
        GradientDrawable dd = new GradientDrawable();
        dd.setShape(GradientDrawable.OVAL);
        dd.setColor(color | 0xFF000000);
        dot.setBackground(dd);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(dp(12), dp(12));
        dl.rightMargin = dp(8);
        r.addView(dot, dl);
        r.addView(nameAndHint(name, hint), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        parent.addView(r, fill(10));
        return r;
    }

    private TextView pickChip(boolean forR) {
        TextView b = chip("Pick color", 13, BTN, Color.WHITE);
        b.setMinHeight(dp(44));
        b.setPadding(dp(12), 0, dp(12), 0);
        b.setCompoundDrawablePadding(dp(8));
        b.setOnClickListener(v -> { haptic(v); pickColorFromEdit(forR); });
        return b;
    }

    private void showColor(TextView b, int color) {
        b.setText(color < 0 ? "Pick color" : "Pick again");
        b.setContentDescription(color < 0 ? "Pick color. No color saved yet"
                : "Pick again. Saved color: " + CaptureService.hex(color));
        GradientDrawable swatch = null;
        if (color >= 0) {
            swatch = new GradientDrawable();
            swatch.setColor(0xFF000000 | color);
            swatch.setCornerRadius(dp(4));
            swatch.setStroke(dp(1), Color.WHITE);
            swatch.setSize(dp(20), dp(20));
        }
        b.setCompoundDrawablesWithIntrinsicBounds(swatch, null, null, null);
    }

    /** R on or off. Turning it off also forgets its place and color, so it starts on Give up again. */
    private void switchRevive() {
        SharedPreferences sp = Prefs.get(this);
        boolean on = Prefs.count(sp, Prefs.REVIVE) > 0;
        hideMarkers(); // saves them, so this comes first
        SharedPreferences.Editor e = sp.edit().putInt(Prefs.countKey(Prefs.REVIVE), on ? 0 : 1);
        if (on) {
            for (String f : new String[] { "x", "y", "mx", "my" }) e.remove(Prefs.pk(Prefs.REVIVE, f, 0));
            e.remove(Prefs.REVIVE_COLOR);
        }
        e.apply();
        rebuildEdit();
    }

    private void rebuildEdit() {
        showMarkers();
        // keep the toolbar above the markers
        hideToolbar();
        showToolbar();
    }

    private void stepCount(String kind, int dir) {
        SharedPreferences sp = Prefs.get(this);
        int before = Prefs.count(sp, kind);
        int after = Math.max(0, Math.min(Prefs.max(kind), before + dir));
        if (after == before) {
            toast(Prefs.max(kind) == 1 ? (dir > 0 ? "It is on already." : "It is off already.")
                    : dir > 0 ? "The most you can have is " + Prefs.max(kind) + "." : "Already 0, so this isn't used.");
            return;
        }
        hideMarkers();
        sp.edit().putInt(Prefs.countKey(kind), after).apply();
        rebuildEdit();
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

    /**
     * E and R: a ring like the other markers, but with a little window in the middle, because it matters exactly what is
     * under it. The window is about as big as the spot that is watched.
     */
    private final class SpotMarker extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path ring = new Path();

        private final String letter;
        private final int color;

        SpotMarker(String letter, int color, String what) {
            super(TapService.this);
            this.letter = letter;
            this.color = color;
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12, getResources().getDisplayMetrics()));
            setContentDescription(letter + ": " + what);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float m = getWidth() / 2f, line = dp(3), out = m - line / 2, in = dp(CaptureService.SPOT_DP) * 0.75f;
            ring.reset();
            ring.setFillType(Path.FillType.EVEN_ODD);
            ring.addCircle(m, m, out, Path.Direction.CW);
            ring.addCircle(m, m, in, Path.Direction.CW);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color);
            canvas.drawPath(ring, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(Color.WHITE);
            paint.setStrokeWidth(line);
            canvas.drawCircle(m, m, out, paint);
            paint.setStrokeWidth(dp(1.5f));
            canvas.drawCircle(m, m, in, paint);
            paint.setStyle(Paint.Style.FILL);
            // the letter in the middle of the ring, above the window
            canvas.drawText(letter, m, (line + m - in) / 2 - (paint.ascent() + paint.descent()) / 2, paint);
        }
    }

    private void addMarker(SharedPreferences sp, String kind, int idx, String label, int color, int defX, int defY, int size) {
        addMarker(sp, makeMarker(label, color, label.length() > 2 ? 13 : 15), kind, idx, defX, defY, size);
    }

    private void addMarker(SharedPreferences sp, View m, String kind, int idx, int defX, int defY, int size) {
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
        int size = dp(50);
        // R and E first, so they lie under the others. Default for E: the old place of the yellow box (after the update to
        // 1.16), or the bottom centre, where the Enter Bunker button usually appears
        int[] spot = Prefs.enterSpot(sp);
        boolean known = spot != null && sp.getInt(Prefs.ENTER_SW, -1) == real.x && sp.getInt(Prefs.ENTER_SH, -1) == real.y;
        int ex = known ? spot[0] : real.x * 2 / 5, ey = known ? spot[1] : real.y * 3 / 4;
        if (Prefs.count(sp, Prefs.REVIVE) > 0) {
            addMarker(sp, new SpotMarker("R", REVIVE_UI, "the spot on the Give up button"), Prefs.REVIVE, 0,
                    Math.round(real.x * Prefs.R_X) - size / 2, Math.round(real.y * Prefs.R_Y) - size / 2, size);
        }
        addMarker(sp, new SpotMarker("E", ENTER_UI, "the spot on the Enter Bunker button"), Prefs.ENTER, 0,
                ex - size / 2, ey - size / 2, size);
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
        markersVisible = false;
    }

    private void saveMarker(Marker mk) {
        View m = mk.v;
        if (!mk.dirty || m == null || m.getWidth() == 0) return;
        int[] loc = new int[2];
        m.getLocationOnScreen(loc);
        SharedPreferences.Editor e = Prefs.get(this).edit();
        if (Prefs.ENTER.equals(mk.kind)) {
            Point real = realSize();
            e.putInt(Prefs.ENTER_SW, real.x).putInt(Prefs.ENTER_SH, real.y);
        } else if (Prefs.REVIVE.equals(mk.kind)) {
            Point real = realSize();
            e.putInt(Prefs.REVIVE_SW, real.x).putInt(Prefs.REVIVE_SH, real.y);
        }
        e.putInt(Prefs.pk(mk.kind, "x", mk.idx), loc[0] + m.getWidth() / 2)
                .putInt(Prefs.pk(mk.kind, "y", mk.idx), loc[1] + m.getHeight() / 2)
                .putInt(Prefs.pk(mk.kind, "mx", mk.idx), mk.lp.x)
                .putInt(Prefs.pk(mk.kind, "my", mk.idx), mk.lp.y)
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
