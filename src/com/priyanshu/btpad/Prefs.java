package com.priyanshu.btpad;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashMap;
import java.util.Map;

/** All user settings, persisted. Applied live by MainActivity.applyPrefs(). */
class Prefs {
    static final int HOST_IOS = 0, HOST_ANDROID = 1, HOST_WINDOWS = 2;
    static String hostName(int profile) {
        return profile == HOST_WINDOWS ? "Windows"
            : profile == HOST_ANDROID ? "Android" : "iOS";
    }
    // Keyboard layout for typing/legends (Windows especially; HID usages
    // are interpreted through the host's active layout).
    static final int LAYOUT_US = 0, LAYOUT_UK = 1, LAYOUT_IN = 2;
    static final String[] LAYOUT_LABEL = {"US", "UK", "English (India)"};
    // Horizontal-scroll transport. AUTO resolves per host profile:
    // iOS AssistiveTouch commonly ignores AC Pan, so Shift+Wheel there;
    // Android and Windows honour the AC Pan already in the frozen
    // descriptor natively (Windows: WM_MOUSEHWHEEL) — no descriptor
    // change, no re-pair. Shift+Wheel stays as a manual fallback.
    static final int PAN_AUTO = 0, PAN_AC = 1, PAN_SHIFT = 2, PAN_BOTH = 3;

    private final SharedPreferences sp;

    // Host / pointer
    int hostProfile = HOST_IOS;       // default for new hosts
    int axisIndex = 0;                // AXIS_TURNS index (manual)
    boolean axisAuto = true;
    boolean naturalScroll = true;
    int sensitivityStep = 15;         // 0..40 -> 0.40x..2.00x
    int scrollStep = 15;
    boolean momentum = true;
    boolean doubleTapDrag = true;
    boolean dragLock = false;
    boolean clickStrip = true;   // L/R/Back/Fwd strip visible by default (v3.1)
    int panMode = PAN_AUTO;
    boolean threeFingerNav = false;  // 3-finger swipe = Back/Forward instead of app switch
    boolean autoReconnect = true;    // reconnect after unexpected drop (not user disconnect)
    boolean edgeScroll = true;       // right-edge 1-finger vertical scroll strip
    boolean edgeScrollH = true;      // bottom-edge 1-finger horizontal scroll strip (v3.4)
    boolean holdSlide = true;        // hold 1 finger + slide other = drag (v3.4)
    boolean proUnlocked = false;     // set ONLY by verified Play Billing purchase (Entitlement)
    int keyboardLayout = LAYOUT_US;  // US / UK / English (India)
    boolean pinchZoom = true;        // 2-finger pinch = zoom (mode-locked vs scroll)
    boolean volumeForward = true;    // volume keys = prev/next slide in Media mode
    // Per-MAC tuning overrides: MAC -> "sensStep,scrollStep,natural,panMode"
    final Map<String, String> macOverrides = new HashMap<>();
    // Keyboard
    boolean keyRepeat = true;
    boolean stickyMods = true;
    // Haptics
    boolean hapticClick = true;
    boolean hapticKey = true;
    boolean hapticScroll = true;
    int hapticStrength = 1;           // 0 light, 1 normal, 2 strong
    // Power
    boolean keepAwake = true;
    boolean idleDim = false;
    // Bookkeeping
    boolean tutorialDone = false;
    String lastHostMac = "";
    String lastHostName = "";
    final Map<String, Integer> hostProfiles = new HashMap<>(); // MAC -> profile

    Prefs(Context c) {
        sp = c.getSharedPreferences("btpad", Context.MODE_PRIVATE);
        load();
    }

    float sensitivity() { return 0.4f + sensitivityStep * 0.04f; }
    float scrollSpeed() { return 0.4f + scrollStep * 0.04f; }

    /** Effective horizontal-scroll transport for a host profile. */
    int resolvedPanMode(int profile) {
        if (panMode != PAN_AUTO) return panMode;
        return profile == HOST_IOS ? PAN_SHIFT : PAN_AC;
    }

