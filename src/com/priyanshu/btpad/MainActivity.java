package com.priyanshu.btpad;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHidDevice;
import android.bluetooth.BluetoothHidDeviceAppQosSettings;
import android.bluetooth.BluetoothHidDeviceAppSdpSettings;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * BTPad v3.5 — finished-app shell. HID lives in HidService (foreground,
 * connectedDevice); this Activity observes state and sends input only.
 * Architecture (Claude + Antigravity): bottom tabs CONTROL | SETTINGS | ABOUT.
 * The trackpad/keyboard (LiveConsole) exist only while CONNECTED; before
 * that the Control tab is a ConnectHome (permission / Bluetooth / paired
 * hosts / connecting / fault states). All tuning lives in Settings, About
 * carries identity + compatibility, first launch runs a 4-page tutorial.
 * Hosts: iOS (AssistiveTouch cursor), Android (TV/some hosts native;
 * Android phone hosts may filter combo HID — stated honestly in-app)
 * and Windows 10/11 (native HID combo; AC Pan horizontal scroll,
 * Win shortcuts, presenter — same frozen descriptor, no re-pair),
 * remembered per device. Design: Precision Studio Instrument.
 */
public class MainActivity extends Activity {
    static final int BG = Design.BG;
    static final int BONE = Design.BONE;
    static final int MUTED = Design.MUTED;
    static final int AMBER = Design.AMBER;
    static final int EMBER = Design.VERMILION;
    static final int OKGREEN = 0xFF7FB069;   // setStatus() sentinel only

    // Descriptor: FROZEN v3.1 bytes in Descriptor.java (hash-pinned).

    Prefs prefs;
    Haptics haptics;
    BluetoothAdapter adapter;
    BluetoothDevice connected;
    BluetoothDevice connecting;
    boolean registered = false;
    int currentProfile = Prefs.HOST_IOS;
    final HidOut out = HidService.OUT;
    final TextTyper typer = new TextTyper(HidService.OUT);
    TrackpadEngine engine;
    HidKeyboardView keyboardView;
    boolean capsState = false;

    String lastStatus = "Starting…";
    int lastStatusColor = AMBER;
    TextView status, statusLabel, tutCapLabel;
    LampView statusDot;
    LinearLayout faultStrip;
    View faultBar;
    TextView faultLabel;
    TextView compatLabel;
    Button retryBtn;

