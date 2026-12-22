package app.shizupersist;
import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** The one window: on/off, "after it's up, open:", the boot log, and (hold) release device owner. */
public class Release extends Activity {
    int taps = 0;
    TextView result, log;
    final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
    final Runnable tick = new Runnable() { public void run() { refresh(); h.postDelayed(this, 2000); } };
    void refresh() {                              // the log is live while the window is open
        if (log == null) return;
        SharedPreferences p = getSharedPreferences("k", MODE_PRIVATE);
        String s = p.getString("log", ""), r = p.getString("result", "");
        if (!s.contentEquals(log.getText())) log.setText(s.isEmpty() ? "(nothing yet: reboot to see it work)" : s);
        result.setVisibility(r.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
        result.setText("Result: " + r); result.setTextColor(r.startsWith("OK") ? 0xFF81C784 : 0xFFFF8A80);
    }
    void tryNow() {
        if (Keeper.self == null) { Toast.makeText(this, "Turn ShizuPersist on in Settings > Accessibility first", Toast.LENGTH_LONG).show(); return; }
        Keeper.self.h.post(Keeper.self::userRetry);
        Toast.makeText(this, "Trying now: watch the log", Toast.LENGTH_SHORT).show();
    }
    @Override protected void onNewIntent(android.content.Intent i) { super.onNewIntent(i); setIntent(i); recreate(); }
    @Override protected void onResume() { super.onResume(); h.removeCallbacks(tick); h.post(tick); }
    @Override protected void onPause() { super.onPause(); h.removeCallbacks(tick); }
    android.graphics.drawable.GradientDrawable card(int color) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(color); g.setCornerRadius(36); return g;
    }
    LinearLayout cardBox() {
        LinearLayout c = new LinearLayout(this); c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(40, 32, 40, 32); c.setBackground(card(0xFF121212)); return c;
    }
    LinearLayout.LayoutParams lp(int w) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.bottomMargin = 24; return p; }
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        SharedPreferences p = getSharedPreferences("k", MODE_PRIVATE);
        if (getIntent() != null && getIntent().hasExtra("after")) p.edit().putString("after", getIntent().getStringExtra("after")).apply();
        if (getIntent() != null && getIntent().hasExtra("port")) {   // hidden: Shizuku on another TCP port
            int port = getIntent().getIntExtra("port", 5555); p.edit().putInt("port", port).apply(); Keeper.port = port;
        }
        if (getIntent() != null && getIntent().hasExtra("byplace")) p.edit().putBoolean("byplace", getIntent().getBooleanExtra("byplace", false)).apply();
        String act = getIntent() == null ? null : getIntent().getStringExtra("do");
        if ("retry".equals(act)) tryNow();
        if ("after".equals(act)) {
            android.content.Intent t = getPackageManager().getLaunchIntentForPackage(p.getString("after", ""));
            if (t != null) { startActivity(t); finish(); return; }
        }
        try {   // the one notification it ever posts: "Shizuku is not up". Android 13+ asks once; device owner allows itself.
            getSystemService(android.app.NotificationManager.class).createNotificationChannel(
                new android.app.NotificationChannel("status", "Status", android.app.NotificationManager.IMPORTANCE_DEFAULT));
        } catch (Exception e) { }
        DevicePolicyManager dpm = getSystemService(DevicePolicyManager.class);
        boolean owner = dpm.isDeviceOwnerApp(getPackageName());
        if (owner && android.os.Build.VERSION.SDK_INT >= 33) try {
            dpm.setPermissionGrantState(new android.content.ComponentName(this, Admin.class), getPackageName(),
                "android.permission.POST_NOTIFICATIONS", DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED);
        } catch (Exception e) { }

        getWindow().setStatusBarColor(0xFF000000); getWindow().setNavigationBarColor(0xFF000000);
        LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); l.setPadding(40, 140, 40, 40);
        l.setBackgroundColor(0xFF000000);
        TextView title = new TextView(this); title.setText("ShizuPersist"); title.setTextSize(34); title.setTextColor(0xFFFFFFFF);
        title.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL)); title.setPadding(8, 0, 0, 24);
        title.setOnClickListener(v -> { if (++taps == 15) { taps = 0; Toast.makeText(this, "Olaf was here.", Toast.LENGTH_LONG).show(); } });

        android.widget.ImageView cat = new android.widget.ImageView(this);
        cat.setImageResource(R.drawable.cat); cat.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        cat.setClipToOutline(true); cat.setBackground(card(0xFF121212));
        Switch on = new Switch(this); on.setText("Keeper on"); on.setTextSize(18); on.setChecked(p.getBoolean("on", true));
        on.setOnCheckedChangeListener((v, c) -> p.edit().putBoolean("on", c).apply());

        TextView mode = new TextView(this);
        mode.setText(owner ? "Device owner: yes (switches Wireless debugging on silently)" : "Device owner: no (taps the switch for you)");

        TextView al = new TextView(this); al.setText("After it's up, open (package name, optional):"); 
        EditText after = new EditText(this); after.setSingleLine(); after.setHint("e.g. com.termux"); after.setText(p.getString("after", ""));
        after.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int c, int d) {}
            public void onTextChanged(CharSequence s, int a, int c, int d) {}
            public void afterTextChanged(Editable s) { p.edit().putString("after", s.toString().trim()).apply(); }
        });

        android.widget.CheckBox home = new android.widget.CheckBox(this); home.setText("then go back home (it keeps running)");
        home.setChecked(p.getBoolean("home", true)); home.setTextColor(0xFFE0E0E0);
        home.setOnCheckedChangeListener((v, c) -> p.edit().putBoolean("home", c).apply());
        TextView lh = new TextView(this); lh.setText("Last boot, everything it did:"); lh.setPadding(0, 0, 0, 8);
        TextView now = new TextView(this); now.setText("Try now"); now.setTextColor(0xFF82B1FF); now.setPadding(24, 0, 0, 8);
        now.setOnClickListener(v -> tryNow());
        LinearLayout head = new LinearLayout(this); head.addView(lh, new LinearLayout.LayoutParams(0, -2, 1f)); head.addView(now);
        result = new TextView(this); result.setTextSize(13); result.setPadding(0, 0, 0, 12);
        log = new TextView(this); log.setTypeface(Typeface.MONOSPACE); log.setTextSize(12);
        ScrollView sv = new ScrollView(this); sv.addView(log);
        refresh();

        Button r = new Button(this); r.setText("Release device owner"); r.setEnabled(owner);
        r.setText("Hold to release device owner");
        r.setOnClickListener(v -> Toast.makeText(this, "Hold the button to release (only if you're done with the keeper)", Toast.LENGTH_SHORT).show());
        r.setOnLongClickListener(v -> {
            new android.app.AlertDialog.Builder(this).setTitle("Release device owner?")
                .setMessage("The keeper goes back to tapping the switch. Getting device owner back means taking every account off the phone again.")
                .setNegativeButton("Keep it", null)
                .setPositiveButton("Release", (d, w) -> { dpm.clearDeviceOwnerApp(getPackageName()); mode.setText("Device owner: released"); r.setEnabled(false); })
                .show();
            return true;
        });

        for (TextView t : new TextView[]{on, mode, al, lh}) t.setTextColor(0xFFE0E0E0);
        mode.setTextColor(0xFF9E9E9E); al.setTextColor(0xFF9E9E9E); lh.setTextColor(0xFF9E9E9E); log.setTextColor(0xFFB0FFB0);
        after.setTextColor(0xFFFFFFFF); after.setHintTextColor(0xFF616161); after.setBackground(null);
        r.setTextColor(0xFFFF8A80); r.setBackground(card(0xFF1A1A1A)); r.setAllCaps(false);

        LinearLayout c1 = cardBox(); c1.addView(on); c1.addView(mode);
        LinearLayout c2 = cardBox(); c2.addView(al); c2.addView(after); c2.addView(home);
        LinearLayout c3 = cardBox(); c3.addView(head); c3.addView(result); c3.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        l.addView(title);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, 420); cp.bottomMargin = 24; l.addView(cat, cp);
        l.addView(c1, lp(0)); l.addView(c2, lp(0));
        l.addView(c3, new LinearLayout.LayoutParams(-1, 0, 1f) {{ bottomMargin = 24; }}); l.addView(r, lp(0));
        c3.setMinimumHeight(560);                  // small or sideways screens: the page scrolls instead of squeezing the log away
        ScrollView page = new ScrollView(this); page.setFillViewport(true); page.setBackgroundColor(0xFF000000);
        page.addView(l, new ScrollView.LayoutParams(-1, -2));
        setContentView(page);
    }
}
