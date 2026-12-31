package com.priyanshu.btpad;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHidDevice;
import android.bluetooth.BluetoothHidDeviceAppQosSettings;
import android.bluetooth.BluetoothHidDeviceAppSdpSettings;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * Foreground service (connectedDevice) owning the HID proxy,
 * registration ladder, connection, auto-reconnect and report exit
 * point. Survives app-switch / rotation / screen-lock; the Activity
 * only observes state and sends input. Notification carries
 * Disconnect + Resync actions.
 * Pattern: Linkpad/AirDeck foreground HID service (MIT, pattern).
 * Auto-reconnect: wanted-flag separates user disconnect from drop;
 * backoff 2/5/10/20/40s; iOS hosts need manual reconnect after 2
 * failed attempts (iOS often refuses HID-initiated reconnect).
 */
@SuppressLint("MissingPermission")
public class HidService extends Service {
    static final String ACTION_START = "com.priyanshu.btpad.START";
    static final String ACTION_DISCONNECT = "com.priyanshu.btpad.DISCONNECT";
    static final String ACTION_RESYNC = "com.priyanshu.btpad.RESYNC";
    static final String ACTION_RECONNECT = "com.priyanshu.btpad.RECONNECT";
    static final String ACTION_CONNECT = "com.priyanshu.btpad.CONNECT";
    static final String EXTRA_MAC = "mac";
    private static final String CHANNEL = "btpad_link";
    private static final int NOTIF_ID = 41;
    private static final long[] BACKOFF_MS = {2000, 5000, 10000, 20000, 40000};
    private static final int MAX_RECONNECT_FAILS = 8;  // then manual, no battery drain
    enum LinkState { IDLE, REGISTERING, READY, CONNECTING, CONNECTED, RECONNECT_WAIT, FAULT }
    volatile LinkState linkState = LinkState.IDLE;

    /** Single report exit point, shared with Activity input surfaces. */
    static final HidOut OUT = new HidOut();
    static volatile HidService instance;

    interface Listener { void onServiceState(); }
    private static final List<Listener> LISTENERS = new ArrayList<>();
    static void addListener(Listener l) { if (!LISTENERS.contains(l)) LISTENERS.add(l); }
    static void removeListener(Listener l) { LISTENERS.remove(l); }

    // ---- observable state (read by Activity / tile) ----
    BluetoothAdapter adapter;
    BluetoothHidDevice hid;
    BluetoothDevice connected;
    BluetoothDevice connecting;
    boolean registered = false;
    boolean capsState = false;
    int currentProfile = Prefs.HOST_IOS;
    String status = "Starting…";
    int statusColor = Design.AMBER;
    String registerResult = "not attempted";
    String lastError = null;
    int resyncCount = 0;

    private Prefs prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean wanted = false;          // user wants a link
    private String wantedMac = "";
    private int reconnectFails = 0;
    private Runnable reconnectTask;

    // Registration ladder (v1.2, kept): combo/keyboard/mouse × QoS variants.
    private int hidAttempt = 0;
    private boolean hidStarting = false;
    private Runnable hidTimeout;
    private static final int MAX_HID_ATTEMPTS = 3;
    private static final byte[] REG_SUBCLASS = {
        BluetoothHidDevice.SUBCLASS1_COMBO, BluetoothHidDevice.SUBCLASS1_COMBO,
        BluetoothHidDevice.SUBCLASS1_COMBO, BluetoothHidDevice.SUBCLASS1_KEYBOARD,
        BluetoothHidDevice.SUBCLASS1_MOUSE };
    private static final boolean[] REG_USE_QOS = { true, true, false, true, true };
    private static final String[] REG_LABEL = {
        "combo + QoS", "combo + QoS (after unregister)", "combo + null QoS",
        "keyboard + QoS", "mouse + QoS" };
    private static final long[] REG_DELAY_MS = { 0, 250, 1500, 3000, 3000 };
    private int regAttempt = 0;
    private boolean regInFlight = false;
    private boolean expectUnregister = false;
    private Runnable regWatchdog;
    private final Executor hidExecutor = Executors.newSingleThreadExecutor();

