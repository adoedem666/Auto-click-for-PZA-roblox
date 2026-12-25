package com.pzaautomation;

import android.content.Context;
import android.graphics.Insets;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.Region;
import android.os.Build;
import android.view.AttachedSurfaceControl;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;

import java.util.ArrayList;
import java.util.List;

/**
 * An invisible window over the game that catches your touches while Hold, Walk or Tap is on.
 *
 * Why: in one window Android allows either your finger or the app's fingers. When you touch the game it takes all the app's
 * fingers away at once, and the game only notices the first one: the others stay pressed for it, for good. A touch on this
 * window is a touch on another window, so the app's fingers stay where they are.
 *
 * The app's own presses have to reach the game, so there is a small hole at every place where it puts a finger down. (A
 * finger that is down already belongs to the game and doesn't need a hole.)
 */
final class TouchLayer extends View {

    interface Listener {
        /** You touched the layer. */
        void onTouched();
        /** One of the app's own presses landed here instead of in the game: the holes don't work. */
        void onOwnPress();
    }

    /** A hole reaches this far from its middle (dp). Small, because touching the game exactly there still interrupts. */
    private static final int HOLE_DP = 3;

    /** The holes need Android 13. */
    static boolean supported() { return Build.VERSION.SDK_INT >= 33; }

    private final Listener listener;
    private final int half;
    private final List<Rect> holes = new ArrayList<>();
    private final Rect bars = new Rect();
    private final Point screen = new Point();
    private Region shown;
    /** When you last touched the layer (event time), to tell these touches from the ones that reach the game. */
    private long touchedAt = -1;

    TouchLayer(Context c, Listener listener) {
        super(c);
        this.listener = listener;
        half = Math.max(2, Math.round(HOLE_DP * c.getResources().getDisplayMetrics().density));
        setWillNotDraw(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    /** That finger went down on the layer, not in the game. */
    boolean caught(long eventTime) { return eventTime == touchedAt; }

    /** points: where the app puts its fingers down (screen coordinates). */
    void setHoles(List<int[]> points, Point screenSize) {
        screen.set(screenSize.x, screenSize.y);
        holes.clear();
        for (int[] p : points) holes.add(new Rect(p[0] - half, p[1] - half, p[0] + half + 1, p[1] + half + 1));
        update();
    }

    private void update() {
        if (!supported() || screen.x == 0) return;
        AttachedSurfaceControl window = getRootSurfaceControl();
        if (window == null) return; // not attached yet, comes again then
        int[] at = new int[2];
        if (getWidth() > 0) getLocationOnScreen(at);
        // system bars that are showing stay usable
        Region r = new Region(bars.left, bars.top, screen.x - bars.right, screen.y - bars.bottom);
        for (Rect h : holes) r.op(h, Region.Op.DIFFERENCE);
        r.translate(-at[0], -at[1]);
        if (r.equals(shown)) return;
        shown = r;
        window.setTouchableRegion(r);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        shown = null;
        update();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        post(this::update);
    }

    @Override
    public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= 30) {
            Insets b = insets.getInsets(WindowInsets.Type.systemBars());
            bars.set(b.left, b.top, b.right, b.bottom);
            post(this::update);
        }
        return insets;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            touchedAt = e.getEventTime();
            int x = (int) e.getRawX(), y = (int) e.getRawY();
            for (Rect h : holes) {
                if (!h.contains(x, y)) continue;
                listener.onOwnPress();
                return true;
            }
            listener.onTouched();
        }
        return true;
    }
}