    // ---- per-MAC overrides (fall back to global values) ----
    private String[] override(String mac) {
        if (mac == null) return null;
        String v = macOverrides.get(mac);
        if (v == null) return null;
        String[] f = v.split(",");
        return f.length == 4 ? f : null;
    }
    int effSensitivityStep(String mac) {
        String[] f = override(mac);
        return f != null ? Integer.parseInt(f[0]) : sensitivityStep;
    }
    int effScrollStep(String mac) {
        String[] f = override(mac);
        return f != null ? Integer.parseInt(f[1]) : scrollStep;
    }
    boolean effNatural(String mac) {
        String[] f = override(mac);
        return f != null ? "1".equals(f[2]) : naturalScroll;
    }
    int effPanMode(String mac) {
        String[] f = override(mac);
        return f != null ? Integer.parseInt(f[3]) : panMode;
    }
    float effSensitivity(String mac) { return 0.4f + effSensitivityStep(mac) * 0.04f; }
    float effScrollSpeed(String mac) { return 0.4f + effScrollStep(mac) * 0.04f; }
    int resolvedPanModeFor(String mac, int profile) {
        int m = effPanMode(mac);
        if (m != PAN_AUTO) return m;
        return profile == HOST_IOS ? PAN_SHIFT : PAN_AC;
    }
    /** Write one field of the per-MAC override, seeding from effective. */
    void setOverride(String mac, int sens, int scroll, boolean natural, int pan) {
        if (mac == null || mac.isEmpty()) return;
        macOverrides.put(mac, sens + "," + scroll + "," + (natural ? 1 : 0) + "," + pan);
        save();
    }

    int profileFor(String mac) {
        Integer p = hostProfiles.get(mac);
        return p != null ? p : hostProfile;
    }

    void rememberHost(String mac, String name, int profile) {
        lastHostMac = mac == null ? "" : mac;
        lastHostName = name == null ? "" : name;
        if (mac != null && !mac.isEmpty()) hostProfiles.put(mac, profile);
        save();
    }

    void forgetHosts() {
        lastHostMac = "";
        lastHostName = "";
        hostProfiles.clear();
        macOverrides.clear();
        save();
    }

    void resetDefaults() {
        boolean tut = tutorialDone;
        String mac = lastHostMac, name = lastHostName;
        Map<String, Integer> map = new HashMap<>(hostProfiles);
        // Keep the user's chosen default host type — reset must not flip
        // an Android-host user back to iOS (host parity).
        axisIndex = 0; axisAuto = true;
        naturalScroll = true; sensitivityStep = 15; scrollStep = 15;
        momentum = true; doubleTapDrag = true; dragLock = false; clickStrip = true;
        panMode = PAN_AUTO; threeFingerNav = false;
        autoReconnect = true; edgeScroll = true; edgeScrollH = true;
        holdSlide = true; pinchZoom = true; keyboardLayout = LAYOUT_US; // proUnlocked preserved
        volumeForward = true; macOverrides.clear();
        keyRepeat = true; stickyMods = true;
        hapticClick = hapticKey = hapticScroll = true; hapticStrength = 1;
        keepAwake = true; idleDim = false;
        tutorialDone = tut; lastHostMac = mac; lastHostName = name;
        hostProfiles.clear(); hostProfiles.putAll(map);
        save();
    }

