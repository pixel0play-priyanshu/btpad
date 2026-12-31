package com.priyanshu.btpad;

/**
 * Single source of truth for gestures: the cheat-sheet overlay and the
 * trackpad HUD badges both read from this table, so they can never
 * disagree. Pattern: Linkpad gesture HUD/cheat sheet (MIT, pattern).
 */
final class GestureTable {
    static final class Gesture {
        final String badge;    // HUD badge text (short, mono)
        final String how;      // cheat-sheet: the physical gesture
        final String action;   // cheat-sheet: what it does
        Gesture(String badge, String how, String action) {
            this.badge = badge; this.how = how; this.action = action;
        }
    }

    static final Gesture TAP = new Gesture("TAP",
        "Tap", "Left click");
    static final Gesture DOUBLE_TAP = new Gesture("TAP ×2",
        "Double-tap", "Double click / open");
    static final Gesture DRAG = new Gesture("DRAG",
        "Tap, touch again, move", "Drag (tap-and-a-half)");
    static final Gesture RIGHT = new Gesture("RIGHT",
        "Two-finger tap", "Right click");
    static final Gesture SCROLL = new Gesture("SCROLL",
        "Two-finger drag", "Scroll — touchscreen direction, vertical & horizontal, axis-locked");
    static final Gesture PINCH = new Gesture("ZOOM",
        "Two-finger pinch", "Zoom — Ctrl+wheel (Android/Windows) / Cmd+= − (iPhone, some apps)");
    static final Gesture EDGE = new Gesture("EDGE",
        "One finger on right edge strip, drag", "Vertical scroll strip");
    static final Gesture EDGE_H = new Gesture("EDGE H",
        "One finger on bottom edge strip, drag", "Horizontal scroll strip");
    static final Gesture HOLD_SLIDE = new Gesture("HOLD+SLIDE",
        "Hold one finger still, slide the other",
        "Drag with button held, like holding a mouse button");
    static final Gesture THREE_SWIPE = new Gesture("3F SWIPE",
        "Three-finger swipe", "Home / app switcher (or Back/Fwd — Settings)");
    static final Gesture THREE_TAP = new Gesture("3F TAP",
        "Three-finger tap", "Play / pause");

    static final Gesture[] ALL = {
        TAP, DOUBLE_TAP, DRAG, RIGHT, SCROLL, PINCH, EDGE, EDGE_H, HOLD_SLIDE,
        THREE_SWIPE, THREE_TAP
    };

    private GestureTable() {}
}
