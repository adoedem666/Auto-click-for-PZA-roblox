package com.pzaautomation;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.drawable.Icon;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.view.Display;
import android.widget.Toast;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Locale;

/**
 * Watches one small spot of the screen (under the marker E, on the Enter Bunker button) through a small screen capture
 * and has it tapped when it shows the picked colour. It knows nothing about text, Revive or Exit: E has to be on a part of
 * the button. Revive has the same colour in the same place, so a second marker R tells them apart: it is on the grey Give up
 * button, which only shows together with Revive. When both see their colour, nothing is tapped.
 *
 * The colour shows up -> tap ONCE, at once.
 * The colour is gone  -> (it turned into Exit, or the bunker broke) ready for the next one.
 * It doesn't go away  -> the tap probably missed: tap again after "Retry after".
 */
public class CaptureService extends Service {

    public static final String EXTRA_CODE = "code";
    public static final String EXTRA_DATA = "data";
    public static final String ACTION_STOP = "com.pzaautomation.STOP";
    private static final String CHANNEL = "capture";
    /**
     * Longest side of the capture. Colours need little detail, and copying the screen is the heaviest thing the app does.
     * Not smaller: the spot under E is only about 5 x 5 pixels here, below this edges and letters count too much.
     */
    private static final int MAX_SIDE = 480;
    /**
     * An Enter tap that was CUT OFF by your own finger is repeated after this. Not sooner: you may have tapped Enter
     * yourself, and then a second tap would land on Exit.
     */
    private static final int CUT_RETRY_MS = 400;
    /** Tap again only after this many NEW pictures that still show the colour. */
    private static final int FRESH_PICTURES = 2;
    /** This much of the spot must have the picked colour (percent). */
    static final int NEED_PCT = 60;
    /** How far red, green and blue may each be from the picked colour. Grass and trees are farther away than this. */
    private static final int NEAR = 40;
    /**
     * The colour is gone when this many pictures in a row don't show it, for at least this long. The button moves and
     * darkens for a moment when it is pressed; taking that for "gone" would tap Exit.
     */
    private static final int GONE_PICTURES = 2, GONE_MS = 100;
    /**
     * Pictures from this soon after a tap can't mean "gone": the game needs longer than this to let you in, so it is the
     * pressed button moving, or an effect in front of it.
     */
    private static final int AFTER_TAP_MS = 200;
    /** The same two for R. Much stricter: the grey of Give up is always exactly the same, and the floor is nearly as grey. */
    private static final int NEAR_R = 8;
    static final int NEED_R = 80;
    /**
     * Only with R on: while Revive fades in, its green is good enough for E before the grey is good enough for R. So wait
     * until E shows (nearly) exactly the picked colour, but not longer than this. No wait when it is exact at once.
     */
    private static final int NEAR_EXACT = 12, FADE_MAX_MS = 100;
    /**
     * R doesn't see Give up anymore, but E still shows the colour. Hold, Walk and Tap go on after the first time. Enter is
     * not tapped before the second (longer than the countdown), because Give up may just have changed its look.
     */
    private static final int REVIVE_OVER_MS = 600, REVIVE_MAX_MS = 25_000;
    /** After this many taps in a row without one picture that doesn't show the colour, E is probably not on the button. */
    private static final int STUCK_TAPS = 5, STUCK_RETRY_MS = 2000;
    /** Size of the spot (dp). The marker E has a window of about this size. */
    static final int SPOT_DP = 10;

    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private VirtualDisplay vd;
    private ImageReader reader;
    private Thread engine;
    private volatile boolean alive = false;
    private int realW, realH, capW, capH, dpi;
    /** The spot in the capture reaches this far from its middle (pixels). */
    private int spotHalf = 3;
    private long captureSince = 0;
    private boolean paused = false;
    /** The screen may have been rotated: checked when this is set, and every 2 seconds anyway. */
    private volatile boolean sizeDirty = false;
    private long sizeCheckedAt = 0;

    // a new picture from the screen wakes the engine right away
    private final Object frameLock = new Object();
    private boolean frameReady = false;
    private HandlerThread frameThread;
    private Handler frameHandler;
    private final ImageReader.OnImageAvailableListener frameListener = r -> {
        synchronized (frameLock) {
            frameReady = true;
            frameLock.notifyAll();
        }
    };

