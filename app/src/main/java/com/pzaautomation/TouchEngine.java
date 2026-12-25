package com.pzaautomation;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.accessibilityservice.GestureDescription.StrokeDescription;
import android.content.SharedPreferences;
import android.graphics.Path;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Makes every touch of the app, on one thread: Hold and Walk (fingers that stay down), Enter and Tap (short taps).
 *
 * Normal mode: the fingers that stay down are sent in short pieces that Android joins into one endless press. Taps
 * travel inside those pieces, so Hold and Walk never let go for them.
 *
 * Five things about Android that this depends on (1 to 4: MotionEventInjector, from Android 8 on). Up to 1.13 the first
 * two cut Hold / Walk again and again, which looked like the phone's fault:
 * 1. A joined piece is cancelled when a NEW finger starts at its very first moment. So everything new in a joined piece
 *    starts {@link #JOIN_GAP} ms later.
 * 2. A piece in which nothing happens at all (fingers that just stay down) is reported as cancelled. So one finger moves
 *    1 pixel in every piece, back and forth.
 * 3. A new finger's place in the stroke list is used as its pointer index. So strokes are always added in this order:
 *    fingers that stay down, new ones by start time, the ones being lifted. And no finger starts at the exact moment
 *    another one ends.
 * 4. Finger numbers (0..10) are not given back while any finger stays down; when they run out, everything new gets number
 *    10. So while Hold / Walk is down only ONE short tap is pressed at any moment, and a finger that has to stay down is
 *    only added while there are free numbers (otherwise everything is pressed anew at once, about 1 ms).
 * 5. When you touch the game, Android takes the app's fingers away from it. Up to Android 15 it reports that as
 *    cancelled. Android 16 can do it without a word (motion_event_injector_cancel_fix): every following piece is reported
 *    as fine, but nothing in it reaches the game, not even an Enter tap, until something is pressed anew. In 1.14 that
 *    stopped everything for good. So the panel tells this class about your touches, see {@link #screenTouch}.
 *
 * And one about the game: when several fingers leave at the same moment, it only notices the first one, and the others
 * stay pressed for it, for good. So Hold and Walk are lifted one by one, {@link #LIFT_GAP} ms apart, the last one pressed
 * first. (When you touch the game, Android takes them all away at once. Nothing can be done about that here.)
 *
 * Long press mode: a backup for phones that still cut the joined press. One long press at a time, pressed again shortly
 * before it ends.
 */
final class TouchEngine {

    // ------------------------------------------------------------------ timing (ms)
    /** Length of one piece while the Enter button can show up any moment: an Enter tap waits at most this long. */
    private static final long PIECE_READY = 50;
    /** Length of one piece while Enter is off: nothing urgent can come, so fewer pieces. */
    private static final long PIECE_CALM = 200;
    /** First piece of the joystick: the thumb slides from J to J→ in this time. */
    private static final long SLIDE = 40;
    /** See the class description. */
    private static final long JOIN_GAP = 1;
    /** Time between lifting one held finger and the next, see the class description. */
    private static final long LIFT_GAP = 50;
    /** Android dropped Hold / Walk, most likely because you touched the screen: wait before pressing again. */
    private static final long AFTER_TOUCH = 500;
    /** You let go of the app's own panel: go on almost right away. */
    private static final long AFTER_PANEL = 150;
    /** Android didn't accept or didn't answer: try again after this. */
    private static final long AFTER_FAIL = 300;
    /** At least this much time between two presses on the same tap point. */
    private static final long TAP_GAP = 20;
    /** Finger numbers Android hands out before it starts repeating the last one. */
    private static final int FINGER_IDS = 10;
    /** This many cuts in a row right after pressing: tell the user about Long press mode. */
    private static final int TROUBLE_CUTS = 5;
    // Long press mode
    private static final long LONG_PRESS = 30_000;
    private static final long LONG_SLIDE = 30;
    /** Press again this long before the old press ends, so there is no waiting in between. */
    private static final long LONG_LEAD = 40;

    // results of a gesture
    private static final int RUNNING = -3, DONE = 1, CANCELLED = 0, NOT_SENT = -1, NO_ANSWER = -2, CUT_IN = -4;

    private static final int[][] NONE = new int[0][];

    private final AccessibilityService service;
    private final SharedPreferences sp;
    private final int maxStrokes = Math.max(4, GestureDescription.getMaxStrokeCount());
    private final long maxDuration = Math.max(2000, GestureDescription.getMaxGestureDuration() - 500);

    /** Everything the thread waits for goes through this lock: gesture results, Enter taps, changed switches. */
    private final Object lock = new Object();
    private EnterTap enterTap;
    private boolean poked = false;

    private volatile boolean alive = false;
    private Thread thread;

    TouchEngine(AccessibilityService service) {
        this.service = service;
        this.sp = Prefs.get(service);
    }

    void start() {
        alive = true;
        longMode = sp.getBoolean(Prefs.LONG_MODE, false);
        State.onWake = this::poke;
        thread = new Thread(this::loop, "touch");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        State.onWake = null;
        synchronized (lock) {
            alive = false;
            lock.notifyAll();
        }
    }

    /** Something changed: look again now. */
    void poke() {
        synchronized (lock) {
            poked = true;
            lock.notifyAll();
        }
    }

    // ------------------------------------------------------------------ Enter taps (called by CaptureService)

    /** One Enter tap and what became of it. */
    static final class EnterTap {
        final int x, y;
        final long ms;
        private boolean finished;
        /** The tap went through. false = cut off or not sent. */
        boolean ok;
        /** When it was sent to Android and when it was finished (State.now). */
        long sentAt, doneAt;

        EnterTap(int x, int y, long ms) {
            this.x = x;
            this.y = y;
            this.ms = Math.max(1, ms);
        }
    }

    /** Tap Enter as soon as possible, before anything else. Waits until it is done. */
    EnterTap tapEnter(int x, int y, long ms) throws InterruptedException {
        EnterTap t = new EnterTap(x, y, ms);
        if (x < 0 || y < 0) return t;
        long until = State.now() + ms + 3000;
        synchronized (lock) {
            enterTap = t;
            lock.notifyAll();
            while (alive && !t.finished) {
                long left = until - State.now();
                if (left <= 0) break;
                lock.wait(left);
            }
            if (enterTap == t) enterTap = null;
        }
        return t;
    }

    private EnterTap takeEnter() {
        synchronized (lock) {
            EnterTap t = enterTap;
            enterTap = null;
            return t;
        }
    }

    private void finish(EnterTap t, boolean ok) {
        if (t == null) return;
        synchronized (lock) {
            t.ok = ok;
            t.doneAt = State.now();
            t.finished = true;
            lock.notifyAll();
        }
    }

    // ------------------------------------------------------------------ your finger on the game

    /** Android's report about the app's own press can't be later than this. */
    private static final long OWN_PRESS = 400;

    /** You touched the game, so whatever the app was holding there is gone. */
    private volatile boolean lost = false;
    /** Something is being held, and when that was last pressed anew. */
    private volatile boolean holding = false;
    private volatile long pressedAt = 0;
    private long lostLogAt = -10_000;

    /**
     * A finger went down outside the app's own windows: yours or one of the app's. Yours has a real device (id above 0).
     * And while something is held, the app itself never puts down a new first finger, so then it is yours in any case.
     */
    void screenTouch(int deviceId, long time) {
        if (deviceId <= 0 && !(holding && time - pressedAt > OWN_PRESS)) {
            // Only for the log. With Enter alone the app puts down exactly one finger per tap, so any other one is yours.
            if (!State.tapOn && !holding) {
                long p = pressedAt;
                if (time >= p - 5 && time - p < 60 && ownNoted != p) ownNoted = p; else noteTouch(time);
            }
            return;
        }
        noteTouch(time);
        State.pausedUntil = State.now() + AFTER_TOUCH;
        lost = true;
        poke();
    }

    // your last touches, only for the log: did your finger get in the way of an Enter tap?
    private final long[] touches = new long[8];
    private int touchCount = 0;
    private long ownNoted = -1;

    private void noteTouch(long time) {
        synchronized (touches) {
            touches[touchCount++ % touches.length] = time;
        }
    }

    /** Your last touch between these two times (State.now), or 0. */
    long touchBetween(long from, long to) {
        long last = 0;
        synchronized (touches) {
            for (long t : touches) if (t >= from && t <= to && t > last) last = t;
        }
        return last;
    }

    /** Forget the fingers you took away. They are not lifted: for the game they are gone already. */
    private void dropLost() {
        if (!lost) return;
        lost = false;
        boolean held = !down.isEmpty() || live != null;
        if (live != null) countLongTaps(cfg(), false);
        live = null;
        down.clear();
        pieces = 0;
        holding = false;
        if (!held) return;
        State.holdCuts++;
        long now = State.now();
        if (now - lostLogAt > 3000) { // not a line for every touch while you play along
            lostLogAt = now;
            State.log("You touched the screen: Hold / Walk press again in " + AFTER_TOUCH / 1000.0 + " s");
        }
    }

    // ------------------------------------------------------------------ Android's screen capture question

    /** The question is on the screen: no Hold, Walk or Tap touches, or the app could answer it for you. */
    private volatile boolean asking = false;

    void setAsking(boolean on) {
        if (asking == on) return;
        if (!on) State.pausedUntil = State.now() + AFTER_TOUCH; // you just touched the screen to answer
        asking = on;
        poke();
    }

    // ------------------------------------------------------------------ your finger on the app's own panel

    /** 0 = not touched. While you touch the panel nothing new is pressed, because that would cancel your touch. */
    private volatile long panelTouchedAt = 0;

    void panelTouch(boolean down) {
        if (down) {
            panelTouchedAt = State.now();
        } else if (panelTouchedAt != 0) {
            panelTouchedAt = 0;
            State.pausedUntil = State.now() + AFTER_PANEL;
            poke();
        }
    }

    private boolean panelTouched() {
        long at = panelTouchedAt;
        return at != 0 && State.now() - at < 10_000; // never stay stuck if the "let go" got lost
    }

    // ------------------------------------------------------------------ settings, kept in memory

    /** Settings as the engine needs them. Read again only after something changed. */
    private static final class Cfg {
        int version;
        int[][] hold;
        int[] walk;
        int[][] taps;
        long every, press;
        /** "All together" while fingers stay down: time per round when the points are pressed right after each other. */
        long everyRound;
        boolean all;
    }

    private Cfg cfg;

    private Cfg cfg() {
        int v = Prefs.version();
        Cfg c = cfg;
        if (c != null && c.version == v) return c;
        c = new Cfg();
        c.version = v;
        List<int[]> h = Prefs.points(sp, Prefs.HOLD);
        c.hold = new int[h.size()][];
        for (int i = 0; i < c.hold.length; i++) {
            int[] p = h.get(i);
            c.hold[i] = new int[] { p[0], p[1], p[0], p[1] };
        }
        c.walk = Prefs.walk(sp);
        c.taps = Prefs.points(sp, Prefs.TAP).toArray(new int[0][]);
        c.press = Math.max(1, sp.getInt(Prefs.AT_PRESS, Prefs.D_AT_PRESS));
        c.every = Math.max(sp.getInt(Prefs.AT_EVERY, Prefs.D_AT_EVERY), c.press + TAP_GAP);
        long round = c.taps.length * (c.press + 1);
        c.everyRound = Math.max(c.every, round);
        c.all = sp.getBoolean(Prefs.AT_ALL, false);
        cfg = c;
        return c;
    }

    // the last answer of wanted(), so an unchanged situation costs nothing
    private int[][] wantedLast = NONE;
    private Cfg wantedCfg;
    private boolean wantedHold, wantedWalk;

    /** The fingers that should be down right now: {x, y, slide to x, slide to y}. */
    private int[][] wanted(Cfg c) {
        if (State.now() < State.pausedUntil || panelTouched() || asking) return NONE;
        boolean hold = State.holdOn && c.hold.length > 0;
        boolean walk = State.walkOn && c.walk != null;
        if (c == wantedCfg && hold == wantedHold && walk == wantedWalk) return wantedLast;
        int n = (hold ? c.hold.length : 0) + (walk ? 1 : 0);
        int[][] out = n == 0 ? NONE : new int[n][];
        int i = 0;
        if (walk) out[i++] = c.walk;
        if (hold) for (int[] p : c.hold) out[i++] = p;
        wantedCfg = c;
        wantedHold = hold;
        wantedWalk = walk;
        wantedLast = out;
        return out;
    }

    // ------------------------------------------------------------------ sending gestures

    /** A gesture that was sent. Fields are guarded by lock. */
    private static final class Sent {
        int result = RUNNING;
        long at;
    }

    private Sent send(GestureDescription g) {
        final Sent s = new Sent();
        s.at = State.now();
        boolean accepted = false;
        try {
            accepted = service.dispatchGesture(g, new AccessibilityService.GestureResultCallback() {
                @Override public void onCompleted(GestureDescription d) { result(s, DONE); }
                @Override public void onCancelled(GestureDescription d) { result(s, CANCELLED); }
            }, null);
        } catch (RuntimeException e) {
            CrashLog.note(service, "send touch", e);
        }
        if (!accepted) result(s, NOT_SENT);
        return s;
    }

    private void result(Sent s, int r) {
        synchronized (lock) {
            if (s.result == RUNNING) s.result = r;
            lock.notifyAll();
        }
    }

    /** Wait for the result. enterCutsIn: come back with CUT_IN as soon as an Enter tap is waiting. */
    private int await(Sent s, long timeout, boolean enterCutsIn) throws InterruptedException {
        long until = State.now() + timeout;
        synchronized (lock) {
            while (s.result == RUNNING) {
                if (enterCutsIn && enterTap != null) return CUT_IN;
                long left = until - State.now();
                if (left <= 0) return NO_ANSWER;
                lock.wait(left);
            }
            return s.result;
        }
    }

    /** Sleep until something changes, an Enter tap comes in, or ms have passed. */
    private void sleep(long ms) throws InterruptedException {
        if (ms <= 0) return;
        synchronized (lock) {
            if (alive && !poked && enterTap == null) lock.wait(ms);
            poked = false;
        }
    }

    private static Path at(float x, float y) {
        Path p = new Path();
        p.moveTo(x, y);
        return p;
    }

    private static boolean slides(int[] f) { return f[0] != f[2] || f[1] != f[3]; }

    private static Path slide(int[] f) {
        Path p = at(f[0], f[1]);
        if (slides(f)) p.lineTo(f[2], f[3]);
        return p;
    }

    // ------------------------------------------------------------------ Tap: which taps come next

    /** When the next tap of Tap is due, and which point is next (one by one). */
    private long tapDue = 0;
    private int tapNext = 0;
    private boolean tapWasOn = false;

    private boolean tapping(Cfg c) {
        boolean on = State.tapOn && c.taps.length > 0 && !panelTouched() && !asking;
        if (on && !tapWasOn) {
            tapDue = State.now();
            tapNext = 0;
        }
        tapWasOn = on;
        return on;
    }

    /** Taps planned for one gesture: when each starts (counted from the start of the gesture) and on which point. */
    private static final class Taps {
        final List<Long> starts = new ArrayList<>();
        final List<Integer> points = new ArrayList<>();
        /** When the last one ends. */
        long end = 0;

        void add(long start, int point, long press) {
            starts.add(start);
            points.add(point);
            end = start + press;
        }
    }

    /** Time from the start of a tap on this point to the start of the next tap. */
    private static long gapAfter(Cfg c, int point, boolean fingers) {
        if (!c.all) return c.every;
        if (!fingers) return point < c.taps.length - 1 ? 0 : c.every;
        // see 4. in the class description: right after each other instead of really together
        return point < c.taps.length - 1 ? c.press + 1 : c.everyRound - (c.taps.length - 1) * (c.press + 1);
    }

    /**
     * Plan the taps that are due within the next window ms, starting at from at the earliest. A tap that would stick out
     * of the window waits for the next gesture, unless nothing fits at all (then the gesture becomes a bit longer).
     */
    private Taps planTaps(Cfg c, long now, long from, long window, int room, boolean fingers) {
        Taps t = new Taps();
        int point = tapNext % c.taps.length;
        long start = Math.max(from, tapDue - now);
        while (t.starts.size() < room) {
            boolean must = start == from && (t.starts.isEmpty() || t.starts.get(t.starts.size() - 1) == start);
            if (start + c.press > window && !must) break;
            t.add(start, point, c.press);
            start += gapAfter(c, point, fingers);
            point = (point + 1) % c.taps.length;
        }
        return t;
    }

    private static void addTaps(GestureDescription.Builder b, Cfg c, Taps t) {
        if (t == null) return;
        for (int i = 0; i < t.starts.size(); i++) {
            int[] p = c.taps[t.points.get(i)];
            b.addStroke(new StrokeDescription(at(p[0], p[1]), t.starts.get(i), c.press));
        }
    }

    /** The first n of these taps really happened (the rest was cut off). */
    private void tapped(Cfg c, Taps t, int n, long sentAt, boolean fingers) {
        if (t == null || n <= 0) return;
        State.tapCount += n;
        int last = t.points.get(n - 1);
        tapNext = last + 1;
        tapDue = sentAt + t.starts.get(n - 1) + gapAfter(c, last, fingers);
    }

    // ------------------------------------------------------------------ the loop

    private volatile boolean longMode = false;

    /** Called from the app's Advanced settings (the setting itself is already saved). */
    void setLongMode(boolean on) {
        longModeWanted = on;
        poke();
    }

    private volatile Boolean longModeWanted = null;

    private void loop() {
        while (alive) {
            try {
                Boolean mode = longModeWanted;
                if (mode != null) {
                    longModeWanted = null;
                    if (mode != longMode) {
                        letGo();
                        longMode = mode;
                        State.pausedUntil = 0;
                        State.holdTrouble = false;
                        cutsInRow = 0;
                    }
                }
                dropLost();
                if (longMode) stepLong(); else stepJoined(cfg());
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                CrashLog.note(service, "touch", e);
                down.clear();
                live = null;
                try { Thread.sleep(200); } catch (InterruptedException ie) { break; }
            }
        }
        try {
            letGo();
        } catch (Throwable ignored) { }
        finish(takeEnter(), false);
    }

    /** Lift every finger (mode change or shutdown). */
    private void letGo() throws InterruptedException {
        while (!down.isEmpty()) { // one by one, see the class description
            GestureDescription.Builder b = new GestureDescription.Builder();
            List<Finger> next = new ArrayList<>();
            int last = down.size() - 1;
            for (int i = 0; i < last; i++) {
                Finger f = down.get(i);
                int x = next.isEmpty() ? f.otherX() : f.x;
                Path p = at(f.x, f.at[3]);
                if (x != f.x) p.lineTo(x, f.at[3]);
                StrokeDescription s = f.stroke.continueStroke(p, 0, LIFT_GAP, true);
                b.addStroke(s);
                next.add(new Finger(f.at, x, s));
            }
            Finger f = down.get(last);
            b.addStroke(f.stroke.continueStroke(at(f.x, f.at[3]), 0, 1, false));
            down.clear();
            if (await(send(b.build()), 1000, false) == DONE) down.addAll(next);
        }
        if (live != null) {
            liftLong();
        }
    }

    /** What to do after Android dropped the fingers that should stay down. */
    private void cut(int r, boolean early, String doing) {
        State.holdCuts++;
        cutsInRow = early ? cutsInRow + 1 : 0;
        State.log("Hold / Walk cut #" + State.holdCuts + " (" + doing + "): "
                + (r == CANCELLED ? "Android cancelled it, usually because you touched the screen"
                : r == NOT_SENT ? "Android didn't accept it" : "no answer from Android"));
        if (cutsInRow == TROUBLE_CUTS && !longMode) {
            State.holdTrouble = true;
            State.log("Cut " + TROUBLE_CUTS + " times right after pressing. If you weren't touching the screen, "
                    + "try Long press mode (app > Advanced)");
        }
        State.pausedUntil = State.now() + (r == CANCELLED ? AFTER_TOUCH : AFTER_FAIL);
    }

    private int cutsInRow = 0;

    // ------------------------------------------------------------------ normal mode: joined pieces

    /** A finger that is down: what it was asked to do, where it is now, and the stroke the next piece has to continue. */
    private static final class Finger {
        final int[] at;
        final int x;
        final StrokeDescription stroke;

        Finger(int[] at, int x, StrokeDescription stroke) {
            this.at = at;
            this.x = x;
            this.stroke = stroke;
        }

        /** Where the 1 pixel move goes: next to its place, or back to it. */
        int otherX() { return x != at[2] ? at[2] : at[2] > 0 ? at[2] - 1 : at[2] + 1; }
    }

    private final List<Finger> down = new ArrayList<>();
    /** Finger numbers taken since everything was pressed anew (see 4. in the class description). */
    private int idsUsed = 0;
    /** Pieces since the fingers went down. */
    private int pieces = 0;

    private void stepJoined(Cfg c) throws InterruptedException {
        // Long press mode only comes here when nothing should be held
        int[][] want = longMode ? NONE : wanted(c);
        boolean tapping = tapping(c);
        EnterTap enter = takeEnter();
        boolean fingers = want.length > 0 || !down.isEmpty();
        long now = State.now();
        if (down.isEmpty()) idsUsed = 0;

        if (!fingers && enter == null) {
            // nothing is held: sleep until a tap is due, a pause ends, or someone turns something on
            long wait = 5000;
            if (tapping) wait = tapDue - now;
            if (State.holdOn || State.walkOn) wait = Math.min(wait, 50);
            if (wait > 0) {
                sleep(wait);
                return;
            }
        }

        // which of the wanted fingers are down already
        boolean[] has = new boolean[want.length];
        boolean[] keep = new boolean[down.size()];
        for (int i = 0; i < keep.length; i++) {
            for (int j = 0; j < want.length && !keep[i]; j++) {
                if (!has[j] && Arrays.equals(want[j], down.get(i).at)) keep[i] = has[j] = true;
            }
        }
        int added = 0;
        for (boolean h : has) if (!h) added++;
        if (added > 0 && !down.isEmpty() && idsUsed + added > FINGER_IDS) {
            // no free finger numbers: lift everything first, then it is pressed anew
            want = NONE;
            has = new boolean[0];
            Arrays.fill(keep, false);
            added = 0;
        }
        // one by one: only the last finger is lifted now, the others that have to go stay down for this piece
        int lift = -1;
        boolean more = false;
        for (int i = keep.length - 1; i >= 0; i--) {
            if (keep[i]) continue;
            if (lift < 0) lift = i; else keep[i] = more = true;
        }
        boolean sliding = false;
        for (int j = 0; j < want.length; j++) sliding |= !has[j] && slides(want[j]);
        int strokes = down.size() + added + (enter != null ? 1 : 0);
        long from = down.isEmpty() ? 0 : JOIN_GAP;

        long length = more ? LIFT_GAP : want.length == 0 ? 1 : sliding ? SLIDE
                : State.enterOn ? PIECE_READY : PIECE_CALM;
        if (enter != null) length = Math.max(length, from + enter.ms);
        Taps taps = null;
        if (tapping) {
            // Enter goes first; Tap never presses at the same time
            taps = planTaps(c, now, enter != null ? from + enter.ms + 1 : from, length, maxStrokes - strokes, fingers);
            if (enter != null && taps.end > length) taps = null;
            else length = Math.max(length, taps.end);
        }

        // Fingers that stay down end exactly with the piece, so the next piece can take over.
        // The order matters, see the class description.
        GestureDescription.Builder b = new GestureDescription.Builder();
        List<Finger> next = new ArrayList<>(want.length);
        for (int i = 0; i < keep.length; i++) {
            if (!keep[i]) continue;
            Finger f = down.get(i);
            int x = next.isEmpty() ? f.otherX() : f.x; // one finger moving is enough
            Path p = at(f.x, f.at[3]);
            if (x != f.x) p.lineTo(x, f.at[3]);
            StrokeDescription s = f.stroke.continueStroke(p, 0, length, true);
            b.addStroke(s);
            next.add(new Finger(f.at, x, s));
        }
        for (int j = 0; j < want.length; j++) {
            if (has[j]) continue;
            StrokeDescription s = new StrokeDescription(slide(want[j]), from, length - from, true);
            b.addStroke(s);
            next.add(new Finger(want[j], want[j][2], s));
        }
        if (enter != null) b.addStroke(new StrokeDescription(at(enter.x, enter.y), from, enter.ms));
        addTaps(b, c, taps);
        if (lift >= 0) {
            Finger f = down.get(lift);
            b.addStroke(f.stroke.continueStroke(at(f.x, f.at[3]), 0, 1, false));
        }

        if (from == 0) pressedAt = State.now(); // everything in this gesture is pressed anew
        holding = !next.isEmpty();
        Sent sent = send(b.build());
        if (enter != null) enter.sentAt = sent.at;
        // only taps running: an Enter tap may cut in. With fingers down it joins the next piece instead.
        int r = await(sent, length + 1500, !fingers);

        if (r == DONE) {
            pieces = next.isEmpty() ? 0 : pieces + 1;
            if (pieces == 3) { // joined twice: it works on this phone
                cutsInRow = 0;
                State.holdTrouble = false;
            }
            down.clear();
            down.addAll(next);
            idsUsed += added + (enter != null ? 1 : 0) + (taps != null ? taps.starts.size() : 0);
            if (taps != null) tapped(c, taps, taps.starts.size(), sent.at, fingers);
            finish(enter, !lost); // you touched the screen during this piece: the tap may not have arrived
            return;
        }
        boolean early = pieces <= 1;
        pieces = 0;
        down.clear();
        holding = false;
        finish(enter, false);
        if (r == CUT_IN) return; // the Enter tap goes out in the next step and replaces this gesture
        if (want.length > 0) cut(r, early, enter != null ? "with an Enter tap" : taps != null && taps.end > 0 ? "with a tap" : "holding");
        if (tapping) tapDue = Math.max(tapDue, State.now() + c.every);
    }

    // ------------------------------------------------------------------ Long press mode (backup)

    private Sent live;
    private int[][] liveFingers = NONE;
    private long liveLength;
    private boolean liveTapping;
    private Taps liveTaps;

    private boolean ended(Sent s) {
        synchronized (lock) {
            return s.result != RUNNING;
        }
    }

    /** Count the taps of the long press that is ending now. */
    private void countLongTaps(Cfg c, boolean complete) {
        if (liveTaps == null) return;
        int n = 0;
        long passed = State.now() - live.at;
        for (long s : liveTaps.starts) if (complete || s + c.press <= passed) n++;
        tapped(c, liveTaps, n, live.at, true);
        liveTaps = null;
    }

    /** End the long press: a new gesture somewhere on the same finger replaces it. */
    private void liftLong() throws InterruptedException {
        countLongTaps(cfg(), false);
        int[] f = liveFingers[0];
        live = null;
        holding = false;
        GestureDescription.Builder b = new GestureDescription.Builder();
        b.addStroke(new StrokeDescription(at(f[2], f[3]), 0, 1));
        await(send(b.build()), 1000, false);
    }

    /**
     * Path of the joystick thumb for one long press. A path is followed at constant speed, so to slide quickly
     * (LONG_SLIDE) and then stay, the rest of the time is filled with tiny back-and-forth moves on the spot.
     */
    private static Path longSlide(int[] f, long ms) {
        Path p = slide(f);
        if (!slides(f)) return p;
        double rest = Math.hypot(f[2] - f[0], f[3] - f[1]) * Math.max(0, ms - LONG_SLIDE) / LONG_SLIDE;
        double size = Math.max(3, rest / 40_000); // at most 40000 of them
        int n = (int) Math.ceil(rest / size);
        float other = (float) (f[3] > size + 1 ? f[3] - size : f[3] + size);
        for (int i = 0; i < n; i++) p.lineTo(f[2], i % 2 == 0 ? other : f[3]);
        return p;
    }

    private void stepLong() throws InterruptedException {
        Cfg c = cfg();
        int[][] want = wanted(c);

        if (live != null && ended(live)) {
            int r = live.result;
            countLongTaps(c, r == DONE);
            live = null;
            if (r != DONE) cut(r, false, "long press");
            return;
        }
        if (want.length == 0) {
            if (live != null) {
                liftLong();
                return;
            }
            stepJoined(c); // nothing to hold: Enter and Tap work the same in both modes
            return;
        }

        boolean tapping = tapping(c);
        long left = live == null ? 0 : live.at + liveLength - LONG_LEAD - State.now();
        boolean again = left <= 0 || tapping != liveTapping || !Arrays.deepEquals(want, liveFingers);
        EnterTap enter = takeEnter();
        if (!again && enter == null) {
            sleep(Math.min(left, 50));
            return;
        }

        // press again: all fingers, the Enter tap, and as many taps as Android allows in one gesture
        if (live != null) countLongTaps(c, false);
        long now = State.now();
        int strokes = want.length + (enter != null ? 1 : 0);
        long length = LONG_PRESS;
        Taps taps = null;
        if (tapping) {
            taps = planTaps(c, now, enter != null ? enter.ms + 1 : 0, maxDuration - LONG_LEAD, maxStrokes - strokes, true);
            if (!taps.starts.isEmpty()) length = taps.end + LONG_LEAD;
        }
        if (enter != null) length = Math.max(length, enter.ms + LONG_LEAD);
        length = Math.min(length, maxDuration);
        GestureDescription.Builder b = new GestureDescription.Builder();
        for (int[] f : want) b.addStroke(new StrokeDescription(longSlide(f, length), 0, length));
        if (enter != null) b.addStroke(new StrokeDescription(at(enter.x, enter.y), 0, enter.ms));
        addTaps(b, c, taps);

        pressedAt = State.now();
        holding = true;
        Sent s = send(b.build());
        live = s;
        liveFingers = want;
        liveLength = length;
        liveTapping = tapping;
        liveTaps = taps;
        if (enter != null) {
            enter.sentAt = s.at;
            int r = await(s, enter.ms + 20, false);
            finish(enter, !lost && (r == NO_ANSWER || r == DONE)); // still pressed after the tap: it went through
        }
    }
}
