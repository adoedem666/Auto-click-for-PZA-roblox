package com.pzaautomation;

import android.content.Context;
import android.os.SystemClock;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Remembers errors and crashes, so they can be copied from the app and sent along. */
public final class CrashLog {
    private CrashLog() { }

    public static final String LAST_CRASH = "last_crash";
    public static final String LAST_CRASH_AT = "last_crash_at";
    public static final String LAST_ERROR = "last_error";

    private static boolean installed = false;

    public static synchronized void install(Context c) {
        if (installed) return;
        installed = true;
        final Context app = c.getApplicationContext();
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                Prefs.get(app).edit()
                        .putString(LAST_CRASH, "Thread: " + t.getName() + "\n" + trace(e))
                        .putLong(LAST_CRASH_AT, System.currentTimeMillis())
                        .commit();
            } catch (Throwable ignored) { }
            if (prev != null) prev.uncaughtException(t, e);
        });
    }

    private static final long NOTE_EVERY_MS = 10_000;
    private static final Map<String, Long> LAST_NOTE = new ConcurrentHashMap<>();

    /** Remember an error. The same place at most once every 10 seconds: every note writes the settings file. */
    public static void note(Context c, String where, Throwable e) {
        long now = SystemClock.uptimeMillis();
        Long last = LAST_NOTE.get(where);
        if (last != null && now - last < NOTE_EVERY_MS) return;
        LAST_NOTE.put(where, now);
        try {
            Prefs.get(c).edit().putString(LAST_ERROR, where + ": " + trace(e)).apply();
        } catch (Throwable ignored) { }
    }

    public static void clear(Context c) {
        Prefs.get(c).edit().remove(LAST_CRASH).remove(LAST_CRASH_AT).remove(LAST_ERROR).apply();
    }

    public static String trace(Throwable e) {
        StringWriter sw = new StringWriter();
        e.printStackTrace(new PrintWriter(sw));
        String s = sw.toString();
        return s.length() > 3000 ? s.substring(0, 3000) : s;
    }
}