    static void start(Context c, String action) {
        Intent i = new Intent(c, HidService.class).setAction(action);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception e) {
            Diag.log("service start failed: " + e.getClass().getSimpleName());
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        prefs = new Prefs(this);
        currentProfile = prefs.hostProfile;
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm != null ? bm.getAdapter() : null;
        createChannel();
        startForegroundCompat(buildNotification());
        // All-keys-up on screen-off too (pause/disconnect/unplug already do).
        registerReceiver(screenOffReceiver, new IntentFilter(Intent.ACTION_SCREEN_OFF));
        Diag.log("service created");
        if (adapter == null) {
            setStatus("Profile unsupported: no Bluetooth adapter on this device.",
                Design.VERMILION);
        } else {
            initHid();
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (action == null) action = ACTION_START;
        switch (action) {
            case ACTION_DISCONNECT:
                userDisconnect();
                break;
            case ACTION_RESYNC:
                resync("notification");
                break;
            case ACTION_RECONNECT:
                reconnectLast();
                break;
            case ACTION_CONNECT: {
                String mac = intent.getStringExtra(EXTRA_MAC);
                BluetoothDevice dev = findBonded(mac);
                if (dev != null) connectTo(dev);
                break;
            }
            default:
                if (adapter != null && hid == null) initHid();
                else if (hid != null && !registered && !regInFlight) registerApp();
                break;
        }
        updateNotification();
        notifyListeners();
        return START_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private final BroadcastReceiver screenOffReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            OUT.releaseAll();
            Diag.log("screen off: all keys/buttons released");
        }
    };

