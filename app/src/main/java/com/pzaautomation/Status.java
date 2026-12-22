package com.pzaautomation;

import android.content.SharedPreferences;

/** One feature's state in words: a short text for the panel cards and a longer one for the app screen. */
final class Status {
    static final int OFF = 0, ON = 1, WAIT = 2;

    /** OFF = grey, ON = green, WAIT = orange (turned on, but it can't work right now). */
    final int level;
    final String brief, full;

    private Status(int level, String brief, String full) {
        this.level = level;
        this.brief = brief;
        this.full = full;
    }

    private static String points(int n, String kind) {
        return n + " " + kind + (n == 1 ? " point" : " points");
    }

    static Status hold(SharedPreferences sp) {
        int n = Prefs.points(sp, Prefs.HOLD).size();
        if (!State.holdOn) {
            return n > 0 ? new Status(OFF, "Holds your skill", "Off \u00B7 " + points(n, "hold") + " set")
                    : new Status(OFF, "Set position first", "Off \u00B7 no hold point set");
        }
        if (n == 0) return new Status(WAIT, "No hold point", "Needs a hold point (Set positions)");
        if (State.inside && !sp.getBoolean(Prefs.HOLD_INSIDE, true)) {
            return new Status(WAIT, "Let go inside", "Let go while you are inside the bunker");
        }
        if (State.now() < State.pausedUntil) return new Status(WAIT, "Paused, back soon", "Paused by a touch, pressing again soon");
        if (State.holdTrouble) return new Status(WAIT, "Keeps being cut", "Android keeps cutting it. Try Long press mode in Advanced");
        return new Status(ON, "Holding " + n + (n == 1 ? " point" : " points"), "Holding " + points(n, "hold"));
    }

    static Status walk(SharedPreferences sp) {
        boolean set = Prefs.walk(sp) != null;
        if (!State.walkOn) {
            return set ? new Status(OFF, "Walks one way", "Off \u00B7 joystick set")
                    : new Status(OFF, "Set position first", "Off \u00B7 joystick not set");
        }
        if (!set) return new Status(WAIT, "Joystick not set", "Needs the joystick position (Set positions)");
        if (State.now() < State.pausedUntil) return new Status(WAIT, "Paused, back soon", "Paused by a touch, pressing again soon");
        if (State.holdTrouble) return new Status(WAIT, "Keeps being cut", "Android keeps cutting it. Try Long press mode in Advanced");
        return new Status(ON, "Walking", "Walking");
    }

    static Status enter(SharedPreferences sp) {
        if (!State.enterOn) {
            if (sp.getInt(Prefs.BOX_W, 0) < 10) return new Status(OFF, "Set position first", "Off \u00B7 yellow box not set");
            if (!Prefs.hasRef(sp, Prefs.REF_ENTER)) return new Status(OFF, "Save sample first", "Off \u00B7 no Enter sample saved");
            return new Status(OFF, "Gets you inside", "Off \u00B7 ready");
        }
        if (!State.capturing) return new Status(WAIT, "Allow capture", "Waiting for you to allow screen capture");
        String taps = " \u00B7 " + State.enterTaps + (State.enterTaps == 1 ? " tap" : " taps");
        switch (State.enterPhase) {
            case State.E_NO_BOX:
                return new Status(WAIT, "Set yellow box", "Yellow box not set for this screen direction");
            case State.E_NO_SAMPLE:
                return new Status(WAIT, "No Enter sample", "Needs an Enter sample (Set positions)");
            case State.E_TAPPED:
                return new Status(ON, "Tapped" + taps, "Tapped Enter" + taps);
            case State.E_RETRY:
                return new Status(ON, "Retrying" + taps, "Same button still there, tapping again soon" + taps);
            case State.E_INSIDE:
                return new Status(ON, "Inside" + taps, "Inside the bunker" + taps);
            case State.E_OTHER:
                return new Status(ON, "Not Enter: " + Math.max(0, State.matchEnter) + "%",
                        "Green button that isn't Enter (" + Math.max(0, State.matchEnter) + "% match), skipped");
            default:
                return new Status(ON, "Looking" + taps, "Looking for the Enter button" + taps);
        }
    }

    static Status tap(SharedPreferences sp) {
        int n = Prefs.points(sp, Prefs.TAP).size();
        if (!State.tapOn) {
            return n > 0 ? new Status(OFF, "Taps for you", "Off \u00B7 " + points(n, "tap") + " set")
                    : new Status(OFF, "Set position first", "Off \u00B7 no tap point set");
        }
        if (n == 0) return new Status(WAIT, "No tap point", "Needs a tap point (Set positions)");
        return new Status(ON, "Tapping \u00B7 " + State.tapCount, "Tapping " + points(n, "tap").replace(" tap ", " ")
                + " \u00B7 " + State.tapCount + " taps");
    }
}
