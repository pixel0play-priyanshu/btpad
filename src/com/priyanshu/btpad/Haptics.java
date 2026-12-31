package com.priyanshu.btpad;

import android.content.Context;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.HapticFeedbackConstants;
import android.view.View;

/**
 * Central haptics: every tactile event in the app routes through here so
 * the Settings toggles (click / key / scroll) and strength apply uniformly.
 * Distinct waveforms per event — connect is a rising double-pulse,
 * disconnect a falling one, lock a firm double-tick, scroll a detent.
 */
class Haptics {
    private final Prefs prefs;
    private final Vibrator vibrator;
    private long lastScrollTick = 0;

    Haptics(Context c, Prefs prefs) {
        this.prefs = prefs;
        vibrator = (Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE);
    }

    private float scale() {
        return prefs.hapticStrength == 0 ? 0.55f
             : prefs.hapticStrength == 2 ? 1.5f : 1f;
    }

    private void buzz(long ms, int amp) {
        if (vibrator == null || !vibrator.hasVibrator()) return;
        long dur = Math.max(4, Math.round(ms * scale()));
        int a = Math.max(1, Math.min(255, Math.round(amp * scale())));
        try {
            if (Build.VERSION.SDK_INT >= 26)
                vibrator.vibrate(VibrationEffect.createOneShot(dur, a));
            else
                vibrator.vibrate(dur);
        } catch (Exception ignored) {}
    }

    private void wave(long[] pattern, int[] amps) {
        if (vibrator == null || !vibrator.hasVibrator()) return;
        long[] p = new long[pattern.length];
        int[] a = new int[amps.length];
        for (int i = 0; i < pattern.length; i++)
            p[i] = Math.max(1, Math.round(pattern[i] * scale()));
        for (int i = 0; i < amps.length; i++)
            a[i] = Math.max(0, Math.min(255, Math.round(amps[i] * scale())));
        try {
            if (Build.VERSION.SDK_INT >= 26)
                vibrator.vibrate(VibrationEffect.createWaveform(p, a, -1));
            else
                vibrator.vibrate(p, -1);
        } catch (Exception ignored) {}
    }

    // ---- click category ----
    void click(View v) {
        if (!prefs.hapticClick) return;
        if (v != null) v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        buzz(12, 140);
    }
    void rightClick(View v) {
        if (!prefs.hapticClick) return;
        if (v != null) v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
        wave(new long[]{0, 10, 45, 14}, new int[]{0, 130, 0, 170});
    }
    void dragStart() { if (prefs.hapticClick) buzz(22, 190); }
    void dragEnd()   { if (prefs.hapticClick) buzz(14, 120); }
    void tab()       { if (prefs.hapticClick) buzz(8, 90); }
    void toggle()    { if (prefs.hapticClick) buzz(10, 110); }
    void connect() {
        if (!prefs.hapticClick) return;
        wave(new long[]{0, 18, 70, 30}, new int[]{0, 150, 0, 220});
    }
    void disconnect() {
        if (!prefs.hapticClick) return;
        wave(new long[]{0, 30, 70, 16}, new int[]{0, 200, 0, 110});
    }

    // ---- key category ----
    void key(View v) {
        if (!prefs.hapticKey) return;
        if (v != null) v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        buzz(9, 110);
    }
    void latch() { if (prefs.hapticKey) buzz(16, 160); }
    void lock() {
        if (!prefs.hapticKey) return;
        wave(new long[]{0, 14, 50, 22}, new int[]{0, 170, 0, 230});
    }

    // ---- scroll category: detent per tick, throttled ----
    void scrollTicks(int ticks) {
        if (!prefs.hapticScroll || ticks == 0) return;
        long now = System.currentTimeMillis();
        if (now - lastScrollTick < 34) return;
        lastScrollTick = now;
        buzz(6, 80);
    }
}
