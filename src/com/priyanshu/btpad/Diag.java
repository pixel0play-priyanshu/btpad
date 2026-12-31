package com.priyanshu.btpad;

import android.os.Build;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/**
 * Diagnostics ring log (P2): last 120 lifecycle events, in memory only.
 * NEVER logs keystrokes, clipboard text, or typed content — event names
 * and masked MACs only. Copy-report is user-initiated from Settings.
 * Pattern: Linkpad/Bluke diagnostics (ideas; no AGPL code).
 */
final class Diag {
    private static final int MAX = 120;
    private static final ArrayDeque<String> LOG = new ArrayDeque<>();
    private static final SimpleDateFormat FMT =
        new SimpleDateFormat("HH:mm:ss", Locale.US);

    private Diag() {}

    static synchronized void log(String event) {
        LOG.addLast(FMT.format(new Date()) + "  " + event);
        while (LOG.size() > MAX) LOG.removeFirst();
    }

    static synchronized String dump() {
        return String.join("\n", LOG);
    }

    static synchronized void clear() { LOG.clear(); }

    /** AA:BB:CC:DD:EE:FF -> AA:··:··:··:··:FF */
    static String mask(String mac) {
        if (mac == null || mac.length() < 8) return "··";
        return mac.substring(0, 2) + ":··:··:··:··:"
            + mac.substring(mac.length() - 2);
    }

    static String report(String status, String registerResult,
                         String lastError, String hostName, String hostMac,
                         int profile, String compatLine) {
        StringBuilder sb = new StringBuilder();
        sb.append("BTPad 3.5 diagnostics\n");
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ')
          .append(Build.MODEL).append(" · Android ").append(Build.VERSION.RELEASE)
          .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("Descriptor sha256: ").append(Descriptor.SHA256, 0, 16)
          .append("… (frozen v3.1)\n");
        sb.append("Status: ").append(status).append('\n');
        sb.append("registerApp: ").append(registerResult).append('\n');
        sb.append("Compatibility: ").append(compatLine == null ? "unknown" : compatLine).append('\n');
        sb.append("Last error: ").append(lastError == null ? "none" : lastError).append('\n');
        sb.append("Host: ").append(hostName == null ? "none" : hostName)
          .append(' ').append(mask(hostMac))
          .append(" (").append(Prefs.hostName(profile)).append(")\n");
        sb.append("Note: some firmware ships profile_supported_hid_device=false "
            + "(e.g. certain ColorOS builds, incl. Realme X7 5G) — registerApp "
            + "refusal then is a firmware flag, fixable only by root/update.\n");
        sb.append("--- event log (no keystrokes/clipboard) ---\n");
        sb.append(dump());
        return sb.toString();
    }
}
