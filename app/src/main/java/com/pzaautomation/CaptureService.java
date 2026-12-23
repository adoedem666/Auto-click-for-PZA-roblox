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

/**
 * Watches the yellow box through a small screen capture and has Enter Bunker tapped.
 *
 * It doesn't read text. A button is recognised by its BRIGHT GREEN colour (dull green zombies don't count), then the
 * pattern of the text inside is compared with the samples the user saved, so Revive isn't mistaken for Enter.
 * Red in the box = the Exit Bunker button = inside.
 *
 * Enter shows up      -> tap at once.
 * Still the same one  -> tap again after "Retry after".
 * Red, then Enter     -> the old bunker broke and this is a new one: tap at once, no waiting.
 */
public class CaptureService extends Service {

    public static final String EXTRA_CODE = "code";
    public static final String EXTRA_DATA = "data";
    public static final String ACTION_STOP = "com.pzaautomation.STOP";
    private static final String CHANNEL = "capture";
    /** Longest side of the capture. Colours need no detail, and small is light. */
    private static final int MAX_SIDE = 640;
    /** An Enter tap that was CUT OFF (usually by your own moving finger) is repeated after this, not after "Retry after". */
    private static final int CUT_RETRY_MS = 100;
    /** Tap the same button again only after this many NEW pictures that still show it. */
    private static final int FRESH_FRAMES = 2;
    /** This many pictures in a row with the red Exit button prove that the last tap got you inside. */
    private static final int EXIT_FRAMES = 2;

    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private VirtualDisplay vd;
    private ImageReader reader;
    private Thread engine;
    private volatile boolean alive = false;
    private int realW, realH, capW, capH, dpi;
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
        State.capturing = true;
        State.log("Screen capture on");
        engine = new Thread(this::engineLoop, "enter-bunker");
        engine.start();
        return START_NOT_STICKY;
    }

    private void startAsForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Screen capture", NotificationManager.IMPORTANCE_LOW));
        PendingIntent piPanel = PendingIntent.getActivity(this, 1,
                new Intent(this, LaunchActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent piStop = PendingIntent.getService(this, 2,
                new Intent(this, CaptureService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Icon ic = Icon.createWithResource(this, android.R.drawable.ic_menu_view);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setContentTitle("PZAautomation is watching for Enter Bunker")
                .setContentText("Tap to show the panel")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true)
                .setContentIntent(piPanel)
                .addAction(new Notification.Action.Builder(ic, "Show panel", piPanel).build())
                .addAction(new Notification.Action.Builder(ic, "Stop everything", piStop).build())
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(1, n);
        }
    }

    @Override
    public void onDestroy() {
        boolean was = State.capturing;
        boolean enter = State.enterOn;
        alive = false;
        State.capturing = false;
        State.inside = false;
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
        int checkMs, minPct, minMatch, retryMs, tapMs;
        boolean flip;
        byte[] refEnter, refRevive;
        int boxX, boxY, boxW, boxH, boxSW, boxSH;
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
        c.minPct = Math.max(1, sp.getInt(Prefs.GREEN_PCT, Prefs.D_GREEN_PCT));
        c.minMatch = sp.getInt(Prefs.MIN_MATCH, Prefs.D_MIN_MATCH);
        c.retryMs = Math.max(50, sp.getInt(Prefs.RETRY_MS, Prefs.D_RETRY_MS));
        c.tapMs = Math.max(1, sp.getInt(Prefs.TAP_MS, Prefs.D_TAP_MS));
        c.flip = sp.getBoolean(Prefs.FLIP, false);
        c.refEnter = Prefs.decode(sp.getString(Prefs.REF_ENTER, null));
        c.refRevive = Prefs.decode(sp.getString(Prefs.REF_REVIVE, null));
        c.boxX = sp.getInt(Prefs.BOX_X, 0);
        c.boxY = sp.getInt(Prefs.BOX_Y, 0);
        c.boxW = sp.getInt(Prefs.BOX_W, 0);
        c.boxH = sp.getInt(Prefs.BOX_H, 0);
        c.boxSW = sp.getInt(Prefs.BOX_SW, -1);
        c.boxSH = sp.getInt(Prefs.BOX_SH, -1);
        cfg = c;
        return c;
    }

    // ------------------------------------------------------------------ what the yellow box shows

    private final Rect boxRect = new Rect(); // reused (engine thread only)

    /** The yellow box inside the capture, or null when it isn't set for this screen size and direction. */
    private Rect boxInCapture(Cfg c) {
        if (c.boxW < 10 || c.boxH < 10 || c.boxSW != realW || c.boxSH != realH) return null;
        float sx = (float) capW / realW, sy = (float) capH / realH;
        Rect r = boxRect;
        r.set(Math.round(c.boxX * sx), Math.round(c.boxY * sy),
                Math.round((c.boxX + c.boxW) * sx), Math.round((c.boxY + c.boxH) * sy));
        if (!r.intersect(0, 0, capW, capH) || r.width() < 4 || r.height() < 4) return null;
        return r;
    }

    // buffers, reused for every picture
    /** Real colours of the box, only filled when a preview picture is made. */
    private int[] pxBuf = new int[0];
    /** 1 = button green. */
    private byte[] greenMask = new byte[0];
    private byte[] rowBuf = new byte[0];
    private int[] colCnt = new int[0], rowCnt = new int[0];
    private final int[] cellTot = new int[Prefs.GRID_W * Prefs.GRID_H], cellNon = new int[Prefs.GRID_W * Prefs.GRID_H];
    // result of the last look
    private int greenPct, redPct;
    private boolean featOk;                       // a green button was found and its pattern is in feat
    private final byte[] feat = new byte[Prefs.GRID_W * Prefs.GRID_H];
    private float tapCx, tapCy;                   // where to tap (capture coordinates)

    /** Read only the box from the picture: how much green / red, then the shape of the button and its pattern. */
    private void scanBox(Image img, Rect c, boolean flip, boolean keepPx) {
        int w = img.getWidth(), h = img.getHeight();
        Image.Plane pl = img.getPlanes()[0];
        ByteBuffer buf = pl.getBuffer().duplicate();
        int rs = pl.getRowStride(), ps = pl.getPixelStride();
        int cw = c.width(), ch = c.height();
        if (keepPx && pxBuf.length < cw * ch) pxBuf = new int[cw * ch];
        if (greenMask.length < cw * ch) greenMask = new byte[cw * ch];
        if (rowBuf.length < cw * ps) rowBuf = new byte[cw * ps];
        if (colCnt.length < cw) colCnt = new int[cw];
        if (rowCnt.length < ch) rowCnt = new int[ch];
        final byte[] row = rowBuf, mask = greenMask;
        final int[] cols = colCnt;
        Arrays.fill(cols, 0, cw, 0);
        int rx0 = flip ? w - c.right : c.left;
        int green = 0, red = 0;
        for (int y = 0; y < ch; y++) {
            int ry = flip ? h - 1 - (c.top + y) : c.top + y;
            buf.position(ry * rs + rx0 * ps);
            buf.get(row, 0, cw * ps);
            int inRow = 0;
            for (int k = 0, o = 0; k < cw; k++, o += ps) {
                int r = row[o] & 0xFF, g = row[o + 1] & 0xFF, b = row[o + 2] & 0xFF;
                int x = flip ? cw - 1 - k : k;
                int i = y * cw + x;
                if (keepPx) pxBuf[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
                if (g >= 140 && g - r >= 60 && g - b >= 60) { // bright button green, not dull zombie green
                    mask[i] = 1;
                    cols[x]++;
                    inRow++;
                } else {
                    mask[i] = 0;
                    if (r >= 170 && g <= 80 && b <= 80) red++; // red of the Exit Bunker button
                }
            }
            rowCnt[y] = inRow;
            green += inRow;
        }
        int total = Math.max(1, cw * ch);
        greenPct = green * 100 / total;
        redPct = red * 100 / total;
        featOk = green > 0 && buttonPattern(c, cw, ch);
    }

    /**
     * Find the edges of the green button (columns / rows with enough green, so loose green spots are ignored), then
     * divide it into GRID_W x GRID_H cells: each holds how much of it is NOT green (the text). Because it follows the
     * button's edges, the pattern stays the same when the yellow box is moved or resized.
     */
    private boolean buttonPattern(Rect c, int cw, int ch) {
        int maxC = 0, maxR = 0;
        for (int x = 0; x < cw; x++) maxC = Math.max(maxC, colCnt[x]);
        for (int y = 0; y < ch; y++) maxR = Math.max(maxR, rowCnt[y]);
        int tc = Math.max(1, maxC / 4), tr = Math.max(1, maxR / 4);
        int x0 = 0, x1 = cw - 1, y0 = 0, y1 = ch - 1;
        while (x0 < cw && colCnt[x0] < tc) x0++;
        while (x1 > x0 && colCnt[x1] < tc) x1--;
        while (y0 < ch && rowCnt[y0] < tr) y0++;
        while (y1 > y0 && rowCnt[y1] < tr) y1--;
        int bw = x1 - x0 + 1, bh = y1 - y0 + 1;
        if (x0 >= cw || y0 >= ch || bw < 12 || bh < 5) return false;

        final int GW = Prefs.GRID_W, GH = Prefs.GRID_H;
        int[] tot = cellTot, non = cellNon;
        Arrays.fill(tot, 0);
        Arrays.fill(non, 0);
        byte[] mask = greenMask;
        for (int y = y0; y <= y1; y++) {
            int row = (y - y0) * GH / bh * GW, base = y * cw;
            for (int x = x0; x <= x1; x++) {
                int cell = row + (x - x0) * GW / bw;
                tot[cell]++;
                if (mask[base + x] == 0) non[cell]++;
            }
        }
        for (int i = 0; i < feat.length; i++) {
            feat[i] = (byte) (tot[i] == 0 ? 0 : Math.min(255, non[i] * 255 / tot[i]));
        }
        // tap the left part, not the middle: the touch mark then doesn't cover the text
        tapCx = c.left + x0 + bw * 0.15f;
        tapCy = c.top + y0 + bh / 2f;
        return true;
    }

    // ------------------------------------------------------------------ saving a sample

    /** 1 = save the Enter sample, 2 = save the Revive sample. Done by the engine thread. */
    public static volatile int sampleReq = 0;
    /** A sample is being taken right now. */
    public static volatile boolean sampleBusy = false;

    private void takeSample(int which) throws InterruptedException {
        String name = which == 1 ? "Enter" : "Revive";
        Cfg c = cfg();
        setPaused(false);
        checkSize();
        Rect box = boxInCapture(c);
        if (box == null) {
            toast("Place the yellow box first (Set positions).");
            return;
        }
        Image old = acquire();
        if (old != null) old.close();
        Image img = null;
        long until = State.now() + 1500;
        while (State.now() < until && (img = acquire()) == null) Thread.sleep(30);
        if (img == null) {
            toast("No new picture from the screen yet. Try again.");
            return;
        }
        try {
            scanBox(img, box, c.flip, false);
        } finally {
            img.close();
        }
        if (greenPct < c.minPct || !featOk) {
            toast("No green button found in the yellow box (" + greenPct + "% green). Save while the " + name
                    + " button is showing inside the box.");
            return;
        }
        int sim = Prefs.similarity(feat, which == 1 ? c.refRevive : c.refEnter);
        Prefs.get(this).edit().putString(which == 1 ? Prefs.REF_ENTER : Prefs.REF_REVIVE, Prefs.encode(feat)).apply();
        String other = which == 1 ? "Revive" : "Enter";
        String msg = name + " sample saved.";
        if (sim >= 90) {
            msg += " But it looks almost the same as your " + other + " sample (" + sim
                    + "%). One of them was probably saved from the wrong button: save it again.";
        } else if (sim >= 0) {
            msg += " It looks different from your " + other + " sample, as it should (" + sim + "% alike).";
        }
        State.log(name + " sample saved");
        toast(msg);
    }

    // ------------------------------------------------------------------ the engine

    private void engineLoop() {
        boolean visible = false;          // the last picture shows Enter Bunker
        boolean tapped = false;           // this same button was tapped already
        boolean otherLogged = false;
        boolean lastTapCut = false;       // the last tap was cut off, so it may be repeated quickly
        boolean newBunker = true;         // no waiting: nothing tapped yet, or the red Exit button was seen since
        int redInRow = 0, freshSinceTap = 0;
        long lastTapAt = 0, lastPreview = 0;
        // for the log: when this bunker's button was first and last seen, taps on it, pictures per second, picture age
        long seenAt = 0, backAt = 0, lastSeenAt = 0, frameAt = 0, fpsFrom = State.now();
        boolean wasVisible = false;
        int taps = 0, cuts = 0, fpsCount = 0, fps = 0, lagMs = -1;

        while (alive) {
            long start = State.now();
            int gen = State.wakeGen(); // read before looking at the switches (see State.idle)
            Cfg c = cfg();
            boolean watching = false;
            try {
                int req = sampleReq;
                if (req != 0) {
                    sampleBusy = true; // set before sampleReq is cleared, so it never looks finished too early
                    sampleReq = 0;
                    try {
                        takeSample(req);
                    } finally {
                        sampleBusy = false;
                    }
                    continue;
                }
                if (!State.enterOn) {
                    setPaused(true);
                    State.inside = false;
                    State.isEnter = false;
                    visible = tapped = wasVisible = false;
                    newBunker = true;
                    seenAt = 0;
                    taps = cuts = redInRow = 0;
                    State.idle(gen, 5000); // until Enter is turned on or a sample is wanted
                    continue;
                }
                setPaused(false);
                checkSize();
                Rect box = boxInCapture(c);
                if (box == null || c.refEnter == null) {
                    State.enterPhase = box == null ? State.E_NO_BOX : State.E_NO_SAMPLE;
                    State.idle(gen, 300);
                    continue;
                }

                watching = true;
                Image img = acquire();
                if (img != null) {
                    long now = State.now();
                    frameAt = now;
                    long ts = img.getTimestamp();
                    long lag = ts > 0 ? (System.nanoTime() - ts) / 1_000_000L : -1;
                    lagMs = lag >= 0 && lag < 5000 ? (int) lag : -1;
                    fpsCount++;
                    if (now - fpsFrom >= 1000) {
                        fps = (int) (fpsCount * 1000L / (now - fpsFrom));
                        fpsCount = 0;
                        fpsFrom = now;
                    }
                    boolean preview = State.previewWanted && now - lastPreview > 1000;
                    try {
                        scanBox(img, box, c.flip, preview);
                    } finally {
                        img.close();
                    }
                    boolean green = greenPct >= c.minPct && featOk;
                    int mE = green ? Prefs.similarity(feat, c.refEnter) : -1;
                    int mR = green && c.refRevive != null ? Prefs.similarity(feat, c.refRevive) : -1;
                    // Enter Bunker = enough like the Enter sample, and more like it than like the Revive sample
                    visible = green && mE >= c.minMatch && mE > mR;
                    boolean inside = greenPct < c.minPct && redPct >= c.minPct;
                    State.greenPct = greenPct;
                    State.redPct = redPct;
                    State.matchEnter = mE;
                    State.matchRevive = mR;
                    State.isEnter = visible;
                    State.inside = inside;
                    redInRow = inside ? redInRow + 1 : 0;
                    if (redInRow >= EXIT_FRAMES) newBunker = true;
                    if (visible && tapped) freshSinceTap++;
                    if (green && !visible) {
                        if (!otherLogged) State.log("Green button that isn't Enter, skipped (" + mE + "% match)");
                        otherLogged = true;
                    } else if (!green) {
                        otherLogged = false;
                    }
                    if (!visible) State.enterPhase = green ? State.E_OTHER : inside ? State.E_INSIDE : State.E_LOOKING;
                    if (preview) {
                        lastPreview = now;
                        int cw = box.width(), ch = box.height();
                        State.boxPreview = Bitmap.createBitmap(pxBuf, 0, cw, cw, ch, Bitmap.Config.ARGB_8888);
                    }
                }

                if (visible && !wasVisible) backAt = frameAt; // it (re)appeared in this picture
                wasVisible = visible;
                if (!visible) {
                    tapped = false;
                    freshSinceTap = 0;
                    // The button also disappears for a moment while it is pressed (darker), so this bunker is only
                    // finished when the red Exit button shows, or when nothing came back for a while.
                    boolean gotIn = redInRow >= EXIT_FRAMES;
                    if (seenAt != 0 && (gotIn || State.now() - lastSeenAt > 1500)) {
                        if (taps + cuts > 0) {
                            State.log((gotIn ? "Inside the bunker +" + (frameAt - seenAt) + " ms after Enter showed"
                                    : "Enter disappeared, but no Exit button showed") + " \u00B7 " + taps
                                    + (taps == 1 ? " tap" : " taps") + (cuts > 0 ? ", " + cuts + " cut off" : ""));
                        }
                        seenAt = 0;
                        taps = cuts = 0;
                    }
                } else {
                    if (seenAt == 0) seenAt = frameAt;
                    lastSeenAt = frameAt;
                    // Roblox darkens a pressed button and shows it green again before it turns into Exit, so tapping the
                    // SAME bunker again too soon would hit Exit. Hence the wait, unless this is a new bunker.
                    int wait = lastTapCut ? Math.min(c.retryMs, CUT_RETRY_MS) : c.retryMs;
                    boolean ready = newBunker || State.now() - lastTapAt >= wait;
                    if (ready && (!tapped || freshSinceTap >= FRESH_FRAMES)) {
                        int x = Math.round(tapCx * realW / capW), y = Math.round(tapCy * realH / capH);
                        TapService service = TapService.instance;
                        // Still the same button after a complete tap: maybe the game is just slow, but maybe the tap didn't
                        // reach it. So don't rely on the fingers that are down.
                        boolean noEffect = tapped && !lastTapCut;
                        TouchEngine.EnterTap t = service == null ? null : service.touch.tapEnter(x, y, c.tapMs, noEffect);
                        boolean ok = t != null && t.ok, first = taps + cuts == 0;
                        if (ok) {
                            taps++;
                            State.enterTaps++;
                        } else {
                            cuts++;
                        }
                        String line = first ? "Enter seen (" + State.matchEnter + "% match)"
                                : tapped ? "Enter still there, tapped again" : "Enter came back, tapped";
                        if (t != null && t.sentAt > 0) {
                            long from = tapped ? seenAt : backAt;
                            line += " \u00B7 tap sent +" + (t.sentAt - from) + " ms, done +" + (t.doneAt - from) + " ms";
                        }
                        if (!ok) line += " (cut off)";
                        if (first && lagMs >= 0) line += " \u00B7 picture " + lagMs + " ms old";
                        if (first && fps > 0) line += " \u00B7 " + fps + " fps";
                        State.log(line);
                        lastTapCut = !ok;
                        tapped = true;
                        newBunker = false;
                        redInRow = 0;
                        lastTapAt = State.now();
                        freshSinceTap = 0;
                        State.enterPhase = State.E_TAPPED;
                    } else if (tapped && !ready) {
                        State.enterPhase = State.E_RETRY;
                    }
                }
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                CrashLog.note(this, "watch box", e);
                if (e instanceof OutOfMemoryError) pxBuf = new int[0];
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
