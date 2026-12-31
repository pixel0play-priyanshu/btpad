package com.priyanshu.btpad;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHidDevice;
import android.os.Handler;
import android.os.Looper;

/**
 * Single exit point for HID reports. Adapted from Claude's HidOut, but bound to
 * BTPad's FROZEN descriptor (see Descriptor.java; v3.1 shape, hash-pinned):
 *   Report 1 mouse    5 bytes {buttons(5), dx, dy, wheel, pan}
 *   Report 2 keyboard 8 bytes {mods, reserved, 6 usages} + LED output
 *   Report 3 consumer 2 bytes {usage16 LE}
 * Call from the main thread only.
 */
@SuppressLint("MissingPermission")
public class HidOut {
    // Mouse button masks (descriptor declares buttons 1..5)
    public static final int BTN_LEFT = 1, BTN_RIGHT = 2, BTN_MIDDLE = 4,
            BTN_BACK = 8, BTN_FORWARD = 16;
    static final int MOD_SHIFT = 0x02;

    public BluetoothHidDevice hid;
    public BluetoothDevice host;

    private int buttons;
    private final Handler handler = new Handler(Looper.getMainLooper());

    // Last reports sent, for onGetReport replies.
    private byte[] lastMouse = new byte[5];
    private byte[] lastKeys = new byte[8];
    private byte[] lastConsumer = new byte[2];

    // Modifier-first settle: when new modifier bits appear together with keys,
    // send modifiers alone first and the full report 12ms later, so hosts that
    // sample modifiers on key-down (iOS included) never miss the chord.
    static final long MOD_SETTLE_MS = 12;
    private int lastMods = 0;
    private Runnable pendingKeys;
    private byte[] pendingReport;

    private boolean dirty = false;  // non-zero state sent since last zeroing

    // Report coalescing (v3.3): pointer/scroll deltas accumulate and flush
    // every COALESCE_MS; button/key/consumer transitions are NEVER delayed
    // or dropped — they flush pending motion first, then send immediately.
    static final long COALESCE_MS = 12;
    private int pendDx, pendDy, pendWheel, pendPan;
    private boolean flushScheduled = false;
    private final Runnable flushTask = () -> { flushScheduled = false; flushMotion(); };

    private void flushMotion() {
        if (pendDx == 0 && pendDy == 0 && pendWheel == 0 && pendPan == 0) return;
        int dx = clamp(pendDx), dy = clamp(pendDy);
        int wh = clamp(pendWheel), pa = clamp(pendPan);
        pendDx -= dx; pendDy -= dy; pendWheel -= wh; pendPan -= pa;
        send(1, new byte[]{(byte) buttons, (byte) dx, (byte) dy, (byte) wh, (byte) pa});
        if (pendDx != 0 || pendDy != 0 || pendWheel != 0 || pendPan != 0)
            scheduleFlush();  // residual beyond +-127 rides the next window
    }
    private void scheduleFlush() {
        if (!flushScheduled) { flushScheduled = true; handler.postDelayed(flushTask, COALESCE_MS); }
    }
    private void flushNow() {
        handler.removeCallbacks(flushTask); flushScheduled = false; flushMotion();
    }

    private void send(int id, byte[] data) {
        for (byte b : data) if (b != 0) { dirty = true; break; }
        if (id == 1) lastMouse = data.clone();
        else if (id == 2) lastKeys = data.clone();
        else if (id == 3) lastConsumer = data.clone();
        if (hid != null && host != null) {
            try { hid.sendReport(host, id, data); } catch (Exception ignored) {}
        }
    }

    public byte[] reportFor(int id) {
        if (id == 1) return lastMouse.clone();
        if (id == 2) return lastKeys.clone();
        if (id == 3) return lastConsumer.clone();
        return new byte[0];
    }

    private static int clamp(int v) { return Math.max(-127, Math.min(127, v)); }

    /** Relative mouse motion. Engine coalesces per frame and carries residuals,
     *  so values here are already within +-127; clamp is just a guard. */
    public void move(int dx, int dy, int wheel) { move(dx, dy, wheel, 0); }

    public void move(int dx, int dy, int wheel, int pan) {
        if (dx == 0 && dy == 0 && wheel == 0 && pan == 0) { flushNow(); return; }
        pendDx += dx; pendDy += dy; pendWheel += wheel; pendPan += pan;
        scheduleFlush();
    }

    public void button(int mask, boolean down) {
        flushNow();  // motion lands before the transition, in order
        buttons = down ? buttons | mask : buttons & ~mask;
        send(1, new byte[]{(byte) buttons, 0, 0, 0, 0});
    }

    public boolean anyButtonDown() { return buttons != 0; }

    /**
     * Horizontal scroll fallback for hosts that ignore AC Pan (notably iOS
     * AssistiveTouch): hold Shift on the keyboard report while sending a
     * vertical wheel report, which most hosts translate to horizontal
     * scrolling. Sign: wheel+ (up) with Shift = scroll left, wheel- (down)
     * = scroll right, so callers pass -panTicks. The exact prior keyboard
     * report is restored afterwards; lastMods is untouched.
     */
    public void shiftWheel(int dx, int dy, int wheelTicks) {
        if (wheelTicks == 0) { move(dx, dy, 0, 0); return; }
        flushNow();
        byte[] restore = lastKeys.clone();
        byte[] shifted = restore.clone();
        shifted[0] |= MOD_SHIFT;
        send(2, shifted);
        send(1, new byte[]{(byte) buttons, (byte) clamp(dx), (byte) clamp(dy),
            (byte) clamp(wheelTicks), 0});
        send(2, restore);
    }