    final Handler handler = new Handler(Looper.getMainLooper());
    static final int REQ_PERMS = 1;
    static final int REQ_ENABLE_BT = 2;
    private int seenResync = 0;
    private boolean wasConnected = false;
    final HidService.Listener serviceListener = this::syncFromService;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        haptics = new Haptics(this, prefs);
        currentProfile = prefs.hostProfile;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        engine = new TrackpadEngine(out, dm.density, dm.xdpi);
        engine.setHaptics(new TrackpadEngine.HapticSink() {
            public void click(View v) { haptics.click(v); }
            public void rightClick(View v) { haptics.rightClick(v); }
            public void dragStart() { haptics.dragStart(); }
            public void dragEnd() { haptics.dragEnd(); }
            public void scrollTicks(int t) { haptics.scrollTicks(t); }
        });
        buildUi();
        applyPrefs();
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm != null ? bm.getAdapter() : null;
        HidService.addListener(serviceListener);
        if (!prefs.tutorialDone) showTutorial(0);
        if (adapter == null) {
            setStatus("Profile unsupported: no Bluetooth adapter on this device.", EMBER);
            refreshConnectHome();
            return;
        }
        // Permissions FIRST (ColorOS silently never connects otherwise).
        // During the tutorial the grant lives on the last page; if already
        // granted, start the service now so capability shows in-tutorial.
        if (!hasConnectPerm()) {
            setStatus("Waiting for Bluetooth permission…", AMBER);
            if (prefs.tutorialDone) requestPerms();
        } else {
            initHid();
            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 3);
        }
        syncFromService();
        refreshConnectHome();
    }

    @Override protected void onResume() {
        super.onResume();
        syncFromService();
        refreshConnectHome();
    }

    @Override protected void onPause() {
        super.onPause();
        // Release input so nothing sticks, but the service keeps the
        // link alive across app-switch / lock (that's the point of P0).
        engine.cancel();
        if (keyboardView != null) keyboardView.reset();
        out.releaseAll();
    }

    /** Mirror service state into the UI. Called on every service change. */
    void syncFromService() {
        HidService svc = HidService.instance;
        if (svc == null) return;
        runOnUiThread(() -> {
            boolean live = svc.connected != null;
            if (live && !wasConnected) haptics.connect();
            if (!live && wasConnected) {
                haptics.disconnect();
                engine.cancel();
                if (keyboardView != null) keyboardView.reset();
                typer.cancel();
                if (fullscreen) exitFullscreen();
            }
            wasConnected = live;
            connected = svc.connected;
            connecting = svc.connecting;
            registered = svc.registered;
            currentProfile = svc.currentProfile;
            capsState = svc.capsState;
            if (svc.resyncCount != seenResync) {
                seenResync = svc.resyncCount;
                engine.cancel();
                if (keyboardView != null) keyboardView.reset();
            }
            setStatus(svc.status, svc.statusColor);
            applyPrefs();
            onLinkChanged();
            if (keyboardView != null) keyboardView.setCapsFromLed(capsState);
            if (padView != null) padView.invalidate();
        });
    }

    boolean hasConnectPerm() {
        return Build.VERSION.SDK_INT < 31
            || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                == PackageManager.PERMISSION_GRANTED;
    }

    void requestPerms() {
        if (Build.VERSION.SDK_INT >= 31) {
            List<String> need = new ArrayList<>();
            // Minimal permissions (v3.3): bonded-host flow needs no SCAN.
            for (String p : new String[]{Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_ADVERTISE,
                    Manifest.permission.POST_NOTIFICATIONS})
                if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) need.add(p);
            if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), REQ_PERMS);
            else initHid();
        } else initHid();
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        if (req != REQ_PERMS) return;
        if (hasConnectPerm()) initHid();
        else setStatus("Waiting for permission: BLUETOOTH_CONNECT was denied. "
            + "Grant it in Settings > Apps > BTPad > Permissions, then reopen.", EMBER);
        refreshConnectHome();
    }

    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req == REQ_ENABLE_BT) {
            if (adapter != null && adapter.isEnabled()) initHid();
            else setStatus("Bluetooth is OFF. Turn it on, then tap Connect.", EMBER);
            refreshConnectHome();
        }
    }

    /** Start/ensure the foreground HID service (it owns proxy+ladder). */
    void initHid() {
        if (adapter == null) {
            setStatus("Profile unsupported: no Bluetooth adapter on this device.", EMBER);
            return;
        }
        if (!hasConnectPerm()) {
            setStatus("Waiting for Bluetooth permission…", AMBER);
            requestPerms();
            return;
        }
        if (!adapter.isEnabled()) {
            setStatus("Bluetooth is OFF. Turn it on to start HID.", EMBER);
            refreshConnectHome();
            try {
                startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE),
                    REQ_ENABLE_BT);
            } catch (Exception e) {
                setStatus("Bluetooth is OFF and the enable prompt failed: " + e.getMessage(), EMBER);
            }
            return;
        }
        HidService svc = HidService.instance;
        if (svc == null) HidService.start(this, HidService.ACTION_START);
        else svc.retryRegistration();
    }

    String safeName(BluetoothDevice d) {
        try { String n = d.getName(); return n != null ? n : d.getAddress(); }
        catch (SecurityException e) { return d.getAddress(); }
    }

    /** Connected/disconnected transition: gate the surfaces, refresh chrome. */
    private boolean linkWasLive = false;
    void onLinkChanged() {
        boolean live = connected != null;
        boolean transition = live != linkWasLive;
        linkWasLive = live;
        if (liveConsole != null) liveConsole.setVisibility(live ? View.VISIBLE : View.GONE);
        if (connectHome != null) connectHome.setVisibility(live ? View.GONE : View.VISIBLE);
        if (liveHostLabel != null && live)
            liveHostLabel.setText(safeName(connected).toUpperCase()
                + " · " + Prefs.hostName(currentProfile).toUpperCase());
        if (live && transition) selectTab(0);
        updateKeepScreenOn();
        refreshConnectHome();
        if (padView != null) padView.invalidate();
    }

    void setStatus(String s, int dotColor) {
        lastStatus = s;
        lastStatusColor = dotColor;
        boolean error = dotColor == EMBER;
        boolean ready = dotColor == OKGREEN;
        String label;
        if (s.startsWith("Connected to ")) {
            String rest = s.substring("Connected to ".length());
            int dot = rest.indexOf(". Trackpad");
            label = "LINKED · " + (dot > 0 ? rest.substring(0, dot) : rest);
        } else if (s.contains("HID registered")) label = "HID READY";
        else if (s.startsWith("Connecting")) label = "CONNECTING";
        else if (s.contains("Registering")) label = "REGISTERING";
        else if (s.contains("Starting HID")) label = "STARTING";
        else if (s.contains("Discoverable")) label = "DISCOVERABLE";
        else if (s.contains("permission")) label = "PERMISSION";
        else if (s.contains("Bluetooth is OFF")) label = "BLUETOOTH OFF";
        else if (s.contains("Disconnected")) label = "NO LINK";
        else if (error) label = "FAULT";
        else label = "STANDBY";

        if (statusLabel != null) {
            statusLabel.setText(label.toUpperCase());
            statusLabel.setTextColor(error ? Design.VERMILION
                : ready ? Design.AMBER : Design.BONE);
        }
        if (statusDot != null) {
            statusDot.setState(error ? LampView.ERROR
                : ready ? LampView.STEADY
                : label.equals("NO LINK") ? LampView.HOLLOW
                : LampView.PULSE);
        }
        if (status != null) {
            status.setText(s);
            status.setTextColor(error ? Design.BONE : Design.SECONDARY);
        }
        if (faultStrip != null) {
            faultStrip.setBackground(error
                ? Design.slab(this, Design.ERROR_WASH, Design.LINE_SUBTLE, Design.R_CTRL)
                : null);
            faultBar.setVisibility(error ? View.VISIBLE : View.GONE);
            faultLabel.setVisibility(error ? View.VISIBLE : View.GONE);
            retryBtn.setVisibility(error ? View.VISIBLE : View.GONE);
        }
        updateCompatLabel();
        if (tutCapLabel != null) {
            tutCapLabel.setText("Capability check: " + s);
            tutCapLabel.setTextColor(error ? Design.VERMILION : Design.SECONDARY);
        }
    }

    void updateCompatLabel() {
        if (compatLabel == null) return;
        HidService svc = HidService.instance;
        Compat.Result c = Compat.classify(adapter != null,
            adapter != null && adapter.isEnabled(), hasConnectPerm(),
            svc != null && svc.hid != null, registered,
            svc != null ? svc.registerResult : "not attempted", lastStatus);
        compatLabel.setText("Compatibility: " + c.line());
        compatLabel.setTextColor(c.verdict == Compat.Verdict.UNSUPPORTED
            ? Design.VERMILION
            : c.verdict == Compat.Verdict.SUPPORTED ? Design.SECONDARY : Design.FAINT);
    }

    void updateKeepScreenOn() {
        if (prefs != null && prefs.keepAwake && (connected != null || fullscreen))
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    String connectedMac() { return connected != null ? connected.getAddress() : null; }

    void applyPrefs() {
        String mac = connectedMac();
        engine.sensitivity = prefs.effSensitivity(mac);
        engine.scrollSpeed = prefs.effScrollSpeed(mac);
        engine.naturalScroll = prefs.effNatural(mac);
        engine.edgeScrollEnabled = prefs.edgeScroll;
        engine.edgeScrollHEnabled = prefs.edgeScrollH;
        engine.holdSlideEnabled = prefs.holdSlide;
        engine.pinchZoomEnabled = prefs.pinchZoom;
        engine.momentumEnabled = prefs.momentum;
        engine.doubleTapDrag = prefs.doubleTapDrag;
        engine.dragLock = prefs.dragLock;
        engine.setHostProfile(currentProfile);
        engine.panMode = prefs.resolvedPanModeFor(mac, currentProfile);
        engine.threeFingerNav = prefs.threeFingerNav;
        if (!fullscreen)
            engine.setQuarterTurns(prefs.axisAuto ? 0 : AXIS_TURNS[prefs.axisIndex]);
        if (keyboardView != null) {
            keyboardView.keyRepeatEnabled = prefs.keyRepeat;
            keyboardView.stickyModsEnabled = prefs.stickyMods;
            keyboardView.setHostProfile(currentProfile,
                currentProfile == Prefs.HOST_WINDOWS
                    ? prefs.keyboardLayout : Prefs.LAYOUT_US);
        }
        typer.layout = currentProfile == Prefs.HOST_WINDOWS
            ? prefs.keyboardLayout : Prefs.LAYOUT_US;
        typer.paceMs = currentProfile == Prefs.HOST_WINDOWS ? 35 : TextTyper.PACE_MS;
        if (winSection != null)
            winSection.setVisibility(currentProfile == Prefs.HOST_WINDOWS
                ? View.VISIBLE : View.GONE);
        if (relayCopyBtn != null) {
            boolean a = currentProfile != Prefs.HOST_IOS;
            relayCopyBtn.setText(a ? "Ctrl+C" : "⌘C");
            relayPasteBtn.setText(a ? "Ctrl+V" : "⌘V");
        }
        if (clickStrip != null)
            clickStrip.setVisibility(prefs.clickStrip && !fullscreen
                ? View.VISIBLE : View.GONE);
        updateKeepScreenOn();
        prefs.save();
    }

    // ---------- connection actions (delegate to HidService) ----------
    void connectTo(BluetoothDevice dev) {
        if (!hasConnectPerm()) { requestPerms(); return; }
        if (adapter != null && !adapter.isEnabled()) { initHid(); return; }
        HidService svc = HidService.instance;
        if (svc == null) {
            Intent i = new Intent(this, HidService.class)
                .setAction(HidService.ACTION_CONNECT)
                .putExtra(HidService.EXTRA_MAC, dev.getAddress());
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
            setStatus("Connecting to " + safeName(dev) + "…", AMBER);
        } else {
            svc.connectTo(dev);
        }
    }

    void cancelConnecting() {
        HidService svc = HidService.instance;
        if (svc != null) svc.cancelConnecting();
    }

    void disconnectHost() {
        HidService svc = HidService.instance;
        if (svc != null) svc.userDisconnect();
    }

    void discoverable() {
        if (!hasConnectPerm()) {
            setStatus("Waiting for Bluetooth permission…", AMBER);
            requestPerms();
            return;
        }
        try {
            Intent i = new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
            i.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300);
            startActivity(i);
            setStatus("Discoverable for 5 min. On the host: Bluetooth settings > "
                + "tap this phone to pair. "
                + (prefs.hostProfile == Prefs.HOST_IOS
                    ? "iPhone: Settings > Bluetooth."
                    : prefs.hostProfile == Prefs.HOST_WINDOWS
                    ? "Windows: Settings > Bluetooth & devices > Add device "
                      + "> Bluetooth > BTPad."
                    : "Android: Settings > Connected devices > Pair new device."), AMBER);
        } catch (Exception e) { toast("Discoverable request failed: " + e.getMessage()); }
    }

    List<BluetoothDevice> bondedDevices() {
        try {
            Set<BluetoothDevice> bonded = adapter != null ? adapter.getBondedDevices() : null;
            return bonded == null ? new ArrayList<>() : new ArrayList<>(bonded);
        } catch (SecurityException e) {
            return new ArrayList<>();
        }
    }

    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    // ---------- UI shell ----------
    FrameLayout frame;
    LinearLayout shell, header, tabBar;
    FrameLayout content;
    ScrollView connectHome, settingsPage, aboutPage;
    LinearLayout connectCol, settingsCol, aboutCol, liveConsole;
    LinearLayout liveHeader, clickStrip;
    FrameLayout surfaceFrame;
    TextView liveHostLabel, kbBadge;
    TextView[] segLabels = new TextView[4];
    static final int MODE_PAD = 0, MODE_KEYS = 1, MODE_MEDIA = 2, MODE_TYPE = 3;
    int liveMode = MODE_PAD;
    LinearLayout mediaSection, typeSection;
    LinearLayout winSection;   // Windows shortcuts (Media mode)
    String hudBadge = "";
    TextView[] tabLabels = new TextView[3];
    int tab = 0;
    TrackpadView padView;
    LinearLayout keyboardSection;
    FrameLayout segBox;
    View segPlate;
    Button fullscreenBtn, fsSwitchBtn, axisBtn;
    LinearLayout fsBar;
    Runnable hudRestore, idleDimRunnable;
    final List<View> chrome = new ArrayList<>();
    boolean keyboardMode = false;
    boolean fullscreen = false;
    static final int[] AXIS_TURNS = {0, 1, 3, 2};
    static final String[] AXIS_LABEL = {"Axis · Match", "Axis · 90° CW", "Axis · 90° CCW", "Axis · 180°"};
    int axisIndex = 0;

    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    View divider() {
        View v = new View(this);
        v.setBackgroundColor(Design.LINE_SUBTLE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1) / 2));
        lp.setMargins(0, dp(14), 0, dp(14));
        v.setLayoutParams(lp);
        return v;
    }

    TextView bodyText(String s, int color, float size) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(size);
        t.setLineSpacing(0, 1.3f);
        return t;
    }

    Button btn(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(true);
        b.setTextSize(13);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setLetterSpacing(0.08f);
        b.setTextColor(BONE);
        b.setBackground(Design.slab(this, Design.SURFACE, Design.LINE, Design.R_CTRL));
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        b.setLayoutParams(lp);
        return b;
    }

    Button primaryBtn(String text, View.OnClickListener l) {
        Button b = btn(text, l);
        b.setBackground(Design.slab(this, AMBER, 0, Design.R_CTRL));
        b.setTextColor(Design.INK_ON_AMBER);
        return b;
    }

    Button floatBtn(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(true);
        b.setTextSize(11);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setLetterSpacing(0.08f);
        b.setTextColor(BONE);
        b.setBackground(Design.slab(this, Design.SURFACE, Design.LINE, Design.R_CTRL));
        b.setPadding(dp(12), dp(7), dp(12), dp(7));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(2), 0, dp(2), 0);
        b.setLayoutParams(lp);
        return b;
    }

    void buildUi() {
        // Edge-to-edge (target API 36): draw behind bars, pad shell by insets.
        if (Build.VERSION.SDK_INT >= 30)
            getWindow().setDecorFitsSystemWindows(false);
        frame = new FrameLayout(this);
        frame.setBackgroundColor(BG);
        shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(BG);
        frame.addView(shell, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // Header
        header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(18), dp(24), dp(18), 0);
        header.addView(Design.microLabel(this, "HID-01 · Precision input", Design.FAINT));
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.BOTTOM);
        titleRow.setPadding(0, dp(6), 0, 0);
        TextView title = new TextView(this);
        title.setText("BTPad");
        title.setTextColor(BONE);
        title.setTextSize(20);
        title.setTypeface(Typeface.create("serif", Typeface.NORMAL));
        title.setIncludeFontPadding(false);
        titleRow.addView(title, new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        titleRow.addView(Design.readout(this, "REV 3.5", Design.FAINT));
        header.addView(titleRow);
        TextView subtitle = bodyText(
            "Bluetooth trackpad & keyboard · iPhone / Windows / Android TV / some Android hosts",
            Design.SECONDARY, 12);
        subtitle.setPadding(0, dp(4), 0, 0);
        header.addView(subtitle);
        header.addView(divider());
        shell.addView(header);
        chrome.add(header);

        // Content: three pages, one visible
        content = new FrameLayout(this);
        shell.addView(content, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // CONTROL page = ConnectHome (disconnected) XOR LiveConsole (connected)
        FrameLayout controlPage = new FrameLayout(this);
        connectHome = new ScrollView(this);
        connectCol = new LinearLayout(this);
        connectCol.setOrientation(LinearLayout.VERTICAL);
        connectCol.setPadding(dp(18), 0, dp(18), dp(18));
        connectHome.addView(connectCol);
        controlPage.addView(connectHome, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        liveConsole = buildLiveConsole();
        liveConsole.setVisibility(View.GONE);
        controlPage.addView(liveConsole, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        content.addView(controlPage, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        controlPage.setTag("page0");

        settingsPage = new ScrollView(this);
        settingsCol = new LinearLayout(this);
        settingsCol.setOrientation(LinearLayout.VERTICAL);
        settingsCol.setPadding(dp(18), 0, dp(18), dp(24));
        settingsPage.addView(settingsCol);
        settingsPage.setVisibility(View.GONE);
        content.addView(settingsPage, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        settingsPage.setTag("page1");

        aboutPage = new ScrollView(this);
        aboutCol = new LinearLayout(this);
        aboutCol.setOrientation(LinearLayout.VERTICAL);
        aboutCol.setPadding(dp(18), 0, dp(18), dp(24));
        aboutPage.addView(aboutCol);
        aboutPage.setVisibility(View.GONE);
        content.addView(aboutPage, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        aboutPage.setTag("page2");
        buildAbout();

        // Bottom tab bar: CONTROL | SETTINGS | ABOUT
        tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setBackground(Design.slab(this, Design.WELL, Design.LINE_SUBTLE, 0));
        tabBar.setPadding(dp(6), dp(6), dp(6), dp(10));
        String[] names = {"Control", "Settings", "About"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView t = new TextView(this);
            t.setText(names[i].toUpperCase());
            t.setTextSize(11);
            t.setTypeface(Typeface.MONOSPACE);
            t.setLetterSpacing(0.14f);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(10), 0, dp(10));
            t.setOnClickListener(v -> { haptics.tab(); selectTab(idx); });
            tabLabels[i] = t;
            tabBar.addView(t, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        shell.addView(tabBar);
        chrome.add(tabBar);

        // Fullscreen HUD micro bar, bottom-right: axis + exactly two buttons
        fsBar = new LinearLayout(this);
        fsBar.setOrientation(LinearLayout.HORIZONTAL);
        fsBar.setVisibility(View.GONE);
        fsBar.setBackground(Design.slab(this, Color.argb(235, 20, 17, 14),
            Design.LINE, Design.R_CTRL));
        fsBar.setPadding(dp(4), dp(4), dp(4), dp(4));
        axisBtn = floatBtn(AXIS_LABEL[0], v -> cycleAxis());
        fsSwitchBtn = floatBtn("Keyboard", v -> setMode(!keyboardMode));
        Button fsExitBtn = floatBtn("✕  Exit", v -> exitFullscreen());
        fsBar.addView(axisBtn);
        fsBar.addView(fsSwitchBtn);
        fsBar.addView(fsExitBtn);
        FrameLayout.LayoutParams fsBarLp = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        fsBarLp.gravity = Gravity.BOTTOM | Gravity.END;
        fsBarLp.setMargins(dp(12), dp(12), dp(12), dp(12));
        frame.addView(fsBar, fsBarLp);

        setContentView(frame);
        if (Build.VERSION.SDK_INT >= 30) {
            shell.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets bars = insets.getInsets(
                    android.view.WindowInsets.Type.systemBars());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            });
        }
        selectTab(0);
        refreshSeg();
    }

    void selectTab(int idx) {
        tab = idx;
        for (int i = 0; i < content.getChildCount(); i++) {
            View page = content.getChildAt(i);
            page.setVisibility(i == idx ? View.VISIBLE : View.GONE);
        }
        for (int i = 0; i < 3; i++) {
            tabLabels[i].setTextColor(i == idx ? AMBER : MUTED);
            tabLabels[i].setBackground(i == idx
                ? Design.slab(this, Design.AMBER_WASH, Design.AMBER_LINE, Design.R_CTRL)
                : null);
        }
        if (idx == 1) buildSettings();
        if (idx == 0) refreshConnectHome();
    }

    // ---------- ConnectHome (Control tab while disconnected) ----------
    void refreshConnectHome() {
        if (connectCol == null || connected != null) return;
        connectCol.removeAllViews();

        // Status plate: lamp + mono state readout
        LinearLayout plate = new LinearLayout(this);
        plate.setOrientation(LinearLayout.HORIZONTAL);
        plate.setGravity(Gravity.CENTER_VERTICAL);
        plate.setBackground(Design.slab(this, Design.SURFACE, Design.LINE, Design.R_SLAB));
        plate.setPadding(dp(12), dp(10), dp(12), dp(10));
        statusDot = new LampView(this);
        LinearLayout.LayoutParams lampLp = new LinearLayout.LayoutParams(dp(12), dp(12));
        lampLp.rightMargin = dp(10);
        plate.addView(statusDot, lampLp);
        LinearLayout plateCol = new LinearLayout(this);
        plateCol.setOrientation(LinearLayout.VERTICAL);
        plateCol.addView(Design.microLabel(this, "Link", Design.FAINT));
        statusLabel = Design.readout(this, "STANDBY", BONE);
        statusLabel.setPadding(0, dp(3), 0, 0);
        plateCol.addView(statusLabel);
        plate.addView(plateCol, new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        plate.addView(Design.microLabel(this, "HID · BT", Design.FAINT));
        connectCol.addView(plate);

        // Compatibility verdict (v3.3): honest, up front, before pairing.
        compatLabel = bodyText("", Design.SECONDARY, 11.5f);
        compatLabel.setPadding(dp(2), dp(8), dp(2), 0);
        connectCol.addView(compatLabel);
        updateCompatLabel();

        // Diagnostic detail; becomes the fault strip on error
        faultStrip = new LinearLayout(this);
        faultStrip.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams faultLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        faultLp.topMargin = dp(8);
        faultStrip.setLayoutParams(faultLp);
        faultBar = new View(this);
        faultBar.setBackgroundColor(Design.VERMILION);
        faultBar.setVisibility(View.GONE);
        faultStrip.addView(faultBar, new LinearLayout.LayoutParams(dp(3),
            LinearLayout.LayoutParams.MATCH_PARENT));
        LinearLayout faultCol = new LinearLayout(this);
        faultCol.setOrientation(LinearLayout.VERTICAL);
        faultCol.setPadding(dp(10), dp(8), dp(10), dp(8));
        faultLabel = Design.microLabel(this, "Fault — action required", Design.VERMILION);
        faultLabel.setVisibility(View.GONE);
        faultCol.addView(faultLabel);
        status = bodyText("", Design.SECONDARY, 11.5f);
        status.setPadding(0, dp(3), 0, 0);
        faultCol.addView(status);
        retryBtn = btn("Retry", v -> initHid());
        retryBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams retryLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, dp(36));
        retryLp.topMargin = dp(8);
        retryBtn.setLayoutParams(retryLp);
        retryBtn.setPadding(dp(18), 0, dp(18), 0);
        faultCol.addView(retryBtn);
        faultStrip.addView(faultCol, new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        connectCol.addView(faultStrip);
        setStatus(lastStatus, lastStatusColor);

        // State-specific primary action
        if (!hasConnectPerm()) {
            Button grant = primaryBtn("Grant Bluetooth permission", v -> requestPerms());
            grant.setLayoutParams(fullWidthLp(12));
            connectCol.addView(grant);
        } else if (adapter != null && !adapter.isEnabled()) {
            Button enable = primaryBtn("Turn on Bluetooth", v -> initHid());
            enable.setLayoutParams(fullWidthLp(12));
            connectCol.addView(enable);
        } else if (connecting != null) {
            Button cancel = btn("Cancel connecting to " + safeName(connecting),
                v -> cancelConnecting());
            cancel.setLayoutParams(fullWidthLp(12));
            connectCol.addView(cancel);
        }

        // QUICK reconnect to last host
        if (connecting == null && !prefs.lastHostMac.isEmpty()
                && hasConnectPerm() && adapter != null && adapter.isEnabled()) {
            BluetoothDevice lastDev = null;
            for (BluetoothDevice d : bondedDevices())
                if (d.getAddress().equals(prefs.lastHostMac)) lastDev = d;
            if (lastDev != null) {
                final BluetoothDevice target = lastDev;
                Button quick = primaryBtn("Quick reconnect · " + prefs.lastHostName,
                    v -> connectTo(target));
                quick.setLayoutParams(fullWidthLp(12));
                connectCol.addView(quick);
            }
        }

        // Host profile selector (default for new hosts)
        connectCol.addView(sectionLabel("Host type"));
        LinearLayout hostRow = new LinearLayout(this);
        hostRow.setOrientation(LinearLayout.HORIZONTAL);
        hostRow.addView(hostBtn("iOS", Prefs.HOST_IOS));
        hostRow.addView(hostBtn("Android", Prefs.HOST_ANDROID));
        hostRow.addView(hostBtn("Windows", Prefs.HOST_WINDOWS));
        connectCol.addView(hostRow);

        // Paired hosts
        connectCol.addView(sectionLabel("Paired hosts"));
        List<BluetoothDevice> bonded = bondedDevices();
        if (bonded.isEmpty()) {
            connectCol.addView(bodyText(
                "No paired devices yet. Make this phone discoverable, then pair "
                + "from the host's Bluetooth settings.", Design.MUTED, 12.5f));
        } else {
            // Last host first
            bonded.sort((a, b) -> Boolean.compare(
                b.getAddress().equals(prefs.lastHostMac),
                a.getAddress().equals(prefs.lastHostMac)));
            for (BluetoothDevice dev : bonded) {
                boolean last = dev.getAddress().equals(prefs.lastHostMac);
                int prof = prefs.profileFor(dev.getAddress());
                String label = safeName(dev)
                    + "  ·  " + Prefs.hostName(prof)
                    + (last ? "  ·  last host" : "");
                Button rowBtn = last
                    ? primaryBtn("Connect · " + label, v -> connectTo(dev))
                    : btn(label, v -> connectTo(dev));
                rowBtn.setLayoutParams(fullWidthLp(6));
                connectCol.addView(rowBtn);
            }
        }

        Button disc = btn("Make discoverable", v -> discoverable());
        disc.setLayoutParams(fullWidthLp(12));
        connectCol.addView(disc);

        connectCol.addView(divider());
        connectCol.addView(sectionLabel("Pairing"));
        connectCol.addView(bodyText(prefs.hostProfile == Prefs.HOST_IOS
            ? "iPhone: Settings > Bluetooth > tap this phone. Then turn ON "
              + "Settings > Accessibility > Touch > AssistiveTouch for the cursor "
              + "(keyboard works without it). Tip: Settings > Accessibility > "
              + "Accessibility Shortcut > AssistiveTouch — triple-click the side "
              + "button to toggle it."
            : prefs.hostProfile == Prefs.HOST_WINDOWS
            ? "Windows 10/11: make this phone discoverable, then on the PC "
              + "Settings > Bluetooth & devices > Add device > Bluetooth > "
              + "tap BTPad (pair from the Windows side — most reliable). "
              + "Cursor, keyboard, Back/Forward and horizontal scroll work "
              + "natively, no driver or app needed. If Windows ever acts "
              + "stale after an update, remove BTPad in Windows Bluetooth "
              + "settings and re-pair once (Windows caches HID descriptors). "
              + "Sleep: the link drops in Modern Standby and reconnects on "
              + "wake; BTPad cannot wake a PC whose Bluetooth adapter is "
              + "powered off in sleep (Device Manager > adapter > Power "
              + "Management)."
            : "Android host: Settings > Connected devices > Pair new device > "
              + "tap this phone. Android TV and some Android hosts take the "
              + "cursor/keyboard natively — but many Android phones filter "
              + "combo HID from another phone and may silently refuse; that "
              + "is a host-side limit no app can fix.",
            Design.SECONDARY, 12.5f));
        TextView note = bodyText(
            "Descriptor is frozen at v3.1 — updating from v3.1 needs no "
            + "re-pair. Coming from older than v3.1? Forget this device on "
            + "the host and re-pair once, or horizontal scroll / Back may do "
            + "nothing. Still no horizontal scroll? Settings > Horizontal "
            + "scroll mode. The link now survives app-switch/lock via a "
            + "foreground service; add the BTPad Quick Settings tile for "
            + "one-tap reconnect/disconnect.",
            Design.FAINT, 11.5f);
        note.setPadding(0, dp(10), 0, 0);
        connectCol.addView(note);
    }

    LinearLayout.LayoutParams fullWidthLp(int topMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        lp.setMargins(dp(3), dp(topMargin), dp(3), 0);
        return lp;
    }

    TextView sectionLabel(String s) {
        TextView t = Design.microLabel(this, s, Design.MUTED);
        t.setPadding(0, dp(18), 0, dp(8));
        return t;
    }

    Button hostBtn(String label, int profile) {
        boolean active = prefs.hostProfile == profile;
        Button b = btn(label, v -> {
            prefs.hostProfile = profile;
            if (profile == Prefs.HOST_WINDOWS) {
                // Windows profile defaults: touchscreen-direction
                // scroll (inverted vs classic wheel) + drag-lock latch.
                // Both stay changeable in Settings afterwards.
                prefs.naturalScroll = true;
                prefs.dragLock = true;
            }
            if (connected == null) currentProfile = profile;
            applyPrefs();
            haptics.toggle();
            refreshConnectHome();
            if (tutorialOverlay != null
                    && tutorialOverlay.getVisibility() == View.VISIBLE)
                showTutorial(tutPage);
            else if (tab == 1) buildSettings();
        });
        if (active) {
            b.setBackground(Design.slab(this, Design.AMBER_WASH,
                Design.AMBER_LINE, Design.R_CTRL));
            b.setTextColor(AMBER);
        }
        return b;
    }

    // ---------- LiveConsole (Control tab while connected) ----------
    LinearLayout buildLiveConsole() {
        LinearLayout live = new LinearLayout(this);
        live.setOrientation(LinearLayout.VERTICAL);
        live.setPadding(dp(18), 0, dp(18), dp(14));

        liveHeader = new LinearLayout(this);
        liveHeader.setOrientation(LinearLayout.HORIZONTAL);
        liveHeader.setGravity(Gravity.CENTER_VERTICAL);
        liveHostLabel = Design.readout(this, "", AMBER);
        liveHeader.addView(liveHostLabel, new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button cheatBtn = floatBtn("Gestures", v -> showCheatSheet());
        liveHeader.addView(cheatBtn);
        Button discBtn = floatBtn("Disconnect", v -> disconnectHost());
        liveHeader.addView(discBtn);
        live.addView(liveHeader);
        chrome.add(liveHeader);

        // Segmented Trackpad / Keyboard with sliding amber-wash plate
        segBox = new FrameLayout(this);
        segBox.setBackground(Design.slab(this, Design.SURFACE, Design.LINE, Design.R_CTRL));
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(40));
        segLp.topMargin = dp(10);
        segBox.setLayoutParams(segLp);
        segPlate = new View(this);
        segPlate.setBackground(Design.slab(this, Design.AMBER_WASH,
            Design.AMBER_LINE, Design.R_KEY));
        FrameLayout.LayoutParams plateLp = new FrameLayout.LayoutParams(0,
            FrameLayout.LayoutParams.MATCH_PARENT);
        plateLp.setMargins(dp(3), dp(3), dp(3), dp(3));
        segBox.addView(segPlate, plateLp);
        LinearLayout segRow = new LinearLayout(this);
        segRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] segNames = {"Pad", "Keys", "Media", "Type"};
        for (int i = 0; i < 4; i++) {
            final int m = i;
            segLabels[i] = segBtn(segNames[i], v -> setMode(m));
            segRow.addView(segLabels[i]);
        }
        segBox.addView(segRow, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        live.addView(segBox);
        chrome.add(segBox);

        FrameLayout surface = new FrameLayout(this);
        surfaceFrame = surface;
        LinearLayout.LayoutParams surfLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        surfLp.topMargin = dp(12);
        live.addView(surface, surfLp);

        padView = new TrackpadView(this);
        surface.addView(padView, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        keyboardSection = new LinearLayout(this);
        keyboardSection.setOrientation(LinearLayout.VERTICAL);
        keyboardSection.setVisibility(View.GONE);
        kbBadge = Design.microLabel(this, "", AMBER);
        kbBadge.setPadding(dp(2), 0, 0, dp(6));
        keyboardSection.addView(kbBadge);
        keyboardView = new HidKeyboardView(this, out);
        keyboardView.setHaptics(new HidKeyboardView.HapticSink() {
            public void key(View v) { haptics.key(v); }
            public void latch() { haptics.latch(); }
            public void lock() { haptics.lock(); }
        });
        keyboardView.setListener((caps, shift, latched) -> {
            capsState = caps;
            StringBuilder sb = new StringBuilder();
            if (caps) sb.append("CAPS  ");
            if (!latched.isEmpty()) sb.append(latched.toUpperCase()).append(" LATCHED");
            kbBadge.setText(sb.toString().trim());
            kbBadge.setVisibility(sb.length() > 0 ? View.VISIBLE : View.INVISIBLE);
            padView.invalidate();
        });
        keyboardSection.addView(keyboardView, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        surface.addView(keyboardSection, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        mediaSection = buildMediaSection();
        mediaSection.setVisibility(View.GONE);
        surface.addView(mediaSection, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        typeSection = buildTypeSection();
        typeSection.setVisibility(View.GONE);
        surface.addView(typeSection, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // Optional physical click strip
        clickStrip = new LinearLayout(this);
        clickStrip.setOrientation(LinearLayout.HORIZONTAL);
        clickStrip.setPadding(0, dp(8), 0, 0);
        clickStrip.addView(clickBtn("Left", HidOut.BTN_LEFT));
        clickStrip.addView(clickBtn("Right", HidOut.BTN_RIGHT));
        clickStrip.addView(clickBtn("Back", HidOut.BTN_BACK));
        clickStrip.addView(clickBtn("Fwd", HidOut.BTN_FORWARD));
        clickStrip.setVisibility(View.GONE);
        live.addView(clickStrip);
        chrome.add(clickStrip);

        fullscreenBtn = btn("Fullscreen", v -> enterFullscreen());
        fullscreenBtn.setTextColor(AMBER);
        fullscreenBtn.setBackground(Design.slab(this, Design.AMBER_WASH,
            Design.AMBER_LINE, Design.R_CTRL));
        LinearLayout.LayoutParams fsBtnLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        fsBtnLp.setMargins(dp(3), dp(10), dp(3), 0);
        fullscreenBtn.setLayoutParams(fsBtnLp);
        live.addView(fullscreenBtn);
        chrome.add(fullscreenBtn);
        return live;
    }

    Button clickBtn(String label, int mask) {
        Button b = btn(label, null);
        b.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            boolean nav = mask == HidOut.BTN_BACK || mask == HidOut.BTN_FORWARD;
            if (a == MotionEvent.ACTION_DOWN) {
                if (nav && currentProfile == Prefs.HOST_IOS) {
                    // iOS ignores mouse buttons 4/5: Cmd+[ / Cmd+] instead.
                    // Android + Windows take buttons 4/5 natively.
                    out.navButtonFor(mask == HidOut.BTN_FORWARD, currentProfile);
                } else {
                    out.button(mask, true);
                }
                if (mask == HidOut.BTN_RIGHT) haptics.rightClick(v);
                else haptics.click(v);
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                if (!nav || currentProfile != Prefs.HOST_IOS)
                    out.button(mask, false);
            }
            return true;
        });
        return b;
    }

    TextView segBtn(String text, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(text.toUpperCase());
        b.setTextSize(13);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setLetterSpacing(0.08f);
        b.setGravity(Gravity.CENTER);
        b.setOnClickListener(l);
        b.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        return b;
    }

    void setMode(boolean keyboard) { setMode(keyboard ? MODE_KEYS : MODE_PAD); }

    void setMode(int mode) {
        liveMode = mode;
        keyboardMode = mode == MODE_KEYS;
        padView.setVisibility(mode == MODE_PAD ? View.VISIBLE : View.GONE);
        keyboardSection.setVisibility(mode == MODE_KEYS ? View.VISIBLE : View.GONE);
        if (mediaSection != null)
            mediaSection.setVisibility(mode == MODE_MEDIA ? View.VISIBLE : View.GONE);
        if (typeSection != null)
            typeSection.setVisibility(mode == MODE_TYPE ? View.VISIBLE : View.GONE);
        keyboardSection.setPadding(fullscreen ? dp(12) : 0,
            fullscreen ? dp(12) : 0, fullscreen ? dp(12) : 0, fullscreen ? dp(64) : 0);
        if (fsSwitchBtn != null) fsSwitchBtn.setText(keyboardMode ? "Trackpad" : "Keyboard");
        if (axisBtn != null) axisBtn.setVisibility(mode == MODE_PAD ? View.VISIBLE : View.GONE);
        if (mode != MODE_PAD) engine.cancel();
        if (mode != MODE_KEYS) keyboardView.reset();
        if (mode == MODE_PAD) padView.invalidate();
        View incoming = mode == MODE_PAD ? padView
            : mode == MODE_KEYS ? keyboardSection
            : mode == MODE_MEDIA ? mediaSection : typeSection;
        if (incoming != null) {
            incoming.setAlpha(0f);
            incoming.setTranslationY(dp(6));
            incoming.animate().alpha(1f).translationY(0f).setDuration(140)
                .setInterpolator(Design.DETENT).start();
        }
        if (fullscreen) fsBar.setAlpha(1f);
        refreshSeg();
        if (fullscreen) handler.postDelayed(this::applyGestureExclusion, 100);
    }

    void refreshSeg() {
        for (int i = 0; i < 4; i++)
            if (segLabels[i] != null)
                segLabels[i].setTextColor(i == liveMode ? BONE : MUTED);
        if (segBox == null) return;
        segBox.post(() -> {
            int quarter = segBox.getWidth() / 4;
            if (quarter <= 0) return;
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) segPlate.getLayoutParams();
            if (lp.width != quarter - dp(6)) {
                lp.width = quarter - dp(6);
                segPlate.setLayoutParams(lp);
            }
            segPlate.animate().translationX(liveMode * quarter)
                .setDuration(150).setInterpolator(Design.DETENT).start();
        });
    }


    // ---------- Media / presenter mode ----------
    LinearLayout buildMediaSection() {
        // Scrollable: presenter + transport + Windows rows overflow
        // short screens otherwise.
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        outer.addView(scroll, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(col);
        col.addView(sectionLabel("Presenter"));
        LinearLayout slabs = new LinearLayout(this);
        slabs.setOrientation(LinearLayout.HORIZONTAL);
        Button prev = btn("◀  Prev slide", v -> { haptics.click(v); out.chord(0, 0x4B); });
        Button next = primaryBtn("Next slide  ▶", v -> { haptics.click(v); out.chord(0, 0x4E); });
        prev.setLayoutParams(new LinearLayout.LayoutParams(0, dp(84), 1f));
        next.setLayoutParams(new LinearLayout.LayoutParams(0, dp(84), 1f));
        slabs.addView(prev); slabs.addView(next);
        col.addView(slabs);
        LinearLayout presRow = new LinearLayout(this);
        presRow.setOrientation(LinearLayout.HORIZONTAL);
        presRow.setPadding(0, dp(8), 0, 0);
        presRow.addView(btn("Start (F5)", v -> { haptics.click(v); out.chord(0, 0x3E); }));
        presRow.addView(btn("Blank (B)", v -> { haptics.click(v); out.chord(0, 0x05); }));
        presRow.addView(btn("End (Esc)", v -> { haptics.click(v); out.chord(0, 0x29); }));
        col.addView(presRow);
        LinearLayout presRow2 = new LinearLayout(this);
        presRow2.setOrientation(LinearLayout.HORIZONTAL);
        presRow2.setPadding(0, dp(8), 0, 0);
        // PowerPoint: Shift+F5 from current slide, W white screen,
        // Ctrl+L laser pointer. (Google Slides: L alone = laser.)
        presRow2.addView(btn("From here ⇧F5", v -> { haptics.click(v); out.chord(0x02, 0x3E); }));
        presRow2.addView(btn("White (W)", v -> { haptics.click(v); out.chord(0, 0x1A); }));
        presRow2.addView(btn("Laser Ctrl+L", v -> { haptics.click(v); out.chord(0x01, 0x0F); }));
        col.addView(presRow2);
        col.addView(bodyText(
            "Volume keys on this phone = prev / next slide while Media mode "
            + "is open (Settings > Volume keys forward slides).",
            Design.FAINT, 11.5f));
        col.addView(sectionLabel("Transport"));
        LinearLayout t1 = new LinearLayout(this);
        t1.setOrientation(LinearLayout.HORIZONTAL);
        t1.addView(btn("⏮ Prev", v -> { haptics.click(v); out.consumer(0x00B6); }));
        t1.addView(btn("⏯ Play/Pause", v -> { haptics.click(v); out.consumer(0x00CD); }));
        t1.addView(btn("⏭ Next", v -> { haptics.click(v); out.consumer(0x00B5); }));
        col.addView(t1);
        LinearLayout t2 = new LinearLayout(this);
        t2.setOrientation(LinearLayout.HORIZONTAL);
        t2.setPadding(0, dp(8), 0, 0);
        t2.addView(btn("Vol −", v -> { haptics.click(v); out.consumer(0x00EA); }));
        t2.addView(btn("Mute", v -> { haptics.click(v); out.consumer(0x00E2); }));
        t2.addView(btn("Vol +", v -> { haptics.click(v); out.consumer(0x00E9); }));
        col.addView(t2);
        LinearLayout t3 = new LinearLayout(this);
        t3.setOrientation(LinearLayout.HORIZONTAL);
        t3.setPadding(0, dp(8), 0, 0);
        t3.addView(btn("Bright −", v -> { haptics.click(v); out.consumer(0x0070); }));
        t3.addView(btn("Bright +", v -> { haptics.click(v); out.consumer(0x006F); }));
        col.addView(t3);

        // Windows shortcuts — only shown for a Windows host (applyPrefs).
        winSection = new LinearLayout(this);
        winSection.setOrientation(LinearLayout.VERTICAL);
        winSection.setVisibility(View.GONE);
        winSection.addView(sectionLabel("Windows"));
        LinearLayout w1 = new LinearLayout(this);
        w1.setOrientation(LinearLayout.HORIZONTAL);
        w1.addView(btn("Win+D", v -> { haptics.click(v); out.chord(0x08, 0x07); }));
        w1.addView(btn("Win+E", v -> { haptics.click(v); out.chord(0x08, 0x08); }));
        w1.addView(btn("Win+Tab", v -> { haptics.click(v); out.chord(0x08, 0x2B); }));
        w1.addView(btn("Win+L", v -> { haptics.click(v); out.chord(0x08, 0x0F); }));
        winSection.addView(w1);
        LinearLayout w2 = new LinearLayout(this);
        w2.setOrientation(LinearLayout.HORIZONTAL);
        w2.setPadding(0, dp(8), 0, 0);
        w2.addView(btn("Alt+Tab", v -> { haptics.click(v); out.altTabTap(false); }));
        w2.addView(btn("Snip ⇧Win+S", v -> { haptics.click(v); out.chord(0x0A, 0x16); }));
        w2.addView(btn("Task Mgr", v -> { haptics.click(v); out.chord(0x03, 0x29); }));
        w2.addView(btn("Alt+F4", v -> { haptics.click(v); out.chord(0x04, 0x3D); }));
        winSection.addView(w2);
        winSection.addView(bodyText(
            "Alt+Tab: tap repeatedly to walk the switcher, pause to land. "
            + "Win+D desktop · Win+E Explorer · Win+Tab Task View · "
            + "Win+L lock · Task Mgr = Ctrl+Shift+Esc.",
            Design.FAINT, 11.5f));
        col.addView(winSection);
        return outer;
    }

    /** Volume keys forward slides in Media mode (Bluke idea, own code). */
    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (connected != null && liveMode == MODE_MEDIA && prefs.volumeForward
                && (keyCode == KeyEvent.KEYCODE_VOLUME_UP
                    || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            out.chord(0, keyCode == KeyEvent.KEYCODE_VOLUME_UP ? 0x4E : 0x4B);
            haptics.click(null);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    // ---------- Type mode: clipboard-type + phone-IME relay ----------
    TextView clipStats, typeProgress;
    Button clipTypeBtn;
    String clipText = null;
    EditText relayField;
    Button relayCopyBtn, relayPasteBtn;
    boolean relayGuard = false;
    static final String RELAY_SENTINEL = " ";

    LinearLayout buildTypeSection() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(inner);
        col.addView(scroll, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        inner.addView(sectionLabel("Type clipboard on host"));
        clipStats = bodyText(
            "Reads the clipboard only when you tap Load. Paced typing, "
            + "Layout follows Settings > Keyboard layout, cap "
            + TextTyper.CAP + " chars. Text is never logged.",
            Design.SECONDARY, 12.5f);
        inner.addView(clipStats);
        LinearLayout clipRow = new LinearLayout(this);
        clipRow.setOrientation(LinearLayout.HORIZONTAL);
        clipRow.setPadding(0, dp(10), 0, 0);
        clipRow.addView(btn("Load clipboard", v -> loadClipboard()));
        clipTypeBtn = primaryBtn("Type it", v -> startClipboardType());
        clipRow.addView(clipTypeBtn);
        clipRow.addView(btn("Cancel", v -> { typer.cancel(); toast("Typing cancelled."); }));
        inner.addView(clipRow);
        typeProgress = Design.readout(this, "", AMBER);
        typeProgress.setPadding(0, dp(8), 0, 0);
        inner.addView(typeProgress);
        typer.setProgress((done, total, finished) -> runOnUiThread(() ->
            typeProgress.setText(finished ? "" : "TYPING " + done + " / " + total)));

        inner.addView(sectionLabel("Phone keyboard relay"));
        inner.addView(bodyText(
            "Type with this phone's keyboard; keystrokes go to the host. "
            + "Enter sends Enter and clears. Backspace works from empty.",
            Design.SECONDARY, 12.5f));
        relayField = new EditText(this);
        relayField.setHint("Tap here, then type…");
        relayField.setTextColor(BONE);
        relayField.setHintTextColor(Design.FAINT);
        relayField.setTextSize(15);
        relayField.setBackground(Design.slab(this, Design.WELL, Design.LINE, Design.R_CTRL));
        relayField.setPadding(dp(12), dp(10), dp(12), dp(10));
        relayField.setInputType(InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        relayField.setImeOptions(EditorInfo.IME_ACTION_SEND);
        LinearLayout.LayoutParams relayLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        relayLp.topMargin = dp(10);
        relayField.setLayoutParams(relayLp);
        relayGuard = true;
        relayField.setText(RELAY_SENTINEL);
        relayField.setSelection(RELAY_SENTINEL.length());
        relayGuard = false;
        relayField.addTextChangedListener(new TextWatcher() {
            String before = RELAY_SENTINEL;
            public void beforeTextChanged(CharSequence cs, int a, int b, int c) {
                before = cs.toString();
            }
            public void onTextChanged(CharSequence cs, int a, int b, int c) {}
            public void afterTextChanged(Editable e) {
                if (relayGuard) return;
                String now = e.toString();
                relayDiff(before, now);
                // Enter (newline) clears back to the sentinel.
                if (now.contains("\n")) {
                    relayGuard = true;
                    relayField.setText(RELAY_SENTINEL);
                    relayField.setSelection(RELAY_SENTINEL.length());
                    relayGuard = false;
                    before = RELAY_SENTINEL;
                } else if (now.isEmpty()) {
                    relayGuard = true;
                    relayField.setText(RELAY_SENTINEL);
                    relayField.setSelection(RELAY_SENTINEL.length());
                    relayGuard = false;
                    before = RELAY_SENTINEL;
                }
            }
        });
        relayField.setOnEditorActionListener((v, actionId, event) -> {
            typer.enqueueKey(0x28);   // Enter
            relayGuard = true;
            relayField.setText(RELAY_SENTINEL);
            relayField.setSelection(RELAY_SENTINEL.length());
            relayGuard = false;
            return true;
        });
        inner.addView(relayField);
        LinearLayout relayBar = new LinearLayout(this);
        relayBar.setOrientation(LinearLayout.HORIZONTAL);
        relayBar.setPadding(0, dp(8), 0, 0);
        boolean android = currentProfile != Prefs.HOST_IOS;
        relayBar.addView(btn("Esc", v -> out.chord(0, 0x29)));
        relayBar.addView(btn("Tab", v -> out.chord(0, 0x2B)));
        relayCopyBtn = btn(android ? "Ctrl+C" : "⌘C",
            v -> out.chord(currentProfile != Prefs.HOST_IOS ? 0x01 : 0x08, 0x06));
        relayBar.addView(relayCopyBtn);
        relayPasteBtn = btn(android ? "Ctrl+V" : "⌘V",
            v -> out.chord(currentProfile != Prefs.HOST_IOS ? 0x01 : 0x08, 0x19));
        relayBar.addView(relayPasteBtn);
        relayBar.addView(btn("←", v -> out.chord(0, 0x50)));
        relayBar.addView(btn("→", v -> out.chord(0, 0x4F)));
        inner.addView(relayBar);
        return col;
    }

    /** Sentinel/diff relay: common prefix, backspace the removed suffix,
     *  type the inserted suffix. Counts only — text never logged. */
    void relayDiff(String before, String now) {
        int prefix = 0;
        int max = Math.min(before.length(), now.length());
        while (prefix < max && before.charAt(prefix) == now.charAt(prefix)) prefix++;
        int removed = before.length() - prefix;
        for (int i = 0; i < removed; i++) typer.enqueueKey(0x2A);   // Backspace
        String inserted = now.substring(prefix);
        if (!inserted.isEmpty()) typer.enqueue(inserted);
    }

    void loadClipboard() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = cm != null ? cm.getPrimaryClip() : null;
        CharSequence text = clip != null && clip.getItemCount() > 0
            ? clip.getItemAt(0).coerceToText(this) : null;
        if (text == null || text.length() == 0) {
            clipText = null;
            clipStats.setText("Clipboard is empty.");
            return;
        }
        clipText = text.toString();
        int len = Math.min(clipText.length(), TextTyper.CAP);
        int unsupported = TextTyper.unsupportedCount(
            clipText.substring(0, len), typer.layout);
        clipStats.setText(clipText.length() + " chars"
            + (clipText.length() > TextTyper.CAP
                ? " — first " + TextTyper.CAP + " will type" : "")
            + " · " + unsupported + " unsupported (skipped, "
            + Prefs.LAYOUT_LABEL[typer.layout] + " layout)"
            + " · ~" + Math.max(1, len * typer.paceMs / 1000) + "s paced");
        Diag.log("clipboard loaded (" + clipText.length() + " chars)");
    }

    void startClipboardType() {
        if (clipText == null) { loadClipboard(); if (clipText == null) return; }
        if (connected == null) { toast("Connect a host first."); return; }
        typer.enqueue(clipText);
        Diag.log("clipboard typing started");
    }

    // ---------- Gesture cheat sheet (from GestureTable) ----------
    FrameLayout cheatOverlay;
    void showCheatSheet() {
        if (cheatOverlay == null) {
            cheatOverlay = new FrameLayout(this);
            cheatOverlay.setBackgroundColor(Color.argb(242, 12, 10, 8));
            frame.addView(cheatOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        cheatOverlay.removeAllViews();
        cheatOverlay.setVisibility(View.VISIBLE);
        cheatOverlay.bringToFront();
        ScrollView scroll = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(24), dp(32), dp(24), dp(24));
        scroll.addView(col);
        cheatOverlay.addView(scroll, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        col.addView(Design.microLabel(this, "BTPad · Gestures", Design.FAINT));
        TextView title = new TextView(this);
        title.setText("Cheat sheet");
        title.setTextColor(BONE);
        title.setTextSize(26);
        title.setTypeface(Typeface.create("serif", Typeface.NORMAL));
        title.setPadding(0, dp(8), 0, dp(10));
        col.addView(title);
        for (GestureTable.Gesture g : GestureTable.ALL) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, dp(8), 0, dp(8));
            TextView badge = Design.readout(this, g.badge, AMBER);
            row.addView(badge, new LinearLayout.LayoutParams(dp(92),
                LinearLayout.LayoutParams.WRAP_CONTENT));
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.addView(bodyText(g.how, BONE, 13f));
            texts.addView(bodyText(g.action, Design.SECONDARY, 12f));
            row.addView(texts, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            col.addView(row);
            View line = new View(this);
            line.setBackgroundColor(Design.LINE_SUBTLE);
            col.addView(line, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1) / 2)));
        }
        Button close = primaryBtn("Close", v -> cheatOverlay.setVisibility(View.GONE));
        close.setLayoutParams(fullWidthLp(18));
        col.addView(close);
    }

    // ---------- axis mapping ----------
    void cycleAxis() {
        prefs.axisAuto = false;
        prefs.axisIndex = (prefs.axisIndex + 1) % AXIS_TURNS.length;
        axisIndex = prefs.axisIndex;
        applyAxis();
        prefs.save();
        haptics.toggle();
    }

    void applyAxis() {
        axisIndex = prefs.axisIndex;
        engine.setQuarterTurns(AXIS_TURNS[axisIndex]);
        axisBtn.setText(AXIS_LABEL[axisIndex] + (prefs.axisAuto ? " · auto" : ""));
        if (padView != null) padView.invalidate();
    }

    /** Fullscreen is landscape; assume the host is portrait and preselect the
     *  quarter-turn from the Android display rotation. Pill tap overrides. */
    void autoAxis() {
        if (!prefs.axisAuto) { applyAxis(); return; }
        int rot = getWindowManager().getDefaultDisplay().getRotation();
        if (rot == Surface.ROTATION_90) prefs.axisIndex = 1;
        else if (rot == Surface.ROTATION_270) prefs.axisIndex = 2;
        else prefs.axisIndex = 0;
        applyAxis();
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (fullscreen) {
            autoAxis();
            applyGestureExclusion();
        }
    }

    // ---------- fullscreen ----------
    void enterFullscreen() {
        if (connected == null) return;
        fullscreen = true;
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        for (View v : chrome) v.setVisibility(View.GONE);
        liveConsole.setPadding(0, 0, 0, 0);
        ((LinearLayout.LayoutParams) surfaceFrame.getLayoutParams()).topMargin = 0;
        surfaceFrame.requestLayout();
        fsBar.setVisibility(View.VISIBLE);
        updateKeepScreenOn();
        applyImmersive(true);
        setMode(keyboardMode);
        scheduleIdleDim();
        handler.postDelayed(() -> { autoAxis(); applyGestureExclusion(); }, 350);
    }

    void exitFullscreen() {
        fullscreen = false;
        fsBar.setVisibility(View.GONE);
        for (View v : chrome) v.setVisibility(View.VISIBLE);
        liveConsole.setPadding(dp(18), 0, dp(18), dp(14));
        ((LinearLayout.LayoutParams) surfaceFrame.getLayoutParams()).topMargin = dp(12);
        surfaceFrame.requestLayout();
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        applyPrefs();   // restores axis + click strip per settings
        updateKeepScreenOn();
        applyImmersive(false);
        setBrightness(-1f);
        setMode(keyboardMode);
    }

    void applyImmersive(boolean on) {
        View decor = getWindow().getDecorView();
        if (on) {
            decor.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        } else {
            decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }

    void applyGestureExclusion() {
        if (Build.VERSION.SDK_INT < 29) return;
        for (View v : new View[]{padView, keyboardView}) {
            if (v.getWidth() > 0 && v.getHeight() > 0)
                v.setSystemGestureExclusionRects(
                    java.util.Collections.singletonList(new Rect(0, 0, v.getWidth(), v.getHeight())));
        }
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && fullscreen) applyImmersive(true);
    }

    void setBrightness(float b) {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = b;
        getWindow().setAttributes(lp);
    }

    void scheduleIdleDim() {
        if (idleDimRunnable != null) handler.removeCallbacks(idleDimRunnable);
        if (!prefs.idleDim || !fullscreen) return;
        idleDimRunnable = () -> { if (fullscreen) setBrightness(0.05f); };
        handler.postDelayed(idleDimRunnable, 30000);
    }

    /** Fullscreen HUD dims while touching; any touch wakes idle-dim. */
    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        if (fullscreen) {
            setBrightness(-1f);
            scheduleIdleDim();
            if (fsBar.getVisibility() == View.VISIBLE) {
                int[] loc = new int[2];
                fsBar.getLocationOnScreen(loc);
                boolean onBar = e.getRawX() >= loc[0] && e.getRawX() <= loc[0] + fsBar.getWidth()
                    && e.getRawY() >= loc[1] && e.getRawY() <= loc[1] + fsBar.getHeight();
                if (!onBar) {
                    int a = e.getActionMasked();
                    if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_MOVE) {
                        if (hudRestore != null) handler.removeCallbacks(hudRestore);
                        fsBar.animate().alpha(0.55f).setDuration(90)
                            .setInterpolator(Design.DETENT).start();
                    } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                        if (hudRestore != null) handler.removeCallbacks(hudRestore);
                        hudRestore = () -> fsBar.animate().alpha(1f).setDuration(160)
                            .setInterpolator(Design.DETENT).start();
                        handler.postDelayed(hudRestore, 900);
                    }
                }
            }
        }
        return super.dispatchTouchEvent(e);
    }

    @Override public void onBackPressed() {
        if (cheatOverlay != null && cheatOverlay.getVisibility() == View.VISIBLE)
            cheatOverlay.setVisibility(View.GONE);
        else if (tutorialOverlay != null && tutorialOverlay.getVisibility() == View.VISIBLE)
            finishTutorial();
        else if (fullscreen) exitFullscreen();
        else if (tab != 0) selectTab(0);
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        HidService.removeListener(serviceListener);
        engine.cancel();
        typer.cancel();
        out.releaseAll();
        // Service keeps owning the link; only explicit Disconnect ends it.
        super.onDestroy();
    }

    // ---------- Settings tab (all tuning lives here) ----------
    interface BoolRef { boolean get(); }
    interface SliderFn { void apply(int progress); }

    void buildSettings() {
        if (settingsCol == null) return;
        settingsCol.removeAllViews();

        settingsCol.addView(sectionLabel("Host"));
        LinearLayout hostRow = new LinearLayout(this);
        hostRow.setOrientation(LinearLayout.HORIZONTAL);
        hostRow.addView(hostBtn("iOS", Prefs.HOST_IOS));
        hostRow.addView(hostBtn("Android", Prefs.HOST_ANDROID));
        hostRow.addView(hostBtn("Windows", Prefs.HOST_WINDOWS));
        settingsCol.addView(hostRow);
        settingsCol.addView(bodyText(
            "Default for new hosts. Each paired host remembers its own type.",
            Design.FAINT, 11.5f));
        settingsCol.addView(cycleRow("Axis mapping",
            prefs.axisAuto ? "Auto" : AXIS_LABEL[prefs.axisIndex].replace("Axis · ", ""),
            v -> {
                if (prefs.axisAuto) { prefs.axisAuto = false; prefs.axisIndex = 0; }
                else if (prefs.axisIndex < AXIS_TURNS.length - 1) prefs.axisIndex++;
                else prefs.axisAuto = true;
                applyPrefs();
                haptics.toggle();
                buildSettings();
            }));

        settingsCol.addView(sectionLabel("Pointer"));
        final String mac = connectedMac();
        settingsCol.addView(bodyText(mac != null
            ? "Sensitivity / scroll / direction / pan below are saved per-device "
              + "for " + safeName(connected) + "."
            : "Connect a host to save sensitivity / scroll / direction / pan "
              + "per-device; until then these are the global defaults.",
            Design.FAINT, 11.5f));
        settingsCol.addView(sliderRow("Cursor sensitivity", prefs.effSensitivityStep(mac),
            p -> {
                if (mac != null) prefs.setOverride(mac, p, prefs.effScrollStep(mac),
                    prefs.effNatural(mac), prefs.effPanMode(mac));
                else prefs.sensitivityStep = p;
                applyPrefs();
            }));
        settingsCol.addView(sliderRow("Scroll speed", prefs.effScrollStep(mac),
            p -> {
                if (mac != null) prefs.setOverride(mac, prefs.effSensitivityStep(mac), p,
                    prefs.effNatural(mac), prefs.effPanMode(mac));
                else prefs.scrollStep = p;
                applyPrefs();
            }));
        settingsCol.addView(toggleRow("Touchscreen scrolling",
            () -> prefs.effNatural(mac), v -> {
                if (mac != null) prefs.setOverride(mac, prefs.effSensitivityStep(mac),
                    prefs.effScrollStep(mac), v, prefs.effPanMode(mac));
                else prefs.naturalScroll = v;
            }));
        settingsCol.addView(bodyText(
            "On: content follows your fingers, like a touchscreen "
            + "(all host types; Windows default). Off: classic "
            + "mouse-wheel direction.",
            Design.FAINT, 11.5f));
        String[] panLabels = {"Auto", "AC Pan", "Shift+Wheel", "Both"};
        settingsCol.addView(cycleRow("Horizontal scroll mode",
            panLabels[prefs.effPanMode(mac)], v -> {
                int next = (prefs.effPanMode(mac) + 1) % panLabels.length;
                if (mac != null) prefs.setOverride(mac, prefs.effSensitivityStep(mac),
                    prefs.effScrollStep(mac), prefs.effNatural(mac), next);
                else prefs.panMode = next;
                applyPrefs();
                haptics.toggle();
                buildSettings();
            }));
        settingsCol.addView(bodyText(
            "Auto: Shift+Wheel for iPhone (AssistiveTouch ignores AC Pan), "
            + "native AC Pan for Android + Windows. If a Windows app "
            + "ignores horizontal scroll, try Shift+Wheel here. Both can "
            + "double-scroll on hosts that honour both transports.",
            Design.FAINT, 11.5f));
        settingsCol.addView(toggleRow("Scroll momentum",
            () -> prefs.momentum, v -> prefs.momentum = v));
        settingsCol.addView(toggleRow("Double-tap drag",
            () -> prefs.doubleTapDrag, v -> prefs.doubleTapDrag = v));
        settingsCol.addView(toggleRow("Drag lock",
            () -> prefs.dragLock, v -> prefs.dragLock = v));
        settingsCol.addView(toggleRow("Click strip L/R/Back/Fwd",
            () -> prefs.clickStrip, v -> prefs.clickStrip = v));
        settingsCol.addView(toggleRow("3-finger swipe = Back/Fwd",
            () -> prefs.threeFingerNav, v -> prefs.threeFingerNav = v));
        settingsCol.addView(bodyText(
            "On: 3-finger swipe right = Back, left = Forward (touchscreen "
            + "direction), replacing the app-switcher swipe. Android + "
            + "Windows get mouse buttons 4/5; iPhone gets Cmd+[ / Cmd+]. "
            + "Windows 3-finger: up = Win+Tab, down = Win+D, "
            + "sideways = Alt+Tab.",
            Design.FAINT, 11.5f));

        settingsCol.addView(toggleRow("Edge scroll strip (right, vertical)",
            () -> prefs.edgeScroll, v -> prefs.edgeScroll = v));
        settingsCol.addView(toggleRow("Edge scroll strip (bottom, horizontal)",
            () -> prefs.edgeScrollH, v -> prefs.edgeScrollH = v));
        settingsCol.addView(toggleRow("Hold + slide drag",
            () -> prefs.holdSlide, v -> prefs.holdSlide = v));
        settingsCol.addView(bodyText(
            "Hold one finger still for a moment, then slide the other — "
            + "drag with the button held, like holding a mouse button. "
            + "Lifting either finger releases.",
            Design.FAINT, 11.5f));
        settingsCol.addView(toggleRow("Pinch to zoom",
            () -> prefs.pinchZoom, v -> prefs.pinchZoom = v));
        settingsCol.addView(bodyText(
            "Pinch is mode-locked against two-finger scroll per gesture. "
            + "Android + Windows: Ctrl+wheel. iPhone: Cmd+= / Cmd− "
            + "(some apps only).",
            Design.FAINT, 11.5f));
        settingsCol.addView(toggleRow("Auto-reconnect",
            () -> prefs.autoReconnect, v -> prefs.autoReconnect = v));
        settingsCol.addView(bodyText(
            "After an unexpected drop (never after you tap Disconnect). "
            + "Backoff 2–40s; iPhone hosts need manual reconnect after "
            + "2 failed attempts.",
            Design.FAINT, 11.5f));
        settingsCol.addView(toggleRow("Volume keys forward slides",
            () -> prefs.volumeForward, v -> prefs.volumeForward = v));

        settingsCol.addView(sectionLabel("Keyboard"));
        settingsCol.addView(cycleRow("Keyboard layout",
            Prefs.LAYOUT_LABEL[prefs.keyboardLayout], v -> {
                prefs.keyboardLayout = (prefs.keyboardLayout + 1)
                    % Prefs.LAYOUT_LABEL.length;
                applyPrefs();
                haptics.toggle();
                buildSettings();
            }));
        settingsCol.addView(bodyText(
            "Match the host's active layout (Windows especially): UK "
            + "moves \" @ £ # ~ and \\|; English (India) types ₹ "
            + "(AltGr+4). Applies to the Keys legends and Type mode "
            + "on Windows hosts.",
            Design.FAINT, 11.5f));
        settingsCol.addView(toggleRow("Key repeat",
            () -> prefs.keyRepeat, v -> prefs.keyRepeat = v));
        settingsCol.addView(toggleRow("Sticky modifiers",
            () -> prefs.stickyMods, v -> prefs.stickyMods = v));

        settingsCol.addView(sectionLabel("Haptics"));
        settingsCol.addView(toggleRow("Click vibration",
            () -> prefs.hapticClick, v -> prefs.hapticClick = v));
        settingsCol.addView(toggleRow("Key vibration",
            () -> prefs.hapticKey, v -> prefs.hapticKey = v));
        settingsCol.addView(toggleRow("Scroll vibration",
            () -> prefs.hapticScroll, v -> prefs.hapticScroll = v));
        String[] strengths = {"Light", "Normal", "Strong"};
        settingsCol.addView(cycleRow("Vibration strength",
            strengths[prefs.hapticStrength], v -> {
                prefs.hapticStrength = (prefs.hapticStrength + 1) % 3;
                applyPrefs();
                haptics.click(v);
                buildSettings();
            }));

        settingsCol.addView(sectionLabel("Power"));
        settingsCol.addView(toggleRow("Keep screen awake",
            () -> prefs.keepAwake, v -> prefs.keepAwake = v));
        settingsCol.addView(toggleRow("Idle dim (fullscreen)",
            () -> prefs.idleDim, v -> prefs.idleDim = v));

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        boolean exempt = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        settingsCol.addView(bodyText(exempt
            ? "Battery optimisation: exempt — the foreground link service "
              + "won't be killed in the background."
            : "Battery optimisation may kill the link service in the "
              + "background on some ROMs. Exempt BTPad for a stable link.",
            Design.FAINT, 11.5f));
        if (!exempt) {
            Button batt = btn("Exempt from battery optimisation", v -> {
                try {
                    startActivity(new Intent(
                        Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                } catch (Exception e) {
                    try {
                        startActivity(new Intent(
                            Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                    } catch (Exception ignored) {}
                }
            });
            batt.setLayoutParams(fullWidthLp(8));
            settingsCol.addView(batt);
        }

        settingsCol.addView(sectionLabel("Support BTPad"));
        settingsCol.addView(bodyText(
            "Core BTPad is free, offline and ad-free forever. Pro is a "
            + "one-time " + Entitlement.PRO_PRICE + " unlock (macros, "
            + "presenter extras, more than 2 saved hosts, themes) — and "
            + "it helps me make more tiny, free apps like this.",
            Design.SECONDARY, 12.5f));
        Button proBtn = primaryBtn(Entitlement.isPro(prefs)
            ? "BTPad Pro — unlocked ✓" : "BTPad Pro · " + Entitlement.PRO_PRICE,
            v -> showPro());
        proBtn.setLayoutParams(fullWidthLp(8));
        settingsCol.addView(proBtn);

        settingsCol.addView(sectionLabel("Diagnostics"));
        settingsCol.addView(bodyText(
            "Event log holds lifecycle events only — never keystrokes or "
            + "clipboard text. MACs are masked in the copied report.",
            Design.FAINT, 11.5f));
        LinearLayout diagRow = new LinearLayout(this);
        diagRow.setOrientation(LinearLayout.HORIZONTAL);
        diagRow.setPadding(0, dp(8), 0, 0);
        diagRow.addView(btn("Copy report", v -> copyDiagReport()));
        diagRow.addView(btn("Share report", v -> shareDiagReport()));
        diagRow.addView(btn("Clear log", v -> { Diag.clear(); buildSettings(); }));
        settingsCol.addView(diagRow);
        String log = Diag.dump();
        TextView logView = bodyText(log.isEmpty() ? "(no events yet)" : log,
            Design.FAINT, 10.5f);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setPadding(0, dp(8), 0, 0);
        settingsCol.addView(logView);

        settingsCol.addView(divider());
        Button reset = btn("Reset defaults", v -> {
            prefs.resetDefaults();
            currentProfile = connected != null
                ? prefs.profileFor(connected.getAddress()) : prefs.hostProfile;
            applyPrefs();
            haptics.toggle();
            buildSettings();
            refreshConnectHome();
            toast("Settings reset to defaults.");
        });
        reset.setLayoutParams(fullWidthLp(0));
        settingsCol.addView(reset);
        Button forget = btn("Forget host preferences", v -> {
            prefs.forgetHosts();
            haptics.toggle();
            refreshConnectHome();
            toast("Last host and per-host types forgotten.");
        });
        forget.setLayoutParams(fullWidthLp(8));
        settingsCol.addView(forget);
    }

    /** Pro screen (v3.4): free core forever, one-time Pro + tip jar.
     *  No AdMob / INTERNET. Purchases are NOT wired in this build —
     *  buttons say so honestly instead of faking a purchase. Pro is
     *  only sellable after the compatibility check passes. */
    void showPro() {
        HidService svc = HidService.instance;
        Compat.Result compat = Compat.classify(adapter != null,
            adapter != null && adapter.isEnabled(), hasConnectPerm(),
            svc != null && svc.hid != null, registered,
            svc != null ? svc.registerResult : "not attempted", lastStatus);
        boolean sellable = Entitlement.canSell(compat);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(8), dp(20), dp(8));
        col.addView(bodyText(
            "Free forever: trackpad, keyboard, media, presenter basics, "
            + "edge scroll strips, hold + slide, reconnect, diagnostics. "
            + "No ads, no account, no network.\n\n"
            + "Pro (" + Entitlement.PRO_PRICE + ", lifetime): macro decks, "
            + "presenter extras, more than 2 saved hosts, themes.\n\n"
            + "A little support helps me keep making free apps like this — "
            + "thank you either way. Core stays free regardless.",
            Design.SECONDARY, 13.5f));
        if (!sellable) {
            TextView warn = bodyText(
                "Pro unlocks after the compatibility check passes on this "
                + "phone — I won't sell Pro on a phone that can't run BTPad. ("
                + compat.headline + ")",
                Design.VERMILION, 12.5f);
            warn.setPadding(0, dp(12), 0, 0);
            col.addView(warn);
        }
        Button buy = primaryBtn(Entitlement.isPro(prefs)
            ? "Pro unlocked ✓" : "Unlock Pro · " + Entitlement.PRO_PRICE,
            v -> toast("Play Billing isn't wired in this build yet — "
                + "no purchase made. Pro arrives with the Play launch."));
        buy.setEnabled(sellable && !Entitlement.isPro(prefs));
        buy.setLayoutParams(fullWidthLp(14));
        col.addView(buy);
        TextView tipLabel = sectionLabel("Tip jar — optional, no perks, just thanks");
        tipLabel.setPadding(0, dp(16), 0, dp(4));
        col.addView(tipLabel);
        LinearLayout tips = new LinearLayout(this);
        tips.setOrientation(LinearLayout.HORIZONTAL);
        for (String label : Entitlement.TIP_LABELS) {
            Button tip = btn("Tip " + label,
                v -> toast("Play Billing isn't wired in this build yet — "
                    + "no tip taken. Thank you for considering it."));
            tip.setEnabled(sellable);
            tip.setLayoutParams(new LinearLayout.LayoutParams(0, dp(48), 1f));
            tips.addView(tip);
        }
        col.addView(tips);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(col);
        new AlertDialog.Builder(this)
            .setTitle("BTPad Pro")
            .setView(scroll)
            .setPositiveButton("Close", null)
            .show();
    }

    String diagReportText() {
        HidService svc = HidService.instance;
        Compat.Result compat = Compat.classify(adapter != null,
            adapter != null && adapter.isEnabled(), hasConnectPerm(),
            svc != null && svc.hid != null, registered,
            svc != null ? svc.registerResult : "service not running", lastStatus);
        return Diag.report(
            svc != null ? svc.status : lastStatus,
            svc != null ? svc.registerResult : "service not running",
            svc != null ? svc.lastError : null,
            connected != null ? safeName(connected) : prefs.lastHostName,
            connected != null ? connected.getAddress() : prefs.lastHostMac,
            currentProfile, compat.line());
    }

    void shareDiagReport() {
        Intent send = new Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "BTPad diagnostics")
            .putExtra(Intent.EXTRA_TEXT, diagReportText());
        try {
            startActivity(Intent.createChooser(send, "Share diagnostics"));
            Diag.log("diagnostics shared");
        } catch (Exception e) { toast("No app available to share with."); }
    }

    void copyDiagReport() {
        String report = diagReportText();
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("BTPad diagnostics", report));
            toast("Diagnostics report copied.");
            Diag.log("diagnostics copied");
        }
    }

    LinearLayout toggleRow(String label, BoolRef ref, java.util.function.Consumer<Boolean> setter) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(7), 0, dp(7));
        row.addView(Design.microLabel(this, label, Design.MUTED),
            new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button b = btn(ref.get() ? "On" : "Off", null);
        styleToggle(b, ref.get());
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(64), dp(34)));
        b.setPadding(0, 0, 0, 0);
        b.setOnClickListener(v -> {
            boolean now = !ref.get();
            setter.accept(now);
            b.setText(now ? "On" : "Off");
            styleToggle(b, now);
            applyPrefs();
            haptics.toggle();
        });
        row.addView(b);
        return row;
    }

    void styleToggle(Button b, boolean on) {
        b.setTextColor(on ? AMBER : MUTED);
        b.setBackground(Design.slab(this,
            on ? Design.AMBER_WASH : Design.SURFACE,
            on ? Design.AMBER_LINE : Design.LINE, Design.R_CTRL));
    }

    LinearLayout cycleRow(String label, String value, View.OnClickListener l) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(7), 0, dp(7));
        row.addView(Design.microLabel(this, label, Design.MUTED),
            new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button b = btn(value, l);
        b.setTextColor(AMBER);
        b.setBackground(Design.slab(this, Design.AMBER_WASH,
            Design.AMBER_LINE, Design.R_CTRL));
        b.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)));
        b.setPadding(dp(14), 0, dp(14), 0);
        row.addView(b);
        return row;
    }

    LinearLayout sliderRow(String label, int initial, SliderFn fn) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, dp(8), 0, 0);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Design.microLabel(this, label, Design.MUTED),
            new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView value = Design.readout(this,
            String.format(java.util.Locale.US, "%.2f×", 0.4f + initial * 0.04f), BONE);
        head.addView(value);
        col.addView(head);
        RuledSlider slider = new RuledSlider(this, 40, initial, p -> {
            value.setText(String.format(java.util.Locale.US, "%.2f×", 0.4f + p * 0.04f));
            fn.apply(p);
        });
        slider.setContentDescription(label);
        col.addView(slider, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(36)));
        return col;
    }

    // ---------- About tab ----------
    void buildAbout() {
        aboutCol.removeAllViews();
        TextView title = new TextView(this);
        title.setText("BTPad");
        title.setTextColor(BONE);
        title.setTextSize(26);
        title.setTypeface(Typeface.create("serif", Typeface.NORMAL));
        title.setPadding(0, dp(6), 0, 0);
        aboutCol.addView(title);
        aboutCol.addView(bodyText(
            "This phone becomes a Bluetooth trackpad and keyboard — a real "
            + "HID device, no app needed on the host. iPhone (AssistiveTouch "
            + "cursor), Windows 10/11, Android TV and some Android hosts "
            + "work natively; many Android phones filter combo HID from "
            + "another phone and may refuse — a host-side limit, stated "
            + "plainly below.",
            Design.SECONDARY, 13f));

        aboutCol.addView(sectionLabel("Specification"));
        specRow("Version", "3.5");
        specRow("Profile", "Bluetooth HID combo (mouse + keyboard + media)");
        specRow("Descriptor", "Frozen v3.1 · Mouse 5B · 5 buttons · AC Pan · Keyboard 8B · Consumer 2B");
        specRow("Network", "None — Bluetooth only");
        specRow("Telemetry", "Zero");
        specRow("Made by", "Priyanshu");

        aboutCol.addView(sectionLabel("Compatibility"));
        aboutCol.addView(bodyText(
            "Android TV / some Android hosts — cursor, keyboard, Back/Forward "
            + "buttons and horizontal scroll (AC Pan) are native. Android "
            + "PHONE hosts often filter HID-combo devices from another phone "
            + "(stock and skinned Android alike) and may silently refuse — "
            + "no app-side fix exists for that.\n\n"
            + "iOS 13+ — cursor needs AssistiveTouch ON "
            + "(Settings > Accessibility > Touch); keyboard works without it. "
            + "AssistiveTouch ignores AC Pan and mouse buttons 4/5, so BTPad "
            + "uses Shift+Wheel for horizontal scroll and Cmd+[ / Cmd+] for "
            + "Back/Forward there. Pinch-zoom is Cmd+= / Cmd−, some apps only.\n\n"
            + "Windows 10/11 — native HID combo, no driver/app. Pair from "
            + "the Windows side (Settings > Bluetooth & devices > Add "
            + "device). Back/Forward buttons and AC Pan horizontal scroll "
            + "are native; near-linear pointer gain (Windows adds its own "
            + "acceleration), Win shortcuts + presenter in Media mode, "
            + "UK/India keyboard layouts in Settings. The link drops in "
            + "Modern Standby and reconnects on wake; waking the PC needs "
            + "the adapter allowed to wake it (Device Manager power "
            + "settings) — BTPad cannot force that.\n\n"
            + "This phone must expose Bluetooth HID device mode. Some firmware "
            + "ships profile_supported_hid_device=false (seen on ColorOS "
            + "builds, incl. Realme X7 5G): registerApp then refuses and only "
            + "a system update or root can change the flag. BTPad reports "
            + "that honestly instead of pretending.", Design.SECONDARY, 12.5f));

        aboutCol.addView(sectionLabel("Troubleshooting"));
        aboutCol.addView(bodyText(
            "• Horizontal scroll or Back does nothing after updating from "
            + "older than v3.1? Forget this device on the host, then re-pair "
            + "— hosts cache the old descriptor. From v3.1 the descriptor is "
            + "frozen; no re-pair needed.\n"
            + "• Link drops when you switch apps? Exempt BTPad from battery "
            + "optimisation (Settings > Power).\n"
            + "• Stuck key/button? Notification > Resync, or disconnect.\n"
            + "• Still no horizontal scroll? Try Settings > Horizontal scroll "
            + "mode (Auto / AC Pan / Shift+Wheel / Both).\n"
            + "• Host can't find the phone? Make discoverable, pair from the "
            + "host side.\n"
            + "• No cursor on iPhone? AssistiveTouch is off.\n"
            + "• Windows stale/weird after an update? Remove BTPad in "
            + "Windows Bluetooth settings and re-pair once — Windows "
            + "caches HID descriptors by address. Wrong symbols on "
            + "Windows? Settings > Keyboard layout (US/UK/India).\n"
            + "• Registration refused? Toggle Bluetooth off/on or restart this "
            + "phone, then Retry. If it persists, the firmware blocks HID "
            + "device mode.", Design.SECONDARY, 12.5f));

        aboutCol.addView(sectionLabel("What's new in 3.5"));
        aboutCol.addView(bodyText(
            "Windows host support: Windows profile (near-linear 0.9x "
            + "pointer, touchscreen scroll + drag-lock defaults, native "
            + "AC Pan horizontal scroll and Back/Forward), Win+D/E/Tab/L, "
            + "stateful Alt+Tab, snip, Task Manager, Alt+F4, PowerPoint "
            + "presenter extras (Shift+F5, white screen, laser), Win key "
            + "on the keyboard, US/UK/English-India layouts. The frozen "
            + "descriptor already carried AC Pan, so Windows needed no "
            + "descriptor change — no re-pairing on any host.",
            Design.SECONDARY, 12.5f));
        aboutCol.addView(sectionLabel("What's new in 3.4"));
        aboutCol.addView(bodyText(
            "Bottom-edge horizontal scroll strip mirroring the right-edge "
            + "vertical one, hold-one-finger + slide-the-other drag, and "
            + "the support model: core free/offline/ad-free forever, "
            + "one-time Pro + tip jar (Play Billing at launch; not wired "
            + "in this build, no ads, no network). Descriptor unchanged "
            + "— no re-pairing.",
            Design.SECONDARY, 12.5f));
        aboutCol.addView(sectionLabel("What's new in 3.3"));
        aboutCol.addView(bodyText(
            "Compatibility checker with an honest verdict on this phone, "
            + "shareable diagnostics report, capped auto-reconnect with "
            + "jitter, 12ms report coalescing that never drops clicks or "
            + "keys, all-keys-up on screen-off, fewer permissions (no "
            + "Bluetooth scan), edge-to-edge + predictive back, target "
            + "Android 16. Descriptor unchanged — no re-pairing.",
            Design.SECONDARY, 12.5f));
        aboutCol.addView(sectionLabel("What's new in 3.2"));
        aboutCol.addView(bodyText(
            "Foreground link service (survives app-switch/lock) with "
            + "Disconnect/Resync notification, auto-reconnect with backoff, "
            + "Quick Settings tile, frozen descriptor, stuck-key resync, "
            + "clipboard typing, phone-keyboard relay, media/presenter mode "
            + "with volume-key slides, gesture cheat sheet, edge scroll "
            + "strip, pinch-zoom, per-device settings, diagnostics report.",
            Design.SECONDARY, 12.5f));
        aboutCol.addView(sectionLabel("Credits"));
        aboutCol.addView(bodyText(
            "Architecture patterns studied from open-source HID apps: "
            + "Linkpad, BlueSlate, KeyboardIni, AirDeck (MIT) and FluxPad "
            + "(Apache-2.0) — patterns reimplemented in BTPad's own code; "
            + "no code copied. Bluke (AGPL) contributed feature ideas only. "
            + "Gesture/keyboard foundations from Claude, constants/design "
            + "from Antigravity.",
            Design.SECONDARY, 12.5f));
        Button replay = btn("Replay tutorial", v -> showTutorial(0));
        replay.setLayoutParams(fullWidthLp(18));
        aboutCol.addView(replay);
    }

    void specRow(String k, String v) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(6), 0, dp(6));
        row.addView(Design.microLabel(this, k, Design.FAINT),
            new LinearLayout.LayoutParams(dp(110), LinearLayout.LayoutParams.WRAP_CONTENT));
        row.addView(bodyText(v, Design.BONE, 12.5f),
            new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        aboutCol.addView(row);
        View line = new View(this);
        line.setBackgroundColor(Design.LINE_SUBTLE);
        aboutCol.addView(line, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1) / 2)));
    }

    // ---------- First-launch tutorial (4 pages, skippable, replayable) ----------
    FrameLayout tutorialOverlay;
    int tutPage = 0;

    void showTutorial(int page) {
        tutPage = page;
        if (tutorialOverlay == null) {
            tutorialOverlay = new FrameLayout(this);
            tutorialOverlay.setBackgroundColor(BG);
            frame.addView(tutorialOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        tutorialOverlay.removeAllViews();
        tutorialOverlay.setVisibility(View.VISIBLE);
        tutorialOverlay.bringToFront();

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(24), dp(36), dp(24), dp(24));
        tutorialOverlay.addView(col, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        col.addView(Design.microLabel(this, "BTPad · Setup", Design.FAINT));
        // Progress segments
        LinearLayout segs = new LinearLayout(this);
        segs.setOrientation(LinearLayout.HORIZONTAL);
        segs.setPadding(0, dp(14), 0, dp(22));
        for (int i = 0; i < 4; i++) {
            View seg = new View(this);
            seg.setBackgroundColor(i <= tutPage ? AMBER : Design.LINE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(3), 1f);
            lp.setMargins(0, 0, i < 3 ? dp(6) : 0, 0);
            segs.addView(seg, lp);
        }
        col.addView(segs);

        String[] titles = {
            "Your phone,\nas a trackpad.",
            "What will it\ncontrol?",
            "Pair once,\nconnect in a tap.",
            "Gestures worth\nknowing."};
        TextView title = new TextView(this);
        title.setText(titles[tutPage]);
        title.setTextColor(BONE);
        title.setTextSize(30);
        title.setTypeface(Typeface.create("serif", Typeface.NORMAL));
        title.setLineSpacing(0, 1.1f);
        col.addView(title);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, dp(18), 0, 0);
        col.addView(body, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        if (tutPage == 0) {
            body.addView(bodyText(
                "BTPad turns this Android into a real Bluetooth mouse and "
                + "keyboard — for an iPhone, a Windows PC, Android TV or "
                + "some Android hosts. No app on the host, nothing over "
                + "the network, "
                + "zero telemetry.\n\n"
                + "The trackpad and keyboard appear only once you're connected.",
                Design.SECONDARY, 14f));
        } else if (tutPage == 1) {
            body.addView(bodyText(
                "Pick the host type. You can change it later in Settings, and "
                + "each paired device remembers its own.", Design.SECONDARY, 14f));
            LinearLayout hostRow = new LinearLayout(this);
            hostRow.setOrientation(LinearLayout.HORIZONTAL);
            hostRow.setPadding(0, dp(16), 0, 0);
            hostRow.addView(hostBtn("iOS", Prefs.HOST_IOS));
            hostRow.addView(hostBtn("Android", Prefs.HOST_ANDROID));
            hostRow.addView(hostBtn("Windows", Prefs.HOST_WINDOWS));
            body.addView(hostRow);
            TextView hint = bodyText(prefs.hostProfile == Prefs.HOST_IOS
                ? "iPhone cursor needs AssistiveTouch ON (Accessibility > Touch)."
                : prefs.hostProfile == Prefs.HOST_WINDOWS
                ? "Windows 10/11 is native — pair from the PC side, "
                  + "no driver or app needed."
                : "Android TV / some Android hosts are native; many Android "
                  + "phones filter combo HID and may refuse.",
                Design.FAINT, 12f);
            hint.setPadding(0, dp(12), 0, 0);
            body.addView(hint);
        } else if (tutPage == 2) {
            body.addView(bodyText(prefs.hostProfile == Prefs.HOST_IOS
                ? "1. Tap Make discoverable on the Control tab.\n"
                  + "2. iPhone: Settings > Bluetooth > tap this phone.\n"
                  + "3. Turn ON AssistiveTouch for the cursor.\n"
                  + "4. Back here, tap your iPhone under Paired hosts."
                : prefs.hostProfile == Prefs.HOST_WINDOWS
                ? "1. Tap Make discoverable on the Control tab.\n"
                  + "2. PC: Settings > Bluetooth & devices > Add device "
                  + "> Bluetooth.\n"
                  + "3. Tap BTPad to pair.\n"
                  + "4. Back here, tap the PC under Paired hosts."
                : "1. Tap Make discoverable on the Control tab.\n"
                  + "2. Host: Settings > Connected devices > Pair new device.\n"
                  + "3. Tap this phone to pair. (Android phone hosts may "
                  + "filter combo HID — TV/some hosts work best.)\n"
                  + "4. Back here, tap the host under Paired hosts.",
                Design.SECONDARY, 14f));
            tutCapLabel = bodyText("Capability check: " + lastStatus,
                lastStatusColor == EMBER ? Design.VERMILION : Design.SECONDARY, 12f);
            tutCapLabel.setPadding(0, dp(18), 0, 0);
            body.addView(tutCapLabel);
        } else {
            tutCapLabel = null;
            body.addView(bodyText(
                "Tap — click · Double-tap — open\n"
                + "Tap, touch again, move — drag\n"
                + "Two fingers tap — right-click\n"
                + "Two fingers drag — scroll like a touchscreen, vertical & "
                + "horizontal · Pinch — zoom\n"
                + "Right edge strip — vertical scroll · Bottom strip — horizontal\n"
                + "Hold one finger, slide the other — drag\n"
                + "Click strip — Left / Right / Back / Fwd\n"
                + "Modes — Pad / Keys / Media (presenter) / Type (clipboard + "
                + "phone keyboard relay)\n\n"
                + "The link survives app-switch and lock; add the Quick "
                + "Settings tile for one-tap reconnect. Full list: Gestures "
                + "button while connected.",
                Design.SECONDARY, 14f));
        }
        if (tutPage != 2) tutCapLabel = null;

        // Footer: Skip | Back | Next / Grant & continue
        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        TextView skip = Design.microLabel(this, "Skip", Design.MUTED);
        skip.setPadding(dp(4), dp(12), dp(16), dp(12));
        skip.setOnClickListener(v -> finishTutorial());
        foot.addView(skip);
        View spacer = new View(this);
        foot.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        if (tutPage > 0) {
            Button back = btn("Back", v -> showTutorial(tutPage - 1));
            back.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(44)));
            back.setPadding(dp(18), 0, dp(18), 0);
            foot.addView(back);
        }
        boolean last = tutPage == 3;
        Button next = primaryBtn(last
            ? (hasConnectPerm() ? "Continue" : "Grant & continue") : "Next",
            v -> {
                haptics.tab();
                if (last) finishTutorial();
                else showTutorial(tutPage + 1);
            });
        next.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, dp(44)));
        next.setPadding(dp(22), 0, dp(22), 0);
        foot.addView(next);
        col.addView(foot);
    }

    void finishTutorial() {
        prefs.tutorialDone = true;
        prefs.save();
        tutCapLabel = null;
        if (tutorialOverlay != null) tutorialOverlay.setVisibility(View.GONE);
        if (!hasConnectPerm()) requestPerms();
        else initHid();
        refreshConnectHome();
    }

    // ---------- trackpad surface: drafting-desk instrument ----------
    class TrackpadView extends View {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        float[] contacts = new float[0];
        boolean dragging, tapPending;

        TrackpadView(Context c) {
            super(c);
            engine.setListener(new TrackpadEngine.Listener() {
                public void onState(boolean d, boolean p) {
                    dragging = d; tapPending = p; invalidate();
                }
                public void onGesture(String badge) { hudBadge = badge; invalidate(); }
            });
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            float radius = fullscreen ? 0 : dp(Design.R_SLAB);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Design.PAD);
            canvas.drawRoundRect(0, 0, w, h, radius, radius, paint);

            float pitch = dp(22), margin = dp(22);
            paint.setColor(Design.LINE_SUBTLE);
            for (float x = margin; x < w - dp(6); x += pitch)
                for (float y = margin; y < h - dp(6); y += pitch)
                    canvas.drawCircle(x, y, Math.max(1f, dp(1) * 0.8f), paint);

            int i = 0;
            for (float x = margin; x < w - dp(6); x += pitch, i++) {
                boolean near = false;
                for (int k = 0; k + 1 < contacts.length; k += 2)
                    if (Math.abs(contacts[k] - x) < pitch / 2) near = true;
                paint.setColor(near ? Design.AMBER : Design.LINE_STRONG);
                float len = dp(i % 4 == 0 ? 10 : 6);
                canvas.drawRect(x - dp(1) / 2f, 0, x + dp(1) / 2f, len, paint);
            }
            i = 0;
            for (float y = margin; y < h - dp(6); y += pitch, i++) {
                boolean near = false;
                for (int k = 0; k + 1 < contacts.length; k += 2)
                    if (Math.abs(contacts[k + 1] - y) < pitch / 2) near = true;
                paint.setColor(near ? Design.AMBER : Design.LINE_STRONG);
                float len = dp(i % 4 == 0 ? 10 : 6);
                canvas.drawRect(0, y - dp(1) / 2f, len, y + dp(1) / 2f, paint);
            }

            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, dp(1) * 1.5f));
            paint.setColor(contacts.length > 0 ? Design.AMBER : Design.LINE_STRONG);
            float in = dp(10), arm = dp(18);
            canvas.drawLine(in, in + arm, in, in, paint);
            canvas.drawLine(in, in, in + arm, in, paint);
            canvas.drawLine(w - in - arm, in, w - in, in, paint);
            canvas.drawLine(w - in, in, w - in, in + arm, paint);
            canvas.drawLine(in, h - in - arm, in, h - in, paint);
            canvas.drawLine(in, h - in, in + arm, h - in, paint);
            canvas.drawLine(w - in - arm, h - in, w - in, h - in, paint);
            canvas.drawLine(w - in, h - in - arm, w - in, h - in, paint);

            if (!fullscreen) {
                paint.setColor(Design.LINE);
                paint.setStrokeWidth(Math.max(1f, dp(1)));
                canvas.drawRoundRect(dp(1) / 2f, dp(1) / 2f, w - dp(1) / 2f, h - dp(1) / 2f,
                    radius, radius, paint);
            }
            paint.setStyle(Paint.Style.FILL);

            for (int k = 0; k + 1 < contacts.length; k += 2) {
                float x = contacts[k], y = contacts[k + 1];
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, dp(1)));
                paint.setColor(Color.argb(200, 233, 161, 59));
                canvas.drawCircle(x, y, dp(16), paint);
                float gap = dp(5), ext = dp(24);
                canvas.drawLine(x - ext, y, x - gap, y, paint);
                canvas.drawLine(x + gap, y, x + ext, y, paint);
                canvas.drawLine(x, y - ext, x, y - gap, paint);
                canvas.drawLine(x, y + gap, x, y + ext, paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Design.AMBER);
                canvas.drawCircle(x, y, dp(2), paint);
            }

            if (prefs.edgeScroll) {
                float stripW = dp(36);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Design.WELL);
                canvas.drawRect(w - stripW, 0, w, h, paint);
                paint.setColor(Design.LINE_STRONG);
                canvas.drawRect(w - stripW, 0, w - stripW + Math.max(1f, dp(1)), h, paint);
                paint.setColor(Design.FAINT);
                for (float y = dp(28); y < h - dp(10); y += dp(22))
                    canvas.drawRect(w - stripW / 2 - dp(6), y,
                        w - stripW / 2 + dp(6), y + Math.max(1f, dp(1)), paint);
                paint.setTextSize(dp(9));
                paint.setTypeface(Typeface.MONOSPACE);
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setColor(Design.MUTED);
                canvas.save();
                canvas.rotate(90, w - stripW / 2, h / 2f);
                canvas.drawText("SCROLL", w - stripW / 2, h / 2f, paint);
                canvas.restore();
                paint.setTextAlign(Paint.Align.LEFT);
            }

            if (prefs.edgeScrollH) {
                float stripH = dp(36);
                float right = prefs.edgeScroll ? w - dp(36) : w;
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Design.WELL);
                canvas.drawRect(0, h - stripH, right, h, paint);
                paint.setColor(Design.LINE_STRONG);
                canvas.drawRect(0, h - stripH, right,
                    h - stripH + Math.max(1f, dp(1)), paint);
                paint.setColor(Design.FAINT);
                for (float x = dp(28); x < right - dp(10); x += dp(22))
                    canvas.drawRect(x, h - stripH / 2 - dp(6),
                        x + Math.max(1f, dp(1)), h - stripH / 2 + dp(6), paint);
                paint.setTextSize(dp(9));
                paint.setTypeface(Typeface.MONOSPACE);
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setColor(Design.MUTED);
                canvas.drawText("H-SCROLL", right / 2f,
                    h - stripH / 2 + dp(3), paint);
                paint.setTextAlign(Paint.Align.LEFT);
            }

            float bx = dp(16), by = dp(16);
            if (dragging) bx = badge(canvas, "DRAG", bx, by, Design.AMBER, Design.INK_ON_AMBER, 0);
            else if (tapPending) bx = badge(canvas, "TAP", bx, by,
                Design.AMBER_WASH, Design.AMBER, Design.AMBER_LINE);
            if (!hudBadge.isEmpty() && !dragging)
                bx = badge(canvas, hudBadge, bx, by,
                    Design.AMBER_WASH, Design.AMBER, Design.AMBER_LINE);
            else if (contacts.length >= 4) bx = badge(canvas, GestureTable.SCROLL.badge, bx, by,
                Design.AMBER_WASH, Design.AMBER, Design.AMBER_LINE);
            if (capsState) bx = badge(canvas, "CAPS", bx, by,
                Design.AMBER_WASH, Design.AMBER, Design.AMBER_LINE);
            if (engine.quarterTurns != 0)
                badge(canvas, AXIS_LABEL[axisIndex].replace("Axis · ", "AXIS ").toUpperCase(),
                    bx, by, Design.SURFACE, Design.BONE, Design.LINE);
        }

        float badge(Canvas canvas, String text, float x, float y,
                    int fill, int fg, int stroke) {
            paint.setTextSize(dp(10));
            paint.setTypeface(Typeface.MONOSPACE);
            paint.setLetterSpacing(0.14f);
            paint.setTextAlign(Paint.Align.LEFT);
            float w = paint.measureText(text) + dp(16), h = dp(22);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(fill);
            canvas.drawRoundRect(x, y, x + w, y + h, dp(2), dp(2), paint);
            if (stroke != 0) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, dp(1)));
                paint.setColor(stroke);
                canvas.drawRoundRect(x, y, x + w, y + h, dp(2), dp(2), paint);
                paint.setStyle(Paint.Style.FILL);
            }
            paint.setColor(fg);
            Paint.FontMetrics fm = paint.getFontMetrics();
            canvas.drawText(text, x + dp(8), y + h / 2 - (fm.ascent + fm.descent) / 2, paint);
            paint.setLetterSpacing(0f);
            return x + w + dp(6);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            int n = e.getPointerCount();
            if (e.getActionMasked() == MotionEvent.ACTION_UP
                    || e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                contacts = new float[0];
            } else {
                contacts = new float[n * 2];
                for (int k = 0; k < n; k++) {
                    contacts[k * 2] = e.getX(k);
                    contacts[k * 2 + 1] = e.getY(k);
                }
            }
            boolean handled = engine.onTouch(this, e);
            invalidate();
            return handled;
        }
    }
}
