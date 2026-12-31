package com.priyanshu.btpad;

import android.os.Build;

/**
 * Compatibility checker (v3.3, consensus of Claude/Antigravity/ChatGPT/
 * AI Studio/Gemini): classify this phone honestly in seconds so users on
 * HID-blocked firmware get a clear verdict + next step instead of a
 * mysteriously dead app (the #1 source of 1-star reviews for HID apps).
 * Pure classification from observable state — no probing side effects.
 */
final class Compat {
    enum Verdict { SUPPORTED, CHECKING, ACTION_NEEDED, UNSUPPORTED }

    static final class Result {
        final Verdict verdict;
        final String headline;
        final String guidance;
        Result(Verdict v, String h, String g) { verdict = v; headline = h; guidance = g; }
        String line() { return headline + " — " + guidance; }
    }

    private Compat() {}

    /**
     * @param hasAdapter   Bluetooth adapter present
     * @param btOn         Bluetooth enabled
     * @param hasPerm      BLUETOOTH_CONNECT granted (or pre-31)
     * @param proxyReady   HID_DEVICE profile proxy connected
     * @param registered   registerApp confirmed by stack
     * @param registerResult service registerResult string
     * @param status       current service status text
     */
    static Result classify(boolean hasAdapter, boolean btOn, boolean hasPerm,
                           boolean proxyReady, boolean registered,
                           String registerResult, String status) {
        if (!hasAdapter)
            return new Result(Verdict.UNSUPPORTED, "UNSUPPORTED",
                "This device has no Bluetooth adapter, so BTPad cannot run here.");
        if (Build.VERSION.SDK_INT < 28)
            return new Result(Verdict.UNSUPPORTED, "UNSUPPORTED",
                "Bluetooth HID device mode needs Android 9 or newer.");
        if (!hasPerm)
            return new Result(Verdict.ACTION_NEEDED, "PERMISSION NEEDED",
                "Grant Bluetooth permission so BTPad can check HID support.");
        if (!btOn)
            return new Result(Verdict.ACTION_NEEDED, "BLUETOOTH OFF",
                "Turn Bluetooth on to finish the compatibility check.");
        if (registered)
            return new Result(Verdict.SUPPORTED, "SUPPORTED",
                "This phone exposes Bluetooth HID device mode. Pair a host to begin.");
        String rr = registerResult == null ? "" : registerResult;
        String st = status == null ? "" : status;
        if (rr.contains("refused") || st.contains("profile_supported_hid_device=false"))
            return new Result(Verdict.UNSUPPORTED, "UNSUPPORTED ON THIS PHONE",
                "Your phone's firmware blocks Bluetooth HID device mode "
                + "(profile_supported_hid_device=false on some builds, incl. "
                + "certain ColorOS/Realme phones). No app can override that — "
                + "only a system update or root changes the flag. BTPad will "
                + "work on a phone that allows HID (many Pixel/Samsung/Moto). "
                + "You can copy/share the diagnostics report from Settings.");
        if (rr.contains("never connected") || st.contains("never connected"))
            return new Result(Verdict.UNSUPPORTED, "LIKELY UNSUPPORTED",
                "The HID service never responded. Toggle Bluetooth off/on or "
                + "restart the phone and tap Retry; if it persists, this "
                + "firmware almost certainly blocks HID device mode.");
        if (!proxyReady)
            return new Result(Verdict.CHECKING, "CHECKING…",
                "Asking the Bluetooth stack whether HID device mode is available.");
        return new Result(Verdict.CHECKING, "CHECKING…",
            "Registering with the Bluetooth stack to confirm HID support.");
    }
}