    /**
     * Mouse Back/Forward, host-aware. Android hosts map button 4/5 to
     * system Back/Forward natively. iOS commonly ignores mouse buttons
     * 4/5, so there we send the Safari-style Cmd+[ / Cmd+] chord instead —
     * the button still does what its label says.
     */
    public void navButton(boolean forward, boolean hostAndroid) {
        navButtonFor(forward, hostAndroid ? Prefs.HOST_ANDROID : Prefs.HOST_IOS);
    }

    /** Profile-aware Back/Forward: Android + Windows take mouse buttons
     *  4/5 natively; iOS gets Cmd+[ / Cmd+]. */
    public void navButtonFor(boolean forward, int profile) {
        if (profile != Prefs.HOST_IOS) {
            int mask = forward ? BTN_FORWARD : BTN_BACK;
            button(mask, true);
            handler.postDelayed(() -> button(mask, false), 40);
        } else {
            chord(0x08, forward ? 0x30 : 0x2F);   // Cmd+] / Cmd+[
        }
    }

    public void keys(int mods, int[] usages) {
        flushNow();  // key transitions never wait behind motion
        byte[] r = new byte[8];
        r[0] = (byte) mods;
        for (int i = 0; i < usages.length && i < 6; i++) r[2 + i] = (byte) usages[i];

        boolean newMods = (mods & ~lastMods) != 0;
        boolean hasKeys = usages.length > 0;
        if (newMods && hasKeys) {
            // Modifier-only report now, full report after the settle window.
            // A newer report inside the window replaces the pending one.
            send(2, new byte[]{(byte) mods, 0, 0, 0, 0, 0, 0, 0});
            lastMods = mods;
            pendingReport = r;
            if (pendingKeys == null) {
                pendingKeys = () -> {
                    pendingKeys = null;
                    if (pendingReport != null) {
                        send(2, pendingReport);
                        lastMods = pendingReport[0] & 0xFF;
                        pendingReport = null;
                    }
                };
                handler.postDelayed(pendingKeys, MOD_SETTLE_MS);
            }
            return;
        }
        // Immediate path: cancel any pending settled report, this one supersedes it.
        if (pendingKeys != null) { handler.removeCallbacks(pendingKeys); pendingKeys = null; }
        pendingReport = null;
        send(2, r);
        lastMods = mods;
    }

    /** Momentary chord (shortcut row, three-finger swipes): press, hold briefly, release.
     *  Always ends all-keys-up, so Win+L / Alt+F4 can never leave a
     *  modifier stuck on the host. */
    public void chord(int mods, int usage) {
        altTabCommit();
        keys(mods, new int[]{usage});
        handler.postDelayed(() -> keys(0, new int[0]), MOD_SETTLE_MS + 40);
    }

    /** Tap a lone modifier (e.g. Win key alone opens Start on Windows). */
    public void modTap(int mods) {
        altTabCommit();
        keys(mods, new int[0]);
        handler.postDelayed(() -> keys(0, new int[0]), 60);
    }

    // ---- Stateful Alt+Tab (Windows/Android app switcher) ----
    // Each tap holds Alt and taps Tab, so repeated taps walk the
    // switcher; it commits (Alt up) after 900ms idle, on any other
    // chord, or on releaseAll. A plain momentary Alt+Tab would just
    // bounce between the last two apps.
    private boolean altTabHolding = false;
    private final Runnable altTabCommitTask = this::altTabCommit;

    public void altTabTap(boolean reverse) {
        handler.removeCallbacks(altTabCommitTask);
        int mods = 0x04 | (reverse ? 0x02 : 0);   // Alt (+Shift)
        keys(mods, new int[]{0x2B});
        altTabHolding = true;
        handler.postDelayed(() -> {
            if (altTabHolding) keys(0x04, new int[0]);  // Alt stays held
        }, MOD_SETTLE_MS + 40);
        handler.postDelayed(altTabCommitTask, 900);
    }

    public void altTabCommit() {
        handler.removeCallbacks(altTabCommitTask);
        if (!altTabHolding) return;
        altTabHolding = false;
        keys(0, new int[0]);
    }

    public void consumer(int usage) {
        flushNow();
        send(3, new byte[]{(byte) (usage & 0xFF), (byte) (usage >> 8)});
        send(3, new byte[]{0, 0});
    }

    /** Ctrl+wheel zoom tick (Android hosts / desktop-style apps). */
    public void ctrlWheel(int ticks) {
        if (ticks == 0) return;
        flushNow();
        byte[] restore = lastKeys.clone();
        byte[] ctrl = restore.clone();
        ctrl[0] |= 0x01;   // Left Ctrl
        send(2, ctrl);
        send(1, new byte[]{(byte) buttons, 0, 0, (byte) clamp(ticks), 0});
        send(2, restore);
    }

    /** iOS zoom: Cmd+= / Cmd+- (works in some apps only — labelled so). */
    public void zoomIos(boolean zoomIn) {
        chord(0x08, zoomIn ? 0x2E : 0x2D);   // Cmd+= / Cmd+-
    }

    /** Stuck-key resync: force zeroed reports on every report ID. */
    public void resync() { releaseAll(); }

    public boolean isDirty() { return dirty; }

    /** Nothing may stick: call on pause, cancel and disconnect. */
    public void releaseAll() {
        handler.removeCallbacks(altTabCommitTask);
        altTabHolding = false;
        if (pendingKeys != null) { handler.removeCallbacks(pendingKeys); pendingKeys = null; }
        pendingReport = null;
        handler.removeCallbacks(flushTask); flushScheduled = false;
        pendDx = pendDy = pendWheel = pendPan = 0;
        buttons = 0;
        send(1, new byte[5]);
        lastMods = 0;
        send(2, new byte[8]);
        send(3, new byte[]{0, 0});
        dirty = false;
    }
}
