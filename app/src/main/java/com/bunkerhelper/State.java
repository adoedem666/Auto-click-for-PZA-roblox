package com.bunkerhelper;

/** Status bersama antara layar aplikasi, panel melayang, dan layanan latar belakang. */
public final class State {
    private State() { }

    /** true = AUTO BUNKER jalan (masuk & pasang bunker; tombol AUTO BUNKER di panel). */
    public static volatile boolean running = false;
    /** true = auto tap jalan (tombol AUTO TAP di panel, terpisah dari AUTO BUNKER). */
    public static volatile boolean autoRunning = false;
    /** true = rekam layar (OCR) aktif. */
    public static volatile boolean capturing = false;

    public static volatile String status = "";
    /** Status singkat per fitur (untuk panel). */
    public static volatile String s1 = "";
    public static volatile String s2 = "";
    public static volatile String lastText = "";

    public static volatile int r1Count = 0;
    public static volatile int r2Count = 0;
    public static volatile int autoCount = 0;
    /** Ketukan yang terpotong (misalnya karena jari menyentuh layar bersamaan) lalu "dilepas" ulang. */
    public static volatile int cutCount = 0;

    /** Kapan terakhir tulisan "mati" terlihat (SystemClock.uptimeMillis). */
    public static volatile long deathSeenAt = -100000000L;
    public static volatile String deathStatus = "";

    /** Info teknis untuk dicek di aplikasi (orientasi, persen hijau, dll). */
    public static volatile String info = "";
    /** Salinan gambar yang terakhir dibaca OCR (untuk dicek di aplikasi). */
    public static volatile android.graphics.Bitmap debugBitmap = null;
}
