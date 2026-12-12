package com.bunkerhelper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Pencocokan teks hasil OCR (huruf besar/kecil & tanda baca diabaikan, toleran salah baca kecil). */
public final class Matcher {
    private Matcher() { }

    public static String norm(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (char c : s.toLowerCase(Locale.ROOT).toCharArray()) {
            if (Character.isLetterOrDigit(c)) sb.append(c);
        }
        return sb.toString();
    }

    /** "enter bunker|exit bunker" -> ["enterbunker", "exitbunker"] */
    public static String[] parse(String text) {
        List<String> out = new ArrayList<>();
        if (text != null) {
            for (String part : text.split("\\|")) {
                String n = norm(part);
                if (!n.isEmpty()) out.add(n);
            }
        }
        return out.toArray(new String[0]);
    }

    /**
     * Toleransi salah baca hanya untuk tulisan panjang (>= 8 huruf). Untuk tulisan pendek seperti
     * "back in", toleransi 1 huruf membuat kata biasa ikut cocok ("attacking", "tracking", "packing").
     */
    private static final int FUZZY_MIN = 8;

    /** t sudah dinormalisasi. */
    public static boolean match(String t, String[] targets) {
        for (String a : targets) {
            if (t.contains(a)) return true;
            if (a.length() >= FUZZY_MIN) {
                int tol = Math.max(1, a.length() / 8);
                for (int i = 0; i + a.length() <= t.length(); i++) {
                    int miss = 0;
                    for (int j = 0; j < a.length() && miss <= tol; j++) {
                        if (t.charAt(i + j) != a.charAt(j)) miss++;
                    }
                    if (miss <= tol) return true;
                }
            }
        }
        return false;
    }
}