    private void load() {
        hostProfile = sp.getInt("hostProfile", hostProfile);
        axisIndex = sp.getInt("axisIndex", axisIndex);
        axisAuto = sp.getBoolean("axisAuto", axisAuto);
        naturalScroll = sp.getBoolean("naturalScroll", naturalScroll);
        sensitivityStep = sp.getInt("sensitivityStep", sensitivityStep);
        scrollStep = sp.getInt("scrollStep", scrollStep);
        momentum = sp.getBoolean("momentum", momentum);
        doubleTapDrag = sp.getBoolean("doubleTapDrag", doubleTapDrag);
        dragLock = sp.getBoolean("dragLock", dragLock);
        clickStrip = sp.getBoolean("clickStrip", clickStrip);
        panMode = sp.getInt("panMode", panMode);
        threeFingerNav = sp.getBoolean("threeFingerNav", threeFingerNav);
        autoReconnect = sp.getBoolean("autoReconnect", autoReconnect);
        edgeScroll = sp.getBoolean("edgeScroll", edgeScroll);
        edgeScrollH = sp.getBoolean("edgeScrollH", edgeScrollH);
        holdSlide = sp.getBoolean("holdSlide", holdSlide);
        proUnlocked = sp.getBoolean("proUnlocked", proUnlocked);
        keyboardLayout = sp.getInt("keyboardLayout", keyboardLayout);
        pinchZoom = sp.getBoolean("pinchZoom", pinchZoom);
        volumeForward = sp.getBoolean("volumeForward", volumeForward);
        String ov = sp.getString("macOverrides", "");
        if (ov != null && !ov.isEmpty()) {
            for (String e : ov.split(";")) {
                int eq = e.lastIndexOf('=');
                if (eq > 0) macOverrides.put(e.substring(0, eq), e.substring(eq + 1));
            }
        }
        if (!sp.contains("v31Defaults")) {
            // v3.1 one-time migration: touchscreen-direction scrolling and
            // the Back/Forward click strip become the defaults Priyanshu
            // asked for, even on installs that persisted the old defaults.
            naturalScroll = true;
            clickStrip = true;
        }
        keyRepeat = sp.getBoolean("keyRepeat", keyRepeat);
        stickyMods = sp.getBoolean("stickyMods", stickyMods);
        hapticClick = sp.getBoolean("hapticClick", hapticClick);
        hapticKey = sp.getBoolean("hapticKey", hapticKey);
        hapticScroll = sp.getBoolean("hapticScroll", hapticScroll);
        hapticStrength = sp.getInt("hapticStrength", hapticStrength);
        keepAwake = sp.getBoolean("keepAwake", keepAwake);
        idleDim = sp.getBoolean("idleDim", idleDim);
        tutorialDone = sp.getBoolean("tutorialDone", tutorialDone);
        lastHostMac = sp.getString("lastHostMac", "");
        lastHostName = sp.getString("lastHostName", "");
        String map = sp.getString("hostProfiles", "");
        if (map != null && !map.isEmpty()) {
            for (String e : map.split(";")) {
                int eq = e.lastIndexOf('=');
                if (eq > 0) {
                    try { hostProfiles.put(e.substring(0, eq),
                        Integer.parseInt(e.substring(eq + 1))); }
                    catch (NumberFormatException ignored) {}
                }
            }
        }
    }

    void save() {
        StringBuilder ov = new StringBuilder();
        for (Map.Entry<String, String> e : macOverrides.entrySet()) {
            if (ov.length() > 0) ov.append(';');
            ov.append(e.getKey()).append('=').append(e.getValue());
        }
        StringBuilder map = new StringBuilder();
        for (Map.Entry<String, Integer> e : hostProfiles.entrySet()) {
            if (map.length() > 0) map.append(';');
            map.append(e.getKey()).append('=').append(e.getValue());
        }
        sp.edit()
            .putInt("hostProfile", hostProfile)
            .putInt("axisIndex", axisIndex)
            .putBoolean("axisAuto", axisAuto)
            .putBoolean("naturalScroll", naturalScroll)
            .putInt("sensitivityStep", sensitivityStep)
            .putInt("scrollStep", scrollStep)
            .putBoolean("momentum", momentum)
            .putBoolean("doubleTapDrag", doubleTapDrag)
            .putBoolean("dragLock", dragLock)
            .putBoolean("clickStrip", clickStrip)
            .putInt("panMode", panMode)
            .putBoolean("threeFingerNav", threeFingerNav)
            .putBoolean("autoReconnect", autoReconnect)
            .putBoolean("edgeScroll", edgeScroll)
            .putBoolean("edgeScrollH", edgeScrollH)
            .putBoolean("holdSlide", holdSlide)
            .putBoolean("proUnlocked", proUnlocked)
            .putInt("keyboardLayout", keyboardLayout)
            .putBoolean("pinchZoom", pinchZoom)
            .putBoolean("volumeForward", volumeForward)
            .putString("macOverrides", ov.toString())
            .putBoolean("v31Defaults", true)
            .putBoolean("keyRepeat", keyRepeat)
            .putBoolean("stickyMods", stickyMods)
            .putBoolean("hapticClick", hapticClick)
            .putBoolean("hapticKey", hapticKey)
            .putBoolean("hapticScroll", hapticScroll)
            .putInt("hapticStrength", hapticStrength)
            .putBoolean("keepAwake", keepAwake)
            .putBoolean("idleDim", idleDim)
            .putBoolean("tutorialDone", tutorialDone)
            .putString("lastHostMac", lastHostMac)
            .putString("lastHostName", lastHostName)
            .putString("hostProfiles", map.toString())
            .apply();
    }
}
