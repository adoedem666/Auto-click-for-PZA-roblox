package com.bunkerhelper;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.PrintWriter;
import java.io.StringWriter;

/**
 * Mencatat error / crash supaya bisa dilihat di aplikasi (Lanjutan > Catatan error) dan dikirim untuk diperbaiki.
 */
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
                SharedPreferences sp = Prefs.app(app);
                sp.edit()
                        .putString(LAST_CRASH, "Thread: " + t.getName() + "\n" + trace(e))
                        .putLong(LAST_CRASH_AT, System.currentTimeMillis())
                        .commit();
            } catch (Throwable ignored) { }
            if (prev != null) prev.uncaughtException(t, e);
        });
    }

    /** Catat error yang tertangkap (aplikasi tetap jalan). */
    public static void note(Context c, String where, Throwable e) {
        try {
            Prefs.app(c).edit().putString(LAST_ERROR, where + ": " + trace(e)).apply();
        } catch (Throwable ignored) { }
    }

    public static void clear(Context c) {
        Prefs.app(c).edit().remove(LAST_CRASH).remove(LAST_CRASH_AT).remove(LAST_ERROR).apply();
    }

    public static String trace(Throwable e) {
        StringWriter sw = new StringWriter();
        e.printStackTrace(new PrintWriter(sw));
        String s = sw.toString();
        return s.length() > 3000 ? s.substring(0, 3000) : s;
    }
}
