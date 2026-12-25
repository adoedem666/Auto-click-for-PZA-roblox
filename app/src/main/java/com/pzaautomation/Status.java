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

    private static Status revive() {
        return new Status(WAIT, "Waits for Revive", "Waits until the Revive screen is gone");
    }

    static Status hold(SharedPreferences sp) {
        int n = Prefs.points(sp, Prefs.HOLD).size();
        if (!State.holdOn) {
            return n > 0 ? new Status(OFF, "Holds your skill", "Off \u00B7 " + points(n, "hold") + " set")
                    : new Status(OFF, "Set position first", "Off \u00B7 no hold point set");
        }
        if (n == 0) return new Status(WAIT, "No hold point", "Needs a hold point (Set positions)");
        if (State.reviveShowing) return revive();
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
        if (State.reviveShowing) return revive();
        if (State.now() < State.pausedUntil) return new Status(WAIT, "Paused, back soon", "Paused by a touch, pressing again soon");
        if (State.holdTrouble) return new Status(WAIT, "Keeps being cut", "Android keeps cutting it. Try Long press mode in Advanced");
        return new Status(ON, "Walking", "Walking");
    }

    static Status enter(SharedPreferences sp) {
        if (!State.enterOn) {
            if (Prefs.enterSpot(sp) == null) return new Status(OFF, "Set position first", "Off \u00B7 E not placed");
            if (Prefs.enterColor(sp) < 0) return new Status(OFF, "Pick color first", "Off \u00B7 no color picked");
            return new Status(OFF, "Gets you inside", "Off \u00B7 ready");
        }
        if (!State.capturing) return new Status(WAIT, "Allow capture", "Waiting for you to allow screen capture");
        String taps = " \u00B7 " + State.enterTaps + (State.enterTaps == 1 ? " tap" : " taps");
        switch (State.enterPhase) {
            case State.E_NO_SPOT:
                return new Status(WAIT, "Place E again", "E isn't placed for this screen direction (Set positions)");
            case State.E_NO_COLOR:
                return new Status(WAIT, "No color picked", "Needs a color: Set positions > Pick color");
            case State.E_NO_R:
                return new Status(WAIT, "Place R again", "R isn't placed for this screen direction (Set positions)");
            case State.E_REVIVE:
                return new Status(ON, "Revive, no tap", "Revive is showing, so nothing is tapped. If it is Enter Bunker, R has the wrong color");
            case State.E_R_WRONG:
                return new Status(WAIT, "Check R", "R sees its grey without Revive. Move it or pick its color again (Set positions)");
            case State.E_TAPPED:
                return new Status(ON, "Tapped" + taps, "Tapped, waiting until the color is gone" + taps);
            case State.E_STUCK:
                return new Status(WAIT, "Color never goes", "The color never goes away. Move E or pick the color again");
            default:
                return new Status(ON, "Looking" + taps, "Looking for the color" + taps);
        }
    }

    static Status tap(SharedPreferences sp) {
        int n = Prefs.points(sp, Prefs.TAP).size();
        if (!State.tapOn) {
            return n > 0 ? new Status(OFF, "Taps for you", "Off \u00B7 " + points(n, "tap") + " set")
                    : new Status(OFF, "Set position first", "Off \u00B7 no tap point set");
        }
        if (n == 0) return new Status(WAIT, "No tap point", "Needs a tap point (Set positions)");
        if (State.reviveShowing) return revive();
        return new Status(ON, "Tapping \u00B7 " + State.tapCount, "Tapping " + points(n, "tap").replace(" tap ", " ")
                + " \u00B7 " + State.tapCount + " taps");
    }
}
