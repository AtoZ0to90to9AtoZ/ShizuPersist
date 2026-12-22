package app.shizupersist;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.List;

/** ShizuPersist: after every boot, turn Wireless debugging back on (silently as device owner,
 *  or by tapping the switch through accessibility), wait for Shizuku to open port 5555, wake any
 *  installed Shizuku if it didn't, then optionally open one app. Everything it does goes to the log
 *  shown in the app window. */
public class Keeper extends AccessibilityService {
    static final String T = "WDKeeper";
    final Handler h = new Handler(Looper.getMainLooper());
    boolean working = false; long started = 0; int scrolls = 0; boolean shizukuPhase = false; boolean tapped = false; boolean ranThisBoot = false;

    // Settings + log live in one SharedPreferences file; any installed package whose name contains
    // "shizuku" counts as a Shizuku.
    android.content.SharedPreferences prefs() { return getSharedPreferences("k", MODE_PRIVATE); }
    void log(String m) {
        Log.i(T, m);
        String line = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(new java.util.Date()) + "  " + m;
        String old = prefs().getString("log", "");
        if (old.length() > 6000) old = old.substring(old.length() - 6000);
        prefs().edit().putString("log", old + line + "\n").apply();
    }
    List<String> shizukus() {
        List<String> out = new java.util.ArrayList<>();
        for (android.content.pm.ApplicationInfo a : getPackageManager().getInstalledApplications(0))
            if (a.packageName.toLowerCase(java.util.Locale.US).contains("shizuku")) out.add(a.packageName);
        return out;
    }

    boolean wdOn() {
        try { return Settings.Global.getInt(getContentResolver(), "adb_wifi_enabled", 0) == 1; }
        catch (Exception e) { return false; }
    }
    boolean wifiUp() {
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        Network n = cm.getActiveNetwork(); if (n == null) return false;
        for (Network x : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(x);
            if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return true;
        }
        return false;
    }