    @Override public void onDestroy() {
        Diag.log("service destroyed");
        try { unregisterReceiver(screenOffReceiver); } catch (Exception ignored) {}
        cancelReconnect();
        OUT.releaseAll();
        expectUnregister = true;
        try {
            if (hid != null) {
                hid.unregisterApp();
                if (adapter != null)
                    adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid);
            }
        } catch (Exception ignored) {}
        if (instance == this) instance = null;
        super.onDestroy();
    }

    // ---------- public control (Activity / tile) ----------
    void connectTo(BluetoothDevice dev) {
        wanted = true;
        wantedMac = dev.getAddress();
        reconnectFails = 0;
        cancelReconnect();
        currentProfile = prefs.profileFor(dev.getAddress());
        Diag.log("connect requested " + Diag.mask(dev.getAddress()));
        if (hid == null) { setStatus("Restarting HID service…", Design.AMBER); initHid(); return; }
        if (!registered) {
            setStatus(regInFlight
                ? "Registering HID… attempt " + regAttempt + " of " + REG_LABEL.length
                : "HID not registered yet — registering…", Design.AMBER);
            registerApp();
            return;
        }
        doConnect(dev);
    }

    private void doConnect(BluetoothDevice dev) {
        connecting = dev;
        linkState = LinkState.CONNECTING;
        boolean ok;
        try { ok = hid.connect(dev); }
        catch (Exception e) { ok = false; lastError = "connect(): " + e.getMessage(); }
        setStatus(ok ? "Connecting to " + safeName(dev) + "…"
                     : "connect() refused for " + safeName(dev)
                       + ". Try pairing again from the host side.",
                  ok ? Design.AMBER : Design.VERMILION);
        if (!ok) { connecting = null; scheduleReconnect("connect refused"); }
        notifyListeners();
        updateNotification();
    }

    void reconnectLast() {
        BluetoothDevice dev = findBonded(prefs.lastHostMac);
        if (dev == null) {
            setStatus("No last host to reconnect to. Pair a host first.", Design.AMBER);
            notifyListeners();
            return;
        }
        connectTo(dev);
    }

    void userDisconnect() {
        wanted = false;
        cancelReconnect();
        Diag.log("user disconnect");
        if (connecting != null && hid != null) {
            try { hid.disconnect(connecting); } catch (Exception ignored) {}
            connecting = null;
        }
        if (connected != null && hid != null) {
            try { hid.disconnect(connected); } catch (Exception ignored) {}
            setStatus("Disconnecting…", Design.AMBER);
        } else {
            setStatus("Disconnected.", Design.AMBER);
        }
        OUT.releaseAll();
        notifyListeners();
        updateNotification();
    }

    void cancelConnecting() {
        wanted = false;
        cancelReconnect();
        if (connecting != null && hid != null) {
            try { hid.disconnect(connecting); } catch (Exception ignored) {}
        }
        connecting = null;
        setStatus("Connection cancelled.", Design.AMBER);
        notifyListeners();
        updateNotification();
    }

    void resync(String source) {
        OUT.resync();
        resyncCount++;
        Diag.log("resync (" + source + ")");
        notifyListeners();
    }

    void retryRegistration() {
        Diag.log("retry registration");
        if (adapter != null && !adapter.isEnabled()) {
            setStatus("Bluetooth is OFF. Turn it on, then tap Retry.", Design.VERMILION);
            notifyListeners();
            return;
        }
        if (hid == null) initHid();
        else if (!registered) registerApp();
    }

    BluetoothDevice findBonded(String mac) {
        if (mac == null || mac.isEmpty() || adapter == null) return null;
        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null)
                for (BluetoothDevice d : bonded)
                    if (mac.equals(d.getAddress())) return d;
        } catch (SecurityException ignored) {}
        return null;
    }

    String safeName(BluetoothDevice d) {
        if (d == null) return "";
        try { String n = d.getName(); return n != null ? n : d.getAddress(); }
        catch (SecurityException e) { return d.getAddress(); }
    }

    // ---------- auto-reconnect state machine ----------
    private void scheduleReconnect(String why) {
        prefs = new Prefs(this);   // pick up toggle changes
        if (!wanted || !prefs.autoReconnect) return;
        if (wantedMac == null || wantedMac.isEmpty()) return;
        reconnectFails++;
        int profile = prefs.profileFor(wantedMac);
        if (profile == Prefs.HOST_IOS && reconnectFails > 2) {
            // iOS often refuses HID-initiated reconnect; stop and say so.
            setStatus("Auto-reconnect stopped: iPhone needs a manual reconnect. "
                + "Tap your iPhone under Paired hosts (or in iPhone Bluetooth settings).",
                Design.AMBER);
            Diag.log("auto-reconnect gave up (iOS manual)");
            notifyListeners();
            updateNotification();
            return;
        }
        if (reconnectFails > MAX_RECONNECT_FAILS) {
            linkState = LinkState.READY;
            setStatus("Auto-reconnect stopped after " + MAX_RECONNECT_FAILS
                + " attempts. Tap the host under Paired hosts to reconnect manually.",
                Design.AMBER);
            Diag.log("auto-reconnect gave up (cap)");
            notifyListeners(); updateNotification();
            return;
        }
        long base = BACKOFF_MS[Math.min(reconnectFails - 1, BACKOFF_MS.length - 1)];
        long delay = base + (long) (Math.random() * 1000);  // jitter, capped by table
        linkState = LinkState.RECONNECT_WAIT;
        Diag.log("auto-reconnect in " + (delay / 1000) + "s (" + why
            + ", fail " + reconnectFails + ")");
        setStatus("Link lost. Auto-reconnecting in " + (delay / 1000) + "s…",
            Design.AMBER);
        cancelReconnect();
        reconnectTask = () -> {
            reconnectTask = null;
            if (!wanted || connected != null) return;
            BluetoothDevice dev = findBonded(wantedMac);
            if (dev == null) { Diag.log("auto-reconnect: host not bonded"); return; }
            if (hid == null || !registered) { initHid(); scheduleReconnect("hid not ready"); return; }
            doConnect(dev);
        };
        handler.postDelayed(reconnectTask, delay);
        notifyListeners();
        updateNotification();
    }

    private void cancelReconnect() {
        if (reconnectTask != null) { handler.removeCallbacks(reconnectTask); reconnectTask = null; }
    }

    // ---------- HID proxy + registration ladder ----------
    void initHid() {
        if (adapter == null) {
            setStatus("Profile unsupported: no Bluetooth adapter on this device.",
                Design.VERMILION);
            return;
        }
        if (hid != null) { if (!registered) registerApp(); return; }
        if (hidStarting) return;
        if (!adapter.isEnabled()) {
            setStatus("Bluetooth is OFF. Turn it on to start HID.", Design.VERMILION);
            notifyListeners();
            return;
        }
        hidAttempt = 0;
        startHidAttempt();
    }

    private void startHidAttempt() {
        hidAttempt++;
        hidStarting = true;
        setStatus("Starting HID service… (attempt " + hidAttempt + " of "
            + MAX_HID_ATTEMPTS + ")", Design.AMBER);
        boolean ok;
        try {
            ok = adapter.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    cancelHidTimeout();
                    hidStarting = false;
                    hid = (BluetoothHidDevice) proxy;
                    OUT.hid = hid;
                    Diag.log("HID proxy connected");
                    setStatus("HID service connected. Registering BTPad…", Design.AMBER);
                    registerApp();
                }
                public void onServiceDisconnected(int profile) {
                    cancelHidTimeout();
                    hidStarting = false;
                    hid = null; registered = false; connected = null; connecting = null;
                    OUT.hid = null; OUT.host = null;
                    regInFlight = false; cancelRegWatchdog();
                    Diag.log("HID proxy disconnected");
                    setStatus("HID service disconnected. Tap Retry to restart it.",
                        Design.VERMILION);
                    notifyListeners();
                    updateNotification();
                    scheduleReconnect("proxy lost");
                }
            }, BluetoothProfile.HID_DEVICE);
        } catch (SecurityException e) {
            hidStarting = false;
            lastError = e.getMessage();
            setStatus("Waiting for permission: " + e.getMessage(), Design.VERMILION);
            notifyListeners();
            return;
        }
        if (!ok) {
            hidStarting = false;
            if (hidAttempt < MAX_HID_ATTEMPTS) {
                handler.postDelayed(this::startHidAttempt, 1500);
            } else {
                registerResult = "getProfileProxy(HID_DEVICE) refused";
                lastError = registerResult;
                setStatus("Profile unsupported: getProfileProxy(HID_DEVICE) returned false "
                    + "after " + MAX_HID_ATTEMPTS + " attempts. This phone's Bluetooth "
                    + "stack does not offer HID device mode.", Design.VERMILION);
                Diag.log("HID proxy refused");
                notifyListeners();
                updateNotification();
            }
            return;
        }
        cancelHidTimeout();
        hidTimeout = () -> {
            if (hid != null) return;
            hidStarting = false;
            if (hidAttempt < MAX_HID_ATTEMPTS) startHidAttempt();
            else {
                registerResult = "HID service never connected";
                lastError = registerResult;
                setStatus("Profile unsupported: HID service never connected after "
                    + MAX_HID_ATTEMPTS + " attempts (5s each). Firmware may ship "
                    + "profile_supported_hid_device=false (some ColorOS builds).",
                    Design.VERMILION);
                Diag.log("HID proxy timeout");
                notifyListeners();
                updateNotification();
            }
        };
        handler.postDelayed(hidTimeout, 5000);
    }

    private void cancelHidTimeout() {
        if (hidTimeout != null) { handler.removeCallbacks(hidTimeout); hidTimeout = null; }
    }

    void registerApp() {
        if (hid == null) { initHid(); return; }
        if (registered || regInFlight) return;
        regAttempt = 0;
        scheduleRegAttempt();
    }

    private void scheduleRegAttempt() {
        regAttempt++;
        regInFlight = true;
        long delay = REG_DELAY_MS[regAttempt - 1];
        if (delay > 0) {
            setStatus("Registering HID… attempt " + regAttempt + " of " + REG_LABEL.length
                + " (" + REG_LABEL[regAttempt - 1] + ") in " + (delay / 1000.0) + "s…",
                Design.AMBER);
            handler.postDelayed(this::doRegAttempt, delay);
        } else doRegAttempt();
        notifyListeners();
    }

    private void doRegAttempt() {
        if (hid == null) { regInFlight = false; initHid(); return; }
        if (registered) { regInFlight = false; return; }
        int n = regAttempt;
        String label = REG_LABEL[n - 1];
        setStatus("Registering HID… attempt " + n + " of " + REG_LABEL.length
            + " (" + label + ")…", Design.AMBER);
        try {
            expectUnregister = true;
            try { hid.unregisterApp(); } catch (Exception ignored) {}
            BluetoothHidDeviceAppSdpSettings sdp = new BluetoothHidDeviceAppSdpSettings(
                "BTPad", "Bluetooth trackpad and keyboard", "Priyanshu",
                REG_SUBCLASS[n - 1], Descriptor.DESCRIPTOR);
            BluetoothHidDeviceAppQosSettings qos = REG_USE_QOS[n - 1]
                ? new BluetoothHidDeviceAppQosSettings(
                    BluetoothHidDeviceAppQosSettings.SERVICE_BEST_EFFORT,
                    800, 9, 0, 11250, BluetoothHidDeviceAppQosSettings.MAX)
                : null;
            boolean ok = hid.registerApp(sdp, qos, qos, hidExecutor, hidCallback);
            if (ok) {
                cancelRegWatchdog();
                regWatchdog = () -> {
                    if (!registered && regInFlight) regAttemptFailed("no confirmation within 4s");
                };
                handler.postDelayed(regWatchdog, 4000);
            } else {
                regAttemptFailed("registerApp() returned false");
            }
        } catch (SecurityException e) {
            regInFlight = false;
            lastError = e.getMessage();
            setStatus("Waiting for permission: " + e.getMessage(), Design.VERMILION);
            notifyListeners();
        } catch (IllegalArgumentException e) {
            regAttemptFailed("invalid SDP/QoS: " + e.getMessage());
        }
    }

    private void regAttemptFailed(String why) {
        cancelRegWatchdog();
        if (registered) { regInFlight = false; return; }
        Diag.log("register attempt " + regAttempt + " refused: " + why);
        if (regAttempt < REG_LABEL.length) {
            scheduleRegAttempt();
        } else {
            regInFlight = false;
            registerResult = "refused on all " + REG_LABEL.length + " attempts (" + why + ")";
            lastError = registerResult;
            setStatus("registerApp refused on all " + REG_LABEL.length + " attempts ("
                + why + " last). Tried combo/keyboard/mouse, with and without QoS. "
                + "This phone's firmware likely ships profile_supported_hid_device=false "
                + "(seen on some ColorOS builds, incl. Realme X7 5G) — only a system "
                + "update or root can change that flag. Toggling Bluetooth / restarting "
                + "is still worth one try, then Retry.", Design.VERMILION);
            notifyListeners();
            updateNotification();
        }
    }

    private void cancelRegWatchdog() {
        if (regWatchdog != null) { handler.removeCallbacks(regWatchdog); regWatchdog = null; }
    }

    private final BluetoothHidDevice.Callback hidCallback = new BluetoothHidDevice.Callback() {
        public void onAppStatusChanged(BluetoothDevice plugged, boolean reg) {
            handler.post(() -> {
                if (reg) {
                    registered = true;
                    linkState = LinkState.READY;
                    regInFlight = false;
                    expectUnregister = false;
                    cancelRegWatchdog();
                    registerResult = "registered (attempt " + regAttempt + ": "
                        + REG_LABEL[Math.max(0, regAttempt - 1)] + ")";
                    Diag.log("HID registered attempt " + regAttempt);
                    setStatus("HID registered (attempt " + regAttempt + " of "
                        + REG_LABEL.length + ": " + REG_LABEL[Math.max(0, regAttempt - 1)]
                        + "). Pick a paired host below, or pair first via Discoverable.",
                        0xFF7FB069);
                    notifyListeners();
                    updateNotification();
                    if (wanted && connected == null && connecting == null
                            && reconnectTask == null) {
                        BluetoothDevice dev = findBonded(wantedMac);
                        if (dev != null) doConnect(dev);
                    }
                } else if (expectUnregister) {
                    // Our own unregisterApp() before a retry — ignore.
                } else if (regInFlight) {
                    regAttemptFailed("stack unregistered the app");
                } else {
                    registered = false;
                    setStatus("HID app unregistered/blocked. Tap Retry.", Design.VERMILION);
                    notifyListeners();
                    updateNotification();
                }
            });
        }

        public void onConnectionStateChanged(BluetoothDevice device, int state) {
            handler.post(() -> {
                if (state == BluetoothProfile.STATE_CONNECTED) {
                    connected = device;
                    linkState = LinkState.CONNECTED;
                    connecting = null;
                    OUT.host = device;
                    wanted = true;
                    wantedMac = device.getAddress();
                    reconnectFails = 0;
                    cancelReconnect();
                    currentProfile = prefs.profileFor(device.getAddress());
                    prefs.rememberHost(device.getAddress(), safeName(device), currentProfile);
                    OUT.resync();   // stuck-key resync on connect
                    Diag.log("connected " + Diag.mask(device.getAddress()));
                    setStatus("Connected to " + safeName(device) + ". Trackpad is live."
                        + (currentProfile == Prefs.HOST_IOS
                            ? " iPhone: AssistiveTouch must be ON for the cursor."
                            : currentProfile == Prefs.HOST_WINDOWS
                            ? " Windows host: cursor, keyboard, Back/Fwd and "
                              + "horizontal scroll are native."
                            : " Android host: cursor and keyboard are native."),
                        0xFF7FB069);
                } else if (state == BluetoothProfile.STATE_CONNECTING) {
                    connecting = device;
                    setStatus("Connecting to " + safeName(device) + "…", Design.AMBER);
                } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                    boolean wasConnected = device.equals(connected);
                    boolean wasConnecting = device.equals(connecting);
                    OUT.releaseAll();   // stuck-key resync on disconnect
                    if (wasConnected) { connected = null; OUT.host = null; }
                    if (wasConnecting) connecting = null;
                    Diag.log("disconnected " + Diag.mask(device.getAddress())
                        + (wanted ? " (unexpected)" : " (user)"));
                    setStatus("Disconnected from " + safeName(device) + ".", Design.AMBER);
                    if (wanted && (wasConnected || wasConnecting))
                        scheduleReconnect("drop");
                } else {
                    setStatus("Connection state: " + state, Design.AMBER);
                }
                notifyListeners();
                updateNotification();
                BTPadTileService.requestUpdate(HidService.this);
            });
        }

        public void onVirtualCableUnplug(BluetoothDevice device) {
            handler.post(() -> {
                OUT.releaseAll();
                connected = null; connecting = null; OUT.host = null;
                Diag.log("virtual cable unplug");
                setStatus("Virtual cable unplugged by host.", Design.AMBER);
                notifyListeners();
                updateNotification();
                if (wanted) scheduleReconnect("unplug");
            });
        }

        public void onSetReport(BluetoothDevice device, byte type, byte id, byte[] data) {
            if (id == 2 && data != null && data.length > 0) {
                capsState = (data[0] & 0x02) != 0;
                handler.post(HidService.this::notifyListeners);
            }
            try { if (hid != null) hid.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS); }
            catch (Exception ignored) {}
        }

        public void onGetReport(BluetoothDevice device, byte type, byte id, int bufferSize) {
            try { if (hid != null) hid.replyReport(device, type, id, OUT.reportFor(id)); }
            catch (Exception ignored) {}
        }
    };

    // ---------- status / notification ----------
    private void setStatus(String s, int color) {
        status = s;
        statusColor = color;
    }

    private void notifyListeners() {
        for (Listener l : new ArrayList<>(LISTENERS)) {
            try { l.onServiceState(); } catch (Exception ignored) {}
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "BTPad link",
                NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Bluetooth HID connection state");
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private PendingIntent actionIntent(String action, int code) {
        Intent i = new Intent(this, HidService.class).setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
            | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        return PendingIntent.getService(this, code, i, flags);
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
            | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent content = PendingIntent.getActivity(this, 0, open, flags);
        String title = connected != null
            ? "BTPad · " + safeName(connected)
            : connecting != null ? "BTPad · connecting…" : "BTPad";
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(this, CHANNEL)
            : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title)
            .setContentText(status)
            .setContentIntent(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(new Notification.Action.Builder(null, "Disconnect",
                actionIntent(ACTION_DISCONNECT, 1)).build())
            .addAction(new Notification.Action.Builder(null, "Resync",
                actionIntent(ACTION_RESYNC, 2)).build());
        if (connected == null)
            b.addAction(new Notification.Action.Builder(null, "Reconnect",
                actionIntent(ACTION_RECONNECT, 3)).build());
        return b.build();
    }

    private void startForegroundCompat(Notification n) {
        try {
            if (Build.VERSION.SDK_INT >= 29)
                startForeground(NOTIF_ID, n,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            else
                startForeground(NOTIF_ID, n);
        } catch (Exception e) {
            Diag.log("startForeground failed: " + e.getClass().getSimpleName());
            try { startForeground(NOTIF_ID, n); } catch (Exception ignored) {}
        }
    }

    private void updateNotification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            try { nm.notify(NOTIF_ID, buildNotification()); }
            catch (Exception ignored) {}
        }
    }
}