    /** Wait for a new picture, at most ms. */
    private void waitFrame(long ms) throws InterruptedException {
        synchronized (frameLock) {
            if (!frameReady) frameLock.wait(ms);
            frameReady = false;
        }
    }

    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) { }
        @Override public void onDisplayRemoved(int id) { }
        @Override public void onDisplayChanged(int id) {
            if (id == Display.DEFAULT_DISPLAY) sizeDirty = true;
        }
    };

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        CrashLog.install(this);
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            State.stopAll();
            TapService ts = TapService.instance;
            if (ts != null) ts.hidePanel();
            stopSelf();
            return START_NOT_STICKY;
        }
        startAsForeground();
        if (projection != null) return START_NOT_STICKY;
        if (intent == null) { stopSelf(); return START_NOT_STICKY; }

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        try {
            Intent data = intent.getParcelableExtra(EXTRA_DATA);
            projection = mpm.getMediaProjection(intent.getIntExtra(EXTRA_CODE, 0), data);
        } catch (Exception e) {
            projection = null;
        }
        if (projection == null) {
            State.log("Screen capture could not start");
            stopSelf();
            return START_NOT_STICKY;
        }
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(() -> stopSelf()); }
        }, main);
        try {
            setupCapture();
        } catch (Exception e) {
            State.log("Screen capture failed: " + e.getMessage());
            stopSelf();
            return START_NOT_STICKY;
        }
        alive = true;
        captureSince = State.now();
        State.capturing = true;
        State.log("Screen capture on");
        engine = new Thread(this::engineLoop, "enter-bunker");
        engine.start();
        return START_NOT_STICKY;
    }

    private void startAsForeground() {
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "Screen capture", NotificationManager.IMPORTANCE_LOW));
        shownOn = State.enterOn;
        Notification n = notification();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(1, n);
        }
    }

    /** What the notification says now. */
    private volatile boolean shownOn = false;

    /** Enter was turned on or off: say so in the notification. */
    private void updateNotification() {
        if (State.enterOn == shownOn) return;
        shownOn = State.enterOn;
        main.post(() -> {
            // not after the capture has stopped, or the notification would come back
            if (!alive) return;
            try { getSystemService(NotificationManager.class).notify(1, notification()); } catch (Exception ignored) { }
        });
    }

    private Notification notification() {
        PendingIntent piPanel = PendingIntent.getActivity(this, 1,
                new Intent(this, LaunchActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent piStop = PendingIntent.getService(this, 2,
                new Intent(this, CaptureService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Icon ic = Icon.createWithResource(this, android.R.drawable.ic_menu_view);
        boolean on = State.enterOn;
        return new Notification.Builder(this, CHANNEL)
                .setContentTitle(on ? "Enter is on" : "Enter is off")
                .setContentText(on ? "Watching the spot under E" : "Not watching the screen. You can turn it on without being asked again")
                .setOnlyAlertOnce(true)
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true)
                .setContentIntent(piPanel)
                .addAction(new Notification.Action.Builder(ic, "Show panel", piPanel).build())
                .addAction(new Notification.Action.Builder(ic, "Stop everything", piStop).build())
                .build();
    }

    @Override
    public void onDestroy() {
        boolean was = State.capturing;
        boolean enter = State.enterOn;
        alive = false;
        State.capturing = false;
        State.setEnter(false);
        if (was) {
            State.log("Screen capture off");
            if (enter) toast("Screen capture stopped, so Enter was turned off.");
        }
        if (engine != null) engine.interrupt();
        try { ((DisplayManager) getSystemService(DISPLAY_SERVICE)).unregisterDisplayListener(displayListener); }
        catch (Exception ignored) { }
        try { if (vd != null) vd.release(); } catch (Exception ignored) { }
        try { if (reader != null) reader.close(); } catch (Exception ignored) { }
        try { if (projection != null) projection.stop(); } catch (Exception ignored) { }
        if (frameThread != null) frameThread.quitSafely();
        vd = null;
        reader = null;
        projection = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    private void toast(String msg) {
        main.post(() -> Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_LONG).show());
    }

    // ------------------------------------------------------------------ screen capture

    private Point realSize() {
        DisplayManager dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        Point p = new Point();
        dm.getDisplay(Display.DEFAULT_DISPLAY).getRealSize(p);
        return p;
    }

    private void computeSizes() {
        Point p = realSize();
        realW = p.x;
        realH = p.y;
        float s = Math.min(1f, (float) MAX_SIDE / Math.max(realW, realH));
        capW = Math.max(2, (Math.round(realW * s) / 2) * 2);
        capH = Math.max(2, (Math.round(realH * s) / 2) * 2);
        spotHalf = Math.max(2, Math.round((SPOT_DP * getResources().getDisplayMetrics().density * s - 1) / 2));
        dpi = Math.max(80, Math.round(getResources().getDisplayMetrics().densityDpi * s));
    }

    private void setupCapture() {
        computeSizes();
        frameThread = new HandlerThread("frames");
        frameThread.start();
        frameHandler = new Handler(frameThread.getLooper());
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(frameListener, frameHandler);
        vd = projection.createVirtualDisplay("pza-capture", capW, capH, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, null);
        sizeCheckedAt = State.now();
        ((DisplayManager) getSystemService(DISPLAY_SERVICE)).registerDisplayListener(displayListener, main);
    }

    /** The screen was rotated or resized: capture in the new size. */
    private synchronized void checkSize() {
        long now = State.now();
        if (!sizeDirty && now - sizeCheckedAt < 2000) return;
        sizeDirty = false;
        sizeCheckedAt = now;
        Point p = realSize();
        if (p.x == realW && p.y == realH) return;
        computeSizes();
        ImageReader old = reader;
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(frameListener, frameHandler);
        vd.resize(capW, capH, dpi);
        vd.setSurface(paused ? null : reader.getSurface());
        try { old.close(); } catch (Exception ignored) { }
    }

    /** No pictures while Enter is off, to save battery. */
    private synchronized void setPaused(boolean p) {
        if (p == paused || vd == null || reader == null) return;
        paused = p;
        try { vd.setSurface(p ? null : reader.getSurface()); } catch (Exception ignored) { }
        if (!p) {
            try {
                Image old = reader.acquireLatestImage();
                if (old != null) old.close();
            } catch (Exception ignored) { }
        }
    }

    private Image acquire() {
        ImageReader r;
        synchronized (this) { r = reader; }
        if (r == null) return null;
        try {
            return r.acquireLatestImage();
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ settings, kept in memory

    /** Settings as the engine needs them for every picture. Read again only after something changed. */
    private static final class Cfg {
        int version;
        int checkMs, retryMs, tapMs, color;
        boolean flip;
        int[] spot; // E: {x, y} on the screen, null = not placed
        int spotSW, spotSH;
        int[] revive; // R, null = off
        int reviveSW, reviveSH, reviveColor;
    }

    private Cfg cfg;

    private Cfg cfg() {
        int v = Prefs.version();
        Cfg c = cfg;
        if (c != null && c.version == v) return c;
        SharedPreferences sp = Prefs.get(this);
        c = new Cfg();
        c.version = v;
        c.checkMs = Math.max(16, sp.getInt(Prefs.CHECK_MS, Prefs.D_CHECK_MS));
        c.retryMs = Math.max(CUT_RETRY_MS, sp.getInt(Prefs.RETRY_MS, Prefs.D_RETRY_MS));
        c.tapMs = Math.max(1, sp.getInt(Prefs.TAP_MS, Prefs.D_TAP_MS));
        c.color = Prefs.enterColor(sp);
        c.flip = sp.getBoolean(Prefs.FLIP, false);
        c.spot = Prefs.enterSpot(sp);
        c.spotSW = sp.getInt(Prefs.ENTER_SW, -1);
        c.spotSH = sp.getInt(Prefs.ENTER_SH, -1);
        c.revive = Prefs.reviveSpot(sp);
        c.reviveSW = sp.getInt(Prefs.REVIVE_SW, -1);
        c.reviveSH = sp.getInt(Prefs.REVIVE_SH, -1);
        c.reviveColor = Prefs.reviveColor(sp);
        cfg = c;
        return c;
    }

    // ------------------------------------------------------------------ the spot under E

    private final Rect spotRect = new Rect(), reviveRect = new Rect(); // reused (engine thread only)

    /** The spot under E in the capture, or null when E isn't placed for this screen size and direction. */
    private Rect spotInCapture(Cfg c) { return inCapture(c.spot, c.spotSW, c.spotSH, spotRect); }

    /** The same for R (null as well when R is off). */
    private Rect reviveInCapture(Cfg c) { return inCapture(c.revive, c.reviveSW, c.reviveSH, reviveRect); }

    private Rect inCapture(int[] at, int sw, int sh, Rect r) {
        if (at == null || sw != realW || sh != realH) return null;
        int x = Math.round((at[0] + 0.5f) * capW / realW - 0.5f), y = Math.round((at[1] + 0.5f) * capH / realH - 0.5f);
        r.set(x - spotHalf, y - spotHalf, x + spotHalf + 1, y + spotHalf + 1);
        return r.intersect(0, 0, capW, capH) ? r : null;
    }

    /** The colours of one part of the picture (0xRRGGBB). in: the part. The result is reused. */
    private int[] px = new int[0];

    private int[] read(Image img, Rect in, boolean flip) {
        int w = img.getWidth(), h = img.getHeight(), cw = in.width(), ch = in.height();
        if (px.length < cw * ch) px = new int[cw * ch];
        Image.Plane pl = img.getPlanes()[0];
        ByteBuffer buf = pl.getBuffer();
        int rs = pl.getRowStride(), ps = pl.getPixelStride();
        for (int y = 0, i = 0; y < ch; y++) {
            int sy = in.top + y, row = (flip ? h - 1 - sy : sy) * rs;
            for (int x = 0; x < cw; x++) {
                int sx = in.left + x, o = row + (flip ? w - 1 - sx : sx) * ps;
                px[i++] = (buf.get(o) & 0xFF) << 16 | (buf.get(o + 1) & 0xFF) << 8 | buf.get(o + 2) & 0xFF;
            }
        }
        return px;
    }

    private static boolean near(int a, int b, int max) {
        return Math.abs((a >> 16) - (b >> 16)) <= max && Math.abs((a >> 8 & 0xFF) - (b >> 8 & 0xFF)) <= max
                && Math.abs((a & 0xFF) - (b & 0xFF)) <= max;
    }

    /** How much of p[0..n) has this colour (percent). max: how far red, green and blue may each be from it. */
    private static int share(int[] p, int n, int color, int max) {
        int hit = 0;
        for (int i = 0; i < n; i++) if (near(p[i], color, max)) hit++;
        return n == 0 ? 0 : hit * 100 / n;
    }

    /** The middle colour of p[0..n): a bit of a white letter or an edge doesn't change it. */
    static int middle(int[] p, int n) {
        int out = 0;
        int[] v = new int[n];
        for (int shift = 16; shift >= 0; shift -= 8) {
            for (int i = 0; i < n; i++) v[i] = p[i] >> shift & 0xFF;
            Arrays.sort(v);
            out |= v[n / 2] << shift;
        }
        return out;
    }

    static String hex(int color) { return String.format(Locale.US, "#%06X", color & 0xFFFFFF); }

    /** The spot and what is around it, with a white line around the spot. */
    private Bitmap preview(Image img, Rect spot, boolean flip) {
        Rect r = new Rect(spot.left - 24, spot.top - 12, spot.right + 24, spot.bottom + 12);
        if (!r.intersect(0, 0, img.getWidth(), img.getHeight())) return null;
        int w = r.width(), h = r.height();
        int[] p = Arrays.copyOf(read(img, r, flip), w * h);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int sx = r.left + x, sy = r.top + y;
                boolean inX = sx >= spot.left - 1 && sx <= spot.right, inY = sy >= spot.top - 1 && sy <= spot.bottom;
                boolean edge = inX && inY
                        && (sx == spot.left - 1 || sx == spot.right || sy == spot.top - 1 || sy == spot.bottom);
                p[y * w + x] = 0xFF000000 | (edge ? 0xFFFFFF : p[y * w + x]);
            }
        }
        return Bitmap.createBitmap(p, w, h, Bitmap.Config.ARGB_8888);
    }

    // ------------------------------------------------------------------ Pick color

    /** Pick the colour under E. Done by the engine thread. */
    public static volatile boolean pickReq = false;
    /** Pick it for R instead of E (set before pickReq). */
    public static volatile boolean pickForR = false;
    /** The colour is being picked right now. */
    public static volatile boolean pickBusy = false;

    private void pickColor(boolean forR) throws InterruptedException {
        Cfg c = cfg();
        setPaused(false);
        checkSize();
        Rect enter = spotInCapture(c), spot = forR ? reviveInCapture(c) : enter;
        String name = forR ? "R" : "E", button = forR ? "Give up" : "Enter Bunker";
        if (spot == null) {
            toast(name + " isn't placed for this screen direction. Drag it onto the " + button + " button, then pick again.");
            return;
        }
        // screen capture just started: Android's question may still be fading out
        long fading = captureSince + 1000 - State.now();
        if (fading > 0) Thread.sleep(fading);
        Image old = acquire();
        if (old != null) old.close();

        // wait until the spot keeps the same colour for a moment, so it isn't picked while the button is still popping up
        int color = -1, n = spot.width() * spot.height(), max = forR ? NEAR_R : NEAR, need = forR ? NEED_R : NEED_PCT;
        long since = 0, lastPicture = State.now(), until = State.now() + 3000;
        boolean steady = false, mixed = false, noRevive = false;
        while (!steady && State.now() < until) {
            Thread.sleep(30);
            Image img = acquire();
            long now = State.now();
            if (img == null) {
                steady = color >= 0 && now - lastPicture >= 300; // no new picture: nothing on the screen is moving
                continue;
            }
            lastPicture = now;
            int mid, same;
            try {
                int[] p = read(img, spot, c.flip);
                mid = middle(p, n);
                same = share(p, n, mid, max);
                noRevive = forR && enter != null && c.color >= 0
                        && share(read(img, enter, c.flip), enter.width() * enter.height(), c.color, NEAR) < NEED_PCT;
            } finally {
                img.close();
            }
            mixed = same < need;
            if (mixed) {
                color = -1;
            } else if (color >= 0 && near(mid, color, max)) {
                steady = now - since >= 200;
            } else {
                color = mid;
                since = now;
            }
        }
        if (!steady) {
            toast(mixed ? "More than one color under " + name + ". Move it to a plain part, not on a letter, and pick again."
                    : color < 0 ? "No new picture from the screen yet. Try again."
                    : "The color under " + name + " kept changing. Pick again while " + button + " is showing.");
            return;
        }
        if (noRevive) { // the floor would be saved, and then Enter stops working there
            toast("Not saved: Revive isn't showing. Pick R's color while you see Revive and Give up.");
            return;
        }
        Prefs.get(this).edit().putInt(forR ? Prefs.REVIVE_COLOR : Prefs.ENTER_COLOR, color).apply();
        State.log("Color picked for " + name + ": " + hex(color));
        if (forR) {
            toast("Color saved. Enter is never tapped while R sees it.");
            return;
        }
        int red = color >> 16, green = color >> 8 & 0xFF, blue = color & 0xFF;
        toast(green >= 140 && green - red >= 60 && green - blue >= 60
                ? "Color saved. Enter taps when it sees this color under E."
                : "Color saved, but it isn't bright green. If Enter Bunker wasn't showing under E, pick again.");
    }

    // ------------------------------------------------------------------ the engine

    private void engineLoop() {
        boolean color = false;            // the last picture shows the colour
        boolean armed = true;             // the next time the colour shows up, it is tapped
        boolean lastTapCut = false;       // the last tap was cut off, so it may be repeated quickly
        int fresh = 0;                    // new pictures since the last tap that still show the colour
        int gone = 0, goneColor = 0;      // pictures in a row without it, and what was there instead
        int useless = 0;                  // taps in a row after which the colour never went away, not even for a moment
        long goneAt = 0, tapAt = 0, lastPreview = 0;
        // Revive: E and R both see their colour. It is left alone until E doesn't show the colour anymore, because R can
        // lose its grey a moment earlier when the screen closes.
        boolean revive = false, onlyRLogged = false;
        long reviveAt = 0, onlyRSince = 0;
        long fadingSince = 0;             // E shows the colour, but not exactly yet (only used with R)
        int firstColor = 0;               // what E really showed at the first tap (for the log)
        boolean fading = false;
        long tapFrom = 0, tapTo = 0;      // the last tap, for the log
        // for the log: when the colour showed up, taps on it, pictures per second, picture age
        long seenAt = 0, fpsFrom = State.now();
        int taps = 0, cuts = 0, fpsCount = 0, fps = 0, lagMs = -1;

        while (alive) {
            long start = State.now();
            int gen = State.wakeGen(); // read before looking at the switches (see State.idle)
            Cfg c = cfg();
            boolean watching = false;
            try {
                updateNotification();
                if (pickReq) {
                    pickBusy = true; // set before pickReq is cleared, so it never looks finished too early
                    pickReq = false;
                    try {
                        pickColor(pickForR);
                    } finally {
                        pickBusy = false;
                    }
                    continue;
                }
                if (!State.enterOn) {
                    setPaused(true);
                    color = revive = onlyRLogged = fading = false;
                    armed = true;
                    fadingSince = 0;
                    gone = taps = cuts = useless = 0;
                    onlyRSince = 0;
                    State.spotPct = 0;
                    State.idle(gen, 5000); // until Enter is turned on or a colour is wanted
                    continue;
                }
                setPaused(false);
                checkSize();
                Rect spot = spotInCapture(c);
                Rect rSpot = reviveInCapture(c);
                boolean noR = c.revive != null && rSpot == null; // never without R when you wanted R
                if (spot == null || c.color < 0 || noR) {
                    revive = false;
                    State.setReviveShowing(false);
                    State.enterPhase = spot == null ? State.E_NO_SPOT : c.color < 0 ? State.E_NO_COLOR : State.E_NO_R;
                    State.idle(gen, 300);
                    continue;
                }

                watching = true;
                Image img = acquire();
                long now = State.now();
                if (img != null) {
                    long ts = img.getTimestamp();
                    long lag = ts > 0 ? (System.nanoTime() - ts) / 1_000_000L : -1;
                    lagMs = lag >= 0 && lag < 5000 ? (int) lag : -1;
                    fpsCount++;
                    if (now - fpsFrom >= 1000) {
                        fps = (int) (fpsCount * 1000L / (now - fpsFrom));
                        fpsCount = 0;
                        fpsFrom = now;
                    }
                    long takenAt = now - Math.max(0, lagMs);
                    try {
                        int rPct = rSpot == null ? -1
                                : share(read(img, rSpot, c.flip), rSpot.width() * rSpot.height(), c.reviveColor, NEAR_R);
                        boolean grey = rPct >= NEED_R;
                        State.revivePct = rPct;
                        int n = spot.width() * spot.height();
                        int[] p = read(img, spot, c.flip);
                        int pct = share(p, n, c.color, NEAR);
                        State.spotPct = pct;
                        color = pct >= NEED_PCT;
                        if (color) {
                            gone = 0;
                            if (!armed && takenAt > tapAt) fresh++;
                        } else if (!armed && takenAt > tapAt + AFTER_TAP_MS) {
                            if (gone++ == 0) goneAt = now;
                            useless = 0;
                            goneColor = middle(p, n);
                        }
                        if (color && armed) firstColor = middle(p, n);
                        if (!color || !armed || rSpot == null || share(p, n, c.color, NEAR_EXACT) >= NEED_PCT) {
                            if (!color || !armed) fadingSince = 0;
                            fading = false;
                        } else {
                            if (fadingSince == 0) fadingSince = now;
                            fading = true;
                        }
                        if (color && grey) {
                            reviveAt = now;
                            State.setReviveShowing(true);
                            if (!revive) {
                                revive = true;
                                State.log(armed ? "Revive showing, not tapped" : "This is Revive: Give up showed at most "
                                        + (now - seenAt) + " ms later \u00B7 E was " + hex(firstColor) + " at first \u00B7 " + taps
                                        + (taps == 1 ? " tap" : " taps") + " before that");
                                if (armed) {
                                    seenAt = now;
                                    armed = false;
                                }
                            }
                        } else if (revive && color && now - reviveAt >= REVIVE_OVER_MS) {
                            State.setReviveShowing(false);
                            if (now - reviveAt >= REVIVE_MAX_MS) {
                                revive = false;
                                armed = true;
                            }
                        }
                        if (!grey) onlyRSince = 0;
                        else if (!color && onlyRSince == 0) onlyRSince = now;
                        if (State.previewWanted && now - lastPreview > 1000) {
                            lastPreview = now;
                            State.spotPreview = preview(img, spot, c.flip);
                        }
                    } finally {
                        img.close();
                    }
                }

                if (!color) {
                    // (a screen that stands still sends no new pictures, so one is enough after a while)
                    if (!armed && gone > 0 && now - goneAt >= (gone >= GONE_PICTURES ? GONE_MS : 250)) {
                        State.log((revive ? "Revive gone +" : "Color gone +") + (goneAt - seenAt)
                                + " ms after it showed \u00B7 now " + hex(goneColor) + " \u00B7 " + taps
                                + (taps == 1 ? " tap" : " taps") + (cuts > 0 ? ", " + cuts + " cut off" : ""));
                        armed = true;
                        lastTapCut = revive = false;
                        State.setReviveShowing(false);
                        taps = cuts = 0;
                    }
                    if (armed) {
                        boolean wrong = onlyRSince != 0 && now - onlyRSince >= 3000;
                        State.enterPhase = wrong ? State.E_R_WRONG : State.E_LOOKING;
                        if (wrong && !onlyRLogged) {
                            onlyRLogged = true;
                            State.log("R sees its grey without Revive, so it is on something else, or its color is wrong");
                        }
                    }
                } else if (revive) {
                    State.enterPhase = State.E_REVIVE;
                } else if (!(armed && fading && now - fadingSince < FADE_MAX_MS)) {
                    boolean stuck = useless >= STUCK_TAPS;
                    long wait = lastTapCut ? Math.min(c.retryMs, CUT_RETRY_MS) : stuck ? Math.max(c.retryMs, STUCK_RETRY_MS) : c.retryMs;
                    if (armed || (now - tapAt >= wait && fresh >= FRESH_PICTURES)) {
                        boolean first = armed;
                        if (first) seenAt = fadingSince != 0 ? fadingSince : now;
                        fadingSince = 0;
                        TapService service = TapService.instance;
                        TouchEngine.EnterTap t = service == null ? null : service.touch.tapEnter(c.spot[0], c.spot[1], c.tapMs);
                        boolean ok = t != null && t.ok;
                        if (ok) {
                            taps++;
                            useless++;
                            State.enterTaps++;
                        } else {
                            cuts++;
                        }
                        String line = first ? "Color seen (" + State.spotPct + "%)" : "Color still there, tapped again";
                        String note = "";
                        if (first) {
                            long mine = service == null ? 0 : service.touch.touchBetween(now - 1000, now);
                            if (mine > 0) note = " \u00B7 you touched the screen " + (now - mine) + " ms before";
                        } else if (service != null && !lastTapCut) {
                            boolean mine = service.touch.touchBetween(tapFrom - 30, tapTo + 30) > 0;
                            // (while Tap is on, your finger can't always be told from the app's, so then nothing is claimed)
                            note = mine ? " \u00B7 your finger landed during the last tap"
                                    : State.tapOn ? "" : " \u00B7 no finger of yours during the last tap";
                        }
                        if (t != null && t.sentAt > 0) {
                            tapFrom = t.sentAt;
                            tapTo = t.doneAt;
                            line += " \u00B7 tap sent +" + (t.sentAt - seenAt) + " ms, done +" + (t.doneAt - seenAt) + " ms";
                        }
                        if (!ok) line += " (cut off)";
                        if (first && lagMs >= 0) line += " \u00B7 picture " + lagMs + " ms old";
                        if (first && fps > 0) line += " \u00B7 " + fps + " fps";
                        if (!stuck) State.log(line + note);
                        if (ok && useless == STUCK_TAPS) {
                            State.log("The color never goes away: E is probably not on the button, or the wrong color was picked");
                        }
                        armed = false;
                        lastTapCut = !ok;
                        fresh = gone = 0;
                        tapAt = State.now();
                        State.enterPhase = useless >= STUCK_TAPS ? State.E_STUCK : State.E_TAPPED;
                    }
                }
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                CrashLog.note(this, "watch spot", e);
                try { Thread.sleep(500); } catch (InterruptedException ie) { break; }
            }
            if (!watching) continue;
            try {
                // at least checkMs between two looks, then look as soon as there is a new picture
                long wait = c.checkMs - (State.now() - start);
                if (wait > 0) Thread.sleep(wait);
                waitFrame(250);
            } catch (InterruptedException e) {
                break;
            }
        }
    }
}