    @Override protected void onServiceConnected() {
        Log.i(T, "connected");
        long boot = System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime();
        if (prefs().getLong("boot", 0) / 60000 != boot / 60000) {   // new boot: fresh log
            prefs().edit().putLong("boot", boot).putString("log", "").apply();
            log("boot " + new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US).format(new java.util.Date(boot)));
        }
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        cm.registerNetworkCallback(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
            new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network n) { /* boot only: reconnecting Wi-Fi is left to Android */ }
            });
        h.postDelayed(this::check, 8000);
        h.postDelayed(this::check, 60000);
    }

    void check() {
        if (wdOn() && !ranThisBoot && !working) { ranThisBoot = true; log("Wireless debugging already on"); working = true; waitForShizuku(0); return; }
        if (!prefs().getBoolean("on", true)) { if (!ranThisBoot) { ranThisBoot = true; log("keeper is OFF: doing nothing"); } return; }
        if (ranThisBoot || working || wdOn()) { Log.i(T, "check: working=" + working + " wd=" + wdOn() + " wifi=" + wifiUp()); return; }
        // Device owner can set adb_wifi_enabled silently; otherwise tap the switch
        try {
            android.app.admin.DevicePolicyManager dpm = getSystemService(android.app.admin.DevicePolicyManager.class);
            if (dpm.isDeviceOwnerApp(getPackageName())) {
                dpm.setGlobalSetting(new android.content.ComponentName(this, Admin.class), "adb_wifi_enabled", "1");
                log("device owner: Wireless debugging switch set ON");
                working = true; ranThisBoot = true; started = System.currentTimeMillis();
                h.postDelayed(() -> {
                    if (wdOn()) { log("Wireless debugging is on"); waitForShizuku(0); }
                    else { log("switch sent (Android applies it a moment later)"); waitForShizuku(0); }
                }, 2500);
                return;
            }
        } catch (Exception e) { log("device owner refused: " + e); }
        tapPath();
    }

    boolean waitedLock = false;
    void tapPath() {
        android.app.KeyguardManager km = getSystemService(android.app.KeyguardManager.class);
        if (km != null && km.isKeyguardLocked()) {   // can't tap through the lock screen: wait for unlock
            working = true; ranThisBoot = true;
            if (!waitedLock) { waitedLock = true; log("phone locked: waiting for unlock to tap the switch"); }
            h.postDelayed(this::tapPath, 3000); return;
        }
        try { if (!wdOn()) { Settings.Global.putInt(getContentResolver(), "adb_wifi_enabled", 1); Log.i(T, "silent flip tried"); } }
        catch (Exception e) { Log.i(T, "silent flip refused: " + e); }
        if (wdOn()) { Log.i(T, "WD on silently"); working = true; started = System.currentTimeMillis(); waitForShizuku(0); return; }
        log("not device owner: tapping the switch in Developer options");
        working = true; ranThisBoot = true; tapped = false; started = System.currentTimeMillis(); scrolls = 0;
        Intent i = new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        i.putExtra(":settings:fragment_args_key", "toggle_adb_wireless"); // scroll to the row
        startActivity(i);
        h.postDelayed(this::step, 1500);
    }

    boolean afterOpened = false;
    void finish(String why) {
        log("done: " + why);
        String after = prefs().getString("after", "").trim();
        if (!afterOpened && !after.isEmpty()) {
            afterOpened = true;
            Intent t = getPackageManager().getLaunchIntentForPackage(after);
            if (t != null) {
                t.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(t); log("opened " + after);
                if (prefs().getBoolean("home", true)) h.postDelayed(() -> { working = false; performGlobalAction(GLOBAL_ACTION_HOME); log("back home, " + after + " left running"); }, 8000);
                else working = false;
                return;
            }
            log("can't open " + after + " (not installed?)");
        }
        working = false;
        performGlobalAction(GLOBAL_ACTION_HOME);
    }

    void step() {
        if (!working) return;
        if (shizukuPhase) { shizukuStep(); return; }
        if (wdOn()) { waitForShizuku(0); return; }
        if (System.currentTimeMillis() - started > 30000) { finish("gave up"); return; }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null) {
            // confirm dialogs ("Allow wireless debugging?" -> OK, "...on this network?" -> Allow): positive button
            if (!root.findAccessibilityNodeInfosByText("Allow wireless debugging").isEmpty()) {
                for (AccessibilityNodeInfo b : root.findAccessibilityNodeInfosByViewId("android:id/button1")) {
                    log("pressed " + b.getText()); b.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    h.postDelayed(this::step, 1500); return;
                }
            }
            List<AccessibilityNodeInfo> rows = root.findAccessibilityNodeInfosByText("Wireless debugging");
            Log.i(T, "rows=" + rows.size());
            for (AccessibilityNodeInfo t : rows) {
                if (!"Wireless debugging".contentEquals(String.valueOf(t.getText()))) continue;
                AccessibilityNodeInfo sw = findSwitch(t.getParent(), 6);
                if (sw != null && !sw.isChecked() && !tapped) {
                    tapped = true;
                    android.graphics.Rect b = new android.graphics.Rect(); sw.getBoundsInScreen(b);
                    log("tapped Wireless debugging");
                    android.graphics.Path path = new android.graphics.Path(); path.moveTo(b.centerX(), b.centerY());
                    dispatchGesture(new android.accessibilityservice.GestureDescription.Builder()
                        .addStroke(new android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 60)).build(), null, null);
                    h.postDelayed(this::step, 1500); return;
                }
            }
            if (rows.isEmpty() && scrolls < 15) {
                AccessibilityNodeInfo s = findScrollable(root);
                if (s != null) { scrolls++; s.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD); }
            }
        }
        h.postDelayed(this::step, 800);
    }

    // No screens if possible. Shizuku starts itself once WD is on (Start on boot + its own WSS) and its
    // TCP mode opens 5555; watch for 127.0.0.1:5555 silently. Only if it never opens: tap Start in Shizuku.
    static boolean port5555() {
        try (java.net.Socket so = new java.net.Socket()) { so.connect(new java.net.InetSocketAddress("127.0.0.1", 5555), 500); return true; }
        catch (Exception e) { return false; }
    }
    void waitForShizuku(int n) {
        new Thread(() -> {
            boolean up = port5555();
            h.post(() -> {
                if (up) { log("port 5555 open (after " + (n * 3) + " s)"); finish("chain up"); }
                else if (n < 30) h.postDelayed(() -> waitForShizuku(n + 1), 3000);
                else { log("5555 not open after 90 s: waking Shizuku"); startShizuku(); }
            });
        }).start();
    }

    // Fallback: open each Shizuku and press its Start button
    List<String> queue; String current;
    void startShizuku() {
        if (queue == null) { queue = shizukus(); log("Shizuku apps found: " + (queue.isEmpty() ? "none" : String.join(", ", queue))); }
        while (!queue.isEmpty()) {
            current = queue.remove(0);
            Intent i = getPackageManager().getLaunchIntentForPackage(current);
            if (i == null) continue;
            log("opening " + current + " to press Start");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i); shizukuPhase = true; started = System.currentTimeMillis();
            h.postDelayed(this::step, 2000); return;
        }
        finish("Wireless debugging on" + (port5555() ? ", 5555 open" : ", no Shizuku came up"));
    }
    void shizukuStep() {
        if (port5555Cached) { shizukuPhase = false; log(current + " is up, 5555 open"); finish("chain up"); return; }
        if (System.currentTimeMillis() - started > 25000) { shizukuPhase = false; log(current + ": no Start button found"); startShizuku(); return; }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null && current.contentEquals(String.valueOf(root.getPackageName()))) {
            for (AccessibilityNodeInfo b : root.findAccessibilityNodeInfosByText("Restart")) {
                if ("Restart".contentEquals(String.valueOf(b.getText()))) { shizukuPhase = false; finish(current + " already running"); return; }
            }
            for (AccessibilityNodeInfo b : root.findAccessibilityNodeInfosByText("Start")) {
                if (!"Start".contentEquals(String.valueOf(b.getText()))) continue;
                AccessibilityNodeInfo c = b; while (c != null && !c.isClickable()) c = c.getParent();
                if (c != null && c.isEnabled()) {
                    log(current + ": pressed Start"); c.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    shizukuPhase = false; h.postDelayed(() -> finish(current + " started"), 6000); return;
                }
            }
        }
        new Thread(() -> port5555Cached = port5555()).start();
        h.postDelayed(this::step, 1000);
    }
    volatile boolean port5555Cached = false;

    AccessibilityNodeInfo findSwitch(AccessibilityNodeInfo n, int up) {
        for (int k = 0; n != null && k <= up; k++, n = n.getParent()) {
            AccessibilityNodeInfo s = findSwitchDown(n);
            if (s != null) return s;
        }
        return null;
    }
    AccessibilityNodeInfo findSwitchDown(AccessibilityNodeInfo n) {
        if (n == null) return null;
        CharSequence c = n.getClassName();
        if (n.isCheckable() && c != null && (c.toString().contains("Switch") || c.toString().contains("Toggle"))) return n;
        for (int i = 0; i < n.getChildCount(); i++) { AccessibilityNodeInfo r = findSwitchDown(n.getChild(i)); if (r != null) return r; }
        return null;
    }
    AccessibilityNodeInfo findScrollable(AccessibilityNodeInfo n) {
        if (n == null) return null;
        if (n.isScrollable()) return n;
        for (int i = 0; i < n.getChildCount(); i++) { AccessibilityNodeInfo r = findScrollable(n.getChild(i)); if (r != null) return r; }
        return null;
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) { }
    @Override public void onInterrupt() { }
}
