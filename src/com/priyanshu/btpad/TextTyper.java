package com.priyanshu.btpad;

import android.os.Handler;
import android.os.Looper;

/**
 * Paced text typing to the host (clipboard-type + phone-IME relay).
 * Layout-aware mapping (US / UK / English-India — HID usages are read
 * through the host's active layout, so Windows UK/IN need their own
 * symbol maps); unsupported characters are counted and skipped,
 * never guessed. Text is NEVER logged or stored. Cap 5000 chars.
 * Pacing ~50ms/char per BlueSlate's safe-typing pattern (MIT, pattern),
 * faster on Windows; queue is cancellable, progress by count only.
 */
class TextTyper {
    static final int CAP = 5000;
    static final long PACE_MS = 50;

    interface Progress { void onProgress(int done, int total, boolean finished); }

    int layout = Prefs.LAYOUT_US;
    long paceMs = PACE_MS;

    private final HidOut out;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private String queue = "";
    private int index = 0;
    private boolean running = false;
    private Progress progress;

    TextTyper(HidOut out) { this.out = out; }

    void setProgress(Progress p) { progress = p; }
    boolean isRunning() { return running; }
    int remaining() { return queue.length() - index; }

    static int[] map(char c) { return map(c, Prefs.LAYOUT_US); }

    /** Map a char to {mods, usage} for a layout, or null if unsupported. */
    static int[] map(char c, int layout) {
        if (layout == Prefs.LAYOUT_UK) {
            switch (c) {
                case '"': return new int[]{0x02, 0x1F};   // Shift+2
                case '@': return new int[]{0x02, 0x34};   // Shift+'
                case '£': return new int[]{0x02, 0x20};   // Shift+3
                case '#': return new int[]{0, 0x32};      // non-US #~
                case '~': return new int[]{0x02, 0x32};
                case '\\': return new int[]{0, 0x64};   // non-US \|
                case '|': return new int[]{0x02, 0x64};
                case '¬': return new int[]{0x02, 0x35};
                default: break;
            }
        }
        if (layout == Prefs.LAYOUT_IN && c == '₹')
            return new int[]{0x40, 0x21};                 // AltGr+4 (en-IN)
        if (c >= 'a' && c <= 'z') return new int[]{0, 0x04 + c - 'a'};
        if (c >= 'A' && c <= 'Z') return new int[]{0x02, 0x04 + c - 'A'};
        if (c >= '1' && c <= '9') return new int[]{0, 0x1E + c - '1'};
        switch (c) {
            case '0': return new int[]{0, 0x27};
            case ' ': return new int[]{0, 0x2C};
            case '\n': case '\r': return new int[]{0, 0x28};
            case '\t': return new int[]{0, 0x2B};
            case '\b': return new int[]{0, 0x2A};
            case '-': return new int[]{0, 0x2D};
            case '=': return new int[]{0, 0x2E};
            case '[': return new int[]{0, 0x2F};
            case ']': return new int[]{0, 0x30};
            case '\\': return new int[]{0, 0x31};
            case ';': return new int[]{0, 0x33};
            case '\'': return new int[]{0, 0x34};
            case '`': return new int[]{0, 0x35};
            case ',': return new int[]{0, 0x36};
            case '.': return new int[]{0, 0x37};
            case '/': return new int[]{0, 0x38};
            case '!': return new int[]{0x02, 0x1E};
            case '@': return new int[]{0x02, 0x1F};
            case '#': return new int[]{0x02, 0x20};
            case '$': return new int[]{0x02, 0x21};
            case '%': return new int[]{0x02, 0x22};
            case '^': return new int[]{0x02, 0x23};
            case '&': return new int[]{0x02, 0x24};
            case '*': return new int[]{0x02, 0x25};
            case '(': return new int[]{0x02, 0x26};
            case ')': return new int[]{0x02, 0x27};
            case '_': return new int[]{0x02, 0x2D};
            case '+': return new int[]{0x02, 0x2E};
            case '{': return new int[]{0x02, 0x2F};
            case '}': return new int[]{0x02, 0x30};
            case '|': return new int[]{0x02, 0x31};
            case ':': return new int[]{0x02, 0x33};
            case '"': return new int[]{0x02, 0x34};
            case '~': return new int[]{0x02, 0x35};
            case '<': return new int[]{0x02, 0x36};
            case '>': return new int[]{0x02, 0x37};
            case '?': return new int[]{0x02, 0x38};
            default: return null;
        }
    }

    static int unsupportedCount(String s) { return unsupportedCount(s, Prefs.LAYOUT_US); }

    static int unsupportedCount(String s, int layout) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) if (map(s.charAt(i), layout) == null) n++;
        return n;
    }

    /** Queue text for paced typing (appended if already running — relay). */
    void enqueue(String text) {
        if (text == null || text.isEmpty()) return;
        if (queue.length() - index + text.length() > CAP)
            text = text.substring(0, Math.max(0, CAP - (queue.length() - index)));
        queue = queue.substring(index) + text;
        index = 0;
        if (!running) { running = true; handler.post(step); }
    }

    /** Immediate single key (relay backspace / enter) — jumps the queue
     *  only when idle; otherwise appended to preserve order. */
    void enqueueKey(int usage) {
        enqueue(String.valueOf(usage == 0x2A ? '\b' : usage == 0x28 ? '\n' : ' '));
    }

    void cancel() {
        handler.removeCallbacks(step);
        running = false;
        queue = ""; index = 0;
        out.releaseAll();
        if (progress != null) progress.onProgress(0, 0, true);
    }

    private final Runnable step = new Runnable() {
        @Override public void run() {
            if (index >= queue.length()) {
                running = false;
                queue = ""; index = 0;
                if (progress != null) progress.onProgress(0, 0, true);
                return;
            }
            char c = queue.charAt(index++);
            int[] m = map(c, layout);
            if (m != null) {
                out.keys(m[0], new int[]{m[1]});
                handler.postDelayed(() -> out.keys(0, new int[0]),
                    Math.min(22, paceMs - 10));
            }
            if (progress != null)
                progress.onProgress(index, queue.length(), false);
            handler.postDelayed(this, paceMs);
        }
    };
}
