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
    static Keeper self;                 // lets the window's "Try now" button and the notifications reach the running service
    boolean chainUp = false;            // port 5555 seen open this boot
    boolean quiet = false;              // a later run that must not move the screen (no Home press, no app opened)
    int wifiTries = 0; long lastWifiTry = 0; boolean autoVisibleUsed = false;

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
            if (a.enabled && a.packageName.toLowerCase(java.util.Locale.US).contains("shizuku")) {
                if (a.packageName.equals("moe.shizuku.privileged.api")) out.add(0, a.packageName);   // the official one first
                else out.add(a.packageName);
            }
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
        self = this; port = prefs().getInt("port", 5555);
        if (android.os.Build.VERSION.SDK_INT >= 33 && owner()) try {   // device owner: allow our one notification without a prompt
            getSystemService(android.app.admin.DevicePolicyManager.class).setPermissionGrantState(
                new android.content.ComponentName(this, Admin.class), getPackageName(), "android.permission.POST_NOTIFICATIONS",
                android.app.admin.DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED);
        } catch (Exception e) { Log.i(T, "notification grant: " + e); }
        long boot = System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime();
        if (Math.abs(prefs().getLong("boot", 0) - boot) > 120000) {   // new boot: fresh log
            prefs().edit().putLong("boot", boot).putString("log", "").putString("result", "").putBoolean("ran", false).apply();
            log("boot " + new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US).format(new java.util.Date(boot)));
        } else if (prefs().getBoolean("ran", false)) {             // same boot, service restarted (app update, switched off and on)
            ranThisBoot = true; chainUp = prefs().getString("result", "").startsWith("OK");
            log("service restarted: the boot routine already ran, not repeating it");
        }
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        cm.registerNetworkCallback(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
            new ConnectivityManager.NetworkCallback() {
                // Wi-Fi that joins late: Android starts Wireless debugging by itself (the switch stays on);
                // we only look again whether Shizuku came up, and never more than 5 times a boot.
                @Override public void onAvailable(Network n) { h.postDelayed(Keeper.this::wifiJoined, 6000); }
            });
        if (!ranThisBoot) { h.postDelayed(this::check, 8000); h.postDelayed(this::check, 60000); }
    }

    void check() {
        if (dead) return;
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

    boolean waitedLock = false; long tappedAt = 0; boolean tappedByPlace = false;
    /** Where the switch is when the screen reader can't see it: the end of the row that holds the title
     *  (right side, or left on right-to-left phones), one half row-height in from the edge. */
    android.graphics.Rect rowEnd(AccessibilityNodeInfo title) {
        android.graphics.Rect r = new android.graphics.Rect(); title.getBoundsInScreen(r);
        int th = Math.max(1, r.height());
        for (AccessibilityNodeInfo n = title.getParent(); n != null; n = n.getParent()) {
            android.graphics.Rect x = new android.graphics.Rect(); n.getBoundsInScreen(x);
            if (x.height() <= 0 || x.height() > th * 6) break;                 // past the row: that is the whole list
            r = x;                                                             // widest box that is still this one row
        }
        boolean rtl = getResources().getConfiguration().getLayoutDirection() == android.view.View.LAYOUT_DIRECTION_RTL;
        int cx = rtl ? r.left + r.height() * 4 / 5 : r.right - r.height() * 4 / 5, cy = r.centerY();
        return new android.graphics.Rect(cx - 1, cy - 1, cx + 1, cy + 1);
    }
    void tapPath() {
        if (dead) return;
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
        working = true; ranThisBoot = true; tapped = false; tappedByPlace = false; settle = 0; started = System.currentTimeMillis(); scrolls = 0;
        Intent i = new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        i.putExtra(":settings:fragment_args_key", "toggle_adb_wireless"); // scroll to the row
        startActivity(i);
        h.postDelayed(this::step, 1500);
    }

    boolean afterOpened = false;
    boolean owner() {
        try { return getSystemService(android.app.admin.DevicePolicyManager.class).isDeviceOwnerApp(getPackageName()); }
        catch (Exception e) { return false; }
    }
    /** First 10 minutes after boot, once: a late run may still show itself (open Settings or Shizuku). Later it only notifies. */
    boolean early() {
        if (autoVisibleUsed || android.os.SystemClock.elapsedRealtime() > 10 * 60000L) return false;
        autoVisibleUsed = true; return true;
    }
    void note(int id, String title, String text, String act) {
        try {
            android.app.NotificationManager nm = getSystemService(android.app.NotificationManager.class);
            nm.createNotificationChannel(new android.app.NotificationChannel("status", "Status", android.app.NotificationManager.IMPORTANCE_DEFAULT));
            Intent i = new Intent(this, Release.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("do", act);
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(this, id, i,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
            nm.notify(id, new android.app.Notification.Builder(this, "status")
                .setSmallIcon(android.R.drawable.stat_notify_sync_noanim).setContentTitle(title).setContentText(text)
                .setStyle(new android.app.Notification.BigTextStyle().bigText(text)).setContentIntent(pi).setAutoCancel(true).build());
        } catch (Exception e) { Log.i(T, "notification failed: " + e); }
    }
    void finish(String why, boolean ok) {
        log("done: " + why);
        boolean q = quiet; quiet = false; shizukuPhase = false; queue = null;
        if (ok) chainUp = true;
        prefs().edit().putBoolean("ran", true).putString("result", (ok ? "OK  " : "FAILED  ")
            + new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(new java.util.Date()) + "  " + why).apply();
        try {
            if (ok) getSystemService(android.app.NotificationManager.class).cancel(1);
            else note(1, "ShizuPersist: Shizuku is not up", why + ". It looks again when Wi-Fi joins. Tap to try now.", "retry");
        } catch (Exception e) { }
        String after = prefs().getString("after", "").trim();
        if (q) {                                   // late, silent run: never grab the screen
            working = false;
            if (ok && !afterOpened && !after.isEmpty()) note(2, "Shizuku is up", "Tap to open " + after, "after");
            return;
        }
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

    // ---- later runs in the same boot: Wi-Fi joined late, or the user asked ("Try now" / notification) ----
    void wifiJoined() {
        if (dead || chainUp || working || !ranThisBoot || !prefs().getBoolean("on", true)) return;
        long now = System.currentTimeMillis();
        if (wifiTries >= 5 || now - lastWifiTry < 60000) return;
        wifiTries++; lastWifiTry = now;
        log("Wi-Fi joined: looking again (" + wifiTries + " of 5)");
        run(true);
    }
    void userRetry() {
        if (working) { log("try now: already working"); return; }
        log("try now (asked by you)");
        ranThisBoot = true; run(false);
    }
    void run(boolean silent) {
        if (working) return;
        working = true;
        new Thread(() -> { boolean up = port5555(); h.post(() -> run2(silent, up)); }).start();
    }
    void run2(boolean silent, boolean up) {
        if (dead) return;
        quiet = silent; started = System.currentTimeMillis();
        if (up) { log("port " + port + " is open"); finish("chain up", true); return; }
        if (!wdOn()) {
            if (owner()) {
                try {
                    getSystemService(android.app.admin.DevicePolicyManager.class)
                        .setGlobalSetting(new android.content.ComponentName(this, Admin.class), "adb_wifi_enabled", "1");
                    log("device owner: Wireless debugging switch set ON");
                } catch (Exception e) { log("device owner refused: " + e); }
            } else if (!silent || early()) { quiet = false; working = false; waitedLock = false; tapPath(); return; }
            else { working = false; quiet = false;
                note(1, "ShizuPersist: Wi-Fi is back", "Tap to turn Wireless debugging on and start Shizuku.", "retry");
                log("Wireless debugging is off: asked you with a notification (not taking over the screen)"); return; }
        }
        h.postDelayed(() -> waitForShizuku(0), 2500);
    }

    int settle = 0;
    void step() {
        if (!working || dead) return;
        if (shizukuPhase) { shizukuStep(); return; }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null && getPackageName().contentEquals(String.valueOf(root.getPackageName()))) root = null;   // our own window: wait for Settings
        // Android's own question on a Wi-Fi it does not trust yet ("Allow wireless debugging on this network?"):
        // answer it first, the switch only stays on after that. Ticking "Always allow" is left to you.
        if (root != null && !root.findAccessibilityNodeInfosByText("Allow wireless debugging").isEmpty()) {
            for (AccessibilityNodeInfo b : root.findAccessibilityNodeInfosByViewId("android:id/button1")) {
                log("pressed " + b.getText()); b.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                settle = 0; h.postDelayed(this::step, 1500); return;
            }
        }
        if (wdOn()) {                                   // give that question 3 s to show up before moving on
            if (++settle <= 3) { h.postDelayed(this::step, 1000); return; }
            waitForShizuku(0); return;
        }
        if (System.currentTimeMillis() - started > 30000) { finish("gave up: Wireless debugging did not turn on (no trusted Wi-Fi?)", false); return; }
        if (root != null) {
            List<AccessibilityNodeInfo> rows = root.findAccessibilityNodeInfosByText("Wireless debugging");
            Log.i(T, "rows=" + rows.size());
            for (AccessibilityNodeInfo t : rows) {
                if (!"Wireless debugging".contentEquals(String.valueOf(t.getText()))) continue;
                AccessibilityNodeInfo sw = findSwitch(t.getParent(), 6);
                if (sw != null && sw.isChecked()) continue;                       // already on: never touch it
                if (prefs().getBoolean("byplace", false)) sw = null;              // hidden setting: always tap by place
                long now = System.currentTimeMillis();
                android.graphics.Rect b = new android.graphics.Rect();
                if (!tapped) {
                    tapped = true; tappedAt = now;
                    if (sw != null) { sw.getBoundsInScreen(b); log("tapped Wireless debugging"); }
                    else { b = rowEnd(t); log("tapped Wireless debugging (no switch found: end of its row)"); }
                } else if (!tappedByPlace && now - tappedAt > 5000) {
                    // The switch sits at the same spot of its row on every screen: tap there once if the first tap did nothing.
                    tappedByPlace = true; b = rowEnd(t); log("switch did not move: tapping the end of its row");
                } else continue;
                android.graphics.Path path = new android.graphics.Path(); path.moveTo(b.centerX(), b.centerY());
                dispatchGesture(new android.accessibilityservice.GestureDescription.Builder()
                    .addStroke(new android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 60)).build(), null, null);
                h.postDelayed(this::step, 1500); return;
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
    static volatile int port = 5555;    // Shizuku's TCP port (hidden setting: start the window with --ei port N)
    static boolean port5555() {
        try (java.net.Socket so = new java.net.Socket()) { so.connect(new java.net.InetSocketAddress("127.0.0.1", port), 500); return true; }
        catch (Exception e) { return false; }
    }
    void waitForShizuku(int n) {
        new Thread(() -> {
            boolean up = port5555();
            h.post(() -> {
                if (dead) return;
                if (up) { log("port " + port + " open (after " + (n * 3) + " s)"); finish("chain up", true); }
                else if (n < 30) h.postDelayed(() -> waitForShizuku(n + 1), 3000);
                else if (quiet && !early()) finish("port " + port + " did not open in 90 s", false);
                else { quiet = false; log(port + " not open after 90 s: waking Shizuku"); queue = null; startShizuku(); }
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
        // (network calls are not allowed on the main thread: check the port from a worker)
        new Thread(() -> { boolean up = port5555(); h.post(() -> {
            if (up) finish("chain up", true); else finish("Wireless debugging is " + (wdOn() ? "on" : "off") + ", but no Shizuku came up", false); }); }).start();
    }
    boolean looksRunning() {                      // Shizuku's own window says it is running
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || current == null || !current.contentEquals(String.valueOf(root.getPackageName()))) return false;
        for (AccessibilityNodeInfo b : root.findAccessibilityNodeInfosByText("Restart"))
            if ("Restart".contentEquals(String.valueOf(b.getText()))) return true;
        return !root.findAccessibilityNodeInfosByText("is running").isEmpty();
    }
    void verifyStarted(int n) {                   // after pressing Start: give Shizuku up to 24 s to come up
        new Thread(() -> { boolean up = port5555(); h.post(() -> {
            if (dead) return;
            if (up) finish(current + " started, port " + port + " open", true);
            else if (looksRunning()) finish(current + " is running (port " + port + " not open: TCP mode is off in Shizuku)", true);
            else if (n < 8) h.postDelayed(() -> verifyStarted(n + 1), 3000);
            else { log(current + ": Start pressed, but it did not come up"); startShizuku(); } }); }).start();   // try the next one
    }
    void shizukuStep() {
        if (port5555Cached) { shizukuPhase = false; port5555Cached = false; log(current + " is up, port " + port + " open"); finish("chain up", true); return; }
        if (System.currentTimeMillis() - started > 25000) { shizukuPhase = false; log(current + ": no Start button found"); startShizuku(); return; }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null && current.contentEquals(String.valueOf(root.getPackageName()))) {
            for (AccessibilityNodeInfo b : root.findAccessibilityNodeInfosByText("Restart")) {
                if ("Restart".contentEquals(String.valueOf(b.getText()))) { shizukuPhase = false; finish(current + " is already running", true); return; }
            }
            for (AccessibilityNodeInfo b : root.findAccessibilityNodeInfosByText("Start")) {
                if (!"Start".contentEquals(String.valueOf(b.getText()))) continue;
                AccessibilityNodeInfo c = b; while (c != null && !c.isClickable()) c = c.getParent();
                if (c != null && c.isEnabled()) {
                    log(current + ": pressed Start"); c.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    shizukuPhase = false; h.postDelayed(() -> verifyStarted(0), 3000); return;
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

    // Service switched off (or replaced by an update): drop everything this instance still had queued.
    volatile boolean dead = false;
    @Override public boolean onUnbind(Intent i) {
        dead = true; working = false; h.removeCallbacksAndMessages(null); if (self == this) self = null;
        return super.onUnbind(i);
    }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) { }
    @Override public void onInterrupt() { }
}
