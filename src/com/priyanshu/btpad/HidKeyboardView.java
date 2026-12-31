package com.priyanshu.btpad;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Full custom keyboard (not the phone IME). Layout, sticky-modifier state
 * machine and multi-touch chording adapted from Claude's HidKeyboardView;
 * palette, shortcut row, shifted legends, caps/LED sync and key repeat
 * (420ms initial, 45ms interval, per Antigravity's spec) are BTPad's.
 * Sticky modifiers: tap = latch for one key, double-tap = lock,
 * hold while typing = plain held modifier.
 */
@SuppressLint({"ViewConstructor", "ClickableViewAccessibility", "SetTextI18n"})
public class HidKeyboardView extends LinearLayout {
    static final long REPEAT_DELAY_MS = 420, REPEAT_RATE_MS = 45, LOCK_TAP_MS = 350;

    // "Precision Studio Instrument" keycap tokens (see Design.java)
    static final int KEY_IDLE = Design.KEY_FACE;
    static final int KEY_MOD_FACE = Design.KEY_MOD;
    static final int KEY_DOWN = Design.KEY_PRESS;
    static final int KEY_ONCE = Design.AMBER_WASH;
    static final int KEY_LOCKED = Design.AMBER;
    static final int BONE = Design.BONE;
    static final int MUTED = Design.MUTED;
    static final int DARK = Design.INK_ON_AMBER;
    static final int HAIRLINE = Design.LINE_SUBTLE;

    public interface Listener {
        void onState(boolean caps, boolean shiftActive, String latchedMods);
    }
    private Listener listener;
    public void setListener(Listener l) { listener = l; }

    /** Tactile events; MainActivity routes into Haptics (settings-aware). */
    public interface HapticSink { void key(View v); void latch(); void lock(); }
    private HapticSink haptics;
    public void setHaptics(HapticSink h) { haptics = h; }

    public boolean hostAndroid = false;
    public int hostProfile = Prefs.HOST_IOS;
    public int layout = Prefs.LAYOUT_US;   // legends for UK hosts
    public boolean keyRepeatEnabled = true;
    public boolean stickyModsEnabled = true;

    private final HidOut out;
    private final LinkedHashSet<Integer> down = new LinkedHashSet<>();
    private final List<TextView> modKeys = new ArrayList<>();
    private final List<TextView> legendKeys = new ArrayList<>();  // shift/caps-sensitive
    private final List<TextView> allKeys = new ArrayList<>();
    private TextView capsKey;
    private int held, once, locked, used, keyMods;   // HID modifier bitmasks
    private final long[] lastModTap = new long[8];
    private boolean caps;
    private LinearLayout row;

    public HidKeyboardView(Context c, HidOut out) {
        super(c);
        this.out = out;
        setOrientation(VERTICAL);
        setMotionEventSplittingEnabled(true);   // true multi-touch chording
        build();
    }

    /** Switch host dialect (legends + shortcut rail) and rebuild in place. */
    public void setHostAndroid(boolean android) {
        setHostProfile(android ? Prefs.HOST_ANDROID : Prefs.HOST_IOS, layout);
    }

    public void setHostProfile(int profile, int layout) {
        if (hostProfile == profile && this.layout == layout
                && getChildCount() > 0) return;
        hostProfile = profile;
        hostAndroid = profile == Prefs.HOST_ANDROID;
        this.layout = layout;
        reset();
        removeAllViews();
        modKeys.clear(); legendKeys.clear(); allKeys.clear();
        capsKey = null;
        build();
        refresh();
    }

    private boolean win() { return hostProfile == Prefs.HOST_WINDOWS; }
    private boolean uk() { return layout == Prefs.LAYOUT_UK; }

    private void build() {
        // Shortcut rail, host dialect:
        // iOS:     Esc, Cmd+H, Cmd+Space, Cmd+Tab, Cmd+Z/C/V, arrows, del
        // Android: Esc, AC Home, AC Back, Alt+Tab, Ctrl+Z/C/V, arrows, del
        // Windows: Esc, Win, Win+D, Alt+Tab (hold), Ctrl+Z/C/V, arrows, del
        row();
        key("esc", null, 0x29, 1.1f);
        if (win()) {
            modTapKey("win", 0x08, 1.1f);            // Start menu
            shortcut("win+d", 0x08, 0x07, 1.4f);     // show desktop
            altTabKey(1.6f);
            shortcut("ctrl+z", 0x01, 0x1D, 1.4f);
            shortcut("ctrl+c", 0x01, 0x06, 1.4f);
            shortcut("ctrl+v", 0x01, 0x19, 1.4f);
        } else if (hostAndroid) {
            consumer("home", 0x0223, 1.3f);         // AC Home
            consumer("back", 0x0224, 1.3f);         // AC Back
            shortcut("alt+tab", 0x04, 0x2B, 1.6f);
            shortcut("ctrl+z", 0x01, 0x1D, 1.4f);
            shortcut("ctrl+c", 0x01, 0x06, 1.4f);
            shortcut("ctrl+v", 0x01, 0x19, 1.4f);
        } else {
            shortcut("⌘H", 0x08, 0x0B, 1.0f);       // Cmd+H (Home)
            shortcut("⌘Space", 0x08, 0x2C, 1.7f);   // Cmd+Space (Spotlight)
            shortcut("⌘Tab", 0x08, 0x2B, 1.4f);     // Cmd+Tab (app switcher)
            shortcut("⌘Z", 0x08, 0x1D, 0.9f);
            shortcut("⌘C", 0x08, 0x06, 0.9f);
            shortcut("⌘V", 0x08, 0x19, 0.9f);
        }
        key("←", null, 0x50, 0.9f);
        key("↑", null, 0x52, 0.9f);
        key("↓", null, 0x51, 0.9f);
        key("→", null, 0x4F, 0.9f);
        key("del", null, 0x4C, 1.1f);

        row(); key("`", uk() ? "¬" : "~", 0x35, 1);
        String digits = "1234567890";
        String shifted = uk() ? "!\"£$%^&*()" : "!@#$%^&*()";
        for (int i = 0; i < 10; i++)
            key("" + digits.charAt(i), "" + shifted.charAt(i), i < 9 ? 0x1E + i : 0x27, 1);
        key("-", "_", 0x2D, 1); key("=", "+", 0x2E, 1); key("⌫", null, 0x2A, 1.6f);

        row(); key("tab", null, 0x2B, 1.5f); abc("QWERTYUIOP");
        key("[", "{", 0x2F, 1); key("]", "}", 0x30, 1);
        // UK hosts read \| from the non-US usage 0x64, not 0x31.
        key("\\", "|", uk() ? 0x64 : 0x31, 1.1f);

        row(); key("caps", null, 0x39, 1.8f); abc("ASDFGHJKL");
        key(";", ":", 0x33, 1); key("'", uk() ? "@" : "\"", 0x34, 1);
        if (uk()) key("#", "~", 0x32, 1);            // non-US #~ key
        key("return", null, 0x28, uk() ? 1.4f : 2);

        row(); key("shift", null, 0xE1, 2.3f); abc("ZXCVBNM");
        key(",", "<", 0x36, 1); key(".", ">", 0x37, 1); key("/", "?", 0x38, 1);
        key("shift", null, 0xE5, 2.3f);

        row(); key("ctrl", null, 0xE0, 1.3f);
        key(hostAndroid || win() ? "alt" : "opt", null, 0xE2, 1.3f);
        key(win() ? "win" : hostAndroid ? "meta" : "cmd", null, 0xE3, 1.5f);
        key("space", null, 0x2C, 5);
        consumer("⏮", 0xB6, 1); consumer("⏯", 0xCD, 1); consumer("⏭", 0xB5, 1);
        consumer("vol −", 0xEA, 1.2f); consumer("vol +", 0xE9, 1.2f);
    }

    private void row() {
        row = new LinearLayout(getContext());
        row.setMotionEventSplittingEnabled(true);
        addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
    }

    private void abc(String s) {
        for (char ch : s.toCharArray())
            key(String.valueOf(Character.toLowerCase(ch)),
                String.valueOf(ch), 0x04 + ch - 'A', 1);
    }

    /** Restyle a keycap, preserving its current press travel. */
    private void setKey(TextView t, int face, int outline, boolean pip) {
        float travel = t.getBackground() instanceof KeycapDrawable
            ? ((KeycapDrawable) t.getBackground()).getTravel() : 0f;
        KeycapDrawable d = new KeycapDrawable(getContext(), face, outline, pip);
        d.setTravel(travel);
        t.setBackground(d);
    }

    /** 2dp press travel: 35ms down, 90ms up, detent settle. */
    private void animateTravel(TextView t, boolean down) {
        if (!(t.getBackground() instanceof KeycapDrawable)) return;
        KeycapDrawable d = (KeycapDrawable) t.getBackground();
        float target = down ? 2f * getResources().getDisplayMetrics().density : 0f;
        ValueAnimator a = ValueAnimator.ofFloat(d.getTravel(), target);
        a.setDuration(down ? 35 : 90);
        a.setInterpolator(Design.DETENT);
        a.addUpdateListener(v -> d.setTravel((float) v.getAnimatedValue()));
        a.start();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private TextView baseKey(String label, float weight, int textColor) {
        return baseKey(label, weight, textColor, KEY_IDLE);
    }

    private TextView baseKey(String label, float weight, int textColor, int face) {
        TextView t = new TextView(getContext());
        boolean word = label.length() > 1
            && label.chars().allMatch(Character::isLetter);
        t.setText(word ? label.toUpperCase() : label);
        t.setTextColor(textColor);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextSize(label.length() <= 1 ? 15
            : label.length() == 2 ? 13
            : label.length() <= 4 ? 11 : 10);
        if (word) t.setLetterSpacing(0.1f);
        t.setGravity(Gravity.CENTER);
        t.setBackground(new KeycapDrawable(getContext(), face, HAIRLINE, false));
        t.setIncludeFontPadding(false);
        LayoutParams lp = new LayoutParams(0, LayoutParams.MATCH_PARENT, weight);
        lp.setMargins(dp(2), dp(2), dp(2), dp(3));
        row.addView(t, lp);
        allKeys.add(t);
        return t;
    }

    /** Normal key or modifier (usage >= 0xE0). shiftedLabel may be null. */
    private TextView key(String label, String shiftedLabel, final int usage, float weight) {
        final boolean isMod = usage >= 0xE0;
        final int bit = isMod ? 1 << (usage - 0xE0) : 0;
        final TextView t = baseKey(label, weight, BONE,
            isMod || usage == 0x39 ? KEY_MOD_FACE : KEY_IDLE);
        if (isMod) { t.setTag(bit); modKeys.add(t); }
        if (shiftedLabel != null) {
            t.setTag(new String[]{label, shiftedLabel});
            legendKeys.add(t);
        }
        if (usage == 0x39) { t.setTag("caps"); capsKey = t; }

        final Runnable repeat = new Runnable() {
            @Override public void run() {
                if (!down.contains(usage)) return;
                down.remove(usage); report();
                down.add(usage); report();
                t.postDelayed(this, REPEAT_RATE_MS);
            }
        };

        t.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                if (haptics != null) haptics.key(v); else v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                animateTravel(t, true);
                if (!isMod && usage != 0x39) setKey(t, KEY_DOWN, Design.LINE, false);
                if (isMod) modDown(bit);
                else {
                    if (usage == 0x39) caps = !caps;
                    keyDown(usage);
                    if (keyRepeatEnabled) t.postDelayed(repeat, REPEAT_DELAY_MS);
                }
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                t.removeCallbacks(repeat);
                animateTravel(t, false);
                if (isMod) modUp(v, bit, e.getEventTime());
                else {
                    down.remove(usage); report();
                    if (usage != 0x39) setKey(t, KEY_IDLE, HAIRLINE, false);
                }
                refresh();
            }
            return true;
        });
        return t;
    }

    /** Momentary Cmd chord (shortcut row). */
    private void shortcut(String label, final int mods, final int usage, float weight) {
        final TextView t = baseKey(label, weight, Design.AMBER, KEY_MOD_FACE);
        t.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                if (haptics != null) haptics.key(v); else v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                animateTravel(t, true);
                setKey(t, KEY_DOWN, Design.AMBER_LINE, false);
                out.chord(mods, usage);
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                animateTravel(t, false);
                setKey(t, KEY_MOD_FACE, HAIRLINE, false);
            }
            return true;
        });
    }

    /** Lone-modifier tap (Win key alone). */
    private void modTapKey(String label, final int mods, float weight) {
        final TextView t = baseKey(label, weight, Design.AMBER, KEY_MOD_FACE);
        t.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                if (haptics != null) haptics.key(v);
                animateTravel(t, true);
                setKey(t, KEY_DOWN, Design.AMBER_LINE, false);
                out.modTap(mods);
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                animateTravel(t, false);
                setKey(t, KEY_MOD_FACE, HAIRLINE, false);
            }
            return true;
        });
    }

    /** Stateful Alt+Tab: repeated taps walk the Windows switcher. */
    private void altTabKey(float weight) {
        final TextView t = baseKey("alt+tab", weight, Design.AMBER, KEY_MOD_FACE);
        t.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                if (haptics != null) haptics.key(v);
                animateTravel(t, true);
                setKey(t, KEY_DOWN, Design.AMBER_LINE, false);
                out.altTabTap(false);
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                animateTravel(t, false);
                setKey(t, KEY_MOD_FACE, HAIRLINE, false);
            }
            return true;
        });
    }

    /** Consumer-control (media) key. */
    private void consumer(String label, final int usage, float weight) {
        final TextView t = baseKey(label, weight, MUTED, KEY_MOD_FACE);
        t.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                if (haptics != null) haptics.key(v); else v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                animateTravel(t, true);
                setKey(t, KEY_DOWN, Design.LINE, false);
                out.consumer(usage);
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                animateTravel(t, false);
                setKey(t, KEY_MOD_FACE, HAIRLINE, false);
            }
            return true;
        });
    }

    // ---- sticky modifier state machine (Claude's, per-bit tap timing) ----
    private void modDown(int bit) {
        held |= bit;
        used &= ~bit;
        report();
        refresh();
    }

    private void modUp(View v, int bit, long now) {
        held &= ~bit;
        if (!stickyModsEnabled) { once = 0; locked = 0; report(); return; }
        int idx = Integer.numberOfTrailingZeros(bit);
        if ((used & bit) != 0) once &= ~bit;                    // was a held modifier
        else if ((locked & bit) != 0) locked &= ~bit;           // unlock
        else if ((once & bit) != 0) {
            once &= ~bit;
            if (now - lastModTap[idx] < LOCK_TAP_MS) {          // double-tap locks
                locked |= bit;
                if (haptics != null) haptics.lock();
                else v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            }
        } else {
            once |= bit;                                        // latch for one key
            if (haptics != null) haptics.latch();
        }
        lastModTap[idx] = now;
        report();
    }

    private void keyDown(int usage) {
        keyMods = once | locked;
        once = 0;
        used |= held;
        down.add(usage);
        report();
        refresh();
    }

    private void report() {
        if (down.isEmpty()) keyMods = 0;
        int[] k = new int[Math.min(6, down.size())];
        int i = 0;
        for (int u : down) if (i < k.length) k[i++] = u;
        out.keys(held | keyMods, k);
    }

    private void refresh() {
        // Modifier states: OFF / HELD / LATCHED (wash+outline+pip) / LOCKED (solid)
        for (TextView t : modKeys) {
            int bit = (Integer) t.getTag();
            if ((locked & bit) != 0) {
                setKey(t, KEY_LOCKED, 0, false);
                t.setTextColor(DARK);
            } else if ((once & bit) != 0) {
                setKey(t, KEY_ONCE, Design.AMBER, true);
                t.setTextColor(Design.AMBER);
            } else if ((held & bit) != 0) {
                setKey(t, KEY_DOWN, Design.AMBER_LINE, false);
                t.setTextColor(BONE);
            } else {
                setKey(t, KEY_MOD_FACE, HAIRLINE, false);
                t.setTextColor(BONE);
            }
        }
        if (capsKey != null) {
            if (caps) {
                setKey(capsKey, KEY_ONCE, Design.AMBER, true);
                capsKey.setTextColor(Design.AMBER);
            } else {
                setKey(capsKey, KEY_MOD_FACE, HAIRLINE, false);
                capsKey.setTextColor(BONE);
            }
        }
        boolean shift = ((held | once | locked) & 0x22) != 0;
        for (TextView t : legendKeys) {
            String[] pair = (String[]) t.getTag();
            boolean letter = pair[0].length() == 1 && Character.isLetter(pair[0].charAt(0));
            boolean upper = letter ? (shift ^ caps) : shift;
            t.setText(upper ? pair[1] : pair[0]);
        }
        if (listener != null) {
            StringBuilder sb = new StringBuilder();
            int latched = once | locked;
            if ((latched & 0x11) != 0) sb.append("ctrl ");
            if ((latched & 0x44) != 0) sb.append(hostAndroid || win() ? "alt " : "opt ");
            if ((latched & 0x88) != 0) sb.append(win() ? "win "
                : hostAndroid ? "meta " : "cmd ");
            if ((latched & 0x22) != 0) sb.append("shift ");
            listener.onState(caps, shift, sb.toString().trim());
        }
    }

    /** LED output report from the host is the ground truth for caps lock. */
    public void setCapsFromLed(boolean ledCaps) {
        if (caps != ledCaps) { caps = ledCaps; refresh(); }
    }

    public boolean isCaps() { return caps; }

    /** Call on pause / hide / disconnect so nothing sticks. */
    public void reset() {
        down.clear();
        held = once = locked = used = keyMods = 0;
        for (TextView t : allKeys) animateTravel(t, false);
        report();
        refresh();
    }
}
